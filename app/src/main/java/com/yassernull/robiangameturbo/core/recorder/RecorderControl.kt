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
import com.yassernull.robiangameturbo.ui.activities.screenCapture.ScreenCaptureActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Starts and stops recordings, in the app's process, from its home screen, its settings, the
 * Quick Settings tile, the recording's notification and the floating icon. The recorder's settings
 * are the app's (RecorderConfig).
 *
 * In front of a game of the virtual environment or the module, with every game frame chosen, the
 * engine records: the recording's id (the time it was asked for, in ms) goes into the game's
 * profile as [RecorderSettings.SESSION_KEY], and an empty value stops it. The engine starts only an
 * id a few seconds old at most, so a profile left with one does not start a recording again.
 * Anywhere else (no game, a patched game, or the whole screen chosen) the app records the whole
 * screen, after Android asks.
 */
object RecorderControl {
    /** The recording running now; [game] is the one in front when it started, if any. */
    class Running(val game: String?, val id: String, val startedAt: Long, val host: RecorderHost, val audio: String, val screen: Boolean, val timer: Boolean) {
        val withMic: Boolean get() = audio == RecorderSettings.MIC || audio == RecorderSettings.BOTH
        val withGame: Boolean get() = audio == RecorderSettings.INTERNAL || audio == RecorderSettings.BOTH
    }

    /** The game the floating icon is shown for, and whether it is in front now. */
    var shownGame by mutableStateOf<String?>(null)
        private set
    var shownHost by mutableStateOf(RecorderHost.VIRTUAL)
        private set
    var gameInFront by mutableStateOf(false)
        private set

    var running by mutableStateOf<Running?>(null)
        private set

    /** Seconds left of the countdown before a recording starts, 0 when none runs. */
    var countdown by mutableIntStateOf(0)
        private set

    /** Android asks whether the screen may be recorded: the recording starts on its yes. */
    var asking by mutableStateOf(false)
        private set

    /** How long the recording has run, in ms, its pauses left out; updated every second. */
    var elapsedMs by mutableLongStateOf(0L)
        private set

    var paused by mutableStateOf(false)
        private set
    var micMuted by mutableStateOf(false)
        private set
    var gameMuted by mutableStateOf(false)
        private set

    /** A recording runs, counts down or waits for Android's yes. */
    val busy: Boolean get() = running != null || countdown > 0 || asking

    // Paused because the game went behind another app: resumed when it comes back.
    private var pausedForGame = false
    private var screenOff: BroadcastReceiver? = null

    // SystemClock.elapsedRealtime() when the pause began, and the pauses that ended, in ms.
    private var pausedSince = 0L
    private var pausedMs = 0L

    // The whole screen's recording asked for: where Android's yes goes.
    private var screenAsk: ScreenAsk? = null
    private class ScreenAsk(val game: String?, val host: RecorderHost)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    /** The floating icon is shown for [game]: a recording asked for before (the game was closed while it ran) is cleared. */
    fun shown(context: Context, game: String, host: RecorderHost) {
        gameInFront = true
        if (shownGame == game && shownHost == host) return
        shownGame = game
        shownHost = host
        if (host == RecorderHost.PATCHED) return
        if (running?.game != game && !readAppConfig(context, game).getProperty(RecorderSettings.SESSION_KEY).isNullOrEmpty()) {
            writeAppConfig(context, game, mapOf(RecorderSettings.SESSION_KEY to ""))
        }
        // A game added after the recorder was set gets its settings for its next start.
        val app = context.applicationContext ?: context
        Thread { runCatching { RecorderConfig.sync(app, game) } }.start()
    }

    /** The game is closed: a recording of its frames stops with it. */
    fun gone(context: Context, game: String) {
        val current = running
        if (current?.game == game && !current.screen) stop(context)
        if (shownGame == game) {
            shownGame = null
            gameInFront = false
        }
    }

    /**
     * Starts a recording, or stops the one running: the game's frames when a game of the virtual
     * environment or the module is in front and they are chosen, the whole screen otherwise. [ask]
     * shows Android's question for the whole screen; the Quick Settings tile closes its panel with it.
     */
    fun toggle(context: Context, ask: (Intent) -> Unit = { ScreenCaptureActivity.open(context, it) }) {
        if (busy) stop(context) else start(context, ask)
    }

    fun start(context: Context, ask: (Intent) -> Unit = { ScreenCaptureActivity.open(context, it) }) {
        if (busy) return
        val app = context.applicationContext ?: context
        val values = RecorderConfig.values(app)
        val game = shownGame?.takeIf { gameInFront }
        val host = if (game != null) shownHost else RecorderHost.VIRTUAL
        val engine = game != null && host != RecorderHost.PATCHED && !RecorderSettings.screenMode(values)
        if (engine) {
            countdownThen(app, values) { begin(app, values, game, host, screen = false) }
        } else {
            screenAsk = ScreenAsk(game, host)
            asking = true
            refreshTile(app)
            ask(ScreenCaptureActivity.intent(app))
        }
    }

    /** Android said yes to recording the whole screen: the recording service takes it now, and records after the countdown. */
    fun screenAllowed(context: Context, result: Int, answer: Intent) {
        val wanted = screenAsk ?: return
        screenAsk = null
        asking = false
        val app = context.applicationContext ?: context
        val values = RecorderConfig.values(app)
        RecordingFiles.screenAllowed(app, values, result, answer)
        countdownThen(app, values) { begin(app, values, wanted.game, wanted.host, screen = true) }
    }

    /** Android said no, or could not ask: nothing starts. */
    fun screenRefused(context: Context) {
        screenAsk = null
        asking = false
        refreshTile(context.applicationContext ?: context)
    }

    private fun countdownThen(context: Context, values: Map<String, String>, then: () -> Unit) {
        job?.cancel()
        job = scope.launch {
            for (left in RecorderSettings.countdownSeconds(values[RecorderSettings.COUNTDOWN_KEY]) downTo 1) {
                countdown = left
                refreshTile(context)
                delay(1_000)
            }
            countdown = 0
            then()
        }
    }

    private fun begin(context: Context, values: Map<String, String>, game: String?, host: RecorderHost, screen: Boolean) {
        val id = System.currentTimeMillis().toString()
        if (!screen && game != null) {
            // The game's profile has the settings of now, then the session that starts the engine.
            RecorderConfig.sync(context, game, values)
            writeAppConfig(context, game, mapOf(RecorderSettings.SESSION_KEY to id, RecorderSettings.PAUSED_KEY to "false", RecorderSettings.MUTE_GAME_KEY to "false"))
        }
        // The whole screen's files are the app's, wherever the game in front runs.
        val filesHost = if (screen) RecorderHost.VIRTUAL else host
        running = Running(game, id, SystemClock.elapsedRealtime(), filesHost, RecorderSettings.audio(values[RecorderSettings.AUDIO_KEY]), screen, RecorderSettings.timer(values))
        elapsedMs = 0
        clearControls()
        refreshTile(context)
        RecordingFiles.started(context, game, id, screen, values)
        if (RecorderSettings.stopOnScreenOff(values)) watchScreenOff(context)
        val limit = RecorderSettings.limitMinutes(values[RecorderSettings.LIMIT_MINUTES_KEY]) * 60_000L
        val limitBytes = RecorderSettings.limitMb(values[RecorderSettings.LIMIT_MB_KEY]) * 1024L * 1024L
        job = scope.launch {
            while (isActive && running?.id == id) {
                delay(1_000)
                elapsedMs = recordedMsNow()
                // The engine stopped by itself: a size limit, a full disk, an encoder that failed. The
                // whole screen's size is watched here.
                val tooLarge = screen && limitBytes > 0 && RecordingFiles.recordedBytes(context, id) >= limitBytes
                if ((limit > 0 && elapsedMs >= limit) || tooLarge || RecordingFiles.ended(context, filesHost, id)) stop(context)
            }
        }
    }

    fun stop(context: Context) {
        val stopped = running
        // Stopped in the countdown: the screen Android handed over goes back.
        if (stopped == null && countdown > 0) RecordingFiles.screenDropped(context)
        job?.cancel()
        job = null
        countdown = 0
        asking = false
        screenAsk = null
        running = null
        elapsedMs = 0
        clearControls()
        unwatchScreenOff(context)
        refreshTile(context.applicationContext ?: context)
        if (stopped != null) {
            if (!stopped.screen && stopped.game != null) {
                writeAppConfig(context, stopped.game, mapOf(RecorderSettings.SESSION_KEY to "", RecorderSettings.PAUSED_KEY to "false", RecorderSettings.MUTE_GAME_KEY to "false"))
            }
            RecordingFiles.stopped(context, stopped.game, stopped.id, stopped.host)
        }
    }

    /** [game] went behind another app: its recording goes on, pauses or stops, as the settings ask. */
    fun gameLeft(context: Context, game: String) {
        if (shownGame == game) gameInFront = false
        val current = running?.takeIf { it.game == game } ?: return
        when (RecorderSettings.leaveGame(RecorderConfig.values(context))) {
            RecorderSettings.STOP -> stop(context)
            RecorderSettings.PAUSE -> if (!paused && current.id == running?.id) {
                togglePause(context)
                pausedForGame = true
            }
        }
    }

    /** [game] is shown again: a recording paused for it goes on. */
    fun gameBack(context: Context, game: String) {
        if (shownGame == game) gameInFront = true
        if (running?.game != game || !pausedForGame) return
        pausedForGame = false
        if (paused) togglePause(context)
    }

    /** The recording ended by Android (its own Stop for the screen): it is saved as with Stop. */
    fun stopFromSystem(context: Context) {
        scope.launch { if (running?.screen == true) stop(context) }
    }

    /** The whole screen could not be recorded after all: nothing was recorded, so nothing is saved. */
    fun cancel(context: Context) {
        scope.launch {
            val current = running ?: return@launch
            job?.cancel()
            job = null
            running = null
            elapsedMs = 0
            clearControls()
            unwatchScreenOff(context)
            refreshTile(context.applicationContext ?: context)
            RecordingFiles.cancelled(context, current.id)
        }
    }

    /** Android let the whole screen be recorded: the time runs from now. */
    fun screenStarted() {
        val current = running ?: return
        running = Running(current.game, current.id, SystemClock.elapsedRealtime(), current.host, current.audio, current.screen, current.timer)
        elapsedMs = 0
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
        if (current.screen) RecordingFiles.setScreenPaused(paused) else current.game?.let { writeAppConfig(context, it, mapOf(RecorderSettings.PAUSED_KEY to paused.toString())) }
        RecordingFiles.controlsChanged()
    }

    /** Silences the microphone in the running recording, or lets it be heard again. */
    fun toggleMicMute() {
        running ?: return
        micMuted = !micMuted
        RecordingFiles.setMicMuted(micMuted)
        RecordingFiles.controlsChanged()
    }

    /** Leaves the game's sound out of the running recording, or takes it again. */
    fun toggleGameMute(context: Context) {
        val current = running ?: return
        gameMuted = !gameMuted
        if (current.screen) RecordingFiles.setScreenGameMuted(gameMuted) else current.game?.let { writeAppConfig(context, it, mapOf(RecorderSettings.MUTE_GAME_KEY to gameMuted.toString())) }
        RecordingFiles.controlsChanged()
    }

    /** How long the running recording has run now, in ms, its pauses left out. */
    fun recordedMsNow(): Long = running?.let { recordedMs(it.startedAt) } ?: 0L

    private fun recordedMs(startedAt: Long): Long {
        val now = SystemClock.elapsedRealtime()
        return now - startedAt - pausedMs - if (pausedSince > 0) now - pausedSince else 0L
    }

    private fun watchScreenOff(context: Context) {
        val app = context.applicationContext ?: context
        unwatchScreenOff(app)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) stop(app)
            }
        }
        runCatching { app.registerReceiver(receiver, IntentFilter(Intent.ACTION_SCREEN_OFF)) }.onSuccess { screenOff = receiver }
    }

    private fun unwatchScreenOff(context: Context) {
        val receiver = screenOff ?: return
        screenOff = null
        runCatching { (context.applicationContext ?: context).unregisterReceiver(receiver) }
    }

    private fun refreshTile(context: Context) = ScreenRecorderTileService.refresh(context)

    private fun clearControls() {
        pausedForGame = false
        paused = false
        micMuted = false
        gameMuted = false
        pausedSince = 0L
        pausedMs = 0L
    }
}
