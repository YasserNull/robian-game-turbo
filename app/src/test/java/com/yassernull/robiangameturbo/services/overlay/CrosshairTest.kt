package com.yassernull.robiangameturbo.services.overlay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class CrosshairTest {
    @Test
    fun offUntilTurnedOnWithUsableDefaults() {
        assertFalse(Crosshair.isOn(emptyMap()))
        assertEquals(CrosshairLook(CrosshairShape.PLUS, 0xFF00FF00.toInt(), Crosshair.DEFAULT_SIZE_DP), Crosshair.look(emptyMap()))
        assertTrue(Crosshair.DEFAULT_COLOR in Crosshair.colors)
    }

    @Test
    fun everyChoiceIsReadBackAsSaved() {
        for (shape in CrosshairShape.entries) assertEquals(shape, Crosshair.look(mapOf(Crosshair.SHAPE_KEY to shape.id)).shape)
        for (color in Crosshair.colors) assertEquals(color, Crosshair.look(mapOf(Crosshair.COLOR_KEY to Crosshair.colorText(color))).color)
        assertEquals(Crosshair.colors.size, Crosshair.colors.toSet().size)
        assertEquals(CrosshairShape.entries.size, CrosshairShape.entries.map { it.id }.toSet().size)
    }

    @Test
    fun damagedValuesFallBack() {
        val look = Crosshair.look(mapOf(Crosshair.SHAPE_KEY to "?", Crosshair.COLOR_KEY to "#12", Crosshair.SIZE_KEY to "9999"))
        assertEquals(CrosshairLook(CrosshairShape.PLUS, Crosshair.DEFAULT_COLOR, Crosshair.SIZES_DP.last), look)
        assertEquals(Crosshair.DEFAULT_COLOR, Crosshair.look(mapOf(Crosshair.COLOR_KEY to "green!")).color)
    }

    @Test
    fun hueWheel() {
        assertEquals(0xFFFF0000.toInt(), Crosshair.colors[1])
        assertEquals(0xFFFFFF00.toInt(), Crosshair.colors[7])
        assertEquals(0xFF0000FF.toInt(), Crosshair.colors[25])
    }

    // The window is cut to the crosshair's size.
    @Test
    fun noShapeReachesPastItsEdge() {
        for (shape in CrosshairShape.entries) for (stroke in shape.strokes) {
            val reach = when (stroke) {
                is CrosshairStroke.Line -> maxOf(kotlin.math.abs(stroke.x1), kotlin.math.abs(stroke.y1), kotlin.math.abs(stroke.x2), kotlin.math.abs(stroke.y2))
                is CrosshairStroke.Arc -> stroke.radius
                is CrosshairStroke.Dot -> stroke.radius
            }
            assertTrue("$shape", reach <= 1.0001f)
            if (stroke is CrosshairStroke.Line) assertTrue("$shape", hypot(stroke.x2 - stroke.x1, stroke.y2 - stroke.y1) > .1f)
        }
    }
}
