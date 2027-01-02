// A game's own switches and logs, for a patched, module or virtual game
package com.yassernull.robiangameturbo.ui.components

import android.content.Context
import android.content.Intent
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.files.GameFiles
import com.yassernull.robiangameturbo.core.files.GameLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream

// The game's own copy of the text of a shared log, when the media store cannot take the file.
private const val SHARED_TEXT_BYTES = 256 * 1024

/** The switch of the log the game records itself (engine::startSessionLog). */
@Composable
internal fun gameLogSwitch(files: GameFiles) = fileSwitch(files, "on_game_log", R.string.game_log, R.string.game_log_summary)

/** The parts of the engine a game can turn off. */
@Composable
internal fun gamePartSwitches(files: GameFiles) {
    fileSwitch(files, "off_engine", R.string.game_engine, R.string.game_engine_summary)
    fileSwitch(files, "off_touches", R.string.game_touches, R.string.game_touches_summary)
}

// A file of this name in the game's folder, read when the game starts: an off_ file turns its
// part off, an on_ file turns it on.
@Composable
private fun fileSwitch(files: GameFiles, name: String, title: Int, summary: Int) {
    val scope = rememberCoroutineScope()
    val turnsOn = name.startsWith("on_")
    var present by remember(files) { mutableStateOf(false) }
    LaunchedEffect(files) {
        present = withContext(Dispatchers.IO) { runCatching { files.isSet(name) }.getOrDefault(false) }
    }
    ListItem(
        colors = clearListItem(),
        headlineContent = { Text(stringResource(title)) },
        supportingContent = { Text(stringResource(summary)) },
        trailingContent = {
            Switch(checked = present == turnsOn, onCheckedChange = { on ->
                scope.launch {
                    present = withContext(Dispatchers.IO) {
                        runCatching {
                            files.set(name, on == turnsOn)
                            files.isSet(name)
                        }.getOrDefault(present)
                    }
                }
            })
        },
    )
}

/** The logs the game recorded, each with Share. */
@Composable
internal fun gameLogList(files: GameFiles) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var logs by remember(files) { mutableStateOf<List<GameLog>?>(null) }
    LaunchedEffect(files) {
        logs = withContext(Dispatchers.IO) { runCatching { files.logs() }.getOrDefault(emptyList()) }
    }
    val saved = logs ?: return
    if (saved.isEmpty()) {
        Text(
            stringResource(R.string.game_logs_empty),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(16.dp),
        )
        return
    }
    var open by remember { mutableStateOf<String?>(null) }
    saved.forEach { log ->
        Column(Modifier.fillMaxWidth()) {
            ListItem(
                colors = clearListItem(),
                headlineContent = { Text(DateUtils.formatDateTime(context, log.startedAt, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME)) },
                supportingContent = { Text(Formatter.formatShortFileSize(context, log.bytes)) },
                leadingContent = { Icon(Icons.Default.Description, contentDescription = null) },
                modifier = Modifier.clickable { open = if (open == log.name) null else log.name },
            )
            AnimatedVisibility(open == log.name, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
                OutlinedButton(
                    onClick = { scope.launch(Dispatchers.IO) { shareLog(context, files, log) } },
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                ) {
                    Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
                    Text(stringResource(R.string.action_share))
                }
            }
        }
    }
}

private fun shareLog(context: Context, files: GameFiles, log: GameLog) = shareLogText(context, "${log.startedAt}.log") { files.copyLog(log, it) }

/**
 * Shares what [write] gives through the share sheet. In the app, it is copied into its
 * cache and shared through its file provider; a patched game has no provider,
 * so there its last part goes as text. Nothing is written to shared storage.
 */
internal fun shareLogText(context: Context, name: String, write: (OutputStream) -> Unit) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching {
        val authority = "${context.packageName}.diagnostics"
        if (context.packageManager.resolveContentProvider(authority, 0) != null) {
            val folder = File(context.cacheDir, "diagnostics").apply { mkdirs() }
            val copy = File(folder, name)
            copy.outputStream().use(write)
            val uri = FileProvider.getUriForFile(context, authority, copy)
            send.putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            val bytes = ByteArrayOutputStream().also(write).toByteArray()
            val text = String(bytes, (bytes.size - SHARED_TEXT_BYTES).coerceAtLeast(0), bytes.size.coerceAtMost(SHARED_TEXT_BYTES))
            send.putExtra(Intent.EXTRA_TEXT, text)
        }
        context.startActivity(Intent.createChooser(send, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { Log.w("GameLogs", "The log cannot be shared", it) }
}
