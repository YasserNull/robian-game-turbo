package com.yassernull.robiangameturbo.core.recorder

import android.content.Context
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yassernull.robiangameturbo.core.preferences.readAppConfig
import com.yassernull.robiangameturbo.core.preferences.writeAppConfig
import com.yassernull.robiangameturbo.services.ScreenRecorderTileService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Starts and stops recordings, in the process that shows the in-game menu: the app for the
 * virtual environment and the module, the game itself when it is patched.
 *
 * A recording is asked for through the game's profile, like any setting that applies live: its
 * id (the time it was asked for, in ms) goes into [RecorderSettings.SESSION_KEY], and an empty
 * value stops it. The engine starts only an id that is a few seconds old at most, so a profile
 * left with one (the game was closed while it recorded) does not start a recording again.
 *
 * Every call takes the context whose files are the game's profiles: the menu's (in a patched game
 * the app's files are a folder of the game's) or the app's.
 */
object RecorderControl {
    /** The recording running now. */
    class Running(val game: String, val id: String, val startedAt: Long, val host: RecorderHost)

    /** The game the menu is shown for; the Quick Settings tile records it. */
    var shownGame by mutableStateOf<String?>(null)
        private set

    /** Where the game the menu is shown for runs. */
    var shownHost by mutableStateOf(RecorderHost.VIRTUAL)
        private set

    var running by mutableStateOf<Running?>(null)
        private set

    /** Seconds left of the countdown before a recording starts, 0 when none runs. */
    var countdown by mutableIntStateOf(0)
        private set

    /** How long the recording has run, in ms, updated every second. */
    var elapsedMs by mutableLongStateOf(0L)
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    /** The menu is shown for [game]: a recording asked for before (the game was closed while it ran) is cleared. */
    fun shown(context: Context, game: String, host: RecorderHost) {
        if (shownGame == game && shownHost == host) return
        shownGame = game
        shownHost = host
        if (running?.game != game && !readAppConfig(context, game).getProperty(RecorderSettings.SESSION_KEY).isNullOrEmpty()) {
            writeAppConfig(context, game, mapOf(RecorderSettings.SESSION_KEY to ""))
        }
    }

    /** The menu is gone with its game: a recording of it stops. */
    fun gone(context: Context, game: String) {
        if (running?.game == game) stop(context)
        if (shownGame == game) shownGame = null
    }

    fun toggle(context: Context, game: String, host: RecorderHost) {
        if (running != null || countdown > 0) stop(context) else start(context, game, host)
    }

    fun start(context: Context, game: String, host: RecorderHost) {
        if (running != null || countdown > 0) return
        val values = readAppConfig(context, game).let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } }
        if (!RecorderSettings.enabled(values)) return
        job?.cancel()
        job = scope.launch {
            for (left in RecorderSettings.countdownSeconds(values[RecorderSettings.COUNTDOWN_KEY]) downTo 1) {
                countdown = left
                delay(1_000)
            }
            countdown = 0
            val id = System.currentTimeMillis().toString()
            writeAppConfig(context, game, mapOf(RecorderSettings.SESSION_KEY to id))
            val started = SystemClock.elapsedRealtime()
            running = Running(game, id, started, host)
            elapsedMs = 0
            if (host != RecorderHost.PATCHED) ScreenRecorderTileService.refresh(context)
            RecordingFiles.started(context, game, id, host)
            val limit = RecorderSettings.limitMinutes(values[RecorderSettings.LIMIT_MINUTES_KEY]) * 60_000L
            while (isActive && running?.id == id) {
                delay(1_000)
                elapsedMs = SystemClock.elapsedRealtime() - started
                // The engine stopped by itself: a size limit, a full disk, an encoder that failed.
                if ((limit > 0 && elapsedMs >= limit) || RecordingFiles.ended(context, host, id)) {
                    stop(context)
                }
            }
        }
    }

    fun stop(context: Context) {
        val stopped = running
        job?.cancel()
        job = null
        countdown = 0
        running = null
        elapsedMs = 0
        if (stopped != null) {
            writeAppConfig(context, stopped.game, mapOf(RecorderSettings.SESSION_KEY to ""))
            if (stopped.host != RecorderHost.PATCHED) ScreenRecorderTileService.refresh(context)
            RecordingFiles.stopped(context, stopped.game, stopped.id, stopped.host)
        }
    }
}
