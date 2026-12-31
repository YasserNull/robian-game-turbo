package com.yassernull.robiangameturbo.core.display

import android.content.Context
import android.os.Build
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import com.yassernull.robiangameturbo.core.preferences.appConfigFile
import top.niunaijun.blackbox.core.NativeCore

/**
 * A game's settings applied to the engine in the app's process (NativeCore.applyVirtualConfig), as
 * they are now and each time the app or the floating menu saves them. Main thread.
 */
internal class ProfileFollower(private val context: Context, private val game: String) {
    private val main = Handler(Looper.getMainLooper())
    private var observer: FileObserver? = null

    fun start() {
        apply()
        val dir = appConfigFile(context, game).parentFile ?: return
        dir.mkdirs()
        val events = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO
        val written: (String?) -> Unit = { name -> if (name == game) main.post { apply() } }
        val watching = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(dir, events) {
                override fun onEvent(event: Int, path: String?) = written(path)
            }
        } else {
            @Suppress("DEPRECATION")
            object : FileObserver(dir.path, events) {
                override fun onEvent(event: Int, path: String?) = written(path)
            }
        }
        watching.startWatching()
        observer = watching
    }

    fun stop() {
        observer?.stopWatching()
        observer = null
    }

    private fun apply() {
        val text = runCatching { appConfigFile(context, game).readText() }.getOrDefault("")
        NativeCore.applyVirtualConfig(text)
    }
}
