package com.yassernull.robiangameturbo.core.recorder

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What the phone's video encoders take: which codecs, and how many frames a second at a size. */
object RecorderCodecs {
    fun mime(codec: String): String = when (codec) {
        RecorderSettings.AVC -> MediaFormat.MIMETYPE_VIDEO_AVC
        RecorderSettings.AV1 -> if (Build.VERSION.SDK_INT >= 29) MediaFormat.MIMETYPE_VIDEO_AV1 else "video/av01"
        else -> MediaFormat.MIMETYPE_VIDEO_HEVC
    }

    private val encoders: List<MediaCodecInfo> by lazy {
        runCatching { MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { it.isEncoder } }.getOrDefault(emptyList())
    }

    // A hardware encoder first: software ones cannot keep up with a game.
    private fun encoder(codec: String): MediaCodecInfo? {
        val type = mime(codec)
        val candidates = encoders.filter { info -> info.supportedTypes.any { it.equals(type, ignoreCase = true) } }
        return candidates.firstOrNull { hardware(it) } ?: candidates.firstOrNull()
    }

    private fun hardware(info: MediaCodecInfo): Boolean =
        if (Build.VERSION.SDK_INT >= 29) info.isHardwareAccelerated else !info.name.startsWith("OMX.google.") && !info.name.startsWith("c2.android.")

    /** The codecs this phone can record, in the order they are offered. */
    val available: List<String> by lazy { RecorderSettings.codecOptions.filter { encoder(it) != null } }

    /**
     * The most frames a second [codec] encodes at [width] x [height], 0 when the encoder does not
     * say or takes no such size. A size it does not take exactly is rounded to the encoder's steps.
     */
    fun frameRateLimit(codec: String, width: Int, height: Int): Int {
        val info = encoder(codec) ?: return 0
        val video = runCatching { info.getCapabilitiesForType(mime(codec)).videoCapabilities }.getOrNull() ?: return 0
        val w = align(width, video.widthAlignment)
        val h = align(height, video.heightAlignment)
        val sizes = listOf(w to h, h to w)
        for ((x, y) in sizes) {
            if (!runCatching { video.isSizeSupported(x, y) }.getOrDefault(false)) continue
            val achievable = runCatching { video.getAchievableFrameRatesFor(x, y)?.upper }.getOrNull()
            val supported = runCatching { video.getSupportedFrameRatesFor(x, y).upper }.getOrNull()
            val rate = max(achievable ?: 0.0, supported ?: 0.0)
            if (rate > 0) return min(rate.roundToInt(), RecorderSettings.MAX_CAPTURE_FPS)
        }
        return 0
    }

    /**
     * The size a recording has on a screen of [screenWidth] x [screenHeight] with [resolution]
     * (RecorderSettings.resolution): the game's size is taken to be the screen's.
     */
    fun recordedSize(resolution: Int, screenWidth: Int, screenHeight: Int): Pair<Int, Int> {
        val long = max(screenWidth, screenHeight)
        val short = min(screenWidth, screenHeight).coerceAtLeast(1)
        val scale = when {
            resolution > 0 -> min(1.0, resolution.toDouble() / short)
            resolution < 0 -> -resolution / 100.0
            else -> 1.0
        }
        return even(long * scale) to even(short * scale)
    }

    private fun even(value: Double): Int = (value.roundToInt() / 2 * 2).coerceAtLeast(2)

    private fun align(value: Int, step: Int): Int = if (step <= 1) value else (value + step - 1) / step * step
}
