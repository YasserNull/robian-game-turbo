// Interface section of the in-game menu: the floating counter's figures and the menu's look
package com.yassernull.robiangameturbo.ui.menu

import android.graphics.Color
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.ui.components.choiceRow
import com.yassernull.robiangameturbo.ui.components.colorPicker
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
    return MenuDialog(
        title = title,
        confirm = R.string.action_ok,
        onConfirm = { style.choosePrimary(chosen.intValue) },
        neutral = R.string.action_reset to { style.choosePrimary(0) },
    ) {
        // Never fully black: its hue would be lost.
        colorPicker(chosen.intValue) { chosen.intValue = it }
    }
}
