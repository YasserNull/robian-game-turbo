// Asked before Save takes unticked games out of the virtual environment
package com.yassernull.robiangameturbo.ui.dialogs

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.ui.components.appDialog

/** [games] are the names of the games whose virtual install and data would be deleted. */
@Composable
internal fun removeGamesDialog(games: List<String>, onRemove: () -> Unit, onCancel: () -> Unit) {
    appDialog(
        onDismissRequest = onCancel,
        title = { Text(stringResource(R.string.remove_games_title)) },
        text = { Text(stringResource(R.string.remove_games_text, games.joinToString("\n"))) },
        confirmButton = { TextButton(onClick = onRemove) { Text(stringResource(R.string.action_remove)) } },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.action_cancel)) } },
    )
}
