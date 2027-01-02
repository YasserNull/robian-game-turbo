// The crosshair: a mark in the middle of the screen, its shapes, color and size
package com.yassernull.robiangameturbo.services.overlay

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlin.math.cos
import kotlin.math.sin

/** A stroke of a shape, from the middle of it: 1 is its edge, y goes down. */
internal sealed interface CrosshairStroke {
    data class Line(val x1: Float, val y1: Float, val x2: Float, val y2: Float) : CrosshairStroke

    /** Part of a circle: [start] is an angle from the right, going clockwise, as is [sweep]. */
    data class Arc(val radius: Float, val start: Float = 0f, val sweep: Float = 360f) : CrosshairStroke
    data class Dot(val radius: Float) : CrosshairStroke
}

private fun line(x1: Float, y1: Float, x2: Float, y2: Float) = CrosshairStroke.Line(x1, y1, x2, y2)
private fun ring(radius: Float) = CrosshairStroke.Arc(radius)
private fun dot(radius: Float = .12f) = CrosshairStroke.Dot(radius)

// One line to each side, from [from] to [to] out of the middle; the first at [angle].
private fun rays(count: Int, angle: Float, from: Float, to: Float = 1f): List<CrosshairStroke> = List(count) { index ->
    val turn = Math.toRadians((angle + index * 360f / count).toDouble())
    val x = cos(turn).toFloat()
    val y = sin(turn).toFloat()
    line(x * from, y * from, x * to, y * to)
}

// A closed shape of [count] corners, the first at [angle].
private fun corners(count: Int, angle: Float, radius: Float = 1f): List<CrosshairStroke> {
    val points = List(count) { index ->
        val turn = Math.toRadians((angle + index * 360f / count).toDouble())
        cos(turn).toFloat() * radius to sin(turn).toFloat() * radius
    }
    return points.indices.map { index ->
        val (x1, y1) = points[index]
        val (x2, y2) = points[(index + 1) % count]
        line(x1, y1, x2, y2)
    }
}

// The four corners of a square without the middle of its sides.
private val brackets = listOf(-1f to -1f, 1f to -1f, 1f to 1f, -1f to 1f).flatMap { (x, y) ->
    listOf(line(x * .8f, y * .8f, x * .35f, y * .8f), line(x * .8f, y * .8f, x * .8f, y * .35f))
}
private const val UP = -90f

/** [id] is what the profile saves: it never changes. */
internal enum class CrosshairShape(val id: String, val strokes: List<CrosshairStroke>) {
    PLUS("plus", rays(4, 0f, 0f)),
    PLUS_GAP("plus_gap", rays(4, 0f, .35f)),
    PLUS_DOT("plus_dot", rays(4, 0f, .4f) + dot()),
    PLUS_SHORT("plus_short", rays(4, 0f, .65f) + dot(.1f)),
    T("t", listOf(line(-1f, 0f, -.35f, 0f), line(.35f, 0f, 1f, 0f), line(0f, .35f, 0f, 1f))),
    T_DOT("t_dot", listOf(line(-1f, 0f, -.4f, 0f), line(.4f, 0f, 1f, 0f), line(0f, .4f, 0f, 1f), dot())),
    DOT("dot", listOf(dot(.35f))),
    CIRCLE("circle", listOf(ring(.9f))),
    CIRCLE_DOT("circle_dot", listOf(ring(.9f), dot())),
    CIRCLE_PLUS("circle_plus", listOf(ring(.9f)) + rays(4, 0f, 0f, .9f)),
    SCOPE("scope", listOf(ring(.65f), dot(.1f)) + rays(4, 0f, .45f)),
    TWO_CIRCLES("two_circles", listOf(ring(.9f), ring(.4f))),
    ARCS("arcs", listOf(0f, 90f, 180f, 270f).map { CrosshairStroke.Arc(.9f, it + 20f, 50f) } + dot()),
    X("x", rays(4, 45f, 0f)),
    X_GAP("x_gap", rays(4, 45f, .4f)),
    X_DOT("x_dot", rays(4, 45f, .45f) + dot()),
    SQUARE("square", corners(4, 45f)),
    SQUARE_DOT("square_dot", corners(4, 45f) + dot()),
    BRACKETS("brackets", brackets),
    BRACKETS_DOT("brackets_dot", brackets + dot()),
    DIAMOND("diamond", corners(4, 0f)),
    DIAMOND_DOT("diamond_dot", corners(4, 0f) + dot()),
    TRIANGLE("triangle", corners(3, UP)),
    TRIANGLE_DOT("triangle_dot", corners(3, UP) + dot()),
    THREE_LINES("three_lines", rays(3, UP, .35f)),
    HEXAGON("hexagon", corners(6, UP, .95f) + dot()),
    STAR("star", rays(8, 0f, .4f)),
    // The point that aims is the middle of the screen.
    CHEVRON("chevron", listOf(line(0f, 0f, -.7f, .8f), line(0f, 0f, .7f, .8f))),
    CHEVRON_LINES("chevron_lines", listOf(line(0f, 0f, -.45f, .5f), line(0f, 0f, .45f, .5f), line(-1f, 0f, -.55f, 0f), line(.55f, 0f, 1f, 0f))),
    ARROWS("arrows", listOf(1f, -1f).flatMap { listOf(line(it * .35f, 0f, it, -.45f), line(it * .35f, 0f, it, .45f)) } + dot()),
}

/** How the crosshair looks, as the game's profile saves it. */
internal data class CrosshairLook(val shape: CrosshairShape, val color: Int, val sizeDp: Int)

/**
 * The crosshair's settings. Only the app reads them, as it draws the crosshair itself: over every game
 * the floating menu is shown for.
 */
internal object Crosshair {
    const val KEY = "VIRTUAL_CROSSHAIR"
    const val SHAPE_KEY = "VIRTUAL_CROSSHAIR_SHAPE"
    const val COLOR_KEY = "VIRTUAL_CROSSHAIR_COLOR"
    const val SIZE_KEY = "VIRTUAL_CROSSHAIR_SIZE"
    const val DEFAULT_SIZE_DP = 28
    val SIZES_DP = 8..120

    private const val HUE_STEP = 10

    /** The color slider's stops: white, the color wheel, black. */
    val colors: List<Int> = listOf(Color.WHITE) + (0 until 360 step HUE_STEP).map { hue(it) } + Color.BLACK

    // Green: it is seen on most games' scenes.
    val DEFAULT_COLOR = hue(120)

    fun isOn(values: Map<String, String>): Boolean = values[KEY].toBoolean()

    fun look(values: Map<String, String>) = CrosshairLook(
        CrosshairShape.entries.firstOrNull { it.id == values[SHAPE_KEY] } ?: CrosshairShape.PLUS,
        colorOf(values[COLOR_KEY]) ?: DEFAULT_COLOR,
        values[SIZE_KEY]?.toIntOrNull()?.coerceIn(SIZES_DP) ?: DEFAULT_SIZE_DP,
    )

    fun colorText(color: Int): String = String.format(java.util.Locale.ROOT, "#%06X", color and 0xFFFFFF)

    private fun colorOf(text: String?): Int? = text?.removePrefix("#")?.takeIf { it.length == 6 }?.toIntOrNull(16)?.let { it or (0xFF shl 24) }

    // Full, bright colors; worked out here as android.graphics has none of it in unit tests.
    private fun hue(degrees: Int): Int {
        fun part(shift: Int): Int {
            val at = (degrees + shift) % 360 / 60f
            val share = when {
                at < 1f -> at
                at < 3f -> 1f
                at < 4f -> 4f - at
                else -> 0f
            }
            return Math.round(share * 255)
        }
        return (0xFF shl 24) or (part(120) shl 16) or (part(0) shl 8) or part(240)
    }

    /** The side of a square that holds the whole crosshair with its outline, for [size] in the same unit. */
    fun room(size: Float): Float = size + 2 * (stroke(size) + outline(size))

    private fun stroke(size: Float) = size * .09f
    private fun outline(size: Float) = size * .03f

    /** Draws [look] around ([x], [y]), [size] pixels wide, with a thin dark edge (light on dark colors) so it shows on any scene. */
    fun draw(canvas: Canvas, look: CrosshairLook, x: Float, y: Float, size: Float) {
        val bright = (Color.red(look.color) * 299 + Color.green(look.color) * 587 + Color.blue(look.color) * 114) / 1000
        val edge = if (bright > 60) Color.argb(200, 0, 0, 0) else Color.argb(200, 255, 255, 255)
        // All of the edge first: a stroke's edge would cut the strokes it crosses.
        drawStrokes(canvas, look.shape, x, y, size, edge, outline(size))
        drawStrokes(canvas, look.shape, x, y, size, look.color, 0f)
    }

    private fun drawStrokes(canvas: Canvas, shape: CrosshairShape, x: Float, y: Float, size: Float, color: Int, grow: Float) {
        val half = size / 2
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            strokeWidth = stroke(size) + 2 * grow
            strokeCap = Paint.Cap.ROUND
        }
        for (stroke in shape.strokes) {
            paint.style = if (stroke is CrosshairStroke.Dot) Paint.Style.FILL else Paint.Style.STROKE
            when (stroke) {
                is CrosshairStroke.Line -> canvas.drawLine(x + stroke.x1 * half, y + stroke.y1 * half, x + stroke.x2 * half, y + stroke.y2 * half, paint)
                is CrosshairStroke.Dot -> canvas.drawCircle(x, y, stroke.radius * half + grow, paint)
                is CrosshairStroke.Arc -> {
                    val radius = stroke.radius * half
                    canvas.drawArc(android.graphics.RectF(x - radius, y - radius, x + radius, y + radius), stroke.start, stroke.sweep, false, paint)
                }
            }
        }
    }
}
