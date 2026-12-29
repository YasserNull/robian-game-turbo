// A shader mod as its author describes it in manifest.json
package com.yassernull.robiangameturbo.core.shaders

import com.yassernull.robiangameturbo.R

/** A change to a part of the GLSL shaders it fits: those of [stage] that have all of [contains]. */
internal data class ShaderPatch(val stage: String, val contains: List<String>, val replace: List<Pair<String, String>>)

/** What the user sees of a mod, and its settings ([ShaderRow]). [source] is null when its author gave none. */
internal data class ShaderMod(
    val id: String,
    val name: String,
    val author: String,
    val version: String,
    val description: String,
    val license: String,
    val source: String?,
    val packageName: String,
    val patches: List<ShaderPatch> = emptyList(),
    val rows: List<ShaderRow> = emptyList(),
    /** By the names of its textures; those it says nothing of are not here. */
    val textures: Map<String, ShaderTextureLook> = emptyMap(),
) {
    /** Its settings, wherever they stand on its page. */
    val values: List<ShaderControl.Value> get() = ShaderControl.values(rows)

    companion object {
        const val MANIFEST = "manifest.json"
        const val CONFIG = "config.json"
        const val FORMAT = 1

        /** The stages of a GLSL shader, as the engine names them. */
        val STAGES = listOf("vertex", "fragment", "compute", "geometry", "tess_control", "tess_evaluation")

        // Also a file's name in three places, and a word of the game's settings.
        private val ID = Regex("[a-z0-9][a-z0-9._-]{0,63}")

        // The two sites whose pages show what a mod is; the host ends at the first slash, so nothing can hide in it.
        private val SOURCE = Regex("""https://(github|gitlab)\.com/[A-Za-z0-9._~\-]+(/[A-Za-z0-9._~\-]+)*/?""")

        /** The mod of these two files; [config] is null for one without settings. [asked] as in [ShaderControl.parse]. */
        fun parse(manifest: String, config: String?, asked: Set<String>? = emptySet()): ShaderMod {
            val fields = ShaderFields.parse(MANIFEST, manifest)
            if (fields.number("format") > FORMAT) throw ShaderException(R.string.shader_error_format)
            if (fields.number("format") != FORMAT.toDouble()) fields.wrong("format")
            return ShaderMod(
                id = fields.match("id", ID) ?: fields.wrong("id"),
                name = fields.text("name", 64).oneLine(),
                author = fields.text("author", 64).oneLine(),
                version = fields.text("version", 32).oneLine(),
                description = fields.text("description", 4000, ""),
                license = fields.text("license", 64, "").oneLine(),
                source = fields.text("source", 300, "").ifEmpty { null }?.also {
                    if (!SOURCE.matches(it)) throw ShaderException(R.string.shader_error_source, it)
                },
                packageName = fields.text("package", 255),
                patches = fields.objects("patches", 256).map(::patch),
                rows = config?.let { ShaderControl.parse(it, asked) }.orEmpty(),
                textures = textures(fields),
            )
        }

        private fun textures(fields: ShaderFields): Map<String, ShaderTextureLook> = fields.inside("textures").mapValues { (_, one) ->
            fun choice(key: String, usual: String, other: String) = when (one.text(key, 20, usual)) {
                usual -> false
                other -> true
                else -> one.wrong(key)
            }
            ShaderTextureLook(choice("wrap", "repeat", "clamp"), choice("filter", "linear", "nearest"), one.flag("mipmaps", false))
        }

        private fun patch(fields: ShaderFields): ShaderPatch {
            val stage = fields.text("stage", 20, "any")
            if (stage != "any" && stage !in STAGES) fields.wrong("stage")
            val replace = fields.objects("replace", 256).map { it.code("find").ifEmpty { it.wrong("find") } to it.code("with") }
            if (replace.isEmpty()) fields.wrong("replace")
            return ShaderPatch(stage, fields.codes("contains").onEach { if (it.isEmpty()) fields.wrong("contains") }, replace)
        }

        private fun String.oneLine() = replace('\n', ' ')
    }
}
