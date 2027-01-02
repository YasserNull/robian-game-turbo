// What the app knows of each recording it saved, beyond the video file itself
package com.yassernull.robiangameturbo.core.recorder

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.mutableStateMapOf
import java.io.File
import java.util.Properties

/**
 * One small file for each saved recording, named by its id: where the video went and how long it
 * took to make. The video's own size, length and picture are read from the video. Recordings saved
 * before this was kept have no file, and no processing time.
 */
internal object RecordingHistory {
    private const val FOLDER = "recording-history"

    class Entry(
        val id: String,
        val uri: Uri,
        val name: String,
        val startedWallMs: Long,
        val savedWallMs: Long,
        val processingMs: Long,
    )

    /** The recordings being saved now, by id, with how far each is, from 0 to 1. Main thread. */
    val saving = mutableStateMapOf<String, Float>()

    private val main = Handler(Looper.getMainLooper())

    private fun folder(context: Context) = File(context.filesDir, FOLDER)

    /** Any thread. */
    fun progress(id: String, done: Float) = main.post { saving[id] = done.coerceIn(0f, 1f) }

    /** Any thread: [id] is no longer being saved. */
    fun ended(id: String) = main.post { saving.remove(id) }

    /** [uri] was saved for recording [id], after [processingMs] of work. */
    fun saved(context: Context, id: String, uri: Uri, name: String, startedWallMs: Long, processingMs: Long, savedWallMs: Long = System.currentTimeMillis()) {
        val values = Properties().apply {
            setProperty("uri", uri.toString())
            setProperty("name", name)
            setProperty("started_wall_ms", startedWallMs.toString())
            setProperty("saved_wall_ms", savedWallMs.toString())
            setProperty("processing_ms", processingMs.toString())
        }
        runCatching {
            val dir = folder(context).apply { mkdirs() }
            File(dir, id).outputStream().use { values.store(it, null) }
        }
    }

    fun all(context: Context): List<Entry> = folder(context).listFiles().orEmpty().mapNotNull { file ->
        runCatching {
            val values = Properties().apply { file.inputStream().use(::load) }
            Entry(
                file.name,
                Uri.parse(values.getProperty("uri") ?: return@runCatching null),
                values.getProperty("name").orEmpty(),
                values.getProperty("started_wall_ms")?.toLongOrNull() ?: 0L,
                values.getProperty("saved_wall_ms")?.toLongOrNull() ?: 0L,
                values.getProperty("processing_ms")?.toLongOrNull() ?: -1L,
            )
        }.getOrNull()
    }

    /** The recording at [uri] was deleted. */
    fun forget(context: Context, uri: Uri) {
        all(context).filter { it.uri == uri }.forEach { File(folder(context), it.id).delete() }
    }

    /** The recording at [from] is now at [to], named [name]. */
    fun moved(context: Context, from: Uri, to: Uri, name: String) {
        for (entry in all(context).filter { it.uri == from }) {
            saved(context, entry.id, to, name, entry.startedWallMs, entry.processingMs, entry.savedWallMs)
        }
    }
}
