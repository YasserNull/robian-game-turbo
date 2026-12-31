package com.yassernull.robiangameturbo.core.display

import android.content.pm.ActivityInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplaySizeTest {
    private fun smallestWidthDp(size: ScreenSize) = minOf(size.width, size.height) * 160.0 / size.dpi

    @Test
    fun defaultKeepsTheView() {
        assertEquals(ScreenSize(2376, 1080, 450), screenSize(2376, 1080, 450, "Default"))
        assertEquals(ScreenSize(2376, 1080, 450), screenSize(2376, 1080, 450, null))
        assertEquals(ScreenSize(2376, 1080, 450), screenSize(2376, 1080, 450, "nonsense"))
    }

    @Test
    fun reducedResolutionShrinksSizeAndDensity() {
        val size = screenSize(2376, 1080, 450, "1782x810")
        assertEquals(1782, size.width)
        assertEquals(810, size.height)
        assertEquals(338, size.dpi)
    }

    @Test
    fun storedSizeOfTheOtherOrientationCountsByItsLongSide() {
        assertEquals(screenSize(1080, 2376, 450, "1782x810"), screenSize(1080, 2376, 450, "810x1782"))
        assertEquals(1782, screenSize(1080, 2376, 450, "810x1782").height)
    }

    @Test
    fun neverLargerThanTheViewNorBelowAQuarter() {
        assertEquals(ScreenSize(2376, 1080, 450), screenSize(2376, 1080, 450, "4000x2000"))
        val tiny = screenSize(2376, 1080, 450, "10x5")
        assertEquals(594, tiny.width)
        assertEquals(270, tiny.height)
    }

    @Test
    fun sizesAreEven() {
        val size = screenSize(2375, 1081, 450, "1000x500")
        assertEquals(0, size.width % 2)
        assertEquals(0, size.height % 2)
    }

    @Test
    fun smallestWidthNeverGrowsPastThePhones() {
        // Android 16+ treats 600dp and more as a tablet: a game's orientation is then ignored.
        val phone = smallestWidthDp(ScreenSize(2376, 1080, 450))
        for (percent in 25..100) {
            val size = screenSize(2376, 1080, 450, "${2376 * percent / 100}x${1080 * percent / 100}")
            assertTrue("$percent%: ${smallestWidthDp(size)}dp", smallestWidthDp(size) <= phone + 1e-9)
            assertTrue("$percent%: ${smallestWidthDp(size)}dp", smallestWidthDp(size) < 600)
        }
    }

    @Test
    fun viewTakesTheGamesShape() {
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, viewOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE, viewOrientation(ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT, viewOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, viewOrientation(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED))
        assertEquals(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED, viewOrientation(ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR))
    }

    @Test
    fun gameCapBecomesTheScreensRate() {
        assertEquals(60f, screenRefreshRate("60", 120f), 0f)
        assertEquals(30f, screenRefreshRate(" 30 ", 120f), 0f)
        assertEquals(45f, screenRefreshRate("45", 0f), 0f)
    }

    @Test
    fun noCapAsksForThePhonesFastestRate() {
        // A virtual display asked for nothing runs at 60.
        for (value in listOf(null, "", "0", "max", "Max", "Default", "-5", "NaN", "120", "144")) {
            assertEquals(value.toString(), 120f, screenRefreshRate(value, 120f), 0f)
        }
        assertEquals(0f, screenRefreshRate("max", 0f), 0f)
    }
}
