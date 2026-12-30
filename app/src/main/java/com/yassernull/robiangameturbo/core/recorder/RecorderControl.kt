package com.yassernull.robiangameturbo.core.recorder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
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
    class Running(val game: String, val id: String, val startedAt: Long, val host: RecorderHost, val audio: String, val screen: Boolean = false) {
        val withMic: Boolean get() = audio == RecorderSettings.MIC || audio == RecorderSettings.BOTH
        val withGame: Boolean get() = audio == RecorderSettings.INTERNAL || audio == RecorderSettings.BOTH
    }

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

    /** How long the recording has run, in ms, its pauses left out; updated every second. */
    var elapsedMs by mutableLongStateOf(0L)
        private set

    /** The running recording takes nothing until it is resumed. */
    var paused by mutableStateOf(false)
        private set

    /** The microphone is silent in the running recording. */
    var micMuted by mutableStateOf(false)
        private set

    /** The game's sound is left out of the running recording. */
    var gameMuted by mutableStateOf(false)
        private set

    // Paused because the game went behind another app: resumed when it comes back.
    private var pausedForGame = false

    // The screen going off stops the recording, where its settings ask for it.
    private var screenOff: BroadcastReceiver? = null

    // SystemClock.elapsedRealtime() when the pause began, and the pauses that ended, in ms.
    private var pausedSince = 0L
    private var pausedMs = 0L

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
            // The whole screen is the app's to record; the engine records only in game mode, from the session.
            val screen = RecorderSettings.screenMode(values) && host != RecorderHost.PATCHED
            val controls = mapOf(RecorderSettings.PAUSED_KEY to "false", RecorderSettings.MUTE_GAME_KEY to "false")
            writeAppConfig(context, game, if (screen) controls else controls + (RecorderSettings.SESSION_KEY to id))
            running = Running(game, id, SystemClock.elapsedRealtime(), host, RecorderSettings.audio(values[RecorderSettings.AUDIO_KEY]), screen)
            elapsedMs = 0
            clearControls()
            if (host != RecorderHost.PATCHED) ScreenRecorderTileService.refresh(context)
            RecordingFiles.started(context, game, id, host, screen)
            if (RecorderSettings.stopOnScreenOff(values)) watchScreenOff(context)
            val limit = RecorderSettings.limitMinutes(values[RecorderSettings.LIMIT_MINUTES_KEY]) * 60_000L
            val limitBytes = RecorderSettings.limitMb(values[RecorderSettings.LIMIT_MB_KEY]) * 1024L * 1024L
            while (isActive && running?.id == id) {
                delay(1_000)
                elapsedMs = recordedMsNow()
                // The engine stopped by itself: a size limit, a full disk, an encoder that failed. The
                // whole screen's size is watched here.
                val tooLarge = screen && limitBytes > 0 && RecordingFiles.recordedBytes(context, id) >= limitBytes
                if ((limit > 0 && elapsedMs >= limit) || tooLarge || RecordingFiles.ended(context, host, id)) {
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
        clearControls()
        unwatchScreenOff(context)
        if (stopped != null) {
            writeAppConfig(context, stopped.game, mapOf(RecorderSettings.SESSION_KEY to "", RecorderSettings.PAUSED_KEY to "false", RecorderSettings.MUTE_GAME_KEY to "false"))
            if (stopped.host != RecorderHost.PATCHED) ScreenRecorderTileService.refresh(context)
            RecordingFiles.stopped(context, stopped.game, stopped.id, stopped.host)
        }
    }

    /** [game] went behind another app: its recording goes on, pauses or stops, as its settings ask. */
    fun gameLeft(context: Context, game: String) {
        val current = running?.takeIf { it.game == game } ?: return
        val values = readAppConfig(context, game).let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } }
        when (RecorderSettings.leaveGame(values)) {
            RecorderSettings.STOP -> stop(context)
            RecorderSettings.PAUSE -> if (!paused && current.id == running?.id) {
                togglePause(context)
                pausedForGame = true
            }
        }
    }

    /** [game] is shown again: a recording paused for it goes on. */
    fun gameBack(context: Context, game: String) {
        if (running?.game != game || !pausedForGame) return
        pausedForGame = false
        if (paused) togglePause(context)
    }

    private fun watchScreenOff(context: Context) {
        val app = context.applicationContext ?: context
        unwatchScreenOff(app)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) stop(context)
            }
        }
        runCatching { app.registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_OFF)) }.onSuccess { screenOff = receiver }
    }

    private fun unwatchScreenOff(context: Context) {
        val receiver = screenOff ?: return
        screenOff = null
        runCatching { (context.applicationContext ?: context).unregisterReceiver(receiver) }
    }

    /** Android let the whole screen be recorded: the time runs from now. */
    fun screenStarted() {
        val current = running ?: return
        running = Running(current.game, current.id, SystemClock.elapsedRealtime(), current.host, current.audio, current.screen)
        elapsedMs = 0
    }

    /** Android was not let record the screen, or could not: nothing was recorded, so nothing is saved. */
    fun cancel(context: Context) {
        scope.launch {
            val current = running ?: return@launch
            job?.cancel()
            job = null
            running = null
            elapsedMs = 0
            clearControls()
            if (current.host != RecorderHost.PATCHED) ScreenRecorderTileService.refresh(context)
            RecordingFiles.cancelled(context, current.id)
        }
    }

    /** The screen's recording was ended by Android (its own Stop, the screen locked): it is saved as with Stop. */
    fun stopFromSystem(context: Context) {
        scope.launch { if (running?.screen == true) stop(context) }
    }

    /** Pauses the running recording, or resumes it. */
    fun togglePause(context: Context) {
        val current = running ?: return
        // A pause chosen by hand stays when the game comes back.
        pausedForGame = false
        val now = SystemClock.elapsedRealtime()
        if (paused) {
            pausedMs += now - pausedSince
            pausedSince = 0L
        } else {
            pausedSince = now
        }
        paused = !paused
        elapsedMs = recordedMs(current.startedAt)
        writeAppConfig(context, current.game, mapOf(RecorderSettings.PAUSED_KEY to paused.toString()))
        if (current.screen) RecordingFiles.setScreenPaused(paused)
        RecordingFiles.controlsChanged(current.host)
    }

    /** Silences the microphone in the running recording, or lets it be heard again. */
    fun toggleMicMute() {
        val current = running ?: return
        micMuted = !micMuted
        RecordingFiles.setMicMuted(current.host, micMuted)
        RecordingFiles.controlsChanged(current.host)
    }

    /** Leaves the game's sound out of the running recording, or takes it again. */
    fun toggleGameMute(context: Context) {
        val current = running ?: return
        gameMuted = !gameMuted
        writeAppConfig(context, current.game, mapOf(RecorderSettings.MUTE_GAME_KEY to gameMuted.toString()))
        if (current.screen) RecordingFiles.setScreenGameMuted(gameMuted)
        RecordingFiles.controlsChanged(current.host)
    }

    /** How long the running recording has run now, in ms, its pauses left out. */
    fun recordedMsNow(): Long = running?.let { recordedMs(it.startedAt) } ?: 0L

    private fun recordedMs(startedAt: Long): Long {
        val now = SystemClock.elapsedRealtime()
        return now - startedAt - pausedMs - if (pausedSince > 0) now - pausedSince else 0L
    }

    private fun clearControls() {
        pausedForGame = false
        paused = false
        micMuted = false
        gameMuted = false
        pausedSince = 0L
        pausedMs = 0L
    }
}
