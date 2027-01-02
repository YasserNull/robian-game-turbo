package com.yassernull.robiangameturbo.services

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.yassernull.robiangameturbo.core.managers.LocaleManager
import com.yassernull.robiangameturbo.core.display.GameDisplay
import com.yassernull.robiangameturbo.core.recorder.CameraRecorder
import com.yassernull.robiangameturbo.core.recorder.MicRecorder
import com.yassernull.robiangameturbo.core.recorder.RecorderConfig
import com.yassernull.robiangameturbo.core.recorder.RecorderControl
import com.yassernull.robiangameturbo.core.recorder.RecorderHost
import com.yassernull.robiangameturbo.core.recorder.RecorderSettings
import com.yassernull.robiangameturbo.core.recorder.RecordingBroadcast
import com.yassernull.robiangameturbo.core.recorder.RecordingFiles
import com.yassernull.robiangameturbo.core.recorder.RecordingFinisher
import com.yassernull.robiangameturbo.core.recorder.RecordingNotifications
import com.yassernull.robiangameturbo.core.recorder.ScreenRecorder
import com.yassernull.robiangameturbo.core.recorder.RecordingHistory
import com.yassernull.robiangameturbo.core.recorder.ShellRecording
import com.yassernull.robiangameturbo.core.recorder.ShowTouches
import com.yassernull.robiangameturbo.services.overlay.GameIcons
import com.yassernull.robiangameturbo.services.overlay.RecorderBubble
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * The app's part of every recording: the whole screen (the engine records a game's own frames
 * beside it), the microphone, the camera and the recording's notification with its controls while
 * it runs, then the saved video (the two put together, frame blending, sound, the file), one recording at a time, with its progress in a notification. It stays in the
 * foreground until every recording is saved, so closing the app or the game does not stop it; a
 * recording whose saving was cut off (the phone restarted) is saved the next time the app opens.
 */
class RecordingService : Service() {
    private val work = Executors.newSingleThreadExecutor()
    private val jobs = AtomicInteger()
    private val queued: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private val main = Handler(Looper.getMainLooper())
    private lateinit var notifications: RecordingNotifications
    @Volatile private var mic: MicRecorder? = null
    @Volatile private var recordingId: String? = null
    @Volatile private var screen: ScreenRecorder? = null
    // The games whose sound their engine records, which the screen's sound leaves out.
    private val leftOut: MutableSet<Int> = Collections.synchronizedSet(HashSet())

    // Handed over by Android once it allowed it, kept through the countdown.
    @Volatile private var prepared: MediaProjection? = null
    // In place of [prepared]: the screen is copied by Shizuku's process.
    @Volatile private var preparedShell: IGameDisplayUserService? = null
    private var camera: CameraRecorder? = null

    // The recorder's own icon, while it records and no game's icon is on screen.
    private var bubble: RecorderBubble? = null

    // Patched games, whose icon controls the recording from their own process.
    private val toGames by lazy { RecordingBroadcast(this) }

    // The chip and the notification's time follow the recording each second while it is paused,
    // when the chronometer does not run; the icon of a patched game that fell silent is gone.
    private val tick = object : Runnable {
        override fun run() {
            if (recordingId == null) return
            if (RecorderControl.paused) showRecording()
            tellGames()
            bubble?.update()
            main.postDelayed(this, 1_000)
        }
    }

    override fun onCreate() {
        super.onCreate()
        notifications = RecordingNotifications(this)
        current = this
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val id = intent?.getStringExtra(EXTRA_ID)
        val game = intent?.getStringExtra(EXTRA_GAME)
        when (intent?.action) {
            ACTION_PREPARE_SCREEN -> {
                // Started while Android's question is still in front, so it may come to the foreground: as a
                // screen recording before Android hands the screen over, then the countdown runs.
                val answer = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_ANSWER, Intent::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_ANSWER)
                if (recordingId == null) foreground(notifications.starting(), withMic = intent.getBooleanExtra(EXTRA_MIC, false), projection = true, withCamera = wantsCamera()) else showAsIs()
                dropPrepared()
                leftOut.clear()
                prepared = answer?.let { projectionFor(intent.getIntExtra(EXTRA_RESULT, 0), it) }
                if (prepared == null) {
                    // Nothing to record: the countdown stops.
                    if (recordingId == null) RecorderControl.stop(this)
                    if (recordingId == null && jobs.get() == 0) stopWhenIdle()
                }
            }
            ACTION_PREPARE_SHELL_SCREEN -> {
                // The screen comes from Shizuku's process: no screen sharing to be in the foreground for.
                if (recordingId == null) foreground(notifications.starting(), withMic = intent.getBooleanExtra(EXTRA_MIC, false), withCamera = wantsCamera()) else showAsIs()
                dropPrepared()
                leftOut.clear()
                preparedShell = GameDisplay.current()
                if (preparedShell == null) {
                    if (recordingId == null) RecorderControl.stop(this)
                    if (recordingId == null && jobs.get() == 0) stopWhenIdle()
                }
            }
            ACTION_START_SCREEN -> {
                val withMic = intent.getBooleanExtra(EXTRA_MIC, false)
                val projection = prepared
                val shell = preparedShell
                prepared = null
                preparedShell = null
                if (id == null || (projection == null && shell == null) || RecorderControl.running?.id != id) {
                    projection?.let { runCatching { it.stop() } }
                    showAsIs()
                    if (projection == null && shell == null && id != null) RecorderControl.cancel(this)
                    if (recordingId == null && jobs.get() == 0) stopWhenIdle()
                } else {
                    recordingId = id
                    micMuted = false
                    val withCamera = wantsCamera()
                    // Already in the foreground with the screen, the microphone and the camera since prepareScreen.
                    showRecording()
                    if (!startScreen(id, projection, shell)) {
                        recordingId = null
                        RecorderControl.cancel(this)
                        if (jobs.get() == 0) stopWhenIdle()
                    } else {
                        if (withMic) startMic(id)
                        if (withCamera) startCamera(id)
                        RecorderControl.screenStarted()
                        showBubble()
                        main.removeCallbacks(tick)
                        main.post(tick)
                    }
                }
            }
            ACTION_STOP -> {
                recordingId = null
                closeBubble()
                tellGames()
                stopMic()
                camera?.stop()
                camera = null
                val screenRecorder = screen
                screen = null
                foreground(notifications.saving(0f), withMic = false, projection = screenRecorder?.sharesScreen == true)
                if (id != null) {
                    val parts = intent.getStringArrayExtra(EXTRA_PARTS).orEmpty().mapNotNull(::part)
                    RecordingFiles.addJob(this, id, game, parts)
                    // The screen's files close first; then it is saved like any recording.
                    if (screenRecorder != null) {
                        work.execute {
                            ShowTouches.off()
                            screenRecorder.stop()
                            main.post { if (recordingId == null) foreground(notifications.saving(0f), withMic = false) }
                        }
                    }
                    enqueue(id, game, parts)
                } else {
                    screenRecorder?.let {
                        work.execute {
                            ShowTouches.off()
                            it.stop()
                        }
                    }
                }
            }
            ACTION_DROP_SCREEN -> {
                // The countdown was stopped: the screen Android handed over goes back.
                dropPrepared()
                showAsIs()
                if (recordingId == null && jobs.get() == 0) stopWhenIdle()
            }
            ACTION_RESUME -> {
                // Started as a foreground service: it has to show itself before it may stop.
                showAsIs()
                val pending = RecordingFiles.jobs(this).filter { it.id != recordingId && it.id !in queued }
                for (job in pending) enqueue(job.id, job.game, job.parts)
                if (recordingId == null && jobs.get() == 0) stopWhenIdle()
            }
            RecordingNotifications.PAUSE -> RecorderControl.togglePause(this)
            RecordingNotifications.MUTE_MIC -> RecorderControl.toggleMicMute()
            RecordingNotifications.MUTE_GAME -> RecorderControl.toggleGameMute(this)
            RecordingNotifications.STOP -> RecorderControl.stop(this)
            ACTION_ICON_SHOWN, ACTION_ICON_GONE -> {
                // From a patched game's icon, with the PendingIntent it was told of.
                if (recordingId != null && game != null) GameIcons.heard(game, intent.action == ACTION_ICON_SHOWN)
                if (recordingId == null && prepared == null && mic == null && jobs.get() == 0) stopWhenIdle()
            }
            else -> if (mic == null && recordingId == null && jobs.get() == 0) stopWhenIdle()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (current === this) current = null
        dropPrepared()
        camera?.stop()
        camera = null
        // The phone's own touch dots come back even when the service is ended early.
        Thread { ShowTouches.off() }.start()
        main.removeCallbacks(tick)
        closeBubble()
        stopMic()
        work.shutdown()
        super.onDestroy()
    }

    // In the foreground as it is now: recording, or saving.
    private fun showAsIs() {
        if (recordingId != null) {
            foreground(notifications.recording(RecorderControl.running, ::control), mic != null, projection = screen?.sharesScreen == true, withCamera = camera != null)
        } else {
            foreground(notifications.saving(0f), withMic = false)
        }
    }

    // In the app's language, as the game's icon is.
    private fun showBubble() {
        val shown = bubble ?: RecorderBubble(LocaleManager.wrap(this)).also { bubble = it }
        GameIcons.changed = { bubble?.update() }
        shown.update()
    }

    private fun closeBubble() {
        GameIcons.changed = null
        bubble?.close()
        bubble = null
    }

    private fun stopWhenIdle() {
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun control(action: String): PendingIntent =
        PendingIntent.getService(this, action.hashCode(), Intent(this, RecordingService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun showRecording() {
        if (recordingId != null) notifications.show(RecordingNotifications.RECORDING, notifications.recording(RecorderControl.running, ::control))
    }

    // The recording as it is now, or that it ended, to the patched games.
    private fun tellGames() = toGames.send(RecorderControl.running?.takeIf { recordingId != null }, ::control, ::iconControl)

    private fun iconControl(game: String, onScreen: Boolean): PendingIntent {
        val action = if (onScreen) ACTION_ICON_SHOWN else ACTION_ICON_GONE
        val intent = Intent(this, RecordingService::class.java).setAction(action).putExtra(EXTRA_GAME, game)
        return PendingIntent.getService(this, (action + game).hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun projectionFor(result: Int, answer: Intent): MediaProjection? {
        val manager = getSystemService(MediaProjectionManager::class.java) ?: return null
        return runCatching { manager.getMediaProjection(result, answer) }.onFailure { Log.e(TAG, "Android did not hand the screen over", it) }.getOrNull()
    }

    private fun dropPrepared() {
        preparedShell = null
        val projection = prepared ?: return
        prepared = null
        runCatching { projection.stop() }
    }

    private fun startScreen(id: String, projection: MediaProjection?, shell: IGameDisplayUserService?): Boolean {
        val values = RecorderConfig.values(this)
        val audio = RecorderSettings.audio(values[RecorderSettings.AUDIO_KEY])
        val withSound = audio == RecorderSettings.INTERNAL || audio == RecorderSettings.BOTH
        val recorder = ScreenRecorder(this, projection, shell.takeIf { projection == null }, RecordingFiles.screen(this, id), values, withSound, synchronized(leftOut) { leftOut.toSet() })
        val started = runCatching { recorder.start() }.onFailure { Log.e(TAG, "The screen recording did not start", it) }.getOrDefault(false)
        if (!started) {
            runCatching { projection?.stop() }
            // Shizuku's copy failed: the next recording asks Android instead.
            if (projection == null) ShellRecording.failed = true
            return false
        }
        screen = recorder
        if (RecorderSettings.showTouches(values)) work.execute { ShowTouches.on() }
        return true
    }

    private fun wantsCamera(): Boolean =
        checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED && RecorderSettings.camera(RecorderConfig.values(this))

    private fun startCamera(id: String) {
        val recorder = CameraRecorder(this, RecordingFiles.recording(this, id))
        if (recorder.start()) camera = recorder else Log.w(TAG, "The front camera could not be recorded")
    }

    private fun startMic(id: String) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "No microphone permission: recording without the microphone")
            return
        }
        val values = RecorderConfig.values(this)
        val recorder = MicRecorder(RecordingFiles.recording(this, id), RecorderSettings.micNoise(values), RecorderSettings.micEcho(values))
        recorder.muted = micMuted
        if (recorder.start()) mic = recorder else Log.w(TAG, "The microphone could not be opened")
    }

    private fun stopMic() {
        mic?.stop()
        mic = null
    }

    private fun enqueue(id: String, game: String?, parts: List<RecorderControl.EnginePart>) {
        if (!queued.add(id)) return
        jobs.incrementAndGet()
        work.execute { finishRecording(id, game, parts) }
    }

    private fun finishRecording(id: String, game: String?, parts: List<RecorderControl.EnginePart>) {
        val folder = RecordingFiles.recording(this, id)
        var saved: Uri? = null
        // Thrown away from the recordings screen while it waited its turn.
        if (!folder.isDirectory) {
            RecordingFiles.removeJob(this, id)
            queued.remove(id)
            if (jobs.decrementAndGet() == 0) main.post { if (recordingId == null && mic == null && jobs.get() == 0) stopWhenIdle() }
            return
        }
        try {
            // The screen's part, then each session of a game's engine, into the recording's folder.
            Log.i(TAG, "Recording $id: saving starts")
            val screenReady = RecordingFiles.awaitDone(RecordingFiles.screen(this, id))
            val gamesReady = parts.map { RecordingFiles.collect(this, id, it) }.all { it }
            if (!screenReady || !gamesReady) Log.w(TAG, "Recording $id was not closed in time; what it wrote is saved")
            val values = RecorderConfig.values(this)
            var shown = -1
            RecordingHistory.progress(id, 0f)
            saved = RecordingFinisher.finish(this, folder, game, values, allowTree = true) { done ->
                RecordingHistory.progress(id, done)
                val percent = (done * 100).toInt()
                if (percent != shown) {
                    shown = percent
                    if (recordingId == null) notifications.show(RecordingNotifications.RECORDING, notifications.saving(done))
                    else notifications.show(RecordingNotifications.SAVING, notifications.saving(done))
                }
            }
        } catch (error: Exception) {
            Log.w(TAG, "Recording $id could not be saved", error)
        } finally {
            // Saved, or kept with its failure marked: either way it is not tried again by itself.
            RecordingFiles.removeJob(this, id)
            RecordingHistory.ended(id)
            queued.remove(id)
            // Stopped from the recordings screen: no word that it failed.
            if (!RecordingFinisher.stopped(folder)) notifications.show(RecordingNotifications.RESULT + id.hashCode(), notifications.result(saved))
            runCatching { getSystemService(android.app.NotificationManager::class.java).cancel(RecordingNotifications.SAVING) }
            if (jobs.decrementAndGet() == 0) main.post { if (recordingId == null && mic == null && jobs.get() == 0) stopWhenIdle() }
        }
    }

    // In the foreground for as long as it records or saves. The microphone needs its own type; when
    // Android refuses it (the app was not in use when the recording started), it goes on without.
    private fun foreground(notification: android.app.Notification, withMic: Boolean, projection: Boolean = false, withCamera: Boolean = false) {
        val processing = if (Build.VERSION.SDK_INT >= 35) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING else ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        val micGranted = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val screenType = if (projection && Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION else 0
        val micType = if (Build.VERSION.SDK_INT >= 30 && withMic && micGranted) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        val cameraType = if (Build.VERSION.SDK_INT >= 30 && withCamera) ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA else 0
        // The fullest first; what Android refuses (the camera or the microphone from the background) goes.
        val types = buildList {
            if (Build.VERSION.SDK_INT >= 29) {
                add(processing or screenType or micType or cameraType)
                add(processing or screenType or micType)
                add(processing or screenType)
            }
            add(0)
        }.distinct()
        for (type in types) {
            val shown = runCatching {
                if (type == 0) startForeground(RecordingNotifications.RECORDING, notification) else startForeground(RecordingNotifications.RECORDING, notification, type)
            }
            if (shown.isSuccess) return
            Log.e(TAG, "Android refused the recording's foreground service (type $type)", shown.exceptionOrNull())
        }
    }

    companion object {
        private const val TAG = "RecordingService"
        private const val ACTION_STOP = "stop"
        private const val ACTION_RESUME = "resume"
        private const val ACTION_START_SCREEN = "start_screen"
        private const val ACTION_PREPARE_SCREEN = "prepare_screen"
        private const val ACTION_PREPARE_SHELL_SCREEN = "prepare_shell_screen"
        private const val ACTION_DROP_SCREEN = "drop_screen"
        private const val ACTION_ICON_SHOWN = "icon_shown"
        private const val ACTION_ICON_GONE = "icon_gone"
        private const val EXTRA_RESULT = "result"
        private const val EXTRA_ANSWER = "answer"
        private const val EXTRA_ID = "id"
        private const val EXTRA_GAME = "game"
        private const val EXTRA_MIC = "mic"
        private const val EXTRA_PARTS = "parts"

        @Volatile private var current: RecordingService? = null
        @Volatile private var micMuted = false


        /**
         * Android let the whole screen be recorded: [result] and [answer] are its answer. Sent at once,
         * while its question is still in front: the service may only come to the foreground then.
         */
        fun prepareScreen(context: Context, mic: Boolean, result: Int, answer: Intent) = send(
            context,
            Intent(context, RecordingService::class.java).setAction(ACTION_PREPARE_SCREEN).putExtra(EXTRA_MIC, mic).putExtra(EXTRA_RESULT, result).putExtra(EXTRA_ANSWER, answer),
        )

        /**
         * The screen is to be copied by Shizuku's process: the service comes to the foreground now, as
         * [prepareScreen] does. False when Android refused to start it.
         */
        fun prepareShellScreen(context: Context, mic: Boolean): Boolean = runCatching {
            context.startForegroundService(Intent(context, RecordingService::class.java).setAction(ACTION_PREPARE_SHELL_SCREEN).putExtra(EXTRA_MIC, mic))
        }.onFailure { Log.w(TAG, "Could not start the recording service for Shizuku's copy", it) }.isSuccess

        /**
         * The countdown ended: the screen handed over by [prepareScreen] is recorded as [id]. The
         * service is in the foreground since then, so it is only sent the start: a foreground start
         * now, perhaps from the background, could be refused.
         */
        fun startedScreen(context: Context, game: String?, id: String, mic: Boolean) {
            val intent = Intent(context, RecordingService::class.java).setAction(ACTION_START_SCREEN).putExtra(EXTRA_ID, id).putExtra(EXTRA_GAME, game).putExtra(EXTRA_MIC, mic)
            runCatching { context.startService(intent) }.onFailure {
                Log.e(TAG, "Could not reach the recording service", it)
                RecorderControl.cancel(context)
            }
        }

        /** The countdown was stopped before the screen's recording began. */
        fun dropScreen(context: Context) {
            if (current?.prepared != null || current?.preparedShell != null) send(context, Intent(context, RecordingService::class.java).setAction(ACTION_DROP_SCREEN))
        }

        fun setScreenPaused(paused: Boolean) {
            current?.screen?.setPaused(paused)
        }

        fun setScreenGameMuted(muted: Boolean) {
            current?.screen?.setGameMuted(muted)
        }

        /** The recording stopped: it is saved, with the engine's [parts] of it. */
        fun stopped(context: Context, game: String?, id: String, parts: List<RecorderControl.EnginePart>) = send(
            context,
            Intent(context, RecordingService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_ID, id).putExtra(EXTRA_GAME, game)
                .putExtra(EXTRA_PARTS, parts.map { "${it.game} ${it.host.name} ${it.session}" }.toTypedArray()),
        )

        /** A game's engine records its sound from now: the screen's sound leaves out [uid]. */
        fun leaveOutOfScreenSound(uid: Int) {
            current?.let { service -> service.leftOut += uid; service.screen?.leaveOut(uid) }
        }

        private fun part(line: String): RecorderControl.EnginePart? {
            val fields = line.split(' ')
            val host = RecorderHost.entries.firstOrNull { it.name == fields.getOrNull(1) } ?: return null
            return RecorderControl.EnginePart(fields.getOrNull(0) ?: return null, fields.getOrNull(2) ?: return null, host)
        }

        /** Saves the recordings whose saving was cut off. Call it while the app is in the foreground. */
        fun resumePending(context: Context) {
            if (RecordingFiles.jobs(context).isNotEmpty()) send(context, Intent(context, RecordingService::class.java).setAction(ACTION_RESUME))
        }

        /** The microphone of the running recording is silent, or heard again. */
        fun setMicMuted(muted: Boolean) {
            micMuted = muted
            current?.mic?.muted = muted
        }

        /** Pause or mute changed: the recording's notification follows, and the patched games are told. */
        fun refresh() {
            current?.let { service ->
                service.main.post {
                    service.showRecording()
                    service.tellGames()
                }
            }
        }

        private fun send(context: Context, intent: Intent) {
            runCatching { context.startForegroundService(intent) }.onFailure { Log.e(TAG, "Could not start the recording service", it) }
        }
    }
}
