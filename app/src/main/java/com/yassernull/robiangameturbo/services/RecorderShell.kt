package com.yassernull.robiangameturbo.services

import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Surface

/**
 * The screen recorder's side in Shizuku's process (shell or root): a copy of the phone's screen drawn
 * into the recorder's encoder. Made this way, it is no screen sharing to Android (no MediaProjection):
 * Android asks nothing, it may run beside the copy over the game, and its protections for screen
 * sharing (which black out the system's windows at the top for any app but its own recorder) do not
 * apply, as for adb's screenrecord and scrcpy.
 */
internal class RecorderShell(displays: () -> DisplayManager?, private val context: () -> Context?) {
    private val copies = ScreenMirror(MIRROR_NAME, displays, context)
    private var mirror: VirtualDisplay? = null
    private val steps = linkedMapOf<String, String>()

    /** The copy into [encoder], [width] x [height]; its display id, or a negative code (GameDisplayCodes). */
    @Synchronized
    fun mirrorScreen(encoder: Surface?, width: Int, height: Int, dpi: Int, refreshRate: Float): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return GameDisplayCodes.UNSUPPORTED
        if (encoder == null || !encoder.isValid || width <= 0 || height <= 0 || dpi <= 0) return GameDisplayCodes.NO_SURFACE
        releaseMirror()
        val made = copies.make(encoder, width, height, dpi, refreshRate, steps) ?: return GameDisplayCodes.REFUSED
        mirror = made
        Log.i(TAG, "Screen recording's copy: screen ${made.display.displayId}, ${width}x$height/$dpi at ${made.display.refreshRate} Hz, ${steps["copy"]}")
        return made.display.displayId
    }

    @Synchronized
    fun releaseMirror() {
        mirror?.release()
        mirror = null
    }

    private var sound: ShellSound? = null

    /**
     * What the phone plays, but the apps [leftOut], as 16-bit PCM at [rate] Hz with [channels]
     * channels, read from the pipe returned; the phone keeps playing it. Null where it cannot be
     * captured.
     */
    @Synchronized
    fun recordSound(leftOut: IntArray?, rate: Int, channels: Int): ParcelFileDescriptor? {
        stopSound()
        val made = ShellSound(context(), leftOut?.toSet().orEmpty(), rate, channels)
        val pipe = made.start() ?: return null
        sound = made
        return pipe
    }

    /** The app [uid]'s sound is left out from now, in the same pipe. */
    @Synchronized
    fun leaveOutOfSound(uid: Int) {
        sound?.leaveOut(uid)
    }

    @Synchronized
    fun stopSound() {
        sound?.stop()
        sound = null
    }

    /** What the copy managed, for the app's log. */
    @Synchronized
    fun describe(): String = steps.entries.joinToString("; ") { "${it.key}: ${it.value}" }.ifEmpty { "nothing yet" }

    private companion object {
        const val TAG = "RecorderShell"
        const val MIRROR_NAME = "robian-recorder-copy"
    }
}
