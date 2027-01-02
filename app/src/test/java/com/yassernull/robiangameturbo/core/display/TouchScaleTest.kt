package com.yassernull.robiangameturbo.core.display

import org.junit.Assert.assertEquals
import org.junit.Test

class TouchScaleTest {
    @Test
    fun aFullSizeScreenKeepsThePoint() {
        val scale = TouchScale.of(2376, 1080, 2376, 1080)
        assertEquals(1200f, scale.screenX(1200f), 0f)
        assertEquals(500f, scale.screenY(500f), 0f)
    }

    @Test
    fun aSmallerScreenGetsThePointScaled() {
        val scale = TouchScale.of(2376, 1080, 1782, 810)
        assertEquals(1782f, scale.screenX(2376f), 1e-3f)
        assertEquals(810f, scale.screenY(1080f), 1e-3f)
        assertEquals(0f, scale.screenX(0f), 0f)
    }

    @Test
    fun anUnknownSizeLeavesThePoint() {
        assertEquals(TouchScale(1f, 1f), TouchScale.of(0, 1080, 1782, 810))
        assertEquals(TouchScale(1f, 1f), TouchScale.of(2376, 1080, 1782, 0))
    }

    @Test
    fun swipesGoFasterOnASmallerScreen() {
        assertEquals(1f, TouchScale.of(2376, 1080, 2376, 1080).swipeSpeed, 0f)
        assertEquals(2f, TouchScale.of(2376, 1080, 1188, 540).swipeSpeed, 1e-3f)
        assertEquals(4f, TouchScale.of(2376, 1080, 400, 182).swipeSpeed, 0f)
        assertEquals(1f, TouchScale(1f, 1f).swipeSpeed, 0f)
    }
}
