package com.yassernull.robiangameturbo.core.recorder

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.roundToLong

/**
 * The sound of [pieces], decoded and turned into [rate] Hz with [channels] channels on the
 * recording's clock: frame n is n / [rate] seconds after its start. Silence where it has none.
 * [cuts] are stretches of the pieces' own times (in µs since the start) left out, as the
 * recording's pauses are: what follows one moves back by its length.
 */
internal class TimelineSound(
    private val pieces: List<TimedPiece>,
    private val rate: Int,
    private val channels: Int,
    private val gain: Float,
    private val cuts: List<LongRange> = emptyList(),
) {
    private var buffer = FloatArray(rate * channels)
    private var buffered = 0   // frames in buffer, from [position]
    private var position = 0L  // the frame of the timeline buffer[0] is
    private var piece = 0
    private var extractor: MediaExtractor? = null
    private var decoder: MediaCodec? = null
    private var offsetUs = 0L
    private var inputDone = false
    private var sourceRate = 0
    private var sourceChannels = 0
    private var sourceFloat = false
    private val info = MediaCodec.BufferInfo()

    private var decodedAll = false

    // Tries in a row that brought nothing out of the decoder; past [MOST_EMPTY_TRIES] the piece ends.
    private var emptyTries = 0

    /** Everything decoded and handed out. */
    val ended: Boolean get() = decodedAll && buffered == 0

    /** Adds the next [frames] frames, times its gain, to [out]. */
    fun addTo(out: FloatArray, frames: Int) {
        while (buffered < frames && !decodedAll) {
            // A piece that cannot be read ends there; the next one goes on.
            if (!runCatching { decodeSome() }.getOrDefault(false)) finishPiece()
        }
        val count = minOf(frames, buffered)
        for (i in 0 until count * channels) out[i] += buffer[i] * gain
        // What is handed out leaves the buffer.
        System.arraycopy(buffer, count * channels, buffer, 0, (buffered - count) * channels)
        buffered -= count
        position += frames
    }

    private fun open(): Boolean {
        while (piece < pieces.size) {
            val current = pieces[piece]
            val opened = runCatching {
                val source = MediaExtractor().apply { setDataSource(current.file.path) }
                val track = (0 until source.trackCount).firstOrNull { source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                if (track == null) {
                    source.release()
                    null
                } else {
                    source.selectTrack(track)
                    offsetUs = current.offsetIn(source)
                    val format = source.getTrackFormat(track)
                    val codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
                    codec.configure(format, null, null, 0)
                    codec.start()
                    source to codec
                }
            }.getOrNull()
            if (opened != null) {
                extractor = opened.first
                decoder = opened.second
                inputDone = false
                return true
            }
            ++piece
        }
        return false
    }

    private fun finishPiece() {
        emptyTries = 0
        decoder?.let { runCatching { it.stop() }; it.release() }
        extractor?.release()
        decoder = null
        extractor = null
        ++piece
        if (piece >= pieces.size) decodedAll = true
    }

    /** Decodes a little more; false when the piece is done. */
    private fun decodeSome(): Boolean {
        if (decoder == null && !open()) {
            decodedAll = true
            return true
        }
        val codec = decoder!!
        val source = extractor!!
        if (!inputDone) {
            val index = codec.dequeueInputBuffer(10_000)
            if (index >= 0) {
                val input = codec.getInputBuffer(index)!!
                val size = source.readSampleData(input, 0)
                if (size < 0) {
                    codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    codec.queueInputBuffer(index, 0, size, source.sampleTime, 0)
                    source.advance()
                }
            }
        }
        val index = codec.dequeueOutputBuffer(info, 10_000)
        if (index == MediaCodec.INFO_TRY_AGAIN_LATER) {
            // A decoder that stops answering (some never hand back the end of a cut-off file)
            // ends its piece instead of holding the recording's saving up for good.
            if (++emptyTries > MOST_EMPTY_TRIES) {
                android.util.Log.w("RecorderFinish", "A sound decoder stopped answering; its piece ends there")
                return false
            }
        } else {
            emptyTries = 0
        }
        when {
            index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> readFormat(codec.outputFormat)
            index >= 0 -> {
                val output = codec.getOutputBuffer(index)
                if (output != null && info.size > 0) {
                    if (sourceRate == 0) readFormat(codec.outputFormat)
                    output.position(info.offset)
                    output.limit(info.offset + info.size)
                    val timeUs = info.presentationTimeUs + offsetUs
                    if (cuts.none { timeUs in it }) place(output.slice().order(ByteOrder.nativeOrder()), timeUs - cuts.sumOf { if (it.last < timeUs) it.last + 1 - it.first else 0L })
                }
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return false
            }
        }
        return true
    }

    private fun readFormat(format: MediaFormat) {
        sourceRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        sourceChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        sourceFloat = format.containsKey(MediaFormat.KEY_PCM_ENCODING) && format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
    }

    // Decoded samples at their time: resampled, their channels matched, appended.
    private fun place(data: ByteBuffer, timeUs: Long) {
        if (sourceRate <= 0 || sourceChannels <= 0) return
        val bytes = if (sourceFloat) 4 else 2
        val sourceFrames = data.remaining() / (bytes * sourceChannels)
        if (sourceFrames <= 0) return
        fun read(frame: Int, channel: Int): Float {
            val at = (frame * sourceChannels + minOf(channel, sourceChannels - 1)) * bytes
            return if (sourceFloat) data.getFloat(at) else data.getShort(at) / 32768f
        }
        val frames = (sourceFrames.toLong() * rate / sourceRate).toInt()
        val start = (timeUs.toDouble() * rate / 1_000_000.0).roundToLong()
        var end = position + buffered
        var skip = 0
        if (start > end) {
            // A gap: silence up to it, at most a minute (a time that makes no sense is not filled).
            val gap = (start - end).coerceAtMost(rate * 60L).toInt()
            grow(gap)
            java.util.Arrays.fill(buffer, buffered * channels, (buffered + gap) * channels, 0f)
            buffered += gap
            end += gap
        } else if (start < end) {
            skip = (end - start).coerceAtMost(frames.toLong()).toInt()
        }
        if (skip >= frames) return
        grow(frames - skip)
        val step = sourceRate.toDouble() / rate
        for (i in skip until frames) {
            val exact = i * step
            val first = floor(exact).toInt().coerceAtMost(sourceFrames - 1)
            val second = minOf(first + 1, sourceFrames - 1)
            val fraction = (exact - first).toFloat()
            val at = buffered * channels
            if (channels == 1) {
                var sum = 0f
                for (c in 0 until sourceChannels) sum += read(first, c) + (read(second, c) - read(first, c)) * fraction
                buffer[at] = sum / sourceChannels
            } else {
                for (c in 0 until channels) buffer[at + c] = read(first, c) + (read(second, c) - read(first, c)) * fraction
            }
            ++buffered
        }
    }

    private fun grow(frames: Int) {
        val needed = (buffered + frames) * channels
        if (needed > buffer.size) buffer = buffer.copyOf(maxOf(needed, buffer.size * 2))
    }

    fun release() {
        decoder?.let { runCatching { it.stop() }; it.release() }
        extractor?.release()
        decoder = null
        extractor = null
    }

    private companion object {
        // 10 ms each: two seconds with nothing from the decoder.
        const val MOST_EMPTY_TRIES = 200
    }
}

private const val LENGTH_SLACK_SECONDS = 11L

/** An AAC encoder fed float frames on the recording's clock. */
private class AacEncoder(private val rate: Int, private val channels: Int, bitrate: Int) {
    val codec: MediaCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels)
        format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
        format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK * channels * 2 * 2)
        configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        start()
    }
    var format: MediaFormat? = null
    val waiting = ArrayList<Pair<ByteArray, MediaCodec.BufferInfo>>()
    var ended = false
    private var frames = 0L
    private val info = MediaCodec.BufferInfo()

    /** Queues [count] frames of [samples]; null [samples] ends the stream. */
    fun feed(samples: FloatArray?, count: Int, sink: (ByteBuffer, MediaCodec.BufferInfo) -> Unit) {
        var tries = 0
        while (true) {
            val index = codec.dequeueInputBuffer(10_000)
            if (index < 0) {
                drain(sink)
                // An encoder that takes nothing for two seconds is not going to.
                check(++tries <= MOST_FULL_TRIES) { "The sound encoder stopped taking sound" }
                continue
            }
            val input = codec.getInputBuffer(index)!!.order(ByteOrder.nativeOrder())
            input.clear()
            val timeUs = frames * 1_000_000L / rate
            if (samples == null) {
                codec.queueInputBuffer(index, 0, 0, timeUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            } else {
                for (i in 0 until count * channels) input.putShort((samples[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort())
                codec.queueInputBuffer(index, 0, count * channels * 2, timeUs, 0)
                frames += count
            }
            break
        }
        drain(sink)
    }

    fun drain(sink: (ByteBuffer, MediaCodec.BufferInfo) -> Unit, timeoutUs: Long = 0) {
        while (!ended) {
            val index = codec.dequeueOutputBuffer(info, timeoutUs)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> format = codec.outputFormat
                index >= 0 -> {
                    val output = codec.getOutputBuffer(index)
                    if (output != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        output.position(info.offset)
                        output.limit(info.offset + info.size)
                        sink(output, info)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) ended = true
                }
                else -> return
            }
        }
    }

    fun release() {
        runCatching { codec.stop() }
        codec.release()
    }

    companion object {
        const val CHUNK = 1024
        private const val MOST_FULL_TRIES = 200
    }
}

/**
 * The recording's sound as the user set it: the game's and the microphone's, at their volumes,
 * mixed into one AAC track or kept as two, written to [output]. False when there is nothing to
 * write or it failed.
 */
internal fun writeSound(output: File, sources: List<TimelineSound>, separate: Boolean, rate: Int, channels: Int, bitrate: Int, lengthUs: Long, stop: () -> Unit): Boolean {
    if (sources.isEmpty()) return false
    val encoders = if (separate) sources.map { AacEncoder(rate, channels, bitrate) } else listOf(AacEncoder(rate, channels, bitrate))
    val muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    val tracks = IntArray(encoders.size) { -1 }
    var started = false
    fun sinkFor(which: Int): (ByteBuffer, MediaCodec.BufferInfo) -> Unit = { data, info ->
        val encoder = encoders[which]
        if (!started && encoders.all { it.format != null }) {
            encoders.forEachIndexed { i, e -> tracks[i] = muxer.addTrack(e.format!!) }
            muxer.start()
            started = true
            // What came before every format was known, in order.
            encoders.forEachIndexed { i, e ->
                e.waiting.forEach { (bytes, held) -> muxer.writeSampleData(tracks[i], ByteBuffer.wrap(bytes), held) }
                e.waiting.clear()
            }
        }
        if (started) {
            muxer.writeSampleData(tracks[which], data, info)
        } else {
            val bytes = ByteArray(data.remaining()).also { data.get(it) }
            encoder.waiting += bytes to MediaCodec.BufferInfo().apply { set(0, bytes.size, info.presentationTimeUs, info.flags) }
        }
    }
    val chunk = AacEncoder.CHUNK
    val mixes = Array(encoders.size) { FloatArray(chunk * channels) }
    // No longer than the recording, with room for its last key frame's gap (ten seconds at most):
    // a piece whose time is wrong would otherwise add silence far past its end.
    val mostFrames = lengthUs * rate / 1_000_000L + rate * LENGTH_SLACK_SECONDS
    var written = 0L
    return try {
        while (!sources.all { it.ended } && written < mostFrames) {
            stop()
            written += chunk
            mixes.forEach { it.fill(0f) }
            sources.forEachIndexed { i, source -> source.addTo(mixes[if (separate) i else 0], chunk) }
            encoders.forEachIndexed { i, encoder -> encoder.feed(mixes[i], chunk, sinkFor(i)) }
        }
        encoders.forEachIndexed { i, encoder ->
            encoder.feed(null, 0, sinkFor(i))
            val until = System.nanoTime() + 3_000_000_000L
            while (!encoder.ended && System.nanoTime() < until) encoder.drain(sinkFor(i), 10_000)
        }
        started
    } finally {
        encoders.forEach { it.release() }
        sources.forEach { it.release() }
        if (started) runCatching { muxer.stop() }
        runCatching { muxer.release() }
    }
}
