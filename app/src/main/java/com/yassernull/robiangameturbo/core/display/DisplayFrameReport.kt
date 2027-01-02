package com.yassernull.robiangameturbo.core.display

import android.content.Context
import com.yassernull.robiangameturbo.core.preferences.appConfigFile
import java.io.File

/**
 * Writes the frame counts of frame generation over the game where the floating menu and counter read a game's
 * (readFrameReports): beside the game's settings, as "<game>.fps.<source>", in the engine's own
 * format, "native generated frameTenths displayed". The engine runs in the app here, and its counts
 * reach the app through NativeCore.getDisplayGameStats instead of the file the virtual
 * environment's games write.
 */
internal class DisplayFrameReport(context: Context, game: String) {
    private val file: File = appConfigFile(context, game).let { File(it.parentFile, "${it.name}.fps.display") }

    /** [stats] as getDisplayGameStats gives them: native, generated, displayed, frameTenths. */
    fun write(stats: IntArray?) {
        if (stats == null || stats.size < 4) return
        val temporary = File(file.path + ".tmp")
        runCatching {
            temporary.writeText("${stats[0]} ${stats[1]} ${stats[3]} ${stats[2]}\n")
            temporary.renameTo(file)
        }
    }

    fun remove() {
        file.delete()
    }
}
