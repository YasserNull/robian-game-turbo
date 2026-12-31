package com.yassernull.robiangameturbo.core.display

import android.content.pm.ActivityInfo
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The separate screen's size and density. */
internal data class ScreenSize(val width: Int, val height: Int, val dpi: Int)

private val STORED_SIZE = Regex("""\s*(\d+)\s*[xX]\s*(\d+)\s*""")
private const val MIN_SCALE = .25

/**
 * The screen for a view of [viewWidth] x [viewHeight] at [viewDpi], with [storedResolution] as
 * SCREEN_RESOLUTION stores it ("WxH" or Default).
 *
 * A reduced resolution makes the screen itself smaller, so the game draws fewer pixels, and its
 * density smaller by as much, so the game's interface keeps its size. The density is rounded up:
 * the screen's smallest width in dp never grows past the phone's, because Android 16 and later
 * ignore a game's orientation and size limits from 600dp on, as on a tablet.
 *
 * The screen keeps the view's shape, so it fills it; a stored size of another shape counts by its
 * long side.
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

/**
 * The orientation for the app's view while it shows a game whose launcher activity asks for
 * [gameOrientation] (ActivityInfo.screenOrientation): the screen is made in the same shape, so the
 * game opens without turning. Unspecified for a game that takes either.
 */
internal fun viewOrientation(gameOrientation: Int): Int = when (gameOrientation) {
    ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
    ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
    ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
    ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE,
    -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
    ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT,
    ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
    ActivityInfo.SCREEN_ORIENTATION_USER_PORTRAIT,
    -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
    else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
}

/**
 * The rate to ask of the separate screen, which the game on it is paced by: the game's frame cap
 * ([gameFps] as GAME_FPS stores it) where it is below [phoneMaxHz], else the phone's own fastest
 * rate. A virtual display asked for none runs at 60 (VirtualDisplayAdapter.REFRESH_RATE in
 * frameworks/base), which held every game there to 60. 0 when neither is known. Android rounds it
 * to a divisor of the rate the phone's screen runs at (VirtualDisplayConfig.Builder.setRequestedRefreshRate).
 */
internal fun screenRefreshRate(gameFps: String?, phoneMaxHz: Float): Float {
    val phone = phoneMaxHz.takeIf { it.isFinite() && it > 0f } ?: 0f
    val fps = gameFps?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() && it > 0f } ?: return phone
    return if (phone > 0f && fps >= phone) phone else fps
}
