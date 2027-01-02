package com.yassernull.robiangameturbo.core.patch

import com.yassernull.robiangameturbo.R
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

// The games come from the tests of tools/apk_patch, and so does what they have to become.
private const val FIXTURES = """
import sys
from pathlib import Path
import apkzip, axml, patch_apk
from test_patch import manifest

out = Path(sys.argv[1])
games = {
    "plain": manifest(True, [""]),
    "utf16": manifest(False, ["", ":game", ":game", ":web"], has_code=False),
    "utf8": manifest(True, ["", ":game", "other"], has_code=False),
    "split": manifest(True, ["", ":map"], split="config.arm64_v8a"),
    "maps": manifest(True, ["", ":map"], split="maps"),
    "needy": manifest(True, [""], extra=[("meta-data", {"name": "com.android.vending.splits.required", "value": True})]),
    "many": manifest(True, [f":p{i}" for i in range(patch_apk.MOST_PROCESSES)]),
}
factory = axml.Manifest(games["utf8"])
factory.set_text(factory.first("manifest/application"), "appComponentFactory", ".Parts")
games["factory"] = factory.pack()
asked = axml.Manifest(games["utf16"])
asked.add_element(asked.first("manifest"), "uses-permission", {"name": patch_apk.OVERLAY})
games["asked"] = asked.pack()
for name, raw in games.items():
    (out / name).write_bytes(raw)
    if name != "many":
        extra = [axml.Manifest(games["maps"])] if name == "plain" else []
        (out / (name + ".patched")).write_bytes(patch_apk.patch_manifest(raw, extra)[0])
        (out / (name + ".updated")).write_bytes(patch_apk.update_manifest(raw))
        (out / (name + ".factory")).write_text(patch_apk.own_factory(axml.Manifest(raw)), "utf-8")
"""

private const val ADD_FILES = """
import sys
from pathlib import Path
import apkzip
files = {"AndroidManifest.xml": b"new", "classes2.dex": b"dex", "lib/arm64-v8a/libx.so": b"\x7fELF" * 9}
apkzip.add_files(Path(sys.argv[1]), Path(sys.argv[2]), files)
"""

class GamePatcherTest {
    @get:Rule val folder = TemporaryFolder()
    private lateinit var games: File
    private val alive = {}

    @Before
    fun makeGames() {
        games = folder.newFolder("games")
        python(FIXTURES, games.path)
    }

    private fun python(script: String, vararg arguments: String) {
        val tool = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "tools/apk_patch") }.first { it.isDirectory }
        val process = ProcessBuilder("python3", "-B", "-c", script, *arguments).directory(tool).redirectErrorStream(true).start()
        val printed = process.inputStream.bufferedReader().readText()
        assertEquals(printed, 0, process.waitFor())
    }

    private fun raw(name: String) = File(games, name).readBytes()

    private fun zip(name: String, files: Map<String, ByteArray>, method: Int = ZipEntry.DEFLATED): File {
        val file = File(folder.root, name)
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.setComment("note")
            files.forEach { (path, data) ->
                zip.putNextEntry(
                    ZipEntry(path).also {
                        it.method = method
                        if (method == ZipEntry.STORED) {
                            it.size = data.size.toLong()
                            it.crc = Payload.of(data).crc
                        }
                    },
                )
                zip.write(data)
                zip.closeEntry()
            }
        }
        return file
    }

    private fun refusal(work: () -> Unit): Int? = try {
        work()
        null
    } catch (error: PatchException) {
        error.reason
    }

    private fun app() = zip(
        "app.apk",
        mapOf(
            "AndroidManifest.xml" to byteArrayOf(1),
            "resources.arsc" to ByteArray(9),
            "classes.dex" to ByteArray(5000) { it.toByte() },
            "assets/config.json" to byteArrayOf(2),
            "assets/patch/classes.dex" to byteArrayOf(3),
            "lib/arm64-v8a/libblackbox.so" to byteArrayOf(4),
            "lib/arm64-v8a/libandroidx.graphics.path.so" to byteArrayOf(5),
        ),
    )

    private fun patch(game: File, key: ApkKey?): PatchedGame = GamePatcher(PatchParts({ "dex".toByteArray() }, { it.toByteArray() }, app()), folder.newFolder(), alive) {}.patch(game, key)

    @Test
    fun manifestsAreThoseOfTheTool() {
        for (name in listOf("plain", "utf16", "utf8", "split", "maps", "needy", "factory", "asked")) {
            assertArrayEquals(name, raw(name), BinaryManifest(raw(name)).pack())
            val splits = if (name == "plain") listOf(BinaryManifest(raw("maps"))) else emptyList()
            assertArrayEquals(name, raw("$name.patched"), GamePatcher.patchManifest(raw(name), splits))
            assertArrayEquals(name, raw("$name.updated"), GamePatcher.updateManifest(raw(name)))
            assertNull(name, GamePatcher.updateManifest(raw("$name.patched")))
            assertEquals(File(games, "$name.factory").readText(), GamePatcher.ownFactory(BinaryManifest(raw(name))))
        }
        assertEquals(R.string.patch_error_processes, refusal { GamePatcher.patchManifest(raw("many"), emptyList()) })
    }

    @Test
    fun damagedManifestsAreRefused() {
        val whole = raw("utf8")
        for (size in listOf(8, 40, whole.size / 2, whole.size - 1)) assertEquals(R.string.patch_error_manifest, refusal { BinaryManifest(whole.copyOf(size)) })
        assertEquals(R.string.patch_error_manifest, refusal { BinaryManifest(ByteArray(64)) })
    }

    @Test
    fun archivesAreThoseOfTheTool() {
        val files = mapOf("AndroidManifest.xml" to ByteArray(150) { 7 }, "assets/\u0644.bin" to ByteArray(9000) { it.toByte() }, "META-INF/CERT.RSA" to byteArrayOf(1), "META-INF/services/x" to byteArrayOf(2))
        for (method in listOf(ZipEntry.DEFLATED, ZipEntry.STORED)) {
            val source = zip("a.apk", files, method)
            val (ours, theirs) = File(folder.root, "ours.apk") to File(folder.root, "theirs.apk")
            val added = linkedMapOf("AndroidManifest.xml" to "new", "classes2.dex" to "dex", "lib/arm64-v8a/libx.so" to "\u007fELF".repeat(9)).mapValues { Payload.of(it.value.toByteArray()) }
            ApkZip.addFiles(source, ours, added, alive)
            python(ADD_FILES, source.path, theirs.path)
            assertArrayEquals(theirs.readBytes(), ours.readBytes())
        }
    }

    @Test
    fun aGameIsPatchedAndSigned() {
        val game = zip("game.apk", mapOf("AndroidManifest.xml" to raw("factory"), "classes.dex" to byteArrayOf(1), "lib/armeabi-v7a/libgame.so" to byteArrayOf(2)))
        val file = File(folder.root, "key")
        val key = ApkKey.of(file)
        assertEquals("the key is kept", key.digest, ApkKey.of(file).digest)
        val done = patch(game, key)
        assertEquals("com.example.\u0644\u0639\u0628\u0629", done.packageName)
        val saved = File(folder.root, "saved.apk")
        saved.outputStream().use { done.save(it, alive) }
        val result = com.android.apksig.ApkVerifier.Builder(saved).build().verify()
        assertTrue(result.errors.toString(), result.isVerified && result.isVerifiedUsingV2Scheme && result.isVerifiedUsingV3Scheme)
        assertEquals(listOf(key.certificate), result.signerCertificates)
        ZipFile(saved).use { apk ->
            fun read(name: String) = apk.getInputStream(apk.getEntry(name)).readBytes()
            assertArrayEquals(raw("factory.patched"), read("AndroidManifest.xml"))
            assertEquals("dex", String(read("classes2.dex")))
            assertEquals("armeabi-v7a", String(read("lib/armeabi-v7a/librobian_embed.so")))
            assertNull(apk.getEntry("lib/arm64-v8a/librobian_embed.so"))
            val (factory, version) = String(read("assets/robian/built")).lines()
            assertEquals("com.example.\u0644\u0639\u0628\u0629.Parts", factory)
            assertEquals(16, version.length)
            val menu = ZipInputStream(GZIPInputStream(read("assets/robian/menu.gz").inputStream())).use { zip -> generateSequence { zip.nextEntry }.map { it.name }.toList() }
            assertEquals(listOf("AndroidManifest.xml", "assets/config.json", "classes.dex", "lib/arm64-v8a/libandroidx.graphics.path.so", "resources.arsc"), menu)
        }
    }

    @Test
    fun withoutAKeyTheGameStaysUnsigned() {
        val done = patch(zip("game.apk", mapOf("AndroidManifest.xml" to raw("plain"), "META-INF/MANIFEST.MF" to byteArrayOf(1))), null)
        val names = ZipDirectory(done.sets.single().base.file).records.map { it.name }
        assertFalse(names.any(ApkZip::isSignature))
        assertFalse(com.android.apksig.ApkVerifier.Builder(done.sets.single().base.file).setMinCheckedPlatformVersion(26).build().verify().isVerified)
    }

    @Test
    fun aSplitGameKeepsItsParts() {
        val base = zip("base.apk", mapOf("AndroidManifest.xml" to raw("needy"))).readBytes()
        val split = zip("split.apk", mapOf("AndroidManifest.xml" to raw("split"), "lib/arm64-v8a/libgame.so" to byteArrayOf(1))).readBytes()
        val bundle = zip("game.xapk", mapOf("manifest.json" to "{}".toByteArray(), "base.apk" to base, "config.APK" to split, "Android/obb/main.obb" to ByteArray(999) { 3 }))
        val before = ZipFile(bundle).use { it.entries().asSequence().map(ZipEntry::getName).toList() }
        val key = ApkKey.of(File(folder.root, "key"))
        val done = patch(bundle, key)
        val saved = File(folder.root, "saved.xapk")
        saved.outputStream().use { done.save(it, alive) }
        ZipFile(saved).use { zip ->
            assertEquals(before, zip.entries().asSequence().map(ZipEntry::getName).toList())
            assertArrayEquals(ByteArray(999) { 3 }, zip.getInputStream(zip.getEntry("Android/obb/main.obb")).readBytes())
            val parts = listOf("base.apk", "config.APK").map { name -> File(folder.root, "out-$name").also { it.writeBytes(zip.getInputStream(zip.getEntry(name)).readBytes()) } }
            for (part in parts) assertEquals(listOf(key.certificate), com.android.apksig.ApkVerifier.Builder(part).setMinCheckedPlatformVersion(26).build().verify().signerCertificates)
            val (first, second) = parts.map { file -> ZipDirectory(file).records.map { it.name } }
            assertTrue("assets/robian/menu.gz" in first && "lib/arm64-v8a/librobian_embed.so" !in first)
            assertTrue("assets/robian/menu.gz" !in second && "lib/arm64-v8a/librobian_embed.so" in second)
        }
    }

    @Test
    fun gamesItCannotPatchAreRefused() {
        fun game(manifest: String, vararg names: String) = zip("x.apk", mapOf("AndroidManifest.xml" to raw(manifest)) + names.associateWith { byteArrayOf(1) })
        assertEquals(R.string.patch_error_already, refusal { patch(game("plain", "lib/arm64-v8a/librobian_embed.so"), null) })
        assertEquals(R.string.patch_error_abi, refusal { patch(game("plain", "lib/x86/libgame.so"), null) })
        assertEquals(R.string.patch_error_one_part, refusal { patch(game("needy"), null) })
        assertEquals(R.string.patch_error_one_part, refusal { patch(game("split"), null) })
        assertEquals(R.string.patch_error_not_apk, refusal { patch(zip("y.zip", mapOf("a.txt" to byteArrayOf(1))), null) })
        assertEquals(R.string.patch_error_not_apk, refusal { patch(File(folder.root, "z.apk").also { it.writeText("no archive at all") }, null) })
    }
}
