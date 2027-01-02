package com.yassernull.robiangameturbo.core.display

import android.os.SystemClock
import android.view.MotionEvent

/**
 * How late touches reach a step on their way to the separate screen, from the moment the phone's
 * screen took them (MotionEvent.getEventTime, uptime). Gathered, then logged as one line every
 * [EVERY_MS] or less often.
 */
internal class TouchDelay(private val step: String) {
    private var events = 0
    private var totalMs = 0L
    private var mostMs = 0L
    private var downs = 0
    private var ups = 0
    private var cancels = 0
    private var refused = 0
    private var refusedAction = -1
    private var since = 0L

    fun add(event: MotionEvent) = add(event.actionMasked, event.eventTime, SystemClock.uptimeMillis())

    /** |eventTime| and |now| in uptime milliseconds. */
    @Synchronized
    fun add(action: Int, eventTime: Long, now: Long) {
        if (since == 0L) since = now
        val late = (now - eventTime).coerceAtLeast(0L)
        ++events
        totalMs += late
        if (late > mostMs) mostMs = late
        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> ++downs
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> ++ups
            MotionEvent.ACTION_CANCEL -> ++cancels
        }
    }

    /**
     * A touch Android refused (injectInputEvent returned false): its checks of injected touches turn
     * one down when it does not follow the touches before it, such as a first touch while a finger
     * is still down.
     */
    @Synchronized
    fun refuse(action: Int) {
        ++refused
        refusedAction = action
    }

    /** The line to log, and a new count, once [EVERY_MS] have passed since the first touch counted. */
    @Synchronized
    fun report(now: Long = SystemClock.uptimeMillis()): String? {
        if (events == 0 || now - since < EVERY_MS) return null
        val line = "Touch: $events events, $step ${totalMs / events} ms on average, $mostMs ms at most; " +
            "$downs down, $ups up, $cancels cancelled" +
            if (refused > 0) "; $refused refused by Android, the last ${actionName(refusedAction)}" else ""
        events = 0
        totalMs = 0L
        mostMs = 0L
        downs = 0
        ups = 0
        cancels = 0
        refused = 0
        refusedAction = -1
        since = 0L
        return line
    }

    companion object {
        const val EVERY_MS = 5000L

        /** MotionEvent.actionToString for the masked touch actions, without the class's native setup. */
        fun actionName(action: Int): String = when (action) {
            MotionEvent.ACTION_DOWN -> "ACTION_DOWN"
            MotionEvent.ACTION_UP -> "ACTION_UP"
            MotionEvent.ACTION_MOVE -> "ACTION_MOVE"
            MotionEvent.ACTION_CANCEL -> "ACTION_CANCEL"
            MotionEvent.ACTION_POINTER_DOWN -> "ACTION_POINTER_DOWN"
            MotionEvent.ACTION_POINTER_UP -> "ACTION_POINTER_UP"
            else -> action.toString()
        }
    }
}
