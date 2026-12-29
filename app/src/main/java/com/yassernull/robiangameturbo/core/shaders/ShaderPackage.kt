// A mod's zip: the only files it may hold, and nothing in it that is not a shader
package com.yassernull.robiangameturbo.core.shaders

import com.yassernull.robiangameturbo.R
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

/** A mod as it was read from its zip: [gles] and [spirv] are its shaders by the hash of the game's own, [files] its patches/ in their order. */
internal class ShaderPackage(
    val mod: ShaderMod,
    val manifest: String,
    val config: String?,
    val gles: Map<String, ByteArray>,
    val spirv: Map<String, ByteArray>,
    val files: List<ShaderFile> = emptyList(),
    val passes: List<ShaderPass> = emptyList(),
    val textures: List<ShaderTexture> = emptyList(),
    /** The pictures its settings page shows, by path. */
    val images: Map<String, ByteArray> = emptyMap(),
) {
    companion object {
        /** The most a zip may hold, packed or not: a whole export of a big game with some room. */
        const val MOST_BYTES = 512L shl 20
        private const val MOST_FILES = 50_000
        private const val MOST_SHADERS = 48 shl 20
        private const val MOST_TEXT = 2 shl 20
        private const val MOST_CODE_FILES = 512
        private const val PATCHES = "patches/"
        private const val PASSES = "passes/"
        private val CODE = Regex("(patches|passes|lib)(/[A-Za-z0-9_-][A-Za-z0-9._-]*)+\\.glsl")
        private val OWN = setOf("gles", "vulkan", "patches", "passes", "lib", "images", "textures")
        private val IMAGE = Regex("images/[^/]+")
        private val TEXTURE = Regex("textures/([^/]+)\\.(png|jpg|jpeg|webp)")
        private const val MOST_TEXTURE = 8 shl 20
        private const val MOST_IMAGE = 2 shl 20
        private const val MOST_IMAGES = 16 shl 20
        private val GLES = Regex("gles/source/([0-9a-f]{16})\\.(${(ShaderMod.STAGES + "unknown").joinToString("|")})\\.glsl")
        private val SPIRV = Regex("vulkan/spirv/([0-9a-f]{16})\\.spv")

        // What Export saves beside the shaders: a driver's own compiled code. It runs on one GPU with one driver
        // only, and cannot be checked, so it is never used, and refused when it is not the game's own any more.
        private val COMPILED = Regex("(?:gles/(?:shader_binary|program_binary)|vulkan/(?:shader_object|pipeline_binary|pipeline_cache))/([0-9a-f]{16})(?:\\.[0-9a-z]+)?\\.bin")

        // Files of a repository. They are not kept.
        private val DOCUMENT = Regex("(.*/)?(index\\.tsv|(README|LICENSE|LICENCE|COPYING|CHANGELOG)[^/]*|[^/]+\\.(md|txt|png|jpg|jpeg|webp|gif))|\\.git[^/]*(/.*)?", RegexOption.IGNORE_CASE)
        private val NATIVE = Regex(".*\\.(so|dex|jar|apk|apks|aar|odex|oat|elf|exe|dll|dylib|sh|py|js|lua)(\\..*)?", RegexOption.IGNORE_CASE)

        /** Reads a mod for [packageName], its textures with [decode]. Anything that is not as it must be is a [ShaderException]. */
        fun read(zip: File, packageName: String, decode: (ByteArray) -> ShaderPicture?): ShaderPackage {
            val files = Files()
            try {
                // From its table of contents, which a file cut short does not have.
                ZipFile(zip).use { open -> open.entries().asSequence().forEach { files.add(it, open) } }
            } catch (_: IOException) {
                throw ShaderException(R.string.shader_error_zip)
            } catch (_: IllegalArgumentException) {
                // A name that is not UTF-8.
                throw ShaderException(R.string.shader_error_zip)
            }
            if (files.count == 0) throw ShaderException(R.string.shader_error_zip)
            return files.toPackage(packageName, decode)
        }

        private fun decode(name: String, bytes: ByteArray): String = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: IOException) {
            throw ShaderException(R.string.shader_error_code, name)
        }

        /** Whole SPIR-V: instructions that end where the file does, with an entry point among them. */
        internal fun isSpirv(bytes: ByteArray): Boolean {
            if (bytes.size < 20 || bytes.size % 4 != 0) return false
            val words = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asIntBuffer()
            if (words.get(0) != 0x07230203) return false
            var at = 5
            var entries = 0
            while (at < words.limit()) {
                val length = words.get(at) ushr 16
                if (length == 0 || length > words.limit() - at) return false
                if (words.get(at) and 0xffff == 15 && length >= 4) ++entries
                at += length
            }
            return entries > 0
        }
    }

    private class Files {
        var count = 0
        private var total = 0L
        private var shaders = 0L
        private val gles = LinkedHashMap<String, ByteArray>()
        private val spirv = LinkedHashMap<String, ByteArray>()
        private val texts = HashMap<String, String>()
        private val images = HashMap<String, ByteArray>()
        private val textures = java.util.TreeMap<String, Pair<String, ByteArray>>()
        private val code = java.util.TreeMap<String, String>()
        private var folder: String? = null

        fun add(entry: ZipEntry, zip: ZipFile) {
            if (++count > MOST_FILES) throw ShaderException(R.string.shader_error_big)
            if (entry.isDirectory) return
            val full = entry.name.replace('\\', '/').removePrefix("./")
            // Seen in the wild from macOS: a shadow of every file.
            if (full.startsWith("__MACOSX/")) return
            val name = inFolder(full)
            val shader = GLES.matchEntire(name) ?: SPIRV.matchEntire(name)
            val compiled = COMPILED.matchEntire(name)
            when {
                name == ShaderMod.MANIFEST || name == ShaderMod.CONFIG -> {
                    if (texts.put(name, decode(name, read(zip, entry, MOST_TEXT, true).first)) != null) throw ShaderException(R.string.shader_error_file, name)
                }
                CODE.matches(name) -> addCode(name, read(zip, entry, MOST_TEXT, true).first)
                shader != null -> addShader(name, shader.groupValues[1], read(zip, entry, MOST_SHADERS, true))
                TEXTURE.matches(name) -> addTexture(name, TEXTURE.matchEntire(name)!!.groupValues[1], read(zip, entry, MOST_TEXTURE, true).first)
                IMAGE.matches(name) && DOCUMENT.matches(name) -> addImage(name, read(zip, entry, MOST_IMAGE, true).first)
                compiled != null -> if (read(zip, entry, Int.MAX_VALUE, false).second != compiled.groupValues[1]) throw ShaderException(R.string.shader_error_compiled, name)
                NATIVE.matches(name) -> throw ShaderException(R.string.shader_error_native, full)
                DOCUMENT.matches(name) -> Unit
                else -> throw ShaderException(R.string.shader_error_file, full)
            }
        }

        /** The name inside the one folder everything may be in: GitHub and GitLab make such zips. */
        private fun inFolder(full: String): String {
            if (folder == null) {
                val first = full.substringBefore('/', "")
                folder = if (first.isEmpty() || first in OWN) "" else "$first/"
            }
            val inside = folder.orEmpty()
            return if (inside.isNotEmpty() && full.startsWith(inside)) full.removePrefix(inside) else full
        }

        private fun addTexture(file: String, name: String, bytes: ByteArray) {
            // Its name is one in a shader, and there it has no ending.
            if (!ShaderPass.NAME.matches(name) || textures.put(name, file to bytes) != null) throw ShaderException(R.string.shader_error_file, file)
            if (textures.values.sumOf { it.second.size } > ShaderTexture.MOST_BYTES) throw ShaderException(R.string.shader_error_big)
        }

        private fun toTextures(mod: ShaderMod, decode: (ByteArray) -> ShaderPicture?): List<ShaderTexture> {
            mod.textures.keys.firstOrNull { it !in textures }?.let { throw ShaderException(R.string.shader_error_include, ShaderMod.MANIFEST, "textures/$it") }
            var size = 0L
            return textures.map { (name, file) ->
                val picture = decode(file.second) ?: throw ShaderException(R.string.shader_error_picture, file.first, ShaderTexture.MOST_SIDE)
                size += picture.pixels.size
                if (size > ShaderTexture.MOST_BYTES) throw ShaderException(R.string.shader_error_big)
                ShaderTexture(name, mod.textures[name] ?: ShaderTextureLook(), picture)
            }
        }

        private fun toPasses(mod: ShaderMod): List<ShaderPass> {
            val passes = code.keys.filter { it.startsWith(PASSES) }.map { ShaderPass.parse(mod.id, it, code, mod.values) }
            val outputs = passes.filter { it.output != null }
            outputs.firstOrNull { one -> outputs.first { it.output == one.output } !== one }?.let { throw ShaderException(R.string.shader_error_line, it.name, 1, "output ${it.output}") }
            return passes
        }

        private fun addImage(name: String, bytes: ByteArray) {
            images[name] = bytes
            if (images.values.sumOf { it.size } > MOST_IMAGES) throw ShaderException(R.string.shader_error_big)
        }

        private fun addCode(name: String, bytes: ByteArray) {
            shaders += bytes.size
            if (code.size == MOST_CODE_FILES || shaders > MOST_SHADERS) throw ShaderException(R.string.shader_error_big)
            val text = decode(name, bytes)
            if ('\u0000' in text) throw ShaderException(R.string.shader_error_code, name)
            if (code.put(name, text) != null) throw ShaderException(R.string.shader_error_file, name)
        }

        private fun addShader(name: String, hash: String, content: Pair<ByteArray, String>) {
            val (bytes, now) = content
            // The game's own, of an export: only what was edited is a change.
            if (now == hash) return
            shaders += bytes.size
            if (shaders > MOST_SHADERS) throw ShaderException(R.string.shader_error_big)
            val text = name.endsWith(".glsl")
            val right = if (text) bytes.isNotEmpty() && '\u0000' !in decode(name, bytes) else isSpirv(bytes)
            if (!right) throw ShaderException(R.string.shader_error_code, name)
            if ((if (text) gles else spirv).put(hash, bytes) != null) throw ShaderException(R.string.shader_error_file, name)
        }

        /** The bytes of an entry, when they are to be [kept], and their hash. */
        private fun read(zip: ZipFile, entry: ZipEntry, most: Int, kept: Boolean): Pair<ByteArray, String> {
            val hash = ShaderHash()
            val out = ByteArrayOutputStream()
            val crc = CRC32()
            val buffer = ByteArray(1 shl 16)
            var size = 0L
            zip.getInputStream(entry).use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    size += n
                    total += n
                    // What it says about its sizes is not trusted: a small zip can hold any amount.
                    if (size > most || total > MOST_BYTES) throw ShaderException(R.string.shader_error_big)
                    hash.add(buffer, n)
                    crc.update(buffer, 0, n)
                    if (kept) out.write(buffer, 0, n)
                }
            }
            if (crc.value != entry.crc) throw IOException("Broken: ${entry.name}")
            return out.toByteArray() to hash.toString()
        }

        fun toPackage(packageName: String, decode: (ByteArray) -> ShaderPicture?): ShaderPackage {
            val manifest = texts[ShaderMod.MANIFEST] ?: throw ShaderException(R.string.shader_error_manifest)
            val config = texts[ShaderMod.CONFIG]
            val mod = ShaderMod.parse(manifest, config, code.filterKeys { it.startsWith(PASSES) }.values.flatMap(ShaderPass::asks).toSet())
            val shown = ShaderControl.images(mod.rows).map { it.file }
            if (mod.packageName != packageName) throw ShaderException(R.string.shader_error_package, mod.packageName)
            val files = code.keys.filter { it.startsWith(PATCHES) }.map { ShaderFile.parse(mod.id, it, code) }
            val passes = toPasses(mod)
            if (gles.isEmpty() && spirv.isEmpty() && mod.patches.isEmpty() && files.isEmpty() && passes.isEmpty()) throw ShaderException(R.string.shader_error_empty)
            val pictures = toTextures(mod, decode)
            return ShaderPackage(mod, manifest, config, gles, spirv, files, passes, pictures, shown.associateWith { images[it] ?: throw ShaderException(R.string.shader_error_include, ShaderMod.CONFIG, it) })
        }
    }
}
