package com.yassernull.robiangameturbo.services

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.yassernull.robiangameturbo.core.display.ProfileFollower
import com.yassernull.robiangameturbo.core.display.ScreenSize
import com.yassernull.robiangameturbo.core.display.screenSize
import com.yassernull.robiangameturbo.core.graphics.Upscaler
import com.yassernull.robiangameturbo.core.managers.LocaleManager
import com.yassernull.robiangameturbo.core.preferences.readAppConfig
import top.niunaijun.blackbox.core.NativeCore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Frame generation over the game: a window over the whole phone screen that shows the engine's
 * frames of the captured game (OverlayCaptureService). It takes no touch and no focus, so touches
 * and keys go to the game itself, which stays the app in front. Its type, TYPE_ACCESSIBILITY_OVERLAY,
 * is why it is an accessibility service: Android 12 and later let touches pass through a window
 * over another app only for such windows (or nearly transparent ones). It reads nothing on the
 * screen and handles no accessibility event.
 */
class OverlayGameService : AccessibilityService(), SurfaceHolder.Callback {
    private val main = Handler(Looper.getMainLooper())

    // The engine's start and stop run here, in order, off the main thread.
    private val worker = Executors.newSingleThreadExecutor()

    private var view: SurfaceView? = null
    private var game = ""
    private var profile: ProfileFollower? = null

    // Main thread: gets the surface the capture draws into, and its size; null once it stopped.
    private var onReader: ((Surface?, ScreenSize?) -> Unit)? = null

    // The worker's own.
    @Volatile private var showing: Pair<Int, Int>? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        current = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        close()
        if (current === this) current = null
        worker.shutdown()
        super.onDestroy()
    }

    /**
     * Main thread. Covers the screen with the frames generated for [game]; [reader] gets the surface
     * the capture is to draw into whenever the window's surface is ready, and null before it goes.
     */
    internal fun show(game: String, reader: (Surface?, ScreenSize?) -> Unit) {
        close()
        this.game = game
        onReader = reader
        profile = ProfileFollower(this, game).also { it.start() }
        val phone = (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)
        NativeCore.setVirtualDisplayMaxRefreshRate(phone?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 0f)
        val surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(this)
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_FULLSCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.OPAQUE,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0
            }
            phone?.let { fastest(it) }?.let { mode ->
                // The phone's fastest rate while frames are shown over the game.
                preferredDisplayModeId = mode.modeId
                preferredRefreshRate = mode.refreshRate
            }
        }
        val windows = getSystemService(WINDOW_SERVICE) as WindowManager
        runCatching { windows.addView(surfaceView, params) }
            .onSuccess { view = surfaceView }
            .onFailure {
                Log.e(TAG, "Could not show frames over the game", it)
                close()
            }
    }

    /** Main thread. The game is out of sight (another app, the home screen): its frames go, the engine stops. */
    fun setShown(shown: Boolean) {
        view?.visibility = if (shown) View.VISIBLE else View.GONE
    }

    /** Main thread. Takes the window away and stops the engine. */
    fun close() {
        val shown = view
        view = null
        profile?.stop()
        profile = null
        if (shown != null) {
            runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeViewImmediate(shown) }
        }
        onReader = null
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val output = holder.surface
        if (width <= 0 || height <= 0 || !output.isValid) return
        worker.execute { start(output, width, height) }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // The capture stops drawing into the reader before the engine and its reader go.
        onReader?.invoke(null, null)
        runCatching {
            worker.submit {
                NativeCore.stopDisplayGame()
                showing = null
            }.get(STOP_WAIT_SECONDS, TimeUnit.SECONDS)
        }.onFailure { Log.w(TAG, "The engine did not stop in time", it) }
    }

    /** Worker: the engine on [output], taking the capture at the size the game's resolution asks for. */
    private fun start(output: Surface, width: Int, height: Int) {
        if (showing == width to height) return
        val settings = readAppConfig(this, game)
        val size = screenSize(width, height, resources.displayMetrics.densityDpi, settings.getProperty("SCREEN_RESOLUTION"))
        val upscaler = Upscaler.mode(settings.getProperty(Upscaler.KEY))
        if (showing != null) {
            main.post { onReader?.invoke(null, null) }
            NativeCore.stopDisplayGame()
        }
        val reader = NativeCore.startDisplayGame(output, size.width, size.height, upscaler, width, height)
        if (reader == null) {
            Log.e(TAG, "Frame generation could not start over the game")
            showing = null
            return
        }
        showing = width to height
        Log.i(TAG, "Over the game: capture ${size.width}x${size.height} shown at ${width}x$height, upscaler $upscaler")
        main.post { onReader?.invoke(reader, size) }
    }

    private fun fastest(phone: Display): Display.Mode? {
        val current = phone.mode
        return phone.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .maxByOrNull { it.refreshRate }
    }

    companion object {
        private const val TAG = "OverlayGame"
        private const val STOP_WAIT_SECONDS = 2L

        /** The connected service, while the user has it turned on in Accessibility. Main thread. */
        @Volatile var current: OverlayGameService? = null
            private set
    }
}
