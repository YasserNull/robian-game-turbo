// Keeps the floating menu's windows for a recording over the game, which cannot see them
package com.yassernull.robiangameturbo.services.overlay

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Point
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.Display
import android.view.PixelCopy
import android.view.Surface
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import com.yassernull.robiangameturbo.core.recorder.MenuTrack
import java.io.File

/**
 * Main thread. While a recording runs over the game, where the menu's windows are left out of screen
 * copies: at every frame of the phone's screen, where each window is; and whenever one is drawn
 * again, its picture, copied from the window's own surface as the screen shows it (MenuTrack). The
 * video then gets the menu as it looked and moved, at the screen's pace.
 */
internal class MenuRecording(private val context: Context, folder: File, windows: List<View>) : Choreographer.FrameCallback {
    // Looks again at a steady pace too: on this phone a frame callback may never come to a service
    // whose only windows are the menu's (a whole recording once kept nothing), so the menu is not
    // left to it alone.
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (System.nanoTime() - lastLook >= LOOK_EVERY_NS) look(System.nanoTime())
            main.postDelayed(this, TICK_MS)
        }
    }
    private var lastLook = 0L
    private var frames = 0
    private var looks = 0

    private val writer = MenuTrack.Writer(File(folder, MenuTrack.FILE))
    private val main = Handler(Looper.getMainLooper())
    private val copies = HandlerThread("MenuRecordingCopy").apply { start() }
    private val copyHandler = Handler(copies.looper)
    private val watched = ArrayList<Watched>()
    private val location = IntArray(2)
    private val screen = Point()
    private var screenWidth = 0
    private var screenHeight = 0
    private var nextId = 1
    private var running = true
    private val name = folder.name
    private var pictures = 0
    private var places = 0

    private inner class Watched(val root: View) {
        val id = nextId++
        var told = false
        // A window is handed over as soon as it is added, before Android attaches it: it is only
        // forgotten once it was attached and then taken off.
        var attachedOnce = false
        var dirty = true
        var copying = false
        var failures = 0
        var last: MenuTrack.Place? = null
        val drawn = ViewTreeObserver.OnDrawListener { dirty = true }

        init {
            root.viewTreeObserver.addOnDrawListener(drawn)
        }

        fun forget() {
            if (root.viewTreeObserver.isAlive) root.viewTreeObserver.removeOnDrawListener(drawn)
        }
    }

    init {
        windows.forEach(::add)
        Log.i(TAG, "Recording $name: keeping the menu, ${watched.size} windows shown")
        Choreographer.getInstance().postFrameCallback(this)
        main.post(tick)
    }

    /** A window of the menu, shown since the recording started. */
    fun add(root: View) {
        if (running && watched.none { it.root === root }) watched += Watched(root)
    }

    fun stop() {
        if (!running) return
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
        main.removeCallbacks(tick)
        watched.forEach(Watched::forget)
        watched.clear()
        writer.close()
        copies.quitSafely()
        Log.i(TAG, "Recording $name: the menu was kept in $pictures pictures and $places places ($looks looks, $frames of them at the screen's frames)")
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        frames++
        look(frameTimeNanos)
        Choreographer.getInstance().postFrameCallback(this)
    }

    // Where the screen and each window are at [ns], and a new picture of a window drawn again.
    private fun look(ns: Long) {
        lastLook = System.nanoTime()
        looks++
        followScreen(ns)
        val each = watched.iterator()
        while (each.hasNext()) {
            val window = each.next()
            step(window, ns)
            if (window.root.isAttachedToWindow) window.attachedOnce = true
            else if (window.attachedOnce) {
                window.forget()
                each.remove()
            }
        }
    }

    // The screen's size as it is turned now: the places are in its pixels.
    private fun followScreen(ns: Long) {
        @Suppress("DEPRECATION")
        context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)?.getRealSize(screen) ?: return
        if (screen.x == screenWidth && screen.y == screenHeight) return
        screenWidth = screen.x
        screenHeight = screen.y
        writer.screen(ns, screenWidth, screenHeight)
    }

    private fun step(window: Watched, ns: Long) {
        val root = window.root
        val shown = root.isAttachedToWindow && root.isShown && root.width > 0 && root.height > 0
        if (!window.told && shown) {
            // Once a window: a menu missing from a recording shows here whether it was ever seen.
            window.told = true
            Log.i(TAG, "Recording $name: menu window ${window.id} ${root.width}x${root.height}, attached ${root.isAttachedToWindow}, shown ${root.isShown}, surface insets ${insetsOf(root).toShortString()}")
        }
        if (!shown) {
            if (window.last != null) writer.gone(window.id, ns)
            window.last = null
            window.dirty = true
            return
        }
        root.getLocationOnScreen(location)
        val params = root.layoutParams as? WindowManager.LayoutParams
        val place = MenuTrack.Place(ns, location[0], location[1], params?.alpha ?: 1f, blurOf(root), cornerOf(root))
        if (!place.sameAs(window.last)) {
            writer.place(window.id, place)
            places++
            window.last = place
        }
        if (window.dirty && !window.copying && window.failures < MOST_FAILURES) copy(window, ns)
    }

    // The window's picture as its surface holds it; drawn again in software where the surface cannot be read.
    private fun copy(window: Watched, ns: Long) {
        val root = window.root
        val width = root.width
        val height = root.height
        val bitmap = runCatching { Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888) }.getOrNull() ?: return
        window.dirty = false
        val surface = surfaceOf(root)
        if (surface == null) {
            runCatching { root.draw(Canvas(bitmap)) }
                .onSuccess { written(window, ns, bitmap) }
                .onFailure {
                    window.failures++
                    bitmap.recycle()
                }
            return
        }
        // The surface can be larger than the window, by its shadow's insets.
        val insets = insetsOf(root)
        val part = Rect(insets.left, insets.top, insets.left + width, insets.top + height)
        window.copying = true
        val asked = runCatching {
            PixelCopy.request(surface, part, bitmap, { result ->
                if (result == PixelCopy.SUCCESS) {
                    main.post { if (running) written(window, ns, bitmap) else bitmap.recycle() }
                } else {
                    bitmap.recycle()
                    Log.w(TAG, "A picture of the menu could not be copied (PixelCopy $result)")
                    main.post {
                        window.copying = false
                        window.dirty = true
                        window.failures++
                    }
                }
            }, copyHandler)
        }
        if (asked.isFailure) {
            Log.w(TAG, "The menu's window could not be copied", asked.exceptionOrNull())
            bitmap.recycle()
            window.copying = false
            window.dirty = true
            window.failures++
        }
    }

    private fun written(window: Watched, ns: Long, bitmap: Bitmap) {
        window.copying = true
        window.failures = 0
        writer.picture(window.id, ns, bitmap) { main.post { window.copying = false } }
        pictures++
    }

    // The window's own surface (ViewRootImpl.mSurface, hidden).
    private fun surfaceOf(root: View): Surface? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return null
        val viewRoot = root.rootSurfaceControl ?: return null
        return runCatching { field(viewRoot.javaClass, "mSurface")?.get(viewRoot) as? Surface }.getOrNull()?.takeIf { it.isValid }
    }

    // WindowManager.LayoutParams.surfaceInsets, hidden: as the window's ViewRootImpl set them (room for
    // its shadow), not as they were handed to addView, which holds none. Reading the latter copied the
    // surface from its corner, so each window came out moved and cut on its right and bottom.
    private fun insetsOf(root: View): Rect {
        val applied = root.parent?.let { viewRoot -> runCatching { field(viewRoot.javaClass, "mWindowAttributes")?.get(viewRoot) as? WindowManager.LayoutParams }.getOrNull() }
        val params = applied ?: root.layoutParams as? WindowManager.LayoutParams ?: return Rect()
        return runCatching { field(WindowManager.LayoutParams::class.java, "surfaceInsets")?.get(params) as? Rect }.getOrNull()?.let(::Rect) ?: Rect()
    }

    // The blur Android draws behind the window's background (Window.setBackgroundBlurRadius), where it draws one.
    private fun blurOf(root: View): Float {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return 0f
        if (context.getSystemService(WindowManager::class.java)?.isCrossWindowBlurEnabled != true) return 0f
        val radius = runCatching { field(root.javaClass, "mBackgroundBlurRadius")?.getInt(root) }.getOrNull() ?: return 0f
        return radius.coerceAtLeast(0).toFloat()
    }

    // The background's round corners, which the blur behind it follows.
    private fun cornerOf(root: View): Float = (root.background as? GradientDrawable)?.cornerRadius ?: 0f

    private fun field(type: Class<*>, name: String): java.lang.reflect.Field? {
        var at: Class<*>? = type
        while (at != null) {
            runCatching { return at!!.getDeclaredField(name).apply { isAccessible = true } }
            at = at.superclass
        }
        return null
    }

    private companion object {
        const val TAG = "MenuRecording"

        // Copies in a row that failed: the window is left as its last picture.
        const val MOST_FAILURES = 10

        // The steady look: every 8 ms, skipped where a frame callback looked in the last 12.
        const val TICK_MS = 8L
        const val LOOK_EVERY_NS = 12_000_000L
    }
}
