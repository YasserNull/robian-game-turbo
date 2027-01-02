// How to open a game: shown on a long press of Play
package com.yassernull.robiangameturbo.ui.dialogs

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.data.models.LaunchMode
import com.yassernull.robiangameturbo.ui.components.appDialog
import com.yassernull.robiangameturbo.ui.components.switchRow

/**
 * Without the root module running the game cannot be opened as itself ([moduleIdle]: it is installed, but
 * nothing loads it); without Shizuku (or below Android 14) not on the virtual screen.
 */
@Composable
internal fun launchDialog(
    title: String,
    moduleUsable: Boolean,
    moduleIdle: Boolean,
    overGameAvailable: Boolean,
    autoStart: Boolean,
    onAutoStart: (Boolean) -> Unit,
    onOpen: (LaunchMode) -> Unit,
    onDismiss: () -> Unit,
) {
    appDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(onClick = { onOpen(LaunchMode.VIRTUAL) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.launch_virtual))
                }
                FilledTonalButton(onClick = { onOpen(LaunchMode.ROOT) }, enabled = moduleUsable, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.launch_root))
                }
                if (moduleIdle) launchNote(R.string.launch_root_idle)
                FilledTonalButton(onClick = { onOpen(LaunchMode.OVERLAY) }, enabled = overGameAvailable, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.launch_over_game))
                }
                launchNote(if (overGameAvailable) R.string.launch_over_game_note else R.string.launch_over_game_unavailable)
                switchRow(
                    title = stringResource(R.string.launch_auto_start),
                    checked = autoStart && moduleUsable,
                    enabled = moduleUsable,
                    note = stringResource(R.string.launch_auto_start_note),
                    onCheckedChange = onAutoStart,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) }
        },
    )
}

@Composable
private fun launchNote(text: Int) = Text(stringResource(text), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
