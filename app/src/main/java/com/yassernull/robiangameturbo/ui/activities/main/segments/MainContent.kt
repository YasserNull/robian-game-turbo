// The home screen and the settings of the game chosen on it
package com.yassernull.robiangameturbo.ui.activities.main.segments

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.display.GameDisplay
import com.yassernull.robiangameturbo.core.managers.CpuTuning
import com.yassernull.robiangameturbo.core.managers.RootLaunch
import com.yassernull.robiangameturbo.core.managers.RootModule
import com.yassernull.robiangameturbo.core.preferences.SelectedGames
import com.yassernull.robiangameturbo.core.preferences.readAppConfig
import com.yassernull.robiangameturbo.core.preferences.readCpuInfo
import com.yassernull.robiangameturbo.core.preferences.readDeviceModuleProps
import com.yassernull.robiangameturbo.core.preferences.writeAppConfig
import com.yassernull.robiangameturbo.core.preferences.writeCpuModelConfig
import com.yassernull.robiangameturbo.core.preferences.writeDeviceModuleConfig
import com.yassernull.robiangameturbo.core.recorder.RecorderConfig
import com.yassernull.robiangameturbo.core.recorder.RecorderControl
import com.yassernull.robiangameturbo.core.virtual.VirtualAppLauncher
import com.yassernull.robiangameturbo.core.virtual.VirtualApps
import com.yassernull.robiangameturbo.data.models.LaunchMode
import com.yassernull.robiangameturbo.data.models.customDevicePropKeys
import com.yassernull.robiangameturbo.data.models.loadCpuTuningOptions
import com.yassernull.robiangameturbo.data.models.loadGpuConfigOptions
import com.yassernull.robiangameturbo.data.models.loadScreenOptions
import com.yassernull.robiangameturbo.services.OverGameService
import com.yassernull.robiangameturbo.services.overlay.applying
import com.yassernull.robiangameturbo.services.showFloatingControlsFor
import com.yassernull.robiangameturbo.ui.activities.displayGame.DisplayGameActivity
import com.yassernull.robiangameturbo.ui.activities.frameGenTest.FrameGenTestActivity
import com.yassernull.robiangameturbo.ui.activities.main.sections.cpuSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.deviceSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.framesSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.gpuSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.graphicsSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.hudSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.lockedSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.logsSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.screenSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.shaderSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.touchSettings
import com.yassernull.robiangameturbo.ui.activities.patchGame.PatchGameActivity
import com.yassernull.robiangameturbo.ui.activities.recordings.RecordingsActivity
import com.yassernull.robiangameturbo.ui.activities.settings.askNotifications
import com.yassernull.robiangameturbo.ui.components.filterProfilesSettings
import com.yassernull.robiangameturbo.ui.components.ramSettings
import com.yassernull.robiangameturbo.ui.components.rememberProfileVersion
import com.yassernull.robiangameturbo.ui.components.sessionLogs
import com.yassernull.robiangameturbo.ui.dialogs.appIcon
import com.yassernull.robiangameturbo.ui.dialogs.appPicker
import com.yassernull.robiangameturbo.ui.dialogs.rememberInstalledApps
import com.yassernull.robiangameturbo.ui.dialogs.removeGamesDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// How long one screen takes to fade into another; res/anim/page_fade_* match it.
private const val PAGE_FADE_MS = 220

// After a separate screen closes: Android moves the game back to the phone's screen.
private const val GAME_BACK_MS = 500L

@Composable
internal fun mainContent(
    onSettings: () -> Unit,
    onLaunchVirtualApp: (String, () -> Unit, (String) -> Unit) -> Unit,
    onExit: () -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE) }
    var selected by remember { mutableStateOf(SelectedGames.read(context, prefs)) }
    var activePackage by remember {
        val saved = prefs.getString("active_package", null)
        mutableStateOf(saved?.takeIf { it in selected } ?: selected.sorted().firstOrNull())
    }
    val scope = rememberCoroutineScope()
    var showPicker by remember { mutableStateOf(false) }
    var virtualAppStarting by remember { mutableStateOf(false) }
    var virtualAppError by remember { mutableStateOf<String?>(null) }
    // Without it a game opens only in the virtual environment.
    val modulePresent = remember { RootModule.isPresent(context) }
    var pending by remember { mutableStateOf(emptySet<String>()) }
    var appSearch by remember { mutableStateOf("") }
    // System apps stay out of the app picker unless turned on in its menu.
    var showSystemApps by remember { mutableStateOf(false) }
    // Raised to load the app list again after Select APK or Save changed the virtual environment.
    var appsVersion by remember { mutableIntStateOf(0) }
    val installedApps = rememberInstalledApps(appsVersion)
    // Games added with Select APK since the app picker opened: dropped again if not saved ticked.
    var addedApks by remember { mutableStateOf(emptySet<String>()) }
    var apkAdding by remember { mutableStateOf(false) }
    var apkError by remember { mutableStateOf<String?>(null) }
    // Takes games out of the virtual environment, then lists the apps again.
    fun removeFromVirtual(packages: Set<String>) {
        if (packages.isEmpty()) return
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { VirtualApps.remove(packages) } }
            result.exceptionOrNull()?.let { virtualAppError = it.message ?: it.javaClass.simpleName }
            appsVersion++
        }
    }
    // Unticked games with a virtual install, waiting for the removal to be confirmed.
    var confirmRemoval by remember { mutableStateOf<Set<String>?>(null) }
    // Saves the ticked games; an unticked game leaves the virtual environment, its data with it.
    fun saveSelection() {
        val unticked = (selected - pending) + (addedApks - pending)
        selected = pending
        if (activePackage !in pending) activePackage = pending.sorted().firstOrNull()
        SelectedGames.write(prefs, selected, activePackage)
        removeFromVirtual(unticked)
    }
    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        apkAdding = true
        apkError = null
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { VirtualApps.addApk(context, uri) } }
            apkAdding = false
            result
                .onSuccess { packageName ->
                    // The picker was closed while it installed: nothing ticked it.
                    if (!showPicker) return@onSuccess removeFromVirtual(setOf(packageName))
                    addedApks = addedApks + packageName
                    pending = pending + packageName
                    appsVersion++
                }
                .onFailure { apkError = it.message ?: it.javaClass.simpleName }
        }
    }
    // The recording's controls and its saving show in notifications.
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val apps = installedApps.orEmpty()
    val gpuConfigOptions = remember { loadGpuConfigOptions(context) }
    val activeApp = apps.firstOrNull { it.packageName == activePackage && it.packageName in selected }
    // The floating menu over the game writes the same file: what it changes shows here at once.
    val profileVersion = rememberProfileVersion(activePackage)
    var gpuName by remember(activePackage, profileVersion) {
        mutableStateOf(
            activePackage?.let { packageName ->
                readAppConfig(context, packageName).getProperty("GPU_NAME", "Default").let { value ->
                    if (value.equals("default", true)) "Default" else value
                }
            } ?: prefs.getString("virtual_gpu_name", "Default") ?: "Default",
        )
    }
    var settingValues by remember(activePackage, profileVersion) {
        mutableStateOf<Map<String, String>>(
            activePackage?.let { packageName ->
                val properties = readAppConfig(context, packageName)
                properties.stringPropertyNames().associateWith { properties.getProperty(it) }
            } ?: emptyMap(),
        )
    }
    fun saveSetting(key: String, value: String) {
        settingValues = settingValues + (key to value)
        if (key == "GPU_NAME") {
            prefs.edit().putString("virtual_gpu_name", value).apply()
        }
        activePackage?.let { writeAppConfig(context, it, mapOf(key to value)) }
    }

    // Several settings at once, as the filter profiles change them; null removes one.
    fun saveSettings(changes: Map<String, String?>) {
        settingValues = settingValues applying changes
        activePackage?.let { writeAppConfig(context, it, changes) }
    }
    fun saveDeviceModule(props: Map<String, String>) {
        settingValues = settingValues.filterKeys { !it.startsWith("prop>") || it == "prop>ro.soc.model" || it == "prop>ro.soc.manufacturer" }.filterKeys { it != "DEVICE_MODULE" } + props.mapKeys { "prop>${it.key}" }
        activePackage?.let { writeDeviceModuleConfig(context, it, props) }
    }
    fun saveCpuModel(socModel: String?, socManufacturer: String?, cpuInfo: String) {
        settingValues = if (socModel.isNullOrBlank()) {
            settingValues - "prop>ro.soc.model" - "prop>ro.soc.manufacturer"
        } else {
            settingValues + ("prop>ro.soc.model" to socModel) + ("prop>ro.soc.manufacturer" to socManufacturer.orEmpty())
        }
        activePackage?.let { writeCpuModelConfig(context, it, socModel, socManufacturer, cpuInfo) }
    }

    /**
     * Starts the game in the virtual environment, as itself (root module), on a separate screen
     * (Shizuku), or as itself with frame generation over it.
     */
    fun launchGame(packageName: String, mode: LaunchMode) {
        virtualAppError = null
        // The engine reads the recorder's settings from the game's profile when the game starts.
        runCatching { RecorderConfig.sync(context, packageName) }
        if (mode == LaunchMode.DISPLAY) {
            // The installed game on a screen of its own; the app shows it, through frame generation.
            runCatching { context.startActivity(DisplayGameActivity.intent(context, packageName)) }
                .onFailure { virtualAppError = it.message ?: it.javaClass.simpleName }
            return
        }
        if (mode == LaunchMode.OVERLAY) {
            // The installed game itself, with Shizuku's copy of the screen and its layer over it.
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (intent == null) {
                virtualAppError = context.getString(R.string.home_cannot_launch)
                return
            }
            // The anchor window and the floating menu are windows over other apps. Without the
            // permission, open that setting first; Play opens the game once it is allowed.
            if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(context)) {
                Toast.makeText(context, R.string.over_game_needs_overlay, Toast.LENGTH_LONG).show()
                runCatching {
                    context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                }
                return
            }
            fun open() = runCatching {
                context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                OverGameService.start(context, packageName)
            }.onFailure { virtualAppError = it.message ?: it.javaClass.simpleName }
            // A separate screen still open, even in the background, holds the game there and its
            // touches go to it: it closes first, and the game comes back to the phone's screen.
            if (DisplayGameActivity.closeOpen() || GameDisplay.current() != null) {
                virtualAppStarting = true
                scope.launch {
                    withContext(Dispatchers.IO) {
                        DisplayGameActivity.awaitClosed()
                        delay(GAME_BACK_MS)
                    }
                    virtualAppStarting = false
                    open()
                }
            } else {
                open()
            }
            return
        }
        if (mode == LaunchMode.ROOT) {
            // The installed game itself; the root module applies its profile when it starts.
            val intent = context.packageManager.getLaunchIntentForPackage(packageName)
            if (intent == null) {
                virtualAppError = context.getString(R.string.home_cannot_launch)
                return
            }
            // The floating icon needs the permission to draw over other apps. Without
            // it, open that setting first; Play opens the game once it is allowed.
            if (Build.VERSION.SDK_INT >= 23 && !android.provider.Settings.canDrawOverlays(context)) {
                runCatching {
                    context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}")))
                }
                return
            }
            virtualAppStarting = true
            scope.launch {
                withContext(Dispatchers.IO) { runCatching { RootLaunch.prepare(context, packageName) } }
                virtualAppStarting = false
                runCatching { context.startActivity(intent) }
                    .onSuccess { showFloatingControlsFor(context, packageName) }
                    .onFailure { virtualAppError = it.message ?: it.javaClass.simpleName }
            }
            return
        }
        virtualAppStarting = true
        onLaunchVirtualApp(packageName, {
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { VirtualAppLauncher.launch(packageName) }
                }
                virtualAppStarting = false
                virtualAppError = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
            }
        }, { message ->
            virtualAppStarting = false
            virtualAppError = message
        })
    }
    var showCustomDialog by remember { mutableStateOf(false) }
    var previousGpuName by remember { mutableStateOf("Default") }
    var customGpuName by remember(activePackage) { mutableStateOf("") }
    var advancedGpuSettings by remember(activePackage) { mutableStateOf(false) }
    var showCustomVendorDialog by remember { mutableStateOf(false) }
    var customVendorDraft by remember(activePackage) { mutableStateOf("") }
    var showCustomDeviceDialog by remember { mutableStateOf(false) }
    var customDeviceValues by remember(activePackage) { mutableStateOf(emptyMap<String, String>()) }
    var showCustomCpuDialog by remember { mutableStateOf(false) }
    var customCpuModel by remember(activePackage) { mutableStateOf("") }
    var customCpuManufacturer by remember(activePackage) { mutableStateOf("") }
    var customCpuInfo by remember(activePackage) { mutableStateOf("") }
    var showGameSettings by rememberSaveable { mutableStateOf(false) }
    var settingsSection by rememberSaveable { mutableStateOf(GameSettingsSection.DEVICE) }
    val cpuTuningOptions = remember { loadCpuTuningOptions() }
    val rooted by produceState(false, showGameSettings) { if (showGameSettings) value = withContext(Dispatchers.IO) { CpuTuning.hasRoot() } }
    val screenOptions = remember { loadScreenOptions(context) }
    var screenCustomField by remember { mutableStateOf<String?>(null) }
    var screenCustomDraft by remember { mutableStateOf("") }
    // A filter profile being renamed: the dialog's title, the name typed so far, and what takes the new name.
    var renameTitle by remember { mutableStateOf("") }
    var renameDraft by remember { mutableStateOf("") }
    var onRenamed by remember { mutableStateOf<((String) -> Unit)?>(null) }

    val homeGames = remember(selected, apps) {
        apps.filter { it.packageName in selected }
            .map { HomeGame(it.packageName, it.label, it.icon.toBitmap(192, 192).asImageBitmap(), it.onPhone) }
    }
    // Game settings opened with no game selected: every game setting is shown locked.
    var settingsWithoutGame by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = showGameSettings) { showGameSettings = false }

    // On a cold start the list loads behind the splash screen; until then there is nothing to show.
    if (installedApps == null) return
    // The home screen and the game settings fade into each other.
    AnimatedContent(
        targetState = showGameSettings,
        transitionSpec = { fadeIn(tween(PAGE_FADE_MS)) togetherWith fadeOut(tween(PAGE_FADE_MS)) },
        label = "homeOrSettings",
    ) { settings ->
        if (!settings) {
            gameHome(
                games = homeGames,
                activePackage = activePackage,
                starting = virtualAppStarting,
                error = virtualAppError,
                onActiveChange = { packageName ->
                    if (packageName != activePackage) {
                        activePackage = packageName
                        virtualAppError = null
                        prefs.edit().putString("active_package", packageName).apply()
                    }
                },
                modulePresent = modulePresent,
                autoStart = { readAppConfig(context, it).getProperty(RootLaunch.AUTO_START_KEY).toBoolean() },
                onAutoStart = { game, on ->
                    writeAppConfig(context, game, mapOf(RootLaunch.AUTO_START_KEY to on.toString()))
                },
                onPlay = ::launchGame,
                onGameSettings = { packageName ->
                    if (packageName != null) {
                        activePackage = packageName
                        prefs.edit().putString("active_package", packageName).apply()
                    }
                    settingsWithoutGame = packageName == null
                    showGameSettings = true
                },
                onAddGames = {
                    pending = selected
                    appSearch = ""
                    addedApks = emptySet()
                    apkError = null
                    showPicker = true
                },
                onExit = onExit,
                onTestScreen = { context.startActivity(Intent(context, FrameGenTestActivity::class.java)) },
                // The library that signs games needs Android 8.
                onPatchGame = if (Build.VERSION.SDK_INT >= 26) ({ context.startActivity(Intent(context, PatchGameActivity::class.java)) }) else null,
                onAppSettings = onSettings,
                onRecord = {
                    if (!RecorderControl.busy) askNotifications(context) { notificationPermission.launch(it) }
                    RecorderControl.toggle(context)
                },
                onRecordings = { context.startActivity(Intent(context, RecordingsActivity::class.java)) },
            )
        } else {
            // Without a selected game the game settings are shown grayed and cannot be
            // changed; the links under More stay available.
            val settingsLocked = settingsWithoutGame || activeApp == null
            val shownApp = activeApp.takeUnless { settingsLocked }
            gameSettingsLayout(
                name = shownApp?.label ?: stringResource(R.string.app_name),
                packageName = shownApp?.packageName,
                icon = shownApp?.let { app -> { appIcon(app, 36.dp) } },
                section = settingsSection,
                onSection = { settingsSection = it },
                onBack = { showGameSettings = false },
            ) {
                lockedSettings(locked = settingsLocked) {
                    when (settingsSection) {
                        GameSettingsSection.DEVICE -> {
                            deviceSettings(
                                values = settingValues,
                                modules = gpuConfigOptions.deviceModules,
                                cpuModels = gpuConfigOptions.cpuModels,
                                onCustomClick = {
                                    val currentProps = activeApp?.let { readDeviceModuleProps(context, it.packageName) }.orEmpty()
                                    customDeviceValues = customDevicePropKeys.associateWith { currentProps[it].orEmpty() }
                                    showCustomDeviceDialog = true
                                },
                                onModuleChange = { saveDeviceModule(it) },
                                onCustomCpuClick = { storedSocModel, knownModel ->
                                    customCpuModel = storedSocModel.takeUnless { it.isBlank() || knownModel != null }.orEmpty()
                                    customCpuManufacturer = settingValues["prop>ro.soc.manufacturer"].orEmpty().ifBlank { knownModel?.socManufacturer.orEmpty() }
                                    customCpuInfo = activeApp?.let { readCpuInfo(context, it.packageName) }.orEmpty()
                                    showCustomCpuDialog = true
                                },
                                onCpuModelChange = { model ->
                                    if (model == null) saveCpuModel(null, null, "") else saveCpuModel(model.socModel, model.socManufacturer, model.cpuInfo)
                                },
                            )
                            gpuSettings(
                                values = settingValues,
                                options = gpuConfigOptions,
                                gpuName = gpuName,
                                advanced = advancedGpuSettings,
                                onAdvancedChange = { advancedGpuSettings = it },
                                onCustomNameClick = {
                                    previousGpuName = gpuName
                                    customGpuName = if (isCustomGpuValue(gpuName, gpuConfigOptions.gpuNames)) gpuName else ""
                                    showCustomDialog = true
                                },
                                onNameChange = { selectedGpu ->
                                    gpuName = selectedGpu
                                    saveSetting("GPU_NAME", selectedGpu)
                                },
                                onCustomVendorClick = {
                                    val currentVendor = settingValues["GPU_VENDOR"].orEmpty()
                                    customVendorDraft = currentVendor.takeUnless { it in gpuConfigOptions.gpuVendors }.orEmpty()
                                    showCustomVendorDialog = true
                                },
                                onSettingChange = { key, value -> saveSetting(key, value) },
                            )
                        }

                        GameSettingsSection.CPU -> cpuSettings(
                            values = settingValues,
                            tuning = cpuTuningOptions,
                            rooted = rooted,
                            onSettingChange = { key, value -> saveSetting(key, value) },
                        )

                        GameSettingsSection.RAM -> ramSettings(settingValues, enabled = activeApp != null) { key, value -> saveSetting(key, value) }

                        GameSettingsSection.FRAMES -> framesSettings(settingValues, enabled = activeApp != null) { key, value -> saveSetting(key, value) }

                        GameSettingsSection.GRAPHICS -> graphicsSettings(settingValues, enabled = activeApp != null) { key, value -> saveSetting(key, value) }

                        // The same section and settings as Filters in the in-game menu.
                        GameSettingsSection.FILTERS -> filterProfilesSettings(settingValues, ::saveSettings) { title, current, onDone ->
                            renameTitle = title
                            renameDraft = current
                            onRenamed = onDone
                        }

                        GameSettingsSection.SHADERS -> shaderSettings(activeApp?.packageName, settingValues, ::saveSettings)

                        GameSettingsSection.SCREEN -> screenSettings(
                            values = settingValues,
                            screen = screenOptions,
                            enabled = activeApp != null,
                            onCustomField = { field, draft ->
                                screenCustomField = field
                                screenCustomDraft = draft
                            },
                            onSettingChange = { key, value -> saveSetting(key, value) },
                        )

                        GameSettingsSection.HUD -> hudSettings(settingValues, enabled = activeApp != null) { key, value -> saveSetting(key, value) }

                        GameSettingsSection.TOUCH -> touchSettings(settingValues, enabled = activeApp != null) { key, value -> saveSetting(key, value) }

                        // The session logs are below, outside the lock: the selected game's, or every game's with none.
                        GameSettingsSection.LOGS -> logsSettings(settingValues, shownApp?.packageName.orEmpty(), enabled = activeApp != null) { key, value -> saveSetting(key, value) }
                    }
                }
                if (settingsSection == GameSettingsSection.LOGS) sessionLogs(shownApp?.packageName)
            }
        }
    }

    onRenamed?.let { onDone ->
        textFieldDialog(
            title = renameTitle,
            label = renameTitle,
            value = renameDraft,
            onValueChange = { renameDraft = it },
            onSave = {
                onDone(renameDraft.trim())
                onRenamed = null
            },
            onClose = { onRenamed = null },
        )
    }

    if (showCustomCpuDialog && activeApp != null) {
        customCpuDialog(
            model = customCpuModel,
            onModelChange = { customCpuModel = it },
            manufacturer = customCpuManufacturer,
            onManufacturerChange = { customCpuManufacturer = it },
            cpuInfo = customCpuInfo,
            onCpuInfoChange = { customCpuInfo = it },
            onSave = {
                saveCpuModel(customCpuModel.trim(), customCpuManufacturer.trim(), customCpuInfo.trimEnd())
                showCustomCpuDialog = false
            },
            onClose = { showCustomCpuDialog = false },
        )
    }

    if (showCustomDialog && activeApp != null) {
        textFieldDialog(
            title = stringResource(R.string.custom_gpu_name),
            label = stringResource(R.string.gpu_name),
            value = customGpuName,
            onValueChange = { customGpuName = it },
            onSave = {
                gpuName = customGpuName
                saveSetting("GPU_NAME", customGpuName)
                showCustomDialog = false
            },
            onClose = {
                gpuName = previousGpuName
                showCustomDialog = false
            },
        )
    }

    if (showCustomVendorDialog && activeApp != null) {
        textFieldDialog(
            title = stringResource(R.string.custom_gpu_vendor),
            label = stringResource(R.string.gpu_vendor),
            value = customVendorDraft,
            onValueChange = { customVendorDraft = it },
            onSave = {
                saveSetting("GPU_VENDOR", customVendorDraft)
                showCustomVendorDialog = false
            },
            onClose = { showCustomVendorDialog = false },
        )
    }

    screenCustomField?.let { field ->
        textFieldDialog(
            title = stringResource(R.string.custom_value, stringResource(screenFieldLabel(field))),
            label = stringResource(screenFieldLabel(field)),
            value = screenCustomDraft,
            onValueChange = { screenCustomDraft = it },
            onSave = {
                saveSetting(field, screenCustomDraft)
                screenCustomField = null
            },
            onClose = { screenCustomField = null },
        )
    }

    if (showCustomDeviceDialog && activeApp != null) {
        customDeviceDialog(
            values = customDeviceValues,
            onValuesChange = { customDeviceValues = it },
            onSave = {
                saveDeviceModule(customDeviceValues.filterValues { it.isNotBlank() })
                showCustomDeviceDialog = false
            },
            onClose = { showCustomDeviceDialog = false },
        )
    }

    if (showPicker) {
        appPicker(
            apps = apps,
            selected = selected,
            pending = pending,
            onPendingChange = { pending = it },
            search = appSearch,
            onSearchChange = { appSearch = it },
            showSystemApps = showSystemApps,
            onShowSystemAppsChange = { showSystemApps = it },
            onSelectApk = { apkPicker.launch(APK_TYPES) },
            apkAdding = apkAdding,
            apkError = apkError,
            onSave = {
                showPicker = false
                // A game unticked that has data in the virtual environment is removed only once
                // confirmed; one just added from an APK file and unticked again has none.
                val unticked = selected - pending
                scope.launch {
                    val inVirtual = withContext(Dispatchers.IO) { runCatching { VirtualApps.installed(unticked) }.getOrDefault(unticked) }
                    if (inVirtual.isEmpty()) {
                        saveSelection()
                    } else {
                        confirmRemoval = inVirtual
                    }
                }
            },
            onDismiss = {
                showPicker = false
                removeFromVirtual(addedApks - selected)
            },
        )
    }

    confirmRemoval?.let { games ->
        removeGamesDialog(
            games = games.map { game -> apps.firstOrNull { it.packageName == game }?.label ?: game }.sorted(),
            onRemove = {
                confirmRemoval = null
                saveSelection()
            },
            // Back to the picker, with the games still unticked.
            onCancel = {
                confirmRemoval = null
                showPicker = true
            },
        )
    }
}

// An APK, and the generic type some file managers give one.
private val APK_TYPES = arrayOf("application/vnd.android.package-archive", "application/octet-stream")

private fun isCustomGpuValue(value: String, gpuNames: List<String>): Boolean = value == "Custom" || (value.isNotBlank() && value != "Default" && value !in gpuNames)

private fun screenFieldLabel(key: String): Int = when (key) {
    "SCREEN_RESOLUTION" -> R.string.resolution_title
    "SCREEN_FPS" -> R.string.screen_fps_short
    else -> R.string.screen_dpi
}
