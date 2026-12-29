// The settings a mod's author made for it in config.json, and what each changes in the shaders
package com.yassernull.robiangameturbo.core.shaders

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Where a setting's value goes: a [uniform], which a running game follows; a macro ([define]) or a SPIR-V
 * specialization [constant], which are part of a shader when the game loads it.
 */
internal data class ShaderTarget(val uniform: String? = null, val define: String? = null, val constant: Int? = null) {
    val atStart: Boolean get() = define != null || constant != null
}

internal data class ShaderOption(val id: String, val title: String, val value: String)

/** One row of a mod's settings page. */
internal sealed interface ShaderControl {
    val title: String

    /** A row with a value, saved as text. */
    sealed interface Value : ShaderControl {
        val id: String
        val note: String
        val target: ShaderTarget
        val default: String

        /** Whether [text] is a value of it. */
        fun fits(text: String): Boolean
    }

    data class Heading(override val title: String) : ShaderControl

    data class Toggle(override val id: String, override val title: String, override val note: String, override val target: ShaderTarget, override val default: String) : Value {
        override fun fits(text: String) = text == "true" || text == "false"
    }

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
    ) : Value {
        override fun fits(text: String) = text.toDoubleOrNull()?.let { it in min..max } == true

        /** The value nearest to [position] that the slider stops at. */
        fun at(position: Double): String = plain((min + Math.round((position - min) / step) * step).coerceIn(min, max))
    }

    data class Dropdown(
        override val id: String,
        override val title: String,
        override val note: String,
        override val target: ShaderTarget,
        override val default: String,
        val options: List<ShaderOption>,
    ) : Value {
        override fun fits(text: String) = options.any { it.id == text }
    }

    /** RRGGBB, for a vec3 of 0 to 1. */
    data class Color(override val id: String, override val title: String, override val note: String, override val target: ShaderTarget, override val default: String) : Value {
        override fun fits(text: String) = COLOR.matches(text)
    }

    /** Gives other settings the values in [set]. */
    data class Button(override val title: String, val note: String, val set: Map<String, String>) : ShaderControl

    companion object {
        private const val MOST = 100
        private const val MOST_OPTIONS = 64
        private val ID = Regex("[A-Za-z][A-Za-z0-9_]{0,31}")
        private val OPTION = Regex("[A-Za-z0-9][A-Za-z0-9_.-]{0,31}")
        private val COLOR = Regex("[0-9a-f]{6}")
        private val NUMBER = Regex("""-?\d{1,9}(\.\d{1,9})?""")
        private const val NAME = "[A-Za-z_][A-Za-z0-9_]{0,63}"
        private val UNIFORM = Regex("(?!gl_)$NAME")
        private val DEFINE = Regex("(?!gl_)$NAME(\\($NAME(, ?$NAME)*\\))?")

        /** The rows of config.json. A mistake anywhere is a [ShaderException]: the author sees it on the first import. */
        fun parse(config: String): List<ShaderControl> {
            val rows = ShaderFields.parse(ShaderMod.CONFIG, config).objects("settings", MOST).map { it to it.text("type", 20) }
            val values = rows.mapNotNull { (fields, type) -> value(fields, type) }
            values.groupBy { it.id }.values.firstOrNull { it.size > 1 }?.let { same ->
                rows.first { (fields, _) -> fields.has("id") && fields.text("id", 32) == same[0].id }.first.wrong("id")
            }
            // Buttons after the values: one may set a row that stands below it.
            return rows.map { (fields, type) ->
                when (type) {
                    "heading" -> Heading(title(fields))
                    "button" -> Button(title(fields), note(fields), changes(fields, values))
                    else -> values.firstOrNull { it.id == fields.text("id", 32) } ?: fields.wrong("type")
                }
            }
        }

        /** The value rows of a page. */
        fun values(controls: List<ShaderControl>): List<Value> = controls.filterIsInstance<Value>()

        /** [number] as it is saved: 0.35, 2. */
        fun plain(number: Double): String {
            val rounded = BigDecimal(number).setScale(6, RoundingMode.HALF_EVEN)
            return if (rounded.signum() == 0) "0" else rounded.stripTrailingZeros().toPlainString()
        }

        private fun title(fields: ShaderFields) = fields.text("title", 64).replace('\n', ' ')

        private fun note(fields: ShaderFields) = fields.text("description", 200, "")

        private fun value(fields: ShaderFields, type: String): Value? {
            if (type !in setOf("toggle", "slider", "dropdown", "color")) return null
            val id = fields.match("id", ID) ?: fields.wrong("id")
            val title = title(fields)
            val note = note(fields)
            val target = target(fields)
            val made = when (type) {
                "toggle" -> Toggle(id, title, note, target, fields.flag("default").toString())
                "slider" -> slider(fields, id, title, note, target)
                "dropdown" -> dropdown(fields, id, title, note, target)
                else -> Color(id, title, note, target, fields.text("default", 7).removePrefix("#").lowercase())
            }
            if (made is Color && target.constant != null) fields.wrong("constant")
            if (!made.fits(made.default)) fields.wrong("default")
            return made
        }

        private fun target(fields: ShaderFields): ShaderTarget {
            val constant = if (fields.has("constant")) fields.number("constant") else null
            if (constant != null && (constant < 0 || constant > Int.MAX_VALUE || constant % 1.0 != 0.0)) fields.wrong("constant")
            val target = ShaderTarget(fields.match("uniform", UNIFORM), fields.match("define", DEFINE), constant?.toInt())
            // One that changes nothing is a name left out or misspelled.
            if (target == ShaderTarget()) fields.wrong("uniform")
            return target
        }

        private fun slider(fields: ShaderFields, id: String, title: String, note: String, target: ShaderTarget): Slider {
            val min = fields.number("min")
            val max = fields.number("max")
            val whole = fields.flag("whole", false)
            val step = fields.number("step", if (whole) 1.0 else (max - min) / 100)
            // More is past what a uniform's float tells apart, and what a value's text holds.
            if (min < -LIMIT || min > LIMIT) fields.wrong("min")
            if (max <= min || max > LIMIT) fields.wrong("max")
            if (step < 0.000001 || step > max - min) fields.wrong("step")
            val default = fields.number("default")
            for ((key, number) in listOf("min" to min, "max" to max, "step" to step, "default" to default)) if (whole && number % 1.0 != 0.0) fields.wrong(key)
            return Slider(id, title, note, target, plain(default), min, max, step, whole)
        }

        private fun dropdown(fields: ShaderFields, id: String, title: String, note: String, target: ShaderTarget): Dropdown {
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
            if (options.isEmpty() || options.distinctBy { it.id }.size != options.size) fields.wrong("options")
            return Dropdown(id, title, note, target, fields.text("default", 32), options)
        }

        private fun changes(fields: ShaderFields, values: List<Value>): Map<String, String> {
            val set = fields.map("set").entries.associate { (id, given) ->
                val control = values.firstOrNull { it.id == id } ?: fields.wrong("set.$id")
                val text = when (given) {
                    is Boolean -> given.toString()
                    is Number -> plain(given.toDouble())
                    is String -> if (control is Color) given.removePrefix("#").lowercase() else given
                    else -> fields.wrong("set.$id")
                }
                if (!control.fits(text)) fields.wrong("set.$id")
                id to text
            }
            if (set.isEmpty()) fields.wrong("set")
            return set
        }

        private const val LIMIT = 1_000_000.0
    }
}
