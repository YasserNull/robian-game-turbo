// The app saves settings as text and the engine reads them: both sides must know the same names and values.
package com.yassernull.robiangameturbo.contract

import com.yassernull.robiangameturbo.core.graphics.AntiAliasing
import com.yassernull.robiangameturbo.core.graphics.Msaa
import com.yassernull.robiangameturbo.core.graphics.TextureQuality
import com.yassernull.robiangameturbo.core.graphics.Upscaler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsContractTest {
    private val key = Regex("""\b(?:VIRTUAL|FILTER|SCREEN|GAME|GPU)_[A-Z0-9_]+\b""")
    private val quoted = Regex("\"(${key.pattern})\"")

    // What only the app uses: the counter's looks, the crosshair, the saved filter profiles, and the recorder's blending, sound and saved file.
    private val appOnly = Regex(
        "VIRTUAL_OVERLAY_.*|VIRTUAL_MS_COUNTER|VIRTUAL_CROSSHAIR.*|FILTER_PROFILES?|" +
            "VIRTUAL_RECORDER_(BLEND|OUTPUT_FPS|SHUTTER|OUTPUT_BITRATE|KEEP_ORIGINAL|AUDIO_TRACKS|GAME_VOLUME|MIC_VOLUME|" +
            "AUDIO_BITRATE|SAMPLE_RATE|CHANNELS|FOLDER|COUNTDOWN|ORIENTATION|SHOW_TOUCHES|STOP_SCREEN_OFF|LEAVE_GAME|MIC_NOISE|MIC_ECHO|FILE_NAME|CAMERA|CAMERA_CORNER|CAMERA_SIZE)",
    )

    // Written by hand into a profile, for the call log.
    private val engineOnly = Regex("VIRTUAL_RENDER_LOG_.*")

    private val app = SourceTree.files("app/src/main/java", "kt", "java").flatMap { file -> quoted.findAll(file.readText()).map { it.groupValues[1] } }.toSet()
    private val engine = listOf("engine", "blackbox/Bcore/src/main", "module/native/src")
        .flatMap { SourceTree.files(it, "cpp", "h", "java") }
        .flatMap { file ->
            file.readLines().filterNot { it.trimStart().startsWith("//") || it.trimStart().startsWith("*") }
                .flatMap { line -> Regex("\"(${key.pattern})=?\"").findAll(line).map { it.groupValues[1] } }
        }.toSet()

    @Test
    fun theEngineReadsEverySettingOfTheApp() {
        assertTrue("found too few settings: $app", app.size > 50)
        assertEquals(emptySet<String>(), app.filterNot { it.matches(appOnly) }.toSet() - engine)
    }

    @Test
    fun theAppOffersEverySettingOfTheEngine() {
        assertEquals(emptySet<String>(), engine.filterNot { it.matches(engineOnly) }.toSet() - app)
    }

    @Test
    fun theEngineKnowsEveryValueOfTheApp() {
        val live = SourceTree.text("engine/screen/config.cpp")
        val launch = SourceTree.text("engine/launch_settings.cpp")
        // The values left out are the engine's defaults, which it need not name.
        val known = mapOf(
            live to (Upscaler.options - Upscaler.OFF) + (AntiAliasing.options - AntiAliasing.OFF) +
                (AntiAliasing.smaaQualities - AntiAliasing.HIGH) + listOf("gamefirst", "max"),
            launch to (Msaa.options - Msaa.DEFAULT) + (TextureQuality.filteringOptions - TextureQuality.QUALITY),
        )
        for ((source, values) in known) for (value in values) assertTrue("the engine does not know $value", source.contains("value == \"$value\""))
        for (level in TextureQuality.anisotropyOptions - TextureQuality.DEFAULT) assertTrue("anisotropy $level", launch.contains("level == $level"))
    }

    @Test
    fun theHighestGeneratorLevelIsTheSame() {
        fun number(path: String, name: String) = Regex("""\b$name = (\d+)""").find(SourceTree.text(path))?.groupValues?.get(1)?.toInt() ?: error("no $name in $path")
        assertEquals(
            number("engine/framegen/framegen.h", "kMaxMultiplier"),
            number("app/src/main/java/com/yassernull/robiangameturbo/ui/components/FrameGenerationSettings.kt", "VIRTUAL_MAX_LEVEL"),
        )
    }

    /** What the engine reads once, at launch, must say "restart" in the menu; the rest must not. */
    @Test
    fun theMenuKnowsWhatNeedsARestart() {
        val menu = SourceTree.text("app/src/main/java/com/yassernull/robiangameturbo/ui/menu/MenuSections.kt")
        val constants = SourceTree.files("app/src/main/java", "kt").flatMap { file ->
            Regex("""const val (\w+) = "([^"]+)"""").findAll(file.readText()).map { (file.nameWithoutExtension + "." + it.groupValues[1]) to it.groupValues[2] }
        }.toMap()
        val block = menu.substringAfter("private val GPU_KEYS").substringBefore("/** Settings a running game")
        val atStart = Regex("\"([A-Z_0-9]+)\"").findAll(block).map { it.groupValues[1] }.toSet() +
            Regex("""\b(?:(\w+)\.)?([A-Z_]*KEY)\b""").findAll(block).mapNotNull { found ->
                val (owner, name) = found.destructured
                if (owner.isNotEmpty()) constants["$owner.$name"] else constants.entries.firstOrNull { it.key.endsWith(".$name") }?.value
            }
        val live = quoted.findAll(SourceTree.text("engine/screen/config.cpp")).map { it.groupValues[1] }.toSet()
        val launch = quoted.findAll(SourceTree.text("engine/launch_settings.cpp")).map { it.groupValues[1] }.toSet()
        assertTrue("nothing found: $live $launch", live.size > 30 && launch.size > 5)
        assertEquals("read once, but the menu says it applies live", emptySet<String>(), launch - live - atStart)
        // SCREEN_FPS is live in the engine, but the display mode is asked for as the game starts.
        assertEquals("applies live, but the menu asks for a restart", emptySet<String>(), live intersect atStart - "SCREEN_FPS")
    }
}
