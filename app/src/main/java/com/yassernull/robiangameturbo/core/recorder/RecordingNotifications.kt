package com.yassernull.robiangameturbo.core.recorder

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.text.format.DateUtils
import com.yassernull.robiangameturbo.R

/**
 * The recorder's notifications: the running recording with its controls, the saving with its
 * progress, and the saved video. The recording's is asked to be shown as a live update (Android
 * 16), which the status bar shows as a chip and some phones in the space around the camera.
 */
internal class RecordingNotifications(private val context: Context) {
    private val manager = context.getSystemService(NotificationManager::class.java)

    private fun builder(): Notification.Builder {
        manager?.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.recorder_notification_channel), NotificationManager.IMPORTANCE_LOW))
        return Notification.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_screen_recorder_tile).setVisibility(Notification.VISIBILITY_PUBLIC)
    }

    /**
     * The running recording. [actions] builds the intent of a control (pause, mute, stop) or is null
     * where none can be sent (a patched game has no component of the app to receive them).
     */
    fun recording(running: RecorderControl.Running?, actions: ((String) -> PendingIntent)?): Notification {
        val paused = RecorderControl.paused
        val elapsedMs = RecorderControl.recordedMsNow()
        val time = DateUtils.formatElapsedTime(elapsedMs / 1000)
        val builder = builder()
            .setContentTitle(context.getString(if (paused) R.string.recorder_notification_paused else R.string.recorder_notification_recording))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(Notification.CATEGORY_STOPWATCH)
        if (paused) {
            builder.setShowWhen(false).setContentText(time)
        } else {
            builder.setShowWhen(true).setUsesChronometer(true).setWhen(System.currentTimeMillis() - elapsedMs)
        }
        if (actions != null && running != null) {
            builder.addAction(action(if (paused) R.drawable.ic_recorder_resume else R.drawable.ic_recorder_pause, if (paused) R.string.recorder_resume else R.string.recorder_pause, actions(PAUSE)))
            if (running.withMic) {
                val muted = RecorderControl.micMuted
                builder.addAction(action(if (muted) R.drawable.ic_recorder_mic else R.drawable.ic_recorder_mic_off, if (muted) R.string.recorder_unmute_mic else R.string.recorder_mute_mic, actions(MUTE_MIC)))
            } else if (running.withGame) {
                val muted = RecorderControl.gameMuted
                builder.addAction(action(if (muted) R.drawable.ic_recorder_volume else R.drawable.ic_recorder_volume_off, if (muted) R.string.recorder_unmute_game else R.string.recorder_mute_game, actions(MUTE_GAME)))
            }
            builder.addAction(action(R.drawable.ic_recorder_stop, R.string.recorder_stop_short, actions(STOP)))
        }
        if (Build.VERSION.SDK_INT >= 36) {
            // A live update: shown as a chip with this text where the phone has room for one.
            builder.setShortCriticalText(time)
            builder.addExtras(android.os.Bundle().apply { putBoolean(EXTRA_REQUEST_PROMOTED_ONGOING, true) })
        }
        return builder.build()
    }

    /** Android let the screen be recorded, and the recording starts after its countdown. */
    fun starting(): Notification = builder()
        .setContentTitle(context.getString(R.string.recorder_notification_starting))
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(Notification.CATEGORY_STOPWATCH)
        .build()

    fun saving(done: Float): Notification = builder()
        .setContentTitle(context.getString(R.string.recorder_notification_saving))
        .setContentText(context.getString(R.string.recorder_notification_saving_note))
        .setProgress(100, (done * 100).toInt().coerceIn(0, 100), done <= 0f)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setCategory(Notification.CATEGORY_PROGRESS)
        .build()

    fun result(saved: Uri?): Notification {
        val builder = builder()
            .setContentTitle(context.getString(if (saved != null) R.string.recorder_notification_saved else R.string.recorder_notification_failed))
            .setAutoCancel(true)
        if (saved != null) {
            val open = Intent(Intent.ACTION_VIEW).setDataAndType(saved, "video/mp4").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            builder.setContentIntent(PendingIntent.getActivity(context, SystemClock.uptimeMillis().toInt(), open, PendingIntent.FLAG_IMMUTABLE))
        }
        return builder.build()
    }

    /** Shown where the app may post notifications; nothing otherwise. */
    fun show(id: Int, notification: Notification) {
        runCatching { manager?.notify(id, notification) }
    }

    private fun action(icon: Int, label: Int, intent: PendingIntent): Notification.Action =
        Notification.Action.Builder(android.graphics.drawable.Icon.createWithResource(context, icon), context.getString(label), intent).build()

    companion object {
        const val CHANNEL = "recordings"
        const val RECORDING = 7301
        const val SAVING = 7302
        const val RESULT = 7400

        // The controls a notification can send.
        const val PAUSE = "pause"
        const val MUTE_MIC = "mute_mic"
        const val MUTE_GAME = "mute_game"
        const val STOP = "stop_recording"

        // Notification.EXTRA_REQUEST_PROMOTED_ONGOING (Android 16), by its value for older SDKs.
        private const val EXTRA_REQUEST_PROMOTED_ONGOING = "android.requestPromotedOngoing"
    }
}
