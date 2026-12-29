// A file of a mod's passes/ folder: a shader over the whole picture, with lines that say when it draws and in what
package com.yassernull.robiangameturbo.core.shaders

import com.yassernull.robiangameturbo.R

/** [world] without the game's interface, otherwise the end of the frame. [output] is null for one that changes the picture. */
internal data class ShaderPass(
    val name: String,
    val world: Boolean,
    val output: String?,
    /** Up to 4 that part of the picture's, above that pixels. */
    val size: Pair<Double, Double>,
    val format: String,
    val mipmaps: Boolean,
    /** A setting's id and the values it draws at; no values: while it is on. */
    val setting: Pair<String, List<String>>?,
    val text: String,
) {
    companion object {
        /** What can follow robian_Pass_ and robian_Texture_: GLSL keeps two underscores for itself. */
        val NAME = Regex("[A-Za-z](?!.*__)[A-Za-z0-9_]{0,31}")
        private val FORMATS = setOf("rgba8", "rgb10a2", "r8", "rg8", "rgba16f", "rg16f", "r16f", "r11g11b10f")
        private val MAIN = Regex("""\bvoid\s+main\s*\(""")

        /** The settings the pass [text] is on with. */
        fun asks(text: String): List<String> = ShaderText.lines(text).mapNotNull(ShaderText.DIRECTIVE::matchEntire).filter { it.groupValues[1] == "when" }.map { it.groupValues[2].substringBefore(' ') }

        /** Reads [file] of the mod [id], which has [settings]; [texts] are the files it can include, by path. */
        fun parse(id: String, file: String, texts: Map<String, String>, settings: List<ShaderControl.Value>): ShaderPass {
            val lines = ShaderText.lines(texts.getValue(file))
            val said = HashMap<String, List<String>>()

            fun wrong(line: Int): Nothing = throw ShaderException(R.string.shader_error_line, file, line + 1, lines[line].trim())
            lines.forEachIndexed { line, text ->
                val (what, value) = ShaderText.DIRECTIVE.matchEntire(text)?.destructured ?: return@forEachIndexed
                val words = value.split(Regex("\\s+")).filter(String::isNotEmpty)
                val right = when (what) {
                    "at" -> words.size == 1 && words[0] in setOf("world", "frame")
                    "output" -> words.size == 1 && NAME.matches(words[0])
                    "size" -> words.size in 1..2 && words.all { it.toDoubleOrNull()?.let { side -> side > 0 && side <= 4096 } == true }
                    "format" -> words.size == 1 && words[0] in FORMATS
                    "mipmaps" -> words.isEmpty()
                    "when" -> words.isNotEmpty() && settings.any { it.id == words[0] && words.drop(1).all { value -> has(it, value) } }
                    else -> false
                }
                if (!right || said.put(what, words) != null) wrong(line)
            }
            val output = said["output"]?.single()
            // The picture has a size and a format already.
            if (output == null) {
                lines.indexOfFirst { line -> ShaderText.DIRECTIVE.matchEntire(line)?.let { it.groupValues[1] in setOf("size", "format", "mipmaps") } == true }.takeIf { it >= 0 }?.let(::wrong)
            }
            val text = ShaderText(id, texts).of(file, lines.map { if (ShaderText.DIRECTIVE.matches(it)) "" else it }, 0)
            if (!MAIN.containsMatchIn(text)) wrong(0)
            val size = said["size"]?.map(String::toDouble) ?: listOf(1.0)
            return ShaderPass(
                name = file,
                world = said["at"]?.single() == "world",
                output = output,
                size = size.first() to size.last(),
                format = said["format"]?.single() ?: "rgba8",
                mipmaps = "mipmaps" in said,
                setting = said["when"]?.let { it.first() to it.drop(1) },
                text = text,
            )
        }

        private fun has(setting: ShaderControl.Value, value: String): Boolean = when (setting) {
            is ShaderControl.Checklist -> setting.options.any { it.id == value }
            else -> setting.fits(value)
        }
    }
}
