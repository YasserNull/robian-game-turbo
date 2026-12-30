// Look of the in-game menu: Material, Blur or Glass
package com.yassernull.robiangameturbo.ui.menu

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
 * hears of these three. In a patched game, whose files are its own, these three are the app's
 * installed as [app] (MenuSettingsProvider): read from it as the menu starts, and kept there when
 * changed, so they are the same in every game.
 */
internal class MenuStyle(private val context: Context, private val app: String? = null) {
    private val prefs = prefs(context)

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

    init {
        app?.let(::readShared)
    }

    fun chooseMenuSize(percent: Int) = choose(MENU_SIZE, percent)
    fun chooseIconSize(dp: Int) = choose(ICON_SIZE, dp)
    fun chooseIconTransparency(percent: Int) = choose(ICON_TRANSPARENCY, percent)

    private fun choose(setting: SizeSetting, wanted: Int) {
        val value = setting.fit(wanted)
        show(setting, value)
        prefs.edit().putInt(setting.key, value).apply()
        changed?.invoke()
        app?.let(::keepShared)
    }

    private fun show(setting: SizeSetting, value: Int) {
        when (setting) {
            MENU_SIZE -> menuSize = value
            ICON_SIZE -> iconSize = value
            else -> iconTransparency = value
        }
    }

    private fun shown(setting: SizeSetting) = when (setting) {
        MENU_SIZE -> menuSize
        ICON_SIZE -> iconSize
        else -> iconTransparency
    }

    // Away from the main thread: the app's process may have to start first.
    private fun readShared(app: String) {
        val main = Handler(Looper.getMainLooper())
        Thread {
            val shared = runCatching { context.contentResolver.call(sharedUri(app), SHARED_READ, null, null) }.getOrNull() ?: return@Thread
            main.post {
                val edit = prefs.edit()
                for (setting in SIZES) {
                    if (!shared.containsKey(setting.key)) continue
                    val value = setting.fit(shared.getInt(setting.key))
                    edit.putInt(setting.key, value)
                    show(setting, value)
                }
                edit.apply()
                changed?.invoke()
            }
        }.start()
    }

    private fun keepShared(app: String) {
        val values = Bundle().apply { for (setting in SIZES) putInt(setting.key, shown(setting)) }
        Thread { runCatching { context.contentResolver.call(sharedUri(app), SHARED_WRITE, null, values) } }.start()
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

        const val SHARED_READ = "read"
        const val SHARED_WRITE = "write"

        /** Where the app installed as [app] keeps them for patched games. */
        fun sharedUri(app: String): Uri = Uri.parse("content://$app.menu")

        fun prefs(context: Context) = context.getSharedPreferences("game_menu", Context.MODE_PRIVATE)
    }
}
