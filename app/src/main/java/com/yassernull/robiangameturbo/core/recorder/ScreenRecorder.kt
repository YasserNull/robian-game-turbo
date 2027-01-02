package com.yassernull.robiangameturbo.core.recorder

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Display
import com.yassernull.robiangameturbo.services.GameDisplayCodes
import com.yassernull.robiangameturbo.services.IGameDisplayUserService
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min

/**
 * The whole screen, as Android composes it: the game, the floating menu and any app opened after
 * it, at the display's own rate (frames the display never shows are not in it). Its files are laid
 * out as the engine's (engine/recorder/README.md), so a recording is saved the same way: the video
 * and the game's sound (what apps let Android capture) in video-000.mp4, "meta" and "done".
 */
internal class ScreenRecorder(
    private val context: Context,
    // Android's screen sharing, or null where Shizuku's process copies the screen instead ([shell]).
    private val projection: MediaProjection?,
    private val shell: IGameDisplayUserService?,
    private val folder: File,
    private val values: Map<String, String>,
    private val withSound: Boolean,
    leftOut: Set<Int>,
) {
    // The apps whose sound is left out: the app's own (the virtual environment's games play as it)
    // and the module's games whose engine records their sound. More come while it records.
    private val leftOut: MutableSet<Int> = java.util.Collections.synchronizedSet(HashSet(leftOut + android.os.Process.myUid()))
    @Volatile private var leftOutChanged = false
    private val startNs = System.nanoTime()
    private val startWallMs = System.currentTimeMillis()
    private val timeline = PauseTimeline(startNs)
    // Taken around the muxer. Android's writer can hold a sample forever, and Stop must not wait for it forever.
    private val lock = ReentrantLock()
    private var muxer: MediaMuxer? = null
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxing = false
    private val waiting = ArrayList<Pending>()
    private var bytesWritten = 0L
    private var firstVideoUs = -1L
    private var firstAudioUs = -1L
    private var lastVideoUs = -1L
    private var lastAudioUs = -1L
    private var framesEncoded = 0L
    private var width = 0
    private var height = 0

    private var video: MediaCodec? = null
    private var display: VirtualDisplay? = null
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null
    private val callbacks = HandlerThread("RecorderScreen").apply { start() }
    @Volatile private var stopping = false
    @Volatile private var needKeyFrame = false
    @Volatile private var gameMuted = false
    private var expectsSound = false
    private var sound: SoundSource? = null

    private class Pending(val track: Int, val data: ByteArray, val timeUs: Long, val flags: Int)

    /** Recorded through Android's screen sharing, which the service's foreground has to say. */
    val sharesScreen: Boolean get() = projection != null

    /** False when the screen cannot be recorded (no encoder takes its size). */
    fun start(): Boolean {
        folder.mkdirs()
        val screen = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return false
        val (screenWidth, screenHeight) = screenSize(screen)
        val (long, short) = RecorderCodecs.recordedSize(RecorderSettings.resolution(values[RecorderSettings.RESOLUTION_KEY]), screenWidth, screenHeight)
        val landscape = screenWidth >= screenHeight
        val refresh = screen.refreshRate.toInt().coerceAtLeast(30)
        val asked = RecorderSettings.captureFps(values[RecorderSettings.CAPTURE_FPS_KEY])
        val fps = if (asked > 0) min(asked, refresh) else refresh
        val codec = RecorderSettings.codec(values[RecorderSettings.CODEC_KEY]).let { if (it in RecorderCodecs.available) it else RecorderCodecs.available.firstOrNull() ?: RecorderSettings.AVC }
        val mime = RecorderCodecs.mime(codec)
        // Sizes the encoder may refuse are tried again on its steps of 16.
        for (align in listOf(2, 16)) {
            width = ((if (landscape) long else short) / align * align).coerceAtLeast(align)
            height = ((if (landscape) short else long) / align * align).coerceAtLeast(align)
            video = runCatching { encoder(mime, codec, fps) }.onFailure { Log.w(TAG, "The $mime encoder refused ${width}x$height", it) }.getOrNull()
            if (video != null) break
        }
        val encoder = video ?: return false
        val surface = encoder.createInputSurface()
        encoder.start()
        val handler = Handler(callbacks.looper)
        val dpi = context.resources.displayMetrics.densityDpi
        if (projection != null) {
            projection.registerCallback(object : MediaProjection.Callback() {
                // Stopped from the system's own controls: the recording ends, as with Stop.
                override fun onStop() {
                    if (!stopping) RecorderControl.stopFromSystem(context)
                }
            }, handler)
            display = projection.createVirtualDisplay("RobianRecorder", width, height, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, handler)
        } else {
            // Shizuku's process copies the screen into the encoder, at the rate recorded.
            val copy = runCatching { shell?.mirrorForRecording(surface, width, height, dpi, fps.toFloat()) }
                .onFailure { Log.w(TAG, "Shizuku could not copy the screen", it) }.getOrNull() ?: GameDisplayCodes.FAILED
            Log.i(TAG, "Screen copied through Shizuku: ${if (copy >= 0) "screen $copy" else "refused ($copy)"}; ${runCatching { shell?.describeRecording() }.getOrNull()}")
            if (copy < 0) {
                runCatching { encoder.stop() }
                encoder.release()
                video = null
                return false
            }
        }
        val audio = if (withSound && Build.VERSION.SDK_INT >= 29) runCatching { openSound() }.onFailure { Log.w(TAG, "The screen's sound cannot be recorded", it) }.getOrNull() else null
        sound = audio?.first
        expectsSound = audio != null
        muxer = MediaMuxer(File(folder, "video-000.mp4").path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        File(folder, RecordingFiles.META).writeText(
            "start_wall_ms=$startWallMs\nstart_ns=$startNs\naudio=${if (audio != null) 1 else 0}\nmode=screen\ncapture_fps=$fps\n",
        )
        videoThread = thread(name = "RecorderScreenVideo") { drainVideo(encoder) }
        if (audio != null) audioThread = thread(name = "RecorderScreenSound") { recordSound(audio.first, audio.second) }
        return true
    }

    fun setPaused(paused: Boolean) {
        timeline.setPaused(paused, System.nanoTime())
        if (!paused) {
            // The frame after a pause has to be a key frame, or the file breaks there.
            needKeyFrame = true
            video?.let { runCatching { it.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) } }
        }
    }

    fun setGameMuted(muted: Boolean) {
        gameMuted = muted
    }

    /** The sound of [uid] is left out from now: its game's engine records it. */
    fun leaveOut(uid: Int) {
        if (leftOut.add(uid)) leftOutChanged = true
    }

    /** Ends the recording and closes its files. Blocks for a moment. */
    fun stop() {
        if (stopping) return
        stopping = true
        display?.release()
        display = null
        if (projection == null) runCatching { shell?.releaseRecordingMirror() }
        runCatching { video?.signalEndOfInputStream() }
        videoThread?.join(5_000)
        // A read from Shizuku's pipe may wait for sound that does not come.
        sound?.interrupt()
        audioThread?.join(5_000)
        runCatching { video?.stop() }
        video?.release()
        video = null
        runCatching { projection?.stop() }
        callbacks.quitSafely()
        if (lock.tryLock(STUCK_WAIT_S, TimeUnit.SECONDS)) {
            try {
                if (muxing) runCatching { muxer?.stop() }.onFailure { Log.w(TAG, "The screen recording did not close", it) }
                runCatching { muxer?.release() }
                muxer = null
            } finally {
                lock.unlock()
            }
        } else {
            // The thread writing the video is still inside the muxer, which cannot be closed under it.
            Log.e(TAG, "The file writer is stuck after $bytesWritten bytes: the recording could not be closed")
        }
        val pauses = timeline.pauses(System.nanoTime()).joinToString("") { "pause=${it.first / 1000} ${it.last / 1000}\n" }
        File(folder, RecordingFiles.META).appendText(
            "width=$width\nheight=$height\nframes_encoded=$framesEncoded\nparts=1\nend=stopped\npart=0 $firstVideoUs $firstAudioUs\n$pauses",
        )
        File(folder, RecordingFiles.DONE).createNewFile()
    }

    private fun encoder(mime: String, codec: String, fps: Int): MediaCodec {
        val format = MediaFormat.createVideoFormat(mime, width, height)
        format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
        format.setInteger(MediaFormat.KEY_BIT_RATE, bitrate(codec, fps))
        format.setInteger(MediaFormat.KEY_FRAME_RATE, fps)
        format.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, RecorderSettings.keyframeSeconds(values[RecorderSettings.KEYFRAME_KEY]))
        format.setInteger(
            MediaFormat.KEY_BITRATE_MODE,
            if (RecorderSettings.bitrateMode(values[RecorderSettings.BITRATE_MODE_KEY]) == RecorderSettings.CBR) MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR else MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR,
        )
        // Frames come only when the screen changes: a still screen repeats its last one.
        format.setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / fps * 4)
        format.setInteger(MediaFormat.KEY_PRIORITY, 0)
        val encoder = MediaCodec.createEncoderByType(mime)
        try {
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        } catch (error: Exception) {
            encoder.release()
            throw error
        }
        return encoder
    }

    // As the engine chooses it (engine/recorder/video.cpp): from the size, the rate and the quality.
    private fun bitrate(codec: String, fps: Int): Int {
        val factor = RecorderSettings.qualityFactor(values[RecorderSettings.QUALITY_KEY])
        val asked = RecorderSettings.bitrateMbps(values[RecorderSettings.BITRATE_KEY])
        if (factor <= 0f && asked > 0) return asked * 1_000_000
        val bitsPerPixel = if (codec == RecorderSettings.AVC) 0.10 else 0.07
        val automatic = width.toDouble() * height * fps * bitsPerPixel * (if (factor > 0f) factor else 1f)
        return automatic.toLong().coerceIn(4_000_000L, 500_000_000L).toInt()
    }

    private fun drainVideo(encoder: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val index = encoder.dequeueOutputBuffer(info, 20_000)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    addTrack(video = true, encoder.outputFormat)
                } else if (index >= 0) {
                    val buffer = encoder.getOutputBuffer(index)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (buffer != null && info.size > 0 && !config) {
                        // The encoder's times are System.nanoTime's, the recording's clock.
                        val atNs = info.presentationTimeUs * 1000
                        val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
                        if (key) needKeyFrame = false
                        if (!timeline.pausedAt(atNs) && !needKeyFrame) {
                            write(true, buffer, info, timeline.at(atNs) / 1000)
                            ++framesEncoded
                        }
                    }
                    encoder.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                } else if (stopping && index == MediaCodec.INFO_TRY_AGAIN_LATER && display == null && videoEnded()) {
                    return
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "The screen's video stopped", error)
        }
    }

    // After signalEndOfInputStream the end comes within a moment; this only keeps a stuck encoder from hanging Stop.
    private var endWaitStart = 0L
    private fun videoEnded(): Boolean {
        if (endWaitStart == 0L) endWaitStart = System.nanoTime()
        return System.nanoTime() - endWaitStart > 3_000_000_000L
    }

    /** Where the screen's sound is read from: Android's capture, or Shizuku's through a pipe. */
    private interface SoundSource {
        /** Samples read into [chunk], or 0 or less when none came. */
        fun read(chunk: ShortArray): Int

        /** [leftOut] changed while it records. */
        fun leftOutChanged()

        /** Ends a read waiting for sound. */
        fun interrupt() = Unit

        fun release()
    }

    private inner class PlaybackSound(private var record: AudioRecord) : SoundSource {
        init {
            record.startRecording()
        }

        override fun read(chunk: ShortArray): Int = record.read(chunk, 0, chunk.size).coerceAtLeast(0)

        override fun leftOutChanged() {
            // Android takes another app left out only on a new capture, which goes on in the same track.
            val next = capture() ?: return
            runCatching { record.stop() }
            record.release()
            next.startRecording()
            record = next
        }

        override fun release() {
            runCatching { record.stop() }
            record.release()
        }
    }

    // What Shizuku's process captures, 16-bit PCM in the phone's byte order, read from its pipe.
    private inner class ShellSoundSource(private val pipe: android.os.ParcelFileDescriptor) : SoundSource {
        private val input = java.io.FileInputStream(pipe.fileDescriptor)
        private val bytes = ByteArray(CHUNK * 2 * 2)
        private var odd = -1

        override fun read(chunk: ShortArray): Int {
            val wanted = minOf(bytes.size, chunk.size * 2)
            var count = 0
            if (odd >= 0) {
                bytes[0] = odd.toByte()
                odd = -1
                count = 1
            }
            val read = input.read(bytes, count, wanted - count)
            if (read < 0) return if (count > 0) 0 else -1
            count += read
            // A sample cut in two by the pipe waits for its second byte.
            if (count % 2 == 1) odd = bytes[--count].toInt() and 0xff
            java.nio.ByteBuffer.wrap(bytes, 0, count).order(java.nio.ByteOrder.nativeOrder()).asShortBuffer().get(chunk, 0, count / 2)
            return count / 2
        }

        override fun leftOutChanged() {
            synchronized(leftOut) { leftOut.toList() }.forEach { uid -> runCatching { shell?.leaveOutOfSound(uid) } }
        }

        override fun interrupt() {
            runCatching { shell?.stopSound() }
        }

        override fun release() {
            runCatching { input.close() }
            runCatching { pipe.close() }
            runCatching { shell?.stopSound() }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openSound(): Pair<SoundSource, MediaCodec>? {
        if (Build.VERSION.SDK_INT < 29) return null
        val source: SoundSource = if (projection != null) {
            PlaybackSound(capture() ?: return null)
        } else {
            val pipe = runCatching { shell?.recordSound(synchronized(leftOut) { leftOut.toIntArray() }, RATE, 2) }
                .onFailure { Log.w(TAG, "Shizuku could not capture the phone's sound", it) }.getOrNull()
            Log.i(TAG, if (pipe != null) "The phone's sound comes through Shizuku" else "No sound through Shizuku: the recording has none from the phone")
            ShellSoundSource(pipe ?: return null)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val aac = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, RATE, 2)
        aac.setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
        aac.setInteger(MediaFormat.KEY_BIT_RATE, 256_000)
        aac.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK * 4 * 2)
        try {
            codec.configure(aac, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (error: Exception) {
            codec.release()
            source.release()
            throw error
        }
        return source to codec
    }

    // What the phone plays, but the apps left out.
    @SuppressLint("MissingPermission")
    private fun capture(): AudioRecord? {
        if (Build.VERSION.SDK_INT < 29 || projection == null) return null
        val config = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
        synchronized(leftOut) { leftOut.forEach(config::excludeUid) }
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE).setChannelMask(AudioFormat.CHANNEL_IN_STEREO).build()
        val minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val record = AudioRecord.Builder().setAudioFormat(format).setBufferSizeInBytes(max(minimum, CHUNK * 4 * 4)).setAudioPlaybackCaptureConfig(config.build()).build()
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            return null
        }
        return record
    }

    private fun recordSound(source: SoundSource, codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        val chunk = ShortArray(CHUNK * 2)
        try {
            while (!stopping) {
                if (leftOutChanged) {
                    leftOutChanged = false
                    source.leftOutChanged()
                }
                val read = source.read(chunk)
                if (read < 0) break
                if (read == 0) continue
                // When its first sample was played, about: the read takes what was there.
                val atNs = System.nanoTime() - read / 2 * 1_000_000_000L / RATE
                if (!timeline.pausedAt(atNs)) {
                    val index = codec.dequeueInputBuffer(20_000)
                    if (index >= 0) {
                        val input = codec.getInputBuffer(index)!!
                        input.clear()
                        input.order(java.nio.ByteOrder.nativeOrder())
                        val count = min(read, input.remaining() / 2)
                        val silent = gameMuted
                        for (i in 0 until count) input.putShort(if (silent) 0 else chunk[i])
                        codec.queueInputBuffer(index, 0, count * 2, timeline.at(atNs) / 1000, 0)
                    }
                }
                drainSound(codec, info, 0)
            }
            val index = codec.dequeueInputBuffer(100_000)
            if (index >= 0) codec.queueInputBuffer(index, 0, 0, timeline.at(System.nanoTime()) / 1000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val until = System.nanoTime() + 2_000_000_000L
            while (System.nanoTime() < until && !drainSound(codec, info, 20_000)) {}
        } catch (error: Exception) {
            Log.w(TAG, "The screen's sound stopped", error)
        } finally {
            source.release()
            runCatching { codec.stop() }
            codec.release()
        }
    }

    // True at the end of the stream.
    private fun drainSound(codec: MediaCodec, info: MediaCodec.BufferInfo, timeoutUs: Long): Boolean {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, timeoutUs)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> addTrack(video = false, codec.outputFormat)
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    if (buffer != null && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) write(false, buffer, info, info.presentationTimeUs)
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
                }
                else -> return false
            }
        }
    }

    private fun addTrack(video: Boolean, format: MediaFormat) = lock.withLock {
        val target = muxer ?: return@withLock
        // A track that comes after the file started has no place in it.
        if (muxing) return@withLock
        if (video && videoTrack < 0) videoTrack = target.addTrack(format)
        if (!video && audioTrack < 0) audioTrack = target.addTrack(format)
        startMuxer()
    }

    // Under lock: once both tracks are known, then the samples that came before them, in order.
    private fun startMuxer() {
        val target = muxer ?: return
        if (muxing || videoTrack < 0 || (expectsSound && audioTrack < 0)) return
        target.start()
        muxing = true
        for (sample in waiting.sortedBy { it.timeUs }) put(sample.track, ByteBuffer.wrap(sample.data), sample.timeUs, sample.flags, sample.data.size)
        waiting.clear()
    }

    private fun write(video: Boolean, buffer: ByteBuffer, info: MediaCodec.BufferInfo, timeUs: Long) = lock.withLock {
        buffer.position(info.offset)
        buffer.limit(info.offset + info.size)
        val track = if (video) videoTrack else audioTrack
        if (muxing && track < 0) return@withLock
        if (!muxing) {
            // Kept until the other track is known; a sound that never comes is given up after a few seconds.
            waiting += Pending(if (video) VIDEO else AUDIO, ByteArray(info.size).also { buffer.get(it) }, timeUs, info.flags)
            if (waiting.size >= WAITING_MOST && videoTrack >= 0) {
                expectsSound = false
                startMuxer()
            }
            if (waiting.size > WAITING_MOST * 2) waiting.removeAt(0)
            return@withLock
        }
        put(if (video) VIDEO else AUDIO, buffer, timeUs, info.flags, info.size)
    }

    // Under lock, once the muxer started. Times only go forward on each track.
    private fun put(which: Int, data: ByteBuffer, timeUs: Long, flags: Int, size: Int) {
        val target = muxer ?: return
        val track = if (which == VIDEO) videoTrack else audioTrack
        if (track < 0) return
        val last = if (which == VIDEO) lastVideoUs else lastAudioUs
        val at = if (timeUs <= last) last + 1 else timeUs
        if (which == VIDEO) {
            lastVideoUs = at
            if (firstVideoUs < 0) firstVideoUs = at
        } else {
            lastAudioUs = at
            if (firstAudioUs < 0) firstAudioUs = at
        }
        val info = MediaCodec.BufferInfo().apply { set(0, size, at, flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG.inv()) }
        val before = System.nanoTime()
        runCatching { target.writeSampleData(track, data, info) }.onFailure { Log.w(TAG, "A sample was not written", it) }
        bytesWritten += size
        val tookMs = (System.nanoTime() - before) / 1_000_000
        if (tookMs >= SLOW_WRITE_MS) Log.w(TAG, "Writing a sample took $tookMs ms, $bytesWritten bytes written")
    }

    // The display's whole size, as it is turned now.
    private fun screenSize(display: Display): Pair<Int, Int> {
        val metrics = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        display.getRealMetrics(metrics)
        return metrics.widthPixels to metrics.heightPixels
    }

    private companion object {
        const val TAG = "RecorderScreen"
        // How long Stop waits for a sample still being written before it leaves the file as it is.
        const val STUCK_WAIT_S = 5L
        const val SLOW_WRITE_MS = 500L
        const val RATE = 48_000
        const val CHUNK = 1024
        const val VIDEO = 0
        const val AUDIO = 1
        const val WAITING_MOST = 600
    }
}

/** A recording's pauses on System.nanoTime: as engine/recorder/timeline.h, for the screen recorder. */
internal class PauseTimeline(private val startNs: Long) {
    private val closed = ArrayList<LongRange>()
    private var openSince = -1L

    @Synchronized fun setPaused(paused: Boolean, nowNs: Long) {
        if (paused && openSince < 0) {
            openSince = nowNs
        } else if (!paused && openSince >= 0) {
            closed += openSince until nowNs
            openSince = -1L
        }
    }

    @Synchronized fun pausedAt(ns: Long): Boolean = (openSince in 0..ns) || closed.any { ns in it }

    /** Time since the start at [ns], less the pauses before it, in ns. */
    @Synchronized fun at(ns: Long): Long {
        var paused = 0L
        for (pause in closed) {
            paused += when {
                ns > pause.last -> pause.last + 1 - pause.first
                ns > pause.first -> ns - pause.first
                else -> 0L
            }
        }
        if (openSince >= 0 && ns > openSince) paused += ns - openSince
        return ns - startNs - paused
    }

    /** Each pause in ns since the start; one still on ends at [nowNs]. */
    @Synchronized fun pauses(nowNs: Long): List<LongRange> =
        (closed + if (openSince >= 0) listOf(openSince until nowNs) else emptyList()).map { (it.first - startNs)..(it.last - startNs) }
}
