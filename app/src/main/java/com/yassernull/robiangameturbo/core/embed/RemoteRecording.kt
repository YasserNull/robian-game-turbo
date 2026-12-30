// The app's recording, reached from a patched game's process
package com.yassernull.robiangameturbo.core.embed

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.SystemClock
import android.util.Log
import com.yassernull.robiangameturbo.core.recorder.RecordingBroadcast
import com.yassernull.robiangameturbo.core.recorder.RecordingNotifications
import com.yassernull.robiangameturbo.services.overlay.RecordingLink
import com.yassernull.robiangameturbo.services.overlay.RecordingState

/**
 * What the app installed as [app] says of its recording (RecordingBroadcast): the icon shows it, sends
 * its controls with the app's own PendingIntents, and says while it is on screen, so the app's own
 * recorder icon makes way. A broadcast whose PendingIntents are not the app's is not taken. Without
 * a word for a few seconds (the app was ended) no recording runs. Main thread.
 */
internal class RemoteRecording(private val context: Context, private val app: String) : RecordingLink {
    private var state: RecordingState? = null
    private var heardAt = 0L
    private var controls: Map<String, PendingIntent> = emptyMap()
    private var onScreen = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(receiverContext: Context, intent: Intent) = take(intent)
    }

    init {
        val filter = IntentFilter(RecordingBroadcast.action(app))
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) context.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED) else context.registerReceiver(receiver, filter)
        }.onFailure { Log.w(TAG, "The app's recording cannot be followed", it) }
    }

    private fun take(intent: Intent) {
        if (!intent.getBooleanExtra(RecordingBroadcast.RUNNING, false)) {
            state = null
            controls = emptyMap()
            return
        }
        val names = RecordingBroadcast.CONTROLS + RecordingBroadcast.ICON_SHOWN + RecordingBroadcast.ICON_GONE
        val sent = names.associateWith { pendingIntent(intent, it) ?: return }
        if (sent.values.any { it.creatorPackage != app }) return
        controls = sent
        heardAt = SystemClock.elapsedRealtime()
        state = RecordingState(
            intent.getBooleanExtra(RecordingBroadcast.WITH_MIC, false),
            intent.getBooleanExtra(RecordingBroadcast.PAUSED, false),
            intent.getBooleanExtra(RecordingBroadcast.MIC_MUTED, false),
            intent.getBooleanExtra(RecordingBroadcast.GAME_MUTED, false),
            intent.getLongExtra(RecordingBroadcast.ELAPSED_MS, 0L),
        )
        // Once a second while it is shown: the app counts it gone once it falls silent.
        if (onScreen) send(RecordingBroadcast.ICON_SHOWN)
    }

    private fun pendingIntent(intent: Intent, name: String): PendingIntent? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(name, PendingIntent::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra(name)

    override fun state(): RecordingState? = state?.takeIf { SystemClock.elapsedRealtime() - heardAt < SILENT_MS }

    override fun togglePause() = send(RecordingNotifications.PAUSE)
    override fun toggleMicMute() = send(RecordingNotifications.MUTE_MIC)
    override fun toggleGameMute() = send(RecordingNotifications.MUTE_GAME)
    override fun stop() = send(RecordingNotifications.STOP)

    override fun iconShown(onScreen: Boolean) {
        if (this.onScreen == onScreen) return
        this.onScreen = onScreen
        if (state() != null) send(if (onScreen) RecordingBroadcast.ICON_SHOWN else RecordingBroadcast.ICON_GONE)
    }

    private fun send(name: String) {
        val control = controls[name] ?: return
        runCatching { control.send() }.onFailure { Log.w(TAG, "The app did not take $name", it) }
    }

    private companion object {
        const val TAG = "RemoteRecording"
        const val SILENT_MS = 3_000L
    }
}
