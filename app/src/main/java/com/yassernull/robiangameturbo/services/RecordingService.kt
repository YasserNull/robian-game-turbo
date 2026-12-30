package com.yassernull.robiangameturbo.services

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.preferences.readAppConfig
import com.yassernull.robiangameturbo.core.recorder.MicRecorder
import com.yassernull.robiangameturbo.core.recorder.RecorderHost
import com.yassernull.robiangameturbo.core.recorder.RecordingFiles
import com.yassernull.robiangameturbo.core.recorder.RecordingFinisher
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * The app's part of a recording in the virtual environment and the module: the microphone while
 * it runs, then the saved video (frame blending, sound, the file), one recording at a time, with
 * its progress in a notification. A patched game does both in its own process.
 */
class RecordingService : Service() {
    private val work = Executors.newSingleThreadExecutor()
    private val jobs = AtomicInteger()
    @Volatile private var mic: MicRecorder? = null
    private var micId: String? = null
    @Volatile private var recordingId: String? = null

    override fun onCreate() {
        super.onCreate()
        current = this
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(EXTRA_ID)
        val game = intent?.getStringExtra(EXTRA_GAME)
        when (intent?.action) {
            ACTION_START -> {
                recordingId = id
                micMuted = false
                foreground(recordingNotification(), withMic = intent.getBooleanExtra(EXTRA_MIC, false))
                if (id != null && intent.getBooleanExtra(EXTRA_MIC, false)) startMic(id)
            }
            ACTION_STOP -> {
                recordingId = null
                stopMic()
                foreground(progressNotification(0f), withMic = false)
                if (id != null && game != null) {
                    val host = RecorderHost.entries.getOrNull(intent.getIntExtra(EXTRA_HOST, 0)) ?: RecorderHost.VIRTUAL
                    jobs.incrementAndGet()
                    work.execute { finishRecording(id, game, host) }
                }
            }
            else -> if (mic == null && jobs.get() == 0) stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (current === this) current = null
        stopMic()
        work.shutdown()
        super.onDestroy()
    }

    private fun startMic(id: String) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "No microphone permission: recording without the microphone")
            return
        }
        val recorder = MicRecorder(RecordingFiles.recording(this, id))
        recorder.muted = micMuted
        if (recorder.start()) {
            mic = recorder
            micId = id
        } else {
            Log.w(TAG, "The microphone could not be opened")
        }
    }

    private fun stopMic() {
        mic?.stop()
        mic = null
        micId = null
    }

    private fun finishRecording(id: String, game: String, host: RecorderHost) {
        val folder = RecordingFiles.recording(this, id)
        var saved: Uri? = null
        try {
            val ready = if (host == RecorderHost.MODULE) RecordingFiles.fetchFromGame(this, game, id) else RecordingFiles.awaitDone(folder)
            if (!ready) Log.w(TAG, "Recording $id was not closed by the game; what it wrote is saved")
            val values = readAppConfig(this, game).let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } }
            var shown = -1
            saved = RecordingFinisher.finish(this, folder, game, values, allowTree = true) { done ->
                val percent = (done * 100).toInt()
                if (percent != shown) {
                    shown = percent
                    notify(progressNotification(done))
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Recording $id could not be saved", error)
        } finally {
            notify(resultNotification(saved), RESULT_NOTIFICATION + id.hashCode())
            if (jobs.decrementAndGet() == 0 && mic == null) {
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun foreground(notification: Notification, withMic: Boolean) {
        val processing = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        val micGranted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        runCatching {
            when {
                Build.VERSION.SDK_INT >= 30 && withMic && micGranted ->
                    startForeground(PROGRESS_NOTIFICATION, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or processing)
                Build.VERSION.SDK_INT >= 29 -> startForeground(PROGRESS_NOTIFICATION, notification, processing)
                else -> startForeground(PROGRESS_NOTIFICATION, notification)
            }
        }.onFailure { Log.w(TAG, "Could not show the recording's notification", it) }
    }

    private fun channel() {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.recorder_notification_channel), NotificationManager.IMPORTANCE_LOW),
        )
    }

    private fun builder(): Notification.Builder {
        channel()
        return Notification.Builder(this, CHANNEL).setSmallIcon(R.mipmap.ic_launcher)
    }

    private fun recordingNotification(): Notification = builder()
        .setContentTitle(getString(R.string.recorder_notification_recording))
        .setUsesChronometer(true)
        .setWhen(System.currentTimeMillis())
        .setOngoing(true)
        .build()

    private fun progressNotification(done: Float): Notification = builder()
        .setContentTitle(getString(R.string.recorder_notification_saving))
        .setProgress(100, (done * 100).toInt().coerceIn(0, 100), false)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .build()

    private fun resultNotification(saved: Uri?): Notification {
        val builder = builder()
            .setContentTitle(getString(if (saved != null) R.string.recorder_notification_saved else R.string.recorder_notification_failed))
            .setAutoCancel(true)
        if (saved != null) {
            val open = Intent(Intent.ACTION_VIEW).setDataAndType(saved, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            builder.setContentIntent(PendingIntent.getActivity(this, SystemClock.uptimeMillis().toInt(), open, PendingIntent.FLAG_IMMUTABLE))
        }
        return builder.build()
    }

    private fun notify(notification: Notification, id: Int = PROGRESS_NOTIFICATION) {
        runCatching { getSystemService(NotificationManager::class.java).notify(id, notification) }
    }

    companion object {
        private const val TAG = "RecordingService"
        private const val CHANNEL = "recordings"
        private const val PROGRESS_NOTIFICATION = 7301
        private const val RESULT_NOTIFICATION = 7400
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val EXTRA_ID = "id"
        private const val EXTRA_GAME = "game"
        private const val EXTRA_HOST = "host"
        private const val EXTRA_MIC = "mic"

        /** A recording of [game] started: the microphone too when [mic]. */
        fun started(context: Context, game: String, id: String, mic: Boolean) = send(context, Intent(context, RecordingService::class.java).setAction(ACTION_START).putExtra(EXTRA_ID, id).putExtra(EXTRA_GAME, game).putExtra(EXTRA_MIC, mic))

        /** The recording stopped: it is saved. */
        fun stopped(context: Context, game: String, id: String, host: RecorderHost) = send(context, Intent(context, RecordingService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_ID, id).putExtra(EXTRA_GAME, game).putExtra(EXTRA_HOST, host.ordinal))

        @Volatile private var current: RecordingService? = null
        @Volatile private var micMuted = false

        /** The microphone of the running recording is silent, or heard again. */
        fun setMicMuted(muted: Boolean) {
            micMuted = muted
            current?.mic?.muted = muted
        }

        /** Pause or mute changed: the recording's notification follows. */
        fun refresh() {
            val service = current ?: return
            if (service.recordingId != null) service.notify(service.recordingNotification())
        }

        private fun send(context: Context, intent: Intent) {
            runCatching { context.startForegroundService(intent) }.onFailure { Log.w(TAG, "Could not start the recording service", it) }
        }
    }
}
