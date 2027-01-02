// The game icons on screen, which the recorder's own icon stays out of the way of
package com.yassernull.robiangameturbo.services.overlay

import android.os.SystemClock

/**
 * The game's floating icons shown now, so that one icon is on screen while a recording runs: the
 * recorder's own only while none is. Those of the app's process tell it as they come and go; a
 * patched game's, in its own process, says so about once a second while it is shown ([heard]), and
 * counts as gone once it falls silent. Main thread only.
 */
internal object GameIcons {
    private val shown = HashSet<Any>()
    private val patched = HashMap<String, Long>()

    /** Told when an icon comes or goes. */
    var changed: (() -> Unit)? = null

    fun shown(icon: Any) {
        if (shown.add(icon)) changed?.invoke()
    }

    fun gone(icon: Any) {
        if (shown.remove(icon)) changed?.invoke()
    }

    /** The icon of the patched [game] is on screen, or went away. */
    fun heard(game: String, onScreen: Boolean) {
        val before = any()
        if (onScreen) patched[game] = SystemClock.elapsedRealtime() else patched.remove(game)
        if (any() != before) changed?.invoke()
    }

    fun any(): Boolean {
        val now = SystemClock.elapsedRealtime()
        patched.values.removeAll { now - it > PATCHED_SILENT_MS }
        return shown.isNotEmpty() || patched.isNotEmpty()
    }

    // A few of its reports missed: its process ended without a word.
    private const val PATCHED_SILENT_MS = 3_000L
}
