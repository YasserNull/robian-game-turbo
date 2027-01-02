// Settings of the frame generation test screen and the profile text they become
package com.yassernull.robiangameturbo.core.framegen

import com.yassernull.robiangameturbo.core.graphics.FrameBlending
import top.niunaijun.blackbox.core.NativeCore
import java.util.Properties

const val TEST_FPS_MAX = 125
const val TEST_FPS_DEFAULT = 60
const val TEST_SCENE_BLACK_HOLE = 0
const val TEST_SCENE_SQUARES = 1
const val TEST_SCENE_LOOK_AROUND = 2

data class FrameGenTestSettings(
    val fps: Int = TEST_FPS_DEFAULT,
    val cpuLoad: Int = 0,
    val enabled: Boolean = false,
    val level: Int = 2,
    val gameFirst: Boolean = false,
    val hardwareMotion: Boolean = false,
    val force: Boolean = false,
    val ahead: Boolean = false,
    // Most generated frames a second, saved as the setting is: "0", a number or "max".
    val maxGenerated: String = "0",
    val blending: Boolean = false,
    val shutter: Int = FrameBlending.DEFAULT_SHUTTER,
    val scene: Int = TEST_SCENE_BLACK_HOLE,
) {
    fun configText(): String = buildString {
        appendLine("VIRTUAL_FPS_OVERLAY=true")
        appendLine("VIRTUAL_FRAMEGEN_X2=$enabled")
        appendLine("VIRTUAL_FRAMEGEN_LEVEL=$level")
        appendLine("VIRTUAL_FRAMEGEN_MODE=${if (gameFirst) "gamefirst" else "quality"}")
        appendLine("VIRTUAL_FRAMEGEN_HW_MOTION=$hardwareMotion")
        appendLine("VIRTUAL_FRAMEGEN_FORCE=$force")
        appendLine("VIRTUAL_FRAMEGEN_AHEAD=$ahead")
        appendLine("VIRTUAL_FRAMEGEN_MAX_GENERATED=$maxGenerated")
        appendLine("VIRTUAL_FRAME_BLENDING=$blending")
        appendLine("VIRTUAL_FRAME_BLENDING_SHUTTER=$shutter")
    }

    /** The frame generation settings of [profile], as configText writes them; the scene's own stay. */
    fun withProfile(profile: Properties): FrameGenTestSettings {
        fun flag(key: String, now: Boolean) = profile.getProperty(key)?.toBooleanStrictOrNull() ?: now
        return copy(
            enabled = flag("VIRTUAL_FRAMEGEN_X2", enabled),
            level = profile.getProperty("VIRTUAL_FRAMEGEN_LEVEL")?.removePrefix("x")?.toIntOrNull() ?: level,
            gameFirst = profile.getProperty("VIRTUAL_FRAMEGEN_MODE")?.let { it == "gamefirst" } ?: gameFirst,
            hardwareMotion = flag("VIRTUAL_FRAMEGEN_HW_MOTION", hardwareMotion),
            force = flag("VIRTUAL_FRAMEGEN_FORCE", force),
            ahead = flag("VIRTUAL_FRAMEGEN_AHEAD", ahead),
            maxGenerated = profile.getProperty("VIRTUAL_FRAMEGEN_MAX_GENERATED") ?: maxGenerated,
            blending = flag("VIRTUAL_FRAME_BLENDING", blending),
            shutter = profile.getProperty("VIRTUAL_FRAME_BLENDING_SHUTTER")?.toIntOrNull() ?: shutter,
        )
    }
}

object FrameGenTest {
    fun apply(settings: FrameGenTestSettings) {
        NativeCore.applyVirtualConfig(settings.configText())
        NativeCore.setVirtualTestScene(settings.scene)
        NativeCore.setVirtualTestLoad(if (settings.fps >= TEST_FPS_MAX) 0 else settings.fps, settings.cpuLoad)
    }
}
