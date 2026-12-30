package com.yassernull.robiangameturbo.core.recorder

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.FileDescriptor
import java.nio.ByteBuffer

/** One track of the saved file: the [ordinal]th track whose type starts with [kind] in each piece, one after the other. */
internal class TrackPieces(val kind: String, val pieces: List<TimedPiece>, val ordinal: Int = 0)

/**
 * Writes [tracks] into one MP4 at [output], their samples copied as they are, in the order of
 * their times on the recording's clock, the picture turned by [rotation] degrees when it is played.
 * False when nothing could be written.
 */
internal fun mergeTracks(output: FileDescriptor, tracks: List<TrackPieces>, rotation: Int = 0, progress: (Long) -> Unit): Boolean {
    val readers = tracks.mapNotNull { Reader.open(it) }
    if (readers.isEmpty()) return false
    val muxer = MediaMuxer(output, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    var started = false
    return try {
        if (rotation != 0) muxer.setOrientationHint(rotation)
        readers.forEach { it.muxerTrack = muxer.addTrack(it.format) }
        muxer.start()
        started = true
        val info = MediaCodec.BufferInfo()
        var written = 0
        while (true) {
            val next = readers.filter { it.hasSample }.minByOrNull { it.timeUs } ?: break
            if (next.write(muxer, info)) ++written
            if (written % 64 == 0) progress(next.timeUs)
        }
        written > 0
    } finally {
        readers.forEach { it.close() }
        if (started) runCatching { muxer.stop() }
        runCatching { muxer.release() }
    }
}

private class Reader(private val track: TrackPieces, val format: MediaFormat) {
    var muxerTrack = -1
    private var piece = -1
    private var extractor: MediaExtractor? = null
    private var offsetUs = 0L
    private var lastUs = Long.MIN_VALUE
    private var buffer = ByteBuffer.allocateDirect(bufferSize(format))

    val hasSample: Boolean get() = extractor != null
    val timeUs: Long get() = (extractor?.sampleTime ?: 0L) + offsetUs

    fun write(muxer: MediaMuxer, info: MediaCodec.BufferInfo): Boolean {
        val source = extractor ?: return false
        buffer.clear()
        val size = runCatching { source.readSampleData(buffer, 0) }.getOrDefault(-1)
        var wrote = false
        if (size > 0) {
            // Samples of a track must come in order: equal times are a microsecond apart.
            var time = source.sampleTime + offsetUs
            if (time <= lastUs) time = lastUs + 1
            lastUs = time
            val key = source.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            info.set(0, size, time, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            muxer.writeSampleData(muxerTrack, buffer, info)
            wrote = true
        }
        if (size < 0 || !source.advance()) nextPiece()
        return wrote
    }

    // The next piece that has the track, or none.
    fun nextPiece() {
        extractor?.release()
        extractor = null
        while (++piece < track.pieces.size) {
            val current = track.pieces[piece]
            val opened = runCatching { MediaExtractor().apply { setDataSource(current.file.path) } }.getOrNull() ?: continue
            val index = indexIn(opened, track)
            if (index < 0) {
                opened.release()
                continue
            }
            opened.selectTrack(index)
            if (opened.sampleTime < 0) {
                opened.release()
                continue
            }
            offsetUs = current.offsetIn(opened)
            extractor = opened
            return
        }
    }

    fun close() {
        extractor?.release()
        extractor = null
    }

    companion object {
        fun open(track: TrackPieces): Reader? {
            for (piece in track.pieces) {
                val format = runCatching {
                    MediaExtractor().run {
                        try {
                            setDataSource(piece.file.path)
                            indexIn(this, track).takeIf { it >= 0 }?.let { getTrackFormat(it) }
                        } finally {
                            release()
                        }
                    }
                }.getOrNull() ?: continue
                return Reader(track, format).also { it.nextPiece() }.takeIf { it.hasSample }
            }
            return null
        }

        fun indexIn(extractor: MediaExtractor, track: TrackPieces): Int {
            var seen = 0
            for (i in 0 until extractor.trackCount) {
                if (extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME)?.startsWith(track.kind) != true) continue
                if (seen++ == track.ordinal) return i
            }
            return -1
        }

        private fun bufferSize(format: MediaFormat): Int {
            val asked = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
            return maxOf(asked, 16 * 1024 * 1024)
        }
    }
}
