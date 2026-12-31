package com.yassernull.robiangameturbo.core.display

import android.graphics.Matrix
import android.view.MotionEvent
import com.yassernull.robiangameturbo.screen.TouchSensitivity

/** How a point on the app's view lands on the separate screen, which may be smaller. */
internal data class TouchScale(val x: Float, val y: Float) {
    fun screenX(viewX: Float) = viewX * x

    fun screenY(viewY: Float) = viewY * y

    /**
     * How much faster swipes go so the game sees them as long as on a screen of the view's size: a
     * game that turns its camera by the pixels a finger moved turned it slower on a smaller screen.
     * From 1 (the same size) to 1 / MIN_SCALE.
     */
    val swipeSpeed: Float get() = if (x > 0f && x < 1f) (1f / x).coerceAtMost(MAX_SWIPE_SPEED) else 1f

    companion object {
        private const val MAX_SWIPE_SPEED = 4f

        fun of(viewWidth: Int, viewHeight: Int, screenWidth: Int, screenHeight: Int): TouchScale {
            if (viewWidth <= 0 || viewHeight <= 0 || screenWidth <= 0 || screenHeight <= 0) return TouchScale(1f, 1f)
            return TouchScale(screenWidth.toFloat() / viewWidth, screenHeight.toFloat() / viewHeight)
        }
    }
}

/**
 * Turns the touches on the app's view into the separate screen's: scaled to its size, and with the
 * game's swipe multiplier (VIRTUAL_TOUCH_SENSITIVITY), which in the other environments the game's
 * own process applies, times TouchScale.swipeSpeed on a smaller screen. Main thread only.
 */
internal class TouchMapper {
    private val sensitivity = TouchSensitivity()
    private val matrix = Matrix()

    /** -5 to 10, read at each gesture's first touch (TouchSensitivity.adjustment). */
    var adjustment = 0

    /** A new event in the screen's pixels: the caller sends it and recycles it. */
    fun map(event: MotionEvent, viewWidth: Int, scale: TouchScale): MotionEvent {
        val adjusted = sensitivity.adjust(event, adjustment, viewWidth, scale.swipeSpeed)
        val mapped = MotionEvent.obtain(adjusted ?: event)
        adjusted?.recycle()
        sensitivity.done(event, viewWidth)
        matrix.setScale(scale.x, scale.y)
        mapped.transform(matrix)
        return mapped
    }
}
