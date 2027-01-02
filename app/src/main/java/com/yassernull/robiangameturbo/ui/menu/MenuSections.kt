// The settings of each section of the in-game menu
package com.yassernull.robiangameturbo.ui.menu

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.graphics.Msaa
import com.yassernull.robiangameturbo.core.graphics.TextureQuality
import com.yassernull.robiangameturbo.core.graphics.Upscaler
import com.yassernull.robiangameturbo.core.shaders.ShaderSettings
import com.yassernull.robiangameturbo.data.models.customDevicePropKeys
import com.yassernull.robiangameturbo.data.models.loadGpuConfigOptions
import com.yassernull.robiangameturbo.data.models.loadScreenOptions
import com.yassernull.robiangameturbo.data.models.selectedDeviceModule
import com.yassernull.robiangameturbo.ui.components.DiagnosticText
import com.yassernull.robiangameturbo.ui.components.RAM_FREE_KEY
import com.yassernull.robiangameturbo.ui.components.RAM_TOTAL_KEY
import com.yassernull.robiangameturbo.ui.components.RENDER_LOG_KEY
import com.yassernull.robiangameturbo.ui.components.SCENE_KEY
import com.yassernull.robiangameturbo.ui.components.ShaderModsHost
import com.yassernull.robiangameturbo.ui.components.configDropdownRow
import com.yassernull.robiangameturbo.ui.components.crashCaptureSwitch
import com.yassernull.robiangameturbo.ui.components.dpiSlider
import com.yassernull.robiangameturbo.ui.components.gameLogList
import com.yassernull.robiangameturbo.ui.components.gameLogSwitch
import com.yassernull.robiangameturbo.ui.components.gamePartSwitches
import com.yassernull.robiangameturbo.ui.components.hookSwitches
import com.yassernull.robiangameturbo.ui.components.injectionNote
import com.yassernull.robiangameturbo.ui.components.overlayCounterSettings
import com.yassernull.robiangameturbo.ui.components.recordingSwitches
import com.yassernull.robiangameturbo.ui.components.repathLogButton
import com.yassernull.robiangameturbo.ui.components.resolutionReduced
import com.yassernull.robiangameturbo.ui.components.resolutionSlider
import com.yassernull.robiangameturbo.ui.components.screenFpsSlider
import com.yassernull.robiangameturbo.ui.components.sessionLogs
import com.yassernull.robiangameturbo.ui.components.sessionRecordingSwitch
import com.yassernull.robiangameturbo.ui.components.shaderLogButton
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
    ShaderSettings.CAPTURE_KEY,
    ShaderSettings.LOG_KEY,
    ShaderSettings.MODS_KEY,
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
    // On a separate screen the density follows the resolution, so the game's interface keeps its size.
    needsGameCode(menu.host.displayMode, menu.host.overGame) {
        dpiSlider(
            storedValue = values["SCREEN_DPI"].orEmpty(),
            onCustomClick = { menu.askText(dpi, values["SCREEN_DPI"].custom()) { menu.save("SCREEN_DPI", it.ifBlank { "Default" }) } },
        ) { menu.save("SCREEN_DPI", it) }
    }
}

/** The Shaders section over the game: its dialogs are the menu's, and the menu closes for a file or a page. */
internal class MenuShaderHost(private val menu: MenuActions) : ShaderModsHost {
    override val game get() = menu.host.game
    override val values get() = menu.host.values

    override fun save(changes: Map<String, String?>, atStart: Boolean) {
        menu.host.save(changes)
        if (atStart) menu.restart()
    }

    override fun pickFile(picker: Intent, done: (Uri?) -> Unit) = menu.host.pickFile(picker, done)
    override fun ask(title: String, confirm: Int, onConfirm: () -> Unit, typing: Boolean, content: @Composable () -> Unit) = menu.ask(MenuDialog(title, confirm, onConfirm, typing = typing, content = content))
    override fun openPage(page: Uri) = menu.host.openPage(page)
}

/** What shows over the game, like the frame counter. */
@Composable
internal fun hudSection(menu: MenuActions) = overlayCounterSettings(menu.host.values) { menu.save(it) }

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
    menu.host.game?.let { shaderLogButton(it) }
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
