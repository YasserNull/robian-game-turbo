// One watch on the folder of game settings for the whole process
package com.yassernull.robiangameturbo.core.preferences

import android.content.Context
import android.os.Build
import android.os.FileObserver
import java.io.File

/**
 * Files in the settings folder written whole: those written in place end with CLOSE_WRITE, those
 * written beside it and renamed with MOVED_TO.
 *
 * Android's FileObserver keeps one listener for a folder in a process, the last one started, and
 * stopping any of them stops the folder's watch for all: the floating menu's picture request,
 * which also waits on this folder, ended the watch that applied the menu's settings to the engine.
 * So every part of the app listens here, and the one FileObserver lives while anyone listens.
 */
internal object SettingsFolder {
    fun interface Listener {
        /** On the watcher's thread. [event]: FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO. */
        fun written(name: String, event: Int)
    }

    private const val EVENTS = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO

    private val lock = Any()
    private val listeners = LinkedHashSet<Listener>()
    private var observer: FileObserver? = null

    /** [listener] hears each file written in the folder until the returned handle is closed. */
    fun watch(context: Context, listener: Listener): AutoCloseable {
        val dir = appConfigFile(context, "-").parentFile ?: error("No settings folder")
        synchronized(lock) {
            listeners += listener
            if (observer == null) {
                dir.mkdirs()
                observer = create(dir).also { it.startWatching() }
            }
        }
        return AutoCloseable { stop(listener) }
    }

    private fun stop(listener: Listener) {
        synchronized(lock) {
            if (!listeners.remove(listener) || listeners.isNotEmpty()) return
            observer?.stopWatching()
            observer = null
        }
    }

    private fun written(name: String?, event: Int) {
        if (name == null) return
        val kind = event and EVENTS
        if (kind == 0) return
        val now = synchronized(lock) { listeners.toList() }
        now.forEach { runCatching { it.written(name, kind) } }
    }

    private fun create(dir: File): FileObserver = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        object : FileObserver(dir, EVENTS) {
            override fun onEvent(event: Int, path: String?) = written(path, event)
        }
    } else {
        @Suppress("DEPRECATION")
        object : FileObserver(dir.path, EVENTS) {
            override fun onEvent(event: Int, path: String?) = written(path, event)
        }
    }
}
