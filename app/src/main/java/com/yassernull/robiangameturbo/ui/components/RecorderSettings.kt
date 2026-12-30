package com.yassernull.robiangameturbo.ui.components

import android.content.Context
import android.hardware.display.DisplayManager
import android.net.Uri
import android.view.Display
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.recorder.RecorderCodecs
import com.yassernull.robiangameturbo.core.recorder.RecorderSettings
import kotlin.math.roundToInt

private val LIMIT_MINUTES_OPTIONS = listOf("none", "5", "10", "30", "60")
private val LIMIT_MB_OPTIONS = listOf("none", "500", "1000", "4000", "16000")
private const val CUSTOM = "Custom"

/**
 * The screen recorder: on or off, then what a recording takes, its frame blending, its sound,
 * where it is saved and how it is started. The same in a game's settings and in the in-game menu.
 * [askText] asks for a value typed in; [onPickFolder] is null where no folder can be picked (the
 * in-game menu, a window of its own), and [onMicrophone], called when the microphone is chosen, asks
 * for its permission where that can be asked; [onTurnedOn] likewise asks to post the recording's
 * notifications.
 */
@Composable
fun recorderSettings(
    values: Map<String, String>,
    enabled: Boolean = true,
    onSettingChange: (String, String) -> Unit,
    askText: (title: String, current: String, onDone: (String) -> Unit) -> Unit,
    onPickFolder: (() -> Unit)? = null,
    onMicrophone: (() -> Unit)? = null,
    onTurnedOn: (() -> Unit)? = null,
    screenAvailable: Boolean = true,
    onCamera: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val on = RecorderSettings.enabled(values)
    val (screenWidth, screenHeight) = remember { screenSize(context) }
    val codecs = remember { RecorderCodecs.available }
    val codec = RecorderSettings.codec(values[RecorderSettings.CODEC_KEY]).let { if (codecs.isEmpty() || it in codecs) it else codecs.first() }

    // The encoder's limit at the recorded size goes with every change of the size or the codec.
    fun saveSize(codecValue: String, resolutionValue: String?) {
        val (width, height) = RecorderCodecs.recordedSize(RecorderSettings.resolution(resolutionValue), screenWidth, screenHeight)
        val limit = RecorderCodecs.frameRateLimit(codecValue, width, height)
        onSettingChange(RecorderSettings.ENCODE_LIMIT_KEY, limit.toString())
    }

    switchRow(
        title = stringResource(R.string.recorder_title),
        checked = on,
        enabled = enabled,
        note = stringResource(R.string.recorder_note),
    ) {
        onSettingChange(RecorderSettings.KEY, it.toString())
        if (it) {
            saveSize(codec, values[RecorderSettings.RESOLUTION_KEY])
            onTurnedOn?.invoke()
        }
    }
    AnimatedVisibility(visible = on) {
        Column(Modifier.fillMaxWidth()) {
            modeSettings(values, enabled, screenAvailable) { key, value ->
                onSettingChange(key, value)
                // Android takes the screen's sound only for an app that may use the microphone.
                if (value == RecorderSettings.SCREEN_MODE && RecorderSettings.audio(values[RecorderSettings.AUDIO_KEY]) != RecorderSettings.MUTE) onMicrophone?.invoke()
            }
            captureSettings(values, codec, codecs, screenWidth, screenHeight, enabled, onSettingChange, askText, ::saveSize)
            blendingSettings(values, enabled, onSettingChange, askText)
            soundSettings(values, enabled) { key, value ->
                onSettingChange(key, value)
                if (key == RecorderSettings.AUDIO_KEY && (value == RecorderSettings.MIC || value == RecorderSettings.BOTH)) onMicrophone?.invoke()
            }
            cameraSettings(values, enabled && screenAvailable, onSettingChange, onCamera)
            savingSettings(values, enabled, onSettingChange, askText, onPickFolder)
            heading(stringResource(R.string.recorder_controls))
            val countdown = RecorderSettings.countdownSeconds(values[RecorderSettings.COUNTDOWN_KEY]).toString()
            choiceRow(
                title = stringResource(R.string.recorder_countdown),
                options = RecorderSettings.countdownOptions,
                selected = countdown.takeIf { it in RecorderSettings.countdownOptions } ?: RecorderSettings.countdownOptions.first(),
                enabled = enabled,
                labels = RecorderSettings.countdownOptions.map { if (it == "0") optionLabel("none") else stringResource(R.string.recorder_seconds, it.toInt()) },
            ) { onSettingChange(RecorderSettings.COUNTDOWN_KEY, it) }
            switchRow(
                title = stringResource(R.string.recorder_timer),
                checked = RecorderSettings.timer(values),
                enabled = enabled,
            ) { onSettingChange(RecorderSettings.TIMER_KEY, it.toString()) }
            choiceRow(
                title = stringResource(R.string.recorder_leave_game),
                options = RecorderSettings.leaveGameOptions,
                selected = RecorderSettings.leaveGame(values),
                enabled = enabled,
                note = stringResource(R.string.recorder_leave_game_note),
            ) { onSettingChange(RecorderSettings.LEAVE_GAME_KEY, it) }
            switchRow(
                title = stringResource(R.string.recorder_stop_screen_off),
                checked = RecorderSettings.stopOnScreenOff(values),
                enabled = enabled,
            ) { onSettingChange(RecorderSettings.STOP_SCREEN_OFF_KEY, it.toString()) }
        }
    }
}

@Composable
private fun modeSettings(values: Map<String, String>, enabled: Boolean, screenAvailable: Boolean, onSettingChange: (String, String) -> Unit) {
    val screen = RecorderSettings.screenMode(values)
    choiceRow(
        title = stringResource(R.string.recorder_mode),
        options = RecorderSettings.modeOptions,
        selected = if (screen) RecorderSettings.SCREEN_MODE else RecorderSettings.GAME_MODE,
        enabled = enabled,
        note = stringResource(if (screen) R.string.recorder_mode_screen_note else R.string.recorder_mode_game_note),
    ) { onSettingChange(RecorderSettings.MODE_KEY, it) }
    if (screen && !screenAvailable) settingNote(stringResource(R.string.recorder_mode_screen_patched))
    if (screen) {
        switchRow(
            title = stringResource(R.string.recorder_show_touches),
            checked = RecorderSettings.showTouches(values),
            enabled = enabled,
            note = stringResource(R.string.recorder_show_touches_note),
        ) { onSettingChange(RecorderSettings.SHOW_TOUCHES_KEY, it.toString()) }
    }
}

@Composable
private fun captureSettings(
    values: Map<String, String>,
    codec: String,
    codecs: List<String>,
    screenWidth: Int,
    screenHeight: Int,
    enabled: Boolean,
    onSettingChange: (String, String) -> Unit,
    askText: (String, String, (String) -> Unit) -> Unit,
    saveSize: (String, String?) -> Unit,
) {
    heading(stringResource(R.string.recorder_capture))
    rateSlider(
        title = stringResource(R.string.recorder_capture_fps),
        stops = RecorderSettings.captureFpsSteps,
        stored = RecorderSettings.captureFps(values[RecorderSettings.CAPTURE_FPS_KEY]),
        withMax = true,
        enabled = enabled,
        note = stringResource(R.string.recorder_capture_fps_note),
    ) { onSettingChange(RecorderSettings.CAPTURE_FPS_KEY, if (it == 0) RecorderSettings.ALL else it.toString()) }
    val resolutionTitle = stringResource(R.string.recorder_resolution)
    val resolutionHint = stringResource(R.string.recorder_resolution_custom)
    dropdownWithCustom(
        title = resolutionTitle,
        stored = values[RecorderSettings.RESOLUTION_KEY],
        fallback = RecorderSettings.GAME,
        options = RecorderSettings.resolutionOptions,
        enabled = enabled,
        askTitle = resolutionHint,
        askText = askText,
        onSave = {
            onSettingChange(RecorderSettings.RESOLUTION_KEY, it)
            saveSize(codec, it)
        },
    )
    if (codecs.isNotEmpty()) {
        choiceRow(
            title = stringResource(R.string.recorder_codec),
            options = codecs,
            selected = codec,
            enabled = enabled,
        ) {
            onSettingChange(RecorderSettings.CODEC_KEY, it)
            saveSize(it, values[RecorderSettings.RESOLUTION_KEY])
        }
    }
    val (width, height) = RecorderCodecs.recordedSize(RecorderSettings.resolution(values[RecorderSettings.RESOLUTION_KEY]), screenWidth, screenHeight)
    val limit = remember(codec, width, height) { RecorderCodecs.frameRateLimit(codec, width, height) }
    settingNote(if (limit > 0) stringResource(R.string.recorder_encoder_limit, limit, width, height) else stringResource(R.string.recorder_encoder_unknown))
    val quality = RecorderSettings.quality(values[RecorderSettings.QUALITY_KEY])
    choiceRow(
        title = stringResource(R.string.recorder_quality),
        options = RecorderSettings.qualityOptions,
        selected = quality,
        enabled = enabled,
        note = stringResource(R.string.recorder_quality_note),
    ) { onSettingChange(RecorderSettings.QUALITY_KEY, it) }
    if (quality == RecorderSettings.CUSTOM) {
        dropdownWithCustom(
            title = stringResource(R.string.recorder_bitrate),
            stored = values[RecorderSettings.BITRATE_KEY],
            fallback = RecorderSettings.bitrateOptions[RecorderSettings.bitrateOptions.size / 2],
            options = RecorderSettings.bitrateOptions,
            enabled = enabled,
            askText = askText,
            onSave = { onSettingChange(RecorderSettings.BITRATE_KEY, it) },
        )
    }
    choiceRow(
        title = stringResource(R.string.recorder_bitrate_mode),
        options = RecorderSettings.bitrateModeOptions,
        selected = RecorderSettings.bitrateMode(values[RecorderSettings.BITRATE_MODE_KEY]),
        enabled = enabled,
    ) { onSettingChange(RecorderSettings.BITRATE_MODE_KEY, it) }
    val keyframe = RecorderSettings.keyframeSeconds(values[RecorderSettings.KEYFRAME_KEY]).toString()
    choiceRow(
        title = stringResource(R.string.recorder_keyframe),
        options = RecorderSettings.keyframeOptions,
        selected = keyframe.takeIf { it in RecorderSettings.keyframeOptions } ?: RecorderSettings.keyframeOptions.first(),
        enabled = enabled,
        labels = RecorderSettings.keyframeOptions.map { stringResource(R.string.recorder_seconds, it.toInt()) },
    ) { onSettingChange(RecorderSettings.KEYFRAME_KEY, it) }
}

@Composable
private fun blendingSettings(
    values: Map<String, String>,
    enabled: Boolean,
    onSettingChange: (String, String) -> Unit,
    askText: (String, String, (String) -> Unit) -> Unit,
) {
    heading(stringResource(R.string.recorder_blending))
    val blend = RecorderSettings.blend(values)
    switchRow(
        title = stringResource(R.string.recorder_blend),
        checked = blend,
        enabled = enabled,
        note = stringResource(R.string.recorder_blend_note),
    ) { onSettingChange(RecorderSettings.BLEND_KEY, it.toString()) }
    AnimatedVisibility(visible = blend) {
        Column(Modifier.fillMaxWidth()) {
            rateSlider(
                title = stringResource(R.string.recorder_output_fps),
                stops = RecorderSettings.outputFpsSteps,
                stored = RecorderSettings.outputFps(values[RecorderSettings.OUTPUT_FPS_KEY]),
                withMax = false,
                enabled = enabled,
            ) { onSettingChange(RecorderSettings.OUTPUT_FPS_KEY, it.toString()) }
            percentSlider(
                title = stringResource(R.string.recorder_shutter),
                stored = RecorderSettings.shutter(values[RecorderSettings.SHUTTER_KEY]),
                range = RecorderSettings.MIN_SHUTTER..100,
                enabled = enabled,
                note = stringResource(R.string.recorder_shutter_note),
            ) { onSettingChange(RecorderSettings.SHUTTER_KEY, it.toString()) }
            dropdownWithCustom(
                title = stringResource(R.string.recorder_output_bitrate),
                stored = values[RecorderSettings.OUTPUT_BITRATE_KEY],
                fallback = RecorderSettings.AUTO,
                options = listOf(RecorderSettings.AUTO) + RecorderSettings.bitrateOptions,
                enabled = enabled,
                askText = askText,
                onSave = { onSettingChange(RecorderSettings.OUTPUT_BITRATE_KEY, it) },
            )
            switchRow(
                title = stringResource(R.string.recorder_keep_original),
                checked = RecorderSettings.keepOriginal(values),
                enabled = enabled,
                note = stringResource(R.string.recorder_keep_original_note),
            ) { onSettingChange(RecorderSettings.KEEP_ORIGINAL_KEY, it.toString()) }
        }
    }
}

@Composable
private fun soundSettings(values: Map<String, String>, enabled: Boolean, onSettingChange: (String, String) -> Unit) {
    heading(stringResource(R.string.recorder_sound))
    val audio = RecorderSettings.audio(values[RecorderSettings.AUDIO_KEY])
    choiceRow(
        title = stringResource(R.string.recorder_audio),
        options = RecorderSettings.audioOptions,
        selected = audio,
        enabled = enabled,
    ) { onSettingChange(RecorderSettings.AUDIO_KEY, it) }
    if (audio == RecorderSettings.MUTE) return
    if (audio == RecorderSettings.BOTH) {
        choiceRow(
            title = stringResource(R.string.recorder_audio_tracks),
            options = RecorderSettings.audioTrackOptions,
            selected = RecorderSettings.audioTracks(values[RecorderSettings.AUDIO_TRACKS_KEY]),
            enabled = enabled,
        ) { onSettingChange(RecorderSettings.AUDIO_TRACKS_KEY, it) }
    }
    if (audio != RecorderSettings.MIC) {
        percentSlider(
            title = stringResource(R.string.recorder_game_volume),
            stored = RecorderSettings.volume(values[RecorderSettings.GAME_VOLUME_KEY]),
            range = 0..RecorderSettings.MAX_VOLUME,
            enabled = enabled,
        ) { onSettingChange(RecorderSettings.GAME_VOLUME_KEY, it.toString()) }
    }
    if (audio != RecorderSettings.INTERNAL) {
        percentSlider(
            title = stringResource(R.string.recorder_mic_volume),
            stored = RecorderSettings.volume(values[RecorderSettings.MIC_VOLUME_KEY]),
            range = 0..RecorderSettings.MAX_VOLUME,
            enabled = enabled,
        ) { onSettingChange(RecorderSettings.MIC_VOLUME_KEY, it.toString()) }
        switchRow(
            title = stringResource(R.string.recorder_mic_noise),
            checked = RecorderSettings.micNoise(values),
            enabled = enabled,
        ) { onSettingChange(RecorderSettings.MIC_NOISE_KEY, it.toString()) }
        switchRow(
            title = stringResource(R.string.recorder_mic_echo),
            checked = RecorderSettings.micEcho(values),
            enabled = enabled,
            note = stringResource(R.string.recorder_mic_echo_note),
        ) { onSettingChange(RecorderSettings.MIC_ECHO_KEY, it.toString()) }
    }
    choiceRow(
        title = stringResource(R.string.recorder_audio_bitrate),
        options = RecorderSettings.audioBitrateOptions,
        selected = RecorderSettings.audioBitrateKbps(values[RecorderSettings.AUDIO_BITRATE_KEY]).toString(),
        enabled = enabled,
    ) { onSettingChange(RecorderSettings.AUDIO_BITRATE_KEY, it) }
    choiceRow(
        title = stringResource(R.string.recorder_sample_rate),
        options = RecorderSettings.sampleRateOptions,
        selected = RecorderSettings.sampleRate(values[RecorderSettings.SAMPLE_RATE_KEY]).toString(),
        enabled = enabled,
    ) { onSettingChange(RecorderSettings.SAMPLE_RATE_KEY, it) }
    choiceRow(
        title = stringResource(R.string.recorder_channels),
        options = RecorderSettings.channelOptions,
        selected = if (RecorderSettings.channels(values[RecorderSettings.CHANNELS_KEY]) == 1) RecorderSettings.MONO else RecorderSettings.STEREO,
        enabled = enabled,
    ) { onSettingChange(RecorderSettings.CHANNELS_KEY, it) }
}

@Composable
private fun cameraSettings(values: Map<String, String>, enabled: Boolean, onSettingChange: (String, String) -> Unit, onCamera: (() -> Unit)?) {
    heading(stringResource(R.string.recorder_camera_heading))
    val on = RecorderSettings.camera(values)
    switchRow(
        title = stringResource(R.string.recorder_camera),
        checked = on,
        enabled = enabled,
        note = stringResource(R.string.recorder_camera_note),
    ) {
        onSettingChange(RecorderSettings.CAMERA_KEY, it.toString())
        if (it) onCamera?.invoke()
    }
    if (!on) return
    choiceRow(
        title = stringResource(R.string.recorder_camera_corner),
        options = RecorderSettings.cameraCornerOptions,
        selected = RecorderSettings.cameraCorner(values[RecorderSettings.CAMERA_CORNER_KEY]),
        enabled = enabled,
    ) { onSettingChange(RecorderSettings.CAMERA_CORNER_KEY, it) }
    percentSlider(
        title = stringResource(R.string.recorder_camera_size),
        stored = RecorderSettings.cameraSize(values[RecorderSettings.CAMERA_SIZE_KEY]),
        range = 15..50,
        enabled = enabled,
    ) { onSettingChange(RecorderSettings.CAMERA_SIZE_KEY, it.toString()) }
}

@Composable
private fun savingSettings(
    values: Map<String, String>,
    enabled: Boolean,
    onSettingChange: (String, String) -> Unit,
    askText: (String, String, (String) -> Unit) -> Unit,
    onPickFolder: (() -> Unit)?,
) {
    heading(stringResource(R.string.recorder_saving))
    choiceRow(
        title = stringResource(R.string.recorder_orientation),
        options = RecorderSettings.orientationOptions,
        selected = RecorderSettings.orientation(values[RecorderSettings.ORIENTATION_KEY]),
        enabled = enabled,
        note = stringResource(R.string.recorder_orientation_note),
    ) { onSettingChange(RecorderSettings.ORIENTATION_KEY, it) }
    val folder = values[RecorderSettings.FOLDER_KEY].orEmpty()
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.recorder_folder), style = MaterialTheme.typography.titleMedium)
            Text(
                if (folder.isEmpty()) stringResource(R.string.recorder_folder_default) else folderName(folder),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (onPickFolder != null) {
            if (folder.isNotEmpty()) {
                TextButton(onClick = { onSettingChange(RecorderSettings.FOLDER_KEY, "") }, enabled = enabled) {
                    Text(stringResource(R.string.recorder_folder_reset))
                }
            }
            TextButton(onClick = onPickFolder, enabled = enabled) { Text(stringResource(R.string.recorder_folder_choose)) }
        }
    }
    if (onPickFolder == null) settingNote(stringResource(R.string.recorder_folder_in_settings))
    dropdownWithCustom(
        title = stringResource(R.string.recorder_file_name),
        stored = values[RecorderSettings.FILE_NAME_KEY],
        fallback = RecorderSettings.NAME_GAME_FIRST,
        options = RecorderSettings.fileNameOptions,
        enabled = enabled,
        askTitle = stringResource(R.string.recorder_file_name_custom),
        askText = askText,
        onSave = { onSettingChange(RecorderSettings.FILE_NAME_KEY, it) },
    )
    dropdownWithCustom(
        title = stringResource(R.string.recorder_limit_minutes),
        stored = values[RecorderSettings.LIMIT_MINUTES_KEY],
        fallback = LIMIT_MINUTES_OPTIONS.first(),
        options = LIMIT_MINUTES_OPTIONS,
        enabled = enabled,
        askText = askText,
        onSave = { onSettingChange(RecorderSettings.LIMIT_MINUTES_KEY, it) },
    )
    dropdownWithCustom(
        title = stringResource(R.string.recorder_limit_mb),
        stored = values[RecorderSettings.LIMIT_MB_KEY],
        fallback = LIMIT_MB_OPTIONS.first(),
        options = LIMIT_MB_OPTIONS,
        enabled = enabled,
        askText = askText,
        onSave = { onSettingChange(RecorderSettings.LIMIT_MB_KEY, it) },
    )
}

/** A list of [options] and Custom, which asks for a value. A stored value that is not an option shows as Custom. */
@Composable
private fun dropdownWithCustom(
    title: String,
    stored: String?,
    fallback: String,
    options: List<String>,
    enabled: Boolean,
    askTitle: String = title,
    askText: (String, String, (String) -> Unit) -> Unit,
    onSave: (String) -> Unit,
) {
    val value = stored?.trim().orEmpty().ifEmpty { fallback }
    val custom = value !in options
    configDropdownRow(
        label = title,
        value = value,
        options = options + CUSTOM,
        enabled = enabled,
        onCustomOptionClick = { askText(askTitle, if (custom) value else "") { typed -> if (typed.isNotBlank()) onSave(typed.trim()) } },
        onSelect = onSave,
    )
}

/**
 * A frame rate picked from [stops], saved when it is let go. With [withMax] the last stop is Max,
 * saved as 0. A rate typed in elsewhere shows at the stop nearest to it.
 */
@Composable
private fun rateSlider(title: String, stops: List<Int>, stored: Int, withMax: Boolean, enabled: Boolean, note: String = "", onSave: (Int) -> Unit) {
    val positions = if (withMax) stops + 0 else stops
    fun indexOf(rate: Int): Int =
        if (rate <= 0) positions.lastIndex else stops.indices.minBy { kotlin.math.abs(stops[it] - rate) }
    var shown by remember(stored) { mutableFloatStateOf(indexOf(stored).toFloat()) }
    val rate = positions[shown.roundToInt().coerceIn(0, positions.lastIndex)]
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(
                if (rate == 0) optionLabel("Max") else stringResource(R.string.unit_fps, rate),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        Slider(
            value = shown,
            onValueChange = { shown = it.roundToInt().toFloat() },
            onValueChangeFinished = { if (rate != stored) onSave(rate) },
            valueRange = 0f..positions.lastIndex.toFloat(),
            steps = (positions.size - 2).coerceAtLeast(0),
            enabled = enabled,
        )
        if (note.isNotEmpty()) settingNote(note)
    }
}

/** A slider in whole percents, saved when it is let go. */
@Composable
private fun percentSlider(title: String, stored: Int, range: IntRange, enabled: Boolean, note: String = "", onSave: (Int) -> Unit) {
    var shown by remember(stored) { mutableFloatStateOf(stored.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.unit_percent, shown.roundToInt()), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = shown,
            onValueChange = { shown = (it / 5f).roundToInt() * 5f },
            onValueChangeFinished = {
                val percent = shown.roundToInt().coerceIn(range.first, range.last)
                if (percent != stored) onSave(percent)
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            enabled = enabled,
        )
        if (note.isNotEmpty()) settingNote(note)
    }
}

@Composable
private fun heading(title: String) = Text(
    title,
    style = MaterialTheme.typography.titleMedium,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(top = 14.dp, bottom = 4.dp),
)

// The folder a document tree names, as the files app shows it: the part after the volume.
private fun folderName(tree: String): String {
    val id = runCatching { Uri.parse(tree).lastPathSegment }.getOrNull().orEmpty()
    return id.substringAfter(':').ifEmpty { id }
}

// The panel's own size, landscape: games fill it, the system bars included.
private fun screenSize(context: Context): Pair<Int, Int> {
    val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
    val mode = display?.mode
    val width = mode?.physicalWidth ?: context.resources.displayMetrics.widthPixels
    val height = mode?.physicalHeight ?: context.resources.displayMetrics.heightPixels
    return maxOf(width, height) to minOf(width, height)
}
