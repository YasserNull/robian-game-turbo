// The settings that say what a game's shaders go through, kept in its profile
package com.yassernull.robiangameturbo.core.shaders

internal object ShaderSettings {
    /** The game saves every shader it loads, from its next start (engine/shaderdump). */
    const val CAPTURE_KEY = "VIRTUAL_SHADER_CAPTURE"

    /** The ids of the mods that are on, [SEPARATOR] between them, in the order they change a shader (engine/shadermods). */
    const val MODS_KEY = "VIRTUAL_SHADER_MODS"

    /** "mod/setting value" for each setting that is not at its default. A running game follows those that are uniforms. */
    const val VALUES_KEY = "VIRTUAL_SHADER_VALUES"

    const val SEPARATOR = ";"
}
