package org.levimc.launcher.core.minecraft

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.AssetManager
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.text.InputType
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.view.inputmethod.InputMethodManager
import androidx.appcompat.widget.AppCompatEditText
import com.mojang.minecraftpe.MainActivity
import org.levimc.launcher.core.crash.CrashReporter
import org.levimc.launcher.core.mods.ModManager
import org.levimc.launcher.core.mods.inbuilt.FpsUnlock
import org.levimc.launcher.core.mods.inbuilt.nativemod.FpsMod
import org.levimc.launcher.core.mods.inbuilt.nativemod.FullbrightMod
import org.levimc.launcher.core.mods.inbuilt.nativemod.NametagMod
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager
import org.levimc.launcher.core.mods.inbuilt.model.ModIds
import org.levimc.launcher.core.mods.inbuilt.overlay.InbuiltOverlayManager
import org.levimc.launcher.core.mods.inbuilt.overlay.NametagOverlay
import org.levimc.launcher.core.mods.inbuilt.overlay.VirtualCursorMod
import org.levimc.launcher.preloader.PreloaderInput
import java.io.File

class MinecraftActivity : MainActivity() {

    private lateinit var gameManager: GamePackageManager
    private lateinit var trace: LaunchTrace
    private val fpsUnlock = FpsUnlock(this)
    private val modMenuListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == InbuiltModManager.KEY_MOD_MENU_ENABLED || key == null) refreshModMenu()
    }
    private var overlayManager: InbuiltOverlayManager? = null
    private var nametagOverlay: NametagOverlay? = null
    private var normalExitPrepared = false
    private var normalExitRestartScheduled = false
    private var gameRuntimeStarted = false
    private var preloaderTextInput: PreloaderTextInput? = null
    private var previousInputFocus: View? = null
    private val keyboardHandler = Handler(Looper.getMainLooper())

    /**
     * Safety net for "keyboard opens but nothing is typed": that happens when the IME gets bound to
     * some other view/window than Minecraft's own text box. If, shortly after Minecraft asked for the
     * keyboard, its text box is not the view the IME is connected to, take the connection back.
     */
    private val ensureGameTextInputConnected = Runnable {
        if (isFinishing || isDestroyed || !isTextWidgetActive()) return@Runnable
        val widget = textInputWidget ?: return@Runnable
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (widget.hasFocus() && imm.isActive(widget)) return@Runnable

        Log.w(KEYBOARD_TAG, "Minecraft text box is not connected to the keyboard; reattaching")
        preloaderTextInput?.let {
            if (it.visibility == View.VISIBLE) {
                it.clearFocus()
                it.visibility = View.GONE
            }
        }
        widget.requestFocus()
        imm.restartInput(widget)
        imm.showSoftInput(widget, 0)
    }

    private companion object {
        const val KEYBOARD_TAG = "NobiamKeyboard"
        const val KEYBOARD_RECHECK_DELAY_MS = 300L
    }

    private class PreloaderTextInput(context: Context) : AppCompatEditText(context) {
        override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
            val target = super.onCreateInputConnection(outAttrs) ?: return null
            return object : InputConnectionWrapper(target, true) {
                override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean {
                    if (!text.isNullOrEmpty() && PreloaderInput.onTextInput(text)) {
                        super.commitText(text, newCursorPosition)
                        return true
                    }
                    return super.commitText(text, newCursorPosition)
                }

                override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
                    if (beforeLength > 0 && dispatchBackspace()) {
                        return true
                    }
                    return super.deleteSurroundingText(beforeLength, afterLength)
                }

                override fun deleteSurroundingTextInCodePoints(
                    beforeLength: Int,
                    afterLength: Int
                ): Boolean {
                    if (beforeLength > 0 && dispatchBackspace()) {
                        return true
                    }
                    return super.deleteSurroundingTextInCodePoints(beforeLength, afterLength)
                }

                private fun dispatchBackspace(): Boolean {
                    val downConsumed = PreloaderInput.onKeyEvent(
                        KeyEvent.KEYCODE_DEL,
                        0,
                        true
                    )
                    val upConsumed = PreloaderInput.onKeyEvent(
                        KeyEvent.KEYCODE_DEL,
                        0,
                        false
                    )
                    return downConsumed || upConsumed
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        trace = LaunchTrace.ensure(intent)
        MinecraftVersionCompatibility.setCurrentVersion(intent.getStringExtra("MINECRAFT_VERSION"))
        trace.mark("MinecraftActivity onCreate entered")
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(resolveLaunchBackgroundColor()))

        if (savedInstanceState != null) {
            trace.mark("MinecraftActivity finishing restored instance")
            gameRuntimeStarted = true
            super.onCreate(null)
            finish()
            return
        }

        try {
            val preparedRuntime = MinecraftLaunchSession.getPreparedRuntime()
                ?: MinecraftRuntimePreparer.prepare(applicationContext, intent)
            gameManager = preparedRuntime.gameManager
            trace.mark("Prepared runtime consumed")
        } catch (throwable: Throwable) {
            trace.error("MinecraftActivity prepare failed", formatLaunchFailure(throwable))
            returnToLauncherAfterLaunchFailure()
            return
        }
        trace.mark("Native mod enable started")
        ModManager.enableLoadedMods()
        trace.mark("Native mod enable finished")
        // Identify the exact game window before EGL creates it, even when the HUD is enabled later.
        if (InbuiltModManager.getInstance(this).isModMenuEnabled) FpsMod.init()
        fpsUnlock.setEnabled(GameFramerate.isEnabled(applicationContext), null)
        trace.mark("Mojang MainActivity super.onCreate starting")
        try {
            gameRuntimeStarted = true
            super.onCreate(savedInstanceState)
        } catch (throwable: Throwable) {
            trace.error("Mojang MainActivity super.onCreate failed", formatLaunchFailure(throwable))
            returnToLauncherAfterLaunchFailure()
            return
        }
        trace.mark("Mojang MainActivity super.onCreate finished")
        
        val launchVertically = intent.getBooleanExtra("LAUNCH_VERTICALLY", false)
        if (launchVertically) {
            requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        
        initializePreloaderTextInput()
        PreloaderInput.setActivity(this)
        MinecraftActivityState.onCreated(this)
        trace.mark("MinecraftActivity onCreate finished")
    }

    private fun returnToLauncherAfterLaunchFailure() {
        gameRuntimeStarted = false
        MinecraftLaunchSession.clear()
        MinecraftProcessRestarter.restartLauncherAfterMinecraftExit(this)
        finish()
    }

    private fun formatLaunchFailure(throwable: Throwable): String {
        return throwable.message ?: throwable.javaClass.simpleName
    }

    private fun resolveLaunchBackgroundColor(): Int {
        val typedValue = android.util.TypedValue()
        return if (theme.resolveAttribute(android.R.attr.colorBackground, typedValue, true)) {
            typedValue.data
        } else {
            Color.BLACK
        }
    }

    private fun startInbuiltModServices() {
        overlayManager = InbuiltOverlayManager(this)
        overlayManager?.showEnabledOverlays()
    }

    private fun stopInbuiltModServices() {
        FullbrightMod.setEnabled(false)
        overlayManager?.hideAllOverlays()
        overlayManager = null
    }

    override fun onNewIntent(intent: Intent) {
        setIntent(intent)
        MinecraftVersionCompatibility.setCurrentVersion(intent.getStringExtra("MINECRAFT_VERSION"))
        super.onNewIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing) {
            normalExitPrepared = false
            normalExitRestartScheduled = false
        }
        MinecraftActivityState.onResumed(this)

        if (gameRuntimeStarted && !isFinishing) {
            InbuiltModManager.getInstance(this).registerPreferenceListener(modMenuListener)
            refreshModMenu()
        }
    }

    private fun refreshModMenu() {
        if (!gameRuntimeStarted || isFinishing || isDestroyed) return
        applyFpsUnlockPreference()
        applyFullbrightPreference()
        ensureNametag()
        if (InbuiltModManager.getInstance(this).isModMenuEnabled) {
            if (overlayManager == null) startInbuiltModServices()
            overlayManager?.setResumed(true)
        } else {
            stopInbuiltModServices()
        }
    }

    fun applyFpsUnlockPreference() {
        if (isFinishing || isDestroyed) return
        val holder = mSurfaceView?.holder
        fpsUnlock.setEnabled(GameFramerate.isEnabled(applicationContext), holder)
    }

    fun applyFullbrightPreference() {
        if (isFinishing || isDestroyed) return
        val manager = InbuiltModManager.getInstance(this)
        val enabled = manager.isModMenuEnabled &&
            manager.resolveInbuiltModEnabled(ModIds.FULLBRIGHT, false)
        FullbrightMod.setEnabled(enabled)
    }

    /**
     * Nametag icon: always on for supported builds, independent of the in-game mod menu and
     * without a menu entry. The hook installs asynchronously through [NametagMod]; the overlay
     * stays empty until the native side reports the local player's rendered name tag.
     */
    private fun ensureNametag() {
        if (isFinishing || isDestroyed) return
        if (!MinecraftVersionCompatibility.hasNametagProfile()) return
        val surface = mSurfaceView ?: window.decorView
        val overlay = nametagOverlay ?: NametagOverlay(this, surface).also { nametagOverlay = it }
        overlay.setGameSurface(surface)
        overlay.show()
        overlay.setActive(true)
        NametagMod.setEnabled(true)
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val frame = holder.surfaceFrame
        fpsUnlock.onSurfaceChanged(holder, frame.width(), frame.height())
        super.surfaceCreated(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        fpsUnlock.onSurfaceChanged(holder, width, height)
        super.surfaceChanged(holder, format, width, height)
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        fpsUnlock.onSurfaceDestroyed()
        super.surfaceDestroyed(holder)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Пока открыто текстовое поле Minecraft (чат, имя мира, поиск, табличка), все клавиши принадлежат
        // ему: хоткеи зума (C) / snaplook (X) и колбэки нативных модов не должны «съедать» буквы.
        // Отпускания клавиш только зеркалим (результат игнорируем), чтобы не залипали Keystrokes и зум.
        if (isTextWidgetActive()) {
            if (event.action == KeyEvent.ACTION_UP) {
                overlayManager?.handleKeyEvent(event.keyCode, event.action)
                PreloaderInput.onKeyEvent(event.keyCode, event.unicodeChar, false)
            }
            return super.dispatchKeyEvent(event)
        }
        // Клавиши зума / быстрого взгляда обрабатываем первыми, чтобы игра их не «съела»
        overlayManager?.let { manager ->
            if (manager.handleKeyEvent(event.keyCode, event.action)) {
                return true
            }
        }
        val unicodeChar = event.unicodeChar
        if (event.action == KeyEvent.ACTION_UP) {
            if (org.levimc.launcher.preloader.PreloaderInput.onKeyEvent(event.keyCode, unicodeChar, false)) {
                return true
            }
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            if (org.levimc.launcher.preloader.PreloaderInput.onKeyEvent(event.keyCode, unicodeChar, true)) {
                return true
            }
        }

        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        val actionIndex = event.actionIndex
        if (org.levimc.launcher.preloader.PreloaderInput.onTouch(
                event.actionMasked,
                event.getPointerId(actionIndex),
                event.getX(actionIndex),
                event.getY(actionIndex)
            )) {
            VirtualCursorMod.cancelPendingTap()
            return true
        }

        overlayManager?.handleTouchEvent(event)

        if (VirtualCursorMod.isActive()) {
            VirtualCursorMod.processTouchEvent(event, this)
            return true
        }

        return super.dispatchTouchEvent(event)
    }

    fun dispatchGenericMotionEventToGame(event: MotionEvent): Boolean {
        return super.dispatchGenericMotionEvent(event)
    }

    fun dispatchTouchEventToGame(event: MotionEvent): Boolean {
        return super.dispatchTouchEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS ||
            event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE) {
            
            val isDown = event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS
            // Observe physical mouse input before the game preloader can consume it.
            overlayManager?.handleMouseEvent(event)
            if (org.levimc.launcher.preloader.PreloaderInput.onMouse(event.actionButton, isDown)) {
                return true
            }
        }

        if (event.action == MotionEvent.ACTION_SCROLL) {
            val vScroll = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
            if (vScroll != 0f) {
                overlayManager?.let { manager ->
                    if (manager.handleScrollEvent(vScroll)) {
                        return true
                    }
                }
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onPause() {
        VirtualCursorMod.cancelPendingTap()
        if (gameRuntimeStarted) {
            InbuiltModManager.getInstance(this).unregisterPreferenceListener(modMenuListener)
        }
        fpsUnlock.setEnabled(false, mSurfaceView?.holder)
        FullbrightMod.setEnabled(false)
        overlayManager?.setResumed(false)
        nametagOverlay?.setActive(false)
        val shouldRestartAfterNormalExit = shouldRestartAfterNormalExit()
        if (shouldRestartAfterNormalExit) {
            ModManager.disableAndUnloadLoadedMods()
            prepareNormalExitCleanup()
            scheduleNormalExitProcessRestart()
        }
        MinecraftActivityState.onPaused(this)
        super.onPause()
    }

    override fun onDestroy() {
        ModManager.disableAndUnloadLoadedMods()

        val shouldPrepareNormalExit = shouldRestartAfterNormalExit()
        if (shouldPrepareNormalExit) {
            prepareNormalExitCleanup()
        }

        keyboardHandler.removeCallbacksAndMessages(null)
        preloaderTextInput = null
        previousInputFocus = null
        PreloaderInput.clearActivity()
        MinecraftActivityState.onDestroyed(this)
        MinecraftLaunchSession.clear()
        stopInbuiltModServices()
        nametagOverlay?.hide()
        nametagOverlay = null
        NametagMod.setEnabled(false)
        fpsUnlock.close(mSurfaceView?.holder)

        try {
            super.onDestroy()
        } finally {
            if (shouldPrepareNormalExit) {
                scheduleNormalExitProcessRestart()
            }
        }
    }

    private fun shouldRestartAfterNormalExit(): Boolean {
        return gameRuntimeStarted && isFinishing && !CrashReporter.isHandlingCrash()
    }

    private fun prepareNormalExitCleanup() {
        if (normalExitPrepared) return
        normalExitPrepared = true
    }

    private fun scheduleNormalExitProcessRestart() {
        if (normalExitRestartScheduled) return
        normalExitRestartScheduled = true

        MinecraftProcessRestarter.restartLauncherAfterMinecraftExit(this)
    }

    override fun getAssets(): AssetManager {
        return if (::gameManager.isInitialized) {
            gameManager.getAssets()
        } else {
            super.getAssets()
        }
    }

    override fun getFilesDir(): File {
        return resolveStorageDir(MinecraftLauncher.EXTRA_STORAGE_FILES_DIR, super.getFilesDir())
    }

    override fun getDataDir(): File {
        return resolveStorageDir(MinecraftLauncher.EXTRA_STORAGE_DATA_DIR, super.getDataDir())
    }

    override fun getExternalFilesDir(type: String?): File? {
        val baseDir = resolveStorageDir(
            MinecraftLauncher.EXTRA_STORAGE_EXTERNAL_FILES_DIR,
            super.getExternalFilesDir(null)
        )
        return if (type.isNullOrEmpty()) {
            baseDir
        } else {
            File(baseDir, type).also { it.mkdirs() }
        }
    }

    override fun getInternalStoragePath(): String {
        return getFilesDir().absolutePath
    }

    override fun getExternalStoragePath(): String {
        return (getExternalFilesDir(null) ?: getFilesDir()).absolutePath
    }

    private fun resolveStorageDir(extraName: String, fallback: File?): File {
        val path = intent?.getStringExtra(extraName)
        val dir = if (!path.isNullOrEmpty()) File(path) else fallback ?: super.getFilesDir()
        if (!dir.exists()) {
            dir.mkdirs()
        }
        return dir
    }

    override fun getDatabasePath(name: String): File {
        val dbDir = File(getDataDir(), "databases")
        if (!dbDir.exists()) {
            dbDir.mkdirs()
        }
        return File(dbDir, name)
    }

    override fun getCacheDir(): File {
        return resolveStorageDir(MinecraftLauncher.EXTRA_STORAGE_CACHE_DIR, super.getCacheDir())
    }

    private fun initializePreloaderTextInput() {
        val input = PreloaderTextInput(this).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            isEmojiCompatEnabled = false
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_DONE or
                EditorInfo.IME_FLAG_NO_EXTRACT_UI or
                EditorInfo.IME_FLAG_NO_FULLSCREEN or
                EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            setBackgroundColor(Color.TRANSPARENT)
            setTextColor(Color.TRANSPARENT)
            isCursorVisible = false
            alpha = 0f
            visibility = View.GONE
        }
        val root = findViewById<ViewGroup>(android.R.id.content) ?: return
        root.addView(
            input,
            ViewGroup.LayoutParams(1, 1)
        )
        preloaderTextInput = input
    }

    /** Minecraft asks for its own keyboard here; verify shortly after that it is really connected. */
    override fun showKeyboard(str: String?, i: Int, z: Boolean, z2: Boolean, z3: Boolean) {
        super.showKeyboard(str, i, z, z2, z3)
        keyboardHandler.removeCallbacks(ensureGameTextInputConnected)
        keyboardHandler.postDelayed(ensureGameTextInputConnected, KEYBOARD_RECHECK_DELAY_MS)
    }

    /** Keyboard request from a native mod (e.g. its own text field), not from Minecraft. */
    fun showSoftKeyboard() {
        runOnUiThread {
            val input = preloaderTextInput ?: return@runOnUiThread
            // Minecraft's own text box already owns the keyboard. Taking focus here is what makes the
            // keyboard appear while every typed letter goes into this hidden field instead of the game.
            if (isTextWidgetActive()) {
                Log.i(KEYBOARD_TAG, "Ignoring native-mod keyboard request: Minecraft text box is active")
                return@runOnUiThread
            }
            previousInputFocus = currentFocus?.takeUnless { it === input }
            input.visibility = View.VISIBLE
            input.setText("")
            input.requestFocus()
            input.setSelection(0)

            val inputMethodManager =
                getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            inputMethodManager.restartInput(input)
            if (!inputMethodManager.showSoftInput(
                    input,
                    InputMethodManager.SHOW_IMPLICIT
                )
            ) {
                inputMethodManager.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
            }
        }
    }

    fun hideSoftKeyboard() {
        runOnUiThread {
            val input = preloaderTextInput ?: return@runOnUiThread
            // Not the mod's keyboard (it was never shown): do not close Minecraft's own keyboard.
            if (input.visibility != View.VISIBLE) return@runOnUiThread
            val inputMethodManager =
                getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            inputMethodManager.hideSoftInputFromWindow(input.windowToken, 0)
            input.clearFocus()
            input.visibility = View.GONE

            previousInputFocus
                ?.takeIf { it.isAttachedToWindow && it.visibility == View.VISIBLE }
                ?.requestFocus()
            previousInputFocus = null
        }
    }
}
