package com.yassernull.robiangameturbo.ui.activities.recordings

import android.graphics.Bitmap
import android.text.format.DateUtils
import android.text.format.Formatter
import android.widget.VideoView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.recorder.RecordingLibrary
import com.yassernull.robiangameturbo.core.recorder.RecordingLibrary.Clip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val ROW_SHAPE = RoundedCornerShape(16.dp)
private val PICTURE_SHAPE = RoundedCornerShape(12.dp)
private val PICTURE_WIDTH = 176.dp
private val PLAYER_HEIGHT = 300.dp
private const val WIDE = 16f / 9f

// The shape of the recording's picture, wide when it does not say.
private fun Clip.ratio(): Float = if (width > 0 && height > 0) width.toFloat() / height else WIDE

/** One saved recording: its first picture, or its video playing in place once it is tapped. */
@Composable
internal fun clipRow(
    clip: Clip,
    playing: Boolean,
    selecting: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onClosePlayer: () -> Unit,
    onDetails: () -> Unit,
    onRename: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = ROW_SHAPE,
        color = if (selected) colors.secondaryContainer else colors.surfaceContainer,
        modifier = Modifier.fillMaxWidth().clip(ROW_SHAPE).combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
        Column(Modifier.padding(8.dp)) {
            if (playing && !selecting) {
                player(clip, onClose = onClosePlayer)
                Spacer(Modifier.size(8.dp))
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selecting) Checkbox(checked = selected, onCheckedChange = { onClick() })
                if (!playing || selecting) {
                    thumbnail(clip)
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(clip.name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(
                        stringResource(R.string.recordings_line, formatDate(clip.dateMs), DateUtils.formatElapsedTime(clip.durationMs / 1000), Formatter.formatShortFileSize(context, clip.sizeBytes)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
                if (!selecting) clipMenu(onDetails, onRename, onShare, onDelete)
            }
        }
    }
}

@Composable
private fun thumbnail(clip: Clip) {
    val context = LocalContext.current
    val picture by produceState<Bitmap?>(null, clip.uri) { value = withContext(Dispatchers.IO) { RecordingLibrary.thumbnail(context, clip) } }
    Box(
        Modifier.width(PICTURE_WIDTH).aspectRatio(WIDE).clip(PICTURE_SHAPE).background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        picture?.let { Image(it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize()) }
        Icon(Icons.Default.PlayArrow, contentDescription = stringResource(R.string.recordings_play), tint = Color.White)
    }
}

/** The recording playing in place; a tap pauses it or plays it on. */
@Composable
private fun player(clip: Clip, onClose: () -> Unit) {
    var paused by remember(clip.uri) { mutableStateOf(false) }
    var view by remember { mutableStateOf<VideoView?>(null) }
    DisposableEffect(clip.uri) { onDispose { view?.stopPlayback() } }
    Box(
        Modifier.fillMaxWidth().heightIn(max = PLAYER_HEIGHT).clip(PICTURE_SHAPE).background(Color.Black),
        contentAlignment = Alignment.Center,
    ) {
        AndroidView(
            factory = { context ->
                VideoView(context).apply {
                    setVideoURI(clip.uri)
                    setOnPreparedListener { it.isLooping = true }
                    setOnClickListener {
                        if (isPlaying) pause() else start()
                        paused = !isPlaying
                    }
                    start()
                    view = this
                }
            },
            modifier = Modifier.aspectRatio(clip.ratio(), matchHeightConstraintsFirst = true),
        )
        if (paused) Icon(Icons.Default.Pause, contentDescription = stringResource(R.string.recordings_pause), tint = Color.White, modifier = Modifier.size(48.dp))
        IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopEnd)) {
            Icon(Icons.Default.Close, contentDescription = stringResource(R.string.action_close), tint = Color.White)
        }
    }
}

@Composable
private fun clipMenu(onDetails: () -> Unit, onRename: () -> Unit, onShare: () -> Unit, onDelete: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.recordings_more)) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            for ((label, action) in listOf(R.string.recordings_details to onDetails, R.string.recordings_rename to onRename, R.string.action_share to onShare, R.string.recordings_delete to onDelete)) {
                DropdownMenuItem(text = { Text(stringResource(label)) }, onClick = {
                    open = false
                    action()
                })
            }
        }
    }
}

/**
 * A recording not saved yet: how far saving is, with a way to stop it, or that it failed or was
 * stopped, with a way to try again or throw it away.
 */
@Composable
internal fun unsavedRow(item: RecordingLibrary.Unsaved, progress: Float?, onStop: () -> Unit, onSaveAgain: () -> Unit, onRemove: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = ROW_SHAPE, color = colors.surfaceContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(formatDate(item.dateMs), style = MaterialTheme.typography.titleMedium)
                when {
                    progress != null -> {
                        Text(stringResource(R.string.recordings_saving, (progress * 100).toInt()), color = colors.onSurfaceVariant)
                        LinearProgressIndicator({ progress }, Modifier.fillMaxWidth())
                    }
                    item.stopped -> Text(stringResource(R.string.recordings_stopped), color = colors.onSurfaceVariant)
                    item.failed -> Text(stringResource(R.string.recordings_failed), color = colors.error)
                    else -> {
                        Text(stringResource(R.string.recordings_waiting), color = colors.onSurfaceVariant)
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                    }
                }
            }
            Spacer(Modifier.width(8.dp))
            when {
                progress != null -> TextButton(onClick = onStop) { Text(stringResource(R.string.recordings_stop_saving)) }
                item.stopped || item.failed -> {
                    TextButton(onClick = onSaveAgain) { Text(stringResource(R.string.recordings_save_again)) }
                    TextButton(onClick = onRemove) { Text(stringResource(R.string.recordings_remove_failed), color = colors.error) }
                }
                else -> TextButton(onClick = onRemove) { Text(stringResource(R.string.recordings_remove_failed), color = colors.error) }
            }
        }
    }
}

@Composable
internal fun detailsDialog(clip: Clip, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val unknown = stringResource(R.string.recordings_unknown)
    val more by produceState<RecordingLibrary.Details?>(null, clip.uri) { value = withContext(Dispatchers.IO) { RecordingLibrary.details(context, clip) } }
    val rows = listOf(
        R.string.recordings_name to clip.name,
        R.string.recordings_size to Formatter.formatFileSize(context, clip.sizeBytes),
        R.string.recordings_duration to DateUtils.formatElapsedTime(clip.durationMs / 1000),
        R.string.recordings_resolution to if (clip.width > 0) stringResource(R.string.recordings_resolution_value, clip.width, clip.height) else unknown,
        R.string.recordings_frame_rate to (more?.frameRate?.takeIf { it > 0 }?.let { stringResource(R.string.recordings_fps_value, it) } ?: unknown),
        R.string.recordings_bitrate to (more?.bitrate?.takeIf { it > 0 }?.let { stringResource(R.string.recordings_mbps_value, it / 1_000_000f) } ?: unknown),
        R.string.recordings_format to (more?.mime ?: unknown),
        R.string.recordings_date to formatDate(clip.dateMs),
        R.string.recordings_processing to (clip.processingMs.takeIf { it >= 0 }?.let { DateUtils.formatElapsedTime((it + 500) / 1000) } ?: unknown),
        R.string.recordings_location to clip.location.ifEmpty { unknown },
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_close)) } },
        title = { Text(stringResource(R.string.recordings_details)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                for ((label, value) in rows) {
                    Row {
                        Text(stringResource(label), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(0.4f))
                        Text(value, modifier = Modifier.weight(0.6f))
                    }
                }
            }
        },
    )
}

@Composable
internal fun renameDialog(clip: Clip, onDismiss: () -> Unit, onRename: (String) -> Unit) {
    var name by remember(clip.uri) { mutableStateOf(clip.name) }
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = { onRename(name) }, enabled = name.isNotBlank() && name.trim() != clip.name) { Text(stringResource(R.string.action_save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        title = { Text(stringResource(R.string.recordings_rename)) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                singleLine = true,
                label = { Text(stringResource(R.string.recordings_name)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            )
        },
    )
}

@Composable
internal fun deleteDialog(clips: List<Clip>, onDismiss: () -> Unit, onDelete: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDelete) { Text(stringResource(R.string.recordings_delete), color = MaterialTheme.colorScheme.error) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
        title = {
            Text(if (clips.size == 1) stringResource(R.string.recordings_delete_one, clips.first().name) else stringResource(R.string.recordings_delete_many, clips.size))
        },
        text = { Text(stringResource(R.string.recordings_delete_note)) },
    )
}

@Composable
private fun formatDate(ms: Long): String {
    val context = LocalContext.current
    if (ms <= 0) return stringResource(R.string.recordings_unknown)
    return DateUtils.formatDateTime(context, ms, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH)
}
