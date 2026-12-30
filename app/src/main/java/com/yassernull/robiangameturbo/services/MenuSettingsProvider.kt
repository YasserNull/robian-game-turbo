// The menu's settings for all games, for patched games to read and keep
package com.yassernull.robiangameturbo.services

import android.content.ContentProvider
import android.content.ContentValues
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import com.yassernull.robiangameturbo.ui.menu.MenuStyle

/**
 * A patched game keeps its menu's settings in its own files, but the sizes of the menu and the icon
 * (MenuStyle.SIZES) are the same in every game: it reads them from here as its menu starts and keeps a
 * change here. Only a patched game, which has the menu's service, may call it.
 */
class MenuSettingsProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val context = context ?: return null
        if (!fromPatchedGame()) return null
        val prefs = MenuStyle.prefs(context)
        return when (method) {
            MenuStyle.SHARED_READ -> Bundle().apply {
                for (setting in MenuStyle.SIZES) putInt(setting.key, setting.fit(prefs.getInt(setting.key, setting.default)))
            }
            MenuStyle.SHARED_WRITE -> runCatching {
                val edit = prefs.edit()
                for (setting in MenuStyle.SIZES) {
                    if (extras?.containsKey(setting.key) == true) edit.putInt(setting.key, setting.fit(extras.getInt(setting.key)))
                }
                edit.apply()
                Bundle()
            }.getOrNull()
            else -> null
        }
    }

    private fun fromPatchedGame(): Boolean {
        val caller = callingPackage ?: return false
        @Suppress("DEPRECATION")
        val services = runCatching { context?.packageManager?.getPackageInfo(caller, PackageManager.GET_SERVICES)?.services }.getOrNull()
        return services?.any { it.name == MENU_SERVICE } == true
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?) = 0

    private companion object {
        const val MENU_SERVICE = "robian.embed.MenuService"
    }
}
