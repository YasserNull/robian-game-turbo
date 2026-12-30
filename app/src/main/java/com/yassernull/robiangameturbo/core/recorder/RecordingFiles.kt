package com.yassernull.robiangameturbo.core.recorder

import android.content.Context
import android.content.Intent
import android.os.Process
import android.util.Log
import com.yassernull.robiangameturbo.core.managers.RootShell
import com.yassernull.robiangameturbo.services.RecordingService
import java.io.File

/** Where the game in front runs. The app records a patched game's screen only: its engine reads the game's own data. */
enum class RecorderHost { VIRTUAL, MODULE, PATCHED }

/**
 * Where a recording is left: a folder for each, named by its id, in "recordings" beside the folder
 * of the game profiles, in the app's own files. The engine's part is in it (the module's game keeps
 * it in files/robian/recordings of its own data, and the app copies it as root,
 * engine/recorder/README.md): the video in parts (video-000.mp4, ...), "meta" and, once the engine
 * closed it, "done". The screen's is laid out the same way in [SCREEN], a folder inside.
 */
object RecordingFiles {
    const val FOLDER = "recordings"
    const val DONE = "done"
    const val META = "meta"
    const val SCREEN = "screen"

    private const val TAG = "RecordingFiles"
    private const val DONE_WAIT_MS = 20_000L
    private const val JOBS = "recordings-to-save"

    fun folder(context: Context): File = File(context.filesDir, FOLDER)

    fun recording(context: Context, id: String): File = File(folder(context), id)

    /** Where the screen's part of the recording [id] is. */
    fun screen(context: Context, id: String): File = File(recording(context, id), SCREEN)

    /** A recording that stopped and is not saved yet; [game] is null for the screen with no game in front. */
    class Job(val id: String, val game: String?, val host: RecorderHost)

    // One file for each, named by its id, until it is saved (or failed): what was cut off is found again.
    private fun jobsFolder(context: Context) = File(context.filesDir, JOBS)

    fun addJob(context: Context, id: String, game: String?, host: RecorderHost) {
        runCatching { File(jobsFolder(context).apply { mkdirs() }, id).writeText("${game.orEmpty()}\n${host.name}\n") }
    }

    fun removeJob(context: Context, id: String) {
        File(jobsFolder(context), id).delete()
    }

    fun jobs(context: Context): List<Job> = jobsFolder(context).listFiles().orEmpty().mapNotNull { file ->
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        val game = lines.getOrNull(0)?.takeIf { it.isEmpty() || it.matches(Regex("[A-Za-z0-9_.]+")) }
        val host = RecorderHost.entries.firstOrNull { it.name == lines.getOrNull(1) }
        if (game == null || host == null || !file.name.matches(Regex("[0-9]+"))) {
            file.delete()
            null
        } else {
            Job(file.name, game.ifEmpty { null }, host)
        }
    }.sortedBy { it.id }

    /** The screen's recording [id] was closed by itself. */
    fun ended(context: Context, id: String): Boolean = File(screen(context, id), DONE).isFile

    /**
     * A recording started: the service records the screen handed over in [screenAllowed], the
     * microphone and the camera when [values] ask for them, and shows the recording.
     */
    fun started(context: Context, game: String?, id: String, values: Map<String, String>) =
        RecordingService.startedScreen(context, game, id, withMic(values))

    /** The engine of [game] records it from now: its sound is the engine's, so the screen's leaves it out. */
    fun gameRecorded(context: Context, game: String, host: RecorderHost) {
        if (host != RecorderHost.MODULE) return  // the virtual environment's games play as the app, left out from the start
        val uid = runCatching { context.packageManager.getApplicationInfo(game, 0).uid }.getOrNull() ?: return
        RecordingService.leaveOutOfScreenSound(uid)
    }

    /** Android let the whole screen be recorded: the service takes it now, before the countdown. */
    fun screenAllowed(context: Context, values: Map<String, String>, result: Int, answer: Intent) = RecordingService.prepareScreen(context, withMic(values), result, answer)

    /** The countdown stopped before the screen's recording began: the screen goes back. */
    fun screenDropped(context: Context) = RecordingService.dropScreen(context)

    private fun withMic(values: Map<String, String>): Boolean = RecorderSettings.audio(values[RecorderSettings.AUDIO_KEY]).let { it == RecorderSettings.MIC || it == RecorderSettings.BOTH }

    /** Nothing was recorded: what was made for the recording goes. */
    fun cancelled(context: Context, id: String) {
        if (id.matches(Regex("[0-9]+"))) recording(context, id).deleteRecursively()
    }

    /** The bytes the recording [id] wrote so far, where its files are this process's. */
    fun recordedBytes(context: Context, id: String): Long = recording(context, id).walkTopDown().filter(File::isFile).sumOf { it.length() }

    fun setScreenPaused(paused: Boolean) = RecordingService.setScreenPaused(paused)

    fun setScreenGameMuted(muted: Boolean) = RecordingService.setScreenGameMuted(muted)

    /** The microphone of the running recording is silent, or heard again. */
    fun setMicMuted(muted: Boolean) = RecordingService.setMicMuted(muted)

    /** Pause or mute changed: the recording's notification follows. */
    fun controlsChanged() = RecordingService.refresh()

    /** A recording stopped: it is saved, in the background. */
    fun stopped(context: Context, game: String?, id: String, host: RecorderHost) = RecordingService.stopped(context, game, id, host)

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
}
