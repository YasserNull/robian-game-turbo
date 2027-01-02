package com.yassernull.robiangameturbo.core.display

import kotlin.math.ceil
import kotlin.math.roundToInt

/** The size and density of the copy of the phone's screen. */
internal data class ScreenSize(val width: Int, val height: Int, val dpi: Int)

private val STORED_SIZE = Regex("""\s*(\d+)\s*[xX]\s*(\d+)\s*""")
private const val MIN_SCALE = .25

/**
 * The copy of a screen of [viewWidth] x [viewHeight] at [viewDpi], with [storedResolution] as
 * SCREEN_RESOLUTION stores it ("WxH" or Default).
 *
 * A reduced resolution makes the copy itself smaller, so frame generation works on fewer pixels, and
 * its density smaller by as much. The game on the phone's screen keeps its own.
 *
 * The copy keeps the screen's shape; a stored size of another shape counts by its long side.
 */
internal fun screenSize(viewWidth: Int, viewHeight: Int, viewDpi: Int, storedResolution: String?): ScreenSize {
    require(viewWidth > 0 && viewHeight > 0 && viewDpi > 0) { "view ${viewWidth}x$viewHeight/$viewDpi" }
    val scale = resolutionScale(storedResolution, maxOf(viewWidth, viewHeight))
    val width = even(viewWidth * scale)
    val height = even(viewHeight * scale)
    val dpi = ceil(viewDpi.toDouble() * minOf(width, height) / minOf(viewWidth, viewHeight)).toInt().coerceAtLeast(1)
    return ScreenSize(width, height, dpi)
}

/** Part of the view's long side the stored size asks for: 1 for Default, a bad value or more than the view. */
private fun resolutionScale(stored: String?, viewLong: Int): Double {
    val match = stored?.let(STORED_SIZE::matchEntire) ?: return 1.0
    val width = match.groupValues[1].toIntOrNull() ?: return 1.0
    val height = match.groupValues[2].toIntOrNull() ?: return 1.0
    if (width <= 0 || height <= 0) return 1.0
    return (maxOf(width, height).toDouble() / viewLong).coerceIn(MIN_SCALE, 1.0)
}

private fun even(value: Double): Int = ((value / 2).roundToInt() * 2).coerceAtLeast(2)
