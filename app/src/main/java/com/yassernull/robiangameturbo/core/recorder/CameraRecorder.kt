package com.yassernull.robiangameturbo.core.recorder

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.display.DisplayManager
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Range
import android.util.Size
import android.view.Display
import android.view.Surface
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The front camera beside a recording, for a picture of the player over the video: [FILE] in the
 * recording's folder, turned upright, and in [START_FILE] the System.nanoTime of its start, so it
 * is laid on the recording's clock when it is saved (PictureInPicture).
 */
internal class CameraRecorder(private val context: Context, private val folder: File) {
    private val thread = HandlerThread("RecorderCamera").apply { start() }
    private val handler = Handler(thread.looper)
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var recorder: MediaRecorder? = null
    @Volatile private var recording = false

    /** False when there is no front camera or it cannot be opened (no permission, in use). */
    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val manager = context.getSystemService(CameraManager::class.java) ?: return finish(false)
        val id = runCatching { manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT } }.getOrNull() ?: return finish(false)
        val characteristics = manager.getCameraCharacteristics(id)
        val size = videoSize(characteristics)
        folder.mkdirs()
        val media = (if (Build.VERSION.SDK_INT >= 31) MediaRecorder(context) else @Suppress("DEPRECATION") MediaRecorder()).apply {
            setVideoSource(MediaRecorder.VideoSource.SURFACE)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setOutputFile(File(folder, FILE).path)
            setVideoEncoder(MediaRecorder.VideoEncoder.H264)
            setVideoEncodingBitRate(BITRATE)
            setVideoFrameRate(FPS)
            setVideoSize(size.width, size.height)
            setOrientationHint(rotation(characteristics))
        }
        if (runCatching { media.prepare() }.isFailure) {
            media.release()
            return finish(false)
        }
        recorder = media
        // Everything the camera answers comes on its own thread; this one waits for the end of it.
        val done = CountDownLatch(1)
        runCatching {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    camera = device
                    if (runCatching { startSession(device, media, done) }.isFailure) done.countDown()
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    done.countDown()
                }

                override fun onError(device: CameraDevice, error: Int) {
                    Log.w(TAG, "The front camera failed: $error")
                    device.close()
                    done.countDown()
                }
            }, handler)
        }.onFailure {
            Log.w(TAG, "The front camera cannot be opened", it)
            done.countDown()
        }
        done.await(5, TimeUnit.SECONDS)
        if (!recording) stop()
        return recording
    }

    // On the camera's thread: the recorder starts once the session is ready, then [done] is counted down.
    private fun startSession(device: CameraDevice, media: MediaRecorder, done: CountDownLatch) {
        val surface = media.surface
        @Suppress("DEPRECATION")
        device.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
            override fun onConfigured(created: CameraCaptureSession) {
                session = created
                runCatching {
                    val request = device.createCaptureRequest(CameraDevice.TEMPLATE_RECORD).apply {
                        addTarget(surface)
                        set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, Range(FPS, FPS))
                    }
                    created.setRepeatingRequest(request.build(), null, handler)
                    media.start()
                    File(folder, START_FILE).writeText(System.nanoTime().toString())
                    recording = true
                }.onFailure { Log.w(TAG, "The front camera did not start recording", it) }
                done.countDown()
            }

            override fun onConfigureFailed(failed: CameraCaptureSession) {
                done.countDown()
            }
        }, handler)
    }

    fun stop() {
        runCatching { session?.stopRepeating() }
        if (recording) runCatching { recorder?.stop() }.onFailure { Log.w(TAG, "The camera's file did not close", it) }
        recording = false
        recorder?.release()
        recorder = null
        session?.close()
        session = null
        camera?.close()
        camera = null
        thread.quitSafely()
    }

    private fun finish(result: Boolean): Boolean {
        thread.quitSafely()
        return result
    }

    // A small size is enough for a picture in a corner.
    private fun videoSize(characteristics: CameraCharacteristics): Size {
        val sizes = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)?.getOutputSizes(MediaRecorder::class.java).orEmpty()
        return sizes.filter { it.width <= 1280 && it.height <= 720 }.maxByOrNull { it.width * it.height } ?: sizes.minByOrNull { it.width * it.height } ?: Size(640, 480)
    }

    // Upright on the screen as it is turned now; a front camera is a mirror.
    private fun rotation(characteristics: CameraCharacteristics): Int {
        val sensor = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 270
        val display = context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        val turned = when (display?.rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        return (sensor + turned) % 360
    }

    companion object {
        const val FILE = "camera.mp4"
        const val START_FILE = "camera_start_ns"
        private const val FPS = 30
        private const val BITRATE = 4_000_000
        private const val TAG = "RecorderCamera"
    }
}
