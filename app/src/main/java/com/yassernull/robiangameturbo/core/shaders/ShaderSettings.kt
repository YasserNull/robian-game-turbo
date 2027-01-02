// The settings that say what a game's shaders go through, kept in its profile
package com.yassernull.robiangameturbo.core.shaders

/** Reads them from a game's settings and gives the changes to save (null removes one). */
internal object ShaderSettings {
    /** The game saves every shader it loads, from its next start (engine/shaderdump). */
    const val CAPTURE_KEY = "VIRTUAL_SHADER_CAPTURE"

    /** The game writes every step of its shader mods, and why one did not happen, to a file, from its next start. */
    const val LOG_KEY = "VIRTUAL_SHADER_LOG"

    /** The ids of the mods that are on, [SEPARATOR] between them, in the order they change a shader (engine/shadermods). */
    const val MODS_KEY = "VIRTUAL_SHADER_MODS"

    /** "mod/setting value" for each setting that is not at its default. A running game follows those that are uniforms. */
    const val VALUES_KEY = "VIRTUAL_SHADER_VALUES"

    private const val SEPARATOR = ";"

    fun enabled(settings: Map<String, String>): List<String> = settings[MODS_KEY].orEmpty().split(SEPARATOR).filter { it.isNotEmpty() }

    /** One turned on comes after the others, so it changes what they made of a shader. */
    fun turn(settings: Map<String, String>, id: String, on: Boolean): Map<String, String?> = mapOf(MODS_KEY to (enabled(settings) - id + listOf(id).filter { on }).joined())

    /** What [control] of [mod] is set to. */
    fun value(settings: Map<String, String>, mod: ShaderMod, control: ShaderControl.Value): String = values(settings)["${mod.id}/${control.id}"]?.takeIf(control::fits) ?: control.default

    /** The preset of [presets] that [mod] is at, or -1. */
    fun preset(settings: Map<String, String>, mod: ShaderMod, presets: ShaderControl.Presets): Int {
        val now = mod.values.associate { it.id to value(settings, mod, it) }
        return presets.options.indexOfFirst { preset -> preset.set.all { (id, wanted) -> now[id] == wanted } }
    }

    /** [changes] by the id of the setting. */
    fun change(settings: Map<String, String>, mod: ShaderMod, changes: Map<String, String>): Map<String, String?> {
        val next = values(settings).toMutableMap()
        mod.values.forEach { control ->
            val value = changes[control.id] ?: return@forEach
            if (value == control.default) next.remove("${mod.id}/${control.id}") else next["${mod.id}/${control.id}"] = value
        }
        return mapOf(VALUES_KEY to next.map { (key, value) -> "$key $value" }.joined())
    }

    /** The settings without [id], for a mod that is deleted. */
    fun remove(settings: Map<String, String>, id: String): Map<String, String?> = turn(settings, id, false) +
        (VALUES_KEY to values(settings).filterKeys { !it.startsWith("$id/") }.map { (key, value) -> "$key $value" }.joined())

    private fun values(settings: Map<String, String>): Map<String, String> = settings[VALUES_KEY].orEmpty().split(SEPARATOR).filter { ' ' in it }.associate { it.substringBefore(' ') to it.substringAfter(' ') }

    private fun List<String>.joined() = joinToString(SEPARATOR).ifEmpty { null }
}
