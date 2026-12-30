package com.yassernull.robiangameturbo.core.recorder

import android.content.Context
import java.io.File

/**
 * Where the engine leaves a recording: a folder for each, named by its id, in "recordings" beside
 * the folder of the game profiles (the app's own files in the virtual environment, the game's in a
 * patched game; the module's game keeps it in its own data, see engine/recorder/README.md).
 * It holds the video in parts (video-000.mp4, ...), "meta" and, once the engine closed it, "done".
 */
object RecordingFiles {
    const val FOLDER = "recordings"
    const val DONE = "done"
    const val META = "meta"

    fun folder(context: Context): File = File(context.filesDir, FOLDER)

    fun recording(context: Context, id: String): File = File(folder(context), id)

    /** The engine closed the recording [id] of [game] by itself. Only seen where its files are this process's. */
    fun ended(context: Context, game: String, id: String): Boolean = File(recording(context, id), DONE).isFile

    fun started(context: Context, game: String, id: String) = Unit

    fun stopped(context: Context, game: String, id: String) = Unit
}
