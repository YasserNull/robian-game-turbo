// Where the floating icon and the menu go on a screen
package com.yassernull.robiangameturbo.services.overlay

import android.content.Context
import android.os.Build
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.Size
import android.view.WindowManager

/** The icon and the menu while it is open, in pixels. */
internal data class OpenPlace(val iconX: Int, val iconY: Int, val panelX: Int, val panelY: Int)

/**
 * A [width] x [height] screen with an icon of [icon] pixels. Closed, the icon stays anywhere it is left, up to a
 * quarter of it past an edge. Open, it goes to the top or the bottom, whichever is nearer, with the menu beside it.
 */
internal class IconPlaces(private val width: Int, private val height: Int, private val icon: Int, private val margin: Int) {
    private val xs = -icon / 4..(width - icon + icon / 4).coerceAtLeast(0)
    private val ys = -icon / 4..(height - icon + icon / 4).coerceAtLeast(0)

    fun x(wanted: Int) = wanted.coerceIn(xs)
    fun y(wanted: Int) = wanted.coerceIn(ys)

    // Kept as shares of the screen, so the icon keeps its place when the screen turns.
    fun xAt(share: Float) = x(xs.first + (share * (xs.last - xs.first)).toInt())
    fun yAt(share: Float) = y(ys.first + (share * (ys.last - ys.first)).toInt())
    fun shareX(x: Int) = (x - xs.first).toFloat() / (xs.last - xs.first).coerceAtLeast(1)
    fun shareY(y: Int) = (y - ys.first).toFloat() / (ys.last - ys.first).coerceAtLeast(1)

    /** The menu is a square of [panel] pixels, opened from an icon at [x], [y]. */
    fun open(x: Int, y: Int, panel: Int): OpenPlace {
        val top = y + icon / 2 <= height / 2
        val iconX = x.coerceIn(0, (width - icon).coerceAtLeast(0))
        val iconY = if (top) margin else height - icon - margin
        val besideY = if (top) margin else (height - panel - margin).coerceAtLeast(0)
        val lastX = (width - panel).coerceAtLeast(0)
        val onRight = iconX + icon + margin
        val onLeft = iconX - margin - panel
        return when {
            onRight <= lastX -> OpenPlace(iconX, iconY, onRight, besideY)
            onLeft >= 0 -> OpenPlace(iconX, iconY, onLeft, besideY)
            // A narrow screen: under the icon, or over it.
            height >= panel + icon + 3 * margin -> OpenPlace(iconX, iconY, iconX.coerceAtMost(lastX), if (top) iconY + icon + margin else iconY - margin - panel)
            // No room on either side of it: it goes to the nearer edge, the menu beside it there.
            iconX + icon / 2 <= width / 2 -> OpenPlace(0, iconY, (icon + margin).coerceAtMost(lastX), besideY)
            else -> OpenPlace(width - icon, iconY, (width - icon - margin - panel).coerceAtLeast(0), besideY)
        }
    }
}

/** The whole screen, or the game's window when the overlay belongs to it: the resources' size leaves out the camera cutout and the system bars. */
internal fun WindowManager.wholeScreen(windowToken: IBinder?): Size {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        val bounds = (if (windowToken == null) maximumWindowMetrics else currentWindowMetrics).bounds
        return Size(bounds.width(), bounds.height())
    }
    val metrics = DisplayMetrics()
    @Suppress("DEPRECATION")
    defaultDisplay.getRealMetrics(metrics)
    return Size(metrics.widthPixels, metrics.heightPixels)
}

/** Android keeps a window out of the camera cutout and the system bars unless told otherwise. */
internal fun WindowManager.LayoutParams.reachEveryEdge() {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        fitInsetsTypes = 0
    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
    }
}

/**
 * Where the closed icon is left, as shares of the screen, so it keeps its place when the screen turns:
 * at first by the top left corner. The game's icon and the recorder's share it.
 */
internal object IconHome {
    private const val PREFS = "virtual_overlay"
    private const val X = "icon_x"
    private const val Y = "icon_y"
    private const val FIRST_Y = .1f

    fun read(context: Context, places: IconPlaces): Pair<Int, Int> {
        val prefs = context.getSharedPreferences(PREFS, 0)
        return places.xAt(prefs.getFloat(X, 0f)) to places.yAt(prefs.getFloat(Y, FIRST_Y))
    }

    fun save(context: Context, places: IconPlaces, x: Int, y: Int) {
        context.getSharedPreferences(PREFS, 0).edit().putFloat(X, places.shareX(x)).putFloat(Y, places.shareY(y)).apply()
    }
}
