package com.yassernull.robiangameturbo.core.recorder

/**
 * The screen recorder's settings, saved in the game's profile like every other setting.
 *
 * The engine records inside the game: every frame it shows or generates goes to a hardware
 * encoder, at the time it is due on the display, so the file keeps the frames the screen had no
 * refresh for. After a recording the app blends them down to [OUTPUT_FPS_KEY] (frame blending)
 * and saves the video.
 *
 * Read by the engine (engine/screen/config.cpp): [KEY], [SESSION_KEY], [MODE_KEY], [CAPTURE_FPS_KEY],
 * [RESOLUTION_KEY], [CODEC_KEY], [QUALITY_KEY], [BITRATE_KEY], [BITRATE_MODE_KEY], [KEYFRAME_KEY], [ENCODE_LIMIT_KEY],
 * [AUDIO_KEY], [PAUSED_KEY], [MUTE_GAME_KEY], [LIMIT_MB_KEY] and [LIMIT_MINUTES_KEY]. The rest is the app's, for the blending and
 * the saved file.
 */
object RecorderSettings {
    /** On: the game's frames pass through frame generation's output, where they are recorded. Needs a restart. */
    const val KEY = "VIRTUAL_RECORDER"

    /** The recording running now: its id, or empty. Written by the menu and the tile, not shown. */
    const val SESSION_KEY = "VIRTUAL_RECORDER_SESSION"

    const val CAPTURE_FPS_KEY = "VIRTUAL_RECORDER_CAPTURE_FPS"
    /**
     * What is recorded: [GAME_MODE], every frame the engine shows or generates, in the game only; or
     * [SCREEN_MODE], the whole screen as Android shows it (the floating menu and other apps too), at
     * the display's rate. The engine records nothing in [SCREEN_MODE].
     */
    const val MODE_KEY = "VIRTUAL_RECORDER_MODE"
    const val GAME_MODE = "game_frames"
    const val SCREEN_MODE = "screen"
    val modeOptions = listOf(GAME_MODE, SCREEN_MODE)

    const val RESOLUTION_KEY = "VIRTUAL_RECORDER_RESOLUTION"
    const val CODEC_KEY = "VIRTUAL_RECORDER_CODEC"

    /** A share of the bitrate the size and the rate call for, or Custom for [BITRATE_KEY]. */
    const val QUALITY_KEY = "VIRTUAL_RECORDER_QUALITY"
    const val BITRATE_KEY = "VIRTUAL_RECORDER_BITRATE"
    const val BITRATE_MODE_KEY = "VIRTUAL_RECORDER_BITRATE_MODE"

    /** Seconds between key frames: fewer make a smaller file, more make it easier to cut. */
    const val KEYFRAME_KEY = "VIRTUAL_RECORDER_KEYFRAME"
    val keyframeOptions = listOf("1", "2", "5", "10")

    /** The running recording is paused: nothing is recorded until it is false again. Written by the controls, not shown. */
    const val PAUSED_KEY = "VIRTUAL_RECORDER_PAUSED"

    /** The game's sound is left out of the running recording. Written by the controls, not shown. */
    const val MUTE_GAME_KEY = "VIRTUAL_RECORDER_MUTE_GAME"

    /** The most frames a second the encoder takes at the recorded size: written by the app from the codec's figures. */
    const val ENCODE_LIMIT_KEY = "VIRTUAL_RECORDER_ENCODE_LIMIT"

    const val BLEND_KEY = "VIRTUAL_RECORDER_BLEND"
    const val OUTPUT_FPS_KEY = "VIRTUAL_RECORDER_OUTPUT_FPS"
    const val SHUTTER_KEY = "VIRTUAL_RECORDER_SHUTTER"
    const val OUTPUT_BITRATE_KEY = "VIRTUAL_RECORDER_OUTPUT_BITRATE"
    const val KEEP_ORIGINAL_KEY = "VIRTUAL_RECORDER_KEEP_ORIGINAL"

    const val AUDIO_KEY = "VIRTUAL_RECORDER_AUDIO"
    const val AUDIO_TRACKS_KEY = "VIRTUAL_RECORDER_AUDIO_TRACKS"
    const val GAME_VOLUME_KEY = "VIRTUAL_RECORDER_GAME_VOLUME"
    const val MIC_VOLUME_KEY = "VIRTUAL_RECORDER_MIC_VOLUME"
    const val AUDIO_BITRATE_KEY = "VIRTUAL_RECORDER_AUDIO_BITRATE"
    const val SAMPLE_RATE_KEY = "VIRTUAL_RECORDER_SAMPLE_RATE"
    const val CHANNELS_KEY = "VIRTUAL_RECORDER_CHANNELS"

    /** The whole screen shows a dot where it is touched while it records (with root). */
    const val SHOW_TOUCHES_KEY = "VIRTUAL_RECORDER_SHOW_TOUCHES"

    /** The phone's noise suppression and echo canceling on the microphone. */
    const val MIC_NOISE_KEY = "VIRTUAL_RECORDER_MIC_NOISE"
    const val MIC_ECHO_KEY = "VIRTUAL_RECORDER_MIC_ECHO"

    /** The front camera's picture in a corner of the saved video: which corner, and its height in % of the video's. */
    const val CAMERA_KEY = "VIRTUAL_RECORDER_CAMERA"
    const val CAMERA_CORNER_KEY = "VIRTUAL_RECORDER_CAMERA_CORNER"
    const val CAMERA_SIZE_KEY = "VIRTUAL_RECORDER_CAMERA_SIZE"
    const val TOP_LEFT = "top_left"
    const val TOP_RIGHT = "top_right"
    const val BOTTOM_LEFT = "bottom_left"
    const val BOTTOM_RIGHT = "bottom_right"
    val cameraCornerOptions = listOf(TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT)
    const val DEFAULT_CAMERA_SIZE = 30

    /** The saved file's name: words of its own and {game}, {date} and {time}. */
    const val FILE_NAME_KEY = "VIRTUAL_RECORDER_FILE_NAME"
    const val NAME_GAME_FIRST = "{game} {date} {time}"
    const val NAME_DATE_FIRST = "{date} {time} {game}"
    const val NAME_DATE_ONLY = "{date} {time}"
    val fileNameOptions = listOf(NAME_GAME_FIRST, NAME_DATE_FIRST, NAME_DATE_ONLY)

    /** The recording stops when the screen goes off. */
    const val STOP_SCREEN_OFF_KEY = "VIRTUAL_RECORDER_STOP_SCREEN_OFF"

    /** What a recording does while its game is behind another app: [CONTINUE], [PAUSE] or [STOP]. */
    const val LEAVE_GAME_KEY = "VIRTUAL_RECORDER_LEAVE_GAME"
    const val CONTINUE = "continue"
    const val PAUSE = "pause"
    const val STOP = "stop"
    val leaveGameOptions = listOf(CONTINUE, PAUSE, STOP)

    /** The saved video's sides: as recorded, or turned to stand landscape or portrait. */
    const val ORIENTATION_KEY = "VIRTUAL_RECORDER_ORIENTATION"
    const val LANDSCAPE = "landscape"
    const val PORTRAIT = "portrait"
    val orientationOptions = listOf(AUTO, LANDSCAPE, PORTRAIT)

    /** Empty: Movies/Robian Game Turbo. Otherwise the folder the user picked (a document tree). */
    const val FOLDER_KEY = "VIRTUAL_RECORDER_FOLDER"
    const val LIMIT_MINUTES_KEY = "VIRTUAL_RECORDER_LIMIT_MINUTES"
    const val LIMIT_MB_KEY = "VIRTUAL_RECORDER_LIMIT_MB"
    const val COUNTDOWN_KEY = "VIRTUAL_RECORDER_COUNTDOWN"
    const val TIMER_KEY = "VIRTUAL_RECORDER_TIMER"

    const val ALL = "all"
    const val AUTO = "auto"
    const val GAME = "game"

    /** The capture rate slider's stops; past the last one it is [ALL], every frame. */
    val captureFpsSteps = listOf(30, 45, 60, 90, 120, 144, 165, 180, 240, 300, 360, 480)
    val resolutionOptions = listOf(GAME, "1440", "1080", "720", "480")

    const val HEVC = "hevc"
    const val AVC = "avc"
    const val AV1 = "av1"
    val codecOptions = listOf(HEVC, AVC, AV1)

    const val VBR = "vbr"
    const val CBR = "cbr"
    val bitrateModeOptions = listOf(VBR, CBR)
    val bitrateOptions = listOf("5", "10", "15", "20", "30", "40", "50", "60", "80", "100", "150", "200", "300", "400")

    // Words the app already shows for presets (ui/components/OptionLabel.kt).
    const val LOW = "Low"
    const val MEDIUM = "Medium"
    const val HIGH = "High"
    const val ULTRA = "Ultra"
    const val CUSTOM = "Custom"
    val qualityOptions = listOf(LOW, MEDIUM, HIGH, ULTRA, CUSTOM)

    /** The output rate slider's stops. */
    val outputFpsSteps = listOf(24, 25, 30, 48, 50, 60, 72, 90, 100, 120, 144, 165, 240)
    const val DEFAULT_OUTPUT_FPS = 60
    const val MIN_SHUTTER = 10
    const val DEFAULT_SHUTTER = 100

    const val INTERNAL = "internal"
    const val MIC = "mic"
    const val BOTH = "both"
    const val MUTE = "mute"
    val audioOptions = listOf(INTERNAL, MIC, BOTH, MUTE)

    const val MIX = "mix"
    const val SEPARATE = "separate"
    val audioTrackOptions = listOf(MIX, SEPARATE)

    val audioBitrateOptions = listOf("128", "192", "256", "320")
    const val DEFAULT_AUDIO_BITRATE = 192
    val sampleRateOptions = listOf("44100", "48000")
    const val DEFAULT_SAMPLE_RATE = 48000
    const val STEREO = "stereo"
    const val MONO = "mono"
    val channelOptions = listOf(STEREO, MONO)

    val countdownOptions = listOf("0", "3", "5")
    const val DEFAULT_VOLUME = 100
    const val MAX_VOLUME = 200

    // Highest values the engine takes: an encoder above them is not real.
    const val MAX_CAPTURE_FPS = 1000
    const val MAX_BITRATE_MBPS = 1000

    fun enabled(values: Map<String, String>): Boolean = values[KEY]?.trim().toBoolean()

    fun screenMode(values: Map<String, String>): Boolean = values[MODE_KEY]?.trim() == SCREEN_MODE

    /** 0 for every frame, otherwise the most frames a second recorded. */
    fun captureFps(value: String?): Int = positive(value, MAX_CAPTURE_FPS) ?: 0

    /**
     * The short side of the recorded video in pixels, 0 for the game's own size, or a share of the
     * game's size as a negative percentage (a saved "70%" is -70).
     */
    fun resolution(value: String?): Int {
        val text = value?.trim().orEmpty()
        if (text.endsWith("%")) return -(text.dropLast(1).trim().toIntOrNull()?.coerceIn(10, 100) ?: return 0)
        return text.toIntOrNull()?.takeIf { it in 144..4320 } ?: 0
    }

    fun codec(value: String?): String = value?.trim()?.takeIf { it in codecOptions } ?: HEVC

    /** 0 for automatic, otherwise megabits a second. */
    fun bitrateMbps(value: String?): Int = positive(value, MAX_BITRATE_MBPS) ?: 0

    fun quality(value: String?): String = value?.trim()?.takeIf { it in qualityOptions } ?: HIGH

    /** The share of the bitrate the size and the rate call for (engine/screen/config.cpp), 0 for Custom. */
    fun qualityFactor(value: String?): Float = when (quality(value)) {
        LOW -> .5f
        MEDIUM -> 1f
        ULTRA -> 2.5f
        CUSTOM -> 0f
        else -> 1.6f
    }

    fun keyframeSeconds(value: String?): Int = value?.trim()?.toIntOrNull()?.coerceIn(1, 10) ?: 1

    fun bitrateMode(value: String?): String = value?.trim()?.takeIf { it in bitrateModeOptions } ?: VBR

    fun blend(values: Map<String, String>): Boolean = values[BLEND_KEY]?.trim()?.toBooleanStrictOrNull() ?: true

    fun outputFps(value: String?): Int = positive(value, 240)?.coerceAtLeast(1) ?: DEFAULT_OUTPUT_FPS

    fun shutter(value: String?): Int {
        val number = value?.trim()?.toFloatOrNull()?.takeIf { it.isFinite() } ?: return DEFAULT_SHUTTER
        return number.coerceIn(MIN_SHUTTER.toFloat(), 100f).toInt()
    }

    fun audio(value: String?): String = value?.trim()?.takeIf { it in audioOptions } ?: INTERNAL

    fun audioTracks(value: String?): String = value?.trim()?.takeIf { it in audioTrackOptions } ?: MIX

    fun volume(value: String?): Int = value?.trim()?.toIntOrNull()?.coerceIn(0, MAX_VOLUME) ?: DEFAULT_VOLUME

    fun audioBitrateKbps(value: String?): Int = value?.trim()?.toIntOrNull()?.takeIf { it.toString() in audioBitrateOptions } ?: DEFAULT_AUDIO_BITRATE

    fun sampleRate(value: String?): Int = value?.trim()?.toIntOrNull()?.takeIf { it.toString() in sampleRateOptions } ?: DEFAULT_SAMPLE_RATE

    fun channels(value: String?): Int = if (value?.trim() == MONO) 1 else 2

    fun showTouches(values: Map<String, String>): Boolean = values[SHOW_TOUCHES_KEY]?.trim().toBoolean()

    fun micNoise(values: Map<String, String>): Boolean = values[MIC_NOISE_KEY]?.trim()?.toBooleanStrictOrNull() ?: true

    fun micEcho(values: Map<String, String>): Boolean = values[MIC_ECHO_KEY]?.trim().toBoolean()

    fun camera(values: Map<String, String>): Boolean = values[CAMERA_KEY]?.trim().toBoolean()

    fun cameraCorner(value: String?): String = value?.trim()?.takeIf { it in cameraCornerOptions } ?: BOTTOM_LEFT

    fun cameraSize(value: String?): Int = value?.trim()?.toIntOrNull()?.coerceIn(15, 50) ?: DEFAULT_CAMERA_SIZE

    fun fileName(value: String?): String = value?.trim()?.takeIf { it.isNotEmpty() } ?: NAME_GAME_FIRST

    /** [pattern] with its words filled in, and what a file name may not hold taken out. */
    fun fileName(pattern: String, game: String, date: String, time: String): String {
        val name = pattern.replace("{game}", game).replace("{date}", date).replace("{time}", time)
            .replace(Regex("[\\\\/:*?\"<>|\\u0000-\\u001f]"), "").trim().take(120)
        return name.ifEmpty { "$date $time" }
    }

    fun stopOnScreenOff(values: Map<String, String>): Boolean = values[STOP_SCREEN_OFF_KEY]?.trim()?.toBooleanStrictOrNull() ?: true

    /** Without a choice: the whole screen goes on recording, the game's frames wait for the game. */
    fun leaveGame(values: Map<String, String>): String = values[LEAVE_GAME_KEY]?.trim()?.takeIf { it in leaveGameOptions } ?: if (screenMode(values)) CONTINUE else PAUSE

    fun orientation(value: String?): String = value?.trim()?.takeIf { it in orientationOptions } ?: AUTO

    fun keepOriginal(values: Map<String, String>): Boolean = values[KEEP_ORIGINAL_KEY]?.trim().toBoolean()

    /** 0 for no limit. */
    fun limitMinutes(value: String?): Int = positive(value, 24 * 60) ?: 0

    /** 0 for no limit. */
    fun limitMb(value: String?): Int = positive(value, 1024 * 1024) ?: 0

    fun countdownSeconds(value: String?): Int = value?.trim()?.toIntOrNull()?.coerceIn(0, 30) ?: 0

    fun timer(values: Map<String, String>): Boolean = values[TIMER_KEY]?.trim()?.toBooleanStrictOrNull() ?: true

    private fun positive(value: String?, highest: Int): Int? {
        val text = value?.trim().orEmpty()
        if (text.isEmpty() || text == ALL || text == AUTO) return null
        return text.toIntOrNull()?.takeIf { it > 0 }?.coerceAtMost(highest)
    }
}
