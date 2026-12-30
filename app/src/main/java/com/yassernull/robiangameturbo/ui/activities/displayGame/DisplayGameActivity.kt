// A game on its separate screen (Shizuku), shown through frame generation in this activity
package com.yassernull.robiangameturbo.ui.activities.displayGame

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.FileObserver
import android.os.Handler
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.annotation.StringRes
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.display.GameDisplay
import com.yassernull.robiangameturbo.core.display.ScreenSize
import com.yassernull.robiangameturbo.core.display.TouchMapper
import com.yassernull.robiangameturbo.core.display.TouchScale
import com.yassernull.robiangameturbo.core.display.screenSize
import com.yassernull.robiangameturbo.core.display.viewOrientation
import com.yassernull.robiangameturbo.core.graphics.Upscaler
import com.yassernull.robiangameturbo.core.managers.LocaleManager
import com.yassernull.robiangameturbo.core.preferences.appConfigFile
import com.yassernull.robiangameturbo.core.preferences.readAppConfig
import com.yassernull.robiangameturbo.screen.TouchSensitivity
import com.yassernull.robiangameturbo.services.GameDisplayCodes
import top.niunaijun.blackbox.core.NativeCore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private const val TAG = "DisplayGame"

// How long the view may wait, as it goes away, for the screen to stop drawing into the frames it shows.
private const val STOP_WAIT_SECONDS = 3L

/**
 * Opens the game on a separate screen Shizuku makes and shows that screen here, through frame
 * generation, full screen. Touches and keys go to the game.
 *
 * The screen follows this view: hidden (home, phone locked), its surface is taken away and the game
 * stops as with the phone's screen off; closed, the screen is released and the game moves to the
 * phone's screen with its session. The view does not restart on a turn (configChanges), so a
 * destroy is always a close.
 */
class DisplayGameActivity : ComponentActivity(), SurfaceHolder.Callback {
    private lateinit var game: String

    // Binder calls and the engine's start and stop run here, in order, off the main thread.
    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val mapper = TouchMapper()

    // Read on the main thread (touches); written on the worker.
    @Volatile private var touchScale = TouchScale(1f, 1f)
    @Volatile private var viewWidth = 0

    // The worker's own.
    private var screenId = -1
    private var screen: ScreenSize? = null
    private var launched = false
    private var showing: Pair<Int, Int>? = null
    private var profileObserver: FileObserver? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        game = intent.getStringExtra(EXTRA_GAME).orEmpty()
        if (game.isEmpty()) {
            finish()
            return
        }
        requestedOrientation = viewOrientation(gameOrientation(game))
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        val view = SurfaceView(this)
        view.holder.addCallback(this)
        view.isFocusable = true
        view.isFocusableInTouchMode = true
        view.setOnTouchListener { _, event -> forwardTouch(event) }
        setContentView(view)
        view.requestFocus()
        // Back belongs to the game: its menus use it. Home leaves the game, paused.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                forwardKeyPress(KeyEvent.KEYCODE_BACK)
            }
        })
        val phone = (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)
        NativeCore.setVirtualDisplayMaxRefreshRate(phone?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 0f)
        applyProfile()
        followProfile()
    }

    override fun onDestroy() {
        profileObserver?.stopWatching()
        if (::game.isInitialized && game.isNotEmpty()) {
            worker.execute {
                runCatching { GameDisplay.current()?.setSurface(null) }
                NativeCore.stopDisplayGame()
                GameDisplay.stop()
            }
        }
        worker.shutdown()
        super.onDestroy()
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        val output = holder.surface
        if (width <= 0 || height <= 0 || !output.isValid) return
        viewWidth = width
        worker.execute { show(output, width, height) }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // The frames shown into this surface must stop before it goes: the screen first, then the engine.
        runCatching {
            worker.submit {
                runCatching { GameDisplay.current()?.setSurface(null) }
                NativeCore.stopDisplayGame()
                showing = null
            }.get(STOP_WAIT_SECONDS, TimeUnit.SECONDS)
        }.onFailure { Log.w(TAG, "The screen did not stop in time", it) }
    }

    /** Worker: starts the engine on [output] and points the screen at it, making and opening it the first time. */
    private fun show(output: Surface, width: Int, height: Int) {
        if (showing == width to height) return
        val service = GameDisplay.connect(this) ?: return fail(R.string.display_error_shizuku)
        try {
            if (screenId >= 0) service.setSurface(null)
            val profile = readAppConfig(this, game)
            val size = screenSize(width, height, resources.displayMetrics.densityDpi, profile.getProperty("SCREEN_RESOLUTION"))
            val upscaler = Upscaler.mode(profile.getProperty(Upscaler.KEY))
            val reader = NativeCore.startDisplayGame(output, size.width, size.height, upscaler, width, height)
                ?: return fail(R.string.display_error_frames)
            if (screenId < 0) {
                val id = service.createDisplay(reader, size.width, size.height, size.dpi, 0f, GameDisplay.runsAsRoot())
                if (id < 0) return fail(if (id == GameDisplayCodes.UNSUPPORTED) R.string.display_error_android else R.string.display_error_screen)
                screenId = id
                Log.i(TAG, "Screen $id for $game: ${service.describe()}")
            } else {
                if (size != screen) service.resize(size.width, size.height, size.dpi)
                service.setSurface(reader)
            }
            screen = size
            showing = width to height
            touchScale = TouchScale.of(width, height, size.width, size.height)
            if (!launched) {
                val started = service.launch(game)
                if (started < 0) return fail(R.string.home_cannot_launch)
                launched = true
            }
        } catch (error: RemoteException) {
            Log.w(TAG, "The screen service stopped", error)
            fail(R.string.display_error_shizuku)
        }
    }

    /** Worker: tells the player why and closes; the game, if it was opened, moves to the phone's screen. */
    private fun fail(@StringRes message: Int) {
        main.post {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            finish()
        }
    }

    private fun forwardTouch(event: MotionEvent): Boolean {
        val service = GameDisplay.current() ?: return true
        val mapped = mapper.map(event, viewWidth, touchScale)
        try {
            service.injectMotion(mapped)
        } catch (_: RemoteException) {
            // The service stopped; show() closes the view on its next call.
        } finally {
            mapped.recycle()
        }
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (forwards(event.keyCode)) {
            runCatching { GameDisplay.current()?.injectKey(event) }
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        // Gamepad sticks: the game's screen has no focus on the phone's own.
        if ((event.source and InputDevice.SOURCE_CLASS_JOYSTICK) == 0) return super.dispatchGenericMotionEvent(event)
        runCatching { GameDisplay.current()?.injectMotion(event) }
        return true
    }

    private fun forwardKeyPress(code: Int) {
        val service = GameDisplay.current() ?: return
        val now = SystemClock.uptimeMillis()
        runCatching {
            service.injectKey(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
            service.injectKey(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
        }
    }

    /** Volume, power and the like stay the phone's; back comes through the back callback. */
    private fun forwards(code: Int): Boolean = when (code) {
        KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_VOLUME_MUTE,
        KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_HOME, KeyEvent.KEYCODE_APP_SWITCH, KeyEvent.KEYCODE_BACK,
        -> false
        else -> true
    }

    /** The game's settings apply to the engine in this process, as they are now and as they change. */
    private fun applyProfile() {
        val file = appConfigFile(this, game)
        val text = runCatching { file.readText() }.getOrDefault("")
        NativeCore.applyVirtualConfig(text)
        mapper.adjustment = TouchSensitivity.adjustment(
            readAppConfig(this, game).getProperty(TouchSensitivity.KEY),
        )
    }

    private fun followProfile() {
        val dir = appConfigFile(this, game).parentFile ?: return
        dir.mkdirs()
        val events = FileObserver.CLOSE_WRITE or FileObserver.MOVED_TO
        val written: (String?) -> Unit = { name -> if (name == game) main.post { applyProfile() } }
        val observer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            object : FileObserver(dir, events) {
                override fun onEvent(event: Int, path: String?) = written(path)
            }
        } else {
            @Suppress("DEPRECATION")
            object : FileObserver(dir.path, events) {
                override fun onEvent(event: Int, path: String?) = written(path)
            }
        }
        observer.startWatching()
        profileObserver = observer
    }

    /** What the game's launcher activity asks for (ActivityInfo.screenOrientation). */
    private fun gameOrientation(packageName: String): Int = runCatching {
        val component = packageManager.getLaunchIntentForPackage(packageName)?.component ?: return@runCatching ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        packageManager.getActivityInfo(component, 0).screenOrientation
    }.getOrDefault(ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED)

    companion object {
        private const val EXTRA_GAME = "game"

        fun intent(context: Context, game: String): Intent = Intent(context, DisplayGameActivity::class.java)
            .putExtra(EXTRA_GAME, game)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
