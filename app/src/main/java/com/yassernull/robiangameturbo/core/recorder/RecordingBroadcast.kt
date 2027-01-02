// A running recording, told to patched games: their icon controls it from their own process
package com.yassernull.robiangameturbo.core.recorder

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import java.util.concurrent.atomic.AtomicBoolean

/**
 * A patched game shows the app's floating icon in a process of its own, which cannot reach
 * [RecorderControl]. While a recording runs, every patched game installed is told about it about
 * once a second and when it changes, with the app's own PendingIntents for its controls and for
 * saying that its icon is on screen; once more when it ends. Each broadcast names its game, and
 * reaches only a process of it that listens: it starts nothing.
 */
internal class RecordingBroadcast(private val context: Context) {
    @Volatile private var games: List<String> = emptyList()
    private var lookedAt = 0L
    private val looking = AtomicBoolean()

    /** [running] now, or null once it ended. [control] is the PendingIntent of a control, [icon] those of a game's icon. */
    fun send(running: RecorderControl.Running?, control: (String) -> PendingIntent, icon: (game: String, onScreen: Boolean) -> PendingIntent) {
        lookForGames()
        for (game in games) {
            val intent = Intent(action(context.packageName)).setPackage(game).putExtra(RUNNING, running != null)
            if (running != null) {
                intent.putExtra(WITH_MIC, running.withMic)
                    .putExtra(PAUSED, RecorderControl.paused)
                    .putExtra(MIC_MUTED, RecorderControl.micMuted)
                    .putExtra(GAME_MUTED, RecorderControl.gameMuted)
                    .putExtra(ELAPSED_MS, RecorderControl.elapsedMs)
                for (name in CONTROLS) intent.putExtra(name, control(name))
                intent.putExtra(ICON_SHOWN, icon(game, true)).putExtra(ICON_GONE, icon(game, false))
            }
            runCatching { context.sendBroadcast(intent) }
        }
    }

    // The packages with the menu's service a patched game gets, looked for again now and then.
    private fun lookForGames() {
        val now = SystemClock.elapsedRealtime()
        if (lookedAt != 0L && now - lookedAt < LOOK_AGAIN_MS) return
        if (!looking.compareAndSet(false, true)) return
        lookedAt = now
        Thread {
            @Suppress("DEPRECATION")
            val found = runCatching {
                context.packageManager.getInstalledPackages(PackageManager.GET_SERVICES)
                    .filter { info -> info.services?.any { it.name == MENU_SERVICE } == true }
                    .map { it.packageName }
            }
            found.getOrNull()?.let { games = it }
            looking.set(false)
        }.start()
    }

    companion object {
        const val RUNNING = "running"
        const val WITH_MIC = "with_mic"
        const val PAUSED = "paused"
        const val MIC_MUTED = "mic_muted"
        const val GAME_MUTED = "game_muted"
        const val ELAPSED_MS = "elapsed_ms"
        const val ICON_SHOWN = "icon_shown"
        const val ICON_GONE = "icon_gone"
        val CONTROLS = listOf(RecordingNotifications.PAUSE, RecordingNotifications.MUTE_MIC, RecordingNotifications.MUTE_GAME, RecordingNotifications.STOP)

        /** What the app whose package is [app] sends; a patched game knows it from the app's archive it carries. */
        fun action(app: String) = "$app.RECORDING"

        private const val MENU_SERVICE = "robian.embed.MenuService"
        private const val LOOK_AGAIN_MS = 30_000L
    }
}
