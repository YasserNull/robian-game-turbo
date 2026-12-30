// The screen recorder's part of the app's settings: its button and its settings, for every game and the screen
package com.yassernull.robiangameturbo.ui.activities.settings

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.recorder.RecorderConfig
import com.yassernull.robiangameturbo.core.recorder.RecorderControl
import com.yassernull.robiangameturbo.core.recorder.RecorderSettings
import com.yassernull.robiangameturbo.ui.activities.main.segments.textFieldDialog
import com.yassernull.robiangameturbo.ui.components.recorderSettings

/** The section's title, then a button that starts or stops a recording, then the recorder's settings. */
@Composable
internal fun recorderSection() {
    val context = LocalContext.current
    var values by remember { mutableStateOf(RecorderConfig.values(context)) }
    fun save(key: String, value: String?) {
        RecorderConfig.save(context, mapOf(key to value))
        values = RecorderConfig.values(context)
    }
    // Where the videos are saved: a folder the user picked, kept across restarts.
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val access = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { context.contentResolver.takePersistableUriPermission(uri, access) }.onSuccess { save(RecorderSettings.FOLDER_KEY, uri.toString()) }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    var askTitle by remember { mutableStateOf("") }
    var askDraft by remember { mutableStateOf("") }
    var onAnswered by remember { mutableStateOf<((String) -> Unit)?>(null) }

    Text(stringResource(R.string.recorder_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp))
    recordButton(Modifier.fillMaxWidth().padding(vertical = 6.dp)) { askNotifications(context) { permission.launch(it) } }
    recorderSettings(
        values = values,
        onSettingChange = { key, value -> save(key, value) },
        askText = { title, current, onDone ->
            askTitle = title
            askDraft = current
            onAnswered = onDone
        },
        onPickFolder = { folderPicker.launch(null) },
        onMicrophone = { askPermission(context, Manifest.permission.RECORD_AUDIO) { permission.launch(it) } },
        onCamera = { askPermission(context, Manifest.permission.CAMERA) { permission.launch(it) } },
    )
    onAnswered?.let { onDone ->
        textFieldDialog(
            title = askTitle,
            label = askTitle,
            value = askDraft,
            onValueChange = { askDraft = it },
            onSave = {
                onDone(askDraft.trim())
                onAnswered = null
            },
            onClose = { onAnswered = null },
        )
    }
}

/**
 * Starts recording, or stops the recording running, with its time; the home screen's own button
 * does the same. [beforeStart] asks for what the recording's notification needs.
 */
@Composable
internal fun recordButton(modifier: Modifier, beforeStart: () -> Unit) {
    val context = LocalContext.current
    val busy = RecorderControl.busy
    Button(
        onClick = {
            if (!busy) beforeStart()
            RecorderControl.toggle(context)
        },
        modifier = modifier,
        colors = if (busy) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error, contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors(),
    ) {
        Icon(if (busy) Icons.Default.Stop else Icons.Default.FiberManualRecord, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
        Text(recordLabel())
    }
}

/** What the record button says now: start, the countdown, or stop with the recording's time. */
@Composable
internal fun recordLabel(): String {
    val countdown = RecorderControl.countdown
    val time = DateUtils.formatElapsedTime(RecorderControl.elapsedMs / 1000)
    return when {
        countdown > 0 -> stringResource(R.string.recorder_starting, countdown)
        RecorderControl.running == null && !RecorderControl.busy -> stringResource(R.string.recorder_start)
        RecorderControl.running == null -> stringResource(R.string.recorder_waiting)
        RecorderControl.paused -> stringResource(R.string.recorder_stop_paused, time)
        else -> stringResource(R.string.recorder_stop, time)
    }
}

/** The recording's controls and its saving show in notifications: asked for once, before a recording. */
internal fun askNotifications(context: Context, ask: (String) -> Unit) {
    if (Build.VERSION.SDK_INT >= 33) askPermission(context, Manifest.permission.POST_NOTIFICATIONS, ask)
}

private fun askPermission(context: Context, name: String, ask: (String) -> Unit) {
    if (context.checkSelfPermission(name) != PackageManager.PERMISSION_GRANTED) ask(name)
}
