// The recorder's own floating icon: over every app while a recording runs and no game's icon is shown
package com.yassernull.robiangameturbo.services.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.recorder.RecorderControl
import com.yassernull.robiangameturbo.ui.menu.MenuStyle
import kotlin.math.abs

/**
 * Only controls the recording: a tap shows pause, mute and stop around it, as the game's icon does,
 * and it has no menu. It takes the place where the game's icon was left, and its size and
 * transparency (MenuStyle). [update] shows or removes
 * it as the recording and the game icons ([GameIcons]) change.
 */
internal class RecorderBubble(context: Context) : ContextWrapper(context) {
    private val window = getSystemService(WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var size = dp(MenuStyle.ICON_SIZE.default)
    private var closedAlpha = 1f

    @Suppress("DEPRECATION")
    private val params = WindowManager.LayoutParams(
        size,
        size,
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        reachEveryEdge()
    }
    private val icon = ImageView(this).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.DKGRAY)
        }
        clipToOutline = true
        elevation = dp(6).toFloat()
        setOnTouchListener(DragListener())
    }
    private var attached = false
    private var animator: ValueAnimator? = null

    // A tap on the icon while they are out puts them away.
    private val buttons = RecordingButtons(this, LocalRecording(this), window, params.type, null, iconSize = { size }, onIconTap = { showButtons() }, onHidden = { goHome() })

    // The icon moved in from an edge so that the buttons fit: they come once it is there.
    private var showButtonsLater: Runnable? = null

    /** Shown while a recording runs, no game's icon is and the app may draw over others. */
    fun update() {
        val wanted = RecorderControl.running != null && !GameIcons.any() && (Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this))
        if (wanted) show() else remove()
    }

    fun close() = remove()

    private fun show() {
        if (attached) return
        animator?.cancel()
        // As the menu's settings have them now.
        val style = MenuStyle(this)
        size = dp(style.iconSize)
        closedAlpha = 1f - style.iconTransparency / 100f
        icon.setImageDrawable(style.iconPicture?.let { BitmapDrawable(resources, it) } ?: getDrawable(R.mipmap.ic_launcher))
        params.width = size
        params.height = size
        val (x, y) = IconHome.read(this, places())
        params.x = x
        params.y = y
        icon.alpha = closedAlpha
        runCatching { window.addView(icon, params) }
            .onSuccess { attached = true }
            .onFailure { Log.e(TAG, "Could not show the recorder's icon", it) }
    }

    private fun remove() {
        showButtonsLater?.let(handler::removeCallbacks)
        showButtonsLater = null
        buttons.hide(animate = false, notify = false)
        animator?.cancel()
        if (attached) runCatching { window.removeView(icon) }
        attached = false
    }

    // Shows the buttons, or puts them away; an icon at an edge first moves in so that they fit.
    private fun showButtons() {
        showButtonsLater?.let(handler::removeCallbacks)
        showButtonsLater = null
        if (buttons.shown) {
            buttons.hide()
            return
        }
        val screen = window.wholeScreen(null)
        val (centerX, centerY) = buttons.place(params.x + size / 2, params.y + size / 2, screen.width, screen.height)
        fade(1f)
        if (centerX == params.x + size / 2 && centerY == params.y + size / 2) {
            buttons.show(centerX, centerY, screen.width, screen.height)
            return
        }
        moveTo(centerX - size / 2, centerY - size / 2)
        val later = Runnable {
            showButtonsLater = null
            buttons.show(centerX, centerY, screen.width, screen.height)
        }
        showButtonsLater = later
        handler.postDelayed(later, SNAP_MS)
    }

    // Back to where it was left, a little see-through.
    private fun goHome() {
        if (!attached) return
        val (x, y) = IconHome.read(this, places())
        moveTo(x, y)
        fade(closedAlpha)
    }

    private fun moveTo(x: Int, y: Int) {
        val fromX = params.x
        val fromY = params.y
        animator?.cancel()
        if (fromX == x && fromY == y) return
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = SNAP_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                val done = animation.animatedValue as Float
                params.x = fromX + ((x - fromX) * done).toInt()
                params.y = fromY + ((y - fromY) * done).toInt()
                place()
            }
            start()
        }
    }

    private fun place() {
        if (attached) runCatching { window.updateViewLayout(icon, params) }
    }

    private fun fade(alpha: Float) {
        icon.animate().cancel()
        icon.animate().alpha(alpha).setDuration(SNAP_MS).start()
    }

    private fun places() = window.wholeScreen(null).let { IconPlaces(it.width, it.height, size, dp(EDGE_GAP_DP)) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private inner class DragListener : android.view.View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var moved = false

        override fun onTouch(view: android.view.View, event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    animator?.cancel()
                    fade(1f)
                    downX = event.rawX
                    downY = event.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > dp(5) || abs(dy) > dp(5)) moved = true
                    if (moved) {
                        val places = places()
                        params.x = places.x(startX + dx)
                        params.y = places.y(startY + dy)
                        place()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moved) IconHome.save(this@RecorderBubble, places(), params.x, params.y)
                    if (!moved && event.action == MotionEvent.ACTION_UP) showButtons() else fade(closedAlpha)
                }
            }
            return true
        }
    }

    private companion object {
        const val TAG = "RecorderBubble"
        const val EDGE_GAP_DP = 8
        const val SNAP_MS = 220L
    }
}
