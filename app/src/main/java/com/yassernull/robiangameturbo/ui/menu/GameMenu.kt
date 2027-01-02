// The in-game menu: a bar of sections at the side and the chosen section's settings
package com.yassernull.robiangameturbo.ui.menu

import android.content.Intent
import android.net.Uri
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.StayCurrentLandscape
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Texture
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.files.GameFiles
import com.yassernull.robiangameturbo.core.managers.DeviceStats
import com.yassernull.robiangameturbo.data.models.loadCpuTuningOptions
import com.yassernull.robiangameturbo.ui.activities.main.sections.cpuSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.framesSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.graphicsSettings
import com.yassernull.robiangameturbo.ui.activities.main.sections.touchSettings
import com.yassernull.robiangameturbo.ui.components.FrameStats
import com.yassernull.robiangameturbo.ui.components.crosshairSettings
import com.yassernull.robiangameturbo.ui.components.filterProfilesSettings
import com.yassernull.robiangameturbo.ui.components.ramSettings
import com.yassernull.robiangameturbo.ui.components.shaderModsSettings
import com.yassernull.robiangameturbo.ui.theme.ThemeSetting
import com.yassernull.robiangameturbo.ui.theme.menuTheme
import kotlinx.coroutines.delay

/** The sections of a game's settings in the app (GameSettingsSection), in the same order, with the menu's own among them; the logs are last. */
internal enum class MenuTab(val title: Int, val icon: ImageVector) {
    OVERVIEW(R.string.menu_overview, Icons.Default.MonitorHeart),
    DEVICE(R.string.section_device, Icons.Default.Smartphone),
    CPU(R.string.section_cpu, Icons.Default.Memory),
    RAM(R.string.section_ram, Icons.Default.Storage),
    FRAMES(R.string.menu_frames, Icons.Default.Animation),
    GRAPHICS(R.string.section_graphics, Icons.Default.ViewInAr),
    FILTERS(R.string.section_filters, Icons.Default.Palette),
    SHADERS(R.string.section_shaders, Icons.Default.Texture),
    SCREEN(R.string.section_screen, Icons.Default.StayCurrentLandscape),
    CROSSHAIR(R.string.section_crosshair, Icons.Default.GpsFixed),
    HUD(R.string.section_hud, Icons.Default.Speed),
    TOUCH(R.string.section_touch, Icons.Default.TouchApp),
    INTERFACE(R.string.menu_interface, Icons.Default.Dashboard),
    MORE(R.string.menu_more, Icons.Default.MoreHoriz),
    LOGS(R.string.settings_logs_debug, Icons.Default.Description),
}

/** What the menu shows and changes; every property is Compose state. */
internal interface GameMenuHost {
    /** The running game's package. */
    val game: String?
    val values: Map<String, String>
    val frames: FrameStats
    val stats: DeviceStats
    val frameTimes: List<Float>
    val temperatures: List<Float>
    val deviceName: String
    val gpuName: String
    val rooted: Boolean
    val virtualMode: Boolean

    /** The game carries the engine itself: nothing outside its own process can be changed. */
    val patched: Boolean

    /** Frame generation is shown over the game: settings that need code inside it are grayed (FloatingControlsOwner.overGame). */
    val overGame: Boolean get() = false

    /** The game's switches and logs (a patched or module game), null in the virtual environment. */
    val gameFiles: GameFiles?

    /** Saves the values; null removes a key. */
    fun save(changes: Map<String, String?>)
    fun saveCpuModel(socModel: String?, socManufacturer: String?, cpuInfo: String)
    fun cpuInfo(): String
    fun reset()
    suspend fun sessionLog(): String

    /** The icon's picture can be chosen from the user's files ([pickIcon]). */
    val canPickIcon: Boolean
    fun pickIcon()

    /** The menu takes the keyboard from the game while a text is edited. */
    fun setTyping(typing: Boolean)

    /** Closes the menu and opens a file picker; [done] gets the file, or null when the phone has none. */
    fun pickFile(picker: Intent, done: (Uri?) -> Unit)

    /** Closes the menu and opens a page in the browser. */
    fun openPage(page: Uri)
    fun close()
}

/** A question or text field shown over the menu; a window of its own could not open over a game. */
internal class MenuDialog(val title: String, val confirm: Int, val onConfirm: () -> Unit, val neutral: Pair<Int, () -> Unit>? = null, val typing: Boolean = false, val content: @Composable () -> Unit)

private val PANEL_SHAPE = RoundedCornerShape(24.dp)
private const val NOTICE_MS = 2000L

@Composable
internal fun gameMenu(host: GameMenuHost, style: MenuStyle, picture: ImageBitmap?) {
    // The menu's size scales all of it, text included; its window follows (FloatingControls).
    val base = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(base.density * style.menuSize / 100f, base.fontScale)) {
        menuContent(host, style, picture)
    }
}

@Composable
private fun menuContent(host: GameMenuHost, style: MenuStyle, picture: ImageBitmap?) {
    val material = style.look == MenuLook.MATERIAL
    menuTheme(if (material) style.mode else pictureMode(picture), if (material) style.primary else 0) {
        val colors = MaterialTheme.colorScheme
        val backdrop = rememberLayerBackdrop()
        val surface = when (style.look) {
            MenuLook.MATERIAL -> colors.surface
            MenuLook.BLUR -> colors.surface.copy(alpha = if (picture != null) BLURRED_TINT_ALPHA else UNBLURRED_TINT_ALPHA)
            MenuLook.GLASS -> colors.surface.copy(alpha = if (picture != null) GLASS_TINT_ALPHA else UNBLURRED_TINT_ALPHA)
        }
        val tabs = MenuTab.entries
        val tab = style.tab
        val glass = backdrop.takeIf { style.look == MenuLook.GLASS }
        var dialog by remember { mutableStateOf<MenuDialog?>(null) }
        var notices by remember { mutableStateOf(0) }
        LaunchedEffect(dialog) { host.setTyping(dialog?.typing == true) }

        CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
            Box(Modifier.fillMaxSize().clip(PANEL_SHAPE)) {
                // The game behind, as it was when the menu opened, under the tint. The glass bends this layer.
                Box(Modifier.fillMaxSize().layerBackdrop(backdrop)) {
                    if (picture != null && style.look != MenuLook.MATERIAL) {
                        Image(picture, contentDescription = null, contentScale = ContentScale.FillBounds, modifier = Modifier.fillMaxSize())
                    }
                    Box(
                        Modifier.fillMaxSize().background(surface).then(
                            if (glass == null) {
                                Modifier
                            } else {
                                Modifier.background(Brush.linearGradient(listOf(colors.primary.copy(alpha = .35f), Color.Transparent, colors.tertiary.copy(alpha = .3f))))
                            },
                        ),
                    )
                }
                // The menu's own language decides, not its window: that one follows the game or the system,
                // and shapes drawn before it switched the direction stayed mirrored.
                val reading = if (LocalContext.current.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) LayoutDirection.Rtl else LayoutDirection.Ltr
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    Row(Modifier.fillMaxSize().padding(if (glass != null) 8.dp else 0.dp), horizontalArrangement = Arrangement.spacedBy(if (glass != null) 8.dp else 0.dp)) {
                        sections(style, tab, tabs, glass)
                        CompositionLocalProvider(LocalLayoutDirection provides reading) {
                            Column(Modifier.weight(1f).fillMaxHeight().menuSurface(glass, 18)) {
                                Row(
                                    Modifier.fillMaxWidth().padding(start = 18.dp, end = 6.dp, top = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(stringResource(tab.title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                                    IconButton(onClick = host::close) {
                                        Icon(Icons.Default.Close, contentDescription = stringResource(R.string.menu_close))
                                    }
                                }
                                AnimatedContent(tab, Modifier.weight(1f), { fadeIn(tween(160)) togetherWith fadeOut(tween(90)) }, label = "section") { tab ->
                                    Column(
                                        Modifier.fillMaxSize().testTag("floating_panel_settings").verticalScroll(rememberScrollState())
                                            .padding(start = 18.dp, end = 18.dp, bottom = 18.dp),
                                    ) {
                                        menuSection(tab, MenuActions(host, style, { dialog = it }, { notices++ }))
                                    }
                                }
                            }
                        }
                    }
                    CompositionLocalProvider(LocalLayoutDirection provides reading) {
                        restartNotice(notices, Modifier.align(Alignment.TopCenter))
                        dialogOver(dialog) { dialog = null }
                    }
                }
            }
        }
    }
}

/** Blur and Glass: light or dark by the picture behind, so that text stands out; null without one. */
@Composable
private fun pictureMode(picture: ImageBitmap?): String? {
    picture ?: return null
    val app = ThemeSetting.mode(LocalContext.current)
    val light = remember(picture) { brightness(picture) > LIGHT_PICTURE }
    return when {
        light -> ThemeSetting.LIGHT
        app == ThemeSetting.BLACK -> ThemeSetting.BLACK
        else -> ThemeSetting.DARK
    }
}

/** Mean luminance over a grid of the picture's pixels. */
private fun brightness(picture: ImageBitmap): Float {
    val pixels = picture.toPixelMap()
    var sum = 0f
    for (x in 0 until SAMPLES) {
        for (y in 0 until SAMPLES) sum += pixels[x * pixels.width / SAMPLES, y * pixels.height / SAMPLES].luminance()
    }
    return sum / (SAMPLES * SAMPLES)
}

/** A panel of glass over [glass], or nothing for the other looks. */
private fun Modifier.menuSurface(glass: Backdrop?, corner: Int): Modifier = if (glass == null) {
    this
} else {
    drawBackdrop(
        backdrop = glass,
        shape = { RoundedCornerShape(corner.dp) },
        effects = {
            blur(4.dp.toPx())
            lens(12.dp.toPx(), 20.dp.toPx())
        },
        onDrawSurface = { drawRect(Color.White.copy(alpha = .07f)) },
    ).clip(RoundedCornerShape(corner.dp))
}

@Composable
private fun sections(style: MenuStyle, open: MenuTab, tabs: List<MenuTab>, glass: Backdrop?) {
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.width(60.dp).fillMaxHeight()
            .then(if (glass == null) Modifier.background(colors.onSurface.copy(alpha = .06f)) else Modifier.menuSurface(glass, 18))
            .verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        tabs.forEach { tab ->
            val selected = tab == open
            val back by animateColorAsState(if (selected) colors.secondaryContainer else Color.Transparent, label = "section back")
            val front by animateColorAsState(if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant, label = "section icon")
            Box(
                Modifier.size(46.dp).clip(RoundedCornerShape(16.dp)).background(back).clickable { style.open(tab) },
                contentAlignment = Alignment.Center,
            ) { Icon(tab.icon, contentDescription = stringResource(tab.title), tint = front) }
        }
    }
}

/** Shown for two seconds each time [count] rises, then fades. */
@Composable
private fun restartNotice(count: Int, modifier: Modifier) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(count) {
        if (count == 0) return@LaunchedEffect
        visible = true
        delay(NOTICE_MS)
        visible = false
    }
    AnimatedVisibility(visible, modifier.padding(10.dp), enter = fadeIn(tween(150)), exit = fadeOut(tween(450))) {
        Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
            Text(
                stringResource(R.string.menu_restart_needed),
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
            )
        }
    }
}

@Composable
private fun dialogOver(dialog: MenuDialog?, onClose: () -> Unit) {
    AnimatedVisibility(dialog != null, enter = fadeIn(tween(150)), exit = fadeOut(tween(120))) {
        // Kept while fading out.
        var shown by remember { mutableStateOf(dialog) }
        if (dialog != null) shown = dialog
        val current = shown ?: return@AnimatedVisibility
        val still = remember { MutableInteractionSource() }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .5f)).clickable(still, null, onClick = onClose), contentAlignment = Alignment.Center) {
            Surface(
                Modifier.padding(12.dp).fillMaxWidth().clickable(still, null) {},
                shape = PANEL_SHAPE,
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(Modifier.padding(18.dp)) {
                    Text(current.title, style = MaterialTheme.typography.titleLarge)
                    Column(Modifier.weight(1f, fill = false).heightIn(min = 24.dp).verticalScroll(rememberScrollState()).padding(vertical = 10.dp)) { current.content() }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        current.neutral?.let { (label, action) ->
                            TextButton(onClick = {
                                action()
                                onClose()
                            }) { Text(stringResource(label)) }
                        }
                        TextButton(onClick = onClose) { Text(stringResource(R.string.action_cancel)) }
                        TextButton(onClick = {
                            current.onConfirm()
                            onClose()
                        }) { Text(stringResource(current.confirm)) }
                    }
                }
            }
        }
    }
}

/** What a section can do besides showing its settings. */
internal class MenuActions(
    val host: GameMenuHost,
    val style: MenuStyle,
    val ask: (MenuDialog) -> Unit,
    private val needsRestart: () -> Unit,
) {
    fun save(changes: Map<String, String?>) {
        host.save(changes)
        if (changes.keys.any(::appliesAtStart)) needsRestart()
    }

    fun save(key: String, value: String) = save(mapOf(key to value))
    fun restart() = needsRestart()
}

@Composable
private fun ColumnScope.menuSection(tab: MenuTab, menu: MenuActions) {
    when (tab) {
        MenuTab.OVERVIEW -> overviewSection(menu)
        // The device the game is told of and the memory it sees are answered inside it.
        MenuTab.DEVICE -> needsGameCode(menu.host.overGame) { deviceSection(menu) }
        MenuTab.CPU -> cpuSettings(menu.host.values, remember { loadCpuTuningOptions() }, menu.host.rooted, menu::save)
        MenuTab.RAM -> needsGameCode(menu.host.overGame) { ramSettings(menu.host.values, onSettingChange = menu::save) }
        MenuTab.FRAMES -> if (menu.host.overGame) overGameFramesSection(menu) else framesSettings(menu.host.values, enabled = true, menu::save)
        MenuTab.GRAPHICS -> if (menu.host.overGame) overGameGraphicsSection(menu) else graphicsSettings(menu.host.values, enabled = true, menu::save)
        MenuTab.FILTERS -> filterProfilesSettings(menu.host.values, menu::save, menu::askText)
        MenuTab.SHADERS -> needsGameCode(menu.host.overGame) { shaderModsSettings(remember(menu.host) { MenuShaderHost(menu) }) }
        MenuTab.SCREEN -> screenSection(menu)
        MenuTab.CROSSHAIR -> crosshairSettings(menu.host.values, onChange = menu::save)
        MenuTab.HUD -> hudSection(menu)
        // Over the game, touches go straight to the game, never through the app.
        MenuTab.TOUCH -> if (menu.host.overGame) {
            grayed(stringResource(R.string.over_game_touch_note)) { touchSettings(menu.host.values, enabled = true, menu::save) }
        } else {
            touchSettings(menu.host.values, enabled = true, menu::save)
        }
        MenuTab.INTERFACE -> interfaceSection(menu)
        MenuTab.MORE -> moreSection(menu)
        MenuTab.LOGS -> logsSection(menu)
    }
}

/** Share of the panel's surface color drawn over the game's blurred picture. */
private const val BLURRED_TINT_ALPHA = .3f
private const val GLASS_TINT_ALPHA = .18f
private const val UNBLURRED_TINT_ALPHA = .9f
private const val SAMPLES = 24

// Above this luminance black text contrasts more than white.
private const val LIGHT_PICTURE = .18f
