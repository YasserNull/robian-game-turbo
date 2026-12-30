// What the floating icon reads of a running recording, and does to it
package com.yassernull.robiangameturbo.services.overlay

import android.content.Context
import com.yassernull.robiangameturbo.core.recorder.RecorderControl

/** A running recording as the icon shows it: [elapsedMs] leaves its pauses out. */
internal class RecordingState(
    val withMic: Boolean,
    val paused: Boolean,
    val micMuted: Boolean,
    val gameMuted: Boolean,
    val elapsedMs: Long,
)

/** The recording a floating icon controls: the app's own in its process, or reached from a patched game's. */
internal interface RecordingLink {
    /** The recording running now, null when none does. */
    fun state(): RecordingState?
    fun togglePause()
    fun toggleMicMute()
    fun toggleGameMute()
    fun stop()

    /** The icon is on screen, or went away: the recorder's own icon makes way while it is. */
    fun iconShown(onScreen: Boolean)
}

/** In the app's process, where the recording runs. */
internal class LocalRecording(private val context: Context) : RecordingLink {
    override fun state(): RecordingState? = RecorderControl.running?.let {
        RecordingState(it.withMic, RecorderControl.paused, RecorderControl.micMuted, RecorderControl.gameMuted, RecorderControl.elapsedMs)
    }

    override fun togglePause() = RecorderControl.togglePause(context)
    override fun toggleMicMute() = RecorderControl.toggleMicMute()
    override fun toggleGameMute() = RecorderControl.toggleGameMute(context)
    override fun stop() = RecorderControl.stop(context)

    override fun iconShown(onScreen: Boolean) = if (onScreen) GameIcons.shown(this) else GameIcons.gone(this)
}
