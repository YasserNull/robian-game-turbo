package com.yassernull.robiangameturbo.core.recorder

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import android.widget.Toast
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.managers.RootShell
import com.yassernull.robiangameturbo.core.preferences.readAppConfig
import com.yassernull.robiangameturbo.services.RecordingService
import com.yassernull.robiangameturbo.ui.activities.screenCapture.ScreenCaptureActivity
import java.io.File
import kotlin.concurrent.thread

/** Where the game that runs the menu is: the app's process serves the first two, a patched game itself. */
enum class RecorderHost { VIRTUAL, MODULE, PATCHED }

/**
 * Where the engine leaves a recording: a folder for each, named by its id, in "recordings" beside
 * the folder of the game profiles (the app's own files in the virtual environment, the game's in a
 * patched game). The module's game keeps it in files/robian/recordings of its own data, and the app
 * copies it as root (engine/recorder/README.md). It holds the video in parts (video-000.mp4, ...),
 * "meta" and, once the engine closed it, "done".
 */
object RecordingFiles {
    const val FOLDER = "recordings"
    const val DONE = "done"
    const val META = "meta"

    private const val TAG = "RecordingFiles"
    private const val DONE_WAIT_MS = 20_000L
    private const val JOBS = "recordings-to-save"

    // A patched game's microphone, in its own process.
    private var mic: MicRecorder? = null

    fun folder(context: Context): File = File(context.filesDir, FOLDER)

    fun recording(context: Context, id: String): File = File(folder(context), id)

    /** A recording that stopped and is not saved yet. */
    class Job(val id: String, val game: String, val host: RecorderHost)

    // One file for each, named by its id, until it is saved (or failed): what was cut off is found again.
    private fun jobsFolder(context: Context) = File(context.filesDir, JOBS)

    fun addJob(context: Context, id: String, game: String, host: RecorderHost) {
        runCatching { File(jobsFolder(context).apply { mkdirs() }, id).writeText("$game\n${host.name}\n") }
    }

    fun removeJob(context: Context, id: String) {
        File(jobsFolder(context), id).delete()
    }

    fun jobs(context: Context): List<Job> = jobsFolder(context).listFiles().orEmpty().mapNotNull { file ->
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        val game = lines.getOrNull(0)?.takeIf { it.matches(Regex("[A-Za-z0-9_.]+")) }
        val host = RecorderHost.entries.firstOrNull { it.name == lines.getOrNull(1) }
        if (game == null || host == null || !file.name.matches(Regex("[0-9]+"))) {
            file.delete()
            null
        } else {
            Job(file.name, game, host)
        }
    }.sortedBy { it.id }

    /** The engine closed the recording [id] by itself. Only seen where its files are this process's. */
    fun ended(context: Context, host: RecorderHost, id: String): Boolean = host != RecorderHost.MODULE && File(recording(context, id), DONE).isFile

    /** A recording started: the microphone when the game's settings ask for it, and its notification. */
    fun started(context: Context, game: String, id: String, host: RecorderHost, screen: Boolean) {
        val values = values(context, game)
        val audio = RecorderSettings.audio(values[RecorderSettings.AUDIO_KEY])
        val withMic = audio == RecorderSettings.MIC || audio == RecorderSettings.BOTH
        if (screen) {
            // Android asks first; the service starts once it is allowed.
            ScreenCaptureActivity.open(context, game, id, withMic)
            return
        }
        if (host != RecorderHost.PATCHED) {
            RecordingService.started(context, game, id, withMic)
            return
        }
        // A patched game shows the recording itself, where it may post notifications, and records the
        // microphone itself, when it has the permission.
        RecordingNotifications(context).show(RecordingNotifications.RECORDING, RecordingNotifications(context).recording(RecorderControl.running, null))
        if (withMic && context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            mic = MicRecorder(recording(context, id), RecorderSettings.micNoise(values), RecorderSettings.micEcho(values)).takeIf { it.start() }
        }
    }

    /** Android was not let record the screen: what was made for the recording goes. */
    fun cancelled(context: Context, id: String) {
        if (id.matches(Regex("[0-9]+"))) recording(context, id).deleteRecursively()
    }

    /** The bytes the recording [id] wrote so far, where its files are this process's. */
    fun recordedBytes(context: Context, id: String): Long = recording(context, id).listFiles().orEmpty().sumOf { it.length() }

    fun setScreenPaused(paused: Boolean) = RecordingService.setScreenPaused(paused)

    fun setScreenGameMuted(muted: Boolean) = RecordingService.setScreenGameMuted(muted)

    /** The microphone of the running recording is silent, or heard again. */
    fun setMicMuted(host: RecorderHost, muted: Boolean) {
        if (host == RecorderHost.PATCHED) mic?.muted = muted else RecordingService.setMicMuted(muted)
    }

    /** Pause or mute changed: the recording's notification follows. */
    fun controlsChanged(host: RecorderHost) {
        if (host != RecorderHost.PATCHED) RecordingService.refresh()
    }

    /** A recording stopped: it is saved, in the background. */
    fun stopped(context: Context, game: String, id: String, host: RecorderHost) {
        if (host != RecorderHost.PATCHED) {
            RecordingService.stopped(context, game, id, host)
            return
        }
        val recorder = mic
        mic = null
        val notifications = RecordingNotifications(context)
        val shown = context.getSystemService(android.app.NotificationManager::class.java)?.areNotificationsEnabled() == true
        notifications.show(RecordingNotifications.RECORDING, notifications.saving(0f))
        thread(name = "RecorderFinish") {
            recorder?.stop()
            val folder = recording(context, id)
            awaitDone(folder)
            // The picked folder is the app's: a patched game saves to the default one.
            var percent = -1
            val saved = runCatching {
                RecordingFinisher.finish(context, folder, game, values(context, game), allowTree = false) { done ->
                    if ((done * 100).toInt() != percent) {
                        percent = (done * 100).toInt()
                        notifications.show(RecordingNotifications.RECORDING, notifications.saving(done))
                    }
                }
            }.getOrNull()
            runCatching { context.getSystemService(android.app.NotificationManager::class.java)?.cancel(RecordingNotifications.RECORDING) }
            notifications.show(RecordingNotifications.RESULT + id.hashCode(), notifications.result(saved))
            // Without notifications the result is said once, over the game.
            if (!shown) {
                Handler(Looper.getMainLooper()).post {
                    runCatching {
                        Toast.makeText(context, if (saved != null) R.string.recorder_notification_saved else R.string.recorder_notification_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    /** Waits a while for the engine to close the recording in [folder]; false when it did not. */
    fun awaitDone(folder: File): Boolean {
        val until = System.currentTimeMillis() + DONE_WAIT_MS
        while (System.currentTimeMillis() < until) {
            if (File(folder, DONE).isFile) return true
            Thread.sleep(250)
        }
        return File(folder, DONE).isFile
    }

    /**
     * The module's game keeps its recording in its own data: once it closed it, its files are copied
     * into the app's folder as root and removed there. False when it was not closed in time (what
     * was written is copied all the same).
     */
    fun fetchFromGame(context: Context, game: String, id: String): Boolean {
        if (!game.matches(Regex("[A-Za-z0-9_.]+")) || !id.matches(Regex("[0-9]+"))) return false
        val remote = "/data/user/${Process.myUid() / 100000}/$game/files/robian/recordings/$id"
        val until = System.currentTimeMillis() + DONE_WAIT_MS
        var done = false
        while (System.currentTimeMillis() < until) {
            done = RootShell.run("test -f '$remote/$DONE'")?.isSuccess == true
            if (done) break
            Thread.sleep(500)
        }
        val local = recording(context, id).apply { mkdirs() }
        val names = RootShell.run("ls '$remote'")?.out.orEmpty().filter { it.matches(Regex("video-[0-9]{3}\\.mp4|$META|$DONE")) }
        for (name in names) {
            // Into files of the app's own, which keep its owner and its label: the shell writes into them.
            val target = File(local, name)
            if (!target.exists()) target.createNewFile()
            if (RootShell.run("cat '$remote/$name' > '${target.path}'")?.isSuccess != true) Log.w(TAG, "Cannot copy $name of $id")
        }
        RootShell.run("rm -rf '$remote'")
        return done
    }

    private fun values(context: Context, game: String): Map<String, String> =
        readAppConfig(context, game).let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } }
}
