// Asks the game for the picture behind the menu through files beside its settings
package com.yassernull.robiangameturbo.services.overlay

import android.content.Context
import android.os.FileObserver
import com.yassernull.robiangameturbo.core.preferences.SettingsFolder
import java.io.File

/** One request. [arrived] runs on the watcher's thread. */
internal class GamePictureRequest(
    private val context: Context,
    settings: File,
    val number: Int,
    private val arrived: (GamePictureReply) -> Unit,
) {
    private val answer = File(settings.parentFile, gamePictureName(settings.name))
    private val ask = File(answer.path + ".ask")

    private var watch: AutoCloseable? = null

    // A renamed file is whole.
    private fun written(name: String, event: Int) {
        if (event != FileObserver.MOVED_TO || name != answer.name) return
        val reply = runCatching { readGamePicture(answer.readBytes()) }.getOrNull() ?: return
        if (reply.number != number) return
        answer.delete()
        arrived(reply)
    }

    fun send() {
        runCatching {
            answer.parentFile?.mkdirs()
            answer.delete()
            if (watch == null) watch = SettingsFolder.watch(context, ::written)
            val whole = File(ask.path + ".tmp")
            whole.writeText(number.toString())
            whole.renameTo(ask)
        }
    }

    fun close() {
        watch?.close()
        watch = null
        ask.delete()
        answer.delete()
    }
}
