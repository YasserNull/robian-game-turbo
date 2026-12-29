// A file of a mod's patches/ folder: GLSL, with lines that say which shaders it is for and where it goes
package com.yassernull.robiangameturbo.core.shaders

import com.yassernull.robiangameturbo.R

/** One change of a [ShaderFile]: [kind] as the engine names it, [at] the words it looks for, null where it needs none. */
internal data class ShaderEdit(val kind: String, val at: String?, val text: String)

internal data class ShaderFile(val name: String, val stage: String, val contains: List<String>, val without: List<String>, val edits: List<ShaderEdit>) {
    companion object {
        /** Where the engine's lines about the driver's errors get a file and a line from (placeOf in engine/shadermods/edit.h). */
        private const val MARK = "//robian-line"
        private const val MOST_TEXT = 1 shl 20
        private const val MOST_EDITS = 256
        private const val DEEPEST = 16
        private val DIRECTIVE = Regex("""\s*//!\s*(\S+)\s*(.*?)\s*""")
        private val INCLUDE = Regex("""\s*#\s*include\s+"([^"]*)"\s*(//.*)?""")
        private val WORD = Regex("""\$?\$?\w+(\$\w+)?|\S""")
        private val NAME = Regex("""\$\$?(\w+)""")

        /** Reads [file] of the mod [id]; [texts] are the files it can include, by path. */
        fun parse(id: String, file: String, texts: Map<String, String>): ShaderFile = Reader(id, file, texts).read()

        /** Whether the engine can look for [pattern] (Pattern::parse in engine/shadermods/edit.cpp). */
        internal fun isPattern(pattern: String): Boolean {
            val words = WORD.findAll(pattern).map { it.value }.toList()
            val names = words.filter { '$' in it }
            // A $$name must end at something, and few of them keep the search short.
            if (words.isEmpty() || words.first().startsWith('$') || words.last().startsWith("$$")) return false
            return names.all { NAME.containsMatchIn(it) && !it.endsWith('$') } && names.count { it.startsWith("$$") } <= 2
        }
    }

    private class Reader(private val id: String, private val file: String, private val texts: Map<String, String>) {
        private val lines = texts.getValue(file).removePrefix("\uFEFF").replace("\r", "").split('\n')
        private var size = 0

        private fun wrong(line: Int): Nothing = throw ShaderException(R.string.shader_error_line, file, line + 1, lines[line].trim())

        fun read(): ShaderFile {
            var stage = "any"
            val contains = ArrayList<String>()
            val without = ArrayList<String>()
            val edits = ArrayList<ShaderEdit>()
            var at = 0
            while (at < lines.size) {
                val line = at++
                val (what, value) = DIRECTIVE.matchEntire(lines[line])?.destructured ?: run {
                    // Only a note may stand before the first change.
                    if (lines[line].isBlank() || lines[line].trimStart().startsWith("//")) return@run null
                    wrong(line)
                } ?: continue
                if (what in EDITS) {
                    if (edits.size == MOST_EDITS) wrong(line)
                    val end = next(at)
                    val withLine = if (what == "replace" && value.isEmpty()) end else -1
                    if (withLine >= 0) {
                        // The words to look for take more than a line: they stand between "replace" and "with".
                        if (directive(withLine)?.first != "with" || directive(withLine)?.second != "") wrong(line)
                        val last = next(withLine + 1)
                        edits += replace(line, lines.subList(at, withLine).joinToString("\n"), withLine + 1, last)
                        at = last
                    } else {
                        edits += edit(line, what, value, at, end)
                        at = end
                    }
                    continue
                }
                // What the file is for stands above its first change.
                if (edits.isNotEmpty()) wrong(line)
                when (what) {
                    "stage" -> stage = value.takeIf { it == "any" || it in ShaderMod.STAGES } ?: wrong(line)
                    "contains" -> contains += value.takeIf(::isPattern) ?: wrong(line)
                    "without" -> without += value.takeIf(::isPattern) ?: wrong(line)
                    else -> wrong(line)
                }
            }
            if (edits.isEmpty()) wrong(0)
            return ShaderFile(file, stage, contains, without, edits)
        }

        private fun directive(line: Int): Pair<String, String>? = lines.getOrNull(line)?.let(DIRECTIVE::matchEntire)?.let { it.groupValues[1] to it.groupValues[2] }

        /** The next line from [at] on that is a directive, or the end. */
        private fun next(at: Int): Int = (at until lines.size).firstOrNull { directive(it) != null } ?: lines.size

        private fun edit(line: Int, what: String, value: String, from: Int, to: Int): ShaderEdit = when {
            what == "wrap" -> {
                if (value != "main") wrong(line)
                val text = body(from, to)
                if (!Regex("""\bvoid\s+main\s*\(""").containsMatchIn(text)) wrong(line)
                ShaderEdit("wrap", null, text)
            }

            what == "replace" -> replace(line, value, from, to)

            value == "start" -> ShaderEdit("start", null, body(from, to))

            value == "before main" -> ShaderEdit("before-main", null, body(from, to))

            else -> {
                val (side, pattern) = value.split(Regex("\\s+"), 2).takeIf { it.size == 2 && (it[0] == "before" || it[0] == "after") } ?: wrong(line)
                if (!isPattern(pattern)) wrong(line)
                ShaderEdit(side, pattern, body(from, to).also { names(line, pattern, it) })
            }
        }

        // Without marks: it may stand in the middle of a line.
        private fun replace(line: Int, pattern: String, from: Int, to: Int): ShaderEdit {
            if (!isPattern(pattern)) wrong(line)
            (from until to).firstOrNull { INCLUDE.matches(lines[it]) }?.let(::wrong)
            val text = lines.subList(from, to).dropWhile(String::isBlank).dropLastWhile(String::isBlank).joinToString("\n")
            names(line, pattern, text)
            return ShaderEdit("replace", pattern.trim(), text)
        }

        /** GLSL has no $: every one in [text] must be a name of [pattern]. */
        private fun names(line: Int, pattern: String, text: String) {
            val known = NAME.findAll(pattern).map { it.groupValues[1] }.toSet()
            if (NAME.findAll(text).any { it.groupValues[1] !in known }) wrong(line)
        }

        private fun body(from: Int, to: Int): String = buildString {
            append("$MARK $file ${from + 1}\n")
            include(file, lines.subList(from, to), from, emptyList(), this)
            append(MARK)
        }

        /** Writes [content], [name]'s from line [first] on, with what it includes in it. */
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
                include(path, text.removePrefix("\uFEFF").replace("\r", "").trimEnd('\n').split('\n'), 0, open + path, out)
                out.append("#endif\n$MARK $name ${first + i + 2}\n")
                size += 200
            }
        }
    }
}

private val EDITS = setOf("wrap", "replace", "insert")
