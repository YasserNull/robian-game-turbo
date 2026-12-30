package com.yassernull.robiangameturbo.core.recorder

import android.content.Context
import com.yassernull.robiangameturbo.core.preferences.SelectedGames
import com.yassernull.robiangameturbo.core.preferences.appConfigFile
import com.yassernull.robiangameturbo.core.preferences.readAppConfig
import com.yassernull.robiangameturbo.core.preferences.writeAppConfig
import java.io.File
import java.util.Properties
import kotlin.concurrent.thread

/**
 * The screen recorder's settings: the app's, for every game and for the screen outside them, set
 * in the app's settings. What the engine reads ([ENGINE_KEYS]) is copied into each game's profile,
 * where the engine looks for it: in the virtual environment and the module, which read the app's
 * profiles. A patched game keeps its profile in its own data, which the app cannot write.
 */
object RecorderConfig {
    private const val FILE = "recorder/settings.properties"

    /** The settings the engine reads from a game's profile; the session and the controls are written while recording. */
    val ENGINE_KEYS = listOf(
        RecorderSettings.MODE_KEY, RecorderSettings.CAPTURE_FPS_KEY, RecorderSettings.RESOLUTION_KEY, RecorderSettings.CODEC_KEY,
        RecorderSettings.QUALITY_KEY, RecorderSettings.BITRATE_KEY, RecorderSettings.BITRATE_MODE_KEY, RecorderSettings.KEYFRAME_KEY,
        RecorderSettings.ENCODE_LIMIT_KEY, RecorderSettings.AUDIO_KEY, RecorderSettings.LIMIT_MINUTES_KEY, RecorderSettings.LIMIT_MB_KEY,
    )

    private fun file(context: Context) = File((context.applicationContext ?: context).filesDir, FILE)

    fun values(context: Context): Map<String, String> = Properties().apply {
        file(context).takeIf(File::isFile)?.inputStream()?.use(::load)
    }.let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } }

    /** Saves [changes] (null removes one) and copies what the engine reads into the games' profiles. */
    @Synchronized
    fun save(context: Context, changes: Map<String, String?>) {
        val properties = Properties()
        val target = file(context)
        target.takeIf(File::isFile)?.inputStream()?.use(properties::load)
        changes.forEach { (key, value) -> if (value == null) properties.remove(key) else properties.setProperty(key, value) }
        target.parentFile?.mkdirs()
        target.outputStream().use { properties.store(it, null) }
        val app = context.applicationContext ?: context
        if (changes.keys.any { it in ENGINE_KEYS }) thread(name = "RecorderSettings") { syncAll(app) }
    }

    /**
     * The profile of every game on the home screen gets the recorder's settings, off the main
     * thread. Only a profile there already: the module joins a game that has one. The games come
     * from the home screen's list, as the profiles' folder holds other files named by a package too.
     */
    fun syncAll(context: Context) {
        val values = values(context)
        val games = SelectedGames.read(context, context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE))
        games.filter { appConfigFile(context, it).isFile }.forEach { runCatching { sync(context, it, values) } }
    }

    /** [game]'s profile gets the recorder's settings where they differ: before it starts, as it reads them then. */
    fun sync(context: Context, game: String, values: Map<String, String> = values(context)) {
        if (!game.matches(PACKAGE)) return
        val wanted = engineValues(values)
        val current = readAppConfig(context, game)
        val changes = wanted.filter { (key, value) -> current.getProperty(key) != value }
        if (changes.isNotEmpty()) writeAppConfig(context, game, changes)
    }

    // The engine's copy: the game's frames go through the presenter only when they are what is recorded.
    private fun engineValues(values: Map<String, String>): Map<String, String?> = buildMap {
        put(RecorderSettings.KEY, (!RecorderSettings.screenMode(values)).toString())
        for (key in ENGINE_KEYS) put(key, values[key])
    }

    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
}
