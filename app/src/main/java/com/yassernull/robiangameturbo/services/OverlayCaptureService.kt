package com.yassernull.robiangameturbo.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import android.view.Surface
import android.widget.Toast
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.display.ScreenSize
import com.yassernull.robiangameturbo.core.managers.LocaleManager

/**
 * The game's picture for frame generation over the game: the screen capture Android allowed
 * (OverlayConsentActivity), of the one app the user picked, drawn into the engine's reader in
 * OverlayGameService. In the foreground while it captures, with Android's own capture indicator,
 * and stopped from its notification, from Android's indicator or when the capture ends.
 */
class OverlayCaptureService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private var projection: MediaProjection? = null
    private var display: VirtualDisplay? = null

    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            main.post { stopCapture() }
        }

        // The picked app went out of sight (another app, the home screen) or came back.
        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            main.post { OverlayGameService.current?.setShown(isVisible) }
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            Log.i(TAG, "The game's window is ${width}x$height")
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start(intent)
            else -> stopCapture()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopCapture()
        super.onDestroy()
    }

    private fun start(intent: Intent) {
        // In the foreground as a capture before Android hands the capture over.
        if (!foreground()) return stopCapture()
        stopProjection()
        val game = intent.getStringExtra(EXTRA_GAME).orEmpty()
        val answer = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_ANSWER, Intent::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_ANSWER)
        val overlay = OverlayGameService.current
        if (overlay == null || game.isEmpty() || answer == null) {
            if (overlay == null) Toast.makeText(this, R.string.over_game_needs_service, Toast.LENGTH_LONG).show()
            return stopCapture()
        }
        val manager = getSystemService(MediaProjectionManager::class.java)
        val allowed = runCatching { manager?.getMediaProjection(intent.getIntExtra(EXTRA_RESULT, 0), answer) }
            .onFailure { Log.e(TAG, "Android did not hand the capture over", it) }
            .getOrNull()
        if (allowed == null) {
            Toast.makeText(this, R.string.over_game_refused, Toast.LENGTH_LONG).show()
            return stopCapture()
        }
        // Android 14 and later take the callback before the capture's screen.
        allowed.registerCallback(callback, main)
        projection = allowed
        overlay.show(game) { reader, size -> attach(reader, size) }
    }

    /**
     * Main thread. Points the capture at the engine's [reader], or at nothing while there is none. A
     * capture makes its screen once (Android 14 refuses a second), so it is resized and pointed at
     * each new reader after that.
     */
    private fun attach(reader: Surface?, size: ScreenSize?) {
        val allowed = projection ?: return
        val made = display
        if (reader == null || size == null) {
            made?.surface = null
            return
        }
        if (made != null) {
            made.resize(size.width, size.height, size.dpi)
            made.surface = reader
            return
        }
        display = runCatching {
            allowed.createVirtualDisplay(TAG, size.width, size.height, size.dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader, null, main)
        }.onFailure { Log.e(TAG, "The capture could not draw into the engine", it) }.getOrNull()
        if (display == null) {
            Toast.makeText(this, R.string.over_game_error_frames, Toast.LENGTH_LONG).show()
            stopCapture()
        }
    }

    private fun stopProjection() {
        display?.release()
        display = null
        projection?.let {
            it.unregisterCallback(callback)
            runCatching { it.stop() }
        }
        projection = null
    }

    /** The capture, the frames over the game and this service, all at once. */
    private fun stopCapture() {
        stopProjection()
        OverlayGameService.current?.close()
        if (Build.VERSION.SDK_INT >= 24) stopForeground(STOP_FOREGROUND_REMOVE) else @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    private fun foreground(): Boolean = runCatching {
        val manager = getSystemService(NotificationManager::class.java)
        manager?.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.over_game_title), NotificationManager.IMPORTANCE_LOW))
        val stop = PendingIntent.getService(
            this,
            0,
            Intent(this, OverlayCaptureService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(getString(R.string.over_game_title))
            .setContentText(getString(R.string.over_game_running))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, getString(R.string.over_game_stop), stop).build())
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        true
    }.onFailure { Log.e(TAG, "Could not capture in the foreground", it) }.getOrDefault(false)

    companion object {
        private const val TAG = "OverlayCapture"
        private const val CHANNEL = "over_game"
        private const val NOTIFICATION_ID = 7302
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val EXTRA_GAME = "game"
        private const val EXTRA_RESULT = "result"
        private const val EXTRA_ANSWER = "answer"

        /** Starts capturing [game] with Android's answer ([result], [answer]) to the capture question. */
        fun start(context: Context, game: String, result: Int, answer: Intent) {
            val intent = Intent(context, OverlayCaptureService::class.java)
                .setAction(ACTION_START)
                .putExtra(EXTRA_GAME, game)
                .putExtra(EXTRA_RESULT, result)
                .putExtra(EXTRA_ANSWER, answer)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }
    }
}
