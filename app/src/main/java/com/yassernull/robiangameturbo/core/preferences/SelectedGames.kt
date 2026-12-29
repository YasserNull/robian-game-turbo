// The games on the home screen, the ones ticked in the app picker
package com.yassernull.robiangameturbo.core.preferences

import android.content.Context
import android.content.SharedPreferences

internal object SelectedGames {
    private const val KEY = "selected_apps"

    // Play Store and Play Services: games sign in and buy through them in the virtual
    // environment. They are ticked whenever they are on the phone and not ticked.
    private val googleApps = listOf("com.android.vending", "com.google.android.gms")

    fun read(context: Context, prefs: SharedPreferences): Set<String> =
        prefs.getStringSet(KEY, emptySet()).orEmpty().toSet() + googleApps.filter { onPhone(context, it) }

    fun write(prefs: SharedPreferences, games: Set<String>, activePackage: String?) {
        prefs.edit().putStringSet(KEY, games).putString("active_package", activePackage).apply()
    }

    private fun onPhone(context: Context, packageName: String): Boolean =
        runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.isSuccess
}
