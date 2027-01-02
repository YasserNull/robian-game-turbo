package com.yassernull.robiangameturbo.services

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.util.Log
import android.view.Surface
import androidx.annotation.RequiresApi

/** What the copies answer instead of a display id. */
object GameDisplayCodes {
    const val UNSUPPORTED = -1
    const val NO_SURFACE = -2
    const val REFUSED = -3
    const val FAILED = -4
}

/**
 * Runs in Shizuku's process, as the shell user (or root): it copies the phone's screen for frame
 * generation over the game and for the recorder, and puts the frames over the game. The app itself
 * may do none of these.
 */
class GameDisplayUserService : IGameDisplayUserService.Stub {
    private val base: Context?

    constructor() {
        base = systemContext()
    }

    constructor(context: Context) {
        base = context
    }

    private val shell: Context? by lazy { base?.let(::CallerContext) }

    // Over the game: the copy of the phone's screen and the layer over the game.
    private val over by lazy { OverGameShell(::displayManager) { shell } }

    override fun mirrorPhone(reader: Surface?, width: Int, height: Int, dpi: Int, refreshRate: Float): Int = over.mirrorPhone(reader, width, height, dpi, refreshRate)

    override fun setMirrorSurface(reader: Surface?) = over.setMirrorSurface(reader)

    override fun resizeMirror(width: Int, height: Int, dpi: Int) = over.resizeMirror(width, height, dpi)

    override fun showOver(anchor: Bundle?, width: Int, height: Int): Surface? = over.showOver(anchor, width, height)

    override fun setOverShown(shown: Boolean) = over.setShown(shown)

    override fun releaseOver() = over.release()

    override fun frontPackage(): String? = over.frontPackage()

    override fun describeOver(): String = over.describe()

    // The screen recorder's copy of the phone's screen.
    private val recorder by lazy { RecorderShell(::displayManager) { shell } }

    override fun mirrorForRecording(encoder: Surface?, width: Int, height: Int, dpi: Int, refreshRate: Float): Int = recorder.mirrorScreen(encoder, width, height, dpi, refreshRate)

    override fun releaseRecordingMirror() = recorder.releaseMirror()

    override fun describeRecording(): String = recorder.describe()

    override fun recordSound(leftOut: IntArray?, sampleRate: Int, channels: Int): ParcelFileDescriptor? = recorder.recordSound(leftOut, sampleRate, channels)

    override fun leaveOutOfSound(uid: Int) = recorder.leaveOutOfSound(uid)

    override fun stopSound() = recorder.stopSound()

    override fun leaveOutOfCopies(window: Bundle?): String = over.leaveOutOfCopies(window)

    override fun destroy() {
        over.release()
        recorder.releaseMirror()
        recorder.stopSound()
    }

    /** DisplayManager tied to [shell], so Android takes the shell package as the caller's. */
    private fun displayManager(): DisplayManager? {
        val context = shell ?: return null
        return runCatching {
            val constructor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            constructor.isAccessible = true
            constructor.newInstance(context)
        }.onFailure { Log.e(TAG, "No DisplayManager", it) }.getOrNull()
    }

    /**
     * Names the package that owns this process's user: com.android.shell for the shell user, the
     * context's own for root, which Android does not check.
     */
    private class CallerContext(base: Context) : ContextWrapper(base) {
        private val name = if (android.os.Process.myUid() == SHELL_UID) SHELL_PACKAGE else base.packageName

        override fun getPackageName(): String = name

        override fun getOpPackageName(): String = name

        @RequiresApi(Build.VERSION_CODES.S)
        override fun getAttributionSource(): AttributionSource = AttributionSource.Builder(android.os.Process.myUid())
            .setPackageName(name)
            .build()

        override fun getApplicationContext(): Context = this
    }

    companion object {
        private const val TAG = "GameDisplayService"
        private const val SHELL_UID = 2000
        private const val SHELL_PACKAGE = "com.android.shell"

        @SuppressLint("PrivateApi")
        private fun systemContext(): Context? = runCatching {
            val thread = Class.forName("android.app.ActivityThread")
            val current = thread.getMethod("currentActivityThread").invoke(null) ?: thread.getMethod("systemMain").invoke(null)
            thread.getMethod("getSystemContext").invoke(current) as Context
        }.onFailure { Log.e(TAG, "No system context", it) }.getOrNull()
    }
}
