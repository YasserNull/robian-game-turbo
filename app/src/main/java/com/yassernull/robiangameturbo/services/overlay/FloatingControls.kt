// The floating icon, the in-game menu and the counters over a game: the app's own and, the same
// ones, those of a patched game (embed/EmbeddedMenu)
package com.yassernull.robiangameturbo.services.overlay

import android.animation.ValueAnimator
import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.SystemClock
import android.text.format.DateUtils
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.files.GameFiles
import com.yassernull.robiangameturbo.core.managers.CpuTuning
import com.yassernull.robiangameturbo.core.managers.DeviceStats
import com.yassernull.robiangameturbo.core.managers.DeviceStatsReader
import com.yassernull.robiangameturbo.core.managers.RootLaunch
import com.yassernull.robiangameturbo.core.managers.readGpuName
import com.yassernull.robiangameturbo.core.preferences.readCpuInfo
import com.yassernull.robiangameturbo.core.preferences.writeCpuModelConfig
import com.yassernull.robiangameturbo.core.recorder.RecorderControl
import com.yassernull.robiangameturbo.core.recorder.RecorderHost
import com.yassernull.robiangameturbo.ui.activities.iconPicker.IconPickerActivity
import com.yassernull.robiangameturbo.ui.components.FrameStats
import com.yassernull.robiangameturbo.ui.components.floatingCounterText
import com.yassernull.robiangameturbo.ui.menu.CHART_SAMPLES
import com.yassernull.robiangameturbo.ui.menu.GameMenuHost
import com.yassernull.robiangameturbo.ui.menu.MenuStyle
import com.yassernull.robiangameturbo.ui.menu.gameMenu
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

internal class FloatingControls(context: Context, private val owner: FloatingControlsOwner) : ContextWrapper(context) {
    private val window: WindowManager
    private var bubble: ImageView? = null
    private var bubbleAttached = false
    private var bubbleAnimator: ValueAnimator? = null
    private var panel: Dialog? = null
    private var panelLifecycleOwner: OverlayLifecycleOwner? = null

    // The picture of the game behind the menu: asked for as the icon is touched.
    private var pictureRequest: GamePictureRequest? = null
    private val pictureWait = PictureWait<GamePictureReply> { reply ->
        // Without a picture the request stays open: its observer removes an answer that comes late.
        if (reply != null) closePictureRequest()
        openPanel(reply)
    }
    private val pictureTimeout = Runnable { pictureWait.timedOut() }
    private val bubbleParams: WindowManager.LayoutParams
    private val panelParams: WindowManager.LayoutParams
    private val counter: CounterWindow
    private val crosshair: CrosshairWindow
    private val handler = Handler(Looper.getMainLooper())
    private val profile = PendingConfig { configFile() }
    private val configWriter = Runnable { writePendingChanges() }

    // Root commands and the ping wait, so they stay off the main thread.
    private val background = Executors.newSingleThreadExecutor()
    private val statsReader by lazy { DeviceStatsReader(applicationContext, askRoot = !owner.patched) }
    private val statsReading = AtomicBoolean()
    private var statsReadAt = 0L
    private val menu by lazy { Menu() }

    // While a recording runs: a tap shows its buttons, two quick taps open the menu (in the game).
    // For all games: the menu's look and size, the icon's size and transparency. Before init, which reads it.
    private val menuStyle by lazy { MenuStyle(applicationContext, owner.app).also { it.changed = ::styleChanged } }

    // The recording the icon controls.
    private val recording: RecordingLink = owner.recording ?: LocalRecording(this)
    private val recordingButtons by lazy {
        RecordingButtons(this, recording, window, owner.windowType, owner.windowToken, iconSize = ::iconSize, onIconTap = { recordingTap() }, onHidden = { recordingButtonsGone() })
    }
    private val singleTap = Runnable { showRecordingButtons() }
    private var tapWaiting = false

    // The icon moved in from an edge so that the buttons fit: they come once it is there, and it goes back after.
    private var showButtonsLater: Runnable? = null

    // The graph's readings, one a second.
    private var frameRates = emptyList<Int>()
    private var graphSampledAt = 0L

    init {
        window = getSystemService(WINDOW_SERVICE) as WindowManager
        val type = owner.windowType
        // FLAG_LAYOUT_NO_LIMITS lets the icon sit partly outside the screen.
        bubbleParams = WindowManager.LayoutParams(
            iconSize(),
            iconSize(),
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            reachEveryEdge()
        }
        bubble = ImageView(this).apply {
            setImageDrawable(iconDrawable())
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.DKGRAY)
            }
            // The oval background is the outline, so the icon is clipped to a circle.
            clipToOutline = true
            elevation = dp(6).toFloat()
            setOnTouchListener(DragListener())
            alpha = closedAlpha()
        }
        panelParams = WindowManager.LayoutParams(dp(312), WindowManager.LayoutParams.WRAP_CONTENT, type, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        putIconHome()
        for (params in listOf(bubbleParams, panelParams)) {
            params.token = owner.windowToken
            // A game may turn this off for its own windows; the menu cannot be drawn without it.
            params.flags = params.flags or WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        }
        counter = CounterWindow(this, window, type, owner.windowToken, owner::windowShown)
        // The virtual environment's games run as this app, and a patched one is in its own process.
        crosshair = CrosshairWindow(this, window, type, owner.windowToken, otherApp = !owner.virtualMode && !owner.patched, shown = owner::windowShown)
        owner.game?.let { RecorderControl.shown(this, it, recorderHost()) }
    }

    /** The game is still shown: its icon and its counters follow. */
    fun refresh(now: Long) {
        owner.game?.let {
            RecorderControl.shown(this, it, recorderHost())
            if (!bubbleAttached) RecorderControl.gameBack(this, it)
        }
        showBubble()
        syncCrosshair()
        syncCounters(now)
    }

    private fun syncCrosshair() = savedValues().let { values -> crosshair.show(Crosshair.look(values).takeIf { Crosshair.isOn(values) }) }

    // The screen turned (a game can run in portrait): an open menu is resized to
    // fit and moved back on screen, and the icon keeps its place on the new size.
    fun screenTurned() {
        cancelPicture()
        bubbleAnimator?.cancel()
        putIconHome()
        if (panel != null) {
            sizePanelParams()
            putIconForMenu()
            updatePanelPosition()
        }
        applyIconPosition()
        if (bubbleAttached) syncCrosshair()
    }

    private fun showBubble() {
        val view = bubble ?: return
        if (bubbleAttached) return
        runCatching { window.addView(view, bubbleParams) }
            .onSuccess {
                bubbleAttached = true
                owner.windowShown(view)
                // The recorder's own icon makes way: one icon on screen.
                recording.iconShown(true)
            }
            .onFailure {
                android.util.Log.e(TAG, "Could not show the in-game floating icon", it)
                owner.failed()
            }
    }

    private fun syncCounters(now: Long) {
        val values = savedValues()
        // What the app's own settings screen changed shows in an open menu too.
        if (panel != null) menu.reload(values)
        val frameGeneration = values["VIRTUAL_FRAMEGEN_X2"].toBoolean()
        val items = OverlayItems.shown(values).filter { it != OverlayItem.GENERATED || frameGeneration }
        val menuOpen = panel != null
        if (menuOpen || items.any { !it.fromEngine && it != OverlayItem.RECORDING }) readStats(now, withPing = menuOpen || OverlayItem.PING in items)
        val graph = OverlayItems.graph(values)
        if (menuOpen || graph || items.any { it.fromEngine }) menu.frames = readFrameReports(configFile())
        if (graph && now - graphSampledAt >= GRAPH_INTERVAL_MS) {
            graphSampledAt = now
            frameRates = (frameRates + menu.frames.native).takeLast(CounterGraph.SAMPLES)
        }
        // The recording's time, where it is one of the counters, while one runs.
        val timer = recording.state()?.takeIf { OverlayItem.RECORDING in items }?.let {
            getString(if (it.paused) R.string.recorder_counter_paused else R.string.recorder_counter_time, DateUtils.formatElapsedTime(it.elapsedMs / 1000))
        }
        if (items.none { it != OverlayItem.RECORDING } && !graph && timer == null) {
            counter.hide()
            return
        }
        val text = floatingCounterText(this, items, menu.frames, menu.stats, OverlayItems.colored(values), timer)
        counter.show(text, OverlayItems.cornerDp(values), OverlayItems.blur(values), frameRates.takeIf { graph })
    }

    private fun readStats(now: Long, withPing: Boolean) {
        if (now - statsReadAt < STATS_INTERVAL_MS || !statsReading.compareAndSet(false, true)) return
        statsReadAt = now
        inBackground {
            val stats = runCatching { statsReader.read(withPing) }.getOrNull()
            handler.post {
                statsReading.set(false)
                if (stats != null) menu.show(stats)
            }
        }
    }

    // The game's CPU settings, or the phone's own when it asks for none.
    fun tuneCpu() {
        if (owner.patched) return
        val values = savedValues()
        inBackground { CpuTuning.apply(applicationContext, values) }
    }

    private fun inBackground(work: () -> Unit) {
        runCatching { background.execute(work) }
    }

    private inner class DragListener : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var moved = false
        override fun onTouch(view: View, event: MotionEvent): Boolean {
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    bubbleAnimator?.cancel()
                    fadeIcon(1f, animate = true)
                    downX = event.rawX
                    downY = event.rawY
                    startX = bubbleParams.x
                    startY = bubbleParams.y
                    moved = false
                    if (panel == null && !pictureWait.opening) askForPicture()
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - downX).toInt()
                    val dy = (event.rawY - downY).toInt()
                    if (abs(dx) > dp(5) || abs(dy) > dp(5)) moved = true
                    if (!moved) return true
                    cancelPicture()
                    val places = places()
                    bubbleParams.x = places.x(startX + dx)
                    bubbleParams.y = places.y(startY + dy)
                    applyIconPosition()
                    updatePanelPosition()
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (moved) saveIconHome()
                    if (!moved && event.action == MotionEvent.ACTION_UP && recordingThisGame() && panel == null) {
                        recordingTap()
                    } else if (!moved && event.action == MotionEvent.ACTION_UP) {
                        togglePanel()
                    } else if (panel == null) {
                        cancelPicture()
                        returnIcon()
                    } else {
                        moveIconForMenu()
                    }
                    return true
                }
            }
            return true
        }
    }

    // A recording of the app's runs: in its process, or told to a patched game's.
    private fun recordingThisGame(): Boolean = recording.state() != null

    // The first tap waits a moment for a second one: two open the menu, where the game is shown.
    private fun recordingTap() {
        if (tapWaiting) {
            tapWaiting = false
            handler.removeCallbacks(singleTap)
            recordingButtons.hide()
            togglePanel()
            return
        }
        tapWaiting = true
        handler.postDelayed(singleTap, DOUBLE_TAP_MS)
    }

    private fun showRecordingButtons() {
        tapWaiting = false
        cancelPicture()
        showButtonsLater?.let(handler::removeCallbacks)
        showButtonsLater = null
        if (recordingButtons.shown) {
            recordingButtons.hide()
            return
        }
        val screen = window.wholeScreen(owner.windowToken)
        val size = iconSize()
        val (homeX, homeY) = iconHome()
        // Where the buttons fit, worked out first: an icon at an edge moves in, then they come out.
        val (centerX, centerY) = recordingButtons.place(homeX + size / 2, homeY + size / 2, screen.width, screen.height)
        fadeIcon(1f, animate = true)
        moveIconTo(centerX - size / 2, centerY - size / 2)
        if (centerX == homeX + size / 2 && centerY == homeY + size / 2) {
            recordingButtons.show(centerX, centerY, screen.width, screen.height)
            return
        }
        val later = Runnable {
            showButtonsLater = null
            recordingButtons.show(centerX, centerY, screen.width, screen.height)
        }
        showButtonsLater = later
        handler.postDelayed(later, BUBBLE_SNAP_MS)
    }

    // The buttons are put away: the icon goes back to where it was left, unless the menu opened.
    private fun recordingButtonsGone() {
        if (panel == null) returnIcon()
    }

    private fun removeBubble() {
        bubbleAnimator?.cancel()
        putIconHome()
        if (bubbleAttached) bubble?.let { runCatching { window.removeView(it) } }
        bubbleAttached = false
        recording.iconShown(false)
    }

    private fun dismissPanel() {
        val dialog = panel ?: return
        releasePanel(dialog)
        dialog.dismiss()
    }

    private fun releasePanel(dialog: Dialog) {
        if (panel !== dialog) return
        panel = null
        closePictureRequest()
        menu.save(mapOf(FPS_REPORT_KEY to null))
        returnIcon()
        panelLifecycleOwner?.destroy()
        panelLifecycleOwner = null
    }

    private fun places() = window.wholeScreen(owner.windowToken).let { IconPlaces(it.width, it.height, iconSize(), dp(EDGE_GAP_DP)) }

    private fun saveIconHome() = IconHome.save(this, places(), bubbleParams.x, bubbleParams.y)

    private fun iconHome(): Pair<Int, Int> = IconHome.read(this, places())

    private fun putIconHome() {
        val (x, y) = iconHome()
        bubbleParams.x = x
        bubbleParams.y = y
    }

    private fun openPlace() = places().open(bubbleParams.x, bubbleParams.y, panelParams.width)

    private fun putIconForMenu() {
        val place = openPlace()
        bubbleParams.x = place.iconX
        bubbleParams.y = place.iconY
    }

    // To the top or the bottom, beside the open menu.
    private fun moveIconForMenu() = openPlace().let { moveIconTo(it.iconX, it.iconY) }

    // Back to where it was left, a little see-through.
    private fun returnIcon() {
        val (x, y) = iconHome()
        moveIconTo(x, y)
        fadeIcon(closedAlpha(), animate = true)
    }

    private fun moveIconTo(x: Int, y: Int) {
        val fromX = bubbleParams.x
        val fromY = bubbleParams.y
        bubbleAnimator?.cancel()
        if (fromX == x && fromY == y) return
        bubbleAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = BUBBLE_SNAP_MS
            interpolator = DecelerateInterpolator()
            addUpdateListener { animation ->
                val done = animation.animatedValue as Float
                bubbleParams.x = fromX + ((x - fromX) * done).toInt()
                bubbleParams.y = fromY + ((y - fromY) * done).toInt()
                applyIconPosition()
            }
            start()
        }
    }

    private fun applyIconPosition() {
        bubble?.takeIf { bubbleAttached }?.let { runCatching { window.updateViewLayout(it, bubbleParams) } }
    }

    private fun fadeIcon(alpha: Float, animate: Boolean) {
        val view = bubble ?: return
        view.animate().cancel()
        if (animate) view.animate().alpha(alpha).setDuration(BUBBLE_SNAP_MS).start() else view.alpha = alpha
    }

    private fun updatePanelPosition() {
        val panelWindow = panel?.window ?: return
        positionPanelParams()
        applyPanelPosition(panelWindow)
    }

    private fun applyPanelPosition(panelWindow: Window) {
        panelWindow.attributes = panelWindow.attributes.apply {
            width = panelParams.width
            height = panelParams.height
            x = panelParams.x
            y = panelParams.y
        }
    }

    // A square, as large as fits the screen, up to the menu's own size as the settings scale it.
    private fun sizePanelParams() {
        val screen = window.wholeScreen(owner.windowToken)
        val side = minOf(dp(PANEL_SIZE_DP) * menuStyle.menuSize / 100, screen.width - dp(16), screen.height - dp(24)).coerceAtLeast(dp(180))
        panelParams.width = side
        panelParams.height = side
    }

    private fun positionPanelParams() {
        val place = openPlace()
        panelParams.x = place.panelX
        panelParams.y = place.panelY
    }

    private fun askForPicture() {
        cancelPicture()
        val settings = configFile() ?: return
        // Never 0, and not one an earlier run of the menu used a moment ago.
        val number = (SystemClock.uptimeMillis().toInt() and Int.MAX_VALUE) or 1
        pictureWait.asked(number)
        pictureRequest = GamePictureRequest(this, settings, number) { reply ->
            handler.post { pictureWait.arrived(reply.number, reply.takeIf { it.picture != null }) }
        }.also { it.send() }
    }

    private fun closePictureRequest() {
        handler.removeCallbacks(pictureTimeout)
        pictureRequest?.close()
        pictureRequest = null
    }

    private fun cancelPicture() {
        // A tap that will no longer open the menu: the icon fades again.
        if (pictureWait.opening) fadeIcon(closedAlpha(), animate = false)
        pictureWait.cancel()
        closePictureRequest()
    }

    private fun togglePanel() {
        if (panel != null) {
            dismissPanel()
        } else if (pictureWait.opening) {
            // Tapped again before it opened.
            cancelPicture()
            returnIcon()
        } else if (pictureWait.tapped()) {
            handler.postDelayed(pictureTimeout, PICTURE_WAIT_MS)
        }
    }

    // The part of the picture under the panel, blurred; drawn stretched to the panel's size.
    private fun background(reply: GamePictureReply): ImageBitmap? {
        val picture = reply.picture ?: return null
        val screen = DisplayMetrics().also {
            @Suppress("DEPRECATION")
            window.defaultDisplay.getRealMetrics(it)
        }
        val soft = GamePictureReply(reply.number, blurred(picture, PICTURE_BLUR_RADIUS), reply.part)
        val cut = soft.under(
            panelParams.x.toFloat() / screen.widthPixels,
            panelParams.y.toFloat() / screen.heightPixels,
            (panelParams.x + panelParams.width).toFloat() / screen.widthPixels,
            (panelParams.y + panelParams.height).toFloat() / screen.heightPixels,
        ) ?: return null
        return Bitmap.createBitmap(cut.argb, cut.width, cut.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }

    private fun openPanel(reply: GamePictureReply?) {
        fadeIcon(1f, animate = true)
        val lifecycleOwner = OverlayLifecycleOwner()
        menu.open()

        @Suppress("DEPRECATION")
        val panelContext = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && owner.windowToken == null) {
                createDisplayContext(window.defaultDisplay).createWindowContext(panelParams.type, null)
            } else {
                this
            }
        }.getOrElse {
            lifecycleOwner.destroy()
            android.util.Log.e(TAG, "Could not create the in-game floating window context", it)
            return
        }
        val dialog = Dialog(panelContext, R.style.Theme_RobianGameTurbo_FloatingPanel)
        val panelWindow = dialog.window ?: run {
            lifecycleOwner.destroy()
            return
        }
        panelLifecycleOwner = lifecycleOwner
        sizePanelParams()
        positionPanelParams()
        val picture = reply?.let(::background)
        val compose = ComposeView(owner.translated(panelContext)).apply {
            setViewTreeLifecycleOwner(lifecycleOwner)
            setViewTreeSavedStateRegistryOwner(lifecycleOwner)
            setContent { gameMenu(menu, menuStyle, picture) }
        }
        dialog.setContentView(compose)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnDismissListener { releasePanel(dialog) }
        panelWindow.setType(panelParams.type)
        panelWindow.setFormat(PixelFormat.TRANSLUCENT)
        panelWindow.addFlags(panelParams.flags)
        panelWindow.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        panelWindow.setGravity(panelParams.gravity)
        panelWindow.setBackgroundDrawable(
            GradientDrawable().apply {
                setColor(Color.argb(1, 0, 0, 0))
                cornerRadius = dp(24).toFloat()
            },
        )
        // The same coordinates as the icon's: the whole screen, not the part left beside the camera cutout.
        panelWindow.attributes = panelWindow.attributes.apply {
            token = owner.windowToken
            reachEveryEdge()
        }
        // Under the status bar the window would push its content down by the bar's height.
        @Suppress("DEPRECATION")
        panelWindow.decorView.setOnApplyWindowInsetsListener { _, insets -> insets.consumeSystemWindowInsets() }
        applyPanelPosition(panelWindow)
        panel = dialog
        moveIconForMenu()
        runCatching { dialog.show() }
            .onSuccess { owner.windowShown(panelWindow.decorView) }
            .onFailure {
                releasePanel(dialog)
                android.util.Log.e(TAG, "Could not show the in-game floating panel", it)
            }
    }

    private fun configFile(): File? = owner.game?.let { File(File(filesDir, "config"), it) }

    private fun savedValues(): Map<String, String> = profile.values()

    private fun writePendingChanges() {
        handler.removeCallbacks(configWriter)
        val written = profile.write()
        if (written.any { it in CpuTuning.KEYS }) tuneCpu()
    }


    private fun iconSize() = dp(menuStyle.iconSize)

    // The picture chosen in the menu's settings, or the app's own icon.
    private fun iconDrawable() = menuStyle.iconPicture?.let { BitmapDrawable(resources, it) } ?: getDrawable(R.mipmap.ic_launcher)

    // How much of the icon shows while it is left alone.
    private fun closedAlpha() = 1f - menuStyle.iconTransparency / 100f

    // A size changed in the menu's settings: the icon and the open menu's window follow at once.
    private fun styleChanged() {
        bubbleAnimator?.cancel()
        bubble?.setImageDrawable(iconDrawable())
        bubbleParams.width = iconSize()
        bubbleParams.height = iconSize()
        val panelWindow = panel?.window
        if (panelWindow == null) {
            putIconHome()
            applyIconPosition()
            fadeIcon(closedAlpha(), animate = true)
            return
        }
        sizePanelParams()
        positionPanelParams()
        applyPanelPosition(panelWindow)
        putIconForMenu()
        applyIconPosition()
    }

    /** What the menu shows and changes. */
    private inner class Menu : GameMenuHost {
        override val game: String? get() = owner.game
        override var values by mutableStateOf(emptyMap<String, String>())
            private set
        override var frames by mutableStateOf(FrameStats())
        override var stats by mutableStateOf(DeviceStats())
            private set
        override var frameTimes by mutableStateOf(emptyList<Float>())
            private set
        override var temperatures by mutableStateOf(emptyList<Float>())
            private set
        override val deviceName: String = Build.MODEL
        override var gpuName by mutableStateOf("-")
            private set
        override var rooted by mutableStateOf(false)
            private set
        override val virtualMode: Boolean get() = owner.virtualMode
        override val patched: Boolean get() = owner.patched
        override val overGame: Boolean get() = owner.overGame
        override val gameFiles: GameFiles? get() = runCatching { owner.gameFiles() }.getOrNull()

        fun open() {
            values = savedValues()
            frameTimes = emptyList()
            temperatures = emptyList()
            save(mapOf(FPS_REPORT_KEY to "true"))
            inBackground {
                val name = if (gpuName == "-") readGpuName() else null
                val root = !owner.patched && CpuTuning.hasRoot()
                handler.post {
                    if (name != null) gpuName = name
                    rooted = root
                }
            }
        }

        fun show(stats: DeviceStats) {
            this.stats = stats
            if (panel == null) return
            frames.frameMs?.let { frameTimes = (frameTimes + it.toFloat()).takeLast(CHART_SAMPLES) }
            stats.cpuTemperature?.let { temperatures = (temperatures + it.toFloat()).takeLast(CHART_SAMPLES) }
        }

        // Written a moment later: a slider sends many values while it is dragged.
        fun reload(saved: Map<String, String>) {
            if (saved != values) values = saved
        }

        override fun save(changes: Map<String, String?>) {
            profile.change(changes)
            values = values applying changes
            if (changes.keys.any { it.startsWith(Crosshair.KEY) }) syncCrosshair()
            handler.removeCallbacks(configWriter)
            handler.postDelayed(configWriter, CONFIG_DEBOUNCE_MS)
        }

        override fun saveCpuModel(socModel: String?, socManufacturer: String?, cpuInfo: String) {
            writePendingChanges()
            val game = configFile()?.name ?: return
            writeCpuModelConfig(this@FloatingControls, game, socModel, socManufacturer, cpuInfo)
            values = savedValues()
        }

        override fun cpuInfo(): String = configFile()?.let { readCpuInfo(this@FloatingControls, it.name) }.orEmpty()

        override fun reset() {
            saveCpuModel(null, null, "")
            save(values.keys.filter { it != RootLaunch.AUTO_START_KEY && it != FPS_REPORT_KEY }.associateWith { null })
        }

        override suspend fun sessionLog(): String = withContext(Dispatchers.IO) { owner.sessionLog() }

        override fun setTyping(typing: Boolean) {
            val panelWindow = panel?.window ?: return
            if (typing) {
                panelWindow.clearFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            } else {
                panelWindow.addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            }
        }

        // The menu stands over every other window: it would cover the picker.
        override fun pickFile(picker: Intent, done: (Uri?) -> Unit) {
            dismissPanel()
            runCatching { owner.pickFile(picker, done) }.onFailure { android.util.Log.e(TAG, "Could not open the file picker", it) }
        }

        override fun openPage(page: Uri) {
            dismissPanel()
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, page).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { android.util.Log.w(TAG, "Could not open $page", it) }
        }

        override fun close() = dismissPanel()

        // In a patched game, the app keeps the picture: only where it is installed.
        override val canPickIcon: Boolean by lazy { owner.app?.let { app -> runCatching { packageManager.getPackageInfo(app, 0) }.isSuccess } ?: !owner.patched }

        // Android's file picker is an activity: the menu goes so that it shows.
        override fun pickIcon() {
            dismissPanel()
            val done = object : ResultReceiver(handler) {
                override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                    if (resultCode == Activity.RESULT_OK) menuStyle.iconPicked()
                }
            }
            runCatching { startActivity(IconPickerActivity.intent(owner.app ?: packageName, done)) }
                .onFailure { android.util.Log.w(TAG, "The file picker could not be opened", it) }
        }
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun recorderHost(): RecorderHost = when {
        owner.patched -> RecorderHost.PATCHED
        // Over the game the engine runs in the app, as the virtual environment's games do.
        owner.virtualMode || owner.overGame -> RecorderHost.VIRTUAL
        else -> RecorderHost.MODULE
    }

    /**
     * The game went behind another app but still runs: the icon, the menu and the
     * counters go until [refresh] shows them again, and the CPU gets its own
     * settings back until [tuneCpu].
     */
    fun hide() {
        cancelPicture()
        panel?.let { dismissPanel() }
        writePendingChanges()
        if (!owner.patched) inBackground { CpuTuning.restore(applicationContext) }
        counter.hide()
        crosshair.hide()
        owner.game?.let { RecorderControl.gameLeft(this, it) }
        // A recording that goes on keeps the recorder's own icon over the other apps.
        recordingButtons.hide()
        removeBubble()
    }

    fun close() {
        cancelPicture()
        panel?.let { dismissPanel() }
        writePendingChanges()
        owner.game?.let { RecorderControl.gone(this, it) }
        handler.removeCallbacks(singleTap)
        showButtonsLater?.let(handler::removeCallbacks)
        recordingButtons.hide(animate = false, notify = false)
        // Last in the queue, after any settings still being applied.
        if (!owner.patched) inBackground { CpuTuning.restore(applicationContext) }
        background.shutdown()
        counter.hide()
        crosshair.hide()
        bubbleAnimator?.cancel()
        if (bubbleAttached) bubble?.let { runCatching { window.removeView(it) } }
        bubbleAttached = false
        recording.iconShown(false)
    }

    private companion object {
        const val TAG = "FloatingControls"
        const val PANEL_SIZE_DP = 360

        // How long a tap waits for the game's picture, and its blur in the picture's own pixels.
        const val PICTURE_WAIT_MS = 250L
        const val PICTURE_BLUR_RADIUS = 4
        const val STATS_INTERVAL_MS = 1_000L
        const val GRAPH_INTERVAL_MS = 1_000L
        const val EDGE_GAP_DP = 8
        const val BUBBLE_SNAP_MS = 220L
        const val DOUBLE_TAP_MS = 280L

        const val CONFIG_DEBOUNCE_MS = 100L

        // The engine publishes its figures while this is on, with or without a counter.
        const val FPS_REPORT_KEY = "VIRTUAL_FPS_REPORT"
    }
}
