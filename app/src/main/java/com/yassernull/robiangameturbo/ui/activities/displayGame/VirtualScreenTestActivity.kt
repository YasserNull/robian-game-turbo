// A moving picture for the separate screen's test: something to generate frames from, and to touch
package com.yassernull.robiangameturbo.ui.activities.displayGame

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.View
import com.yassernull.robiangameturbo.R
import kotlin.math.abs
import kotlin.math.sin

/**
 * Opened by Shizuku on the empty separate screen the hidden test screen asks for, in place of a game:
 * a grid that scrolls, a ball that bounces and a bar that turns, at the screen's own rate, and a ring
 * under each finger, so frame generation and touch can be tried without a game. Exported only so
 * that Shizuku (shell) may open it; it shows nothing of the user's.
 */
class VirtualScreenTestActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(TestPicture(this, getString(R.string.frame_test_virtual_screen)))
    }

    // The separate screen gone, its windows move to the phone's screen: the picture is not for it.
    override fun onResume() {
        super.onResume()
        @Suppress("DEPRECATION")
        if (windowManager.defaultDisplay.displayId == Display.DEFAULT_DISPLAY) finish()
    }

    private class TestPicture(context: Context, private val title: String) : View(context) {
        private val startedAt = SystemClock.uptimeMillis()
        private val line = Paint().apply {
            color = Color.argb(90, 255, 255, 255)
            strokeWidth = 2f
        }
        private val ball = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(255, 82, 82) }
        private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(80, 200, 255) }
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 6f
        }
        private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 42f
        }
        private val fingers = mutableMapOf<Int, Pair<Float, Float>>()
        private var frames = 0
        private var countedAt = startedAt
        private var rateText = context.getString(R.string.frame_test_fps_value, 0)

        override fun onDraw(canvas: Canvas) {
            val now = SystemClock.uptimeMillis()
            val seconds = (now - startedAt) / 1000f
            canvas.drawColor(Color.rgb(16, 18, 28))
            // The grid scrolls one cell a second, so every frame moves it.
            val cell = width / GRID_CELLS.toFloat()
            val shift = (seconds * cell) % cell
            var x = -shift
            while (x < width) {
                canvas.drawLine(x, 0f, x, height.toFloat(), line)
                x += cell
            }
            var y = -shift
            while (y < height) {
                canvas.drawLine(0f, y, width.toFloat(), y, line)
                y += cell
            }
            // A ball across and back every two seconds, bouncing up and down.
            val radius = minOf(width, height) / 14f
            val across = 1f - abs((seconds % 2f) - 1f)
            canvas.drawCircle(radius + across * (width - 2 * radius), height / 2f + sin(seconds * 6f) * height / 4f, radius, ball)
            // A bar that turns once every two seconds.
            canvas.save()
            canvas.rotate(seconds * 180f, width / 2f, height / 2f)
            canvas.drawRect(width / 2f - radius * 3, height / 2f - radius / 4, width / 2f + radius * 3, height / 2f + radius / 4, bar)
            canvas.restore()
            for ((fingerX, fingerY) in fingers.values) canvas.drawCircle(fingerX, fingerY, radius, ring)
            frames++
            if (now - countedAt >= 1000) {
                rateText = context.getString(R.string.frame_test_fps_value, (frames * 1000 / (now - countedAt)).toInt())
                frames = 0
                countedAt = now
            }
            canvas.drawText(title, 32f, 64f, text)
            canvas.drawText(rateText, 32f, 120f, text)
            postInvalidateOnAnimation()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> fingers.clear()
                MotionEvent.ACTION_POINTER_UP -> fingers.remove(event.getPointerId(event.actionIndex))
                else -> for (index in 0 until event.pointerCount) fingers[event.getPointerId(index)] = event.getX(index) to event.getY(index)
            }
            return true
        }
    }

    private companion object {
        const val GRID_CELLS = 12
    }
}
