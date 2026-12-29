// Reading a mod's JSON: every value is checked as it is read, and a wrong one is named with its place in the file
package com.yassernull.robiangameturbo.core.shaders

import com.yassernull.robiangameturbo.R
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The object at [path] ("" for the whole) of [file]. */
internal class ShaderFields(private val json: JSONObject, private val file: String, private val path: String = "") {
    fun has(key: String): Boolean = json.has(key) && !json.isNull(key)

    /** The text of [key], without the characters that hide or turn text around it; [default] when it is left out. */
    fun text(key: String, max: Int, default: String? = null): String {
        if (!has(key) && default != null) return default
        val text = (json.opt(key) as? String ?: wrong(key)).filterNot { (it.isISOControl() && it != '\n') || it in TURNING }.trim()
        if (text.length > max || (text.isEmpty() && default == null)) wrong(key)
        return text
    }

    /** The text of [key], which must be all [pattern]; null when it is left out. */
    fun match(key: String, pattern: Regex): String? {
        if (!has(key)) return null
        return (json.opt(key) as? String)?.takeIf(pattern::matches) ?: wrong(key)
    }

    fun number(key: String, default: Double? = null): Double {
        if (!has(key) && default != null) return default
        return (json.opt(key) as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: wrong(key)
    }

    fun flag(key: String, default: Boolean? = null): Boolean {
        if (!has(key) && default != null) return default
        return json.opt(key) as? Boolean ?: wrong(key)
    }

    /** Code as it is written: a text, or a list of its lines. */
    fun code(key: String): String = codeOf(json.opt(key)) ?: wrong(key)

    /** A list of such texts, or one alone. */
    fun codes(key: String): List<String> {
        if (!has(key)) return emptyList()
        val list = json.opt(key) as? JSONArray ?: return listOf(code(key))
        return (0 until list.length()).map { codeOf(list.opt(it)) ?: wrong("$key[$it]") }
    }

    fun objects(key: String, max: Int): List<ShaderFields> {
        if (!has(key)) return emptyList()
        val list = json.opt(key) as? JSONArray ?: wrong(key)
        if (list.length() > max) wrong(key)
        return (0 until list.length()).map { ShaderFields(list.opt(it) as? JSONObject ?: wrong("$key[$it]"), file, place("$key[$it]")) }
    }

    /** What [key] holds, as JSON has it. */
    fun value(key: String): Any? = json.opt(key)

    /** What [key] holds by name, each value as JSON has it. */
    fun map(key: String): Map<String, Any> {
        val json = json.opt(key) as? JSONObject ?: wrong(key)
        return json.keys().asSequence().associateWith { json.get(it) }
    }

    /** The objects in the one of [key], by name. */
    fun inside(key: String): Map<String, ShaderFields> {
        if (!has(key)) return emptyMap()
        return map(key).mapValues { (name, value) -> ShaderFields(value as? JSONObject ?: wrong("$key.$name"), file, place("$key.$name")) }
    }

    fun wrong(key: String): Nothing = throw ShaderException(R.string.shader_error_field, file, place(key))

    private fun place(key: String) = if (path.isEmpty()) key else "$path.$key"

    private fun codeOf(value: Any?): String? = when (value) {
        is String -> value
        is JSONArray -> (0 until value.length()).map { value.opt(it) as? String ?: return null }.joinToString("\n")
        else -> null
    }

    companion object {
        /** Characters that show the text after them in another direction. */
        private val TURNING = ('\u202A'..'\u202E') + ('\u2066'..'\u2069')

        fun parse(file: String, text: String): ShaderFields = try {
            ShaderFields(JSONObject(text.removePrefix("\uFEFF")), file)
        } catch (e: JSONException) {
            throw ShaderException(R.string.shader_error_json, file, e.message.orEmpty())
        } catch (_: StackOverflowError) {
            // Brackets in brackets without end.
            throw ShaderException(R.string.shader_error_json, file, "")
        }
    }
}
