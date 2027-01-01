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
 * of the game profiles, in the app's own files. The screen's part is in [SCREEN], a folder inside.
 * Each session of a game's engine writes a folder named by its own id beside it (the module's game
 * in files/robian/recordings of its own data, which the app copies as root,
 * engine/recorder/README.md): the video in parts (video-000.mp4, ...), "meta" and, once the engine
 * closed it, "done". Once it is closed it goes into the recording's folder ([part]): the first,
 * which has the recording's own id, is the recording's folder itself.
 */
object RecordingFiles {
    const val FOLDER = "recordings"
    const val DONE = "done"
    const val META = "meta"
    const val SCREEN = "screen"

    private const val TAG = "RecordingFiles"
    private const val DONE_WAIT_MS = 20_000L
    private const val JOBS = "recordings-to-save"
    private const val PART = "game-"
    private val GAME = Regex("[A-Za-z0-9_.]+")
    private val NUMBER = Regex("[0-9]+")

    fun folder(context: Context): File = File(context.filesDir, FOLDER)

    fun recording(context: Context, id: String): File = File(folder(context), id)

    /** Where the screen's part of the recording [id] is. */
    fun screen(context: Context, id: String): File = File(recording(context, id), SCREEN)

    /** Where the engine's session [session] of the recording [id] is kept once it is closed. */
    fun part(context: Context, id: String, session: String): File = if (session == id) recording(context, id) else File(recording(context, id), PART + session)

    /** The engine's sessions kept in the recording's folder, by their folders. */
    fun parts(folder: File): List<File> =
        listOf(folder) + folder.listFiles().orEmpty().filter { it.isDirectory && it.name.startsWith(PART) }.sortedBy { it.name.removePrefix(PART).toLongOrNull() ?: 0L }

    /** A recording that stopped and is not saved yet; [game] is null for the screen with no game in front. */
    class Job(val id: String, val game: String?, val parts: List<RecorderControl.EnginePart>)

    // One file for each, named by its id, until it is saved (or failed): what was cut off is found again.
    // Its first line is the game in front at the start; each line after it a session of a game's engine.
    private fun jobsFolder(context: Context) = File(context.filesDir, JOBS)

    fun addJob(context: Context, id: String, game: String?, parts: List<RecorderControl.EnginePart>) {
        val lines = listOf(game.orEmpty()) + parts.map { "${it.game} ${it.host.name} ${it.session}" }
        runCatching { File(jobsFolder(context).apply { mkdirs() }, id).writeText(lines.joinToString("\n", postfix = "\n")) }
    }

    fun removeJob(context: Context, id: String) {
        File(jobsFolder(context), id).delete()
    }

    fun jobs(context: Context): List<Job> = jobsFolder(context).listFiles().orEmpty().mapNotNull { file ->
        val lines = runCatching { file.readLines() }.getOrDefault(emptyList())
        val game = lines.getOrNull(0)?.takeIf { it.isEmpty() || it.matches(GAME) }
        val parts = lines.drop(1).filter(String::isNotBlank).map { line ->
            val fields = line.trim().split(' ')
            val host = RecorderHost.entries.firstOrNull { it.name == fields.getOrNull(1) }
            val partGame = fields.getOrNull(0)?.takeIf { it.matches(GAME) }
            val session = fields.getOrNull(2)?.takeIf { it.matches(NUMBER) }
            if (host == null || partGame == null || session == null) null else RecorderControl.EnginePart(partGame, session, host)
        }
        if (game == null || parts.any { it == null } || !file.name.matches(NUMBER)) {
            file.delete()
            null
        } else {
            Job(file.name, game.ifEmpty { null }, parts.filterNotNull())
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

    /**
     * The whole screen is recorded through Shizuku's process: the service comes to the foreground now,
     * before the countdown. False when it could not be started (the app is not in front), and Android
     * is asked instead.
     */
    fun screenThroughShizuku(context: Context, values: Map<String, String>): Boolean = RecordingService.prepareShellScreen(context, withMic(values))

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

    /** A recording stopped: it is saved, in the background, with the engine's [parts] of it. */
    fun stopped(context: Context, game: String?, id: String, parts: List<RecorderControl.EnginePart>) = RecordingService.stopped(context, game, id, parts)

    /**
     * The engine's session [part] of the recording [id] once it is closed (or a while has passed),
     * in the recording's folder: copied from the module's game, or moved from beside it. False when
     * it was not closed in time; what it wrote is kept all the same.
     */
    fun collect(context: Context, id: String, part: RecorderControl.EnginePart): Boolean {
        val into = part(context, id, part.session)
        if (part.host == RecorderHost.MODULE) return fetchFromGame(part.game, part.session, into)
        val written = recording(context, part.session)
        // Written by an engine that never started (the game had no presenter): nothing to wait for.
        if (!File(written, META).isFile) return true
        val done = awaitDone(written)
        if (written != into) {
            into.parentFile?.mkdirs()
            if (!written.renameTo(into)) Log.w(TAG, "Cannot keep session ${part.session} with recording $id")
        }
        return done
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
    private fun fetchFromGame(game: String, id: String, local: File): Boolean {
        if (!game.matches(GAME) || !id.matches(NUMBER)) return false
        val remote = "/data/user/${Process.myUid() / 100000}/$game/files/robian/recordings/$id"
        val until = System.currentTimeMillis() + DONE_WAIT_MS
        var done = false
        while (System.currentTimeMillis() < until) {
            done = RootShell.run("test -f '$remote/$DONE'")?.isSuccess == true
            if (done) break
            Thread.sleep(500)
        }
        local.mkdirs()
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
