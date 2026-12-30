// Look of the in-game menu: Material, Blur or Glass
package com.yassernull.robiangameturbo.ui.menu

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.ui.theme.ThemeSetting

internal enum class MenuLook(@param:StringRes val label: Int) { MATERIAL(R.string.menu_look_material), BLUR(R.string.menu_look_blur), GLASS(R.string.menu_look_glass) }

/**
 * Saved for all games. [mode] and [primary] are Material's own; the other looks follow the app's theme.
 * [menuSize] scales all of the menu, [iconSize] and [iconTransparency] are the floating icon's; [changed]
 * hears of these three.
 */
internal class MenuStyle(context: Context) {
    private val prefs = context.getSharedPreferences("game_menu", Context.MODE_PRIVATE)

    var look by mutableStateOf(MenuLook.entries.firstOrNull { it.name == prefs.getString("look", null) } ?: MenuLook.BLUR)
        private set
    var mode by mutableStateOf(prefs.getString("mode", null) ?: ThemeSetting.DARK)
        private set

    /** 0: the phone's own color. */
    var primary by mutableIntStateOf(prefs.getInt("primary", 0))
        private set
    var tab by mutableStateOf(MenuTab.entries.firstOrNull { it.name == prefs.getString("tab", null) } ?: MenuTab.OVERVIEW)
        private set

    /** In percent of the menu's own size. */
    var menuSize by mutableIntStateOf(stored(MENU_SIZE))
        private set

    /** In dp. */
    var iconSize by mutableIntStateOf(stored(ICON_SIZE))
        private set

    /** In percent, while the icon is left alone; touched, it is wholly shown. */
    var iconTransparency by mutableIntStateOf(stored(ICON_TRANSPARENCY))
        private set

    var changed: (() -> Unit)? = null

    private fun stored(setting: SizeSetting) = setting.fit(prefs.getInt(setting.key, setting.default))

    fun chooseMenuSize(percent: Int) = choose(MENU_SIZE, percent) { menuSize = it }
    fun chooseIconSize(dp: Int) = choose(ICON_SIZE, dp) { iconSize = it }
    fun chooseIconTransparency(percent: Int) = choose(ICON_TRANSPARENCY, percent) { iconTransparency = it }

    private fun choose(setting: SizeSetting, wanted: Int, show: (Int) -> Unit) {
        val value = setting.fit(wanted)
        show(value)
        prefs.edit().putInt(setting.key, value).apply()
        changed?.invoke()
    }

    fun choose(look: MenuLook) {
        this.look = look
        prefs.edit().putString("look", look.name).apply()
    }

    fun chooseMode(mode: String) {
        this.mode = mode
        prefs.edit().putString("mode", mode).apply()
    }

    fun choosePrimary(color: Int) {
        primary = color
        prefs.edit().putInt("primary", color).apply()
    }

    fun open(tab: MenuTab) {
        this.tab = tab
        prefs.edit().putString("tab", tab.name).apply()
    }

    /** One of the sizes: its values from [first] to [last] in steps of [every]. */
    internal class SizeSetting(val key: String, val first: Int, val last: Int, val every: Int, val default: Int) {
        val values: List<Int> get() = (first..last step every).toList()
        fun fit(value: Int): Int = (first + ((value.coerceIn(first, last) - first + every / 2) / every) * every).coerceAtMost(last)
    }

    companion object {
        val MENU_SIZE = SizeSetting("menu_size", 70, 130, 5, 100)
        val ICON_SIZE = SizeSetting("icon_size", 32, 72, 4, 48)
        val ICON_TRANSPARENCY = SizeSetting("icon_transparency", 0, 80, 5, 10)
        val SIZES = listOf(MENU_SIZE, ICON_SIZE, ICON_TRANSPARENCY)
    }
}
