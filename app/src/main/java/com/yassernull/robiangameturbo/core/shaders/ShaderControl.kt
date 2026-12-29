// The settings a mod's author made for it in config.json, and what each changes in the shaders
package com.yassernull.robiangameturbo.core.shaders

import org.json.JSONArray
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Where a setting's value goes: a [uniform], which a running game follows; a macro ([define]) or a SPIR-V
 * specialization [constant], which are part of a shader when the game loads it.
 */
internal data class ShaderTarget(val uniform: String? = null, val define: String? = null, val constant: Int? = null) {
    val atStart: Boolean get() = define != null || constant != null
}

/** One of a list. [define] is the macro it is, for a checklist. */
internal data class ShaderOption(val id: String, val title: String, val value: String, val define: String? = null)

/** What a [ShaderControl.Presets] offers: values for other settings. */
internal data class ShaderPreset(val title: String, val set: Map<String, String>)

/** A row of a page, which is there while each setting of [showIf] has one of its values. */
internal data class ShaderRow(val control: ShaderControl, val showIf: Map<ShaderControl.Value, List<String>> = emptyMap()) {
    /** [valueOf] a setting is what it is set to. */
    fun shown(valueOf: (ShaderControl.Value) -> String): Boolean = showIf.all { (control, wanted) ->
        val value = valueOf(control)
        if (control is ShaderControl.Checklist) control.chosen(value).any { it in wanted } else value in wanted
    }
}

/** One row of a mod's settings page. */
internal sealed interface ShaderControl {
    val title: String

    /** A row with a value, saved as text without spaces. */
    sealed interface Value : ShaderControl {
        val id: String
        val note: String
        val target: ShaderTarget
        val default: String

        /** Whether some of it is only read as the game starts. */
        val atStart: Boolean get() = target.atStart

        /** Whether [text] is a value of it. */
        fun fits(text: String): Boolean
    }

    data class Heading(override val title: String) : ShaderControl

    /** A paragraph. */
    data class Text(override val title: String) : ShaderControl

    data object Divider : ShaderControl {
        override val title = ""
    }

    /** A picture out of the zip, [title] below it when there is one. */
    data class Image(override val title: String, val file: String) : ShaderControl

    /** Rows that fold away under their title. */
    data class Group(override val title: String, val note: String, val open: Boolean, val rows: List<ShaderRow>) : ShaderControl

    data class Toggle(override val id: String, override val title: String, override val note: String, override val target: ShaderTarget, override val default: String) : Value {
        override fun fits(text: String) = text == "true" || text == "false"
    }

    /** One number, on a slider or [typed]; [unit] is shown after it. */
    data class Slider(
        override val id: String,
        override val title: String,
        override val note: String,
        override val target: ShaderTarget,
        override val default: String,
        val min: Double,
        val max: Double,
        val step: Double,
        val whole: Boolean,
        val unit: String = "",
        val typed: Boolean = false,
    ) : Value {
        override fun fits(text: String) = text.toDoubleOrNull()?.let { it in min..max } == true

        /** The value nearest to [position] that the slider stops at. */
        fun at(position: Double): String = plain((min + Math.round((position - min) / step) * step).coerceIn(min, max))

        /** What someone typed as a value, null when it is none. */
        fun typed(text: String): String? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it in min..max && (!whole || it % 1.0 == 0.0) }?.let(::plain)
    }

    /** Two numbers: the ends of a part of min to max, or a [point] of a square, x from the left and y from below. */
    data class Pair(
        override val id: String,
        override val title: String,
        override val note: String,
        override val target: ShaderTarget,
        override val default: String,
        val min: Double,
        val max: Double,
        val step: Double,
        val point: Boolean,
    ) : Value {
        override fun fits(text: String) = numbers(text)?.let { (a, b) -> a in min..max && b in min..max && (point || a <= b) } == true

        fun at(first: Double, second: Double): String = listOf(first, second).joinToString(",") { plain((min + Math.round((it - min) / step) * step).coerceIn(min, max)) }

        fun numbers(text: String): List<Double>? = text.split(',').mapNotNull { it.toDoubleOrNull() }.takeIf { it.size == 2 && text.count { char -> char == ',' } == 1 }
    }

    enum class Look { MENU, SEGMENTS, LIST }

    /** One of [options], in a menu, on buttons side by side or in a list. */
    data class Dropdown(
        override val id: String,
        override val title: String,
        override val note: String,
        override val target: ShaderTarget,
        override val default: String,
        val options: List<ShaderOption>,
        val look: Look = Look.MENU,
    ) : Value {
        override fun fits(text: String) = options.any { it.id == text }
    }

    /** Any number of [options]: their ids with commas, or [NONE]. */
    data class Checklist(
        override val id: String,
        override val title: String,
        override val note: String,
        override val target: ShaderTarget,
        override val default: String,
        val options: List<ShaderOption>,
    ) : Value {
        override val atStart: Boolean get() = target.atStart || options.any { it.define != null }

        override fun fits(text: String) = chosen(text).let { ids -> ids.distinct().size == ids.size && ids.all { id -> options.any { it.id == id } } }

        fun chosen(text: String): List<String> = if (text == NONE) emptyList() else text.split(',')

        /** [ids] as a value, in the order of the options. */
        fun of(ids: Collection<String>): String = options.map { it.id }.filter { it in ids }.joinToString(",").ifEmpty { NONE }
    }

    /** RRGGBB for a vec3 of 0 to 1, or RRGGBBAA for a vec4 when it can be see-through. */
    data class Color(
        override val id: String,
        override val title: String,
        override val note: String,
        override val target: ShaderTarget,
        override val default: String,
        val alpha: Boolean = false,
    ) : Value {
        override fun fits(text: String) = COLOR.matches(text) && text.length == if (alpha) 8 else 6
    }

    /** Gives other settings the values in [set]. */
    data class Button(override val title: String, val note: String, val set: Map<String, String>) : ShaderControl

    /** Several such buttons in one menu, which shows the one that the settings are at. */
    data class Presets(override val title: String, val note: String, val options: List<ShaderPreset>) : ShaderControl

    companion object {
        private const val MOST = 200
        private const val MOST_OPTIONS = 64
        private const val MOST_SEGMENTS = 5

        // A uniform's float tells every sum of as many bits apart.
        private const val MOST_CHECKED = 24
        private val ID = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
        private val OPTION = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,31}")
        private val COLOR = Regex("([0-9a-f]{2}){3,4}")
        private val NUMBER = Regex("""-?\d{1,9}(\.\d{1,9})?""")
        private const val NAME = "[A-Za-z_][A-Za-z0-9_]{0,63}"
        private val UNIFORM = Regex("(?!gl_)$NAME")
        private val MACRO = Regex("(?!gl_)$NAME")
        private val IMAGE = Regex("images/[A-Za-z0-9_-][A-Za-z0-9._-]{0,63}\\.(png|jpg|jpeg|webp)")
        private val DEFINE = Regex("(?!gl_)$NAME(\\($NAME(, ?$NAME)*\\))?")

        /** The value of a checklist with nothing chosen. */
        const val NONE = "-"

        /**
         * The rows of config.json. A mistake anywhere is a [ShaderException]: the author sees it on the first import.
         * [asked] are the settings that something else of the mod asks for by their ids, null when nobody knows.
         */
        fun parse(config: String, asked: Set<String>? = emptySet()): List<ShaderRow> {
            val rows = ShaderFields.parse(ShaderMod.CONFIG, config).objects("settings", MOST)
            val all = rows + rows.filter { type(it) == "group" }.flatMap { it.objects("settings", MOST) }
            if (all.size > MOST) rows.last().wrong("type")
            val values = LinkedHashMap<String, Value>()
            for (fields in all) {
                val value = value(fields, type(fields)) ?: continue
                if (values.put(value.id, value) != null) fields.wrong("id")
                // One that changes nothing is a name left out or misspelled.
                val used = value.target != ShaderTarget() || (value is Checklist && value.options.any { it.define != null })
                if (!used && asked != null && value.id !in asked) fields.wrong("uniform")
            }
            // What names a setting after the settings: they may stand below it.
            return rows.map { row(it, values, false) }
        }

        /** The value rows of a page, those in groups too. */
        fun values(rows: List<ShaderRow>): List<Value> = rows.flatMap { (control) -> if (control is Group) values(control.rows) else listOfNotNull(control as? Value) }

        /** The pictures of a page. */
        fun images(rows: List<ShaderRow>): List<Image> = rows.flatMap { (control) -> if (control is Group) images(control.rows) else listOfNotNull(control as? Image) }

        private fun type(fields: ShaderFields) = fields.text("type", 20)

        private fun row(fields: ShaderFields, values: Map<String, Value>, inside: Boolean): ShaderRow {
            val control = when (type(fields)) {
                "heading" -> Heading(title(fields))
                "text" -> Text(fields.text("text", 2000))
                "divider" -> Divider
                "image" -> Image(fields.text("title", 200, ""), fields.match("image", IMAGE) ?: fields.wrong("image"))
                "button" -> Button(title(fields), note(fields), changes(fields, values))
                "presets" -> presets(fields, values)
                "group" -> {
                    // One in another would leave no room for its rows in the menu.
                    if (inside) fields.wrong("type")
                    Group(title(fields), note(fields), fields.flag("open", false), fields.objects("settings", MOST).ifEmpty { fields.wrong("settings") }.map { row(it, values, true) })
                }

                else -> values[fields.text("id", 32)] ?: fields.wrong("type")
            }
            return ShaderRow(control, if (fields.has("showIf")) condition(fields, values, control) else emptyMap())
        }

        private fun condition(fields: ShaderFields, values: Map<String, Value>, of: ShaderControl): Map<Value, List<String>> = fields.map("showIf").entries.associate { (id, given) ->
            val control = values[id]?.takeIf { it != of } ?: fields.wrong("showIf.$id")
            val wanted = (given as? JSONArray)?.let { list -> (0 until list.length()).map(list::get) } ?: listOf(given)
            control to wanted.map { one -> saved(control, one)?.takeIf(control::fits) ?: fields.wrong("showIf.$id") }.ifEmpty { fields.wrong("showIf.$id") }
        }

        private fun presets(fields: ShaderFields, values: Map<String, Value>): Presets {
            val options = fields.objects("options", MOST_OPTIONS).map { ShaderPreset(title(it), changes(it, values)) }
            if (options.isEmpty()) fields.wrong("options")
            return Presets(title(fields), note(fields), options)
        }

        /** [number] as it is saved: 0.35, 2. */
        fun plain(number: Double): String {
            val rounded = BigDecimal(number).setScale(6, RoundingMode.HALF_EVEN)
            return if (rounded.signum() == 0) "0" else rounded.stripTrailingZeros().toPlainString()
        }

        private fun title(fields: ShaderFields) = fields.text("title", 64).replace('\n', ' ')

        private fun note(fields: ShaderFields) = fields.text("description", 200, "")

        private fun value(fields: ShaderFields, type: String): Value? {
            if (type in setOf("heading", "text", "divider", "image", "button", "presets", "group")) return null
            if (type !in setOf("toggle", "slider", "number", "range", "point", "dropdown", "segments", "radio", "checklist", "color")) fields.wrong("type")
            val id = fields.match("id", ID) ?: fields.wrong("id")
            val title = title(fields)
            val note = note(fields)
            val target = target(fields)
            val made = when (type) {
                "toggle" -> Toggle(id, title, note, target, fields.flag("default").toString())
                "slider", "number" -> slider(fields, id, title, note, target, type == "number")
                "range", "point" -> pair(fields, id, title, note, target, type == "point")
                "dropdown" -> choice(fields, id, title, note, target, Look.MENU)
                "segments" -> choice(fields, id, title, note, target, Look.SEGMENTS)
                "radio" -> choice(fields, id, title, note, target, Look.LIST)
                "checklist" -> checklist(fields, id, title, note, target)
                else -> Color(id, title, note, target, fields.text("default", 9).removePrefix("#").lowercase(), fields.flag("alpha", false))
            }
            if ((made is Color || made is Pair) && target.constant != null) fields.wrong("constant")
            if (!made.fits(made.default)) fields.wrong("default")
            return made
        }

        private fun target(fields: ShaderFields): ShaderTarget {
            val constant = if (fields.has("constant")) fields.number("constant") else null
            if (constant != null && (constant < 0 || constant > Int.MAX_VALUE || constant % 1.0 != 0.0)) fields.wrong("constant")
            val target = ShaderTarget(fields.match("uniform", UNIFORM), fields.match("define", DEFINE), constant?.toInt())
            return target
        }

        private fun slider(fields: ShaderFields, id: String, title: String, note: String, target: ShaderTarget, typed: Boolean): Slider {
            val min = fields.number("min")
            val max = fields.number("max")
            val whole = fields.flag("whole", false)
            val usual = when {
                whole -> 1.0
                typed -> 0.000001
                else -> (max - min) / 100
            }
            val step = step(fields, min, max, usual)
            val default = fields.number("default")
            for ((key, number) in listOf("min" to min, "max" to max, "step" to step, "default" to default)) if (whole && number % 1.0 != 0.0) fields.wrong(key)
            return Slider(id, title, note, target, plain(default), min, max, step, whole, fields.text("unit", 12, ""), typed)
        }

        /** The step of a setting from [min] to [max], all three in their limits. */
        private fun step(fields: ShaderFields, min: Double, max: Double, usual: Double): Double {
            // More is past what a uniform's float tells apart, and what a value's text holds.
            if (min < -LIMIT || min > LIMIT) fields.wrong("min")
            if (max <= min || max > LIMIT) fields.wrong("max")
            return fields.number("step", usual).also { if (it < 0.000001 || it > max - min) fields.wrong("step") }
        }

        private fun pair(fields: ShaderFields, id: String, title: String, note: String, target: ShaderTarget, point: Boolean): Pair {
            val min = fields.number("min")
            val max = fields.number("max")
            val step = step(fields, min, max, (max - min) / 100)
            return Pair(id, title, note, target, numbers(fields.value("default")) ?: fields.wrong("default"), min, max, step, point)
        }

        /** The text of a list of two numbers. */
        private fun numbers(given: Any?): String? = (given as? JSONArray)?.takeIf { it.length() == 2 }?.let { list -> (0..1).map { plain((list.get(it) as? Number ?: return null).toDouble()) }.joinToString(",") }

        private fun choice(fields: ShaderFields, id: String, title: String, note: String, target: ShaderTarget, look: Look): Dropdown {
            val options = fields.objects("options", MOST_OPTIONS).map { option ->
                val name = option.match("id", OPTION) ?: option.wrong("id")
                val value = option.text("value", 1000, name)
                val numbers = value.split(',').map { NUMBER.matches(it.trim()) }
                // One line: it stands in a #define.
                if ('\n' in value || value.isEmpty()) option.wrong("value")
                if (target.uniform != null && (numbers.size > 4 || false in numbers)) option.wrong("value")
                if (target.constant != null && numbers != listOf(true)) option.wrong("value")
                ShaderOption(name, title(option), value)
            }
            if (options.isEmpty() || options.distinctBy { it.id }.size != options.size || (look == Look.SEGMENTS && options.size > MOST_SEGMENTS)) fields.wrong("options")
            return Dropdown(id, title, note, target, fields.text("default", 32), options, look)
        }

        private fun checklist(fields: ShaderFields, id: String, title: String, note: String, target: ShaderTarget): Checklist {
            val options = fields.objects("options", MOST_CHECKED).map { option ->
                val name = option.match("id", OPTION) ?: option.wrong("id")
                ShaderOption(name, title(option), name, option.match("define", MACRO))
            }
            if (options.isEmpty() || options.distinctBy { it.id }.size != options.size) fields.wrong("options")
            val made = Checklist(id, title, note, target, NONE, options)
            return made.copy(default = checked(made, fields.value("default")) ?: fields.wrong("default"))
        }

        private fun checked(control: Checklist, given: Any?): String? {
            val ids = (given as? JSONArray)?.let { list -> (0 until list.length()).map { list.get(it) as? String ?: return null } } ?: return null
            return control.of(ids).takeIf { ids.all { id -> control.options.any { it.id == id } } }
        }

        /** What the author wrote as a value of [control], as it is saved. For a checklist in a condition, one option. */
        private fun saved(control: Value, given: Any): String? = when (given) {
            is Boolean -> given.toString()
            is Number -> plain(given.toDouble())
            is String -> if (control is Color) given.removePrefix("#").lowercase() else given
            else -> if (control is Checklist) checked(control, given) else numbers(given)
        }

        private fun changes(fields: ShaderFields, values: Map<String, Value>): Map<String, String> {
            val set = fields.map("set").entries.associate { (id, given) ->
                val control = values[id] ?: fields.wrong("set.$id")
                id to (saved(control, given)?.takeIf(control::fits) ?: fields.wrong("set.$id"))
            }
            if (set.isEmpty()) fields.wrong("set")
            return set
        }

        private const val LIMIT = 1_000_000.0
    }
}
