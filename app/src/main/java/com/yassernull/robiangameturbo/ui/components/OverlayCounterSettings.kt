// Switches and order of the floating counter's figures
package com.yassernull.robiangameturbo.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.services.overlay.OverlayItem
import com.yassernull.robiangameturbo.services.overlay.OverlayItems
import kotlin.math.roundToInt

internal val OverlayItem.title: Int
    get() = when (this) {
        OverlayItem.FPS -> R.string.overlay_fps
        OverlayItem.GENERATED -> R.string.overlay_generated
        OverlayItem.MS -> R.string.overlay_ms
        OverlayItem.CPU_TEMPERATURE -> R.string.overlay_cpu_temperature
        OverlayItem.DEVICE_TEMPERATURE -> R.string.overlay_device_temperature
        OverlayItem.RAM -> R.string.overlay_ram
        OverlayItem.PING -> R.string.overlay_ping
        OverlayItem.RECORDING -> R.string.overlay_recording
    }

/** [onChange] gets the profile keys to save. */
@Composable
internal fun overlayCounterSettings(values: Map<String, String>, enabled: Boolean = true, onChange: (Map<String, String>) -> Unit) {
    val items = OverlayItems.order(values)
    items.forEachIndexed { index, item ->
        key(item) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(item.title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = { onChange(OverlayItems.move(item, -1, values)) }, enabled = enabled && index > 0) {
                    Icon(Icons.Default.KeyboardArrowUp, contentDescription = stringResource(R.string.menu_move_up))
                }
                IconButton(onClick = { onChange(OverlayItems.move(item, 1, values)) }, enabled = enabled && index < items.lastIndex) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = stringResource(R.string.menu_move_down))
                }
                Switch(checked = OverlayItems.isOn(item, values), enabled = enabled, onCheckedChange = { onChange(OverlayItems.toggle(item, it, values)) })
            }
        }
    }
    switchRow(stringResource(R.string.overlay_graph), OverlayItems.graph(values), enabled) { onChange(OverlayItems.toggleGraph(it, values)) }
    switchRow(stringResource(R.string.overlay_colors), OverlayItems.colored(values), enabled) { onChange(mapOf(OverlayItems.COLORS_KEY to it.toString())) }
    val cornerTitle = stringResource(R.string.overlay_corner)
    counterSlider(cornerTitle, OverlayItems.cornerDp(values), 0..OverlayItems.MAX_CORNER_DP, { stringResource(R.string.unit_dp, it) }, enabled) {
        onChange(mapOf(OverlayItems.CORNER_KEY to it.toString()))
    }
    counterSlider(stringResource(R.string.overlay_blur), OverlayItems.blur(values), 0..100, { stringResource(R.string.unit_percent, it) }, enabled) {
        onChange(mapOf(OverlayItems.BLUR_KEY to it.toString()))
    }
}

/** A whole number from [range]; [onValueChange] gets it when the slider is let go. */
@Composable
private fun counterSlider(title: String, value: Int, range: IntRange, text: @Composable (Int) -> String, enabled: Boolean, onValueChange: (Int) -> Unit) {
    var position by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            Text(text(position.roundToInt()), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = position,
            onValueChange = { position = it },
            onValueChangeFinished = { position.roundToInt().coerceIn(range).takeIf { it != value }?.let(onValueChange) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            enabled = enabled,
        )
    }
}
