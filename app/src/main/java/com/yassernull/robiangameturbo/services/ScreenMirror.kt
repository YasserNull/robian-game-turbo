package com.yassernull.robiangameturbo.services

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.Surface
import androidx.annotation.RequiresApi

/**
 * A copy of the phone's screen made in Shizuku's process (shell or root), with no question from
 * Android: the ways shell may mirror the screen, each tried in turn. Over the game copies the screen
 * for the engine with it, and the screen recorder for its video.
 */
internal class ScreenMirror(private val name: String, private val displays: () -> DisplayManager?, private val context: () -> Context?) {
    private lateinit var steps: MutableMap<String, String>

    /**
     * A screen mirroring the phone's into [reader]: the hidden mirror at [refreshRate] first, then the
     * way scrcpy copies a screen as shell (at the 60 Hz a virtual display gets by default), then a
     * public screen that mirrors the phone's. What each managed goes in [steps] under "copy".
     */
    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    fun make(reader: Surface, width: Int, height: Int, dpi: Int, refreshRate: Float, steps: MutableMap<String, String>): VirtualDisplay? {
        this.steps = steps
        steps.remove("copy")
        return ratedMirror(reader, width, height, refreshRate) ?: hiddenMirror(reader, width, height)
            ?: publicMirror(reader, width, height, dpi, refreshRate)
    }

    /**
     * DisplayManager.createVirtualDisplay(name, width, height, displayIdToMirror, surface), hidden, as
     * Android writes it, with the rate asked for added: the copy is drawn at most that often, and
     * without it a virtual display runs at 60 Hz.
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun ratedMirror(reader: Surface, width: Int, height: Int, refreshRate: Float): VirtualDisplay? {
        if (refreshRate <= 0f) return null
        return try {
            val builder = VirtualDisplayConfig.Builder(name, width, height, 1)
                .setFlags(DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR)
                .setSurface(reader)
                .setRequestedRefreshRate(refreshRate)
            builder.javaClass.getMethod("setDisplayIdToMirror", Int::class.javaPrimitiveType).invoke(builder, Display.DEFAULT_DISPLAY)
            val config = builder.build()
            val serviceManager = Class.forName("android.os.ServiceManager")
            val binder = serviceManager.getMethod("getService", String::class.java).invoke(null, Context.DISPLAY_SERVICE)
            val service = Class.forName("android.hardware.display.IDisplayManager\$Stub")
                .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
                ?: error("no display service")
            val global = Class.forName("android.hardware.display.DisplayManagerGlobal")
            val callbackType = Class.forName("android.hardware.display.DisplayManagerGlobal\$VirtualDisplayCallback")
            val callback = callbackType.declaredConstructors.first { it.parameterTypes.size == 2 }
                .apply { isAccessible = true }.newInstance(null, null)
            val create = service.javaClass.methods.first { it.name == "createVirtualDisplay" && it.parameterTypes.size == 4 }
            val displayId = create.invoke(service, config, callback, null, context()?.packageName ?: SHELL_PACKAGE) as Int
            val instance = global.getMethod("getInstance").invoke(null)
            val wrap = global.methods.first { it.name == "createVirtualDisplayWrapper" && it.parameterTypes.size == 3 }
            (wrap.invoke(instance, config, callback, displayId) as? VirtualDisplay)
                ?.also { steps["copy"] = "DisplayManager's hidden mirror at $refreshRate Hz" }
        } catch (error: ReflectiveOperationException) {
            steps["copy"] = "mirror at $refreshRate Hz failed: ${(error.cause ?: error).let { "${it.javaClass.simpleName}: ${it.message}" }}"
            Log.w(TAG, "Mirror of the phone's screen at $refreshRate Hz failed", error)
            null
        } catch (error: RuntimeException) {
            steps["copy"] = "mirror at $refreshRate Hz failed: ${error.javaClass.simpleName}: ${error.message}"
            Log.w(TAG, "Mirror of the phone's screen at $refreshRate Hz failed", error)
            null
        }
    }

    private fun hiddenMirror(reader: Surface, width: Int, height: Int): VirtualDisplay? = try {
        val method = DisplayManager::class.java.getMethod(
            "createVirtualDisplay",
            String::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Surface::class.java,
        )
        (method.invoke(null, name, width, height, Display.DEFAULT_DISPLAY, reader) as? VirtualDisplay)
            ?.also { steps["copy"] = "${steps["copy"]?.let { "$it; " }.orEmpty()}DisplayManager's hidden mirror" }
    } catch (error: ReflectiveOperationException) {
        steps["copy"] = "${steps["copy"]?.let { "$it; " }.orEmpty()}hidden mirror failed: ${(error.cause ?: error).let { "${it.javaClass.simpleName}: ${it.message}" }}"
        Log.w(TAG, "Hidden mirror of the phone's screen failed", error)
        null
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun publicMirror(reader: Surface, width: Int, height: Int, dpi: Int, refreshRate: Float): VirtualDisplay? {
        val manager = displays() ?: return null
        val config = VirtualDisplayConfig.Builder(name, width, height, dpi)
            .setFlags(DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR)
            .setSurface(reader)
            .apply { if (refreshRate > 0f) setRequestedRefreshRate(refreshRate) }
            .build()
        return try {
            manager.createVirtualDisplay(config, null, null)?.also { steps["copy"] = "${steps["copy"]?.let { "$it; " }.orEmpty()}public auto mirror" }
        } catch (error: RuntimeException) {
            steps["copy"] = "${steps["copy"]?.let { "$it; " }.orEmpty()}public auto mirror refused: ${error.message}"
            Log.e(TAG, "Could not copy the phone's screen", error)
            null
        }
    }


    private companion object {
        const val TAG = "ScreenMirror"
        const val SHELL_PACKAGE = "com.android.shell"
    }
}
