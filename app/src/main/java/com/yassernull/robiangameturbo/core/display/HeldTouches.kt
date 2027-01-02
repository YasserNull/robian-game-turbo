package com.yassernull.robiangameturbo.core.display

import android.view.MotionEvent

/**
 * The fingers down on the separate screen, from the touches sent to it. When the screen goes
 * (the app's view lost its surface), Android turns it off and the game stops with them still
 * down: a game that never hears they lifted keeps a button held. [release] gives them for one
 * ACTION_CANCEL, and the rest of their gesture is left out until a new first touch, so the game
 * and Android's checks of injected touches see one whole gesture.
 */
internal class HeldTouches {
    data class Pointer(val id: Int, val toolType: Int, val x: Float, val y: Float)

    data class Gesture(
        val downTime: Long,
        val deviceId: Int,
        val source: Int,
        val metaState: Int,
        val buttonState: Int,
        val xPrecision: Float,
        val yPrecision: Float,
        val edgeFlags: Int,
        val flags: Int,
        val pointers: List<Pointer>,
    )

    private var held: Gesture? = null
    private var leftOut = false

    /** Whether to send a touch of |action|; |gesture|: its state, with all its pointers. */
    @Synchronized
    fun pass(action: Int, actionIndex: Int, gesture: Gesture): Boolean {
        if (action == MotionEvent.ACTION_DOWN) leftOut = false
        if (leftOut) return false
        held = when (action) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> null
            MotionEvent.ACTION_POINTER_UP -> gesture.copy(pointers = gesture.pointers.filterIndexed { index, _ -> index != actionIndex })
            else -> gesture
        }
        return true
    }

    /** The fingers still down, to cancel, or null; what is left of their gesture is left out. */
    @Synchronized
    fun release(): Gesture? {
        val gesture = held ?: return null
        held = null
        leftOut = true
        return gesture.takeIf { it.pointers.isNotEmpty() }
    }
}
