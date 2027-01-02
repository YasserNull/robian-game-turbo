// A mod's own textures: pictures of its textures/ folder, as a shader samples them
package com.yassernull.robiangameturbo.core.shaders

/** RGBA, 4 bytes a pixel and not multiplied by the alpha, the top row first. */
internal class ShaderPicture(val width: Int, val height: Int, val pixels: ByteArray)

/** How shaders read it, from the manifest. */
internal data class ShaderTextureLook(val clamp: Boolean = false, val nearest: Boolean = false, val mipmaps: Boolean = false)

internal class ShaderTexture(val name: String, val look: ShaderTextureLook, val picture: ShaderPicture) {
    /** The lowest row first: the bottom of the picture is at y 0, as everything a shader samples. */
    val upright: ByteArray get() {
        val row = picture.width * 4
        return ByteArray(picture.pixels.size).also { out -> repeat(picture.height) { picture.pixels.copyInto(out, it * row, (picture.height - 1 - it) * row, (picture.height - it) * row) } }
    }

    companion object {
        /** The longest side, and all pixels of a mod together: they stay in the game's memory. */
        const val MOST_SIDE = 2048
        const val MOST_BYTES = 32 shl 20
    }
}
