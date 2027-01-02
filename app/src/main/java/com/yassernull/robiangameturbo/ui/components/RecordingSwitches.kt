// What a game records in its log, in the app and in the in-game menu
package com.yassernull.robiangameturbo.ui.components

import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.shaders.ShaderSettings

// The game's drawing calls (engine/renderlog), read when the game starts: "true" or absent.
internal const val RENDER_LOG_KEY = "VIRTUAL_RENDER_LOG"
private const val BLUR_LOG_KEY = "VIRTUAL_BLUR_LOG"

@Composable
internal fun recordingSwitches(values: Map<String, String>, enabled: Boolean = true, onSettingChange: (String, String) -> Unit) {
    recordingSwitch(R.string.blur_log, null, values[BLUR_LOG_KEY].toBoolean(), enabled) { onSettingChange(BLUR_LOG_KEY, it.toString()) }
    recordingSwitch(R.string.render_log, R.string.render_log_note, values[RENDER_LOG_KEY].toBoolean(), enabled) { onSettingChange(RENDER_LOG_KEY, it.toString()) }
    recordingSwitch(R.string.shader_log, R.string.shader_log_summary, values[ShaderSettings.LOG_KEY].toBoolean(), enabled) { onSettingChange(ShaderSettings.LOG_KEY, it.toString()) }
}

// In the look of the switches beside it in Logs & debug.
@Composable
private fun recordingSwitch(title: Int, summary: Int?, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    var on by remember(checked) { mutableStateOf(checked) }
    ListItem(
        colors = clearListItem(),
        headlineContent = { Text(stringResource(title)) },
        supportingContent = summary?.let { { Text(stringResource(it)) } },
        trailingContent = {
            Switch(checked = on, enabled = enabled, onCheckedChange = {
                on = it
                onChange(it)
            })
        },
    )
}
