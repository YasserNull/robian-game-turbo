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
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min


/**
 * Frame blending after a recording: the recorded frames, at whatever rate they came, are merged
 * into [fps] frames a second. Output frame k is what a camera with a shutter of [shutter] (a share
 * of its frame time) would have seen from k / fps: every recorded frame counts as long as it was on
 * screen within that time, averaged in linear light. Written to [output]; returns the time of its
 * first frame on the recording's clock, or null when it failed.
 */
internal class FrameBlender(
    private val pieces: List<TimedPiece>,
    private val fps: Int,
    shutter: Float,
    private val mime: String,
    private val bitrate: Int,
    private val output: File,
    private val progress: (Long) -> Unit,
) {
    private val periodUs = 1_000_000.0 / fps
    private val shutterUs = periodUs * shutter.coerceIn(0.1f, 1f)

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var encoder: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var track = -1
    private var firstUs = -1L
    private var width = 0
    private var height = 0

    private var oes = 0
    private val held = IntArray(1)
    private val heldTarget = IntArray(1)
    private val sum = IntArray(1)
    private val sumTarget = IntArray(1)
    private var linear = false
    private var copyProgram = 0
    private var addProgram = 0
    private var showProgram = 0
    private val vertexArray = IntArray(1)
    private val transform = FloatArray(16)

    private val frameLock = ReentrantLock()
    private val frameReady = frameLock.newCondition()
    private var frameAvailable = false

    // The held frame (the one before the newest), from when it is on screen; the window being summed.
    private var heldUs = -1L
    private var windowIndex = Long.MIN_VALUE
    private var windowWeight = 0.0
    private var lastFrameUs = 0L

    fun run(): Long? {
        val first = pieces.firstOrNull() ?: return null
        val format = MediaExtractor().run {
            try {
                setDataSource(first.file.path)
                (0 until trackCount).map { getTrackFormat(it) }.firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            } finally {
                release()
            }
        } ?: return null
        width = format.getInteger(MediaFormat.KEY_WIDTH)
        height = format.getInteger(MediaFormat.KEY_HEIGHT)
        val callbacks = HandlerThread("RecorderBlendFrames").apply { start() }
        var texture: SurfaceTexture? = null
        var decoderSurface: Surface? = null
        return try {
            setupEgl()
            texture = SurfaceTexture(oes).apply {
                setDefaultBufferSize(width, height)
                setOnFrameAvailableListener({
                    frameLock.withLock {
                        frameAvailable = true
                        frameReady.signal()
                    }
                }, Handler(callbacks.looper))
            }
            decoderSurface = Surface(texture)
            for (piece in pieces) decode(piece, texture, decoderSurface)
            // The last frame stays on screen for one more of its own frame times.
            if (heldUs >= 0) blendHeld(heldUs, heldUs + max(lastFrameUs, periodUs.toLong()))
            flushWindow()
            finishEncoder()
            firstUs.takeIf { it >= 0 }
        } catch (error: Exception) {
            android.util.Log.w(TAG, "Frame blending failed", error)
            null
        } finally {
            decoderSurface?.release()
            texture?.release()
            callbacks.quitSafely()
            release()
        }
    }

    private fun decode(piece: TimedPiece, texture: SurfaceTexture, decoderSurface: Surface) {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(piece.file.path)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true } ?: return
            extractor.selectTrack(track)
            val offsetUs = piece.offsetIn(extractor)
            val format = extractor.getTrackFormat(track)
            decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).apply {
                configure(format, decoderSurface, null, 0)
                start()
            }
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            while (true) {
                if (!inputDone) {
                    val index = decoder.dequeueInputBuffer(10_000)
                    if (index >= 0) {
                        val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                        if (size < 0) {
                            decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val index = decoder.dequeueOutputBuffer(info, 10_000)
                if (index >= 0) {
                    val shown = info.size > 0
                    decoder.releaseOutputBuffer(index, shown)
                    if (shown && awaitFrame()) {
                        texture.updateTexImage()
                        texture.getTransformMatrix(transform)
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

    private fun awaitFrame(): Boolean = frameLock.withLock {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
        while (!frameAvailable) {
            val left = deadline - System.nanoTime()
            if (left <= 0) return@withLock false
            frameReady.awaitNanos(left)
        }
        frameAvailable = false
        true
    }

    // A new frame: the one before it was on screen until now, and is blended for that time.
    private fun frame(timeUs: Long) {
        if (heldUs >= 0) {
            if (timeUs <= heldUs) return  // out of order: dropped
            lastFrameUs = timeUs - heldUs
            blendHeld(heldUs, timeUs)
        }
        draw(copyProgram, heldTarget[0], GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes, 1f, false)
        heldUs = timeUs
    }

    private fun blendHeld(fromUs: Long, toUs: Long) {
        // The windows [k * period, k * period + shutter) that this time touches, in order.
        var k = max(floor((fromUs - shutterUs) / periodUs).toLong() + 1, 0L)
        if (windowIndex != Long.MIN_VALUE) k = max(k, windowIndex)
        while (k * periodUs < toUs) {
            val start = k * periodUs
            val end = start + shutterUs
            val overlap = min(toUs.toDouble(), end) - max(fromUs.toDouble(), start)
            if (overlap > 0) {
                if (windowIndex != k) {
                    flushWindow()
                    windowIndex = k
                }
                draw(addProgram, sumTarget[0], GLES30.GL_TEXTURE_2D, held[0], (overlap / shutterUs).toFloat(), true)
                windowWeight += overlap / shutterUs
            }
            if (end > toUs) break  // the window goes on into the next frame
            flushWindow()
            ++k
        }
    }

    private fun flushWindow() {
        if (windowIndex == Long.MIN_VALUE || windowWeight <= 0.0) {
            windowWeight = 0.0
            return
        }
        drainEncoder(false)
        draw(showProgram, 0, GLES30.GL_TEXTURE_2D, sum[0], 1f, false)
        val timeUs = (windowIndex * periodUs).toLong()
        if (firstUs < 0) firstUs = timeUs
        EGLExt.eglPresentationTimeANDROID(display, surface, timeUs * 1000)
        EGL14.eglSwapBuffers(display, surface)
        progress(timeUs)
        // The next window starts from nothing.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sumTarget[0])
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
        windowWeight = 0.0
        windowIndex = Long.MIN_VALUE
    }

    private fun draw(program: Int, target: Int, textureType: Int, texture: Int, weight: Float, add: Boolean) {
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target)
        GLES30.glViewport(0, 0, width, height)
        GLES30.glUseProgram(program)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(textureType, texture)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "frame"), 0)
        GLES30.glUniform1f(GLES30.glGetUniformLocation(program, "weight"), weight)
        GLES30.glUniformMatrix4fv(GLES30.glGetUniformLocation(program, "transform"), 1, false, transform, 0)
        if (add) {
            GLES30.glEnable(GLES30.GL_BLEND)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
        } else {
            GLES30.glDisable(GLES30.GL_BLEND)
        }
        GLES30.glBindVertexArray(vertexArray[0])
        GLES30.glDrawArrays(GLES30.GL_TRIANGLES, 0, 3)
        GLES30.glDisable(GLES30.GL_BLEND)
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
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        val input = codec.createInputSurface()
        codec.start()
        surface = EGL14.eglCreateWindowSurface(display, config, input, intArrayOf(EGL14.EGL_NONE), 0)
        check(surface != EGL14.EGL_NO_SURFACE) { "Encoder surface" }
        check(EGL14.eglMakeCurrent(display, surface, surface, context)) { "eglMakeCurrent" }
        muxer = MediaMuxer(output.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

        val extensions = GLES30.glGetString(GLES30.GL_EXTENSIONS).orEmpty()
        linear = "GL_EXT_color_buffer_half_float" in extensions || "GL_EXT_color_buffer_float" in extensions
        val textures = IntArray(3)
        GLES30.glGenTextures(3, textures, 0)
        oes = textures[0]
        held[0] = textures[1]
        sum[0] = textures[2]
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, oes)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
        GLES30.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
        target(held[0], heldTarget, GLES30.GL_RGBA8)
        // Linear light needs more than 8 bits a channel; without them the frames are summed as stored.
        target(sum[0], sumTarget, if (linear) GLES30.GL_RGBA16F else GLES30.GL_RGBA8)
        GLES30.glGenVertexArrays(1, vertexArray, 0)
        copyProgram = program(COPY)
        addProgram = program(if (linear) ADD_LINEAR else ADD)
        showProgram = program(if (linear) SHOW_LINEAR else SHOW)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, sumTarget[0])
        GLES30.glClearColor(0f, 0f, 0f, 0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
    }

    private fun target(texture: Int, framebuffer: IntArray, internal: Int) {
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, texture)
        GLES30.glTexStorage2D(GLES30.GL_TEXTURE_2D, 1, internal, width, height)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_NEAREST)
        GLES30.glGenFramebuffers(1, framebuffer, 0)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, framebuffer[0])
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER, GLES30.GL_COLOR_ATTACHMENT0, GLES30.GL_TEXTURE_2D, texture, 0)
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER) == GLES30.GL_FRAMEBUFFER_COMPLETE) { "Framebuffer" }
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

    private fun finishEncoder() {
        encoder?.signalEndOfInputStream()
        drainEncoder(true)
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

    private companion object {
        const val TAG = "RecorderBlend"
        const val EGL_RECORDABLE_ANDROID = 0x3142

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

        // The decoder's frame, as it is, kept until the next one says how long it was on screen.
        const val COPY = """#version 300 es
#extension GL_OES_EGL_image_external_essl3 : require
precision mediump float;
uniform samplerExternalOES frame;
in vec2 uv;
in vec2 picture;
out vec4 color;
void main() { color = vec4(texture(frame, picture).rgb, 1.0); }
"""

        const val ADD = """#version 300 es
precision mediump float;
uniform sampler2D frame;
uniform float weight;
in vec2 uv;
out vec4 color;
void main() { color = vec4(texture(frame, uv).rgb * weight, weight); }
"""

        const val ADD_LINEAR = """#version 300 es
precision highp float;
uniform sampler2D frame;
uniform float weight;
in vec2 uv;
out vec4 color;
void main() { color = vec4(pow(texture(frame, uv).rgb, vec3(2.2)) * weight, weight); }
"""

        // The window's sum divided by how much of it was covered.
        const val SHOW = """#version 300 es
precision mediump float;
uniform sampler2D frame;
in vec2 uv;
out vec4 color;
void main() {
    vec4 sum = texture(frame, uv);
    color = vec4(sum.rgb / max(sum.a, 0.001), 1.0);
}
"""

        const val SHOW_LINEAR = """#version 300 es
precision highp float;
uniform sampler2D frame;
in vec2 uv;
out vec4 color;
void main() {
    vec4 sum = texture(frame, uv);
    color = vec4(pow(sum.rgb / max(sum.a, 0.001), vec3(1.0 / 2.2)), 1.0);
}
"""
    }
}
