// The test screen's scene through a virtual display: the display's picture goes through frame generation
package com.yassernull.robiangameturbo.ui.activities.frameGenTest

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import top.niunaijun.blackbox.core.NativeCore

/**
 * The black hole scene drawn on a virtual display of the app's own, with no frame generation of its
 * own, and the display's picture shown in [output] through the engine's display session, as with
 * frame generation over the game: the scene, the display's composition, then frame generation. The test
 * screen's settings are the engine's, so they reach the session as they change. The app may make a
 * private display of its own with no permission, so Shizuku is not needed here.
 */
internal class TestVirtualDisplay(private val context: Context) {
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null

    val running get() = display != null

    /** Main thread. False when the engine's session or the display could not start. */
    fun start(output: Surface, width: Int, height: Int): Boolean {
        stop()
        val reader = NativeCore.startDisplayGame(output, width, height, 0, width, height) ?: run {
            Log.w(TAG, "No frame generation session for the virtual display")
            return false
        }
        val manager = context.getSystemService(DisplayManager::class.java)
        val dpi = context.resources.displayMetrics.densityDpi
        val rate = manager?.getDisplay(Display.DEFAULT_DISPLAY)?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 0f
        val made = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                // At the phone's fastest rate: the display paces the scene on it, as a screen paces a game.
                val config = VirtualDisplayConfig.Builder(NAME, width, height, dpi)
                    .setSurface(reader)
                    .apply { if (rate > 0f) setRequestedRefreshRate(rate) }
                    .build()
                manager?.createVirtualDisplay(config, null, null)
            } else {
                manager?.createVirtualDisplay(NAME, width, height, dpi, reader, 0)
            }
        }.onFailure { Log.e(TAG, "Could not make the virtual display", it) }.getOrNull()
        if (made == null) {
            NativeCore.stopDisplayGame()
            return false
        }
        display = made
        val view = SurfaceView(context)
        view.holder.addCallback(SceneOnDisplay())
        presentation = runCatching {
            Presentation(context, made.display).apply {
                setContentView(view)
                show()
            }
        }.onFailure { Log.e(TAG, "Could not show the scene on the virtual display", it) }.getOrNull()
        if (presentation == null) {
            stop()
            return false
        }
        Log.i(TAG, "Virtual display ${made.display.displayId}: ${width}x$height/$dpi at $rate Hz, scene through frame generation")
        return true
    }

    /** Main thread. The scene stops with its window, then the display, then the session. */
    fun stop() {
        presentation?.let { runCatching { it.dismiss() } }
        presentation = null
        if (display != null) {
            NativeCore.stopVirtualTestScene()
            NativeCore.setVirtualTestDirect(false)
            display?.release()
            display = null
            NativeCore.stopDisplayGame()
        }
    }

    /** The scene in the presentation's surface, on the virtual display. */
    private class SceneOnDisplay : SurfaceHolder.Callback {
        override fun surfaceCreated(holder: SurfaceHolder) = Unit

        override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            NativeCore.stopVirtualTestScene()
            if (width <= 0 || height <= 0 || !holder.surface.isValid) return
            NativeCore.setVirtualTestDirect(true)
            NativeCore.startVirtualTestScene(holder.surface, width, height)
        }

        override fun surfaceDestroyed(holder: SurfaceHolder) {
            NativeCore.stopVirtualTestScene()
        }
    }

    private companion object {
        const val TAG = "TestVirtualDisplay"
        const val NAME = "robian-test-display"
    }
}
