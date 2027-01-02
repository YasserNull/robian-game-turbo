package com.yassernull.robiangameturbo.services

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.hardware.display.VirtualDisplayConfig
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import androidx.annotation.RequiresApi
import com.yassernull.robiangameturbo.core.display.GamePlace
import com.yassernull.robiangameturbo.core.display.HeldTouches
import com.yassernull.robiangameturbo.core.display.TouchDelay

/** What createDisplay answers instead of a display id. */
object GameDisplayCodes {
    const val UNSUPPORTED = -1
    const val NO_SURFACE = -2
    const val REFUSED = -3
    const val FAILED = -4
}

/**
 * Runs in Shizuku's process, as the shell user (or root): it makes the game's separate screen, opens
 * the game on it and passes the player's touches to it. The app itself may do none of these.
 *
 * Android's own checks this relies on (frameworks/base, main):
 * - `DisplayManagerService.createVirtualDisplayInternal`: the package named must belong to the
 *   caller, root excepted; TRUSTED and OWN_DISPLAY_GROUP need ADD_TRUSTED_DISPLAY, ALWAYS_UNLOCKED
 *   needs ADD_ALWAYS_UNLOCKED_DISPLAY, SECURE needs CAPTURE_SECURE_VIDEO_OUTPUT (shell has none of
 *   those in its manifest; scrcpy still makes trusted screens as shell, so it is tried first).
 * - `ActivityTaskSupervisor.isCallerAllowedToLaunchOnDisplay`: INTERNAL_SYSTEM_WINDOW, which shell
 *   holds, may open any activity on any screen, trusted or not.
 */
class GameDisplayUserService : IGameDisplayUserService.Stub {
    private val base: Context?
    private var display: VirtualDisplay? = null
    private var trusted = false
    private var refusal: String? = null

    constructor() {
        base = systemContext()
    }

    constructor(context: Context) {
        base = context
    }

    private val shell: Context? by lazy { base?.let(::CallerContext) }

    // Over the game: the copy of the phone's screen and the layer over the game.
    private val over by lazy { OverGameShell(::displayManager) { shell } }

    override fun mirrorPhone(reader: Surface?, width: Int, height: Int, dpi: Int, refreshRate: Float): Int = over.mirrorPhone(reader, width, height, dpi, refreshRate)

    override fun setMirrorSurface(reader: Surface?) = over.setMirrorSurface(reader)

    override fun resizeMirror(width: Int, height: Int, dpi: Int) = over.resizeMirror(width, height, dpi)

    override fun showOver(anchor: Bundle?, width: Int, height: Int): Surface? = over.showOver(anchor, width, height)

    override fun setOverShown(shown: Boolean) = over.setShown(shown)

    override fun releaseOver() = over.release()

    override fun frontPackage(): String? = over.frontPackage()

    override fun describeOver(): String = over.describe()

    // The screen recorder's copy of the phone's screen.
    private val recorder by lazy { RecorderShell(::displayManager) { shell } }

    override fun mirrorForRecording(encoder: Surface?, width: Int, height: Int, dpi: Int, refreshRate: Float): Int = recorder.mirrorScreen(encoder, width, height, dpi, refreshRate)

    override fun releaseRecordingMirror() = recorder.releaseMirror()

    override fun describeRecording(): String = recorder.describe()

    override fun recordSound(leftOut: IntArray?, sampleRate: Int, channels: Int): ParcelFileDescriptor? = recorder.recordSound(leftOut, sampleRate, channels)

    override fun leaveOutOfSound(uid: Int) = recorder.leaveOutOfSound(uid)

    override fun stopSound() = recorder.stopSound()

    override fun leaveOutOfCopies(window: Bundle?): String = over.leaveOutOfCopies(window)

    @Synchronized
    override fun createDisplay(surface: Surface?, width: Int, height: Int, dpi: Int, refreshRate: Float, secure: Boolean): Int {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return GameDisplayCodes.UNSUPPORTED
        if (surface == null || !surface.isValid || width <= 0 || height <= 0 || dpi <= 0) return GameDisplayCodes.NO_SURFACE
        val manager = displayManager() ?: return GameDisplayCodes.FAILED
        releaseDisplay()
        // The trusted screen first: it keeps its own focus, so the game is not paused when the
        // player touches the app, and the keyboard can be placed. Without the permission, a plain
        // one still takes the game: shell may open any activity on any screen.
        val root = android.os.Process.myUid() == ROOT_UID
        val attempts = listOf(TRUSTED_FLAGS, PLAIN_FLAGS)
        for (flags in attempts) {
            val wanted = if (secure && root) flags or FLAG_SECURE else flags
            val config = VirtualDisplayConfig.Builder(NAME, width, height, dpi)
                .setFlags(wanted)
                .setSurface(surface)
                .apply { if (refreshRate > 0f) setRequestedRefreshRate(refreshRate) }
                .build()
            val made = try {
                manager.createVirtualDisplay(config, null, null)
            } catch (error: SecurityException) {
                refusal = error.message
                Log.w(TAG, "Screen with flags 0x${wanted.toString(16)} refused", error)
                continue
            } catch (error: RuntimeException) {
                Log.e(TAG, "Could not make the screen", error)
                return GameDisplayCodes.FAILED
            }
            if (made == null) continue
            display = made
            trusted = flags == TRUSTED_FLAGS
            if (trusted) refusal = null
            val id = made.display.displayId
            keyboardOnPhone(id)
            Log.i(TAG, "Screen $id: ${width}x$height/$dpi, ${if (trusted) "trusted" else "plain"}, flags 0x${wanted.toString(16)}")
            return id
        }
        return GameDisplayCodes.REFUSED
    }

    @Synchronized
    override fun setSurface(surface: Surface?) {
        val shown = surface?.takeIf { it.isValid }
        // Before the screen turns off, while the game's window still takes touches.
        if (shown == null) releaseTouches()
        display?.surface = shown
    }

    @Synchronized
    override fun resize(width: Int, height: Int, dpi: Int) {
        if (width > 0 && height > 0 && dpi > 0) display?.resize(width, height, dpi)
    }

    @Synchronized
    override fun releaseDisplay() {
        releaseTouches()
        display?.release()
        display = null
        placeWatch?.interrupt()
        placeWatch = null
    }

    @Synchronized
    override fun describe(): String = when {
        display == null -> "no screen"
        trusted -> "trusted"
        else -> "plain: ${refusal.orEmpty()}"
    }

    @Synchronized
    override fun launch(packageName: String?): Int {
        val screen = display ?: return GameDisplayCodes.NO_SURFACE
        val context = shell ?: return GameDisplayCodes.FAILED
        if (packageName.isNullOrEmpty()) return GameDisplayCodes.FAILED
        val intent = context.packageManager.getLaunchIntentForPackage(packageName) ?: return GameDisplayCodes.FAILED
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options = ActivityOptions.makeBasic().setLaunchDisplayId(screen.display.displayId).toBundle()
        return startActivity(context.packageName, intent, options).also { if (it >= 0) watchPlace(packageName) }
    }


    // Logs where the system runs the game, every PLACE_EVERY_MS while the screen stays.
    private var placeWatch: Thread? = null

    private fun watchPlace(packageName: String) {
        placeWatch?.interrupt()
        placeWatch = Thread({
            try {
                var last: String? = null
                while (synchronized(this) { display != null }) {
                    val place = GamePlace.describe(packageName)
                    if (place != null && place != last) Log.i(TAG, place)
                    last = place
                    Thread.sleep(PLACE_EVERY_MS)
                }
            } catch (_: InterruptedException) {
                // The screen went.
            }
        }, "GamePlace").apply {
            isDaemon = true
            start()
        }
    }

    override fun injectMotion(event: MotionEvent?) {
        if (event == null) return
        if (event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) &&
            !held.pass(event.actionMasked, event.actionIndex, gestureOf(event))
        ) {
            return
        }
        val sent = withoutFocusChange(event)
        try {
            if (!inject(sent)) {
                touchDelay.refuse(event.actionMasked)
                findRefusalReason()
            }
        } finally {
            if (sent !== event) sent.recycle()
        }
        // After injectInputEvent returns: the time the touch took to reach the game's screen.
        touchDelay.add(event)
        touchDelay.report()?.let { Log.i(TAG, it) }
    }

    private val touchDelay = TouchDelay("passed to the game's screen")

    @Volatile private var reasonLookedAt = 0L

    /**
     * Logs why Android refused a touch: InputDispatcher writes it to the system log
     * ("Inconsistent event: ... reason: ..."), which the service, as shell or root, may read.
     * Once every REASON_EVERY_MS at most, on a thread of its own.
     */
    private fun findRefusalReason() {
        val now = SystemClock.uptimeMillis()
        if (now - reasonLookedAt < REASON_EVERY_MS) return
        reasonLookedAt = now
        Thread({
            val line = runCatching {
                val process = ProcessBuilder("logcat", "-d", "-v", "brief", "-t", "400", "-s", "InputDispatcher").redirectErrorStream(true).start()
                val text = process.inputStream.bufferedReader().use { it.readText() }
                process.waitFor()
                text.lineSequence().lastOrNull { "Inconsistent" in it || "njection" in it }
            }.getOrNull()
            Log.i(TAG, "Touch refused: ${line?.take(REASON_MOST_CHARS) ?: "no reason in InputDispatcher's log"}")
        }, "TouchRefusal").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * A first touch of a finger, marked so it does not move focus. A touch that lands on a window
     * other than the focused one moves focus to it (InputDispatcher's pointer down outside focus),
     * so each tap moved focus from the app's view to the game's screen and the next real touch on
     * the view moved it back: the phone switched its game mode on and off and Android refused the
     * touches injected meanwhile. FLAG_NO_FOCUS_CHANGE (hidden, 0x40) skips that for trusted
     * events, which an injection with INJECT_EVENTS is. Other events go as they are.
     */
    private fun withoutFocusChange(event: MotionEvent): MotionEvent {
        val action = event.actionMasked
        if (!event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) ||
            (action != MotionEvent.ACTION_DOWN && action != MotionEvent.ACTION_POINTER_DOWN) ||
            (event.flags and FLAG_NO_FOCUS_CHANGE) != 0
        ) {
            return event
        }
        val count = event.pointerCount
        val properties = Array(count) { index -> MotionEvent.PointerProperties().also { event.getPointerProperties(index, it) } }
        val coords = Array(count) { index -> MotionEvent.PointerCoords().also { event.getPointerCoords(index, it) } }
        return MotionEvent.obtain(
            event.downTime, event.eventTime, event.action, count, properties, coords, event.metaState,
            event.buttonState, event.xPrecision, event.yPrecision, event.deviceId, event.edgeFlags, event.source,
            event.flags or FLAG_NO_FOCUS_CHANGE,
        )
    }

    private val held = HeldTouches()

    /** One ACTION_CANCEL for the fingers still down on the game's screen, if any. */
    private fun releaseTouches() {
        val gesture = held.release() ?: return
        val count = gesture.pointers.size
        val properties = Array(count) { index ->
            MotionEvent.PointerProperties().apply {
                id = gesture.pointers[index].id
                toolType = gesture.pointers[index].toolType
            }
        }
        val coords = Array(count) { index ->
            MotionEvent.PointerCoords().apply {
                x = gesture.pointers[index].x
                y = gesture.pointers[index].y
                pressure = 1f
                size = 1f
            }
        }
        // Android's checks of injected touches take a cancel only with FLAG_CANCELED.
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) gesture.flags or MotionEvent.FLAG_CANCELED else gesture.flags
        val cancel = MotionEvent.obtain(
            gesture.downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, count, properties, coords,
            gesture.metaState, gesture.buttonState, gesture.xPrecision, gesture.yPrecision, gesture.deviceId,
            gesture.edgeFlags, gesture.source, flags,
        )
        val sent = try {
            inject(cancel)
        } finally {
            cancel.recycle()
        }
        Log.i(TAG, "Touch: $count fingers lifted on the game's screen as it went${if (sent) "" else ", refused by Android"}")
    }

    private fun gestureOf(event: MotionEvent) = HeldTouches.Gesture(
        downTime = event.downTime,
        deviceId = event.deviceId,
        source = event.source,
        metaState = event.metaState,
        buttonState = event.buttonState,
        xPrecision = event.xPrecision,
        yPrecision = event.yPrecision,
        edgeFlags = event.edgeFlags,
        flags = event.flags,
        pointers = List(event.pointerCount) { index ->
            HeldTouches.Pointer(event.getPointerId(index), event.getToolType(index), event.getX(index), event.getY(index))
        },
    )

    override fun injectKey(event: KeyEvent?) {
        if (event != null && !inject(event)) Log.w(TAG, "Android refused ${KeyEvent.keyCodeToString(event.keyCode)} on the game's screen")
    }

    /**
     * InputManager.injectInputEvent with the screen's id set on the event (InputEvent.setDisplayId),
     * without waiting for the game: a touch never holds the app's thread. Needs INJECT_EVENTS, which
     * shell and root have.
     */
    /** False when Android refused the event; true when it took it, or there is no screen to take it. */
    private fun inject(event: InputEvent): Boolean {
        val id = synchronized(this) { display?.display?.displayId } ?: return true
        val injector = input ?: return true
        return try {
            injector.setDisplayId.invoke(event, id)
            injector.inject.invoke(injector.manager, event, INJECT_ASYNC) != false
        } catch (error: ReflectiveOperationException) {
            if (!injectFailed) Log.e(TAG, "Could not pass input to the game", error)
            injectFailed = true
            true
        }
    }

    private class Injector(val manager: InputManager) {
        val inject = InputManager::class.java.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        val setDisplayId = InputEvent::class.java.getMethod("setDisplayId", Int::class.javaPrimitiveType)
    }

    @Volatile private var injectFailed = false

    private val input: Injector? by lazy {
        runCatching { Injector(shell!!.getSystemService(InputManager::class.java)) }
            .onFailure { Log.e(TAG, "No InputManager", it) }
            .getOrNull()
    }

    override fun destroy() {
        releaseDisplay()
        over.release()
        recorder.releaseMirror()
        recorder.stopSound()
    }

    /**
     * IActivityManager.startActivityAsUser as the shell package, for the current user. The app's
     * own startActivity would be checked as the app, which may not open activities on a screen it
     * does not own.
     */
    @SuppressLint("PrivateApi")
    private fun startActivity(callingPackage: String, intent: Intent, options: Bundle): Int = try {
        val serviceManager = Class.forName("android.os.ServiceManager")
        val binder = serviceManager.getMethod("getService", String::class.java).invoke(null, Context.ACTIVITY_SERVICE) as IBinder
        val manager = Class.forName("android.app.IActivityManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
        val start = manager.javaClass.getMethod(
            "startActivityAsUser",
            Class.forName("android.app.IApplicationThread"),
            String::class.java,
            Intent::class.java,
            String::class.java,
            IBinder::class.java,
            String::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Class.forName("android.app.ProfilerInfo"),
            Bundle::class.java,
            Int::class.javaPrimitiveType,
        )
        val result = start.invoke(manager, null, callingPackage, intent, null, null, null, 0, 0, null, options, USER_CURRENT) as Int
        Log.i(TAG, "Opened ${intent.component?.flattenToShortString()} on screen ${display?.display?.displayId}: $result")
        result
    } catch (error: ReflectiveOperationException) {
        Log.e(TAG, "Could not open the game", error)
        GameDisplayCodes.FAILED
    }

    /**
     * The keyboard the game asks for opens on the phone's screen, over the app's view, and types
     * into the game (IWindowManager.setDisplayImePolicy, FALLBACK_DISPLAY). Without it, the game
     * keeps Android's choice.
     */
    @SuppressLint("PrivateApi")
    private fun keyboardOnPhone(displayId: Int) {
        try {
            val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, Context.WINDOW_SERVICE) as IBinder
            val manager = Class.forName("android.view.IWindowManager\$Stub").getMethod("asInterface", IBinder::class.java).invoke(null, binder)
            manager.javaClass.getMethod("setDisplayImePolicy", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType).invoke(manager, displayId, IME_ON_PHONE)
        } catch (error: ReflectiveOperationException) {
            Log.w(TAG, "The keyboard stays where Android puts it", error)
        }
    }

    /** DisplayManager tied to [shell], so Android takes the shell package as the caller's. */
    private fun displayManager(): DisplayManager? {
        val context = shell ?: return null
        return runCatching {
            val constructor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
            constructor.isAccessible = true
            constructor.newInstance(context)
        }.onFailure { Log.e(TAG, "No DisplayManager", it) }.getOrNull()
    }

    /**
     * Names the package that owns this process's user: com.android.shell for the shell user, the
     * context's own for root, which Android does not check.
     */
    private class CallerContext(base: Context) : ContextWrapper(base) {
        private val name = if (android.os.Process.myUid() == SHELL_UID) SHELL_PACKAGE else base.packageName

        override fun getPackageName(): String = name

        override fun getOpPackageName(): String = name

        @RequiresApi(Build.VERSION_CODES.S)
        override fun getAttributionSource(): AttributionSource = AttributionSource.Builder(android.os.Process.myUid())
            .setPackageName(name)
            .build()

        override fun getApplicationContext(): Context = this
    }

    companion object {
        private const val TAG = "GameDisplayService"
        private const val PLACE_EVERY_MS = 5000L
        private const val FLAG_NO_FOCUS_CHANGE = 0x40
        private const val REASON_EVERY_MS = 5000L
        private const val REASON_MOST_CHARS = 600
        private const val NAME = "robian-game"
        private const val SHELL_UID = 2000
        private const val ROOT_UID = 0
        private const val SHELL_PACKAGE = "com.android.shell"
        private const val USER_CURRENT = -2
        private const val INJECT_ASYNC = 0
        private const val IME_ON_PHONE = 1 // WindowManager.DISPLAY_IME_POLICY_FALLBACK_DISPLAY

        // DisplayManager.VIRTUAL_DISPLAY_FLAG_*; the hidden ones as frameworks/base main defines them.
        private const val FLAG_PUBLIC = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
        private const val FLAG_SECURE = DisplayManager.VIRTUAL_DISPLAY_FLAG_SECURE
        private const val FLAG_OWN_CONTENT_ONLY = DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        private const val FLAG_SUPPORTS_TOUCH = 1 shl 6
        private const val FLAG_TRUSTED = 1 shl 10
        private const val FLAG_OWN_DISPLAY_GROUP = 1 shl 11
        private const val FLAG_ALWAYS_UNLOCKED = 1 shl 12
        private const val FLAG_OWN_FOCUS = 1 shl 14

        // No PRESENTATION: other apps' presentations stay off the game's screen. No system
        // decorations: no launcher or bars over the game. Not destroyed with the screen: its
        // windows move to the phone's screen, so the game keeps its session. Not turned with its
        // content: the screen is made in the shape the game asks for, and the frames the app reads
        // keep that shape.
        private const val PLAIN_FLAGS = FLAG_PUBLIC or FLAG_OWN_CONTENT_ONLY or FLAG_SUPPORTS_TOUCH
        private const val TRUSTED_FLAGS = PLAIN_FLAGS or FLAG_TRUSTED or FLAG_OWN_DISPLAY_GROUP or FLAG_ALWAYS_UNLOCKED or FLAG_OWN_FOCUS

        @SuppressLint("PrivateApi")
        private fun systemContext(): Context? = runCatching {
            val thread = Class.forName("android.app.ActivityThread")
            val current = thread.getMethod("currentActivityThread").invoke(null) ?: thread.getMethod("systemMain").invoke(null)
            thread.getMethod("getSystemContext").invoke(current) as Context
        }.onFailure { Log.e(TAG, "No system context", it) }.getOrNull()
    }
}
