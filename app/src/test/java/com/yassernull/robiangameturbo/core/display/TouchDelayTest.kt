package com.yassernull.robiangameturbo.core.display

import android.view.MotionEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TouchDelayTest {
    @Test
    fun waitsForFiveSecondsBeforeReporting() {
        val delay = TouchDelay("sent")
        delay.add(MotionEvent.ACTION_DOWN, 1000L, 1004L)
        assertNull(delay.report(5999L))
    }

    @Test
    fun reportsAverageMostAndGesturesThenStartsOver() {
        val delay = TouchDelay("sent")
        delay.add(MotionEvent.ACTION_DOWN, 1000L, 1002L)
        delay.add(MotionEvent.ACTION_MOVE, 1010L, 1020L)
        delay.add(MotionEvent.ACTION_UP, 1030L, 1036L)
        assertEquals("Touch: 3 events, sent 6 ms on average, 10 ms at most; 1 down, 1 up, 0 cancelled", delay.report(6002L))
        assertNull(delay.report(20000L))
    }

    @Test
    fun countsAnEventFromTheFutureAsOnTime() {
        val delay = TouchDelay("sent")
        delay.add(MotionEvent.ACTION_CANCEL, 2000L, 1990L)
        assertEquals("Touch: 1 events, sent 0 ms on average, 0 ms at most; 0 down, 0 up, 1 cancelled", delay.report(7000L))
    }

    @Test
    fun countsTouchesAndroidRefused() {
        val delay = TouchDelay("sent")
        delay.add(MotionEvent.ACTION_DOWN, 1000L, 1001L)
        delay.refuse(MotionEvent.ACTION_DOWN)
        delay.refuse(MotionEvent.ACTION_MOVE)
        assertEquals(
            "Touch: 1 events, sent 1 ms on average, 1 ms at most; 1 down, 0 up, 0 cancelled; 2 refused by Android, the last ACTION_MOVE",
            delay.report(6001L),
        )
    }
}
