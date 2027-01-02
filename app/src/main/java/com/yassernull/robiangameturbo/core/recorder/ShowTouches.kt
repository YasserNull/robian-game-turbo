package com.yassernull.robiangameturbo.core.recorder

import com.yassernull.robiangameturbo.core.managers.RootShell

/**
 * Android's own dots where the screen is touched, for a whole-screen recording: turned on as root
 * while it records, and the phone's own choice put back after it. Every call blocks: off the main
 * thread.
 */
internal object ShowTouches {
    private const val SETTING = "show_touches"

    // The phone's own value while ours is on, null when nothing was changed.
    private var before: String? = null

    fun on() {
        if (before != null) return
        val current = RootShell.run("settings get system $SETTING")?.takeIf { it.isSuccess }?.out?.firstOrNull()?.trim() ?: return
        if (current == "1") return
        // Off or never set: off again afterwards.
        if (RootShell.run("settings put system $SETTING 1")?.isSuccess == true) before = "0"
    }

    fun off() {
        val restore = before ?: return
        before = null
        RootShell.run("settings put system $SETTING $restore")
    }
}
