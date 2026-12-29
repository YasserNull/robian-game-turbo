// The GLSL files of a mod: their lines, and what they include
package com.yassernull.robiangameturbo.core.shaders

import com.yassernull.robiangameturbo.R

/** Puts together the code of one file of the mod [id]; [texts] are all of its files, by path. */
internal class ShaderText(private val id: String, private val texts: Map<String, String>) {
    private var size = 0

    /** [content], [name]'s lines from [first] on, with what they include in them, and marks that say where each is from. */
    fun of(name: String, content: List<String>, first: Int): String = buildString {
        append("$MARK $name ${first + 1}\n")
        include(name, content, first, emptyList(), this)
        append(MARK)
    }

    private fun include(name: String, content: List<String>, first: Int, open: List<String>, out: StringBuilder) {
        content.forEachIndexed { i, line ->
            val path = INCLUDE.matchEntire(line)?.groupValues?.get(1)
            if (path == null) {
                out.append(line).append('\n')
                size += line.length + 1
                if (size > MOST_TEXT) throw ShaderException(R.string.shader_error_big)
                return@forEachIndexed
            }
            val text = texts[path] ?: throw ShaderException(R.string.shader_error_include, "$name:${first + i + 1}", path)
            if (path in open || open.size == DEEPEST) throw ShaderException(R.string.shader_error_line, name, first + i + 1, line.trim())
            // Once in a shader, however many files of the mod include it. The hash: a path is no name in GLSL.
            val guard = "ROBIAN_INCLUDE_${ShaderHash.of("$id/$path".toByteArray())}"
            out.append("#ifndef $guard\n#define $guard\n$MARK $path 1\n")
            include(path, lines(text.trimEnd('\n', '\r')), 0, open + path, out)
            out.append("#endif\n$MARK $name ${first + i + 2}\n")
            size += 200
        }
    }

    companion object {
        /** Where the engine's lines about the driver's errors get a file and a line from (placeOf in engine/shadermods/edit.h). */
        private const val MARK = "//robian-line"
        private const val MOST_TEXT = 1 shl 20
        private const val DEEPEST = 16
        val DIRECTIVE = Regex("""\s*//!\s*(\S+)\s*(.*?)\s*""")
        val INCLUDE = Regex("""\s*#\s*include\s+"([^"]*)"\s*(//.*)?""")

        fun lines(text: String): List<String> = text.removePrefix("\uFEFF").replace("\r", "").split('\n')
    }
}
