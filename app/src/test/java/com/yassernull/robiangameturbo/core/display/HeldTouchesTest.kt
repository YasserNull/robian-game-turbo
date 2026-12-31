package com.yassernull.robiangameturbo.core.display

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeldTouchesTest {
    private fun gesture(vararg ids: Int) = HeldTouches.Gesture(
        downTime = 100L, deviceId = 4, source = 0x1002, metaState = 0, buttonState = 0, xPrecision = 1f,
        yPrecision = 1f, edgeFlags = 0, flags = 0,
        pointers = ids.map { HeldTouches.Pointer(it, MotionEvent.TOOL_TYPE_FINGER, it * 10f, it * 20f) },
    )

    @Test
    fun nothingHeldAfterALiftedGesture() {
        val touches = HeldTouches()
        assertTrue(touches.pass(MotionEvent.ACTION_DOWN, 0, gesture(0)))
        assertTrue(touches.pass(MotionEvent.ACTION_UP, 0, gesture(0)))
        assertNull(touches.release())
        // Nothing was cut, so the next gesture's moves still go.
        assertTrue(touches.pass(MotionEvent.ACTION_MOVE, 0, gesture(0)))
    }

    @Test
    fun releasesTheFingersStillDown() {
        val touches = HeldTouches()
        touches.pass(MotionEvent.ACTION_DOWN, 0, gesture(0))
        touches.pass(MotionEvent.ACTION_POINTER_DOWN, 1, gesture(0, 1))
        touches.pass(MotionEvent.ACTION_POINTER_DOWN, 2, gesture(0, 1, 2))
        touches.pass(MotionEvent.ACTION_POINTER_UP, 1, gesture(0, 1, 2))
        assertEquals(listOf(0, 2), touches.release()!!.pointers.map { it.id })
        assertNull(touches.release())
    }

    @Test
    fun leavesOutTheRestOfAReleasedGestureUntilANewOne() {
        val touches = HeldTouches()
        touches.pass(MotionEvent.ACTION_DOWN, 0, gesture(0))
        touches.release()
        assertFalse(touches.pass(MotionEvent.ACTION_MOVE, 0, gesture(0)))
        assertFalse(touches.pass(MotionEvent.ACTION_UP, 0, gesture(0)))
        assertTrue(touches.pass(MotionEvent.ACTION_DOWN, 0, gesture(0)))
        assertTrue(touches.pass(MotionEvent.ACTION_MOVE, 0, gesture(0)))
    }
}
