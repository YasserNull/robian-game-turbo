package com.yassernull.robiangameturbo.core.recorder

import android.content.Context
import com.yassernull.robiangameturbo.core.display.GameDisplay
import com.yassernull.robiangameturbo.core.managers.ShizukuFileProxy
import com.yassernull.robiangameturbo.services.IGameDisplayUserService

/**
 * Whether a recording goes through Shizuku's process (the screen copied as shell) rather than
 * Android's screen sharing: where Shizuku is turned on in the app's settings, allowed and running.
 * Through Shizuku, Android asks nothing before a recording and does not black out its own windows at
 * the top, as it does for any app's screen sharing but its own recorder's.
 */
internal object ShellRecording {
    // A recording through Shizuku could not start: Android's screen sharing from then on, until the app restarts.
    @Volatile var failed = false

    fun usable(context: Context): Boolean = !failed && ShizukuFileProxy.isEnabled(context) && GameDisplay.available()

    /** Shizuku's service, bound if it was not. Waits up to five seconds: off the main thread. */
    fun connect(context: Context): IGameDisplayUserService? = GameDisplay.connect(context.applicationContext ?: context)
}
