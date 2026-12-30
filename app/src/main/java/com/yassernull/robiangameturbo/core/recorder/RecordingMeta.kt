package com.yassernull.robiangameturbo.core.recorder

import java.io.File
import java.util.Locale

/**
 * What the engine wrote about a recording (engine/recorder/recorder.cpp): lines of key=value, and
 * a "part=N videoUs audioUs" line for each closed part, its first samples on the recording's clock,
 * and a "pause=fromUs toUs" line for each paused stretch, in microseconds since the start.
 */
internal class RecordingMeta(private val values: Map<String, String>, val parts: List<Part>, val pauses: List<LongRange>) {
    class Part(val file: File, val firstVideoUs: Long, val firstAudioUs: Long)

    /** CLOCK_MONOTONIC of the recording's time zero, in ns. */
    val startNs: Long get() = values["start_ns"]?.toLongOrNull() ?: 0L

    val startWallMs: Long get() = values["start_wall_ms"]?.toLongOrNull() ?: System.currentTimeMillis()

    /** The parts hold the game's sound. */
    val audio: Boolean get() = values["audio"] == "1"

    /**
     * A time of this recording's clock (since its start, its pauses left out) on [other]'s: both
     * count from their own start on CLOCK_MONOTONIC. Null for a time in a pause of [other]'s, or
     * before its start.
     */
    fun timeOn(other: RecordingMeta, timeUs: Long): Long? {
        if (timeUs < 0) return null
        // The pauses are in µs since the start, on the clock that runs through them.
        var real = timeUs
        for (pause in pauses) {
            if (pause.first <= real) real += pause.last + 1 - pause.first else break
        }
        val sinceStart = real + (startNs - other.startNs) / 1000
        if (sinceStart < 0) return null
        var paused = 0L
        for (pause in other.pauses) {
            if (sinceStart > pause.last) paused += pause.last + 1 - pause.first else if (sinceStart >= pause.first) return null
        }
        return sinceStart - paused
    }

    companion object {
        fun read(folder: File): RecordingMeta {
            val values = HashMap<String, String>()
            val parts = ArrayList<Part>()
            val pauses = ArrayList<LongRange>()
            File(folder, RecordingFiles.META).takeIf(File::isFile)?.readLines().orEmpty().forEach { line ->
                val split = line.indexOf('=')
                if (split <= 0) return@forEach
                val key = line.substring(0, split)
                val value = line.substring(split + 1)
                if (key == "pause") {
                    val fields = value.trim().split(' ').mapNotNull { it.toLongOrNull() }
                    if (fields.size == 2 && fields[1] > fields[0]) pauses += fields[0] until fields[1]
                } else if (key == "part") {
                    val fields = value.trim().split(' ')
                    val index = fields.getOrNull(0)?.toIntOrNull() ?: return@forEach
                    val file = File(folder, String.format(Locale.ROOT, "video-%03d.mp4", index))
                    if (file.isFile && file.length() > 0) {
                        parts += Part(file, fields.getOrNull(1)?.toLongOrNull() ?: -1L, fields.getOrNull(2)?.toLongOrNull() ?: -1L)
                    }
                } else {
                    values[key] = value
                }
            }
            return RecordingMeta(values, parts.sortedBy { it.file.name }, pauses.sortedBy { it.first })
        }
    }
}
