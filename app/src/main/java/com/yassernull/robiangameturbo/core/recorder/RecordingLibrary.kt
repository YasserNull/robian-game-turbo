// The recordings the app saved: where they are, what they hold, and what can be done to them
package com.yassernull.robiangameturbo.core.recorder

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentSender
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.util.Log
import android.util.Size
import com.yassernull.robiangameturbo.R
import java.io.File
import java.io.FileNotFoundException

/**
 * The saved recordings, newest first: those in the recordings folder Android keeps (or the folder
 * chosen in the recorder's settings), and any other the app saved and still can read. Blocking
 * calls: off the main thread.
 */
internal object RecordingLibrary {
    private const val TAG = "RecordingLibrary"
    private const val THUMBNAIL_WIDTH = 480
    private const val THUMBNAIL_HEIGHT = 270

    class Clip(
        val uri: Uri,
        val name: String,
        val sizeBytes: Long,
        val durationMs: Long,
        val width: Int,
        val height: Int,
        val dateMs: Long,
        // In the folder the recorder's settings chose, rather than Android's own recordings folder.
        val inChosenFolder: Boolean,
        // From the app's own record of it: how long saving took, -1 when not kept.
        val processingMs: Long,
        // Where it is, as a person reads a folder.
        val location: String,
    )

    /** What only the video can say, read when its details are opened. */
    class Details(val frameRate: Float, val bitrate: Long, val mime: String?)

    /**
     * A recording still in the app's own folder: waiting to be saved, being saved, or one whose
     * saving failed ([failed]) or was stopped ([stopped]).
     */
    class Unsaved(val id: String, val dateMs: Long, val failed: Boolean, val stopped: Boolean)

    fun unsaved(context: Context): List<Unsaved> {
        val waiting = RecordingFiles.jobs(context).map { it.id }.toSet()
        return RecordingFiles.folder(context).listFiles().orEmpty().mapNotNull { folder ->
            val failed = File(folder, RecordingFinisher.FAILED).isFile
            val stopped = RecordingFinisher.stopped(folder)
            // Its name is when it started; the folder's own time moves as saving writes in it.
            if (!folder.isDirectory || (!failed && !stopped && folder.name !in waiting)) null
            else Unsaved(folder.name, folder.name.toLongOrNull() ?: folder.lastModified(), failed, stopped)
        }.sortedByDescending { it.dateMs }
    }

    /** Stops saving [item]; it stays in the list, to save again or throw away. */
    fun stopSaving(item: Unsaved) = RecordingFinisher.stop(item.id)

    /**
     * Puts [item] back in line to be saved, after the steps an earlier try finished; the recording
     * service then has to be told to carry on.
     */
    fun saveAgain(context: Context, item: Unsaved) {
        val folder = RecordingFiles.recording(context, item.id)
        RecordingFinisher.again(folder)
        // The game's own frames are in the folder already: nothing is asked of the game again.
        RecordingFiles.addJob(context, item.id, RecordingFinisher.game(folder), emptyList())
    }

    /** Throws away what is left of [item], one waiting its turn included. */
    fun removeUnsaved(context: Context, item: Unsaved) {
        RecordingFinisher.stop(item.id)
        RecordingFiles.removeJob(context, item.id)
        RecordingFiles.recording(context, item.id).deleteRecursively()
    }

    fun load(context: Context): List<Clip> {
        val history = RecordingHistory.all(context).associateBy { it.uri.toString() }
        val clips = LinkedHashMap<String, Clip>()
        val chosen = RecorderConfig.values(context)[RecorderSettings.FOLDER_KEY].orEmpty()
        runCatching { defaultFolder(context) }.onFailure { Log.w(TAG, "The recordings folder could not be read", it) }.getOrNull()?.forEach { clips[it.uri.toString()] = it }
        if (chosen.isNotEmpty()) runCatching { chosenFolder(context, chosen) }.onFailure { Log.w(TAG, "The chosen folder could not be read", it) }.getOrNull()?.forEach { clips[it.uri.toString()] = it }
        // Saved by the app somewhere the two folders do not show, while it still can be read.
        for (entry in history.values) {
            if (clips.containsKey(entry.uri.toString())) continue
            single(context, entry.uri, entry.name)?.let { clips[it.uri.toString()] = it }
        }
        return clips.values.filter { stillThere(context, it.uri) }.map { clip ->
            val processing = history[clip.uri.toString()]?.processingMs ?: -1L
            if (processing == clip.processingMs) clip else Clip(clip.uri, clip.name, clip.sizeBytes, clip.durationMs, clip.width, clip.height, clip.dateMs, clip.inChosenFolder, processing, clip.location)
        }.sortedByDescending { it.dateMs }
    }

    // Android's media store can go on naming a video that a file manager deleted past it; opening the
    // video tells. Any other refusal is not proof that it is gone.
    private fun stillThere(context: Context, uri: Uri): Boolean = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.close()
        true
    } catch (gone: FileNotFoundException) {
        false
    } catch (other: Exception) {
        Log.w(TAG, "A recording could not be opened", other)
        true
    }

    private fun defaultFolder(context: Context): List<Clip> {
        val relative = context.getString(R.string.recorder_folder_default)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            @Suppress("DEPRECATION")
            val folder = File(Environment.getExternalStorageDirectory(), relative)
            return folder.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".mp4", ignoreCase = true) }.map { file ->
                val (duration, width, height) = measure(context, Uri.fromFile(file))
                Clip(Uri.fromFile(file), file.nameWithoutExtension, file.length(), duration, width, height, file.lastModified(), false, -1L, relative)
            }
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val columns = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DATE_ADDED,
        )
        // Android keeps the folder with a slash at its end.
        val selection = "${MediaStore.Video.Media.RELATIVE_PATH} = ? AND ${MediaStore.Video.Media.IS_PENDING} = 0"
        val clips = ArrayList<Clip>()
        context.contentResolver.query(collection, columns, selection, arrayOf("$relative/"), null)?.use { rows ->
            while (rows.moveToNext()) {
                val uri = ContentUris.withAppendedId(collection, rows.getLong(0))
                clips += Clip(
                    uri,
                    rows.getString(1).orEmpty().removeSuffix(".mp4"),
                    rows.getLong(2),
                    rows.getLong(3),
                    rows.getInt(4),
                    rows.getInt(5),
                    rows.getLong(6) * 1000,
                    false,
                    -1L,
                    relative,
                )
            }
        }
        return clips
    }

    private fun chosenFolder(context: Context, tree: String): List<Clip> {
        val treeUri = Uri.parse(tree)
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
        val columns = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
        )
        val location = Uri.decode(treeUri.lastPathSegment.orEmpty()).substringAfter(':')
        val clips = ArrayList<Clip>()
        context.contentResolver.query(children, columns, null, null, null)?.use { rows ->
            while (rows.moveToNext()) {
                if (rows.getString(4)?.startsWith("video/") != true) continue
                val uri = DocumentsContract.buildDocumentUriUsingTree(treeUri, rows.getString(0))
                val (duration, width, height) = measure(context, uri)
                clips += Clip(uri, rows.getString(1).orEmpty().removeSuffix(".mp4"), rows.getLong(2), duration, width, height, rows.getLong(3), true, -1L, location)
            }
        }
        return clips
    }

    // One video the app saved, where neither folder shows it; null once it is gone.
    private fun single(context: Context, uri: Uri, name: String): Clip? = runCatching {
        var size = 0L
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use {
            // No row: the video is gone. Android still answers, with an empty list.
            if (!it.moveToFirst()) return null
            size = it.getLong(0)
        } ?: return null
        val (duration, width, height) = measure(context, uri)
        Clip(uri, name, size, duration, width, height, 0L, false, -1L, "")
    }.getOrNull()

    // Its length in ms, and its picture's size.
    private fun measure(context: Context, uri: Uri): Triple<Long, Int, Int> = retrieve(context, uri) { reader ->
        Triple(
            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0,
            reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0,
        )
    } ?: Triple(0L, 0, 0)

    fun details(context: Context, clip: Clip): Details? = retrieve(context, clip.uri) { reader ->
        val frames = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull() ?: 0L else 0L
        val captured = reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull() ?: 0f
        val rate = if (frames > 0 && clip.durationMs > 0) frames * 1000f / clip.durationMs else captured
        Details(rate, reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull() ?: 0L, reader.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE))
    }

    fun thumbnail(context: Context, clip: Clip): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching { return context.contentResolver.loadThumbnail(clip.uri, Size(THUMBNAIL_WIDTH, THUMBNAIL_HEIGHT), null) }
        }
        return retrieve(context, clip.uri) { it.getFrameAtTime(0) }
    }

    private fun <T> retrieve(context: Context, uri: Uri, read: (MediaMetadataRetriever) -> T): T? {
        val reader = MediaMetadataRetriever()
        return try {
            reader.setDataSource(context, uri)
            read(reader)
        } catch (error: Exception) {
            null
        } finally {
            runCatching { reader.release() }
        }
    }

    /** What deleting and renaming return: done, or Android's question to the person first. */
    sealed interface Change {
        object Done : Change
        object Failed : Change
        class Ask(val question: IntentSender) : Change
    }

    /**
     * Deletes [clips]. Those the app saved before it was installed again are no longer its own:
     * Android asks the person about them, and [Change.Ask] holds its question.
     */
    fun delete(context: Context, clips: List<Clip>): Change {
        val notOurs = ArrayList<Uri>()
        var failed = false
        for (clip in clips) {
            val removed = runCatching {
                when {
                    clip.uri.scheme == "file" -> File(clip.uri.path!!).delete()
                    DocumentsContract.isDocumentUri(context, clip.uri) -> DocumentsContract.deleteDocument(context.contentResolver, clip.uri)
                    // Nothing deleted means it is already gone, which is what was asked.
                    else -> context.contentResolver.delete(clip.uri, null, null) >= 0
                }
            }
            if (removed.getOrNull() == true) {
                RecordingHistory.forget(context, clip.uri)
            } else if (removed.exceptionOrNull() is SecurityException) {
                notOurs += clip.uri
            } else {
                failed = true
            }
        }
        if (notOurs.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            notOurs.forEach { RecordingHistory.forget(context, it) }
            return Change.Ask(MediaStore.createDeleteRequest(context.contentResolver, notOurs).intentSender)
        }
        if (notOurs.isNotEmpty() && Build.VERSION.SDK_INT == Build.VERSION_CODES.Q) {
            val ask = runCatching { context.contentResolver.delete(notOurs.first(), null, null) }.exceptionOrNull() as? RecoverableSecurityException
            if (ask != null) return Change.Ask(ask.userAction.actionIntent.intentSender)
        }
        return if (failed || notOurs.isNotEmpty()) Change.Failed else Change.Done
    }

    /** Renames [clip] to [name] (without .mp4); Android asks first about a video that is no longer the app's own. */
    fun rename(context: Context, clip: Clip, name: String): Change {
        val clean = name.trim().replace(Regex("[\\\\/:*?\"<>|]"), "_").removeSuffix(".mp4")
        if (clean.isEmpty()) return Change.Failed
        val fileName = "$clean.mp4"
        return runCatching {
            when {
                clip.uri.scheme == "file" -> {
                    val file = File(clip.uri.path!!)
                    val moved = File(file.parentFile, fileName)
                    if (!file.renameTo(moved)) return Change.Failed
                    RecordingHistory.moved(context, clip.uri, Uri.fromFile(moved), clean)
                }
                DocumentsContract.isDocumentUri(context, clip.uri) -> {
                    val moved = DocumentsContract.renameDocument(context.contentResolver, clip.uri, fileName) ?: return Change.Failed
                    RecordingHistory.moved(context, clip.uri, moved, clean)
                }
                else -> {
                    val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, fileName) }
                    if (context.contentResolver.update(clip.uri, values, null, null) <= 0) return Change.Failed
                    RecordingHistory.moved(context, clip.uri, clip.uri, clean)
                }
            }
            Change.Done
        }.getOrElse { error ->
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && error is SecurityException ->
                    Change.Ask(MediaStore.createWriteRequest(context.contentResolver, listOf(clip.uri)).intentSender)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && error is RecoverableSecurityException ->
                    Change.Ask(error.userAction.actionIntent.intentSender)
                else -> {
                    Log.w(TAG, "The recording could not be renamed", error)
                    Change.Failed
                }
            }
        }
    }

    /** Android's share sheet for [clips]. */
    fun share(context: Context, clips: List<Clip>): Intent {
        val uris = ArrayList(clips.map { shareable(context, it.uri) })
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris.first())
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        }
        send.type = RecordingOutput.MIME
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    // A file's own path cannot be handed to another app: its place in Android's media store can.
    private fun shareable(context: Context, uri: Uri): Uri {
        if (uri.scheme != "file") return uri
        val path = uri.path ?: return uri
        @Suppress("DEPRECATION")
        context.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, arrayOf(MediaStore.Video.Media._ID), "${MediaStore.Video.Media.DATA} = ?", arrayOf(path), null)?.use { rows ->
            if (rows.moveToFirst()) return ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, rows.getLong(0))
        }
        return uri
    }
}
