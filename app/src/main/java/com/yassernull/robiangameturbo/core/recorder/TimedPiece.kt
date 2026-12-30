package com.yassernull.robiangameturbo.core.recorder

import android.media.MediaExtractor
import java.io.File

/**
 * A file whose samples are laid on the recording's clock: its first sample (of the track selected)
 * at [firstUs]. The MP4 writer may have moved a file's own times to start at zero; null keeps them.
 */
internal class TimedPiece(val file: File, private val firstUs: Long?) {
    /** What to add to the selected track's own times, read before its first sample is taken. */
    fun offsetIn(extractor: MediaExtractor): Long {
        val own = extractor.sampleTime
        return if (firstUs == null || firstUs < 0 || own < 0) 0L else firstUs - own
    }
}
