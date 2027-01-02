// The crosshair's window: in the middle of the whole screen, closed to touch
package com.yassernull.robiangameturbo.services.overlay

import android.content.Context
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import kotlin.math.ceil

/**
 * A window of [type], attached to [windowToken]. [otherApp]: the game under it runs as another app.
 * Android 12 and later keeps touches from going through an overlay to another app when it is less
 * see-through than a limit, so there the crosshair is drawn just within it.
 */
internal class CrosshairWindow(
    private val context: Context,
    private val window: WindowManager,
    private val type: Int,
    private val windowToken: IBinder?,
    private val otherApp: Boolean,
    private val shown: (View) -> Unit,
) {
    private inner class CrosshairView(context: Context) : View(context) {
        override fun onDraw(canvas: Canvas) {
            val look = look ?: return
            Crosshair.draw(canvas, look, width / 2f, height / 2f, pixels(look))
        }
    }

    private var look: CrosshairLook? = null
    private var view: CrosshairView? = null
    private val params = WindowManager.LayoutParams(
        0,
        0,
        type,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        token = windowToken
        if (otherApp && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alpha = context.getSystemService(InputManager::class.java)?.maximumObscuringOpacityForTouch ?: LIMIT
        }
        reachEveryEdge()
    }

    /** Shows [look] in the middle of the screen as it is now, or nothing for null. */
    fun show(look: CrosshairLook?) {
        if (look == null) return hide()
        val screen = window.wholeScreen(windowToken)
        // An even or odd side like the screen's keeps the middle exact.
        val side = ceil(Crosshair.room(pixels(look))).toInt()
        val width = side + (screen.width - side and 1)
        val height = side + (screen.height - side and 1)
        val x = (screen.width - width) / 2
        val y = (screen.height - height) / 2
        val moved = params.width != width || params.height != height || params.x != x || params.y != y
        params.width = width
        params.height = height
        params.x = x
        params.y = y
        val changed = look != this.look
        this.look = look
        val open = view
        if (open != null) {
            if (moved) runCatching { window.updateViewLayout(open, params) }.onFailure { android.util.Log.w(TAG, "Could not move the crosshair", it) }
            if (changed) open.invalidate()
            return
        }
        val created = CrosshairView(context)
        runCatching { window.addView(created, params) }
            .onSuccess {
                view = created
                shown(created)
            }
            .onFailure { android.util.Log.e(TAG, "Could not show the crosshair", it) }
    }

    fun hide() {
        view?.let { runCatching { window.removeView(it) } }
        view = null
    }

    private fun pixels(look: CrosshairLook) = look.sizeDp * context.resources.displayMetrics.density

    private companion object {
        const val TAG = "CrosshairWindow"

        // Android's own limit, where it does not say.
        const val LIMIT = .8f
    }
}
