// The picture the floating icon shows instead of the app's own, chosen from the user's files
package com.yassernull.robiangameturbo.ui.menu

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Rect
import android.net.Uri
import java.io.File

/**
 * Kept in the app's private files (a patched game's own, there), as a square PNG of [SIDE] pixels;
 * the icon cuts it to a circle. None: the app's own icon.
 */
internal object MenuIcon {
    private const val FILE = "menu_icon.png"
    private const val SIDE = 192

    /** More than a picture of [SIDE] pixels ever takes: another app's bytes are refused past it. */
    const val MOST_BYTES = 512 * 1024

    fun read(context: Context): Bitmap? = file(context).takeIf { it.isFile }?.let { BitmapFactory.decodeFile(it.path) }

    fun bytes(context: Context): ByteArray? = file(context).takeIf { it.isFile && it.length() in 1..MOST_BYTES }?.readBytes()

    /** The middle square of [picture], made [SIDE] pixels. */
    fun keep(context: Context, picture: Bitmap): Boolean {
        val side = minOf(picture.width, picture.height)
        if (side <= 0) return false
        val square = Bitmap.createBitmap(SIDE, SIDE, Bitmap.Config.ARGB_8888)
        val left = (picture.width - side) / 2
        val top = (picture.height - side) / 2
        Canvas(square).drawBitmap(picture, Rect(left, top, left + side, top + side), Rect(0, 0, SIDE, SIDE), null)
        return write(context) { square.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Bytes kept elsewhere (by the app, for a patched game): only a picture is taken. */
    fun keepBytes(context: Context, bytes: ByteArray): Boolean {
        if (bytes.isEmpty() || bytes.size > MOST_BYTES) return false
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false
        return write(context) { it.write(bytes); true }
    }

    fun drop(context: Context) {
        file(context).delete()
    }

    /** The picture at [uri], read no larger than needed. */
    fun decode(resolver: ContentResolver, uri: Uri): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SIDE) sample *= 2
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
    }.getOrNull()

    private fun file(context: Context) = File(context.filesDir, FILE)

    // Whole or not at all: an icon half written would not show.
    private fun write(context: Context, fill: (java.io.OutputStream) -> Boolean): Boolean {
        val target = file(context)
        val part = File(target.path + ".part")
        val written = runCatching { target.parentFile?.mkdirs(); part.outputStream().use(fill) }.getOrDefault(false)
        if (!written || !part.renameTo(target)) {
            part.delete()
            return false
        }
        return true
    }
}
