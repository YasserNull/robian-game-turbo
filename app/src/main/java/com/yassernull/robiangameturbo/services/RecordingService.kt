package com.yassernull.robiangameturbo.services

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import com.yassernull.robiangameturbo.core.preferences.readAppConfig
import com.yassernull.robiangameturbo.core.recorder.CameraRecorder
import com.yassernull.robiangameturbo.core.recorder.MicRecorder
import com.yassernull.robiangameturbo.core.recorder.RecorderControl
import com.yassernull.robiangameturbo.core.recorder.RecorderHost
import com.yassernull.robiangameturbo.core.recorder.RecorderSettings
import com.yassernull.robiangameturbo.core.recorder.RecordingFiles
import com.yassernull.robiangameturbo.core.recorder.RecordingFinisher
import com.yassernull.robiangameturbo.core.recorder.RecordingNotifications
import com.yassernull.robiangameturbo.core.recorder.ScreenRecorder
import com.yassernull.robiangameturbo.core.recorder.ShowTouches
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

/**
 * The app's part of a recording in the virtual environment and the module: the microphone and the
 * recording's notification with its controls while it runs, then the saved video (frame blending,
 * sound, the file), one recording at a time, with its progress in a notification. It stays in the
 * foreground until every recording is saved, so closing the app or the game does not stop it; a
 * recording whose saving was cut off (the phone restarted) is saved the next time the app opens.
 * A patched game does both in its own process.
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
    private var camera: CameraRecorder? = null

    // The chip and the notification's time follow the recording each second while it is paused,
    // when the chronometer does not run.
    private val tick = object : Runnable {
        override fun run() {
            if (recordingId == null) return
            if (RecorderControl.paused) showRecording()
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
            ACTION_START -> {
                recordingId = id
                micMuted = false
                val withMic = intent.getBooleanExtra(EXTRA_MIC, false)
                val withCamera = game != null && wantsCamera(game)
                foreground(notifications.recording(RecorderControl.running, ::control), withMic, withCamera = withCamera)
                if (id != null && withMic) startMic(id)
                if (id != null && withCamera) startCamera(id)
                main.removeCallbacks(tick)
                main.post(tick)
            }
            ACTION_START_SCREEN -> {
                val withMic = intent.getBooleanExtra(EXTRA_MIC, false)
                val answer = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_ANSWER, Intent::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_ANSWER)
                if (id == null || game == null || answer == null || RecorderControl.running?.id != id) {
                    // Started as a foreground service: it shows itself, whatever it does next.
                    showAsIs()
                    if (recordingId == null && jobs.get() == 0) stopWhenIdle()
                } else {
                    recordingId = id
                    micMuted = false
                    // In the foreground as a screen recording before Android hands the screen over.
                    val withCamera = wantsCamera(game)
                    foreground(notifications.recording(RecorderControl.running, ::control), withMic, projection = true, withCamera = withCamera)
                    if (!startScreen(id, game, intent.getIntExtra(EXTRA_RESULT, 0), answer)) {
                        recordingId = null
                        RecorderControl.cancel(this)
                        if (jobs.get() == 0) stopWhenIdle()
                    } else {
                        if (withMic) startMic(id)
                        if (withCamera) startCamera(id)
                        RecorderControl.screenStarted()
                        main.removeCallbacks(tick)
                        main.post(tick)
                    }
                }
            }
            ACTION_STOP -> {
                recordingId = null
                stopMic()
                camera?.stop()
                camera = null
                val screenRecorder = screen
                screen = null
                foreground(notifications.saving(0f), withMic = false, projection = screenRecorder != null)
                if (id != null && game != null) {
                    val host = RecorderHost.entries.getOrNull(intent.getIntExtra(EXTRA_HOST, 0)) ?: RecorderHost.VIRTUAL
                    RecordingFiles.addJob(this, id, game, host)
                    // The screen's files close first; then it is saved like any recording.
                    if (screenRecorder != null) {
                        work.execute {
                            ShowTouches.off()
                            screenRecorder.stop()
                            main.post { if (recordingId == null) foreground(notifications.saving(0f), withMic = false) }
                        }
                    }
                    enqueue(id, game, host)
                } else {
                    screenRecorder?.let {
                        work.execute {
                            ShowTouches.off()
                            it.stop()
                        }
                    }
                }
            }
            ACTION_RESUME -> {
                // Started as a foreground service: it has to show itself before it may stop.
                showAsIs()
                val pending = RecordingFiles.jobs(this).filter { it.id != recordingId && it.id !in queued }
                for (job in pending) enqueue(job.id, job.game, job.host)
                if (recordingId == null && jobs.get() == 0) stopWhenIdle()
            }
            RecordingNotifications.PAUSE -> RecorderControl.togglePause(this)
            RecordingNotifications.MUTE_MIC -> RecorderControl.toggleMicMute()
            RecordingNotifications.MUTE_GAME -> RecorderControl.toggleGameMute(this)
            RecordingNotifications.STOP -> RecorderControl.stop(this)
            else -> if (mic == null && recordingId == null && jobs.get() == 0) stopWhenIdle()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (current === this) current = null
        camera?.stop()
        camera = null
        // The phone's own touch dots come back even when the service is ended early.
        Thread { ShowTouches.off() }.start()
        main.removeCallbacks(tick)
        stopMic()
        work.shutdown()
        super.onDestroy()
    }

    // In the foreground as it is now: recording, or saving.
    private fun showAsIs() {
        if (recordingId != null) {
            foreground(notifications.recording(RecorderControl.running, ::control), mic != null, projection = screen != null, withCamera = camera != null)
        } else {
            foreground(notifications.saving(0f), withMic = false)
        }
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

    private fun startScreen(id: String, game: String, result: Int, answer: Intent): Boolean {
        val manager = getSystemService(MediaProjectionManager::class.java) ?: return false
        val projection = runCatching { manager.getMediaProjection(result, answer) }.onFailure { Log.e(TAG, "Android did not hand the screen over", it) }.getOrNull() ?: return false
        val values = readAppConfig(this, game).let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } }
        val audio = RecorderSettings.audio(values[RecorderSettings.AUDIO_KEY])
        val withSound = audio == RecorderSettings.INTERNAL || audio == RecorderSettings.BOTH
        val recorder = ScreenRecorder(this, projection, RecordingFiles.recording(this, id), values, withSound)
        val started = runCatching { recorder.start() }.onFailure { Log.e(TAG, "The screen recording did not start", it) }.getOrDefault(false)
        if (!started) {
            runCatching { projection.stop() }
            return false
        }
        screen = recorder
        if (RecorderSettings.showTouches(values)) work.execute { ShowTouches.on() }
        return true
    }

    private fun wantsCamera(game: String): Boolean =
        checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            RecorderSettings.camera(readAppConfig(this, game).let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } })

    private fun startCamera(id: String) {
        val recorder = CameraRecorder(this, RecordingFiles.recording(this, id))
        if (recorder.start()) camera = recorder else Log.w(TAG, "The front camera could not be recorded")
    }

    private fun startMic(id: String) {
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.w(TAG, "No microphone permission: recording without the microphone")
            return
        }
        val values = RecorderControl.running?.game?.let { game -> readAppConfig(this, game).let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } } }.orEmpty()
        val recorder = MicRecorder(RecordingFiles.recording(this, id), RecorderSettings.micNoise(values), RecorderSettings.micEcho(values))
        recorder.muted = micMuted
        if (recorder.start()) mic = recorder else Log.w(TAG, "The microphone could not be opened")
    }

    private fun stopMic() {
        mic?.stop()
        mic = null
    }

    private fun enqueue(id: String, game: String, host: RecorderHost) {
        if (!queued.add(id)) return
        jobs.incrementAndGet()
        work.execute { finishRecording(id, game, host) }
    }

    private fun finishRecording(id: String, game: String, host: RecorderHost) {
        val folder = RecordingFiles.recording(this, id)
        var saved: Uri? = null
        try {
            val ready = if (host == RecorderHost.MODULE) RecordingFiles.fetchFromGame(this, game, id) else RecordingFiles.awaitDone(folder)
            if (!ready) Log.w(TAG, "Recording $id was not closed by the game; what it wrote is saved")
            val values = readAppConfig(this, game).let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } }
            var shown = -1
            saved = RecordingFinisher.finish(this, folder, game, values, allowTree = true) { done ->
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
            queued.remove(id)
            notifications.show(RecordingNotifications.RESULT + id.hashCode(), notifications.result(saved))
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
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val ACTION_RESUME = "resume"
        private const val ACTION_START_SCREEN = "start_screen"
        private const val EXTRA_RESULT = "result"
        private const val EXTRA_ANSWER = "answer"
        private const val EXTRA_ID = "id"
        private const val EXTRA_GAME = "game"
        private const val EXTRA_HOST = "host"
        private const val EXTRA_MIC = "mic"

        @Volatile private var current: RecordingService? = null
        @Volatile private var micMuted = false

        /** A recording of [game] started: the microphone too when [mic]. */
        fun started(context: Context, game: String, id: String, mic: Boolean) = send(context, Intent(context, RecordingService::class.java).setAction(ACTION_START).putExtra(EXTRA_ID, id).putExtra(EXTRA_GAME, game).putExtra(EXTRA_MIC, mic))

        /** Android let the whole screen be recorded for [id]: [result] and [answer] are its answer. */
        fun startedScreen(context: Context, game: String, id: String, mic: Boolean, result: Int, answer: Intent) = send(
            context,
            Intent(context, RecordingService::class.java).setAction(ACTION_START_SCREEN).putExtra(EXTRA_ID, id).putExtra(EXTRA_GAME, game)
                .putExtra(EXTRA_MIC, mic).putExtra(EXTRA_RESULT, result).putExtra(EXTRA_ANSWER, answer),
        )

        fun setScreenPaused(paused: Boolean) {
            current?.screen?.setPaused(paused)
        }

        fun setScreenGameMuted(muted: Boolean) {
            current?.screen?.setGameMuted(muted)
        }

        /** The recording stopped: it is saved. */
        fun stopped(context: Context, game: String, id: String, host: RecorderHost) = send(context, Intent(context, RecordingService::class.java).setAction(ACTION_STOP).putExtra(EXTRA_ID, id).putExtra(EXTRA_GAME, game).putExtra(EXTRA_HOST, host.ordinal))

        /** Saves the recordings whose saving was cut off. Call it while the app is in the foreground. */
        fun resumePending(context: Context) {
            if (RecordingFiles.jobs(context).isNotEmpty()) send(context, Intent(context, RecordingService::class.java).setAction(ACTION_RESUME))
        }

        /** The microphone of the running recording is silent, or heard again. */
        fun setMicMuted(muted: Boolean) {
            micMuted = muted
            current?.mic?.muted = muted
        }

        /** Pause or mute changed: the recording's notification follows. */
        fun refresh() {
            current?.let { service -> service.main.post { service.showRecording() } }
        }

        private fun send(context: Context, intent: Intent) {
            runCatching { context.startForegroundService(intent) }.onFailure { Log.e(TAG, "Could not start the recording service", it) }
        }
    }
}
