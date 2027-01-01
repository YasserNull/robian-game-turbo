// Follows a game's settings file while a screen shows them, for changes made elsewhere
package com.yassernull.robiangameturbo.ui.components

import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.yassernull.robiangameturbo.core.preferences.SettingsFolder

/**
 * A number that goes up each time the settings file of [packageName] is
 * written, by this screen or by the floating menu over the game. Settings read
 * with it as a key are read again.
 */
@Composable
internal fun rememberProfileVersion(packageName: String?): Int {
    val context = LocalContext.current
    var version by remember(packageName) { mutableIntStateOf(0) }
    DisposableEffect(packageName) {
        if (packageName == null) return@DisposableEffect onDispose {}
        val main = Handler(Looper.getMainLooper())
        val watch = SettingsFolder.watch(context) { name, _ -> if (name == packageName) main.post { version++ } }
        onDispose { watch.close() }
    }
    return version
}
