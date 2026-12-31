// A game on its separate screen (Shizuku), shown through frame generation in this activity
package com.yassernull.robiangameturbo.ui.activities.displayGame

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.FileObserver
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.display.DisplayFrameReport
import com.yassernull.robiangameturbo.core.display.GameDisplay
import com.yassernull.robiangameturbo.core.display.ScreenSize
import com.yassernull.robiangameturbo.core.display.TouchDelay
import com.yassernull.robiangameturbo.core.display.TouchMapper
import com.yassernull.robiangameturbo.core.display.TouchScale
import com.yassernull.robiangameturbo.core.display.screenRefreshRate
import com.yassernull.robiangameturbo.core.display.screenSize
import com.yassernull.robiangameturbo.core.display.viewOrientation
import com.yassernull.robiangameturbo.core.files.GameFiles
import com.yassernull.robiangameturbo.core.graphics.Upscaler
import com.yassernull.robiangameturbo.core.managers.LocaleManager
import com.yassernull.robiangameturbo.core.preferences.appConfigFile
import com.yassernull.robiangameturbo.core.preferences.readAppConfig
import com.yassernull.robiangameturbo.screen.TouchSensitivity
import com.yassernull.robiangameturbo.services.GameDisplayCodes
import com.yassernull.robiangameturbo.services.overlay.FloatingControls
import com.yassernull.robiangameturbo.services.overlay.FloatingControlsOwner
import top.niunaijun.blackbox.core.NativeCore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val TAG = "DisplayGame"

// How long the view may wait, as it goes away, for the screen to stop drawing into the frames it shows.
private const val STOP_WAIT_SECONDS = 3L

// How often the floating menu follows the game and the frame counts are written.
private const val MENU_REFRESH_MS = 500L
private const val REPORT_EVERY = 2

// Every five seconds the log gives the screen's rate and the frames in and out.
private const val LOG_EVERY = 10

/**
 * Opens the game on a separate screen Shizuku makes and shows that screen here, through frame
 * generation, full screen. Touches and keys go to the game.
 *
 * The screen follows this view: hidden (home, phone locked), its surface is taken away and the game
 * stops as with the phone's screen off; closed, the screen is released and the game moves to the
 * phone's screen with its session. The view does not restart on a turn (configChanges), so a
 * destroy is always a close.
 */
class DisplayGameActivity : ComponentActivity(), SurfaceHolder.Callback {
    private lateinit var game: String

    // Binder calls and the engine's start and stop run here, in order, off the main thread.
    private val worker = Executors.newSingleThreadExecutor()

    // Main thread: from the phone's screen to the call that sends a touch on.
    private val touchDelay = TouchDelay("sent")
    private val main = Handler(Looper.getMainLooper())
    private val mapper = TouchMapper()

    // Read on the main thread (touches); written on the worker.
    @Volatile private var touchScale = TouchScale(1f, 1f)
    @Volatile private var viewWidth = 0
    @Volatile private var phoneMaxHz = 0f

    // The worker's own.
    @Volatile private var screenId = -1
    private var screen: ScreenSize? = null
    private var launched = false

    // The hidden test screen's empty screen: the app's moving test picture on it, not the game,
    // whose settings it still uses.
    private var testPicture = false
    private var showing: Pair<Int, Int>? = null
    private var profileObserver: FileObserver? = null

    // The floating menu, a window of this activity over the game; and the frame counts it reads.
    private var controls: FloatingControls? = null
    private var cpuTuned = false
    private var refreshes = 0
    private lateinit var frameReport: DisplayFrameReport
    private val menuRefresher = object : Runnable {
        override fun run() {
            val shown = controls ?: return
            if (++refreshes % REPORT_EVERY == 0) {
                val stats = NativeCore.getDisplayGameStats()
                frameReport.write(stats)
                if (refreshes % LOG_EVERY == 0) logRates(stats)
            }
            shown.refresh(SystemClock.elapsedRealtime())
            if (controls != null) main.postDelayed(this, MENU_REFRESH_MS)
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        game = intent.getStringExtra(EXTRA_GAME).orEmpty()
        testPicture = intent.getBooleanExtra(EXTRA_TEST_PICTURE, false)
        if (game.isEmpty()) {
            finish()
            return
        }
        open = this
        requestedOrientation = viewOrientation(gameOrientation(game))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        val view = SurfaceView(this)
        view.holder.addCallback(this)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.setOnTouchListener { touched, event ->
            // Each move as it comes, not gathered into one per frame of this view (up to a refresh late).
            if (event.actionMasked == MotionEvent.ACTION_DOWN) touched.requestUnbufferedDispatch(event)
            forwardTouch(event)
        }
        setContentView(view)
        view.requestFocus()
        // Back belongs to the game: its menus use it. Home leaves the game, paused.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                forwardKeyPress(KeyEvent.KEYCODE_BACK)
            }
        })
        val phone = (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)
        phoneMaxHz = phone?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 0f
        NativeCore.setVirtualDisplayMaxRefreshRate(phoneMaxHz)
        phone?.let(::keepPhoneAtFastestRate)
        frameReport = DisplayFrameReport(this, game)
        applyProfile()
        followProfile()
    }

    /**
     * Asks the phone's screen for its fastest mode while this view is in front. The separate screen's
     * rate is a divisor of the rate the phone's screen runs at, as SurfaceFlinger rounds it, and a
     * phone that lowers its own screen to 60 (adaptive refresh) held the game there at 60; with the
     * game at the phone's rate, frame generation then had no refresh left to fill and made nothing.
     * The game cannot ask for this: its windows are on the other screen.
     */
    private fun keepPhoneAtFastestRate(phone: Display) {
        val current = phone.mode
        val fastest = phone.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .maxByOrNull { it.refreshRate } ?: return
        window.attributes = window.attributes.apply {
            preferredDisplayModeId = fastest.modeId
            preferredRefreshRate = fastest.refreshRate
            askLeastRate(this, fastest.refreshRate)
        }
        Log.i(TAG, "Phone screen asked for ${fastest.refreshRate} Hz (mode ${fastest.modeId})")
    }

    /**
     * Also as the least rate: a mode asked for alone let the phone drop to 60 after a few seconds.
     * LayoutParams.preferredMinDisplayRefreshRate is hidden from the SDK, so it is set by name; a
     * phone that refuses it keeps the mode alone.
     */
    private fun askLeastRate(attributes: WindowManager.LayoutParams, rate: Float) {
        runCatching {
            WindowManager.LayoutParams::class.java.getField("preferredMinDisplayRefreshRate").setFloat(attributes, rate)
        }.onFailure { Log.w(TAG, "Could not ask the phone for a least rate", it) }
    }

    override fun onResume() {
        super.onResume()
        // The menu's windows hang on this activity's window, which has its token once it is attached.
        window.decorView.post { showMenu() }
    }

    override fun onPause() {
        hideMenu()
        super.onPause()
    }

    private fun showMenu() {
        if (controls != null || isFinishing) return
        val token = window.decorView.windowToken ?: return
        controls = FloatingControls(this, MenuOwner(token)).also {
            // The game's CPU settings, once (they need root and change the phone, not the game).
            if (!cpuTuned) it.tuneCpu()
            cpuTuned = true
        }
        main.post(menuRefresher)
    }

    /**
     * The separate screen's rate as Android runs it (the game on it is paced by it), the game's frames
     * that reached the reader, the frames generated and the phone screen's rate. Generated frames
     * above the phone's rate are merged into its refreshes by frame blending; the presenter's own
     * FrameGen lines tell how many came on their refresh.
     */
    private fun logRates(stats: IntArray?) {
        if (stats == null || stats.size < 4 || screenId < 0) return
        val displays = getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val screenRate = displays?.getDisplay(screenId)?.refreshRate ?: 0f
        val phoneRate = displays?.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f
        val shown = if (stats[2] >= 0) ", ${stats[2]} shown" else ""
        Log.i(TAG, "Rates: screen $screenId at $screenRate Hz, game ${stats[0]} fps into the reader, ${stats[1]} generated$shown, phone at $phoneRate Hz")
        touchDelay.report()?.let { Log.i(TAG, it) }
    }

    private fun hideMenu() {
        main.removeCallbacks(menuRefresher)
        controls?.close()
        controls = null
    }

    /** The floating menu as a window of this activity: no permission to draw over other apps needed. */
    private inner class MenuOwner(override val windowToken: IBinder) : FloatingControlsOwner {
        override val windowType = WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL
        override val game: String get() = this@DisplayGameActivity.game
        override val virtualMode = false
        override val patched = false
        override val displayMode = true

        override fun translated(context: Context): Context = LocaleManager.wrap(context)

        override fun sessionLog() = ""

        // Nothing runs inside the game, so it has no switches or logs of its own.
        override fun gameFiles(): GameFiles? = null

        override fun failed() = hideMenu()
    }

    override fun onDestroy() {
        hideMenu()
        if (::frameReport.isInitialized) frameReport.remove()
        profileObserver?.stopWatching()
        if (::game.isInitialized && game.isNotEmpty()) {
            closing = worker.submit {
                runCatching { GameDisplay.current()?.setSurface(null) }
                NativeCore.stopDisplayGame()
                GameDisplay.stop()
            }
        }
        if (open === this) open = null
        worker.shutdown()
        super.onDestroy()
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val output = holder.surface
        if (width <= 0 || height <= 0 || !output.isValid) return
        viewWidth = width
        worker.execute { show(output, width, height) }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // The frames shown into this surface must stop before it goes: the screen first, then the engine.
        runCatching {
            worker.submit {
                runCatching { GameDisplay.current()?.setSurface(null) }
                NativeCore.stopDisplayGame()
                showing = null
            }.get(STOP_WAIT_SECONDS, TimeUnit.SECONDS)
        }.onFailure { Log.w(TAG, "The screen did not stop in time", it) }
    }

    /** Worker: starts the engine on [output] and points the screen at it, making and opening it the first time. */
    private fun show(output: Surface, width: Int, height: Int) {
        if (showing == width to height) return
        val service = GameDisplay.connect(this) ?: return fail(R.string.display_error_shizuku)
        try {
            if (screenId >= 0) service.setSurface(null)
            val profile = readAppConfig(this, game)
            val size = screenSize(width, height, resources.displayMetrics.densityDpi, profile.getProperty("SCREEN_RESOLUTION"))
            val upscaler = Upscaler.mode(profile.getProperty(Upscaler.KEY))
            val reader = NativeCore.startDisplayGame(output, size.width, size.height, upscaler, width, height)
                ?: return fail(R.string.display_error_frames)
            if (screenId < 0) {
                // The screen's rate paces the game: its frame cap, or the phone's fastest rate.
                val rate = screenRefreshRate(profile.getProperty("GAME_FPS"), phoneMaxHz)
                val id = service.createDisplay(reader, size.width, size.height, size.dpi, rate, GameDisplay.runsAsRoot())
                if (id < 0) return fail(if (id == GameDisplayCodes.UNSUPPORTED) R.string.display_error_android else R.string.display_error_screen)
                screenId = id
                Log.i(TAG, "Screen $id for $game: ${service.describe()}")
            } else {
                if (size != screen) service.resize(size.width, size.height, size.dpi)
                service.setSurface(reader)
            }
            screen = size
            showing = width to height
            touchScale = TouchScale.of(width, height, size.width, size.height)
            if (!launched) {
                val started = if (testPicture) {
                    service.launchActivity(packageName, VirtualScreenTestActivity::class.java.name)
                } else {
                    service.launch(game)
                }
                if (started < 0) return fail(R.string.home_cannot_launch)
                launched = true
            }
        } catch (error: RemoteException) {
            Log.w(TAG, "The screen service stopped", error)
            fail(R.string.display_error_shizuku)
        }
    }

    /** Worker: tells the player why and closes; the game, if it was opened, moves to the phone's screen. */
    private fun fail(@StringRes message: Int) {
        main.post {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun forwardTouch(event: MotionEvent): Boolean {
        val service = GameDisplay.current() ?: return true
        touchDelay.add(event)
        val mapped = mapper.map(event, viewWidth, touchScale)
        try {
            service.injectMotion(mapped)
        } catch (_: RemoteException) {
            // The service stopped; show() closes the view on its next call.
        } finally {
            mapped.recycle()
        }
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (forwards(event.keyCode)) {
            runCatching { GameDisplay.current()?.injectKey(event) }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        // Gamepad sticks: the game's screen has no focus on the phone's own.
        if ((event.source and InputDevice.SOURCE_CLASS_JOYSTICK) == 0) return super.dispatchGenericMotionEvent(event)
        runCatching { GameDisplay.current()?.injectMotion(event) }
        return true
    }

    private fun forwardKeyPress(code: Int) {
        val service = GameDisplay.current() ?: return
        val now = SystemClock.uptimeMillis()
        runCatching {
            service.injectKey(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
            service.injectKey(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
        }
    }

    /** Volume, power and the like stay the phone's; back comes through the back callback. */
    private fun forwards(code: Int): Boolean = when (code) {
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH, KeyEvent.KEYCODE_BACK,
        -> false
        else -> true
    }

    /** The game's settings apply to the engine in this process, as they are now and as they change. */
    private fun applyProfile() {
        val file = appConfigFile(this, game)
        val text = runCatching { file.readText() }.getOrDefault("")
        NativeCore.applyVirtualConfig(text)
        mapper.adjustment = TouchSensitivity.adjustment(
            readAppConfig(this, game).getProperty(TouchSensitivity.KEY),
        )
    }

    private fun followProfile() {
        val dir = appConfigFile(this, game).parentFile ?: return
        dir.mkdirs()
        val events = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO
        val written: (String?) -> Unit = { name -> if (name == game) main.post { applyProfile() } }
        val observer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(dir, events) {
                override fun onEvent(event: Int, path: String?) = written(path)
            }
        } else {
            @Suppress("DEPRECATION")
            object : FileObserver(dir.path, events) {
                override fun onEvent(event: Int, path: String?) = written(path)
            }
        }
        observer.startWatching()
        profileObserver = observer
    }

    /** What the game's launcher activity asks for (ActivityInfo.screenOrientation). */
    private fun gameOrientation(packageName: String): Int = runCatching {
        val component = packageManager.getLaunchIntentForPackage(packageName)?.component ?: return@runCatching ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        packageManager.getActivityInfo(component, 0).screenOrientation
    }.getOrDefault(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)

    companion object {
        private const val EXTRA_GAME = "game"
        private const val EXTRA_TEST_PICTURE = "test_picture"
        private const val CLOSE_WAIT_MS = 3000L

        // Main thread: the separate screen still open, if any, and its engine's stop as it closes.
        @Volatile private var open: DisplayGameActivity? = null
        @Volatile private var closing: java.util.concurrent.Future<*>? = null

        /**
         * Main thread. Ends a separate screen still open, even in the background, as if the player
         * closed it: its screen holds the game's task, and its engine is the one the app has.
         */
        fun closeOpen(): Boolean {
            val shown = open ?: return closing?.isDone == false
            shown.finishAndRemoveTask()
            return true
        }

        /** Off the main thread. Waits for the separate screen that closeOpen ended to stop, at most a few seconds. */
        fun awaitClosed() {
            val until = SystemClock.uptimeMillis() + CLOSE_WAIT_MS
            while (open != null && SystemClock.uptimeMillis() < until) SystemClock.sleep(50)
            runCatching { closing?.get(maxOf(0L, until - SystemClock.uptimeMillis()), TimeUnit.MILLISECONDS) }
            // Gone with the activity already, or left from a session that ended badly.
            GameDisplay.stop()
        }

        /**
         * The separate screen with the app's moving test picture on it in place of a game, and
         * [settings]' frame generation and menu: for the hidden test screen.
         */
        fun testIntent(context: Context, settings: String): Intent = intent(context, settings).putExtra(EXTRA_TEST_PICTURE, true)

        fun intent(context: Context, game: String): Intent = Intent(context, DisplayGameActivity::class.java)
            .putExtra(EXTRA_GAME, game)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
