package com.yassernull.robiangameturbo.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.Toast
import androidx.annotation.StringRes
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.display.DisplayFrameReport
import com.yassernull.robiangameturbo.core.display.GameDisplay
import com.yassernull.robiangameturbo.core.display.ProfileFollower
import com.yassernull.robiangameturbo.core.display.ScreenSize
import com.yassernull.robiangameturbo.core.display.screenSize
import com.yassernull.robiangameturbo.core.files.GameFiles
import com.yassernull.robiangameturbo.core.graphics.Upscaler
import com.yassernull.robiangameturbo.core.managers.LocaleManager
import com.yassernull.robiangameturbo.core.preferences.readAppConfig
import com.yassernull.robiangameturbo.core.recorder.RecorderControl
import com.yassernull.robiangameturbo.core.recorder.RecordingFiles
import com.yassernull.robiangameturbo.services.overlay.FloatingControls
import com.yassernull.robiangameturbo.services.overlay.FloatingControlsOwner
import com.yassernull.robiangameturbo.services.overlay.MenuRecording
import com.yassernull.robiangameturbo.ui.activities.pickFile.PickFileActivity
import top.niunaijun.blackbox.core.NativeCore
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Frame generation over the game, through Shizuku: the game runs as itself on the phone's screen,
 * in front and with every touch. Shizuku's service copies the phone's screen into the engine and
 * shows the engine's frames on a layer over the game that touches pass through (OverGameShell). The
 * app keeps one invisible window, the anchor the layer is placed just above, and the floating menu
 * over both. No accessibility service and no capture question.
 *
 * Over the whole phone (started from the hidden test screen), the same runs over whatever app is in
 * front, with the app's own profile as the settings, and stops only when asked to.
 */
class OverGameService : Service(), SurfaceHolder.Callback {
    private val main = Handler(Looper.getMainLooper())

    // Shizuku's calls and the engine's start and stop run here, in order, off the main thread.
    private val worker = Executors.newSingleThreadExecutor()

    private var game = ""

    // Over every app, not one game: it does not stop when the app in front changes.
    private var wholePhone = false
    private var profile: ProfileFollower? = null
    private var anchor: SurfaceView? = null

    // The worker's own.
    private var anchorLayer: SurfaceControl? = null
    private var reader: Surface? = null
    private var showing: ScreenSize? = null
    private var phoneSize: Pair<Int, Int>? = null
    private var lastFront: String? = null
    private var awayReads = 0

    private var controls: FloatingControls? = null

    // The menu's windows as they are shown, and, while the app records, what keeps them for the video.
    private val menuWindows = ArrayList<WeakReference<View>>()
    private val windowGone = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) = Unit

        override fun onViewDetachedFromWindow(view: View) {
            menuWindows.removeAll { it.get() == null || it.get() === view }
        }
    }
    private var menuRecording: MenuRecording? = null
    private var recordingId: String? = null
    private var frameReport: DisplayFrameReport? = null
    private var cpuTuned = false
    private var refreshes = 0
    private val menuRefresher = object : Runnable {
        override fun run() {
            val shown = controls ?: return
            if (++refreshes % REPORT_EVERY == 0) {
                val stats = NativeCore.getDisplayGameStats()
                frameReport?.write(stats)
                if (refreshes % LOG_EVERY == 0) logRates(stats)
            }
            shown.refresh(SystemClock.elapsedRealtime())
            followRecording()
            if (controls != null) main.postDelayed(this, MENU_REFRESH_MS)
        }
    }

    // Which app is in front, read through Shizuku: everything stops once the game is left.
    private val frontWatch = object : Runnable {
        override fun run() {
            if (game.isEmpty()) return
            worker.execute { followFront() }
            main.postDelayed(this, FRONT_EVERY_MS)
        }
    }

    // The phone turned: the frames are remade in its new shape.
    private val rotation = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY || game.isEmpty()) return
            val size = logicalSize()
            worker.execute { if (size != phoneSize && anchorLayer != null) restart() }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foreground()) {
            stopSelf()
            return START_NOT_STICKY
        }
        val whole = intent?.getBooleanExtra(EXTRA_WHOLE_PHONE, false) == true
        // Over the whole phone the settings are the app's own profile.
        val asked = if (whole) packageName else intent?.getStringExtra(EXTRA_GAME)
        if (intent?.action == ACTION_STOP || asked.isNullOrEmpty()) {
            close()
            return START_NOT_STICKY
        }
        show(asked, whole)
        return START_NOT_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        running = this
    }

    override fun onDestroy() {
        tearDown()
        worker.shutdown()
        if (running === this) running = null
        super.onDestroy()
    }

    /** Main thread. Shows frames over [game]: the anchor window first, the rest once its layer is there. */
    private fun show(game: String, whole: Boolean) {
        tearDown()
        this.game = game
        wholePhone = whole
        cpuTuned = false
        profile = ProfileFollower(this, game).also { it.start() }
        val phone = (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)
        NativeCore.setVirtualDisplayMaxRefreshRate(phone?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 0f)
        (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.registerDisplayListener(rotation, main)
        val view = SurfaceView(this)
        view.holder.addCallback(this)
        // One pixel, fully transparent and closed to touch: Android lets touches through a window
        // as clear as this even if it is not trusted. The frames are placed just above it, and
        // the floating menu's windows come after it, so over them.
        val params = WindowManager.LayoutParams(
            1,
            1,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            alpha = 0f
            phone?.let(::fastest)?.let { mode ->
                // The phone's fastest rate while frames are shown over the game.
                preferredDisplayModeId = mode.modeId
                preferredRefreshRate = mode.refreshRate
            }
        }
        runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).addView(view, params) }
            .onSuccess { anchor = view }
            .onFailure {
                Log.e(TAG, "Could not show the anchor window", it)
                fail(R.string.over_game_needs_overlay)
            }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val layer = anchor?.surfaceControl ?: return
        worker.execute {
            anchorLayer = layer
            start()
        }
        main.removeCallbacks(frontWatch)
        main.postDelayed(frontWatch, FRONT_EVERY_MS)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        main.removeCallbacks(frontWatch)
        onWorker("surface gone") { stop() }
    }

    /**
     * Main thread. Runs [work] on the worker and waits for it a short while only: the worker can be
     * held up in a call to Shizuku or in the engine, and the main thread must never wait for that, or
     * Android says the app is not responding. The work still finishes on the worker after this returns.
     */
    private fun onWorker(what: String, work: () -> Unit) {
        if (worker.isShutdown) return
        val job = runCatching { worker.submit(Runnable { work() }) }.getOrNull() ?: return
        runCatching { job.get(WORKER_WAIT_MS, TimeUnit.MILLISECONDS) }.onFailure {
            if (it is TimeoutException) Log.w(TAG, "The worker is busy: $what goes on without waiting") else Log.w(TAG, "$what failed", it)
        }
    }

    /** Worker: the layer over the game, the engine on it, and the copy of the phone's screen into the engine. */
    private fun start() {
        val layer = anchorLayer ?: return
        val service = GameDisplay.connect(this) ?: return fail(R.string.display_error_shizuku)
        val (width, height) = logicalSize()
        val settings = readAppConfig(this, game)
        val dpi = resources.displayMetrics.densityDpi
        val size = screenSize(width, height, dpi, settings.getProperty("SCREEN_RESOLUTION"))
        val upscaler = Upscaler.mode(settings.getProperty(Upscaler.KEY))
        try {
            val output = service.showOver(OverGameShell.anchor(layer), width, height)
            if (output == null) {
                Log.e(TAG, "No layer over the game: ${service.describeOver()}")
                return fail(R.string.over_game_error_layer)
            }
            val made = NativeCore.startDisplayGame(output, size.width, size.height, upscaler, width, height)
            if (made == null) {
                service.releaseOver()
                return fail(R.string.over_game_error_frames)
            }
            val rate = (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)
                ?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 0f
            val copy = service.mirrorPhone(made, size.width, size.height, size.dpi, rate)
            Log.i(TAG, "Over the game: ${service.describeOver()}")
            if (copy < 0) {
                NativeCore.stopDisplayGame()
                service.releaseOver()
                return fail(R.string.over_game_error_copy)
            }
            reader = made
            showing = size
            phoneSize = width to height
            awayReads = 0
            Log.i(TAG, "Over the game: capture ${size.width}x${size.height} shown at ${width}x$height, upscaler $upscaler, copy screen $copy")
            main.post { showMenu() }
        } catch (error: RemoteException) {
            Log.w(TAG, "Shizuku's service stopped", error)
            fail(R.string.display_error_shizuku)
        }
    }

    /** Worker: the copy stops drawing, then the engine, then the layer it drew on. */
    private fun stop() {
        val service = GameDisplay.current()
        runCatching { service?.setMirrorSurface(null) }
        if (reader != null) NativeCore.stopDisplayGame()
        runCatching { service?.releaseOver() }
        reader = null
        showing = null
        phoneSize = null
    }

    private fun restart() {
        stop()
        start()
    }

    /**
     * Worker. Once another app or the home screen is in front for AWAY_READS reads in a row (so a
     * moment's dialog does not count, nor Android's own question to record the screen), the player left the game: the menu, the frames, the engine
     * and the copy of the screen all stop, with the service. This app's own screens keep them.
     */
    private fun followFront() {
        val service = GameDisplay.current() ?: return
        val front = runCatching { service.frontPackage() }.getOrNull()
        if (front != lastFront) Log.i(TAG, "In front: ${front ?: "unknown"}")
        lastFront = front
        if (reader == null || wholePhone) return
        // Android's own screens in front are not another app: its question to record the screen, asked
        // over the game, and the countdown after it, leave the game where it is.
        val recorderAsking = RecorderControl.asking || RecorderControl.countdown > 0
        val away = front != null && front != game && front != packageName && front !in SYSTEM_SCREENS && !recorderAsking
        awayReads = if (away) awayReads + 1 else 0
        if (awayReads < AWAY_READS) return
        Log.i(TAG, "Left the game for $front: frames over the game stop")
        awayReads = 0
        main.post { close() }
    }

    /** Main thread. */
    private fun fail(@StringRes message: Int) {
        Log.w(TAG, "Stopping: ${runCatching { resources.getResourceEntryName(message) }.getOrDefault(message.toString())}")
        main.post {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            close()
        }
    }

    /** Main thread. Everything goes, and the service stops. */
    private fun close() {
        tearDown()
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    private fun tearDown() {
        main.removeCallbacks(frontWatch)
        (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.unregisterDisplayListener(rotation)
        hideMenu()
        frameReport?.remove()
        frameReport = null
        profile?.stop()
        profile = null
        val shown = anchor
        anchor = null
        // removeViewImmediate destroys the anchor's surface, which stops the frames on the worker.
        if (shown != null) runCatching { (getSystemService(WINDOW_SERVICE) as WindowManager).removeViewImmediate(shown) }
        onWorker("tear down") {
            stop()
            anchorLayer = null
        }
        game = ""
    }

    private fun showMenu() {
        if (controls != null || game.isEmpty()) return
        if (frameReport == null) frameReport = DisplayFrameReport(this, game)
        val tuned = cpuTuned
        controls = FloatingControls(this, MenuOwner()).also {
            // The game's CPU settings, once a session (they need root and change the phone, not the game).
            if (!tuned) it.tuneCpu()
        }
        cpuTuned = true
        main.post(menuRefresher)
    }

    private fun hideMenu() {
        main.removeCallbacks(menuRefresher)
        menuRecording?.stop()
        menuRecording = null
        recordingId = null
        controls?.close()
        controls = null
    }

    /** The game's frames that reached the reader, the frames generated and the phone screen's rate. */
    private fun logRates(stats: IntArray?) {
        if (stats == null || stats.size < 4) return
        val phoneRate = (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)?.refreshRate ?: 0f
        val shown = if (stats[2] >= 0) ", ${stats[2]} shown" else ""
        Log.i(TAG, "Rates over the game: game ${stats[0]} fps into the reader, ${stats[1]} generated$shown, phone at $phoneRate Hz")
    }

    /** The phone's screen as the game sees it now, turned as it is. */
    private fun logicalSize(): Pair<Int, Int> {
        val windows = getSystemService(WINDOW_SERVICE) as WindowManager
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            windows.maximumWindowMetrics.bounds.let { it.width() to it.height() }
        } else {
            val size = android.graphics.Point()
            @Suppress("DEPRECATION")
            windows.defaultDisplay.getRealSize(size)
            size.x to size.y
        }
    }

    private fun fastest(phone: Display): Display.Mode? {
        val current = phone.mode
        return phone.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .maxByOrNull { it.refreshRate }
    }

    private fun foreground(): Boolean = runCatching {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.over_game_title), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, OverGameService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.over_game_title))
            .setContentText(getString(if (wholePhone) R.string.over_game_whole_phone_running else R.string.over_game_running))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.over_game_stop), stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    }.onFailure { Log.e(TAG, "Could not show frames over the game in the foreground", it) }.getOrDefault(false)

    /** The floating menu over the frames, as windows over other apps. */
    private inner class MenuOwner : FloatingControlsOwner {
        override val windowType = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        override val windowToken: IBinder? = null
        override val game: String get() = this@OverGameService.game
        override val virtualMode = false
        override val patched = false
        override val displayMode = true
        override val overGame = true

        override fun translated(context: Context): Context = LocaleManager.wrap(context)

        override fun sessionLog() = ""

        // Nothing runs inside the game, so it has no switches or logs of its own.
        override fun gameFiles(): GameFiles? = null

        override fun pickFile(picker: Intent, done: (Uri?) -> Unit) = PickFileActivity.pick(this@OverGameService, picker, done)

        override fun failed() = hideMenu()

        override fun windowShown(root: View) {
            leaveOutOfCopies(root)
            // Only windows taken off go: one just added is not attached yet, and the others added
            // a moment before it may not be either (dropping them lost the whole menu for recordings).
            menuWindows.removeAll { it.get() == null || it.get() === root }
            menuWindows += WeakReference(root)
            root.removeOnAttachStateChangeListener(windowGone)
            root.addOnAttachStateChangeListener(windowGone)
            menuRecording?.add(root)
        }
    }

    /**
     * Main thread. The menu's windows are left out of the screen's recording too, so while the app
     * records, MenuRecording keeps them for the video, which gets them drawn back where they were.
     */
    private fun followRecording() {
        val id = RecorderControl.running?.id
        if (id == recordingId) return
        Log.i(TAG, if (id != null) "A recording started ($id): the menu is kept for it" else "The recording ended: the menu is no longer kept")
        menuRecording?.stop()
        menuRecording = null
        recordingId = id
        if (id != null) {
            menuRecording = runCatching { MenuRecording(this, RecordingFiles.recording(this, id), menuWindows.mapNotNull { it.get() }) }
                .onFailure { Log.w(TAG, "The menu will not be in the recording", it) }
                .getOrNull()
        }
    }

    /**
     * Main thread. Once [root]'s window has its surface, the copy of the phone's screen leaves it
     * out, as it leaves out the frames' layer: otherwise the copy holds the floating menu too, and
     * the frames show it again, late, under the real one. The real window stays as it is.
     */
    private fun leaveOutOfCopies(root: View) {
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnPreDrawListener(this)
                val windowLayer = windowLayer(root)
                if (windowLayer == null) {
                    Log.w(TAG, "Menu window: no layer to leave out of the copy")
                    return true
                }
                if (worker.isShutdown) return true
                val window = OverGameShell.anchor(windowLayer)
                worker.execute {
                    val done = try {
                        GameDisplay.current()?.leaveOutOfCopies(window) ?: "no Shizuku service"
                    } catch (error: RemoteException) {
                        "failed: ${error.message}"
                    }
                    Log.i(TAG, "Menu window left out of the copy: $done")
                }
                return true
            }
        })
    }

    /** The layer of the window [root] is in (ViewRootImpl.getSurfaceControl, hidden). */
    private fun windowLayer(root: View): SurfaceControl? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val viewRoot = root.rootSurfaceControl ?: return null
        return runCatching { viewRoot.javaClass.getMethod("getSurfaceControl").invoke(viewRoot) as? SurfaceControl }
            .onFailure { Log.w(TAG, "No layer for a menu window", it) }
            .getOrNull()?.takeIf { it.isValid }
    }

    companion object {
        private const val TAG = "OverGame"
        private const val CHANNEL = "over_game"
        private const val NOTIFICATION_ID = 7303
        private const val ACTION_STOP = "stop"
        private const val EXTRA_GAME = "game"
        private const val EXTRA_WHOLE_PHONE = "whole_phone"

        // Main thread: the service while it runs, so the app can stop it at once.
        private var running: OverGameService? = null
        private const val MENU_REFRESH_MS = 500L
        private const val FRONT_EVERY_MS = 500L

        // Longest the main thread waits for the worker to let go of the layer over the game.
        private const val WORKER_WAIT_MS = 1_000L
        private const val REPORT_EVERY = 2
        private const val LOG_EVERY = 10
        private const val AWAY_READS = 2

        // Packages whose screens come over the game without the player leaving it.
        private val SYSTEM_SCREENS = setOf("com.android.systemui")

        /** Starts frame generation over [game], which is being opened on the phone's screen. */
        fun start(context: Context, game: String) {
            val intent = Intent(context, OverGameService::class.java).putExtra(EXTRA_GAME, game)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }

        /** Starts frame generation over the whole phone, whatever app is in front, with the app's own profile. */
        fun startWholePhone(context: Context) {
            val intent = Intent(context, OverGameService::class.java).putExtra(EXTRA_WHOLE_PHONE, true)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }

        /**
         * Main thread. Stops it at once, before the caller starts the engine itself: the engine runs
         * one display session, and a stop that came later would end the caller's.
         */
        fun stopNow() {
            running?.close()
        }
    }
}
