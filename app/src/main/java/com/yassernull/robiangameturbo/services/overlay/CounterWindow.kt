// The counters over a game, in a small window that can be dragged and remembers where it was left
package com.yassernull.robiangameturbo.services.overlay

import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.text.Spanned
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.yassernull.robiangameturbo.R
import java.util.function.Consumer

/**
 * A window of [type] for the counter text and graph, attached to [windowToken].
 * Its background blurs the game behind it where the phone can (Android 12 and
 * later, with cross-window blur on); elsewhere a plain tint stands in, darker
 * for the same setting.
 */
internal class CounterWindow(context: Context, private val window: WindowManager, private val type: Int, private val windowToken: IBinder?) : ContextWrapper(context) {
    private var x = getSharedPreferences(PREFS, 0).getInt("x", dp(12))
    private var y = getSharedPreferences(PREFS, 0).getInt("y", dp(155))
    private val label = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        setTextColor(Color.WHITE)
        // Readable with no background behind it.
        setShadowLayer(dp(2).toFloat(), 0f, dp(1).toFloat(), Color.argb(170, 0, 0, 0))
    }
    private val graph = CounterGraph(this)
    private val content = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12), dp(8), dp(12), dp(8))
        addView(label)
        addView(graph, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        setOnTouchListener(DragListener())
    }
    private var dialog: Dialog? = null
    private var blurListener: Consumer<Boolean>? = null
    private var blurAvailable = false
    private var cornerDp = -1
    private var blur = -1
    private var shownGraph = View.GONE

    /**
     * Shows [text], kept on screen, with corners [cornerDp] round, a background
     * [blur] percent strong and, unless null, a graph of [frameRates].
     */
    fun show(text: CharSequence, cornerDp: Int, blur: Int, frameRates: List<Int>?) {
        graph.visibility = if (frameRates == null) View.GONE else View.VISIBLE
        frameRates?.let(graph::show)
        val shown = dialog
        if (shown != null && cornerDp == this.cornerDp && blur == this.blur && label.text.toString() == text.toString() && (label.text is Spanned) == (text is Spanned) && graph.visibility == shownGraph) return
        label.text = text
        label.visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        shownGraph = graph.visibility
        val screen = window.wholeScreen(windowToken)
        content.measure(
            View.MeasureSpec.makeMeasureSpec(screen.width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screen.height, View.MeasureSpec.AT_MOST),
        )
        x = x.coerceIn(0, (screen.width - content.measuredWidth).coerceAtLeast(0))
        y = y.coerceIn(0, (screen.height - content.measuredHeight).coerceAtLeast(0))
        val counterWindow = (shown ?: open() ?: return).window ?: return
        if (cornerDp != this.cornerDp || blur != this.blur) {
            this.cornerDp = cornerDp
            this.blur = blur
            applyLook(counterWindow)
        }
        moveTo(counterWindow)
    }

    fun hide() {
        dialog?.let { runCatching { it.dismiss() } }
        dialog = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) blurListener?.let { window.removeCrossWindowBlurEnabledListener(it) }
        blurListener = null
        cornerDp = -1
        blur = -1
    }

    private fun open(): Dialog? {
        @Suppress("DEPRECATION")
        val windowContext = runCatching {
            // An accessibility overlay comes from the service's own window manager, never a window context.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && windowToken == null && type != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
                createDisplayContext(window.defaultDisplay).createWindowContext(type, null)
            } else {
                this
            }
        }.getOrElse {
            android.util.Log.e(TAG, "Could not create the counter's window context", it)
            return null
        }
        val created = Dialog(windowContext, R.style.Theme_RobianGameTurbo_FloatingPanel)
        val counterWindow = created.window ?: return null
        (content.parent as? ViewGroup)?.removeView(content)
        created.setContentView(content)
        created.setCanceledOnTouchOutside(false)
        counterWindow.setType(type)
        counterWindow.setFormat(PixelFormat.TRANSLUCENT)
        // A game may turn hardware acceleration off for its own windows; the counter cannot be drawn without it.
        counterWindow.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED)
        counterWindow.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        counterWindow.setGravity(Gravity.TOP or Gravity.START)
        counterWindow.setLayout(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT)
        counterWindow.attributes = counterWindow.attributes.apply {
            token = windowToken
            x = this@CounterWindow.x
            y = this@CounterWindow.y
            reachEveryEdge()
        }
        // Under the status bar the window would push its content down by the bar's height.
        @Suppress("DEPRECATION")
        counterWindow.decorView.setOnApplyWindowInsetsListener { _, insets -> insets.consumeSystemWindowInsets() }
        applyLook(counterWindow)
        runCatching { created.show() }.onFailure {
            android.util.Log.e(TAG, "Could not show the FPS counter", it)
            return null
        }
        dialog = created
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val listener = Consumer<Boolean> { enabled ->
                if (dialog === created) {
                    blurAvailable = enabled
                    applyLook(counterWindow)
                }
            }
            runCatching { window.addCrossWindowBlurEnabledListener(mainExecutor, listener) }
                .onSuccess { blurListener = listener }
                .onFailure { android.util.Log.w(TAG, "Window backdrop blur is unavailable", it) }
        }
        return created
    }

    // 0 leaves nothing behind the figures; 100 is the strongest blur, or without
    // one the darkest tint.
    private fun applyLook(counterWindow: Window) {
        val strength = blur.coerceIn(0, 100)
        val tint = if (blurAvailable) strength * BLURRED_TINT / 100 else strength * PLAIN_TINT / 100
        // Window backdrop blur follows this drawable's rounded bounds.
        counterWindow.setBackgroundDrawable(
            GradientDrawable().apply {
                cornerRadius = dp(cornerDp.coerceAtLeast(0)).toFloat()
                setColor(Color.argb(tint, 40, 40, 40))
            },
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            counterWindow.setBackgroundBlurRadius(if (blurAvailable) dp(MAX_BLUR_DP) * strength / 100 else 0)
        }
    }

    private fun moveTo(counterWindow: Window) {
        val attributes = counterWindow.attributes
        if (attributes.x == x && attributes.y == y) return
        counterWindow.attributes = attributes.apply {
            x = this@CounterWindow.x
            y = this@CounterWindow.y
        }
    }

    private inner class DragListener : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX
                    downY = event.rawY
                    startX = x
                    startY = y
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val width = view.width.takeIf { it > 0 } ?: dp(150)
                    val height = view.height.takeIf { it > 0 } ?: dp(40)
                    val screen = window.wholeScreen(windowToken)
                    x = (startX + (event.rawX - downX).toInt()).coerceIn(0, (screen.width - width).coerceAtLeast(0))
                    y = (startY + (event.rawY - downY).toInt()).coerceIn(0, (screen.height - height).coerceAtLeast(0))
                    dialog?.window?.let(::moveTo)
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    getSharedPreferences(PREFS, 0).edit().putInt("x", x).putInt("y", y).apply()
                    return true
                }
            }
            return true
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val TAG = "CounterWindow"
        const val PREFS = "virtual_fps_overlay"
        const val MAX_BLUR_DP = 24
        const val BLURRED_TINT = 110
        const val PLAIN_TINT = 200
    }
}
