// Look of the in-game menu: Material, Blur or Glass
package com.yassernull.robiangameturbo.ui.menu

import android.content.Context
import android.graphics.Bitmap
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
 * hears of these three and of [iconPicture]. In a patched game, whose files are its own, all but the open tab are the
 * app's installed as [app] (MenuSettingsProvider): read from it as the menu starts, and kept there
 * when changed, so they are the same in every game.
 */
internal class MenuStyle(private val context: Context, private val app: String? = null) {
    private val prefs = prefs(context)

    var look by mutableStateOf(MenuLook.entries.firstOrNull { it.name == prefs.getString(LOOK, null) } ?: MenuLook.BLUR)
        private set
    var mode by mutableStateOf(prefs.getString(MODE, null) ?: ThemeSetting.DARK)
        private set

    /** 0: the phone's own color. */
    var primary by mutableIntStateOf(prefs.getInt(PRIMARY, 0))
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

    /** The picture the icon shows (MenuIcon), null for the app's own icon. */
    var iconPicture by mutableStateOf<Bitmap?>(MenuIcon.read(context))
        private set

    var changed: (() -> Unit)? = null

    private fun stored(setting: SizeSetting) = setting.fit(prefs.getInt(setting.key, setting.default))

    init {
        app?.let(::readShared)
    }

    fun chooseMenuSize(percent: Int) = choose(MENU_SIZE, percent)
    fun chooseIconSize(dp: Int) = choose(ICON_SIZE, dp)
    fun chooseIconTransparency(percent: Int) = choose(ICON_TRANSPARENCY, percent)

    /** A picture was chosen and kept (IconPickerActivity): by the app, where a patched game reads it. */
    fun iconPicked() {
        if (app != null) readShared(app) else reloadIcon()
    }

    fun resetIcon() {
        MenuIcon.drop(context)
        reloadIcon()
        app?.let(::sendShared)
    }

    private fun reloadIcon() {
        iconPicture = MenuIcon.read(context)
        changed?.invoke()
    }

    private fun choose(setting: SizeSetting, wanted: Int) {
        val value = setting.fit(wanted)
        show(setting, value)
        prefs.edit().putInt(setting.key, value).apply()
        changed?.invoke()
        app?.let(::sendShared)
    }

    private fun show(setting: SizeSetting, value: Int) {
        when (setting) {
            MENU_SIZE -> menuSize = value
            ICON_SIZE -> iconSize = value
            else -> iconTransparency = value
        }
    }

    // Away from the main thread: the app's process may have to start first.
    private fun readShared(app: String) {
        val main = Handler(Looper.getMainLooper())
        Thread {
            val shared = runCatching { context.contentResolver.call(sharedUri(app), SHARED_READ, null, null) }.getOrNull() ?: return@Thread
            main.post {
                keep(context, shared)
                iconPicture = MenuIcon.read(context)
                look = MenuLook.entries.firstOrNull { it.name == prefs.getString(LOOK, null) } ?: look
                mode = prefs.getString(MODE, null) ?: mode
                primary = prefs.getInt(PRIMARY, primary)
                for (setting in SIZES) show(setting, stored(setting))
                changed?.invoke()
            }
        }.start()
    }

    private fun sendShared(app: String) {
        val values = shared(context)
        Thread { runCatching { context.contentResolver.call(sharedUri(app), SHARED_WRITE, null, values) } }.start()
    }

    fun choose(look: MenuLook) {
        this.look = look
        prefs.edit().putString(LOOK, look.name).apply()
        app?.let(::sendShared)
    }

    fun chooseMode(mode: String) {
        this.mode = mode
        prefs.edit().putString(MODE, mode).apply()
        app?.let(::sendShared)
    }

    fun choosePrimary(color: Int) {
        primary = color
        prefs.edit().putInt(PRIMARY, color).apply()
        app?.let(::sendShared)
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

        private const val LOOK = "look"
        private const val MODE = "mode"
        private const val PRIMARY = "primary"
        private const val ICON = "icon"
        private const val NO_ICON = "no_icon"

        /** Where the app installed as [app] keeps them for patched games. */
        fun sharedUri(app: String): Uri = Uri.parse("content://$app.menu")

        /** What is the same in every game: the look, its theme and color, the sizes and the icon's picture. */
        fun shared(context: Context): Bundle = Bundle().apply {
            val prefs = prefs(context)
            val picture = MenuIcon.bytes(context)
            if (picture != null) putByteArray(ICON, picture) else putBoolean(NO_ICON, true)
            prefs.getString(LOOK, null)?.let { putString(LOOK, it) }
            prefs.getString(MODE, null)?.let { putString(MODE, it) }
            if (prefs.contains(PRIMARY)) putInt(PRIMARY, prefs.getInt(PRIMARY, 0))
            for (setting in SIZES) putInt(setting.key, setting.fit(prefs.getInt(setting.key, setting.default)))
        }

        /** Keeps those of [values] that are valid; the others stay as they are. */
        fun keep(context: Context, values: Bundle) {
            values.getByteArray(ICON)?.let { MenuIcon.keepBytes(context, it) }
            if (values.getBoolean(NO_ICON)) MenuIcon.drop(context)
            val edit = prefs(context).edit()
            values.getString(LOOK)?.takeIf { name -> MenuLook.entries.any { it.name == name } }?.let { edit.putString(LOOK, it) }
            values.getString(MODE)?.takeIf { it in ThemeSetting.modes }?.let { edit.putString(MODE, it) }
            if (values.containsKey(PRIMARY)) edit.putInt(PRIMARY, values.getInt(PRIMARY))
            for (setting in SIZES) {
                if (values.containsKey(setting.key)) edit.putInt(setting.key, setting.fit(values.getInt(setting.key)))
            }
            edit.apply()
        }

        fun prefs(context: Context) = context.getSharedPreferences("game_menu", Context.MODE_PRIVATE)
    }
}
