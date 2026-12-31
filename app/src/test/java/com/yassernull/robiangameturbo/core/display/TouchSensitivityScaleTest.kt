package com.yassernull.robiangameturbo.core.display

import com.yassernull.robiangameturbo.screen.TouchSensitivity
import org.junit.Assert.assertEquals
import org.junit.Test

class TouchSensitivityScaleTest {
    @Test
    fun theSpeedMultipliesTheSlider() {
        assertEquals(1f, TouchSensitivity.gestureScale(0, 1f), 0f)
        assertEquals(2f, TouchSensitivity.gestureScale(10, 1f), 1e-6f)
        assertEquals(2f, TouchSensitivity.gestureScale(0, 2f), 1e-6f)
        assertEquals(3f, TouchSensitivity.gestureScale(5, 2f), 1e-6f)
        assertEquals(1f, TouchSensitivity.gestureScale(0, 0f), 0f)
    }
}
