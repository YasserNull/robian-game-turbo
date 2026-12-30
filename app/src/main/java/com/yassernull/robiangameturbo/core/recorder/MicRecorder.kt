package com.yassernull.robiangameturbo.core.recorder

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.util.Log
import java.io.File
import java.nio.ByteOrder
import kotlin.concurrent.thread

/**
 * The microphone beside a recording: AAC in [FILE] in the recording's folder, and in [START_FILE]
 * the CLOCK_MONOTONIC time of its first sample, so it is laid on the engine's clock afterwards.
 * Runs where the microphone may be used: the app's recording service, or a patched game that has
 * the permission.
 */
internal class MicRecorder(private val folder: File, private val noiseSuppression: Boolean = false, private val echoCancel: Boolean = false) {
    private val effects = ArrayList<AudioEffect>()
    @Volatile private var running = false

    /** Silence is recorded in place of the microphone, so it stays on the recording's clock. */
    @Volatile var muted = false
    private var worker: Thread? = null

    /** False when the microphone cannot be opened (no permission, used by another app). */
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        folder.mkdirs()
        val minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minimum <= 0) return false
        val record = runCatching {
            AudioRecord(MediaRecorder.AudioSource.MIC, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, CHUNK * 2 * 4))
        }.getOrNull() ?: return false
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return false
        }
        // The phone's own processing, where it has it: nothing changes where it does not.
        if (noiseSuppression && NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(record.audioSessionId)?.also { it.enabled = true; effects += it } }
        if (echoCancel && AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(record.audioSessionId)?.also { it.enabled = true; effects += it } }
        val codec = runCatching {
            MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC).apply {
                val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 1)
                format.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                format.setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
                format.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK * 2 * 2)
                configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                start()
            }
        }.getOrNull()
        if (codec == null) {
            record.release()
            return false
        }
        runCatching { record.startRecording() }
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            record.release()
            codec.release()
            return false
        }
        running = true
        worker = thread(name = "RecorderMic") { run(record, codec) }
        return true
    }

    fun stop() {
        running = false
        worker?.join(5_000)
        worker = null
    }

    private fun run(record: AudioRecord, codec: MediaCodec) {
        val muxer = MediaMuxer(File(folder, FILE).path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        val info = MediaCodec.BufferInfo()
        val chunk = ShortArray(CHUNK)
        var firstNs = -1L
        var frames = 0L
        fun drain(timeoutUs: Long): Boolean {
            while (true) {
                val index = codec.dequeueOutputBuffer(info, timeoutUs)
                when {
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    }
                    index >= 0 -> {
                        val buffer = codec.getOutputBuffer(index)
                        if (buffer != null && track >= 0 && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                            muxer.writeSampleData(track, buffer, info)
                        }
                        codec.releaseOutputBuffer(index, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                    }
                    else -> return false
                }
            }
        }
        try {
            while (running) {
                val read = record.read(chunk, 0, chunk.size)
                if (read <= 0) continue
                if (firstNs < 0) {
                    // When the first sample was taken, on the clock the engine uses.
                    val stamp = AudioTimestamp()
                    firstNs = if (record.getTimestamp(stamp, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS) {
                        stamp.nanoTime - stamp.framePosition * 1_000_000_000L / RATE
                    } else {
                        System.nanoTime() - read * 1_000_000_000L / RATE
                    }
                    File(folder, START_FILE).writeText(firstNs.toString())
                }
                val index = codec.dequeueInputBuffer(20_000)
                if (index >= 0) {
                    val input = codec.getInputBuffer(index) ?: continue
                    input.clear()
                    input.order(ByteOrder.nativeOrder())
                    val count = minOf(read, input.remaining() / 2)
                    val silent = muted
                    for (i in 0 until count) input.putShort(if (silent) 0 else chunk[i])
                    codec.queueInputBuffer(index, 0, count * 2, frames * 1_000_000L / RATE, 0)
                    frames += count
                }
                drain(0)
            }
            val index = codec.dequeueInputBuffer(100_000)
            if (index >= 0) codec.queueInputBuffer(index, 0, 0, frames * 1_000_000L / RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val until = System.nanoTime() + 2_000_000_000L
            while (System.nanoTime() < until && !drain(20_000)) {}
        } catch (error: Exception) {
            Log.w(TAG, "Microphone recording stopped", error)
        } finally {
            effects.forEach { runCatching { it.release() } }
            effects.clear()
            runCatching { record.stop() }
            record.release()
            runCatching { codec.stop() }
            codec.release()
            if (track >= 0) runCatching { muxer.stop() }
            runCatching { muxer.release() }
        }
    }

    companion object {
        const val FILE = "mic.m4a"
        const val START_FILE = "mic_start_ns"
        const val RATE = 48_000
        private const val CHUNK = 1024
        private const val BITRATE = 128_000
        private const val TAG = "RecorderMic"
    }
}
