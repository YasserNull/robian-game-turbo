// The shown name of a stored setting value
package com.yassernull.robiangameturbo.ui.components

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.yassernull.robiangameturbo.R

/** Words saved in game profiles, and the strings shown for them. Other values are shown as they are. */
@StringRes
private fun optionRes(option: String): Int? = when (option) {
    "Default" -> R.string.option_default
    "Custom" -> R.string.option_custom
    "On" -> R.string.option_on
    "Off" -> R.string.option_off
    "Max" -> R.string.option_max
    "Low" -> R.string.option_low
    "Medium" -> R.string.option_medium
    "High" -> R.string.option_high
    "Ultra" -> R.string.option_ultra
    "Nearest" -> R.string.option_nearest
    "SGSR Quality" -> R.string.option_sgsr_quality
    // The screen recorder's (core/recorder/RecorderSettings.kt).
    "all" -> R.string.option_all
    "game_frames" -> R.string.option_game_frames
    "screen" -> R.string.option_screen
    "landscape" -> R.string.option_landscape
    "top_left" -> R.string.option_top_left
    "top_right" -> R.string.option_top_right
    "bottom_left" -> R.string.option_bottom_left
    "bottom_right" -> R.string.option_bottom_right
    "{game} {date} {time}" -> R.string.option_name_game_first
    "{date} {time} {game}" -> R.string.option_name_date_first
    "{date} {time}" -> R.string.option_name_date_only
    "continue" -> R.string.option_continue
    "pause" -> R.string.option_pause
    "stop" -> R.string.option_stop
    "portrait" -> R.string.option_portrait
    "auto" -> R.string.option_auto
    "game" -> R.string.option_game
    "none" -> R.string.option_none
    "hevc" -> R.string.option_hevc
    "avc" -> R.string.option_avc
    "av1" -> R.string.option_av1
    "vbr" -> R.string.option_vbr
    "cbr" -> R.string.option_cbr
    "internal" -> R.string.option_internal
    "mic" -> R.string.option_mic
    "both" -> R.string.option_both
    "mute" -> R.string.option_mute
    "mix" -> R.string.option_mix
    "separate" -> R.string.option_separate
    "stereo" -> R.string.option_stereo
    "mono" -> R.string.option_mono
    "44100" -> R.string.option_44100
    "48000" -> R.string.option_48000
    else -> null
}

@Composable
internal fun optionLabel(option: String): String = optionRes(option)?.let { stringResource(it) } ?: option
