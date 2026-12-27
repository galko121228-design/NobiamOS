package org.levimc.launcher.core.minecraft

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.AssetManager
import android.graphics.Color
import android.os.Bundle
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
import org.levimc.launcher.core.mods.inbuilt.nativemod.AutoClickerMod
import org.levimc.launcher.core.mods.inbuilt.nativemod.AutoTotemMod
import org.levimc.launcher.core.mods.inbuilt.nativemod.ChunkBordersMod
import org.levimc.launcher.core.mods.inbuilt.nativemod.DeathPointMod
import org.levimc.launcher.core.mods.inbuilt.nativemod.FpsMod
import org.levimc.launcher.core.mods.inbuilt.nativemod.EspMod
import org.levimc.launcher.core.mods.inbuilt.nativemod.FriendsMod
import org.levimc.launcher.core.mods.inbuilt.nativemod.FullbrightMod
import org.levimc.launcher.core.mods.inbuilt.nativemod.NametagMod
import org.levimc.launcher.core.mods.inbuilt.nativemod.NoRenderMod
import org.levimc.launcher.core.mods.inbuilt.nativemod.ViewModelMod
import org.levimc.launcher.core.mods.inbuilt.manager.InbuiltModManager
import org.levimc.launcher.core.mods.inbuilt.model.ModIds
import org.levimc.launcher.core.mods.inbuilt.overlay.InbuiltOverlayManager
import org.levimc.launcher.core.mods.inbuilt.overlay.DeathPointOverlay
import org.levimc.launcher.core.mods.inbuilt.overlay.EspOverlay
import org.levimc.launcher.core.mods.inbuilt.overlay.FriendsOverlay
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
    private var espOverlay: EspOverlay? = null
    private var friendsOverlay: FriendsOverlay? = null
    private var deathPointOverlay: DeathPointOverlay? = null
    private var normalExitPrepared = false
    private var normalExitRestartScheduled = false
    private var gameRuntimeStarted = false
    private var preloaderTextInput: PreloaderTextInput? = null
    private var previousInputFocus: View? = null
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
        AutoTotemMod.setEnabled(false)
        NoRenderMod.setEnabled(false)
        EspMod.setEnabled(false)
        espOverlay?.hide()
        FriendsMod.setEnabled(false)
        friendsOverlay?.hide()
        DeathPointMod.setEnabled(false)
        deathPointOverlay?.hide()
        ViewModelMod.setEnabled(false)
        ChunkBordersMod.setEnabled(false)
        AutoClickerMod.setArmed(false)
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
        // Floating LOG button (own-app logcat, no PC/root): shown over the game while resumed.
        if (!isFinishing && !isDestroyed) {
            LogPanel.show(this)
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
        applyAutoTotemPreference()
        applyAutoClickerPreference()
        applyNoRenderPreference()
        applyEspPreference()
        applyFriendsPreference()
        applyDeathPointPreference()
        applyViewModelPreference()
        applyChunkBordersPreference()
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

    fun applyNoRenderPreference() {
        if (isFinishing || isDestroyed) return
        val manager = InbuiltModManager.getInstance(this)
        val enabled = manager.isModMenuEnabled &&
            manager.resolveInbuiltModEnabled(ModIds.NO_RENDER, false)
        NoRenderMod.setEnabled(enabled)
    }

    fun applyEspPreference() {
        if (isFinishing || isDestroyed) return
        val manager = InbuiltModManager.getInstance(this)
        val espEnabled = manager.isModMenuEnabled &&
            manager.resolveInbuiltModEnabled(ModIds.ESP, false)
        EspMod.setEnabled(espEnabled)
        val overlay = espOverlay
        if (espEnabled && MinecraftVersionCompatibility.hasEspProfile()) {
            ensureEspOverlay()
        } else {
            overlay?.hide()
        }
    }

    fun applyFriendsPreference() {
        if (isFinishing || isDestroyed) return
        val manager = InbuiltModManager.getInstance(this)
        val friendsEnabled = manager.isModMenuEnabled &&
            manager.resolveInbuiltModEnabled(ModIds.FRIENDS, false)
        // Friends is its own native hook module (FriendsMod -> friends.cpp):
        // it highlights only the listed nicknames, independently of ESP.
        FriendsMod.setFriends(manager.friends)
        FriendsMod.setEnabled(friendsEnabled)
        val friendsView = friendsOverlay
        if (friendsEnabled && MinecraftVersionCompatibility.hasEspProfile()) {
            ensureFriendsOverlay()
        } else {
            friendsView?.hide()
        }
    }

    /**
     * Friends overlay: a full-screen passive window that draws the green frame,
     * nickname and badge of the players on the friends list (see [FriendsMod]).
     */
    private fun ensureFriendsOverlay() {
        if (isFinishing || isDestroyed) return
        if (!MinecraftVersionCompatibility.hasEspProfile()) return
        val surface = mSurfaceView ?: window.decorView
        val overlay = friendsOverlay ?: FriendsOverlay(this, surface) {
            isKeyboardInputActive()
        }.also { friendsOverlay = it }
        overlay.setGameSurface(surface)
        overlay.setActive(true)
        overlay.show()
    }

    fun applyDeathPointPreference() {
        if (isFinishing || isDestroyed) return
        val manager = InbuiltModManager.getInstance(this)
        val enabled = manager.isModMenuEnabled &&
            manager.resolveInbuiltModEnabled(ModIds.DEATH_POINT, false)
        DeathPointMod.setEnabled(enabled)
        val overlay = deathPointOverlay
        if (enabled && MinecraftVersionCompatibility.hasDeathPointProfile()) {
            ensureDeathPointOverlay()
        } else {
            overlay?.hide()
        }
    }

    fun applyViewModelPreference() {
        if (isFinishing || isDestroyed) return
        val manager = InbuiltModManager.getInstance(this)
        val enabled = manager.isModMenuEnabled &&
            manager.resolveInbuiltModEnabled(ModIds.VIEW_MODEL, false)
        // View Model: first-person hand / item transform (ViewModelMod -> viewmodel.cpp).
        // Local render only; parameters are pushed as lock-free atomics.
        ViewModelMod.syncParams(manager)
        ViewModelMod.setEnabled(enabled)
    }

    fun applyChunkBordersPreference() {
        if (isFinishing || isDestroyed) return
        val manager = InbuiltModManager.getInstance(this)
        val enabled = manager.isModMenuEnabled &&
            manager.resolveInbuiltModEnabled(ModIds.CHUNK_BORDERS, false)
        // Chunk Borders: world-space chunk boundary lines (ChunkBordersMod -> chunkborders.cpp).
        // Local render only; parameters are pushed as lock-free atomics.
        ChunkBordersMod.syncParams(manager)
        ChunkBordersMod.setEnabled(enabled)
    }

    fun applyAutoTotemPreference() {
        if (isFinishing || isDestroyed) return
        val manager = InbuiltModManager.getInstance(this)
        val enabled = manager.isModMenuEnabled &&
            manager.resolveInbuiltModEnabled(ModIds.AUTO_TOTEM, false)
        AutoTotemMod.setEnabled(enabled)
    }

    fun applyAutoClickerPreference() {
        if (isFinishing || isDestroyed) return
        val manager = InbuiltModManager.getInstance(this)
        val enabled = manager.isModMenuEnabled &&
            manager.resolveInbuiltModEnabled(ModIds.AUTO_CLICKER, false)
        // The menu switch only controls whether the floating toggle button
        // exists; the runtime armed state belongs to that button. Installing
        // the native hook and syncing the range is safe at any time; turning
        // the module off always force-disarms the engine (fail closed).
        if (enabled) {
            AutoClickerMod.ensureHookAsync()
        }
        AutoClickerMod.syncRange(manager)
        if (!enabled) {
            AutoClickerMod.setArmed(false)
        }
    }

    /**
     * True while Minecraft expects text input: either the game's own text widget or the
     * preloader IME target is visible. The nametag overlay uses this to stop covering the
     * input method, whose touches would otherwise be dropped as untrusted on Android 12+.
     */
    fun isKeyboardInputActive(): Boolean =
        isTextWidgetActive() || preloaderTextInput?.visibility == View.VISIBLE

    /**
     * Nametag icon: always on for supported builds, independent of the in-game mod menu and
     * without a menu entry. The hook installs asynchronously through [NametagMod]; the overlay
     * stays empty until the native side reports the local player's rendered name tag.
     */
    private fun ensureNametag() {
        if (isFinishing || isDestroyed) return
        if (!MinecraftVersionCompatibility.hasNametagProfile()) return
        val surface = mSurfaceView ?: window.decorView
        val overlay = nametagOverlay ?: NametagOverlay(this, surface) {
            isKeyboardInputActive()
        }.also { nametagOverlay = it }
        overlay.setGameSurface(surface)
        overlay.show()
        overlay.setActive(true)
        NametagMod.setEnabled(true)
    }

    /**
     * ESP overlay: a full-screen passive window that draws other players'
     * nickname, armor and body box (see [EspMod]). Created and shown only
     * while the ESP preference is on; the hook installs asynchronously and
     * the overlay stays empty until the native side reports entries.
     */
    private fun ensureEspOverlay() {
        if (isFinishing || isDestroyed) return
        if (!MinecraftVersionCompatibility.hasEspProfile()) return
        val surface = mSurfaceView ?: window.decorView
        val overlay = espOverlay ?: EspOverlay(this, surface) {
            isKeyboardInputActive()
        }.also { espOverlay = it }
        overlay.setGameSurface(surface)
        overlay.setActive(true)
        overlay.show()
    }

    /**
     * DeathPoint overlay: a full-screen passive window that draws the last
     * death marker (skull, direction arrow, distance in blocks). Created and
     * shown only while the DeathPoint preference is on; the hooks install
     * asynchronously and the overlay stays empty until the native side has a
     * recorded death.
     */
    private fun ensureDeathPointOverlay() {
        if (isFinishing || isDestroyed) return
        if (!MinecraftVersionCompatibility.hasDeathPointProfile()) return
        val surface = mSurfaceView ?: window.decorView
        val overlay = deathPointOverlay ?: DeathPointOverlay(this, surface) {
            isKeyboardInputActive()
        }.also { deathPointOverlay = it }
        overlay.setGameSurface(surface)
        overlay.setActive(true)
        overlay.show()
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
        // Raw edges are observed first so the CPS tracker still sees attack presses that
        // Freelook, the preloader or the virtual cursor may consume below, without changing
        // any consumption decision.
        overlayManager?.observeTouchEvent(event)

        // While Freelook is active its drags orbit the render camera and must
        // not reach the game, otherwise the player's real rotation changes too.
        if (overlayManager?.isFreelookActive() == true &&
            overlayManager?.handleTouchEvent(event) == true) {
            return true
        }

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
        AutoTotemMod.setEnabled(false)
        NoRenderMod.setEnabled(false)
        ViewModelMod.setEnabled(false)
        ChunkBordersMod.setEnabled(false)
        // Stop the Auto Clicker completely while the game is not in the
        // foreground: disarm (runtime, fail closed) - the gate also drops via
        // setResumed(false) below.
        AutoClickerMod.setArmed(false)
        overlayManager?.setResumed(false)
        nametagOverlay?.setActive(false)
        espOverlay?.setActive(false)
        friendsOverlay?.setActive(false)
        deathPointOverlay?.setActive(false)
        val shouldRestartAfterNormalExit = shouldRestartAfterNormalExit()
        if (shouldRestartAfterNormalExit) {
            ModManager.disableAndUnloadLoadedMods()
            prepareNormalExitCleanup()
            scheduleNormalExitProcessRestart()
        }
        LogPanel.hide()
        MinecraftActivityState.onPaused(this)
        super.onPause()
    }

    override fun onDestroy() {
        ModManager.disableAndUnloadLoadedMods()

        val shouldPrepareNormalExit = shouldRestartAfterNormalExit()
        if (shouldPrepareNormalExit) {
            prepareNormalExitCleanup()
        }

        preloaderTextInput = null
        previousInputFocus = null
        PreloaderInput.clearActivity()
        MinecraftActivityState.onDestroyed(this)
        MinecraftLaunchSession.clear()
        stopInbuiltModServices()
        LogPanel.hide()
        nametagOverlay?.hide()
        nametagOverlay = null
        NametagMod.setEnabled(false)
        espOverlay?.hide()
        espOverlay = null
        EspMod.setEnabled(false)
        friendsOverlay?.hide()
        friendsOverlay = null
        FriendsMod.setEnabled(false)
        deathPointOverlay?.hide()
        deathPointOverlay = null
        DeathPointMod.setEnabled(false)
        ViewModelMod.setEnabled(false)
        ChunkBordersMod.setEnabled(false)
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

    fun showSoftKeyboard() {
        runOnUiThread {
            val input = preloaderTextInput ?: return@runOnUiThread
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
