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
import android.view.Surface
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The front camera's video drawn in a corner of the recording: [video], frame by frame, with the
 * camera's frame of that moment over it, written to [output]. The camera's own times count from the
 * recording's start and run on through its [pauses] (µs), which the video has none of. Returns the
 * time of the first frame on the recording's clock, or null when it failed.
 */
internal class PictureInPicture(
    private val video: List<TimedPiece>,
    private val camera: TimedPiece,
    private val pauses: List<LongRange>,
    private val corner: String,
    private val sizePercent: Int,
    private val mime: String,
    private val bitrate: Int,
    private val output: File,
    private val progress: (Long) -> Unit,
) {
    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var firstUs = -1L
    private var width = 0
    private var height = 0
    private var program = 0
    private val vertexArray = IntArray(1)
    private val textures = IntArray(2)
    private val mainTransform = FloatArray(16)
    private val cameraTransform = FloatArray(16)

    private val lock = ReentrantLock()
    private val ready = lock.newCondition()
    private var mainFrame = false
    private var cameraFrame = false

    // The camera's decoder, ahead of the video by at most one frame.
    private var cameraExtractor: MediaExtractor? = null
    private var cameraDecoder: MediaCodec? = null
    private var cameraTexture: SurfaceTexture? = null
    private var cameraOffsetUs = 0L
    private var cameraInputDone = false
    private var cameraEnded = false
    private var pendingIndex = -1
    private var pendingUs = 0L
    private var cameraShown = false
    private var cameraWidth = 0
    private var cameraHeight = 0
    private val cameraInfo = MediaCodec.BufferInfo()

    fun run(): Long? {
        val first = video.firstOrNull() ?: return null
        val format = videoFormat(first.file) ?: return null
        width = format.getInteger(MediaFormat.KEY_WIDTH)
        height = format.getInteger(MediaFormat.KEY_HEIGHT)
        val callbacks = HandlerThread("RecorderPicture").apply { start() }
        var mainTexture: SurfaceTexture? = null
        var mainSurface: Surface? = null
        var cameraSurface: Surface? = null
        return try {
            setupEgl()
            val handler = Handler(callbacks.looper)
            mainTexture = SurfaceTexture(textures[0]).apply {
                setDefaultBufferSize(width, height)
                setOnFrameAvailableListener({ signal(main = true) }, handler)
            }
            mainSurface = Surface(mainTexture)
            cameraTexture = SurfaceTexture(textures[1]).apply { setOnFrameAvailableListener({ signal(main = false) }, handler) }
            cameraSurface = Surface(cameraTexture)
            openCamera(cameraSurface)
            for (piece in video) decode(piece, mainTexture, mainSurface)
            encoder?.signalEndOfInputStream()
            drainEncoder(true)
            firstUs.takeIf { it >= 0 }
        } catch (error: Exception) {
            android.util.Log.w(TAG, "The camera's picture could not be drawn in", error)
            null
        } finally {
            mainSurface?.release()
            mainTexture?.release()
            cameraDecoder?.let { runCatching { it.stop() }; it.release() }
            cameraExtractor?.release()
            cameraSurface?.release()
            cameraTexture?.release()
            callbacks.quitSafely()
            release()
        }
    }

    private fun videoFormat(file: File): MediaFormat? = MediaExtractor().run {
        try {
            setDataSource(file.path)
            (0 until trackCount).map { getTrackFormat(it) }.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
        } finally {
            release()
        }
    }

    private fun signal(main: Boolean) = lock.withLock {
        if (main) mainFrame = true else cameraFrame = true
        ready.signalAll()
    }

    private fun await(main: Boolean): Boolean = lock.withLock {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (if (main) !mainFrame else !cameraFrame) {
            val left = deadline - System.nanoTime()
            if (left <= 0) return@withLock false
            ready.awaitNanos(left)
        }
        if (main) mainFrame = false else cameraFrame = false
        true
    }

    private fun openCamera(target: Surface) {
        val extractor = MediaExtractor().apply { setDataSource(camera.file.path) }
        val index = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
        if (index == null) {
            extractor.release()
            cameraEnded = true
            return
        }
        extractor.selectTrack(index)
        cameraOffsetUs = camera.offsetIn(extractor)
        val format = extractor.getTrackFormat(index)
        // The decoder turns the picture upright (its rotation) as it draws it.
        val rotation = if (format.containsKey(MediaFormat.KEY_ROTATION)) format.getInteger(MediaFormat.KEY_ROTATION) else 0
        val sideways = rotation == 90 || rotation == 270
        cameraWidth = format.getInteger(if (sideways) MediaFormat.KEY_HEIGHT else MediaFormat.KEY_WIDTH)
        cameraHeight = format.getInteger(if (sideways) MediaFormat.KEY_WIDTH else MediaFormat.KEY_HEIGHT)
        val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!)
        decoder.configure(format, target, null, 0)
        decoder.start()
        cameraExtractor = extractor
        cameraDecoder = decoder
    }

    // The camera's time for [timeUs] of the video: the pauses before it put back.
    private fun cameraTime(timeUs: Long): Long {
        var at = timeUs
        for (pause in pauses) if (at >= pause.first) at += pause.last + 1 - pause.first
        return at
    }

    // Shows the camera's newest frame at or before [timeUs] (its own clock).
    private fun advanceCamera(timeUs: Long) {
        val decoder = cameraDecoder ?: return
        val extractor = cameraExtractor ?: return
        var tries = 0
        while (!cameraEnded && tries < 200) {
            if (pendingIndex < 0) {
                if (!cameraInputDone) {
                    val input = decoder.dequeueInputBuffer(5_000)
                    if (input >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(input)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            cameraInputDone = true
                        } else {
                            decoder.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = decoder.dequeueOutputBuffer(cameraInfo, 5_000)
                if (index < 0) {
                    ++tries
                    continue
                }
                if (cameraInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0 && cameraInfo.size == 0) {
                    decoder.releaseOutputBuffer(index, false)
                    cameraEnded = true
                    return
                }
                pendingIndex = index
                pendingUs = cameraInfo.presentationTimeUs + cameraOffsetUs
            }
            // Kept for later: its moment has not come.
            if (pendingUs > timeUs) return
            decoder.releaseOutputBuffer(pendingIndex, true)
            pendingIndex = -1
            if (await(main = false)) {
                cameraTexture?.updateTexImage()
                cameraTexture?.getTransformMatrix(cameraTransform)
                cameraShown = true
            }
        }
    }

    private fun decode(piece: TimedPiece, texture: SurfaceTexture, target: Surface) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(piece.file.path)
            val index = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } ?: return
            extractor.selectTrack(index)
            val offsetUs = piece.offsetIn(extractor)
            val format = extractor.getTrackFormat(index)
            decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply {
                configure(format, target, null, 0)
                start()
            }
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                if (!inputDone) {
                    val input = decoder.dequeueInputBuffer(10_000)
                    if (input >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(input)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(input, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(input, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val output = decoder.dequeueOutputBuffer(info, 10_000)
                if (output >= 0) {
                    val shown = info.size > 0
                    decoder.releaseOutputBuffer(output, shown)
                    if (shown && await(main = true)) {
                        texture.updateTexImage()
                        texture.getTransformMatrix(mainTransform)
                        frame(info.presentationTimeUs + offsetUs)
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
                drainEncoder(false)
            }
        } finally {
            decoder?.let { runCatching { it.stop() }; it.release() }
            extractor.release()
        }
    }

    private fun frame(timeUs: Long) {
        advanceCamera(cameraTime(timeUs))
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, width, height)
        draw(textures[0], mainTransform, mirror = false)
        if (cameraShown && cameraWidth > 0 && cameraHeight > 0) {
            val boxHeight = (height * sizePercent.coerceIn(10, 60) / 100f).toInt()
            val boxWidth = (boxHeight * cameraWidth.toFloat() / cameraHeight).toInt().coerceAtMost(width / 2)
            val margin = (height * .03f).toInt()
            val left = if (corner.endsWith("left")) margin else width - margin - boxWidth
            // GL counts from the bottom.
            val bottom = if (corner.startsWith("bottom")) margin else height - margin - boxHeight
            GLES30.glViewport(left, bottom, boxWidth, boxHeight)
            draw(textures[1], cameraTransform, mirror = true)
        }
        if (firstUs < 0) firstUs = timeUs
        EGLExt.eglPresentationTimeANDROID(display, surface, timeUs * 1000)
        EGL14.eglSwapBuffers(display, surface)
        progress(timeUs)
    }

    private fun draw(texture: Int, transform: FloatArray, mirror: Boolean) {
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "frame"), 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "mirror"), if (mirror) 1f else 0f)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "transform"), 1, false, transform, 0)
        GLES30.glBindVertexArray(vertexArray[0])
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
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
        val codec = MediaCodec.createEncoderByType(mime)
        encoder = codec
        val format = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, 60)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input = codec.createInputSurface()
        codec.start()
        surface = EGL14.eglCreateWindowSurface(display, config, input, intArrayOf(EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE) { "Encoder surface" }
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "eglMakeCurrent" }
        muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        GLES30.glGenTextures(2, textures, 0)
        for (texture in textures) {
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        }
        GLES30.glGenVertexArrays(1, vertexArray, 0)
        program = program()
    }

    private fun program(): Int {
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
        GLES30.glAttachShader(program, shader(GLES30.GL_FRAGMENT_SHADER, FRAGMENT))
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
                    if (data != null && track >= 0 && info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer!!.writeSampleData(track, data, info)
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
            // Never eglTerminate: the display is the process's.
            EGL14.eglReleaseThread()
        }
        display = EGL14.EGL_NO_DISPLAY
        encoder?.let { runCatching { it.stop() }; it.release() }
        encoder = null
        muxer?.let { if (track >= 0) runCatching { it.stop() }; runCatching { it.release() } }
        muxer = null
    }

    private companion object {
        const val TAG = "RecorderPicture"
        const val EGL_RECORDABLE_ANDROID = 0x3142

        const val VERTEX = """#version 300 es
uniform mat4 transform;
uniform float mirror;
out vec2 picture;
void main() {
    vec2 corner = vec2(float((gl_VertexID << 1) & 2), float(gl_VertexID & 2));
    vec2 uv = vec2(mix(corner.x, 1.0 - corner.x, mirror), corner.y);
    picture = (transform * vec4(uv, 0.0, 1.0)).xy;
    gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
}
"""

        const val FRAGMENT = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES frame;
in vec2 picture;
out vec4 color;
void main() { color = vec4(texture(frame, picture).rgb, 1.0); }
"""
    }
}
