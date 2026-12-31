// Settings panel of the frame generation test screen
package com.yassernull.robiangameturbo.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.framegen.FrameGenTestSettings
import com.yassernull.robiangameturbo.core.framegen.TEST_FPS_MAX
import com.yassernull.robiangameturbo.core.framegen.TEST_SCENE_BLACK_HOLE
import com.yassernull.robiangameturbo.core.framegen.TEST_SCENE_LOOK_AROUND
import com.yassernull.robiangameturbo.core.framegen.TEST_SCENE_SQUARES
import com.yassernull.robiangameturbo.core.graphics.FrameBlending
import kotlin.math.roundToInt

private const val FPS_MIN = 10f

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun frameGenTestPanel(
    settings: FrameGenTestSettings,
    onChange: (FrameGenTestSettings) -> Unit,
    onClose: () -> Unit,
    onBenchmark: () -> Unit,
    onVirtualScreen: (() -> Unit)?,
) {
    Surface(
        color = Color(0xF2101018),
        contentColor = Color.White,
        modifier = Modifier.width(360.dp).fillMaxHeight(),
    ) {
        Column(
            Modifier.screenPadding().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.frame_test_settings),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                IconButton(onClick = onClose) {
                    Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_close))
                }
            }
            sceneDropdown(settings.scene) { onChange(settings.copy(scene = it)) }
            var fps by remember(settings.fps) { mutableFloatStateOf(settings.fps.toFloat()) }
            testSlider(
                title = stringResource(R.string.frame_test_fps),
                value = if (fps.roundToInt() >= TEST_FPS_MAX) stringResource(R.string.frame_test_fps_max) else fps.roundToInt().toString(),
                position = fps,
                range = FPS_MIN..TEST_FPS_MAX.toFloat(),
                steps = (TEST_FPS_MAX - FPS_MIN.toInt()) / 5 - 1,
                onValue = { fps = it },
                onDone = { onChange(settings.copy(fps = (fps / 5f).roundToInt() * 5)) },
            )
            var load by remember(settings.cpuLoad) { mutableFloatStateOf(settings.cpuLoad.toFloat()) }
            testSlider(
                title = stringResource(R.string.frame_test_cpu),
                value = stringResource(R.string.frame_test_cpu_value, load.roundToInt()),
                position = load,
                range = 0f..100f,
                steps = 19,
                onValue = { load = it },
                onDone = { onChange(settings.copy(cpuLoad = (load / 5f).roundToInt() * 5)) },
            )
            sectionTitle(stringResource(R.string.frame_generation_title))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                toggle(stringResource(R.string.frame_generation_enable), settings.enabled) {
                    onChange(settings.copy(enabled = !settings.enabled))
                }
            }
            AnimatedVisibility(settings.enabled, enter = fadeIn() + expandVertically(), exit = fadeOut() + shrinkVertically()) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (level in 2..16) {
                        FilterChip(
                            selected = settings.level == level,
                            onClick = { onChange(settings.copy(level = level)) },
                            label = { Text(stringResource(R.string.frame_multiplier, level)) },
                        )
                    }
                }
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                toggle(stringResource(R.string.frame_generation_mode_game_first), settings.gameFirst) {
                    onChange(settings.copy(gameFirst = !settings.gameFirst))
                }
                toggle(stringResource(R.string.frame_generation_hw_motion), settings.hardwareMotion) {
                    onChange(settings.copy(hardwareMotion = !settings.hardwareMotion))
                }
                toggle(stringResource(R.string.frame_generation_force), settings.force) {
                    onChange(settings.copy(force = !settings.force))
                }
                toggle(stringResource(R.string.frame_generation_ahead), settings.ahead) {
                    onChange(settings.copy(ahead = !settings.ahead))
                }
                toggle(stringResource(R.string.frame_blending_title), settings.blending) {
                    onChange(settings.copy(blending = !settings.blending))
                }
            }
            maxGeneratedSlider(settings.maxGenerated) { onChange(settings.copy(maxGenerated = it)) }
            if (settings.blending) {
                var shutter by remember(settings.shutter) { mutableFloatStateOf(settings.shutter.toFloat()) }
                testSlider(
                    title = stringResource(R.string.frame_blending_shutter),
                    value = stringResource(R.string.unit_percent, shutter.roundToInt()),
                    position = shutter,
                    range = FrameBlending.MIN_SHUTTER.toFloat()..100f,
                    steps = 8,
                    onValue = { shutter = it },
                    onDone = { onChange(settings.copy(shutter = (shutter / 10f).roundToInt() * 10)) },
                )
            }
            Button(onClick = onBenchmark, modifier = Modifier.fillMaxWidth().padding(top = 16.dp)) {
                Text(stringResource(R.string.frame_test_benchmark))
            }
            // The separate screen (Shizuku) with frame generation, for the game picked on the home screen.
            Button(onClick = { onVirtualScreen?.invoke() }, enabled = onVirtualScreen != null, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                Text(stringResource(R.string.frame_test_virtual_screen))
            }
            Text(
                stringResource(if (onVirtualScreen != null) R.string.frame_test_virtual_screen_note else R.string.frame_test_virtual_screen_unavailable),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 4.dp),
            )
            Text(
                stringResource(R.string.frame_test_benchmark_note),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.7f),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun sceneDropdown(selected: Int, onSelect: (Int) -> Unit) {
    val names = listOf(
        TEST_SCENE_BLACK_HOLE to stringResource(R.string.frame_test_scene_black_hole),
        TEST_SCENE_LOOK_AROUND to stringResource(R.string.frame_test_scene_look_around),
        TEST_SCENE_SQUARES to stringResource(R.string.frame_test_scene_squares),
    )
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(stringResource(R.string.frame_test_scene), style = MaterialTheme.typography.titleSmall)
        Box {
            OutlinedButton(onClick = { open = true }, modifier = Modifier.fillMaxWidth()) {
                Text(names.first { it.first == selected }.second, modifier = Modifier.weight(1f))
                Icon(Icons.Default.ArrowDropDown, contentDescription = null)
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                names.forEach { (id, name) ->
                    DropdownMenuItem(text = { Text(name) }, onClick = {
                        open = false
                        onSelect(id)
                    })
                }
            }
        }
    }
}

@Composable
private fun sectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp))
}

@Composable
private fun toggle(label: String, selected: Boolean, onClick: () -> Unit) {
    FilterChip(selected = selected, onClick = onClick, label = { Text(label) })
}

@Composable
private fun testSlider(
    title: String,
    value: String,
    position: Float,
    range: ClosedFloatingPointRange<Float>,
    steps: Int,
    onValue: (Float) -> Unit,
    onDone: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Row(Modifier.fillMaxWidth()) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.titleSmall)
        }
        Slider(value = position, onValueChange = onValue, onValueChangeFinished = onDone, valueRange = range, steps = steps)
    }
}
