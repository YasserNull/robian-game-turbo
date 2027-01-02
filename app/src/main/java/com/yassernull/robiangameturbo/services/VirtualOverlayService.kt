package com.yassernull.robiangameturbo.services

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.WindowManager
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.files.GameFiles
import com.yassernull.robiangameturbo.core.files.LocalGameFiles
import com.yassernull.robiangameturbo.core.files.RootGameFiles
import com.yassernull.robiangameturbo.core.managers.LocaleManager
import com.yassernull.robiangameturbo.core.virtual.VirtualSessionLog
import com.yassernull.robiangameturbo.services.overlay.FloatingControls
import com.yassernull.robiangameturbo.services.overlay.FloatingControlsOwner
import com.yassernull.robiangameturbo.ui.activities.pickFile.PickFileActivity
import top.niunaijun.blackbox.core.GameSwitch
import java.io.File

// Set by the home screen when it opened a game itself, outside the virtual space.
private const val EXTRA_LAUNCHED_GAME = "launched_game"

// Set by the virtual launcher when it opened a game in the virtual space.
private const val EXTRA_VIRTUAL_GAME = "virtual_game"

/**
 * Shows the floating icon over [game], which the home screen just opened outside
 * the virtual space. Without the permission to draw over other apps it shows
 * nothing and returns false.
 */
internal fun showFloatingControlsFor(context: Context, game: String): Boolean {
    if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(context)) return false
    val intent = Intent(context, VirtualOverlayService::class.java).putExtra(EXTRA_LAUNCHED_GAME, game)
    return runCatching {
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
    }.isSuccess
}

/**
 * Shows the floating icon over the game the virtual launcher just opened. It
 * stays while the game runs, hidden while another app is in front. Without the
 * permission to draw over other apps it shows nothing and returns false.
 */
internal fun showVirtualFloatingControls(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(context)) return false
    val intent = Intent(context, VirtualOverlayService::class.java).putExtra(EXTRA_VIRTUAL_GAME, true)
    return runCatching {
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
    }.isSuccess
}

class VirtualOverlayService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var controls: FloatingControls? = null
    private var serviceStartedAt = 0L
    private var overlayAllowed = true

    // Set when the Magisk module's companion opened the controls for a game.
    private var gamePackage: String? = null
    private var lastGuestForegroundAt: Long? = null

    // The home screen opened the game: until the module's first word of it, the game
    // counts as shown while this app is off screen.
    private var awaitingModule = false

    // The game went behind another app: its controls are hidden until it is shown
    // again, and the service stops once its process is gone.
    private var waitingForGame = false

    // The module's reports when its game went there, which name its processes.
    private var leftReports = emptySet<String>()

    private val guestVisibilityMonitor = object : Runnable {
        override fun run() {
            val now = SystemClock.elapsedRealtime()
            if (hasVisibleGuestProcess()) {
                // A module's game that comes back leaves the CPU to the phone; one that starts anew does not.
                val cameBack = waitingForGame && gameReports().any { it.name in leftReports }
                if (lastGuestForegroundAt == null && !cameBack) controls?.tuneCpu()
                lastGuestForegroundAt = now
                waitingForGame = false
                controls?.refresh(now)
            } else {
                val lastForeground = lastGuestForegroundAt
                val gone = lastForeground != null && now - lastForeground >= HIDE_DELAY_MS
                if (gone && hasGuestProcess()) {
                    controls?.hide()
                    leftReports = gameReports().mapTo(HashSet()) { it.name }
                    lastGuestForegroundAt = null
                    waitingForGame = true
                }
                val shouldStop = when {
                    waitingForGame -> !hasGuestProcess()
                    lastForeground == null -> now - serviceStartedAt >= STARTUP_TIMEOUT_MS
                    else -> gone
                }
                if (shouldStop) {
                    stopSelf()
                    return
                }
            }
            handler.postDelayed(this, VISIBILITY_CHECK_INTERVAL_MS)
        }
    }

    override fun onBind(intent: android.content.Intent?): IBinder? = null

    // The floating menu, FPS counter and notification follow the app's language.
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            // Stopped from onStartCommand, after startForeground when it was required.
            overlayAllowed = false
            return
        }
        serviceStartedAt = SystemClock.elapsedRealtime()
        controls = FloatingControls(this, Owner())
        handler.post(guestVisibilityMonitor)
    }

    override fun onStartCommand(intent: android.content.Intent?, flags: Int, startId: Int): Int {
        intent?.getStringExtra(EXTRA_GAME)?.takeIf { PACKAGE_NAME.matches(it) }?.let { game ->
            // Started by the module's companion with startForegroundService.
            startAsForeground()
            if (gamePackage != game) follow(game)
        }
        intent?.getStringExtra(EXTRA_LAUNCHED_GAME)?.takeIf { PACKAGE_NAME.matches(it) }?.let { game ->
            // Started by the home screen with startForegroundService.
            startAsForeground()
            follow(game)
            awaitingModule = true
        }
        if (intent?.getBooleanExtra(EXTRA_VIRTUAL_GAME, false) == true) {
            // Started by the virtual launcher with startForegroundService: in the
            // foreground it outlives the game being left for another app.
            startAsForeground()
            if (gamePackage != null) follow(null)
        }
        if (!overlayAllowed) stopSelf()
        return START_NOT_STICKY
    }

    // From here on the controls are for [game], or for the virtual space's.
    private fun follow(game: String?) {
        gamePackage = game
        awaitingModule = false
        waitingForGame = false
        lastGuestForegroundAt = null
        serviceStartedAt = SystemClock.elapsedRealtime()
    }

    private fun startAsForeground() {
        if (Build.VERSION.SDK_INT < 26) return
        runCatching {
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(
                NotificationChannel(NOTIFICATION_CHANNEL, getString(R.string.app_name), NotificationManager.IMPORTANCE_MIN),
            )
            val notification = Notification.Builder(this, NOTIFICATION_CHANNEL)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(getString(R.string.app_name))
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        }.onFailure {
            android.util.Log.e(TAG, "Could not start the floating controls in the foreground", it)
            stopSelf()
        }
    }

    // Written every second by the module's companion while its game runs, one for each process.
    private fun gameReports(): List<File> {
        val game = gamePackage ?: return emptyList()
        val now = System.currentTimeMillis()
        return File(filesDir, "config").listFiles { file -> file.name.startsWith("$game.visible.") && !file.name.endsWith(".tmp") }
            .orEmpty()
            .filter { now - it.lastModified() in 0..VISIBILITY_STALE_MS }
    }

    private fun hasVisibleGuestProcess(): Boolean {
        if (gamePackage != null) {
            val reports = gameReports()
            // The reports end as the game closes, so from the first one on only they count.
            if (reports.isNotEmpty() || SystemClock.elapsedRealtime() - serviceStartedAt >= STARTUP_TIMEOUT_MS) awaitingModule = false
            if (awaitingModule) return !appOnScreen()
            return reports.any { runCatching { it.readText().trim() == "1" }.getOrDefault(false) }
        }
        val activityManager = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val guestProcessPrefix = "$packageName:p"
        return activityManager.runningAppProcesses.orEmpty().any { process ->
            process.processName.startsWith(guestProcessPrefix) &&
                process.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
        }
    }

    // True while the game, or a process of the virtual space, runs, shown or not.
    private fun hasGuestProcess(): Boolean {
        if (gamePackage != null) return gameReports().isNotEmpty()
        val activityManager = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        val guestProcessPrefix = "$packageName:p"
        return activityManager.runningAppProcesses.orEmpty().any { it.processName.startsWith(guestProcessPrefix) }
    }

    // True while one of this app's own screens is in front.
    private fun appOnScreen(): Boolean {
        val activityManager = getSystemService(ACTIVITY_SERVICE) as ActivityManager
        return activityManager.runningAppProcesses.orEmpty().any { process ->
            process.processName == packageName &&
                process.importance == ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        controls?.screenTurned()
    }

    private inner class Owner : FloatingControlsOwner {
        override val windowType = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        override val windowToken: IBinder? = null
        override val patched = false

        // The game the module opened the controls for; otherwise the package launched in the
        // virtual environment, or the app selected in the settings screen.
        override val game: String?
            get() {
                gamePackage?.let { return it }
                val virtual = getSharedPreferences("virtual_session", Context.MODE_PRIVATE).getString("package", null)
                val selected = getSharedPreferences("app_prefs", Context.MODE_PRIVATE).getString("active_package", null)
                return virtual ?: selected
            }
        override val virtualMode: Boolean get() = gamePackage == null

        // A window context may not carry the service's language, so the menu gets its own.
        override fun translated(context: Context): Context = LocaleManager.wrap(context)
        override fun sessionLog(): String = game?.let { VirtualSessionLog.read(applicationContext, it) }.orEmpty()

        // A game the module runs keeps its switches and logs in its own files, reached as root;
        // a virtual game keeps its switches in its virtual data, which the app reaches itself.
        override fun gameFiles(): GameFiles? {
            gamePackage?.let { return RootGameFiles(it, Process.myUid() / 100000) }
            val virtual = getSharedPreferences("virtual_session", Context.MODE_PRIVATE).getString("package", null) ?: return null
            return LocalGameFiles(GameSwitch.folder(virtual, 0))
        }
        override fun pickFile(picker: Intent, done: (Uri?) -> Unit) = PickFileActivity.pick(this@VirtualOverlayService, picker, done)
        override fun failed() = stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(guestVisibilityMonitor)
        controls?.close()
        super.onDestroy()
    }

    private companion object {
        const val TAG = "VirtualOverlayService"
        const val VISIBILITY_CHECK_INTERVAL_MS = 500L
        const val HIDE_DELAY_MS = 1_250L
        const val STARTUP_TIMEOUT_MS = 20_000L
        const val VISIBILITY_STALE_MS = 3_500L
        const val EXTRA_GAME = "game"
        const val NOTIFICATION_CHANNEL = "floating_controls"
        const val NOTIFICATION_ID = 0x5247
        val PACKAGE_NAME = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
    }
}
