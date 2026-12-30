// The recording's three buttons, around the floating icon
package com.yassernull.robiangameturbo.services.overlay

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.recorder.RecorderControl
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Pause or resume, mute the microphone (or the game's sound, when the microphone is not recorded)
 * and stop, on a slanted arc around the icon: around the diagonal toward the middle of the screen. A tap anywhere else, or a
 * few seconds untouched, puts them away. Their window lies over the icon: a tap on the icon goes
 * to [onIconTap], as if the icon had it, so two quick taps still open the menu. [context] is the
 * one whose files hold the game's profile.
 */
internal class RecordingButtons(
    private val context: Context,
    private val window: WindowManager,
    private val type: Int,
    private val token: IBinder?,
    private val iconSize: Int,
    private val onIconTap: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val hideLater = Runnable { hide() }
    private var view: View? = null

    val shown: Boolean get() = view != null

    /**
     * Shows them around the icon whose middle is at [centerX], [centerY] on a screen of
     * [screenWidth] x [screenHeight].
     */
    fun show(centerX: Int, centerY: Int, screenWidth: Int, screenHeight: Int) {
        hide()
        val running = RecorderControl.running ?: return
        val button = dp(BUTTON_DP)
        val radius = dp(RADIUS_DP)
        val half = radius + button / 2
        val toward = diagonal(centerX, centerY, screenWidth, screenHeight)
        val root = FrameLayout(context).apply {
            // A tap on the icon is the icon's; one between the buttons, or outside them, puts them away.
            setOnTouchListener { _, event ->
                val onIcon = hypot(event.x - half.toDouble(), event.y - half.toDouble()) <= iconSize / 2.0
                when (event.action) {
                    MotionEvent.ACTION_OUTSIDE -> hide()
                    MotionEvent.ACTION_UP -> if (onIcon) onIconTap() else hide()
                }
                true
            }
        }
        val actions = buildList {
            add(Triple(if (RecorderControl.paused) R.drawable.ic_recorder_resume else R.drawable.ic_recorder_pause, if (RecorderControl.paused) R.string.recorder_resume else R.string.recorder_pause) { RecorderControl.togglePause(context) })
            if (running.withMic) {
                add(Triple(if (RecorderControl.micMuted) R.drawable.ic_recorder_mic else R.drawable.ic_recorder_mic_off, if (RecorderControl.micMuted) R.string.recorder_unmute_mic else R.string.recorder_mute_mic) { RecorderControl.toggleMicMute() })
            } else {
                add(Triple(if (RecorderControl.gameMuted) R.drawable.ic_recorder_volume else R.drawable.ic_recorder_volume_off, if (RecorderControl.gameMuted) R.string.recorder_unmute_game else R.string.recorder_mute_game) { RecorderControl.toggleGameMute(context) })
            }
            add(Triple(R.drawable.ic_recorder_stop, R.string.recorder_stop_short) { RecorderControl.stop(context) })
        }
        actions.forEachIndexed { index, (icon, label, act) ->
            val angle = toward + Math.toRadians(SPREAD_DEGREES * (index - (actions.size - 1) / 2.0))
            val item = ImageView(context).apply {
                setImageResource(icon)
                contentDescription = context.getString(label)
                scaleType = ImageView.ScaleType.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (icon == R.drawable.ic_recorder_stop) STOP_COLOR else Color.DKGRAY)
                }
                elevation = dp(6).toFloat()
                setOnClickListener {
                    act()
                    hide()
                }
            }
            root.addView(item, FrameLayout.LayoutParams(button, button).apply {
                leftMargin = (half + radius * cos(angle) - button / 2.0).toInt()
                topMargin = (half + radius * sin(angle) - button / 2.0).toInt()
            })
        }
        val params = WindowManager.LayoutParams(
            half * 2,
            half * 2,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            reachEveryEdge()
            x = centerX - half
            y = centerY - half
            this.token = this@RecordingButtons.token
        }
        runCatching { window.addView(root, params) }.onSuccess {
            view = root
            handler.postDelayed(hideLater, SHOWN_MS)
        }
    }

    // The diagonal from the icon toward the middle of the screen: down and right from the top left, and so on.
    private fun diagonal(centerX: Int, centerY: Int, screenWidth: Int, screenHeight: Int): Double {
        val right = centerX <= screenWidth / 2
        val down = centerY <= screenHeight / 2
        return atan2(if (down) 1.0 else -1.0, if (right) 1.0 else -1.0)
    }

    fun hide() {
        handler.removeCallbacks(hideLater)
        view?.let { runCatching { window.removeView(it) } }
        view = null
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val BUTTON_DP = 44
        const val RADIUS_DP = 64
        const val SPREAD_DEGREES = 45.0
        const val SHOWN_MS = 4_000L
        val STOP_COLOR = Color.rgb(198, 40, 40)
    }
}
