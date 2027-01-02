package com.yassernull.robiangameturbo.core.display

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.yassernull.robiangameturbo.core.preferences.SettingsFolder
import com.yassernull.robiangameturbo.core.preferences.appConfigFile
import top.niunaijun.blackbox.core.NativeCore

/**
 * A game's settings applied to the engine in the app's process (NativeCore.applyVirtualConfig), as
 * they are now and each time the app or the floating menu saves them. Main thread.
 */
internal class ProfileFollower(private val context: Context, private val game: String) {
    private val main = Handler(Looper.getMainLooper())
    private var watch: AutoCloseable? = null

    fun start() {
        apply()
        watch = SettingsFolder.watch(context) { name, _ -> if (name == game) main.post { apply() } }
    }

    fun stop() {
        watch?.close()
        watch = null
    }

    private fun apply() {
        val text = runCatching { appConfigFile(context, game).readText() }.getOrDefault("")
        NativeCore.applyVirtualConfig(text)
    }
}
