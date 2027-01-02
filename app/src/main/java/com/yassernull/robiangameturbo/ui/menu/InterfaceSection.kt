// Interface section of the in-game menu: the floating counter's figures and the menu's look
package com.yassernull.robiangameturbo.ui.menu

import android.graphics.Color
import android.widget.ImageView
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.ui.components.ColorWheelView
import com.yassernull.robiangameturbo.ui.components.choiceRow
import com.yassernull.robiangameturbo.ui.components.settingNote
import com.yassernull.robiangameturbo.ui.components.stepSlider
import com.yassernull.robiangameturbo.ui.theme.ThemeSetting

@Composable
internal fun interfaceSection(menu: MenuActions) {
    val style = menu.style
    heading(R.string.settings_theme)
    choiceRow(null, MenuLook.entries.map { it.name }, style.look.name, labels = MenuLook.entries.map { stringResource(it.label) }) { style.choose(MenuLook.valueOf(it)) }
    if (style.look == MenuLook.MATERIAL) {
        choiceRow(
            title = null,
            options = listOf(ThemeSetting.LIGHT, ThemeSetting.DARK, ThemeSetting.BLACK),
            selected = style.mode,
            labels = listOf(stringResource(R.string.menu_theme_white), stringResource(R.string.theme_dark), stringResource(R.string.theme_black)),
            onSelect = style::chooseMode,
        )
        val title = stringResource(R.string.menu_primary_color)
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primary))
            Box(Modifier.weight(1f).padding(start = 12.dp)) { menuButton(title) { menu.ask(colorDialog(title, style)) } }
        }
    }
    // For all games, like the theme.
    heading(R.string.menu_icon_and_menu)
    sizeSlider(R.string.menu_size, R.string.menu_size_note, MenuStyle.MENU_SIZE, R.string.unit_percent, style.menuSize, style::chooseMenuSize)
    sizeSlider(R.string.menu_icon_size, R.string.menu_icon_size_note, MenuStyle.ICON_SIZE, R.string.unit_dp, style.iconSize, style::chooseIconSize)
    if (menu.host.canPickIcon) iconPicture(menu)
    sizeSlider(R.string.menu_icon_transparency, R.string.menu_icon_transparency_note, MenuStyle.ICON_TRANSPARENCY, R.string.unit_percent, style.iconTransparency, style::chooseIconTransparency)
}

// The icon as it is now, and the buttons that change it.
@Composable
private fun iconPicture(menu: MenuActions) {
    val style = menu.style
    val picture = style.iconPicture
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(stringResource(R.string.menu_icon_picture), style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            AndroidView(
                factory = { context -> ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP } },
                update = { view ->
                    if (picture != null) view.setImageBitmap(picture) else view.setImageDrawable(view.context.getDrawable(R.mipmap.ic_launcher))
                },
                modifier = Modifier.size(44.dp).clip(CircleShape),
            )
            Column(Modifier.weight(1f).padding(start = 12.dp)) {
                menuButton(stringResource(R.string.menu_icon_choose)) { menu.host.pickIcon() }
                if (picture != null) menuButton(stringResource(R.string.menu_icon_default)) { style.resetIcon() }
            }
        }
        settingNote(stringResource(R.string.menu_icon_picture_note))
    }
}

@Composable
private fun sizeSlider(title: Int, note: Int, setting: MenuStyle.SizeSetting, unit: Int, value: Int, choose: (Int) -> Unit) {
    val values = setting.values
    val labels = values.map { stringResource(unit, it) }
    stepSlider(
        title = stringResource(title),
        description = stringResource(note),
        options = labels,
        selectedIndex = values.indexOf(value).coerceAtLeast(0),
    ) { label -> values.getOrNull(labels.indexOf(label))?.let(choose) }
}

@Composable
internal fun heading(title: Int) = Text(
    stringResource(title),
    style = MaterialTheme.typography.titleLarge,
    color = MaterialTheme.colorScheme.primary,
    modifier = Modifier.padding(top = 8.dp, bottom = 4.dp),
)

private fun colorDialog(title: String, style: MenuStyle): MenuDialog {
    val chosen = mutableIntStateOf(if (style.primary != 0) style.primary else Color.rgb(103, 80, 164))
    fun brightness(color: Int) = FloatArray(3).also { Color.colorToHSV(color, it) }[2]
    return MenuDialog(
        title = title,
        confirm = R.string.action_ok,
        onConfirm = { style.choosePrimary(chosen.intValue) },
        neutral = R.string.action_reset to { style.choosePrimary(0) },
    ) {
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            AndroidView(
                factory = { context -> ColorWheelView(context, chosen.intValue, brightness(chosen.intValue)) { chosen.intValue = it } },
                update = {
                    it.setColor(chosen.intValue)
                    it.setBrightness(brightness(chosen.intValue))
                },
                modifier = Modifier.size(170.dp),
            )
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(28.dp).clip(CircleShape).background(androidx.compose.ui.graphics.Color(chosen.intValue)))
                // Never fully black: its hue would be lost.
                Slider(
                    value = brightness(chosen.intValue),
                    onValueChange = { value ->
                        val hsv = FloatArray(3).also { Color.colorToHSV(chosen.intValue, it) }
                        chosen.intValue = Color.HSVToColor(floatArrayOf(hsv[0], hsv[1], value))
                    },
                    valueRange = .1f..1f,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                )
                Text(String.format(java.util.Locale.ROOT, "#%06X", chosen.intValue and 0xFFFFFF), style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}
