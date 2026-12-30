// The recording's three buttons, around the floating icon
package com.yassernull.robiangameturbo.services.overlay

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.AccelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import com.yassernull.robiangameturbo.R
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Pause or resume, mute the microphone (or the game's sound, when the microphone is not recorded)
 * and stop, on a slanted arc around the icon: around the diagonal toward the middle of the screen. A tap anywhere else, or a
 * few seconds untouched, puts them away. Their window lies over the icon: a tap on the icon goes
 * to [onIconTap], as if the icon had it, so two quick taps still open the menu. They act on the
 * recording through [link].
 */
internal class RecordingButtons(
    private val context: Context,
    private val link: RecordingLink,
    private val window: WindowManager,
    private val type: Int,
    private val token: IBinder?,
    private val iconSize: () -> Int,
    private val onIconTap: () -> Unit,
    private val onHidden: () -> Unit,
) {
    private val handler = Handler(Looper.getMainLooper())
    private val hideLater = Runnable { hide() }
    private var view: View? = null
    // Where each button starts from and goes back to: the icon's middle, from its own place.
    private val homes = ArrayList<FloatArray>()

    val shown: Boolean get() = view != null

    /**
     * Shows them around the icon whose middle is at [centerX], [centerY] on a screen of
     * [screenWidth] x [screenHeight].
     */
    fun show(centerX: Int, centerY: Int, screenWidth: Int, screenHeight: Int) {
        hide(animate = false, notify = false)
        val running = link.state() ?: return
        homes.clear()
        val button = dp(BUTTON_DP)
        val radius = dp(RADIUS_DP)
        val half = radius + button / 2
        val toward = diagonal(centerX, centerY, screenWidth, screenHeight)
        val root = FrameLayout(context).apply {
            // Placed by their left margins: in Arabic a right-to-left layout would put them all at its right edge.
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            // A tap on the icon is the icon's; one between the buttons, or outside them, puts them away.
            setOnTouchListener { _, event ->
                val onIcon = hypot(event.x - half.toDouble(), event.y - half.toDouble()) <= iconSize() / 2.0
                when (event.action) {
                    MotionEvent.ACTION_OUTSIDE -> hide()
                    MotionEvent.ACTION_UP -> if (onIcon) onIconTap() else hide()
                }
                true
            }
        }
        val actions = buildList {
            add(Triple(if (running.paused) R.drawable.ic_recorder_resume else R.drawable.ic_recorder_pause, if (running.paused) R.string.recorder_resume else R.string.recorder_pause) { link.togglePause() })
            if (running.withMic) {
                add(Triple(if (running.micMuted) R.drawable.ic_recorder_mic else R.drawable.ic_recorder_mic_off, if (running.micMuted) R.string.recorder_unmute_mic else R.string.recorder_mute_mic) { link.toggleMicMute() })
            } else {
                add(Triple(if (running.gameMuted) R.drawable.ic_recorder_volume else R.drawable.ic_recorder_volume_off, if (running.gameMuted) R.string.recorder_unmute_game else R.string.recorder_mute_game) { link.toggleGameMute() })
            }
            add(Triple(R.drawable.ic_recorder_stop, R.string.recorder_stop_short) { link.stop() })
        }
        actions.forEachIndexed { index, (icon, label, act) ->
            val angle = toward + Math.toRadians(SPREAD_DEGREES * (index - (actions.size - 1) / 2.0))
            val item = ImageView(context).apply {
                setImageResource(icon)
                contentDescription = context.getString(label)
                scaleType = ImageView.ScaleType.CENTER
                // A ripple over the button's own circle when it is pressed.
                background = RippleDrawable(
                    ColorStateList.valueOf(RIPPLE_COLOR),
                    GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(if (icon == R.drawable.ic_recorder_stop) STOP_COLOR else Color.DKGRAY)
                    },
                    null,
                )
                elevation = dp(6).toFloat()
                setOnClickListener {
                    act()
                    hide()
                }
            }
            root.addView(item, FrameLayout.LayoutParams(button, button, Gravity.LEFT or Gravity.TOP).apply {
                leftMargin = (half + radius * cos(angle) - button / 2.0).toInt()
                topMargin = (half + radius * sin(angle) - button / 2.0).toInt()
            })
            // Out of the icon, one after another.
            val fromX = (-radius * cos(angle)).toFloat()
            val fromY = (-radius * sin(angle)).toFloat()
            item.translationX = fromX
            item.translationY = fromY
            item.scaleX = HIDDEN_SCALE
            item.scaleY = HIDDEN_SCALE
            item.alpha = 0f
            homes += floatArrayOf(fromX, fromY)
            item.animate().translationX(0f).translationY(0f).scaleX(1f).scaleY(1f).alpha(1f)
                .setStartDelay(index * STAGGER_MS).setDuration(SHOW_MS).setInterpolator(OvershootInterpolator()).start()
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

    /**
     * Where the icon's middle has to be for the buttons, and the icon, to be wholly on a screen of
     * [screenWidth] x [screenHeight]: where it is ([centerX], [centerY]), or moved in just enough.
     */
    fun place(centerX: Int, centerY: Int, screenWidth: Int, screenHeight: Int): Pair<Int, Int> {
        val button = dp(BUTTON_DP)
        val radius = dp(RADIUS_DP)
        val gap = dp(EDGE_GAP_DP)
        var x = centerX
        var y = centerY
        // Twice: the arc turns with the side of the screen the icon is on, which a move can change.
        repeat(2) {
            val toward = diagonal(x, y, screenWidth, screenHeight)
            val icon = iconSize()
            var left = x - icon / 2
            var top = y - icon / 2
            var right = x + icon / 2
            var bottom = y + icon / 2
            for (index in 0 until BUTTONS) {
                val angle = toward + Math.toRadians(SPREAD_DEGREES * (index - (BUTTONS - 1) / 2.0))
                val buttonX = (x + radius * cos(angle)).toInt()
                val buttonY = (y + radius * sin(angle)).toInt()
                left = minOf(left, buttonX - button / 2)
                top = minOf(top, buttonY - button / 2)
                right = maxOf(right, buttonX + button / 2)
                bottom = maxOf(bottom, buttonY + button / 2)
            }
            x += maxOf(0, gap - left) - maxOf(0, right - (screenWidth - gap))
            y += maxOf(0, gap - top) - maxOf(0, bottom - (screenHeight - gap))
        }
        return x to y
    }

    // The diagonal from the icon toward the middle of the screen: down and right from the top left, and so on.
    private fun diagonal(centerX: Int, centerY: Int, screenWidth: Int, screenHeight: Int): Double {
        val right = centerX <= screenWidth / 2
        val down = centerY <= screenHeight / 2
        return atan2(if (down) 1.0 else -1.0, if (right) 1.0 else -1.0)
    }

    /** Puts them away, back into the icon; at once without [animate]. [onHidden] is told, unless not to [notify]. */
    fun hide(animate: Boolean = true, notify: Boolean = true) {
        handler.removeCallbacks(hideLater)
        val root = view as? FrameLayout ?: return
        view = null
        if (notify) onHidden()
        if (!animate) {
            runCatching { window.removeView(root) }
            return
        }
        for (index in 0 until root.childCount) {
            val item = root.getChildAt(index)
            val home = homes.getOrNull(index) ?: floatArrayOf(0f, 0f)
            item.isClickable = false
            item.animate().cancel()
            item.animate().translationX(home[0]).translationY(home[1]).scaleX(HIDDEN_SCALE).scaleY(HIDDEN_SCALE).alpha(0f)
                .setStartDelay(0).setDuration(HIDE_MS).setInterpolator(AccelerateInterpolator()).start()
        }
        // The window goes once they are back in the icon.
        handler.postDelayed({ runCatching { window.removeView(root) } }, HIDE_MS)
    }

    private fun dp(value: Int) = (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val BUTTON_DP = 44
        const val RADIUS_DP = 64
        const val SPREAD_DEGREES = 45.0
        const val BUTTONS = 3
        const val EDGE_GAP_DP = 8
        const val SHOWN_MS = 4_000L
        const val SHOW_MS = 220L
        const val HIDE_MS = 150L
        const val STAGGER_MS = 40L
        const val HIDDEN_SCALE = .3f
        val RIPPLE_COLOR = Color.argb(90, 255, 255, 255)
        val STOP_COLOR = Color.rgb(198, 40, 40)
    }
}
