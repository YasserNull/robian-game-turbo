// Decoding the pictures of a mod
package com.yassernull.robiangameturbo.core.shaders

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.nio.ByteBuffer

/** The pixels of a png, jpg or webp for a shader. Null when it is none, or too large. */
internal fun decodeShaderPicture(bytes: ByteArray): ShaderPicture? {
    // Its size first: a small file can say that it is of any.
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    if (options.outWidth !in 1..ShaderTexture.MOST_SIDE || options.outHeight !in 1..ShaderTexture.MOST_SIDE) return null
    val bitmap = BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            // What a mask or a lookup table has where its alpha is 0 is still data.
            inPremultiplied = false
        },
    ) ?: return null
    val pixels = ByteBuffer.allocate(bitmap.width * bitmap.height * 4)
    val right = bitmap.config == Bitmap.Config.ARGB_8888 && bitmap.rowBytes == bitmap.width * 4
    if (right) bitmap.copyPixelsToBuffer(pixels)
    val picture = ShaderPicture(bitmap.width, bitmap.height, pixels.array())
    bitmap.recycle()
    return picture.takeIf { right }
}
