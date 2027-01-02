// The crosshair's switch, its shape, color and size, and how it will look
package com.yassernull.robiangameturbo.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.services.overlay.Crosshair
import com.yassernull.robiangameturbo.services.overlay.CrosshairLook
import com.yassernull.robiangameturbo.services.overlay.CrosshairShape
import kotlin.math.roundToInt

private val PREVIEW_SCENE = Brush.verticalGradient(listOf(Color(0xFF7FA6C9), Color(0xFF4F6B4A), Color(0xFF2B2A26)))

/** [onChange] gets the profile key to save and its value. */
@Composable
internal fun crosshairSettings(values: Map<String, String>, enabled: Boolean = true, onChange: (String, String) -> Unit) {
    val on = Crosshair.isOn(values)
    val saved = Crosshair.look(values)
    // What a slider is at while it is dragged: the preview follows, the setting is saved as it is let go.
    var draft by remember(saved) { mutableStateOf(saved) }
    switchRow(stringResource(R.string.crosshair_show), on, enabled, note = stringResource(R.string.crosshair_note)) { onChange(Crosshair.KEY, it.toString()) }
    preview(draft)
    val usable = enabled && on
    valueSlider(
        title = stringResource(R.string.crosshair_shape),
        position = saved.shape.ordinal,
        last = CrosshairShape.entries.lastIndex,
        enabled = usable,
        value = { Text(stringResource(R.string.crosshair_shape_number, it + 1, CrosshairShape.entries.size), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary) },
        onDrag = { draft = draft.copy(shape = CrosshairShape.entries[it]) },
    ) { onChange(Crosshair.SHAPE_KEY, CrosshairShape.entries[it].id) }
    valueSlider(
        title = stringResource(R.string.crosshair_color),
        position = Crosshair.colors.indexOf(saved.color).coerceAtLeast(0),
        last = Crosshair.colors.lastIndex,
        enabled = usable,
        track = Crosshair.colors.map { Color(it) },
        value = { Box(Modifier.size(24.dp).clip(CircleShape).background(Color(Crosshair.colors[it]))) },
        onDrag = { draft = draft.copy(color = Crosshair.colors[it]) },
    ) { onChange(Crosshair.COLOR_KEY, Crosshair.colorText(Crosshair.colors[it])) }
    val smallest = Crosshair.SIZES_DP.first
    valueSlider(
        title = stringResource(R.string.crosshair_size),
        position = saved.sizeDp - smallest,
        last = Crosshair.SIZES_DP.last - smallest,
        enabled = usable,
        value = { Text(stringResource(R.string.unit_dp, it + smallest), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary) },
        onDrag = { draft = draft.copy(sizeDp = it + smallest) },
    ) { onChange(Crosshair.SIZE_KEY, (it + smallest).toString()) }
}

// In its real size, over colors like a game's: bright above, dark below.
@Composable
private fun preview(look: CrosshairLook) {
    Canvas(Modifier.fillMaxWidth().padding(vertical = 8.dp).height((Crosshair.SIZES_DP.last + 36).dp).clip(RoundedCornerShape(16.dp)).background(PREVIEW_SCENE)) {
        drawIntoCanvas { Crosshair.draw(it.nativeCanvas, look, size.width / 2, size.height / 2, look.sizeDp.dp.toPx()) }
    }
}

/** A slider over the whole numbers from 0 to [last]. [track], from first to last, replaces its plain line. */
@Composable
private fun valueSlider(
    title: String,
    position: Int,
    last: Int,
    enabled: Boolean,
    value: @Composable (Int) -> Unit,
    onDrag: (Int) -> Unit,
    track: List<Color>? = null,
    onDone: (Int) -> Unit,
) {
    var at by remember(position) { mutableFloatStateOf(position.toFloat()) }
    val stop = at.roundToInt().coerceIn(0, last)
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            value(stop)
        }
        Box(contentAlignment = Alignment.Center) {
            if (track != null) {
                // The slider runs from the right in Arabic; a gradient does not turn by itself.
                val ordered = if (LocalLayoutDirection.current == LayoutDirection.Rtl) track.reversed() else track
                Box(Modifier.fillMaxWidth().height(14.dp).clip(CircleShape).background(Brush.horizontalGradient(ordered), alpha = if (enabled) 1f else DISABLED_ALPHA))
            }
            val clear = Color.Transparent
            Slider(
                value = at,
                onValueChange = {
                    val before = at.roundToInt()
                    at = it
                    if (it.roundToInt() != before) onDrag(it.roundToInt().coerceIn(0, last))
                },
                onValueChangeFinished = { at.roundToInt().coerceIn(0, last).takeIf { it != position }?.let(onDone) },
                valueRange = 0f..last.toFloat(),
                enabled = enabled,
                colors = if (track == null) {
                    SliderDefaults.colors()
                } else {
                    SliderDefaults.colors(activeTrackColor = clear, inactiveTrackColor = clear, activeTickColor = clear, inactiveTickColor = clear, disabledActiveTrackColor = clear, disabledInactiveTrackColor = clear)
                },
            )
        }
    }
}
