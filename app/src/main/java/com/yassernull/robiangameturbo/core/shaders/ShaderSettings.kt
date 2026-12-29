// The settings that say what a game's shaders go through, kept in its profile
package com.yassernull.robiangameturbo.core.shaders

internal object ShaderSettings {
    /** The game saves every shader it loads, from its next start (engine/shaderdump). */
    const val CAPTURE_KEY = "VIRTUAL_SHADER_CAPTURE"
}
