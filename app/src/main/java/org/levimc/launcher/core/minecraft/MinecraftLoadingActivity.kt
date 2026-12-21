package org.levimc.launcher.core.minecraft

import android.animation.ValueAnimator
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.ViewTreeObserver
import android.widget.Button
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.content.ContextCompat
import org.levimc.launcher.R
import org.levimc.launcher.ui.activities.BaseActivity
import org.levimc.launcher.ui.dialogs.CustomAlertDialog
import org.levimc.launcher.ui.views.HubScene
import org.levimc.launcher.ui.views.HubStage
import org.levimc.launcher.util.PersonalizationManager
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MinecraftLoadingActivity : BaseActivity(), MinecraftRuntimePreparer.ProgressListener {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private lateinit var progressBar: ProgressBar
    private lateinit var statusView: TextView
    private lateinit var percentView: TextView
    private lateinit var detailView: TextView
    private lateinit var logView: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var logCountView: TextView
    private lateinit var returnButton: Button
    private lateinit var trace: LaunchTrace

    @Volatile
    private var returningToLauncher = false
    private var preparingStarted = false
    private var enteringGame = false
    private var progressAnimator: ValueAnimator? = null
    private var currentProgress = 0
    private var lastLogMessage: String? = null
    private val visibleLogMessages = ArrayDeque<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        trace = LaunchTrace.ensure(intent)
        trace.mark("MinecraftLoadingActivity onCreate")
        val launchVertically = applyLaunchOrientation()
        hideSystemUi()
        window.decorView.setOnSystemUiVisibilityChangeListener {
            window.decorView.post { hideSystemUi() }
        }
        val content = layoutInflater.inflate(
            if (launchVertically) R.layout.activity_minecraft_loading_portrait
            else R.layout.activity_minecraft_loading,
            null
        )
        if (PersonalizationManager(this).hasBackgroundImage()) {
            // The user's own wallpaper replaces the hub sky, like on every other screen.
            content.findViewById<View>(R.id.hub_scene)?.visibility = View.GONE
            content.background = null
        }
        if (launchVertically) {
            // Portrait is laid out in dp, so the glass corner radius is given in dp as well.
            val radius = resources.displayMetrics.density * GLASS_RADIUS_DP
            for (id in intArrayOf(R.id.minecraftLaunchHeroCard, R.id.minecraftLaunchLogCard)) {
                (content.findViewById<View>(id) as? HubScene.Glass)?.radius = radius
            }
            setContentView(content)
        } else {
            // Landscape uses the shared 1610x720 hub grid.
            setContentView(HubStage(this, content))
        }
        hideSystemUi()

        progressBar = findViewById(R.id.minecraftLaunchProgress)
        statusView = findViewById(R.id.minecraftLaunchStatus)
        percentView = findViewById(R.id.minecraftLaunchPercent)
        detailView = findViewById(R.id.minecraftLaunchDetail)
        logView = findViewById(R.id.minecraftLaunchLog)
        logScroll = findViewById(R.id.minecraftLaunchLogScroll)
        logCountView = findViewById(R.id.minecraftLaunchLogCount)
        bindVersionChip()
        returnButton = findViewById(R.id.minecraftLaunchReturn)

        returnButton.setOnClickListener {
            appendLog("Returning to launcher")
            returnToLauncher()
        }

        applyLaunchTheme()

        MinecraftLaunchSession.clear()
        trace.milestone("Launch screen ready")
        appendLog("Preparing launch")
        appendLog("Preparing game files")
        startPreparingAfterFirstDraw()
    }

    override fun shouldSkipNavBar(): Boolean = true

    override fun onResume() {
        super.onResume()
        hideSystemUi()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            hideSystemUi()
        }
    }

    private fun startPreparingAfterFirstDraw() {
        val content = window.decorView
        content.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (content.viewTreeObserver.isAlive) {
                    content.viewTreeObserver.removeOnPreDrawListener(this)
                }
                content.post {
                    hideSystemUi()
                    startPreparingOnce("loading first frame drawn")
                }
                return true
            }
        })
        content.postDelayed({
            hideSystemUi()
            startPreparingOnce("loading first frame fallback")
        }, FIRST_FRAME_FALLBACK_MS)
    }

    private fun startPreparingOnce(reason: String) {
        if (preparingStarted) return
        preparingStarted = true
        trace.milestone("Runtime preparation continuing")
        appendLog("Preparing game")
        startPreparing()
    }

    /** Locks portrait when the version launches vertically; returns whether it did. */
    private fun applyLaunchOrientation(): Boolean {
        val version = MinecraftRuntimePreparer.resolveGameVersion(intent)
        val launchVertically = version?.launchVertically
            ?: intent.getBooleanExtra("LAUNCH_VERTICALLY", false)
        if (launchVertically) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        return launchVertically
    }

    private fun startPreparing() {
        executor.execute {
            try {
                val gameIntent = Intent(intent).apply {
                    setClass(this@MinecraftLoadingActivity, MinecraftActivity::class.java)
                }
                val preparedRuntime = MinecraftRuntimePreparer.prepare(this, gameIntent, this)
                MinecraftLaunchSession.setPreparedRuntime(preparedRuntime)

                mainHandler.post {
                    if (returningToLauncher || isFinishing || isDestroyed) return@post
                    updateProgress(100, getString(R.string.minecraft_loading_complete), getString(R.string.minecraft_loading_entering_game))
                    trace.milestone("Entering game")
                    appendLog("Entering Minecraft")
                    showSkippedIncompatibleModsIfNeeded(preparedRuntime, gameIntent)
                }
            } catch (throwable: Throwable) {
                mainHandler.post {
                    showFailure(throwable)
                }
            }
        }
    }

    override fun onProgress(progress: Int, status: String, detail: String?) {
        mainHandler.post {
            updateProgress(progress, status, detail)
        }
    }

    override fun onLog(message: String) {
        mainHandler.post {
            appendLog(message)
        }
    }

    private fun updateProgress(progress: Int, status: String, detail: String?) {
        if (isFinishing || isDestroyed) return
        animateProgressTo(progress.coerceIn(0, 100))
        statusView.text = status
        detailView.text = detail.orEmpty()
    }

    private fun appendLog(message: String) {
        if (isFinishing || isDestroyed) return
        if (message == lastLogMessage) return
        val timestamp = timeFormat.format(Date())
        lastLogMessage = message
        visibleLogMessages.addLast("[$timestamp] ${trace.formatForUi(message)}")
        while (visibleLogMessages.size > MAX_VISIBLE_LOG_LINES) {
            visibleLogMessages.removeFirst()
        }
        renderLog()
        logScroll.post {
            logScroll.fullScroll(ScrollView.FOCUS_DOWN)
        }
    }

    /** Draws the visible lines, dimming the leading "[HH:mm:ss]" so the messages stand out. */
    private fun renderLog() {
        val dim = ContextCompat.getColor(this, R.color.log_timestamp)
        val accent = accentColor()
        val text = SpannableStringBuilder()
        var first = true
        for (line in visibleLogMessages) {
            if (!first) text.append('\n')
            first = false
            val start = text.length
            text.append(line)
            val stampEnd = (start + TIMESTAMP_LENGTH).coerceAtMost(text.length)
            text.setSpan(ForegroundColorSpan(dim), start, stampEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        // A small accent caret after the last line shows that the log is live.
        val caret = text.length
        text.append(" \u258C")
        text.setSpan(ForegroundColorSpan(accent), caret, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        logView.text = text
        val lines = visibleLogMessages.size
        logCountView.text = resources.getQuantityString(R.plurals.minecraft_loading_log_lines, lines, lines)
    }

    /** Shows the Minecraft version being launched, when the intent carries one. */
    private fun bindVersionChip() {
        val chip = findViewById<TextView>(R.id.minecraftLaunchVersion)
        val versionCode = MinecraftRuntimePreparer.resolveGameVersion(intent)?.versionCode
        if (versionCode.isNullOrBlank()) {
            chip.visibility = View.GONE
        } else {
            chip.text = getString(R.string.minecraft_loading_version, versionCode)
        }
    }

    private fun accentColor(): Int {
        val configured = PersonalizationManager(this).getAccentColor()
        return if (configured != 0) configured else ContextCompat.getColor(this, R.color.primary)
    }

    private fun showFailure(throwable: Throwable) {
        if (isFinishing || isDestroyed) return
        val message = throwable.message ?: throwable.javaClass.simpleName
        updateProgress(100, getString(R.string.minecraft_loading_failed), null)
        detailView.visibility = View.GONE
        trace.error("Launch failed", message)
        appendLog("Launch failed")
        appendLog(message)
        returnButton.visibility = View.VISIBLE
    }

    private fun animateProgressTo(targetProgress: Int) {
        if (progressBar.progress == targetProgress) return
        progressAnimator?.cancel()
        progressAnimator = ValueAnimator.ofInt(currentProgress, targetProgress).apply {
            duration = PROGRESS_ANIMATION_MS
            addUpdateListener { animator ->
                currentProgress = animator.animatedValue as Int
                progressBar.progress = currentProgress
                percentView.text = "$currentProgress%"
            }
            start()
        }
    }

    private fun applyLaunchTheme() {
        // The hero card, pill, glow, Launch button and accent texts use shared palette colours,
        // which BaseActivity already re-tints for a custom accent. Only the progress bar and the
        // detail line need tinting here.
        val configuredAccent = PersonalizationManager(this).getAccentColor()
        val accent = if (configuredAccent != 0) configuredAccent else ContextCompat.getColor(this, R.color.primary)
        val accentTint = ColorStateList.valueOf(accent)
        val secondaryText = ContextCompat.getColor(this, R.color.text_secondary)

        progressBar.progressTintList = accentTint
        progressBar.indeterminateTintList = accentTint
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            progressBar.progressDrawable?.colorFilter = null
        }

        detailView.setTextColor(blendColors(secondaryText, accent, 0.18f))
    }

    private fun withAlpha(color: Int, alpha: Int): Int {
        return Color.argb(
            alpha.coerceIn(0, 255),
            Color.red(color),
            Color.green(color),
            Color.blue(color)
        )
    }

    private fun blendColors(from: Int, to: Int, ratio: Float): Int {
        val boundedRatio = ratio.coerceIn(0f, 1f)
        val inverse = 1f - boundedRatio
        return Color.rgb(
            (Color.red(from) * inverse + Color.red(to) * boundedRatio).toInt(),
            (Color.green(from) * inverse + Color.green(to) * boundedRatio).toInt(),
            (Color.blue(from) * inverse + Color.blue(to) * boundedRatio).toInt()
        )
    }

    private fun transitionToGame(gameIntent: Intent) {
        if (enteringGame) return
        enteringGame = true

        if (returningToLauncher || isFinishing || isDestroyed) return
        startActivity(gameIntent)
        overridePendingTransition(0, 0)
        finish()
        overridePendingTransition(0, 0)
    }

    private fun showSkippedIncompatibleModsIfNeeded(
        preparedRuntime: MinecraftRuntimePreparer.PreparedRuntime,
        gameIntent: Intent
    ) {
        val skippedMods = preparedRuntime.skippedIncompatibleMods
        if (skippedMods.isEmpty()) {
            transitionToGame(gameIntent)
            return
        }

        val minecraftVersion = preparedRuntime.version?.versionCode
            ?.takeIf { it.isNotBlank() }
            ?: getString(R.string.minecraft)
        val modList = skippedMods.joinToString(separator = "\n") { "- $it" }
        val dialog = CustomAlertDialog(this)
            .setTitleText(getString(R.string.dialog_title_incompatible_mods))
            .setMessage(getString(R.string.dialog_message_incompatible_mods, minecraftVersion, modList))
            .setBlurBackground(true)
            .setPositiveButton(getString(R.string.dialog_positive_ok)) {
                transitionToGame(gameIntent)
            }
        dialog.setCancelable(false)
        dialog.show()
    }

    override fun onBackPressed() {
        appendLog("Returning to launcher")
        returnToLauncher()
    }

    private fun returnToLauncher() {
        if (returningToLauncher) return
        returningToLauncher = true

        MinecraftLaunchSession.clear()
        MinecraftProcessRestarter.restartLauncherAfterMinecraftExit(this)
        finish()
    }

    override fun onDestroy() {
        progressAnimator?.cancel()
        executor.shutdownNow()
        super.onDestroy()
    }

    private fun hideSystemUi() {
        val decorView = window.decorView

        window.addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
            decorView.windowInsetsController?.let { controller ->
                controller.systemBarsBehavior =
                    WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            }
        }

        decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
    }

    private companion object {
        private const val FIRST_FRAME_FALLBACK_MS = 240L
        private const val PROGRESS_ANIMATION_MS = 140L
        private const val GLASS_RADIUS_DP = 28f
        private const val MAX_VISIBLE_LOG_LINES = 48
        private const val TIMESTAMP_LENGTH = 10 // "[HH:mm:ss]"
    }
}
