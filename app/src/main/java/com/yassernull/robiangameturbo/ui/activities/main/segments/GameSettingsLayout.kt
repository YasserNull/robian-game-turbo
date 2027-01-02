// Layout of a game's settings: the game and the sections in a quarter of the screen, the open section beside them
package com.yassernull.robiangameturbo.ui.activities.main.segments

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Animation
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.StayCurrentLandscape
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.Texture
import androidx.compose.material.icons.filled.TouchApp
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.ui.components.screenPadding

/** Grouped like the in-game menu, so a setting is found under the same name in both. */
internal enum class GameSettingsSection(val title: Int, val icon: ImageVector) {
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
    LOGS(R.string.settings_logs_debug, Icons.Default.Description),
}

private val ROW_SHAPE = RoundedCornerShape(14.dp)

/** [content] is the open [section]. Each section starts at its top. */
@Composable
internal fun gameSettingsLayout(
    name: String,
    packageName: String?,
    icon: (@Composable () -> Unit)?,
    section: GameSettingsSection,
    onSection: (GameSettingsSection) -> Unit,
    onBack: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize().screenPadding()) {
            Column(Modifier.weight(1f).fillMaxHeight()) {
                gameHeader(name, packageName, icon)
                // Sets the game's name apart from the buttons below it.
                HorizontalDivider()
                Column(
                    Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    GameSettingsSection.entries.forEach { entry -> sectionButton(entry, entry == section) { onSection(entry) } }
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    settingsAction(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.action_back), onBack)
                }
            }
            VerticalDivider()
            key(section) {
                Column(Modifier.weight(3f).fillMaxHeight().verticalScroll(rememberScrollState()).padding(16.dp), content = content)
            }
        }
    }
}

@Composable
private fun gameHeader(name: String, packageName: String?, icon: (@Composable () -> Unit)?) {
    Row(
        Modifier.fillMaxWidth().padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        icon?.invoke()
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            packageName?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun sectionButton(section: GameSettingsSection, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val back by animateColorAsState(if (selected) colors.secondaryContainer else Color.Transparent, label = "section back")
    val front by animateColorAsState(if (selected) colors.onSecondaryContainer else colors.onSurfaceVariant, label = "section front")
    iconRow(
        section.icon,
        stringResource(section.title),
        front,
        Modifier.clip(ROW_SHAPE).background(back).selectable(selected, role = Role.Tab, onClick = onClick),
    )
}

/** A button that opens or does something, in the look of the sections. */
@Composable
internal fun settingsAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    iconRow(icon, label, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.clip(ROW_SHAPE).clickable(role = Role.Button, onClick = onClick))
}

@Composable
private fun iconRow(icon: ImageVector, label: String, color: Color, modifier: Modifier) {
    Row(
        modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.titleSmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
