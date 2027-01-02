package com.yassernull.robiangameturbo.ui.activities.recordings

import android.app.Activity
import android.content.Context
import android.database.ContentObserver
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.managers.LocaleManager
import com.yassernull.robiangameturbo.core.recorder.RecordingHistory
import com.yassernull.robiangameturbo.core.recorder.RecordingLibrary
import com.yassernull.robiangameturbo.core.recorder.RecordingLibrary.Change
import com.yassernull.robiangameturbo.core.recorder.RecordingLibrary.Clip
import com.yassernull.robiangameturbo.services.RecordingService
import com.yassernull.robiangameturbo.ui.components.appScreen
import com.yassernull.robiangameturbo.ui.theme.robianGameTurboTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CHANGED_MS = 500L

/**
 * The recordings the app saved, opened by holding the record button on the home screen: each one
 * plays over the whole screen, shows its details, and can be renamed, shared or deleted, alone or
 * several at a time once one is held down.
 */
class RecordingsActivity : ComponentActivity() {
    // Counts the times the screen came back, so the list is read again: a video may have been
    // deleted or renamed elsewhere meanwhile.
    private var shown by mutableIntStateOf(0)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { robianGameTurboTheme { recordingsScreen(shown, onBack = ::finish) } }
    }

    override fun onResume() {
        super.onResume()
        // Saving stops when the app is swiped away; it carries on from here too.
        RecordingService.resumePending(applicationContext)
        shown++
    }
}

@Composable
private fun recordingsScreen(shown: Int, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var clips by remember { mutableStateOf<List<Clip>?>(null) }
    var unsaved by remember { mutableStateOf(emptyList<RecordingLibrary.Unsaved>()) }
    var reads by remember { mutableIntStateOf(0) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
    var refreshing by remember { mutableStateOf(false) }
    // Recordings being saved: the list is read again whenever one ends.
    val savingIds = RecordingHistory.saving.keys.toSet()
    LaunchedEffect(shown, reads, savingIds) {
        val (found, waiting) = withContext(Dispatchers.IO) { RecordingLibrary.load(context) to RecordingLibrary.unsaved(context) }
        clips = found
        unsaved = waiting
        selected = selected intersect found.map { it.uri.toString() }.toSet()
        refreshing = false
    }
    fun reload() = reads++
    // A video deleted or added by another app while the list is open.
    DisposableEffect(Unit) {
        val main = Handler(Looper.getMainLooper())
        val read = Runnable { reload() }
        // One change comes as several calls: the list is read once after them.
        val observer = object : ContentObserver(main) {
            override fun onChange(selfChange: Boolean) {
                main.removeCallbacks(read)
                main.postDelayed(read, CHANGED_MS)
            }
        }
        context.contentResolver.registerContentObserver(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, observer)
        onDispose {
            context.contentResolver.unregisterContentObserver(observer)
            main.removeCallbacks(read)
        }
    }

    var details by remember { mutableStateOf<Clip?>(null) }
    var renaming by remember { mutableStateOf<Clip?>(null) }
    var deleting by remember { mutableStateOf<List<Clip>?>(null) }
    // What to do once Android's question about a video that is no longer the app's own is answered yes.
    var afterYes by remember { mutableStateOf<(() -> Unit)?>(null) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        val then = afterYes
        afterYes = null
        if (result.resultCode == Activity.RESULT_OK) then?.invoke() else reload()
    }

    fun handle(change: Change, failed: Int, retry: (() -> Unit)?) {
        when (change) {
            Change.Done -> reload()
            Change.Failed -> {
                Toast.makeText(context, failed, Toast.LENGTH_SHORT).show()
                reload()
            }
            is Change.Ask -> {
                afterYes = retry ?: { reload() }
                ask.launch(IntentSenderRequest.Builder(change.question).build())
            }
        }
    }

    fun delete(list: List<Clip>) {
        selected = emptySet()
        scope.launch {
            val change = withContext(Dispatchers.IO) { RecordingLibrary.delete(context, list) }
            // From Android 11 Android deletes them itself once the person says yes; Android 10 only
            // lets the app delete them again, one at a time.
            handle(change, R.string.recordings_delete_failed, if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) ({ delete(list) }) else null)
        }
    }

    fun rename(clip: Clip, name: String) {
        scope.launch {
            val change = withContext(Dispatchers.IO) { RecordingLibrary.rename(context, clip, name) }
            handle(change, R.string.recordings_rename_failed) { rename(clip, name) }
        }
    }

    val all = clips.orEmpty()
    val picked = all.filter { it.uri.toString() in selected }
    BackHandler(enabled = selected.isNotEmpty()) { selected = emptySet() }
    appScreen(
        title = if (selected.isEmpty()) stringResource(R.string.recordings_title) else stringResource(R.string.recordings_selected, selected.size),
        onBack = { if (selected.isEmpty()) onBack() else selected = emptySet() },
        actions = {
            if (selected.isNotEmpty()) {
                IconButton(onClick = { selected = all.map { it.uri.toString() }.toSet() }) { Icon(Icons.Default.SelectAll, stringResource(R.string.recordings_select_all)) }
                IconButton(onClick = { context.startActivity(RecordingLibrary.share(context, picked)) }) { Icon(Icons.Default.Share, stringResource(R.string.action_share)) }
                IconButton(onClick = { deleting = picked }) { Icon(Icons.Default.Delete, stringResource(R.string.recordings_delete)) }
                IconButton(onClick = { selected = emptySet() }) { Icon(Icons.Default.Close, stringResource(R.string.action_close)) }
            }
        },
        refreshing = refreshing,
        onRefresh = {
            refreshing = true
            reload()
        },
    ) {
        for (item in unsaved) {
            unsavedRow(
                item,
                RecordingHistory.saving[item.id],
                // The row changes once saving reaches its next step and ends.
                onStop = { RecordingLibrary.stopSaving(item) },
                onSaveAgain = {
                    scope.launch {
                        withContext(Dispatchers.IO) { RecordingLibrary.saveAgain(context, item) }
                        RecordingService.resumePending(context.applicationContext)
                        reload()
                    }
                },
                onRemove = {
                    scope.launch {
                        withContext(Dispatchers.IO) { RecordingLibrary.removeUnsaved(context, item) }
                        reload()
                    }
                },
            )
            Spacer(Modifier.height(8.dp))
        }
        if (clips != null && all.isEmpty() && unsaved.isEmpty()) {
            Text(stringResource(R.string.recordings_empty), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        for (clip in all) {
            val key = clip.uri.toString()
            clipRow(
                clip = clip,
                selecting = selected.isNotEmpty(),
                selected = key in selected,
                onClick = {
                    when {
                        selected.isNotEmpty() -> selected = if (key in selected) selected - key else selected + key
                        else -> context.startActivity(PlayerActivity.intent(context, clip))
                    }
                },
                onLongClick = { selected = selected + key },
                onDetails = { details = clip },
                onRename = { renaming = clip },
                onShare = { context.startActivity(RecordingLibrary.share(context, listOf(clip))) },
                onDelete = { deleting = listOf(clip) },
            )
            Spacer(Modifier.height(8.dp))
        }
    }

    details?.let { clip -> detailsDialog(clip, onDismiss = { details = null }) }
    renaming?.let { clip ->
        renameDialog(clip, onDismiss = { renaming = null }, onRename = { name ->
            renaming = null
            rename(clip, name)
        })
    }
    deleting?.let { list ->
        deleteDialog(list, onDismiss = { deleting = null }, onDelete = {
            deleting = null
            delete(list)
        })
    }
}
