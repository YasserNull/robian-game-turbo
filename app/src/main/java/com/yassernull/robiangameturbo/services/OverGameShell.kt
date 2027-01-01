package com.yassernull.robiangameturbo.services

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.SurfaceControl
import androidx.annotation.RequiresApi

/**
 * Over the game, in Shizuku's process (shell or root): a copy of the phone's screen for the engine to
 * read, and the layer the engine's frames are shown on, over the game. Shell may do both; the app may
 * not, which is why it asked Android each time and needed an accessibility service.
 *
 * What it relies on (AOSP):
 * - Shell's manifest holds ACCESS_SURFACE_FLINGER, CAPTURE_VIDEO_OUTPUT and READ_FRAME_BUFFER.
 * - SurfaceFlinger adds a layer with no parent to the screen only for a caller with
 *   ACCESS_SURFACE_FLINGER, and keeps eTrustedOverlayChanged only from such a caller
 *   (layer_state_t::sanitize). A trusted layer lets touches through to the game under it.
 * - A layer with eLayerSkipScreenshot is left out of screen copies, so the copy has the game and not
 *   the frames shown over it.
 *
 * Every step logs what it managed, so one test tells which of them Android allowed.
 */
internal class OverGameShell(private val displays: () -> DisplayManager?, private val context: () -> Context?) {
    private var mirror: VirtualDisplay? = null
    private var layer: SurfaceControl? = null
    private var output: Surface? = null
    private val steps = linkedMapOf<String, String>()
    private var frontWay: String? = null

    @Synchronized
    fun mirrorPhone(reader: Surface?, width: Int, height: Int, dpi: Int, refreshRate: Float): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return GameDisplayCodes.UNSUPPORTED
        if (reader == null || !reader.isValid || width <= 0 || height <= 0 || dpi <= 0) return GameDisplayCodes.NO_SURFACE
        releaseMirror()
        steps.remove("copy")
        // The hidden mirror at the phone's fastest rate first, then the way scrcpy copies a screen as
        // shell (at the 60 Hz a virtual display gets by default), then a public screen that mirrors the phone's.
        val made = ratedMirror(reader, width, height, refreshRate) ?: hiddenMirror(reader, width, height)
            ?: publicMirror(reader, width, height, dpi, refreshRate)
            ?: return GameDisplayCodes.REFUSED
        mirror = made
        val id = made.display.displayId
        // Its rate bounds the game frames the engine gets: a copy at 60 Hz gives 60 at most.
        val rate = made.display.refreshRate
        steps["copy rate"] = "$rate Hz"
        Log.i(TAG, "Copy of the phone's screen: screen $id, ${width}x$height/$dpi at $rate Hz, ${steps["copy"]}")
        return id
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
            val builder = VirtualDisplayConfig.Builder(MIRROR_NAME, width, height, 1)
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
        (method.invoke(null, MIRROR_NAME, width, height, Display.DEFAULT_DISPLAY, reader) as? VirtualDisplay)
            ?.also { steps["copy"] = "${steps["copy"]?.let { "$it; " }.orEmpty()}DisplayManager's hidden mirror" }
    } catch (error: ReflectiveOperationException) {
        steps["copy"] = "${steps["copy"]?.let { "$it; " }.orEmpty()}hidden mirror failed: ${(error.cause ?: error).let { "${it.javaClass.simpleName}: ${it.message}" }}"
        Log.w(TAG, "Hidden mirror of the phone's screen failed", error)
        null
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun publicMirror(reader: Surface, width: Int, height: Int, dpi: Int, refreshRate: Float): VirtualDisplay? {
        val manager = displays() ?: return null
        val config = VirtualDisplayConfig.Builder(MIRROR_NAME, width, height, dpi)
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

    @Synchronized
    fun setMirrorSurface(reader: Surface?) {
        mirror?.surface = reader?.takeIf { it.isValid }
    }

    @Synchronized
    fun resizeMirror(width: Int, height: Int, dpi: Int) {
        if (width > 0 && height > 0 && dpi > 0) mirror?.resize(width, height, dpi)
    }

    /**
     * The layer the frames are shown on: added to the phone's screen as shell, over everything, then
     * moved just above [anchor] (one of the app's windows, under its floating menu) where Android
     * allows it. Trusted, so touches pass to the game; left out of screen copies.
     */
    @Synchronized
    fun showOver(anchor: Bundle?, width: Int, height: Int): Surface? {
        releaseLayer()
        if (width <= 0 || height <= 0) return null
        val made = try {
            SurfaceControl.Builder()
                .setName(LAYER_NAME)
                .setBufferSize(width, height)
                .setFormat(PixelFormat.RGBA_8888)
                .setOpaque(true)
                .build()
        } catch (error: RuntimeException) {
            steps["layer"] = "not made: ${error.message}"
            Log.e(TAG, "Could not make the layer over the game", error)
            return null
        }
        val transaction = SurfaceControl.Transaction()
        steps["layer stack"] = hidden("setLayerStack") {
            transaction.javaClass.getMethod("setLayerStack", SurfaceControl::class.java, Int::class.javaPrimitiveType)
                .invoke(transaction, made, Display.DEFAULT_DISPLAY)
        }
        transaction.setLayer(made, Int.MAX_VALUE)
        val anchorLayer = anchorOf(anchor)
        steps["under the menu"] = if (anchorLayer == null) {
            "no anchor: over everything, the floating menu under it"
        } else {
            hidden("setRelativeLayer") {
                transaction.javaClass.getMethod("setRelativeLayer", SurfaceControl::class.java, SurfaceControl::class.java, Int::class.javaPrimitiveType)
                    .invoke(transaction, made, anchorLayer, 1)
            }
        }
        steps["trusted"] = trust(transaction, made)
        steps["left out of copies"] = hidden("setSkipScreenshot") {
            transaction.javaClass.getMethod("setSkipScreenshot", SurfaceControl::class.java, Boolean::class.javaPrimitiveType)
                .invoke(transaction, made, true)
        }
        transaction.setVisibility(made, true)
        try {
            transaction.apply()
        } catch (error: RuntimeException) {
            steps["layer"] = "not shown: ${error.message}"
            Log.e(TAG, "SurfaceFlinger refused the layer over the game", error)
            made.release()
            return null
        }
        layer = made
        steps["layer"] = "${width}x$height"
        val surface = Surface(made)
        output = surface
        Log.i(TAG, "Layer over the game: ${describe()}")
        return surface
    }

    /**
     * One of the app's windows left out of screen copies, as the layer is: the copy otherwise shows
     * the floating menu's icon again, late, under the real one.
     */
    fun leaveOutOfCopies(window: Bundle?): String {
        val windowLayer = anchorOf(window) ?: return "no window"
        val transaction = SurfaceControl.Transaction()
        val done = hidden("setSkipScreenshot") {
            transaction.javaClass.getMethod("setSkipScreenshot", SurfaceControl::class.java, Boolean::class.javaPrimitiveType)
                .invoke(transaction, windowLayer, true)
            transaction.apply()
        }
        windowLayer.release()
        return done
    }

    /** setTrustedOverlay takes a boolean, or on later Android a TrustedOverlay value (ENABLED is 2). */
    private fun trust(transaction: SurfaceControl.Transaction, made: SurfaceControl): String {
        val type = transaction.javaClass
        val withBoolean = runCatching { type.getMethod("setTrustedOverlay", SurfaceControl::class.java, Boolean::class.javaPrimitiveType) }.getOrNull()
        if (withBoolean != null) return hidden("setTrustedOverlay(boolean)") { withBoolean.invoke(transaction, made, true) }
        val withValue = runCatching { type.getMethod("setTrustedOverlay", SurfaceControl::class.java, Int::class.javaPrimitiveType) }.getOrNull()
            ?: return "no setTrustedOverlay"
        return hidden("setTrustedOverlay(int)") { withValue.invoke(transaction, made, TRUSTED_OVERLAY_ENABLED) }
    }

    private fun anchorOf(anchor: Bundle?): SurfaceControl? = runCatching {
        anchor?.classLoader = SurfaceControl::class.java.classLoader
        @Suppress("DEPRECATION")
        anchor?.getParcelable<SurfaceControl>(ANCHOR_KEY)?.takeIf { it.isValid }
    }.onFailure { Log.w(TAG, "No anchor for the layer over the game", it) }.getOrNull()

    /** [call] on a hidden method: "ok", or why it failed. */
    private inline fun hidden(name: String, call: () -> Unit): String = try {
        call()
        "$name ok"
    } catch (error: ReflectiveOperationException) {
        val cause = error.cause ?: error
        Log.w(TAG, "$name failed", cause)
        "$name failed: ${cause.javaClass.simpleName}: ${cause.message}"
    } catch (error: RuntimeException) {
        Log.w(TAG, "$name failed", error)
        "$name failed: ${error.javaClass.simpleName}: ${error.message}"
    }

    @Synchronized
    fun setShown(shown: Boolean) {
        val shownLayer = layer ?: return
        runCatching { SurfaceControl.Transaction().setVisibility(shownLayer, shown).apply() }
            .onFailure { Log.w(TAG, "Could not show or hide the layer over the game", it) }
    }

    @Synchronized
    fun release() {
        releaseMirror()
        releaseLayer()
    }

    private fun releaseMirror() {
        mirror?.release()
        mirror = null
    }

    private fun releaseLayer() {
        output?.release()
        output = null
        layer?.let { shown ->
            // Off the screen: remove() is hidden, reparent to nothing is its public form.
            runCatching { SurfaceControl.Transaction().reparent(shown, null).apply() }
            shown.release()
        }
        layer = null
    }

    @Synchronized
    fun describe(): String = steps.entries.joinToString("; ") { "${it.key}: ${it.value}" }.ifEmpty { "nothing yet" }

    /**
     * The package of the app in front: the top activity of the focused task
     * (IActivityTaskManager.getFocusedRootTaskInfo), else of the first running task, which shell
     * sees for every app (REAL_GET_TASKS). Logs the way that worked, once, or why none did.
     */
    @Synchronized
    fun frontPackage(): String? {
        val failures = mutableListOf<String>()
        val front = focusedTask(failures) ?: runningTask(failures)
        val way = if (front != null) (if (failures.isEmpty()) "focused task" else "running tasks") else "none: ${failures.joinToString("; ")}"
        if (way != frontWay) Log.i(TAG, "App in front read by $way")
        frontWay = way
        return front
    }

    @SuppressLint("PrivateApi")
    private fun focusedTask(failures: MutableList<String>): String? = try {
        val service = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
        val info = service.javaClass.getMethod("getFocusedRootTaskInfo").invoke(service)
        (info?.javaClass?.getField("topActivity")?.get(info) as? android.content.ComponentName)?.packageName
            .also { if (it == null) failures += "no focused task" }
    } catch (error: ReflectiveOperationException) {
        failures += "focused task: ${(error.cause ?: error).let { "${it.javaClass.simpleName}: ${it.message}" }}"
        null
    } catch (error: RuntimeException) {
        failures += "focused task: ${error.javaClass.simpleName}: ${error.message}"
        null
    }

    private fun runningTask(failures: MutableList<String>): String? = try {
        val manager = context()?.getSystemService(android.app.ActivityManager::class.java)
        @Suppress("DEPRECATION")
        manager?.getRunningTasks(1)?.firstOrNull()?.topActivity?.packageName
            .also { if (it == null) failures += "no running task" }
    } catch (error: RuntimeException) {
        failures += "running tasks: ${error.javaClass.simpleName}: ${error.message}"
        null
    }

    companion object {
        private const val TAG = "OverGameShell"
        private const val MIRROR_NAME = "robian-over-game-copy"
        private const val SHELL_PACKAGE = "com.android.shell"
        private const val LAYER_NAME = "robian-over-game"
        private const val ANCHOR_KEY = "anchor"

        // gui::TrustedOverlay::ENABLED
        private const val TRUSTED_OVERLAY_ENABLED = 2

        /** The Bundle showOver takes: the app's [layer] to place the frames just above. */
        fun anchor(layer: SurfaceControl): Bundle = Bundle().apply { putParcelable(ANCHOR_KEY, layer) }
    }
}
