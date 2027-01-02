// Puts the graphics engine and its in-game menu into a game's APK, on the phone. The same as tools/apk_patch/patch_apk.py
package com.yassernull.robiangameturbo.core.patch

import com.yassernull.robiangameturbo.R
import java.io.File
import java.io.OutputStream

private const val LIBRARY = "librobian_embed.so"
private const val PROVIDER = "robian.embed.BootstrapProvider"
private const val OTHER_PROVIDERS = "robian.embed.Processes\$P"
private const val MOST_PROCESSES = 16 // the main one and the classes of Processes.java
private const val FACTORY = "robian.embed.Components"
private const val MENU_SERVICE = "robian.embed.MenuService"
private const val MENU_PROCESS = ":robian_menu"
private const val PICK_FILE = "robian.embed.PickFileActivity"
private val INVISIBLE = Reference(0x01030010) // @android:style/Theme.Translucent.NoTitleBar
private const val OVERLAY = "android.permission.SYSTEM_ALERT_WINDOW"

// The app's package, which a game's menu reads settings shared by all games from.
internal const val APP = "com.yassernull.robiangameturbo"
private const val APPLICATION = "manifest/application"
private const val SPLITS_REQUIRED = "com.android.vending.splits.required"
private val ABIS = listOf("arm64-v8a", "armeabi-v7a")
private val NATIVE = Regex("lib/([^/]+)/[^/]+\\.so")
private val DEX = Regex("classes\\d*\\.dex")
private const val BUILT = "assets/robian/built"

/**
 * What every game gets. The app's build makes the first two (tools/apk_patch/build_parts.py); [app] is its own APK, with the
 * menu, and [appPackage] its package.
 */
internal class PatchParts(val dex: () -> ByteArray, val library: (abi: String) -> ByteArray, val app: File, val appPackage: String = APP)

internal enum class PatchStep(val title: Int) {
    COPYING(R.string.patch_step_copying),
    READING(R.string.patch_step_reading),
    WRITING(R.string.patch_step_writing),
    SIGNING(R.string.patch_step_signing),
    SAVING(R.string.patch_saving),
}

/** [parts] are the finished APKs by their names in [archive], which is null for a game that is one APK. */
internal class PatchedGame(val packageName: String, val sets: List<GameSet>, private val parts: Map<String, GamePart>, private val archive: File?, val key: ApkKey?) {
    /** Writes the game as a file of the kind it came in. */
    fun save(out: OutputStream, alive: () -> Unit) {
        if (archive == null) {
            sets.first().base.file.inputStream().use { it.copyWhile(out, alive) }
        } else {
            GameArchive.replace(archive, out, parts.mapValues { it.value.file }, alive)
        }
    }
}

/** A base APK and its splits. */
internal class GameSet(val base: GamePart, val splits: List<GamePart>) {
    val all get() = listOf(base) + splits
}

internal class GamePatcher(private val parts: PatchParts, private val work: File, private val alive: () -> Unit, private val step: (PatchStep) -> Unit) {
    /**
     * Patches [source], which goes, into files in [work]. Without a [key] they
     * stay unsigned. A game that already has the engine is refused, unless
     * [replaceEngine]: then its engine, menu and their files are replaced.
     */
    fun patch(source: File, key: ApkKey?, replaceEngine: Boolean = false): PatchedGame {
        step(PatchStep.READING)
        val inner = GameArchive.apks(source)
        val files = if (inner.isEmpty()) mapOf(source.name to source) else GameArchive.extract(source, inner, work, alive)
        val found = files.mapValues { GamePart.read(it.value) }
        val sets = sets(found)
        addEngine(sets, replaceEngine)
        // Android installs the parts of a game only when one key signed them all, so those that do not change are signed too.
        for (part in found.values) {
            step(PatchStep.WRITING)
            val unsigned = File(work, part.file.name + ".unsigned")
            ApkZip.addFiles(part.file, unsigned, part.files, alive)
            part.file.delete()
            part.file = unsigned
            if (key != null) {
                step(PatchStep.SIGNING)
                val signed = File(work, unsigned.name.removeSuffix(".unsigned") + ".signed")
                key.sign(unsigned, signed)
                unsigned.delete()
                part.file = signed
                alive()
            }
        }
        val manifest = sets.first().base.manifest
        return PatchedGame(manifest.textOf(manifest.first("manifest")!!, "package"), sets, found, source.takeIf { inner.isNotEmpty() }, key)
    }

    /** Fills in the files each part gets. */
    private fun addEngine(sets: List<GameSet>, replaceEngine: Boolean) {
        val places = sets.map { set ->
            inspect(set.all.flatMap { it.names }, set.base.manifest, set.splits.isNotEmpty(), replaceEngine)
            libraryPlaces(set)
        }
        // A game patched before keeps its manifest, which has the engine already, but for
        // what it lacks, and gets the new engine in the place of the old one.
        val earlier = sets.associateWith { set -> if (set.all.any { part -> part.names.any { it.substringAfterLast('/') == LIBRARY } }) EarlierEngine.of(set.base) else null }
        val menu = File(work, "menu.gz")
        val version = MenuPack.pack(parts.app, menu, alive)
        val packed = Payload.of(menu)
        val dex = Payload.of(parts.dex())
        for (set in sets) {
            val old = earlier[set]
            if (old == null) {
                val free = generateSequence(1) { it + 1 }.map { if (it == 1) "classes.dex" else "classes$it.dex" }.first { it !in set.base.names }
                set.base.files["AndroidManifest.xml"] = Payload.of(patchManifest(set.base.raw, set.splits.map { it.manifest }, parts.appPackage))
                set.base.files[free] = dex
            } else {
                set.base.files[old.dex] = dex
                updateManifest(set.base.raw, parts.appPackage)?.let { set.base.files["AndroidManifest.xml"] = Payload.of(it) }
            }
            set.base.files["assets/robian/menu.gz"] = packed
            // The game's own component factory, which the engine's passes on to: the
            // manifest of a game patched before names the engine's instead.
            val factory = old?.factory ?: ownFactory(set.base.manifest)
            set.base.files[BUILT] = Payload.of("$factory\n$version\n".toByteArray())
        }
        for (abi in ABIS) {
            val having = places.flatMap { it[abi].orEmpty() }
            if (having.isEmpty()) continue
            val library = Payload.of(parts.library(abi))
            having.forEach { it.files["lib/$abi/$LIBRARY"] = library }
        }
    }

    companion object {
        /** Each base with its splits. An archive keeps complete APKs and split ones in folders of their own. */
        fun sets(parts: Map<String, GamePart>): List<GameSet> = parts.entries.groupBy({ it.key.substringBeforeLast('/', "") }, { it.value }).values.flatMap { members ->
            val (bases, splits) = members.partition { it.split.isEmpty() }
            bases.map { GameSet(it, splits) }
        }.ifEmpty { throw PatchException(R.string.patch_error_one_part) }

        /** Refuses the games this cannot patch; one with the engine already, unless [replaceEngine]. */
        fun inspect(names: List<String>, manifest: BinaryManifest, hasSplits: Boolean, replaceEngine: Boolean = false) {
            if (!replaceEngine && names.any { it.substringAfterLast('/') == LIBRARY }) throw PatchException(R.string.patch_error_already)
            val top = manifest.first("manifest")
            if (top == null || manifest.first(APPLICATION) == null) throw PatchException(R.string.patch_error_manifest)
            if (hasSplits) return
            fun set(value: Any?) = value != null && value != 0 && value != ""
            val required = set(manifest.value(top, "isSplitRequired")) ||
                set(manifest.value(top, "requiredSplitTypes")) ||
                manifest.all("$APPLICATION/meta-data").any { manifest.value(it, "name") == SPLITS_REQUIRED && set(manifest.value(it, "value")) }
            if (required) throw PatchException(R.string.patch_error_one_part)
        }

        /** The game's own ABIs: one more would make Android pick it and miss the game's libraries. */
        fun chooseAbis(names: List<String>): List<String> {
            val own = names.mapNotNull { NATIVE.matchEntire(it)?.groupValues?.get(1) }.toSortedSet()
            if (own.isEmpty()) return ABIS.take(1)
            return ABIS.filter { it in own }.ifEmpty { throw PatchException(R.string.patch_error_abi, own.joinToString()) }
        }

        /**
         * The parts that get the engine's library, by ABI: beside the game's own libraries, so that a phone which gets
         * those gets it too. An archive may hold several variants of the split for an ABI.
         */
        fun libraryPlaces(set: GameSet): Map<String, List<GamePart>> = chooseAbis(set.all.flatMap { it.names }).associateWith { abi ->
            val having = set.all.filter { part -> part.names.any { it.startsWith("lib/$abi/") } }
            when {
                having.isEmpty() || set.base in having -> listOf(set.base)
                else -> having.filter { it.split == "config." + abi.replace('-', '_') }.ifEmpty { having.take(1) }
            }
        }

        /** The processes the game and its splits show activities in; "" is the application's own. */
        fun processes(manifest: BinaryManifest, splits: List<BinaryManifest>): List<String> {
            val own = manifest.textOf(manifest.first(APPLICATION)!!, "process").ifEmpty { manifest.textOf(manifest.first("manifest")!!, "package") }
            val others = (listOf(manifest) + splits).flatMap { part ->
                part.all("$APPLICATION/activity").map { part.textOf(it, "process") }
            }.filter { it.isNotEmpty() && it != own }
            val found = listOf("") + others.distinct()
            if (found.size > MOST_PROCESSES) throw PatchException(R.string.patch_error_processes)
            return found
        }

        /** The full name of the class the game has Android create its components with, or "". */
        fun ownFactory(manifest: BinaryManifest): String {
            val name = manifest.value(manifest.first(APPLICATION)!!, "appComponentFactory") ?: return ""
            if (name !is String) throw PatchException(R.string.patch_error_manifest)
            val packageName = manifest.textOf(manifest.first("manifest")!!, "package")
            return when {
                name.startsWith(".") -> packageName + name
                "." in name || name.isEmpty() -> name
                else -> "$packageName.$name"
            }
        }

        /**
         * Lets the menu see the app on Android 11 and later, where it reads and keeps the settings shared by all
         * games. False when the manifest has it already.
         */
        fun askForApp(manifest: BinaryManifest, app: String): Boolean {
            if (manifest.all("manifest/queries/package").any { manifest.value(it, "name") == app }) return false
            manifest.addElement(manifest.first("manifest")!!, "queries", emptyMap())
            manifest.addElement(manifest.all("manifest/queries").last(), "package", mapOf("name" to app))
            return true
        }

        /** The activity that opens the phone's file picker for the menu. False when the manifest has it already. */
        private fun addFilePicker(manifest: BinaryManifest): Boolean {
            if (manifest.all("$APPLICATION/activity").any { manifest.value(it, "name") == PICK_FILE }) return false
            manifest.addElement(manifest.first(APPLICATION)!!, "activity", mapOf("name" to PICK_FILE, "exported" to false, "process" to MENU_PROCESS, "theme" to INVISIBLE))
            return true
        }

        /** The manifest of a game patched before, with what a new engine needs besides; null if it has that already. */
        fun updateManifest(raw: ByteArray, app: String = APP): ByteArray? {
            val manifest = BinaryManifest(raw)
            val picker = addFilePicker(manifest)
            val asked = askForApp(manifest, app)
            return if (picker || asked) manifest.pack() else null
        }

        fun patchManifest(raw: ByteArray, splits: List<BinaryManifest>, app: String = APP): ByteArray {
            val manifest = BinaryManifest(raw)
            val packageName = manifest.textOf(manifest.first("manifest")!!, "package")
            val processes = processes(manifest, splits)
            manifest.setTrue(manifest.first(APPLICATION)!!, "hasCode")
            processes.forEachIndexed { number, process ->
                val attributes = mutableMapOf<String, Any>(
                    "name" to if (number == 0) PROVIDER else OTHER_PROVIDERS + number,
                    "exported" to false,
                    "authorities" to packageName + ".robian.embed" + if (number == 0) "" else number,
                    "initOrder" to 1000,
                )
                if (process.isNotEmpty()) attributes["process"] = process
                manifest.addElement(manifest.first(APPLICATION)!!, "provider", attributes)
            }
            manifest.addElement(manifest.first(APPLICATION)!!, "service", mapOf("name" to MENU_SERVICE, "exported" to false, "process" to MENU_PROCESS))
            addFilePicker(manifest)
            manifest.setText(manifest.first(APPLICATION)!!, "appComponentFactory", FACTORY)
            if (manifest.all("manifest/uses-permission").none { manifest.value(it, "name") == OVERLAY }) {
                manifest.addElement(manifest.first("manifest")!!, "uses-permission", mapOf("name" to OVERLAY))
            }
            askForApp(manifest, app)
            return manifest.pack()
        }
    }
}

/**
 * The engine a game was patched with before: the [dex] that holds it, and the
 * game's own component [factory] it recorded ("" when the game has none).
 */
internal class EarlierEngine(val dex: String, val factory: String) {
    companion object {
        private val CLASS = "L${PROVIDER.replace('.', '/')};".toByteArray()

        fun of(base: GamePart): EarlierEngine = openZip(base.file) { apk ->
            val built = apk.getEntry(BUILT)?.let { entry -> apk.getInputStream(entry).use { String(it.readBytes()) } }
                ?: throw PatchException(R.string.patch_error_replace)
            val dex = base.names.filter { DEX.matches(it) }.firstOrNull { name ->
                apk.getInputStream(apk.getEntry(name)).use { holds(it, CLASS) }
            } ?: throw PatchException(R.string.patch_error_replace)
            EarlierEngine(dex, built.lineSequence().firstOrNull().orEmpty().trim())
        }

        // Reads [input] in blocks that overlap by the length of [wanted], so a match across two is found.
        private fun holds(input: java.io.InputStream, wanted: ByteArray): Boolean {
            val block = ByteArray(1 shl 16)
            var kept = 0
            while (true) {
                val read = input.read(block, kept, block.size - kept)
                if (read < 0) return false
                val end = kept + read
                outer@ for (at in 0..end - wanted.size) {
                    for (i in wanted.indices) if (block[at + i] != wanted[i]) continue@outer
                    return true
                }
                kept = minOf(wanted.size - 1, end)
                System.arraycopy(block, end - kept, block, 0, kept)
            }
        }
    }
}
