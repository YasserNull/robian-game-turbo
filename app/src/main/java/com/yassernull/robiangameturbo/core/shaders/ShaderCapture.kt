// The shaders a game saved while Capture was on (engine/shaderdump), and the zip Export makes of them
package com.yassernull.robiangameturbo.core.shaders

import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.managers.RootShell
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A saved file: its [path] in the zip, such as gles/source/<hash>.fragment.glsl. */
internal data class CapturedFile(val path: String, val bytes: Long)

/** One place with captured shaders. Calls may block: make them off the main thread. */
internal interface CapturedFolder {
    fun files(): List<CapturedFile>

    /** Gives the content of each of [files] in turn. */
    fun read(files: List<CapturedFile>, each: (CapturedFile, InputStream) -> Unit)

    /** Deletes the shaders, not their folders or the index: a running game has these open and goes on saving. */
    fun clear()
}

/** Only what the engine names a file: these go into a root command and into a zip. Not one still being written (.tmp). */
private val CAPTURED = Regex("(gles|vulkan)/[a-z_]{1,32}/[0-9a-f]{16}(\\.[a-z0-9_]{1,24}){1,2}|index\\.tsv")

/** One line per file; its first line names the columns. */
private const val INDEX = "index.tsv"

private fun isCaptured(path: String) = CAPTURED.matches(path) && !path.endsWith(".tmp")

internal class LocalCaptured(private val folder: File) : CapturedFolder {
    override fun files() = folder.walkTopDown().filter(File::isFile).map { CapturedFile(it.relativeTo(folder).invariantSeparatorsPath, it.length()) }.filter { isCaptured(it.path) }.toList()

    override fun read(files: List<CapturedFile>, each: (CapturedFile, InputStream) -> Unit) = files.forEach { file -> File(folder, file.path).inputStream().use { each(file, it) } }

    override fun clear() = folder.walkBottomUp().filter(File::isFile).forEach { file ->
        if (file == File(folder, INDEX)) file.writeText(file.useLines { it.firstOrNull() }?.plus("\n").orEmpty()) else file.delete()
    }
}

/** The files of a game the module runs. They are its own, so root reads them; [cache] is a folder of the app's. */
internal class RootCaptured(packageName: String, user: Int, private val cache: File) : CapturedFolder {
    private val folder = "/data/user/$user/$packageName/files/robian/shaders"

    init {
        require(packageName.matches(Regex("[A-Za-z0-9_.]+"))) { "Not a package name: $packageName" }
    }

    override fun files(): List<CapturedFile> {
        val lines = RootShell.run("(cd '$folder' 2>/dev/null && find . -type f -exec stat -c '%s %n' {} +)")?.out.orEmpty()
        return lines.mapNotNull { line ->
            val path = line.substringAfter(' ').removePrefix("./")
            line.substringBefore(' ').toLongOrNull()?.takeIf { isCaptured(path) }?.let { CapturedFile(path, it) }
        }
    }

    override fun read(files: List<CapturedFile>, each: (CapturedFile, InputStream) -> Unit) {
        val (index, shaders) = files.partition { it.path == INDEX }
        val batches = ArrayList<MutableList<CapturedFile>>()
        for (file in shaders) {
            val last = batches.lastOrNull()?.takeIf { it.size < BATCH && it.sumOf(CapturedFile::bytes) + file.bytes <= BATCH_BYTES }
            last?.add(file) ?: batches.add(mutableListOf(file))
        }
        // Through a file of the app's own: the shell gives lines, not bytes, and a command for each of thousands takes minutes.
        val copy = File.createTempFile("shaders", null, cache)
        try {
            for (batch in batches) {
                cat(batch, copy)
                if (copy.length() != batch.sumOf(CapturedFile::bytes)) throw IOException("The shaders of $folder changed while they were read")
                copy.inputStream().buffered().use { input ->
                    batch.forEach { file ->
                        val part = Part(input, file.bytes)
                        each(file, part)
                        part.finish()
                    }
                }
            }
            // Alone: a running game adds to it at any time.
            index.forEach { file ->
                cat(listOf(file), copy)
                copy.inputStream().use { each(file, it) }
            }
        } finally {
            copy.delete()
        }
    }

    private fun cat(files: List<CapturedFile>, to: File) {
        val done = RootShell.run("(cd '$folder' && cat ${files.joinToString(" ") { "'${it.path}'" }} > '${to.path}')")
        if (done?.isSuccess != true) throw IOException("Root cannot read the shaders of $folder")
    }

    override fun clear() {
        RootShell.run("(cd '$folder' && find . -type f ! -name $INDEX -exec rm -f {} + && [ -f $INDEX ] && first=\"$(head -n 1 $INDEX)\" && echo \"\$first\" > $INDEX)")
    }

    /** The next [left] bytes of [input], which stays open. */
    private class Part(private val input: InputStream, private var left: Long) : InputStream() {
        /** The next file starts after this one, however much of it was read. */
        fun finish() {
            val rest = ByteArray(1 shl 13)
            while (read(rest) > 0) Unit
        }

        override fun read(): Int = if (left <= 0) -1 else input.read().also { if (it >= 0) left-- }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (left <= 0) return -1
            return input.read(buffer, offset, minOf(length.toLong(), left).toInt()).also { if (it > 0) left -= it }
        }
    }

    private companion object {
        const val BATCH = 250
        const val BATCH_BYTES = 32L shl 20
    }
}

/** The shaders of one game in all their [places]: the virtual environment and the module keep them in one each. */
internal class ShaderCapture(private val packageName: String, private val places: List<CapturedFolder>) {
    fun files(): List<CapturedFile> = places.flatMap { it.files() }.filter { it.path != INDEX }.distinctBy { it.path }

    fun clear() = places.forEach { it.clear() }

    /** Writes a zip with every file, and a manifest to make a mod of it. Returns how many shaders it has. */
    fun export(to: OutputStream): Int {
        val written = HashSet<String>()
        val index = ArrayList<String>()
        ZipOutputStream(to.buffered()).use { zip ->
            for (place in places) {
                val files = place.files().filter { it.path == INDEX || written.add(it.path) }
                place.read(files) { file, input ->
                    if (file.path == INDEX) {
                        index += input.reader().readLines()
                    } else {
                        zip.putNextEntry(ZipEntry(file.path))
                        input.copyTo(zip)
                        zip.closeEntry()
                    }
                }
            }
            if (written.isEmpty()) throw ShaderException(R.string.shader_error_nothing)
            zip.text(INDEX, index.distinct().joinToString("\n", postfix = "\n"))
            zip.text(ShaderMod.MANIFEST, template())
        }
        return written.size
    }

    private fun ZipOutputStream.text(name: String, text: String) {
        putNextEntry(ZipEntry(name))
        write(text.toByteArray())
        closeEntry()
    }

    private fun template(): String {
        val fields = listOf("format" to ShaderMod.FORMAT, "id" to "my-mod", "name" to "My mod", "author" to "Me", "version" to "1.0", "description" to "", "license" to "", "source" to "", "package" to packageName, "patches" to JSONArray())
        // By hand: JSONObject keeps no order, and an author reads this.
        return fields.joinToString(",\n", "{\n", "\n}\n") { (key, value) -> "  ${JSONObject.quote(key)}: ${if (value is String) JSONObject.quote(value) else value}" }
    }
}
