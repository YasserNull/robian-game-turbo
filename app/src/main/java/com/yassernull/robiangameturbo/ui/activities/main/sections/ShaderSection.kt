// The Shaders section in a game's settings
package com.yassernull.robiangameturbo.ui.activities.main.sections

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.ui.activities.pickFile.PickFileActivity
import com.yassernull.robiangameturbo.ui.components.ShaderModsHost
import com.yassernull.robiangameturbo.ui.components.appDialog
import com.yassernull.robiangameturbo.ui.components.shaderModsSettings

/** [values] are the settings of [game], null when none is chosen; [onSave] gets those to change (null removes one). */
@Composable
internal fun shaderSettings(game: String?, values: Map<String, String>, onSave: (Map<String, String?>) -> Unit) {
    val context = LocalContext.current
    val latest = rememberUpdatedState(values)
    val save = rememberUpdatedState(onSave)
    val host = remember(game) { AppShaderHost(context, game, { latest.value }, { save.value(it) }) }
    shaderModsSettings(host)
    host.dialog?.let { dialog ->
        fun close() {
            host.dialog = null
        }
        appDialog(
            onDismissRequest = ::close,
            title = { Text(dialog.title) },
            text = dialog.content,
            dismissButton = { TextButton(onClick = ::close) { Text(stringResource(R.string.action_cancel)) } },
            confirmButton = {
                TextButton(
                    onClick = {
                        dialog.onConfirm()
                        close()
                    },
                ) { Text(stringResource(dialog.confirm)) }
            },
        )
    }
}

private class Question(val title: String, val confirm: Int, val onConfirm: () -> Unit, val content: @Composable () -> Unit)

private class AppShaderHost(
    private val context: Context,
    override val game: String?,
    private val read: () -> Map<String, String>,
    private val write: (Map<String, String?>) -> Unit,
) : ShaderModsHost {
    var dialog by mutableStateOf<Question?>(null)
    override val values get() = read()

    // The game is not on screen: there is no restart to ask for.
    override fun save(changes: Map<String, String?>, atStart: Boolean) = write(changes)
    override fun pickFile(picker: Intent, done: (Uri?) -> Unit) = PickFileActivity.pick(context, picker, done)

    override fun ask(title: String, confirm: Int, onConfirm: () -> Unit, typing: Boolean, content: @Composable () -> Unit) {
        dialog = Question(title, confirm, onConfirm, content)
    }

    override fun openPage(page: Uri) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, page)) }
    }
}
