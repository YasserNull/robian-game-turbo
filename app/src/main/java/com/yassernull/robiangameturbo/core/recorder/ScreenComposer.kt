package com.yassernull.robiangameturbo.core.recorder

import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.view.Surface
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The game's frames put into the screen's: the screen's recording has the whole phone (the status
 * bar, the floating menu, other apps) at the display's rate, the engine's has the game alone with
 * every frame it showed or generated. The result has a frame at each frame of either, on the
 * screen's clock: the game's newest frame wherever the screen shows the game, the screen's newest
 * frame wherever something else is on it.
 *
 * Where the screen shows the game is found by comparison, block by block: each screen frame is
 * held against the game's last few frames (the one it shows is among them, a little earlier), and
 * a block unlike all of them has something over the game. With no game frame shortly before (the
 * game is behind another app, or closed), the screen's frame is used as it is.
 *
 * The game need not fill the screen: in another shape than the screen's (a game turned inside a
 * screen recorded upright, a window below the status bar) it is shown fitted to its width or its
 * height, at the top, the middle or the bottom (or side). Where, is found the same way: the place
 * whose blocks are most like the game, looked at again every [PLACE_EVERY] screen frames and when
 * another game's frames come.
 *
 * [games] are the engine's sessions, one for each time a game came in front, each with its own
 * clock. Returns the time of the first frame written, or null when it could not be made (the
 * screen's recording is used as it is then).
 */
internal class ScreenComposer(
    private val screen: List<TimedPiece>,
    private val games: List<GameFrames>,
    private val mime: String,
    private val output: File,
    private val progress: (Long) -> Unit,
) {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var track = -1
    private val callbacks = HandlerThread("RecorderComposeFrames")

    private var width = 0
    private var height = 0
    private var gameWidth = 0
    private var gameHeight = 0
    private var maskWidth = 0
    private var maskHeight = 0

    // The screen's newest frame, the game's last few (newest at [newest]), and where they differ.
    private val screenTexture = IntArray(1)
    private val screenTarget = IntArray(1)
    private val ring = IntArray(RING)
    private val ringTargets = IntArray(RING)
    private val ringUs = LongArray(RING) { -1L }
    private var newest = -1
    private val mask = IntArray(1)
    private val maskTarget = IntArray(1)
    private var copyProgram = 0
    private var maskProgram = 0
    private var composeProgram = 0
    private val vertexArray = IntArray(1)

    // Where the game is on the screen, as (left, bottom, width, height) in its share; and what each ring slot holds.
    private var place = floatArrayOf(0f, 0f, 1f, 1f)
    private var placeStale = true
    private var screenFrames = 0
    private val ringSession = IntArray(RING) { -1 }
    private val ringShape = FloatArray(RING) { 1f }
    private lateinit var maskPixels: java.nio.ByteBuffer

    private var screenUs = -1L
    private var firstUs = -1L
    private var lastUs = -1L

    /** A session of a game's engine: its files, and [time], which puts a time of its clock on the screen's, or null for one in a pause of the screen's. */
    class GameFrames(val pieces: List<TimedPiece>, val time: (Long) -> Long?)

    fun run(): Long? {
        val screenSize = size(screen.firstOrNull()?.file) ?: return null
        // The sessions are the same game's size or another's: the ring takes the largest.
        val sizes = games.mapNotNull { size(it.pieces.firstOrNull()?.file) }
        val gameSize = sizes.maxByOrNull { it.first.toLong() * it.second } ?: return null
        width = screenSize.first
        height = screenSize.second
        gameWidth = gameSize.first
        gameHeight = gameSize.second
        maskWidth = (width + BLOCK - 1) / BLOCK
        maskHeight = (height + BLOCK - 1) / BLOCK
        maskPixels = java.nio.ByteBuffer.allocateDirect(maskWidth * maskHeight * 4)
        callbacks.start()
        var screenSource: Source? = null
        val gameSources = ArrayList<Source>()
        return try {
            setupEgl()
            screenSource = Source(screen) { it }
            for ((index, session) in games.withIndex()) {
                gameSources += Source(session.pieces, session.time).also { source ->
                    val size = size(session.pieces.firstOrNull()?.file)
                    source.shape = if (size != null) size.first.toFloat() / size.second else width.toFloat() / height
                    source.index = index
                }
            }
            while (true) {
                val nextScreen = screenSource.peek()
                // The game's frame due first, of whichever session.
                var gameSource: Source? = null
                var nextGame: Long? = null
                for (source in gameSources) {
                    val at = source.peek() ?: continue
                    if (nextGame == null || at < nextGame) {
                        nextGame = at
                        gameSource = source
                    }
                }
                if (nextScreen == null && nextGame == null) break
                if (nextScreen != null && (nextGame == null || nextScreen <= nextGame)) {
                    screenSource.take()
                    draw(copyProgram, screenTarget[0], width, height, screenSource.transform, GLES11Ext.GL_TEXTURE_EXTERNAL_OES to screenSource.oes)
                    screenUs = nextScreen
                    if (++screenFrames % PLACE_EVERY == 0) placeStale = true
                    if (placeStale && newest >= 0) findThePlace()
                    findTheGame(place)
                    compose(nextScreen)
                } else if (nextGame != null && gameSource != null) {
                    gameSource.take()
                    newest = (newest + 1) % RING
                    draw(copyProgram, ringTargets[newest], gameWidth, gameHeight, gameSource.transform, GLES11Ext.GL_TEXTURE_EXTERNAL_OES to gameSource.oes)
                    ringUs[newest] = nextGame
                    if (ringSession[newest] != gameSource.index) placeStale = true
                    ringSession[newest] = gameSource.index
                    ringShape[newest] = gameSource.shape
                    compose(nextGame)
                }
                drainEncoder(false)
            }
            encoder?.signalEndOfInputStream()
            drainEncoder(true)
            firstUs.takeIf { it >= 0 }
        } catch (error: Exception) {
            Log.w(TAG, "The game's frames could not be put into the screen's", error)
            null
        } finally {
            screenSource?.release()
            gameSources.forEach(Source::release)
            callbacks.quitSafely()
            release()
        }
    }

    // The places the newest game frame's shape can be shown at on the screen, as (left, bottom, width, height) in its share.
    private fun places(shape: Float): List<FloatArray> {
        val screenShape = width.toFloat() / height
        val all = mutableListOf(floatArrayOf(0f, 0f, 1f, 1f))
        val tall = screenShape / shape  // its height, fitted to the screen's width
        if (tall < 1f) for (bottom in listOf(0f, (1f - tall) / 2f, 1f - tall)) all += floatArrayOf(0f, bottom, 1f, tall)
        val wide = shape / screenShape  // its width, fitted to the screen's height
        if (wide < 1f) for (left in listOf(0f, (1f - wide) / 2f, 1f - wide)) all += floatArrayOf(left, 0f, wide, 1f)
        return all
    }

    // The place whose blocks are most like the game; the one found before stays when nothing is like it.
    private fun findThePlace() {
        placeStale = false
        var best = place
        var least = Float.MAX_VALUE
        for (candidate in places(ringShape[newest])) {
            findTheGame(candidate)
            // As a Buffer: ByteBuffer's own rewind() is not on every Android version.
            (maskPixels as java.nio.Buffer).rewind()
            GLES30.glReadPixels(0, 0, maskWidth, maskHeight, GLES30.GL_RGBA, GLES30.GL_UNSIGNED_BYTE, maskPixels)
            var sum = 0L
            for (i in 0 until maskWidth * maskHeight) sum += maskPixels.get(i * 4).toInt() and 0xff
            val unlike = sum.toFloat() / (maskWidth * maskHeight * 255f)
            if (unlike < least) {
                least = unlike
                best = candidate
            }
        }
        if (least < PLACE_UNLIKE) place = best
    }

    // The blocks of the screen's newest frame that are like none of the game's last frames, with the game at [at].
    private fun findTheGame(at: FloatArray) {
        val held = (0 until RING).filter { ringUs[it] >= 0 && ringUs[it] <= screenUs }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, maskTarget[0])
        GLES30.glViewport(0, 0, maskWidth, maskHeight)
        if (held.isEmpty()) {
            GLES30.glClearColor(1f, 1f, 1f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            return
        }
        GLES30.glUseProgram(maskProgram)
        bind(maskProgram, "screenFrame", 0, GLES30.GL_TEXTURE_2D, screenTexture[0])
        for (slot in 0 until RING) bind(maskProgram, "game$slot", slot + 1, GLES30.GL_TEXTURE_2D, ring[held[slot.coerceAtMost(held.size - 1)]])
        GLES30.glUniform2f(GLES30.glGetUniformLocation(maskProgram, "block"), 1f / maskWidth, 1f / maskHeight)
        GLES30.glUniform4f(GLES30.glGetUniformLocation(maskProgram, "place"), at[0], at[1], at[2], at[3])
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(vertexArray[0])
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    // One frame of the result at [timeUs]: the game where the screen shows it, the screen elsewhere.
    private fun compose(timeUs: Long) {
        if (screenUs < 0) return  // the screen's first frame is where the result starts
        if (timeUs <= lastUs) return
        val withGame = newest >= 0 && timeUs - ringUs[newest] <= STALE_US
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(composeProgram)
        bind(composeProgram, "screenFrame", 0, GLES30.GL_TEXTURE_2D, screenTexture[0])
        bind(composeProgram, "gameFrame", 1, GLES30.GL_TEXTURE_2D, ring[newest.coerceAtLeast(0)])
        bind(composeProgram, "difference", 2, GLES30.GL_TEXTURE_2D, mask[0])
        GLES30.glUniform1f(GLES30.glGetUniformLocation(composeProgram, "withGame"), if (withGame) 1f else 0f)
        GLES30.glUniform4f(GLES30.glGetUniformLocation(composeProgram, "place"), place[0], place[1], place[2], place[3])
        GLES30.glUniform2f(GLES30.glGetUniformLocation(composeProgram, "block"), 1f / maskWidth, 1f / maskHeight)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(vertexArray[0])
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        if (firstUs < 0) firstUs = timeUs
        lastUs = timeUs
        EGLExt.eglPresentationTimeANDROID(display, surface, timeUs * 1000)
        EGL14.eglSwapBuffers(display, surface)
        progress(timeUs)
    }

    private fun bind(program: Int, name: String, unit: Int, type: Int, texture: Int) {
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0 + unit)
        GLES30.glBindTexture(type, texture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, name), unit)
    }

    private fun draw(program: Int, target: Int, targetWidth: Int, targetHeight: Int, transform: FloatArray, source: Pair<Int, Int>) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target)
        GLES30.glViewport(0, 0, targetWidth, targetHeight)
        GLES30.glUseProgram(program)
        bind(program, "frame", 0, source.first, source.second)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "transform"), 1, false, transform, 0)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glBindVertexArray(vertexArray[0])
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
    }

    /**
     * One recording's frames in order, decoded into a texture of its own. [peek] says when the next
     * one is due, on the screen's clock, without drawing it; [take] draws it.
     */
    private inner class Source(private val pieces: List<TimedPiece>, private val time: (Long) -> Long?) {
        var shape = 1f
        var index = -1
        val oes: Int
        val transform = FloatArray(16)
        private val texture: SurfaceTexture
        private val decoderSurface: Surface
        private val lock = ReentrantLock()
        private val ready = lock.newCondition()
        private var available = false

        private var piece = -1
        private var extractor: MediaExtractor? = null
        private var decoder: MediaCodec? = null
        private var offsetUs = 0L
        private var inputDone = false
        private var outputDone = true
        private var pendingIndex = -1
        private var pendingUs = 0L
        private var idle = 0
        private val info = MediaCodec.BufferInfo()

        init {
            val names = IntArray(1)
            GLES30.glGenTextures(1, names, 0)
            oes = names[0]
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            texture = SurfaceTexture(oes)
            texture.setOnFrameAvailableListener({
                lock.withLock {
                    available = true
                    ready.signal()
                }
            }, Handler(callbacks.looper))
            decoderSurface = Surface(texture)
        }

        fun peek(): Long? {
            while (pendingIndex < 0) {
                if (outputDone && !openNext()) return null
                step()
            }
            return pendingUs
        }

        fun take() {
            val index = pendingIndex
            if (index < 0) return
            pendingIndex = -1
            decoder!!.releaseOutputBuffer(index, true)
            if (await()) {
                texture.updateTexImage()
                texture.getTransformMatrix(transform)
            }
        }

        // Feeds the decoder, and holds the next frame it gives back, if any, undrawn.
        private fun step() {
            val codec = decoder ?: return
            val source = extractor ?: return
            if (!inputDone) {
                val index = codec.dequeueInputBuffer(10_000)
                if (index >= 0) {
                    val size = source.readSampleData(codec.getInputBuffer(index)!!, 0)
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
            if (index < 0) {
                // All of it given, and nothing back for a few seconds: a decoder that will give no more.
                if (inputDone && ++idle > IDLE_STEPS) outputDone = true
                return
            }
            idle = 0
            val end = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
            val at = if (info.size > 0) time(info.presentationTimeUs + offsetUs) else null
            if (at != null) {
                pendingIndex = index
                pendingUs = at
            } else {
                codec.releaseOutputBuffer(index, false)
            }
            if (end) {
                // Its last frame, if it held one, is still drawn before the next piece opens.
                outputDone = true
            }
        }

        private fun openNext(): Boolean {
            closePiece()
            while (++piece < pieces.size) {
                val opened = runCatching { open(pieces[piece]) }.onFailure { Log.w(TAG, "Cannot read ${pieces[piece].file.name}", it) }.getOrDefault(false)
                if (opened) return true
                closePiece()
            }
            return false
        }

        private fun open(next: TimedPiece): Boolean {
            val source = MediaExtractor().also { extractor = it }
            source.setDataSource(next.file.path)
            val selected = (0 until source.trackCount).firstOrNull { source.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } ?: return false
            source.selectTrack(selected)
            offsetUs = next.offsetIn(source)
            val format = source.getTrackFormat(selected)
            decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply {
                configure(format, decoderSurface, null, 0)
                start()
            }
            inputDone = false
            outputDone = false
            idle = 0
            return true
        }

        private fun closePiece() {
            if (pendingIndex >= 0) runCatching { decoder?.releaseOutputBuffer(pendingIndex, false) }
            pendingIndex = -1
            decoder?.let { runCatching { it.stop() }; it.release() }
            decoder = null
            extractor?.release()
            extractor = null
        }

        private fun await(): Boolean = lock.withLock {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (!available) {
                val left = deadline - System.nanoTime()
                if (left <= 0) return@withLock false
                ready.awaitNanos(left)
            }
            available = false
            true
        }

        fun release() {
            closePiece()
            decoderSurface.release()
            texture.release()
        }
    }

    private fun setupEgl() {
        display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(display, version, 0, version, 1)) { "EGL" }
        val attributes = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val count = IntArray(1)
        check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0) { "No recordable EGL config" }
        val config = configs[0]!!
        context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(context != EGL14.EGL_NO_CONTEXT) { "EGL context" }

        // Every frame of the game is kept, so the file is at a high rate: blended down after, it is a step on the way.
        val codec = MediaCodec.createEncoderByType(mime)
        encoder = codec
        val bitrate = (width.toLong() * height * NOMINAL_FPS * 0.12).toLong().coerceIn(8_000_000L, 400_000_000L).toInt()
        val configured = listOf(NOMINAL_FPS, 60).firstNotNullOfOrNull { rate ->
            runCatching {
                codec.configure(
                    MediaFormat.createVideoFormat(mime, width, height).apply {
                        setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                        setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
                        setInteger(MediaFormat.KEY_FRAME_RATE, rate)
                        setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    },
                    null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
                )
            }.onFailure { codec.reset() }.getOrNull()
        }
        checkNotNull(configured) { "The encoder refused ${width}x$height" }
        val input = codec.createInputSurface()
        codec.start()
        surface = EGL14.eglCreateWindowSurface(display, config, input, intArrayOf(EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE) { "Encoder surface" }
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "eglMakeCurrent" }
        muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        GLES30.glGenTextures(1, screenTexture, 0)
        target(screenTexture[0], screenTarget, width, height, GLES30.GL_LINEAR)
        GLES30.glGenTextures(RING, ring, 0)
        for (slot in 0 until RING) {
            val framebuffer = IntArray(1)
            target(ring[slot], framebuffer, gameWidth, gameHeight, GLES30.GL_LINEAR)
            ringTargets[slot] = framebuffer[0]
        }
        GLES30.glGenTextures(1, mask, 0)
        target(mask[0], maskTarget, maskWidth, maskHeight, GLES30.GL_LINEAR)
        GLES30.glGenVertexArrays(1, vertexArray, 0)
        copyProgram = program(COPY)
        maskProgram = program(MASK)
        composeProgram = program(COMPOSE)
    }

    private fun target(texture: Int, framebuffer: IntArray, targetWidth: Int, targetHeight: Int, filter: Int) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, GLES30.GL_RGBA8, targetWidth, targetHeight)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, filter)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glGenFramebuffers(1, framebuffer, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Framebuffer" }
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
    }

    private fun program(fragment: String): Int {
        fun shader(type: Int, source: String): Int {
            val shader = GLES30.glCreateShader(type)
            GLES30.glShaderSource(shader, source)
            GLES30.glCompileShader(shader)
            val ok = IntArray(1)
            GLES30.glGetShaderiv(shader, GLES30.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { GLES30.glGetShaderInfoLog(shader) }
            return shader
        }
        val program = GLES30.glCreateProgram()
        GLES30.glAttachShader(program, shader(GLES30.GL_VERTEX_SHADER, VERTEX))
        GLES30.glAttachShader(program, shader(GLES30.GL_FRAGMENT_SHADER, fragment))
        GLES30.glLinkProgram(program)
        val ok = IntArray(1)
        GLES30.glGetProgramiv(program, GLES30.GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { GLES30.glGetProgramInfoLog(program) }
        return program
    }

    private fun drainEncoder(end: Boolean) {
        val codec = encoder ?: return
        val info = MediaCodec.BufferInfo()
        val until = System.nanoTime() + 5_000_000_000L
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (end) 10_000 else 0)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    track = muxer!!.addTrack(codec.outputFormat)
                    muxer!!.start()
                }
                index >= 0 -> {
                    val data = codec.getOutputBuffer(index)
                    if (data != null && track >= 0 && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                        muxer!!.writeSampleData(track, data, info)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                !end || System.nanoTime() > until -> return
            }
        }
    }

    private fun release() {
        if (display != EGL14.EGL_NO_DISPLAY) {
            EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
            if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
            if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
            // Never eglTerminate: the display is the process's, shared with whatever else draws in it.
            EGL14.eglReleaseThread()
        }
        display = EGL14.EGL_NO_DISPLAY
        encoder?.let { runCatching { it.stop() }; it.release() }
        encoder = null
        muxer?.let { if (track >= 0) runCatching { it.stop() }; runCatching { it.release() } }
        muxer = null
    }

    private fun size(file: File?): Pair<Int, Int>? = file?.let {
        runCatching {
            MediaExtractor().run {
                try {
                    setDataSource(it.path)
                    val format = (0 until trackCount).map { index -> getTrackFormat(index) }.first { format -> format.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                    format.getInteger(MediaFormat.KEY_WIDTH) to format.getInteger(MediaFormat.KEY_HEIGHT)
                } finally {
                    release()
                }
            }
        }.getOrNull()
    }

    private companion object {
        const val TAG = "RecorderCompose"
        const val EGL_RECORDABLE_ANDROID = 0x3142

        // The game's last frames a screen frame is held against: the one shown is a frame or two before it.
        const val RING = 4

        // Pixels a side of a block that is the game's or not as a whole.
        const val BLOCK = 8

        // A game frame older than this is no longer on the screen (the game went behind, or stopped).
        const val STALE_US = 100_000L

        // Screen frames between two looks for where the game is: it can turn, or another game come.
        const val PLACE_EVERY = 30

        // A place whose blocks are unlike the game for more than this share is no place: the game is not on screen.
        const val PLACE_UNLIKE = .8f

        const val NOMINAL_FPS = 240

        // Steps of 10 ms with nothing from a decoder that has had all its input.
        const val IDLE_STEPS = 500

        const val VERTEX = """#version 300 es
uniform mat4 transform;
out vec2 uv;
out vec2 picture;
void main() {
    vec2 corner = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    uv = corner;
    picture = (transform * vec4(corner, 0.0, 1.0)).xy;
    gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
}
"""

        // A decoder's frame, as it is.
        const val COPY = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES frame;
in vec2 uv;
in vec2 picture;
out vec4 color;
void main() { color = vec4(texture(frame, picture).rgb, 1.0); }
"""

        // 1 where a block of the screen is like none of the game's frames, 0 where it shows one of them.
        // Four smoothed looks a block, so the two encoders' own noise does not count.
        const val MASK = """#version 300 es
precision mediump float;
uniform sampler2D screenFrame;
uniform sampler2D game0;
uniform sampler2D game1;
uniform sampler2D game2;
uniform sampler2D game3;
uniform vec2 block;
uniform vec4 place;
in vec2 uv;
out vec4 color;
float look(sampler2D game, vec2 at) {
    vec3 d = abs(texture(screenFrame, at).rgb - texture(game, (at - place.xy) / place.zw).rgb);
    return max(d.r, max(d.g, d.b));
}
float unlike(sampler2D game, vec2 at) {
    // Outside the place the game is shown at, nothing is the game.
    vec2 inGame = (at - place.xy) / place.zw;
    if (any(lessThan(inGame, vec2(0.0))) || any(greaterThan(inGame, vec2(1.0)))) return 1.0;
    vec2 quarter = block * 0.25;
    return (look(game, at + vec2(-quarter.x, -quarter.y)) + look(game, at + vec2(quarter.x, -quarter.y))
          + look(game, at + vec2(-quarter.x, quarter.y)) + look(game, at + vec2(quarter.x, quarter.y))) * 0.25;
}
void main() {
    float least = min(min(unlike(game0, uv), unlike(game1, uv)), min(unlike(game2, uv), unlike(game3, uv)));
    color = vec4(vec3(smoothstep(0.06, 0.12, least)), 1.0);
}
"""

        // The game where the screen shows it; around what is over it, a block more of the screen.
        const val COMPOSE = """#version 300 es
precision mediump float;
uniform sampler2D screenFrame;
uniform sampler2D gameFrame;
uniform sampler2D difference;
uniform float withGame;
uniform vec2 block;
uniform vec4 place;
in vec2 uv;
out vec4 color;
void main() {
    vec2 inGame = (uv - place.xy) / place.zw;
    float over = texture(difference, uv).r;
    over = max(over, texture(difference, uv + vec2(block.x, 0.0)).r);
    over = max(over, texture(difference, uv - vec2(block.x, 0.0)).r);
    over = max(over, texture(difference, uv + vec2(0.0, block.y)).r);
    over = max(over, texture(difference, uv - vec2(0.0, block.y)).r);
    over = max(over, 1.0 - withGame);
    if (any(lessThan(inGame, vec2(0.0))) || any(greaterThan(inGame, vec2(1.0)))) over = 1.0;
    color = vec4(mix(texture(gameFrame, inGame).rgb, texture(screenFrame, uv).rgb, over), 1.0);
}
"""
    }
}
