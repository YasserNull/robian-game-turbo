package com.yassernull.robiangameturbo.core.recorder

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.yassernull.robiangameturbo.R
import java.io.File
import java.io.IOException

/**
 * Where a finished video goes: the folder the user picked (a document tree), or Movies/Robian Game
 * Turbo, through MediaStore from Android 10, so it shows in the gallery.
 */
internal class RecordingOutput private constructor(
    private val context: Context,
    val uri: Uri?,
    private val file: File?,
    val descriptor: ParcelFileDescriptor,
    private val pending: Boolean,
) {
    /** Done: the video shows in the gallery. */
    fun publish() {
        runCatching { descriptor.close() }
        if (pending && uri != null) {
            context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        }
        file?.let { MediaScannerConnection.scanFile(context, arrayOf(it.path), arrayOf(MIME), null) }
    }

    /** Failed: what was written goes. */
    fun discard() {
        runCatching { descriptor.close() }
        runCatching {
            when {
                file != null -> file.delete()
                pending && uri != null -> context.contentResolver.delete(uri, null, null)
                uri != null -> DocumentsContract.deleteDocument(context.contentResolver, uri)
            }
        }
    }

    companion object {
        const val MIME = "video/mp4"

        /** A new video named [name] (without its extension); [tree] is the picked folder or empty. */
        fun create(context: Context, tree: String, name: String): RecordingOutput {
            val resolver = context.contentResolver
            val fileName = name.replace(Regex("[\\\\/:*?\"<>|]"), "_") + ".mp4"
            if (tree.isNotEmpty()) {
                runCatching {
                    val treeUri = Uri.parse(tree)
                    val parent = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
                    val uri = DocumentsContract.createDocument(resolver, parent, MIME, fileName) ?: throw IOException("createDocument")
                    val descriptor = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("openFileDescriptor")
                    return RecordingOutput(context, uri, null, descriptor, pending = false)
                }
                // The folder is gone or no longer allowed: the default folder takes the video.
            }
            val relative = context.getString(R.string.recorder_folder_default)
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, MIME)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, relative)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values) ?: throw IOException("MediaStore insert")
                val descriptor = resolver.openFileDescriptor(uri, "rw") ?: throw IOException("openFileDescriptor")
                return RecordingOutput(context, uri, null, descriptor, pending = true)
            }
            // Before Android 10: the same folder as a file, which needs the storage permission.
            @Suppress("DEPRECATION")
            val folder = File(Environment.getExternalStorageDirectory(), relative)
            if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot make ${folder.path}")
            val file = File(folder, fileName)
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
            return RecordingOutput(context, Uri.fromFile(file), file, descriptor, pending = false)
        }
    }
}
