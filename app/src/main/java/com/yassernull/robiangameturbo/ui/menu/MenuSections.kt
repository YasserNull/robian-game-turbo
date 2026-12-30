// The settings of each section of the in-game menu
package com.yassernull.robiangameturbo.ui.menu

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.MicOff
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.graphics.Msaa
import com.yassernull.robiangameturbo.core.graphics.TextureQuality
import com.yassernull.robiangameturbo.core.graphics.Upscaler
import com.yassernull.robiangameturbo.core.recorder.RecorderControl
import com.yassernull.robiangameturbo.core.recorder.RecorderSettings
import com.yassernull.robiangameturbo.data.models.customDevicePropKeys
import com.yassernull.robiangameturbo.data.models.loadGpuConfigOptions
import com.yassernull.robiangameturbo.data.models.loadScreenOptions
import com.yassernull.robiangameturbo.data.models.selectedDeviceModule
import com.yassernull.robiangameturbo.ui.components.DiagnosticText
import com.yassernull.robiangameturbo.ui.components.RAM_FREE_KEY
import com.yassernull.robiangameturbo.ui.components.RAM_TOTAL_KEY
import com.yassernull.robiangameturbo.ui.components.RENDER_LOG_KEY
import com.yassernull.robiangameturbo.ui.components.SCENE_KEY
import com.yassernull.robiangameturbo.ui.components.configDropdownRow
import com.yassernull.robiangameturbo.ui.components.crashCaptureSwitch
import com.yassernull.robiangameturbo.ui.components.dpiSlider
import com.yassernull.robiangameturbo.ui.components.gameLogList
import com.yassernull.robiangameturbo.ui.components.gameLogSwitch
import com.yassernull.robiangameturbo.ui.components.gamePartSwitches
import com.yassernull.robiangameturbo.ui.components.hookSwitches
import com.yassernull.robiangameturbo.ui.components.injectionNote
import com.yassernull.robiangameturbo.ui.components.overlayCounterSettings
import com.yassernull.robiangameturbo.ui.components.recorderSettings
import com.yassernull.robiangameturbo.ui.components.recordingSwitches
import com.yassernull.robiangameturbo.ui.components.repathLogButton
import com.yassernull.robiangameturbo.ui.components.resolutionReduced
import com.yassernull.robiangameturbo.ui.components.resolutionSlider
import com.yassernull.robiangameturbo.ui.components.screenFpsSlider
import com.yassernull.robiangameturbo.ui.components.sessionLogs
import com.yassernull.robiangameturbo.ui.components.sessionRecordingSwitch
import com.yassernull.robiangameturbo.ui.components.switchRow
import com.yassernull.robiangameturbo.ui.components.traceRulesField
import com.yassernull.robiangameturbo.ui.components.traceRulesSettings
import com.yassernull.robiangameturbo.ui.components.upscalerSettings

private val GPU_KEYS = setOf(
    "GPU_NAME", "GPU_VENDOR", "GPU_TYPE", "VENDOR_ID", "DEVICE_ID", "OPENGL_ES_VERSION", "VULKAN_VERSION",
    "GLSL_VERSION", "EGL_VERSION", "DRIVER_VERSION", "DRIVER_NAME", "DRIVER_INFO",
)
private val START_KEYS = GPU_KEYS + setOf(
    "SCREEN_RESOLUTION",
    "SCREEN_FPS",
    "SCREEN_DPI",
    Msaa.KEY,
    TextureQuality.LOD_BIAS_KEY,
    TextureQuality.FILTERING_KEY,
    TextureQuality.ANISOTROPY_KEY,
    SCENE_KEY,
    RENDER_LOG_KEY,
    RAM_TOTAL_KEY,
    RAM_FREE_KEY,
)

/** Settings a running game does not pick up. */
internal fun appliesAtStart(key: String): Boolean = key in START_KEYS || key.startsWith("prop>")

@Composable
internal fun screenSection(menu: MenuActions) {
    val values = menu.host.values
    val context = LocalContext.current
    val screen = remember { loadScreenOptions(context) }
    val resolution = stringResource(R.string.resolution_title)
    val dpi = stringResource(R.string.screen_dpi)
    resolutionSlider(
        storedValue = values["SCREEN_RESOLUTION"].orEmpty(),
        nativeWidth = screen.nativeWidth,
        nativeHeight = screen.nativeHeight,
        onCustomClick = { menu.askText(resolution, values["SCREEN_RESOLUTION"].custom()) { menu.save("SCREEN_RESOLUTION", it.ifBlank { "Default" }) } },
    ) { menu.save("SCREEN_RESOLUTION", it) }
    upscalerSettings(
        storedValue = values[Upscaler.KEY].orEmpty(),
        resolutionReduced = resolutionReduced(values["SCREEN_RESOLUTION"].orEmpty(), screen.nativeWidth, screen.nativeHeight),
    ) { menu.save(Upscaler.KEY, it) }
    screenFpsSlider(storedValue = values["SCREEN_FPS"].orEmpty()) { menu.save("SCREEN_FPS", it) }
    dpiSlider(
        storedValue = values["SCREEN_DPI"].orEmpty(),
        onCustomClick = { menu.askText(dpi, values["SCREEN_DPI"].custom()) { menu.save("SCREEN_DPI", it.ifBlank { "Default" }) } },
    ) { menu.save("SCREEN_DPI", it) }
}

/** What shows over the game, like the frame counter. */
@Composable
internal fun hudSection(menu: MenuActions) = overlayCounterSettings(menu.host.values) { menu.save(it) }

/**
 * The screen recorder: its start or stop button while it is on, and its settings. A window of its
 * own cannot open the folder picker: that is in the game's settings.
 */
@Composable
internal fun recorderSection(menu: MenuActions) {
    // A patched game has no screen recording of the app's: only its own frames.
    val screenAvailable = !menu.host.patched
    if (RecorderSettings.enabled(menu.host.values) && (screenAvailable || !RecorderSettings.screenMode(menu.host.values))) {
        val running = RecorderControl.running?.takeIf { it.game == menu.host.game }
        if (running != null || RecorderControl.countdown > 0) stopRecordingButton(menu) else startRecordingButton(menu)
        if (running != null) recordingControls(menu)
    }
    recorderSettings(
        values = menu.host.values,
        onSettingChange = { key, value -> menu.save(key, value) },
        askText = { title, current, onDone -> menu.askText(title, current, onDone) },
        screenAvailable = screenAvailable,
    )
}

@Composable
private fun startRecordingButton(menu: MenuActions) = Button(
    onClick = { menu.host.toggleRecording() },
    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
) {
    Icon(Icons.Default.FiberManualRecord, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
    Text(stringResource(R.string.recorder_start))
}

/** Pause, and the two mutes where that sound is recorded. */
@Composable
private fun recordingControls(menu: MenuActions) {
    val context = LocalContext.current
    val audio = RecorderSettings.audio(menu.host.values[RecorderSettings.AUDIO_KEY])
    Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val paused = RecorderControl.paused
        OutlinedButton(onClick = { RecorderControl.togglePause(context) }, modifier = Modifier.weight(1f)) {
            Icon(if (paused) Icons.Default.PlayArrow else Icons.Default.Pause, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
            Text(stringResource(if (paused) R.string.recorder_resume else R.string.recorder_pause), maxLines = 1)
        }
        if (audio == RecorderSettings.MIC || audio == RecorderSettings.BOTH) {
            val muted = RecorderControl.micMuted
            OutlinedButton(onClick = { RecorderControl.toggleMicMute() }, modifier = Modifier.weight(1f)) {
                Icon(if (muted) Icons.Default.MicOff else Icons.Default.Mic, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                Text(stringResource(if (muted) R.string.recorder_unmute_mic else R.string.recorder_mute_mic), maxLines = 1)
            }
        }
        if (audio == RecorderSettings.INTERNAL || audio == RecorderSettings.BOTH) {
            val muted = RecorderControl.gameMuted
            OutlinedButton(onClick = { RecorderControl.toggleGameMute(context) }, modifier = Modifier.weight(1f)) {
                Icon(if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp, contentDescription = null, modifier = Modifier.padding(end = 6.dp))
                Text(stringResource(if (muted) R.string.recorder_unmute_game else R.string.recorder_mute_game), maxLines = 1)
            }
        }
    }
}

@Composable
private fun stopRecordingButton(menu: MenuActions) = Button(
    onClick = { menu.host.toggleRecording() },
    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError),
) {
    Icon(Icons.Default.Stop, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
    val countdown = RecorderControl.countdown
    Text(
        if (countdown > 0) {
            stringResource(R.string.recorder_starting, countdown)
        } else if (RecorderControl.paused) {
            stringResource(R.string.recorder_stop_paused, DateUtils.formatElapsedTime(RecorderControl.elapsedMs / 1000))
        } else {
            stringResource(R.string.recorder_stop, DateUtils.formatElapsedTime(RecorderControl.elapsedMs / 1000))
        },
    )
}

@Composable
internal fun deviceSection(menu: MenuActions) {
    val host = menu.host
    val values = host.values
    val context = LocalContext.current
    val options = remember { loadGpuConfigOptions(context) }
    val customDevice = stringResource(R.string.set_props)
    val customCpu = stringResource(R.string.custom_cpu_model)
    val cpuFields = listOf(stringResource(R.string.prop_soc_model), stringResource(R.string.prop_soc_manufacturer), stringResource(R.string.cpuinfo_path))
    fun saveDevice(props: Map<String, String>) {
        val old = values.keys.filter { it.startsWith("prop>") && !it.startsWith("prop>ro.soc.") }.associateWith { null }
        menu.save(old + props.mapKeys { "prop>${it.key}" })
    }

    configDropdownRow(
        label = stringResource(R.string.device_module),
        value = selectedDeviceModule(values, options.deviceModules),
        options = listOf("Default", "Custom") + options.deviceModules.map { it.name },
        dividerAfterFirst = true,
        onCustomOptionClick = {
            menu.askTexts(customDevice, customDevicePropKeys, customDevicePropKeys.map { values["prop>$it"].orEmpty() }) { texts ->
                saveDevice(customDevicePropKeys.zip(texts.map(String::trim)).filter { it.second.isNotEmpty() }.toMap())
            }
        },
    ) { name -> saveDevice(options.deviceModules.firstOrNull { it.name == name }?.props.orEmpty()) }
    val soc = values["prop>ro.soc.model"].orEmpty()
    configDropdownRow(
        label = stringResource(R.string.cpu_model),
        value = if (soc.isBlank()) "Default" else options.cpuModels.firstOrNull { it.socModel == soc }?.name ?: soc,
        options = listOf("Default", "Custom") + options.cpuModels.map { it.name },
        dividerAfterFirst = true,
        onCustomOptionClick = {
            menu.askTexts(customCpu, cpuFields, listOf(soc, values["prop>ro.soc.manufacturer"].orEmpty(), host.cpuInfo())) { (model, maker, info) ->
                host.saveCpuModel(model.trim(), maker.trim(), info.trimEnd())
                menu.restart()
            }
        },
    ) { name ->
        val model = options.cpuModels.firstOrNull { it.name == name }
        host.saveCpuModel(model?.socModel, model?.socManufacturer, model?.cpuInfo.orEmpty())
        menu.restart()
    }

    presetRow(menu, R.string.gpu_name, "GPU_NAME", options.gpuNames)
    presetRow(menu, R.string.gpu_vendor, "GPU_VENDOR", options.gpuVendors)
    var advanced by remember { mutableStateOf(false) }
    switchRow(stringResource(R.string.gpu_advanced), advanced) { advanced = it }
    if (advanced) {
        presetRow(menu, R.string.gpu_type, "GPU_TYPE", options.gpuTypes)
        presetRow(menu, R.string.gpu_vendor_id, "VENDOR_ID", emptyList())
        presetRow(menu, R.string.gpu_device_id, "DEVICE_ID", emptyList())
        presetRow(menu, R.string.gpu_opengl_es_version, "OPENGL_ES_VERSION", options.openGlEsVersions)
        presetRow(menu, R.string.gpu_vulkan_version, "VULKAN_VERSION", options.vulkanVersions)
        presetRow(menu, R.string.gpu_glsl_version, "GLSL_VERSION", options.glslVersions)
        presetRow(menu, R.string.gpu_egl_version, "EGL_VERSION", options.eglVersions)
        presetRow(menu, R.string.gpu_driver_version, "DRIVER_VERSION", emptyList())
        presetRow(menu, R.string.gpu_driver_name, "DRIVER_NAME", emptyList())
        presetRow(menu, R.string.gpu_driver_info, "DRIVER_INFO", emptyList())
    }
}

/** A device value: the game's own, one of [presets], or typed. */
@Composable
private fun presetRow(menu: MenuActions, label: Int, key: String, presets: List<String>) {
    val title = stringResource(label)
    val value = menu.host.values[key].orEmpty()
    configDropdownRow(
        label = title,
        value = value,
        options = listOf("Default", "Custom") + presets.filter { it != "Default" && it != "Custom" },
        dividerAfterFirst = true,
        onCustomOptionClick = { menu.askText(title, value.takeUnless { it in presets }.custom()) { menu.save(key, it.ifBlank { "Default" }) } },
        onSelect = { menu.save(key, if (it == "Default" && presets.isEmpty()) "" else it) },
    )
}

/**
 * The hooks, one of which can be turned off at a time to find a fault; then the logs and what finds a
 * fault; then the sessions: a virtual game's, and the logs a game records itself.
 */
@Composable
internal fun logsSection(menu: MenuActions) {
    val files = menu.host.gameFiles
    val virtual = menu.host.game?.takeIf { menu.host.virtualMode }
    if (files != null || virtual != null) {
        heading(R.string.section_hooks)
        injectionNote()
    }
    if (virtual != null) hookSwitches(virtual)
    if (files != null) gamePartSwitches(files)

    heading(R.string.settings_logs_debug)
    recordingSwitches(menu.host.values, onSettingChange = menu::save)
    if (virtual != null) {
        crashCaptureSwitch(virtual)
        val repathLog = stringResource(R.string.settings_repath_log)
        val empty = stringResource(R.string.settings_repath_log_empty)
        repathLogButton(virtual) { log -> menu.ask(MenuDialog(repathLog, R.string.action_close, {}) { DiagnosticText(log.ifBlank { empty }) }) }
        val tracer = stringResource(R.string.settings_tracer)
        traceRulesSettings(virtual) { rules, onDone ->
            val draft = mutableStateOf(rules)
            menu.ask(MenuDialog(tracer, R.string.action_save, { onDone(draft.value) }, typing = true) { traceRulesField(draft.value, isError = false) { draft.value = it } })
        }
    }

    if (files == null && virtual == null) return
    heading(R.string.section_sessions)
    if (virtual != null) {
        sessionRecordingSwitch(virtual)
        sessionLogs(virtual)
    }
    if (files != null) {
        gameLogSwitch(files)
        gameLogList(files)
    }
}

@Composable
internal fun moreSection(menu: MenuActions) {
    val host = menu.host
    val log = stringResource(R.string.virtual_session_log)
    val reset = stringResource(R.string.menu_reset_game)
    if (host.virtualMode) {
        menuButton(log) {
            menu.ask(
                MenuDialog(log, R.string.action_ok, {}) {
                    var text by remember { mutableStateOf("") }
                    LaunchedEffect(Unit) { text = host.sessionLog() }
                    DiagnosticText(text.ifBlank { stringResource(R.string.session_log_empty) })
                },
            )
        }
    }
    menuButton(reset) {
        menu.ask(
            MenuDialog(reset, R.string.action_reset, {
                host.reset()
                menu.restart()
            }) { Text(stringResource(R.string.menu_reset_game_message)) },
        )
    }
}

@Composable
internal fun menuButton(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick, Modifier.fillMaxWidth()) { Text(label) }
}

private fun String?.custom(): String = this?.takeUnless { it == "Default" || it == "Custom" }.orEmpty()

internal fun MenuActions.askText(title: String, value: String, onDone: (String) -> Unit) = askTexts(title, listOf(null), listOf(value)) { onDone(it.first().trim()) }

/** One field for each of [labels]; a text of several lines keeps them. */
private fun MenuActions.askTexts(title: String, labels: List<String?>, values: List<String>, onDone: (List<String>) -> Unit) {
    val drafts = values.map { mutableStateOf(it) }
    ask(
        MenuDialog(title, R.string.action_save, { onDone(drafts.map { it.value }) }, typing = true) {
            Column {
                drafts.forEachIndexed { index, draft ->
                    OutlinedTextField(
                        value = draft.value,
                        onValueChange = { draft.value = it },
                        label = labels[index]?.let { { Text(it) } },
                        singleLine = labels[index] != "/proc/cpuinfo",
                        maxLines = 6,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        },
    )
}
