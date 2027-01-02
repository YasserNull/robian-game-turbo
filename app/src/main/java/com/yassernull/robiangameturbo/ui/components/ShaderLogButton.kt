// Sends the shader mods' details log (engine/shadermods/journal.h), in the app and in the in-game menu
package com.yassernull.robiangameturbo.ui.components

import android.content.Context
import android.os.Build
import android.util.Log
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.shaders.ShaderJobs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

@Composable
internal fun shaderLogButton(game: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val empty = stringResource(R.string.shader_log_empty)
    ListItem(
        colors = clearListItem(),
        headlineContent = { Text(stringResource(R.string.shader_log_share)) },
        leadingContent = { Icon(Icons.Default.Share, null) },
        modifier = Modifier.clickable {
            scope.launch {
                val shared = withContext(Dispatchers.IO) { shareShaderLog(context, game) }
                if (!shared) Toast.makeText(context.applicationContext, empty, Toast.LENGTH_LONG).show()
            }
        },
    )
}

/** False when [game] has written none. */
private fun shareShaderLog(context: Context, game: String): Boolean {
    val logs = runCatching { ShaderJobs.logs(context, game) }.onFailure { Log.w("ShaderLog", "The shaders log of $game cannot be read", it) }.getOrDefault(emptyList())
    if (logs.isEmpty()) return false
    val text = (listOf(builtAs(context, game)) + logs).joinToString("\n")
    shareLogText(context, "$game-shaders.log") { it.write(text.toByteArray()) }
    return true
}

// Which build made the log: a wrong one is the first thing to rule out.
private fun builtAs(context: Context, game: String): String {
    val info = runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
    return "${context.packageName} ${info?.versionName}, installed ${info?.lastUpdateTime?.let(::Date)}\n" +
        "Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}\ngame $game"
}
