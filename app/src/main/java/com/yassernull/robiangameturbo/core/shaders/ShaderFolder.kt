// A game's shader mods and captured shaders, beside its settings file
package com.yassernull.robiangameturbo.core.shaders

import com.yassernull.robiangameturbo.R
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * The folder shaders/<package> next to the game's settings:
 *
 *     mods/<id>/manifest.json, config.json,
 *         images/                            what the app shows
 *     plans/<id>                             what the engine reads (startFromFile in engine/launch_settings.cpp,
 *                                            giveShaderMods in module/native/src/settings.cpp)
 *     captured/                              the shaders the game saved (engine/shaderdump)
 *     shaders.log                            the details log (engine/shadermods/journal.h)
 *
 * Calls may block: make them off the main thread.
 */
internal class ShaderFolder(settings: File, private val packageName: String) {
    private val folder = File(settings.parentFile, "shaders/$packageName")
    private val mods = File(folder, "mods")
    private val plans = File(folder, "plans")
    val captured = File(folder, "captured")
    val log = File(folder, "shaders.log")

    /** The mods added to the game, by name. One whose files are broken is left out. */
    fun list(): List<ShaderMod> = mods.listFiles().orEmpty().filter { File(plans, it.name).isFile }.mapNotNull { one ->
        runCatching {
            ShaderMod.parse(File(one, ShaderMod.MANIFEST).readText(), File(one, ShaderMod.CONFIG).takeIf(File::isFile)?.readText(), asked = null).takeIf { it.id == one.name }
        }.getOrNull()
    }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    /** Adds the mod of a zip, or puts it in the place of the one with its id. [decode] reads its textures. */
    fun add(zip: InputStream, decode: (ByteArray) -> ShaderPicture?): ShaderMod {
        make(plans)
        val copy = File(folder, ".import.zip")
        val read = try {
            copy(zip, copy)
            ShaderPackage.read(copy, packageName, decode)
        } finally {
            copy.delete()
        }
        val id = read.mod.id
        // Whole or not at all: a running game may read the plan at any time.
        val plan = File(plans, ".$id.new")
        try {
            plan.outputStream().use { file -> file.buffered().also { ShaderPlan.write(read, it) }.flush() }
            val texts = File(mods, ".$id.new")
            texts.deleteRecursively()
            make(texts)
            File(texts, ShaderMod.MANIFEST).writeText(read.manifest)
            read.config?.let { File(texts, ShaderMod.CONFIG).writeText(it) }
            read.images.forEach { (path, bytes) ->
                val image = File(texts, path)
                make(image.parentFile!!)
                image.writeBytes(bytes)
            }
            val place = File(mods, id)
            place.deleteRecursively()
            move(texts, place)
            move(plan, File(plans, id))
        } finally {
            plan.delete()
        }
        return read.mod
    }

    /** A picture of the settings page of [mod]. */
    fun image(mod: ShaderMod, image: ShaderControl.Image): File = File(File(mods, mod.id), image.file)

    fun remove(id: String) {
        File(plans, id).delete()
        File(mods, id).deleteRecursively()
    }

    private fun copy(zip: InputStream, to: File) = to.outputStream().use { out ->
        val buffer = ByteArray(1 shl 16)
        var size = 0L
        while (true) {
            val n = zip.read(buffer)
            if (n < 0) break
            size += n
            if (size > ShaderPackage.MOST_BYTES) throw ShaderException(R.string.shader_error_big)
            out.write(buffer, 0, n)
        }
    }

    private fun make(folder: File) {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("Cannot make $folder")
    }

    private fun move(from: File, to: File) {
        if (!from.renameTo(to)) throw IOException("Cannot make $to")
    }
}
