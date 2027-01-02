// The sections of a game's settings, each in its own composable
package com.yassernull.robiangameturbo.ui.activities.main.sections

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.graphics.Upscaler
import com.yassernull.robiangameturbo.core.managers.CpuTuning
import com.yassernull.robiangameturbo.data.models.CpuModel
import com.yassernull.robiangameturbo.data.models.CpuTuningOptions
import com.yassernull.robiangameturbo.data.models.DeviceModule
import com.yassernull.robiangameturbo.data.models.GpuConfigOptions
import com.yassernull.robiangameturbo.data.models.ScreenOptions
import com.yassernull.robiangameturbo.data.models.selectedDeviceModule
import com.yassernull.robiangameturbo.ui.components.DiagnosticText
import com.yassernull.robiangameturbo.ui.components.appDialog
import com.yassernull.robiangameturbo.ui.components.configDropdownRow
import com.yassernull.robiangameturbo.ui.components.crashCaptureSwitch
import com.yassernull.robiangameturbo.ui.components.dpiSlider
import com.yassernull.robiangameturbo.ui.components.frameBlendingSettings
import com.yassernull.robiangameturbo.ui.components.frameGenerationSettings
import com.yassernull.robiangameturbo.ui.components.gameFpsSlider
import com.yassernull.robiangameturbo.ui.components.hookSwitches
import com.yassernull.robiangameturbo.ui.components.injectionNote
import com.yassernull.robiangameturbo.ui.components.lowLatencySwitch
import com.yassernull.robiangameturbo.ui.components.motionBlurSettings
import com.yassernull.robiangameturbo.ui.components.overlayCounterSettings
import com.yassernull.robiangameturbo.ui.components.recordingSwitches
import com.yassernull.robiangameturbo.ui.components.repathLogButton
import com.yassernull.robiangameturbo.ui.components.resolutionReduced
import com.yassernull.robiangameturbo.ui.components.resolutionSlider
import com.yassernull.robiangameturbo.ui.components.screenFpsSlider
import com.yassernull.robiangameturbo.ui.components.sessionRecordingSwitch
import com.yassernull.robiangameturbo.ui.components.shaderLogButton
import com.yassernull.robiangameturbo.ui.components.switchRow
import com.yassernull.robiangameturbo.ui.components.textureQualitySettings
import com.yassernull.robiangameturbo.ui.components.touchSensitivitySettings
import com.yassernull.robiangameturbo.ui.components.traceRulesSettings
import com.yassernull.robiangameturbo.ui.components.upscalerSettings

/**
 * The phone and its CPU model. [onCpuModelChange] gets null for Default.
 * [onCustomCpuClick] gets the stored SoC model and the bundled model that has it, if any.
 */
@Composable
internal fun deviceSettings(
    values: Map<String, String>,
    modules: List<DeviceModule>,
    cpuModels: List<CpuModel>,
    onCustomClick: () -> Unit,
    onModuleChange: (Map<String, String>) -> Unit,
    onCustomCpuClick: (storedSocModel: String, knownModel: CpuModel?) -> Unit,
    onCpuModelChange: (CpuModel?) -> Unit,
) {
    configDropdownRow(
        label = stringResource(R.string.device_module),
        value = selectedDeviceModule(values, modules),
        options = listOf("Default", "Custom") + modules.map { it.name },
        dividerAfterFirst = true,
        onCustomOptionClick = onCustomClick,
        onSelect = { moduleName ->
            if (moduleName == "Default") {
                onModuleChange(emptyMap())
            } else {
                modules.firstOrNull { it.name == moduleName }?.let { onModuleChange(it.props) }
            }
        },
    )
    val storedSocModel = values["prop>ro.soc.model"].orEmpty()
    val selectedCpuModel = when {
        storedSocModel.isBlank() -> "Default"
        cpuModels.any { it.socModel == storedSocModel } -> cpuModels.first { it.socModel == storedSocModel }.name
        else -> "Custom"
    }
    configDropdownRow(
        label = stringResource(R.string.cpu_model),
        value = selectedCpuModel,
        options = listOf("Default", "Custom") + cpuModels.map { it.name },
        dividerAfterFirst = true,
        onCustomOptionClick = { onCustomCpuClick(storedSocModel, cpuModels.firstOrNull { it.socModel == storedSocModel }) },
        onSelect = { modelName ->
            if (modelName == "Default") {
                onCpuModelChange(null)
            } else {
                cpuModels.firstOrNull { it.name == modelName }?.let { onCpuModelChange(it) }
            }
        },
    )
}

/** Performance mode, governor and frequencies; they need root. */
@Composable
internal fun cpuSettings(
    values: Map<String, String>,
    tuning: CpuTuningOptions,
    rooted: Boolean,
    onSettingChange: (String, String) -> Unit,
) {
    switchRow(
        title = stringResource(R.string.menu_performance_mode),
        checked = values[CpuTuning.PERFORMANCE_KEY].toBoolean() && rooted,
        enabled = rooted,
        icon = Icons.Default.Memory,
    ) { onSettingChange(CpuTuning.PERFORMANCE_KEY, it.toString()) }
    for ((label, key, choices) in listOf(
        Triple(R.string.cpu_governor, CpuTuning.GOVERNOR_KEY, tuning.governors),
        Triple(R.string.cpu_min_frequency, CpuTuning.MIN_KEY, tuning.frequencies),
        Triple(R.string.cpu_max_frequency, CpuTuning.MAX_KEY, tuning.frequencies),
    )) {
        configDropdownRow(
            label = stringResource(label),
            value = values[key].orEmpty().ifBlank { "Default" },
            options = listOf("Default") + choices,
            enabled = rooted,
            dividerAfterFirst = true,
            onSelect = { onSettingChange(key, it) },
        )
    }
}

@Composable
internal fun gpuSettings(
    values: Map<String, String>,
    options: GpuConfigOptions,
    gpuName: String,
    advanced: Boolean,
    onAdvancedChange: (Boolean) -> Unit,
    onCustomNameClick: () -> Unit,
    onNameChange: (String) -> Unit,
    onCustomVendorClick: () -> Unit,
    onSettingChange: (String, String) -> Unit,
) {
    configDropdownRow(
        label = stringResource(R.string.gpu_name),
        value = gpuName,
        options = listOf("Default", "Custom") + options.gpuNames,
        onCustomOptionClick = onCustomNameClick,
        dividerAfterFirst = true,
        onSelect = onNameChange,
    )
    configDropdownRow(
        label = stringResource(R.string.gpu_vendor),
        value = values["GPU_VENDOR"].orEmpty(),
        options = options.gpuVendors,
        dividerAfterFirst = true,
        onCustomOptionClick = onCustomVendorClick,
        onSelect = { onSettingChange("GPU_VENDOR", it) },
    )
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.gpu_advanced), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        Switch(checked = advanced, onCheckedChange = onAdvancedChange)
    }
    AnimatedVisibility(
        visible = advanced,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        Column {
            configDropdownRow(stringResource(R.string.gpu_type), values["GPU_TYPE"].orEmpty(), options.gpuTypes, dividerAfterFirst = true) { onSettingChange("GPU_TYPE", it) }
            configTextRow(stringResource(R.string.gpu_vendor_id), values["VENDOR_ID"].orEmpty(), "") { onSettingChange("VENDOR_ID", it) }
            configTextRow(stringResource(R.string.gpu_device_id), values["DEVICE_ID"].orEmpty(), "") { onSettingChange("DEVICE_ID", it) }
            configDropdownRow(stringResource(R.string.gpu_opengl_es_version), values["OPENGL_ES_VERSION"].orEmpty(), options.openGlEsVersions, dividerAfterFirst = true) { onSettingChange("OPENGL_ES_VERSION", it) }
            configDropdownRow(stringResource(R.string.gpu_vulkan_version), values["VULKAN_VERSION"].orEmpty(), options.vulkanVersions, dividerAfterFirst = true) { onSettingChange("VULKAN_VERSION", it) }
            configDropdownRow(stringResource(R.string.gpu_glsl_version), values["GLSL_VERSION"].orEmpty(), options.glslVersions, dividerAfterFirst = true) { onSettingChange("GLSL_VERSION", it) }
            configDropdownRow(stringResource(R.string.gpu_egl_version), values["EGL_VERSION"].orEmpty(), options.eglVersions, dividerAfterFirst = true) { onSettingChange("EGL_VERSION", it) }
            configTextRow(stringResource(R.string.gpu_driver_version), values["DRIVER_VERSION"].orEmpty(), "") { onSettingChange("DRIVER_VERSION", it) }
            configTextRow(stringResource(R.string.gpu_driver_name), values["DRIVER_NAME"].orEmpty(), "") { onSettingChange("DRIVER_NAME", it) }
            configTextRow(stringResource(R.string.gpu_driver_info), values["DRIVER_INFO"].orEmpty(), "") { onSettingChange("DRIVER_INFO", it) }
        }
    }
}

@Composable
internal fun framesSettings(values: Map<String, String>, enabled: Boolean, onSettingChange: (String, String) -> Unit) {
    gameFpsSlider(
        storedValue = values["GAME_FPS"].orEmpty(),
        enabled = enabled,
    ) { onSettingChange("GAME_FPS", it) }
    frameGenerationSettings(
        values = values,
        enabled = enabled,
        onSettingChange = onSettingChange,
    )
    lowLatencySwitch(
        values = values,
        enabled = enabled,
        onSettingChange = onSettingChange,
    )
    frameBlendingSettings(
        values = values,
        enabled = enabled,
        onSettingChange = onSettingChange,
    )
}

@Composable
internal fun graphicsSettings(values: Map<String, String>, enabled: Boolean, onSettingChange: (String, String) -> Unit) {
    textureQualitySettings(
        values = values,
        enabled = enabled,
        onSettingChange = onSettingChange,
    )
    motionBlurSettings(
        values = values,
        enabled = enabled,
        onSettingChange = onSettingChange,
    )
}

/** [onCustomField] gets the setting to type in and the text it starts with. */
@Composable
internal fun screenSettings(
    values: Map<String, String>,
    screen: ScreenOptions,
    enabled: Boolean,
    onCustomField: (field: String, draft: String) -> Unit,
    onSettingChange: (String, String) -> Unit,
) {
    resolutionSlider(
        storedValue = values["SCREEN_RESOLUTION"].orEmpty(),
        nativeWidth = screen.nativeWidth,
        nativeHeight = screen.nativeHeight,
        onCustomClick = {
            onCustomField("SCREEN_RESOLUTION", values["SCREEN_RESOLUTION"].orEmpty().takeUnless { it == "Default" || it == "Custom" }.orEmpty())
        },
    ) { onSettingChange("SCREEN_RESOLUTION", it) }
    upscalerSettings(
        storedValue = values[Upscaler.KEY].orEmpty(),
        resolutionReduced = resolutionReduced(values["SCREEN_RESOLUTION"].orEmpty(), screen.nativeWidth, screen.nativeHeight),
        enabled = enabled,
    ) { onSettingChange(Upscaler.KEY, it) }
    screenFpsSlider(
        storedValue = values["SCREEN_FPS"].orEmpty(),
    ) { onSettingChange("SCREEN_FPS", it) }
    dpiSlider(
        storedValue = values["SCREEN_DPI"].orEmpty(),
        onCustomClick = { onCustomField("SCREEN_DPI", values["SCREEN_DPI"].orEmpty().takeUnless { it == "Default" }.orEmpty()) },
    ) { onSettingChange("SCREEN_DPI", it) }
}

/** What shows over the game, like the frame counter. */
@Composable
internal fun hudSettings(values: Map<String, String>, enabled: Boolean, onSettingChange: (String, String) -> Unit) {
    overlayCounterSettings(values, enabled = enabled) { changes -> changes.forEach { (key, value) -> onSettingChange(key, value) } }
}

@Composable
internal fun touchSettings(values: Map<String, String>, enabled: Boolean, onSettingChange: (String, String) -> Unit) {
    touchSensitivitySettings(
        values = values,
        enabled = enabled,
        onSettingChange = onSettingChange,
    )
}

/** [game]'s hooks, then its logs and what finds a fault, then its sessions, as in the in-game menu; empty for no game. */
@Composable
internal fun logsSettings(values: Map<String, String>, game: String, enabled: Boolean, onSettingChange: (String, String) -> Unit) {
    var pathLog by remember { mutableStateOf<String?>(null) }
    heading(R.string.section_hooks)
    injectionNote()
    hookSwitches(game)
    heading(R.string.settings_logs_debug)
    recordingSwitches(values, enabled, onSettingChange)
    shaderLogButton(game)
    crashCaptureSwitch(game)
    repathLogButton(game) { pathLog = it }
    traceRulesSettings(game)
    heading(R.string.section_sessions)
    sessionRecordingSwitch(game)
    pathLog?.let { log ->
        appDialog(
            onDismissRequest = { pathLog = null },
            title = { Text(stringResource(R.string.settings_repath_log)) },
            text = { DiagnosticText(log.ifBlank { stringResource(R.string.settings_repath_log_empty) }) },
            confirmButton = { TextButton(onClick = { pathLog = null }) { Text(stringResource(R.string.action_close)) } },
        )
    }
}

@Composable
private fun heading(title: Int) = Text(
    stringResource(title),
    style = MaterialTheme.typography.titleMedium,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(vertical = 8.dp),
)

@Composable
private fun configTextRow(
    label: String,
    value: String,
    defaultValue: String,
    isUint32: Boolean = false,
    onValueChange: (String) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = value,
            onValueChange = { newValue ->
                if (!isUint32 || newValue.isEmpty() || (newValue.all(Char::isDigit) && newValue.toULongOrNull()?.let { it <= 4_294_967_295uL } == true)) {
                    onValueChange(newValue)
                }
            },
            label = { Text(label) },
            keyboardOptions = KeyboardOptions(keyboardType = if (isUint32) KeyboardType.Number else KeyboardType.Text),
            singleLine = true,
            modifier = Modifier.weight(1f),
        )
        IconButton(onClick = { onValueChange(defaultValue) }) {
            Icon(Icons.Default.Refresh, contentDescription = stringResource(R.string.reset_value, label))
        }
    }
}
