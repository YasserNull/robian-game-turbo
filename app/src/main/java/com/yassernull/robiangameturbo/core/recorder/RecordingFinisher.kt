package com.yassernull.robiangameturbo.core.recorder

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import com.yassernull.robiangameturbo.R
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Turns a recording's folder into the saved video, as its game's settings ask: the frames blended
 * to the output rate (or kept as they came), the sound mixed from the game and the microphone,
 * and the original file beside it when it is kept. The folder goes once the video is saved.
 */
internal object RecordingFinisher {
    private const val TAG = "RecorderFinish"
    const val FAILED = "failed"
    const val STOPPED = "stopped"
    private const val GAME = "game"
    private const val SOUND = "sound.m4a"
    private const val BLENDED = "blended.mp4"
    private const val WITH_CAMERA = "with_camera.mp4"
    private const val COMPOSED = "composed.mp4"
    private const val STEPS = "steps"

    // How long the menu's track may still take to close after the screen's recording did.
    private const val MENU_WAIT_MS = 3_000L

    /**
     * The saved video, or null when nothing could be saved. [progress] goes from 0 to 1. The screen's
     * recording is the master: its clock is the video's, and the engine's frames of the game, where
     * it recorded them, are put into it (ScreenComposer). Without the screen's, the engine's alone.
     */
    fun finish(context: Context, folder: File, game: String?, values: Map<String, String>, allowTree: Boolean, progress: (Float) -> Unit): Uri? {
        val id = folder.name
        // Saving stopped from the recordings screen: it ends at the next step it takes.
        val check = { if (id in stopAsked) throw Stopped() }
        val report: (Float) -> Unit = { done ->
            check()
            progress(done)
        }
        // What an earlier try finished, when saving was cut off: this one carries on after it.
        val steps = Steps(File(folder, STEPS), check)
        // Kept for a try started again from the recordings screen, which has no other record of it.
        if (game != null) runCatching { File(folder, GAME).writeText(game) }
        // Each session of a game's engine: one for each time a game came in front.
        val games = RecordingFiles.parts(folder).map(RecordingMeta::read).filter { it.parts.isNotEmpty() }
        val screen = RecordingMeta.read(File(folder, RecordingFiles.SCREEN))
        val meta = if (screen.parts.isNotEmpty()) screen else games.firstOrNull() ?: screen
        if (meta.parts.isEmpty()) {
            Log.w(TAG, "Recording ${folder.name} has no readable part")
            folder.deleteRecursively()
            return null
        }
        val gameFrames = games.takeIf { meta === screen }.orEmpty()
        val lengthUs = length(meta).coerceAtLeast(1L)
        // The sound first, then the picture, then both into the saved file: a share of the work each.
        val step = { from: Float, to: Float -> { timeUs: Long -> report(from + (to - from) * (timeUs.toFloat() / lengthUs).coerceIn(0f, 1f)) } }
        val name = name(context, game, meta.startWallMs, RecorderSettings.fileName(values[RecorderSettings.FILE_NAME_KEY]))
        val tree = if (allowTree) values[RecorderSettings.FOLDER_KEY].orEmpty() else ""
        return try {
            check()
            val makeSound = {
                File(folder, SOUND).delete()
                stage(id, "sound") { sound(folder, meta, gameFrames, values, lengthUs, check) }.also { steps[SOUND_STEP] = if (it != null) MADE else AS_IS }
            }
            val sound = when (steps[SOUND_STEP]) {
                MADE -> File(folder, SOUND).takeIf(File::isFile) ?: makeSound()
                AS_IS -> null
                else -> makeSound()
            }
            report(.2f)
            // The floating menu over the game, which the screen's recording could not see, where it was kept.
            val menuFile = File(folder, MenuTrack.FILE)
            MenuTrack.awaitDone(menuFile, MENU_WAIT_MS)
            val menu = if (meta === screen) MenuTrack.read(menuFile) else null
            Log.i(TAG, if (menu == null) "Recording $id: no menu kept (${if (menuFile.isFile) "its track could not be read" else "no track"})" else "Recording $id: the menu's track has ${menu.windows.size} windows, ${menu.windows.sumOf { it.pictures.size }} pictures, ${menu.windows.sumOf { it.places.size }} places")
            val composes = gameFrames.isNotEmpty() || menu != null
            val asRecorded = meta.parts.map { TimedPiece(it.file, it.firstVideoUs) }
            val recorded = if (composes) steps.piece(COMPOSED_STEP, File(folder, COMPOSED), asRecorded) { stage(id, "composing") { composed(folder, meta, gameFrames, values, menu, step(.2f, .45f)) } } else asRecorded
            val blended = steps.piece(BLENDED_STEP, File(folder, BLENDED), recorded) { stage(id, "blending") { video(folder, recorded, values, if (composes) step(.45f, .7f) else step(.2f, .7f)) } }
            val video = steps.piece(CAMERA_STEP, File(folder, WITH_CAMERA), blended) { stage(id, "camera") { camera(folder, meta, values, blended, step(.7f, .8f)) } }
            val tracks = buildList {
                add(TrackPieces("video/", video))
                if (sound != null) for (ordinal in 0 until audioTracks(sound)) add(TrackPieces("audio/", listOf(TimedPiece(sound, 0L)), ordinal))
            }
            val rotation = rotation(meta.parts.first().file, values)
            val saved = steps[SAVED_STEP]?.let(Uri::parse)
                ?: stage(id, "writing the video") { save(context, tree, name, tracks, rotation, step(.8f, if (RecorderSettings.keepOriginal(values)) .9f else 1f)) }?.also { steps[SAVED_STEP] = it.toString() }
            if (saved != null && RecorderSettings.keepOriginal(values) && steps[ORIGINAL_STEP] == null) {
                // The frames as they came, before blending, with the same sound.
                val original = buildList {
                    add(TrackPieces("video/", recorded))
                    if (sound != null) for (ordinal in 0 until audioTracks(sound)) add(TrackPieces("audio/", listOf(TimedPiece(sound, 0L)), ordinal))
                }
                save(context, tree, context.getString(R.string.recorder_original_name, name), original, rotation, step(.9f, 1f))
                steps[ORIGINAL_STEP] = MADE
            }
            if (saved != null) RecordingHistory.saved(context, folder.name, saved, name, meta.startWallMs, steps.workedMs())
            // A step that gave up quietly on being stopped still counts as stopped, not failed.
            if (saved == null) check()
            if (saved != null) folder.deleteRecursively() else File(folder, FAILED).createNewFile()
            saved
        } catch (stopped: Stopped) {
            Log.i(TAG, "Recording $id: saving stopped")
            stopAsked.remove(id)
            runCatching { File(folder, STOPPED).createNewFile() }
            null
        } catch (error: Exception) {
            Log.w(TAG, "Recording ${folder.name} could not be saved", error)
            runCatching { File(folder, FAILED).createNewFile() }
            null
        }
    }

    private const val SOUND_STEP = "sound"
    private const val COMPOSED_STEP = "composed"
    private const val BLENDED_STEP = "blended"
    private const val CAMERA_STEP = "camera"
    private const val SAVED_STEP = "saved"
    private const val ORIGINAL_STEP = "original"
    private const val WORKED_STEP = "worked_ms"
    private const val MADE = "made"
    private const val AS_IS = "as-is"

    /**
     * The steps of saving one recording that are done, kept in its folder as each ends, with the
     * time all tries have worked on it. A step without its line is done again from its start.
     */
    private class Steps(private val file: File, private val stop: () -> Unit) {
        private val done = java.util.Properties().apply { runCatching { file.inputStream().use(::load) } }
        private val workedBefore = done.getProperty(WORKED_STEP)?.toLongOrNull() ?: 0L
        private val began = android.os.SystemClock.elapsedRealtime()

        operator fun get(key: String): String? = done.getProperty(key)

        operator fun set(key: String, value: String) {
            // A step cut short by a stop is not done, whatever it handed back.
            stop()
            done.setProperty(key, value)
            done.setProperty(WORKED_STEP, workedMs().toString())
            // Written whole beside it, then put in place: a cut-off write never leaves half a list.
            val next = File(file.path + ".new")
            runCatching {
                next.outputStream().use { done.store(it, null) }
                if (!next.renameTo(file)) throw java.io.IOException("rename")
            }.onFailure { Log.w(TAG, "The saving steps could not be kept", it) }
        }

        fun workedMs(): Long = workedBefore + android.os.SystemClock.elapsedRealtime() - began

        /**
         * A step that makes [output] from [input]: what an earlier try made, or [make]'s. It comes back
         * as [input] where it could not make [output], and that is kept too.
         */
        fun piece(key: String, output: File, input: List<TimedPiece>, make: () -> List<TimedPiece>): List<TimedPiece> {
            val kept = get(key)
            if (kept == AS_IS) return input
            if (kept != null && kept.startsWith("$MADE:") && output.isFile) return listOf(TimedPiece(output, kept.substringAfter(':').toLongOrNull()))
            // Half made when the last try was cut off: made again from its start.
            output.delete()
            val made = make()
            val one = made.singleOrNull()
            set(key, if (one != null && one.file == output) "$MADE:${one.firstUs ?: ""}" else AS_IS)
            return made
        }
    }

    // Each step of saving [id], in the log with how long it took: a save that seems stuck shows where.
    private inline fun <T> stage(id: String, name: String, work: () -> T): T {
        val began = android.os.SystemClock.elapsedRealtime()
        Log.i(TAG, "Recording $id: $name")
        return work().also { Log.i(TAG, "Recording $id: $name took ${android.os.SystemClock.elapsedRealtime() - began} ms") }
    }

    /** The recording could not be saved before: it is not tried again by itself. */
    fun failedBefore(folder: File): Boolean = File(folder, FAILED).isFile

    private val stopAsked: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private class Stopped : RuntimeException("Saving was stopped")

    /** Stops saving recording [id] at its next step; its folder stays, to save again or throw away. */
    fun stop(id: String) {
        stopAsked += id
    }

    /** Recording [id] is to be saved again: an earlier stop or failure no longer holds. */
    fun again(folder: File) {
        stopAsked -= folder.name
        File(folder, FAILED).delete()
        File(folder, STOPPED).delete()
    }

    fun stopped(folder: File): Boolean = File(folder, STOPPED).isFile

    /** The game recorded in [folder], where a try to save it kept it. */
    fun game(folder: File): String? = runCatching { File(folder, GAME).readText().trim() }.getOrNull()?.takeIf(String::isNotEmpty)

    // The phone's sound is the screen's, a game's its engine's where it recorded the game ([gameFrames]), on the screen's clock.
    private fun sound(folder: File, meta: RecordingMeta, gameFrames: List<RecordingMeta>, values: Map<String, String>, lengthUs: Long, stop: () -> Unit): File? {
        val audio = RecorderSettings.audio(values[RecorderSettings.AUDIO_KEY])
        if (audio == RecorderSettings.MUTE) return null
        val rate = RecorderSettings.sampleRate(values[RecorderSettings.SAMPLE_RATE_KEY])
        val channels = RecorderSettings.channels(values[RecorderSettings.CHANNELS_KEY])
        val sources = ArrayList<TimelineSound>()
        if (audio != RecorderSettings.MIC) {
            val volume = RecorderSettings.volume(values[RecorderSettings.GAME_VOLUME_KEY]) / 100f
            if (meta.audio) sources += TimelineSound(meta.parts.map { TimedPiece(it.file, it.firstAudioUs) }, rate, channels, volume)
            for (game in gameFrames.filter { it.audio }) {
                val pieces = game.parts.mapNotNull { part -> game.timeOn(meta, part.firstAudioUs)?.let { TimedPiece(part.file, it) } }
                if (pieces.isNotEmpty()) sources += TimelineSound(pieces, rate, channels, volume)
            }
        }
        val mic = File(folder, MicRecorder.FILE)
        val micStart = File(folder, MicRecorder.START_FILE).takeIf(File::isFile)?.readText()?.trim()?.toLongOrNull()
        if (audio != RecorderSettings.INTERNAL && mic.isFile && micStart != null) {
            val volume = RecorderSettings.volume(values[RecorderSettings.MIC_VOLUME_KEY]) / 100f
            sources += TimelineSound(listOf(TimedPiece(mic, (micStart - meta.startNs) / 1000)), rate, channels, volume, meta.pauses)
        }
        if (sources.isEmpty()) return null
        val separate = sources.size > 1 && RecorderSettings.audioTracks(values[RecorderSettings.AUDIO_TRACKS_KEY]) == RecorderSettings.SEPARATE
        val output = File(folder, SOUND)
        val bitrate = RecorderSettings.audioBitrateKbps(values[RecorderSettings.AUDIO_BITRATE_KEY]) * 1000
        // Sound that cannot be made leaves the video without it rather than unsaved.
        val written = runCatching { writeSound(output, sources, separate, rate, channels, bitrate, lengthUs, stop) }
            .onFailure { if (it is Stopped) throw it else Log.w(TAG, "The sound of ${folder.name} could not be made; it is saved without", it) }
            .getOrDefault(false)
        return output.takeIf { written }
    }

    // The engine's frames of the game put into the screen's; the screen's as they came when that cannot be done.
    private fun composed(folder: File, screen: RecordingMeta, games: List<RecordingMeta>, values: Map<String, String>, menu: MenuTrack.Track?, progress: (Long) -> Unit): List<TimedPiece> {
        val screenPieces = screen.parts.map { TimedPiece(it.file, it.firstVideoUs) }
        val mime = RecorderCodecs.mime(RecorderSettings.codec(values[RecorderSettings.CODEC_KEY]).let { if (it in RecorderCodecs.available) it else RecorderSettings.HEVC })
        val output = File(folder, COMPOSED)
        val sessions = games.map { game -> ScreenComposer.GameFrames(game.parts.map { TimedPiece(it.file, it.firstVideoUs) }) { game.timeOn(screen, it) } }
        val onScreen = menu?.let { ScreenComposer.Menu(it) { ns -> screenTime(screen, ns) } }
        val first = ScreenComposer(screenPieces, sessions, mime, output, progress, onScreen).run()
        return if (first != null) listOf(TimedPiece(output, first)) else screenPieces
    }

    // A System.nanoTime on the screen's clock: since its start, its pauses left out; one in a pause is put at its start.
    private fun screenTime(screen: RecordingMeta, ns: Long): Long {
        val sinceStart = (ns - screen.startNs) / 1000
        var paused = 0L
        for (pause in screen.pauses) {
            if (sinceStart > pause.last) paused += pause.last + 1 - pause.first else if (sinceStart >= pause.first) return pause.first - paused
        }
        return sinceStart - paused
    }

    private fun video(folder: File, recorded: List<TimedPiece>, values: Map<String, String>, progress: (Long) -> Unit): List<TimedPiece> {
        if (!RecorderSettings.blend(values)) return recorded
        val fps = RecorderSettings.outputFps(values[RecorderSettings.OUTPUT_FPS_KEY])
        val shutter = RecorderSettings.shutter(values[RecorderSettings.SHUTTER_KEY]) / 100f
        val (width, height) = size(recorded.first().file)
        val asked = RecorderSettings.bitrateMbps(values[RecorderSettings.OUTPUT_BITRATE_KEY])
        val bitrate = if (asked > 0) asked * 1_000_000 else (width.toLong() * height * fps * 0.12).toLong().coerceIn(4_000_000L, 100_000_000L).toInt()
        val mime = RecorderCodecs.mime(RecorderSettings.codec(values[RecorderSettings.CODEC_KEY]).let { if (it in RecorderCodecs.available) it else RecorderSettings.HEVC })
        val blended = File(folder, BLENDED)
        val first = FrameBlender(recorded, fps, shutter, mime, bitrate, blended, progress).run()
        // Not blended (no encoder for it, a frame it could not read): the frames as they came.
        return if (first != null) listOf(TimedPiece(blended, first)) else recorded
    }

    // The front camera's picture over [video], where it was recorded; [video] as it is otherwise.
    private fun camera(folder: File, meta: RecordingMeta, values: Map<String, String>, video: List<TimedPiece>, progress: (Long) -> Unit): List<TimedPiece> {
        val file = File(folder, CameraRecorder.FILE)
        val start = File(folder, CameraRecorder.START_FILE).takeIf(File::isFile)?.readText()?.trim()?.toLongOrNull()
        if (!RecorderSettings.camera(values) || !file.isFile || file.length() == 0L || start == null) return video
        val (width, height) = size(video.first().file)
        val bitrate = (width.toLong() * height * 60 * 0.12).toLong().coerceIn(4_000_000L, 100_000_000L).toInt()
        val mime = RecorderCodecs.mime(RecorderSettings.codec(values[RecorderSettings.CODEC_KEY]).let { if (it in RecorderCodecs.available) it else RecorderSettings.HEVC })
        val output = File(folder, WITH_CAMERA)
        val first = PictureInPicture(
            video, TimedPiece(file, (start - meta.startNs) / 1000), meta.pauses,
            RecorderSettings.cameraCorner(values[RecorderSettings.CAMERA_CORNER_KEY]), RecorderSettings.cameraSize(values[RecorderSettings.CAMERA_SIZE_KEY]),
            mime, bitrate, output, progress,
        ).run()
        return if (first != null) listOf(TimedPiece(output, first)) else video
    }

    private fun save(context: Context, tree: String, name: String, tracks: List<TrackPieces>, rotation: Int, progress: (Long) -> Unit): Uri? {
        val output = RecordingOutput.create(context, tree, name)
        val written = runCatching { mergeTracks(output.descriptor.fileDescriptor, tracks, rotation, progress) }
            .onFailure { Log.w(TAG, "Cannot write $name", it) }
            .getOrDefault(false)
        if (!written) {
            output.discard()
            return null
        }
        output.publish()
        return output.uri
    }

    // A quarter turn where the picture's sides are not the ones the setting asks for.
    private fun rotation(file: File, values: Map<String, String>): Int {
        val (width, height) = runCatching { size(file) }.getOrDefault(0 to 0)
        return when (RecorderSettings.orientation(values[RecorderSettings.ORIENTATION_KEY])) {
            RecorderSettings.LANDSCAPE -> if (height > width) 270 else 0
            RecorderSettings.PORTRAIT -> if (width > height) 90 else 0
            else -> 0
        }
    }

    private fun audioTracks(file: File): Int = runCatching {
        MediaExtractor().run {
            try {
                setDataSource(file.path)
                (0 until trackCount).count { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            } finally {
                release()
            }
        }
    }.getOrDefault(0)

    private fun size(file: File): Pair<Int, Int> = MediaExtractor().run {
        try {
            setDataSource(file.path)
            val format = (0 until trackCount).map { getTrackFormat(it) }.first { it.getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
            format.getInteger(MediaFormat.KEY_WIDTH) to format.getInteger(MediaFormat.KEY_HEIGHT)
        } finally {
            release()
        }
    }

    // How long the recording is, for the progress: the last part's start and its last key frame.
    private fun length(meta: RecordingMeta): Long {
        val last = meta.parts.last()
        val inPart = runCatching {
            MediaExtractor().run {
                try {
                    setDataSource(last.file.path)
                    val track = (0 until trackCount).first { getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                    selectTrack(track)
                    val first = sampleTime
                    seekTo(Long.MAX_VALUE, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    sampleTime - first
                } finally {
                    release()
                }
            }
        }.getOrDefault(30_000_000L)
        return last.firstVideoUs.coerceAtLeast(0) + inPart.coerceAtLeast(0)
    }

    // As the settings name it, from the game's name and when the recording started: "Game 2026-12-30 10.15.03".
    // Recorded with no game in front: "Screen recording" in its place.
    private fun name(context: Context, game: String?, startMs: Long, pattern: String): String {
        val label = if (game == null) {
            context.getString(R.string.recorder_screen_label)
        } else {
            runCatching {
                val info = context.packageManager.getApplicationInfo(game, 0)
                context.packageManager.getApplicationLabel(info).toString()
            }.getOrDefault(game)
        }
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(startMs))
        val time = SimpleDateFormat("HH.mm.ss", Locale.ROOT).format(Date(startMs))
        return RecorderSettings.fileName(pattern, label, date, time)
    }
}
