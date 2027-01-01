// Black hole test screen: frame generation on a scene the app renders itself
package com.yassernull.robiangameturbo.ui.activities.frameGenTest

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.display.GameDisplay
import com.yassernull.robiangameturbo.core.preferences.readAppConfig
import com.yassernull.robiangameturbo.core.preferences.writeAppConfig
import com.yassernull.robiangameturbo.services.OverGameService
import com.yassernull.robiangameturbo.core.framegen.BenchmarkRun
import com.yassernull.robiangameturbo.core.framegen.BenchmarkVariant
import com.yassernull.robiangameturbo.core.framegen.FrameGenBenchmark
import com.yassernull.robiangameturbo.core.framegen.FrameGenTest
import com.yassernull.robiangameturbo.core.framegen.FrameGenTestSettings
import com.yassernull.robiangameturbo.ui.components.appDialog
import com.yassernull.robiangameturbo.ui.components.frameGenTestPanel
import com.yassernull.robiangameturbo.ui.components.screenPadding
import com.yassernull.robiangameturbo.ui.theme.robianGameTurboTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import top.niunaijun.blackbox.core.NativeCore
import java.util.Properties
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt

private const val DRAG_RADIANS_PER_PIXEL = 0.005f
private const val FLING_DECAY_PER_SECOND = 2.2f
private const val MIN_PITCH = -0.4f
private const val MAX_PITCH = 1.0f
private const val STATS_INTERVAL_MS = 400L

class FrameGenTestActivity : ComponentActivity() {
    private val scene by lazy { SceneSurface(this) }

    // Frame generation went on over the whole phone, where the floating menu may have changed its settings.
    private var wholePhoneRan = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        val display = (getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager)?.getDisplay(Display.DEFAULT_DISPLAY)
        NativeCore.setVirtualDisplayMaxRefreshRate(display?.supportedModes?.maxOfOrNull { it.refreshRate } ?: 0f)
        setContent {
            robianGameTurboTheme {
                MaterialTheme(colorScheme = darkColorScheme()) { frameGenTestScreen(scene, onBack = { finish() }) }
            }
        }
    }

    // Back here: frame generation over the whole phone stops at once, before this screen's own
    // virtual display starts again with the view, since the engine runs one display session.
    override fun onStart() {
        OverGameService.stopNow()
        // The whole phone ran with the app's own profile, which the floating menu may have changed:
        // this screen takes those settings back, so the two never differ.
        if (wholePhoneRan) {
            wholePhoneRan = false
            scene.takeProfile(readAppConfig(this, packageName))
        }
        FrameGenTest.apply(scene.settings)
        super.onStart()
    }

    // Left for another app with the virtual display on: it goes on over the whole phone.
    override fun onStop() {
        super.onStop()
        if (isFinishing || isChangingConfigurations || !scene.virtualWanted) return
        scene.release()
        when {
            !GameDisplay.available() -> Toast.makeText(this, R.string.frame_test_whole_phone_needs_shizuku, Toast.LENGTH_LONG).show()
            !android.provider.Settings.canDrawOverlays(this) -> Toast.makeText(this, R.string.frame_test_whole_phone_needs_overlay, Toast.LENGTH_LONG).show()
            else -> {
                // These settings become the whole phone's, which the floating menu then changes.
                val settings = scene.settings.configText().lineSequence()
                    .mapNotNull { line -> line.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }
                    .toMap()
                runCatching { writeAppConfig(this, packageName, settings) }
                runCatching { OverGameService.startWholePhone(this) }
                    .onSuccess { wholePhoneRan = true }
                    .onFailure { Log.w("FrameGenTest", "Could not go on over the whole phone", it) }
            }
        }
    }

    override fun onDestroy() {
        NativeCore.stopVirtualTestScene()
        super.onDestroy()
    }
}

/**
 * The test screen's view: the scene drawn into it through frame generation, or, while [virtualOn],
 * the scene on a virtual display whose picture comes here through frame generation.
 */
private class SceneSurface(context: Context) : SurfaceHolder.Callback {
    private val virtual = TestVirtualDisplay(context)
    private var holder: SurfaceHolder? = null
    private var width = 0
    private var height = 0

    var virtualOn by mutableStateOf(false)
        private set

    // The button's choice: kept while the view is hidden, so the display comes back with it and goes
    // on over the whole phone meanwhile.
    var virtualWanted = false
        private set

    // The test screen's settings as they are now.
    var settings = FrameGenTestSettings()

    // Goes up each time the settings are taken from the profile, for the screen to show them.
    var settingsVersion by mutableIntStateOf(0)
        private set

    fun takeProfile(profile: Properties) {
        settings = settings.withProfile(profile)
        settingsVersion++
    }

    fun restart() {
        // On the virtual display the session follows the settings as they change.
        if (virtualOn) return
        NativeCore.stopVirtualTestScene()
        val current = holder ?: return
        if (width > 0 && height > 0 && current.surface.isValid) NativeCore.startVirtualTestScene(current.surface, width, height)
    }

    /** Main thread. Moves the scene onto a virtual display, or back into the view. False when it could not start. */
    fun setVirtual(on: Boolean): Boolean {
        if (on == virtualOn) return true
        if (!on) {
            virtualWanted = false
            virtual.stop()
            virtualOn = false
            restart()
            return true
        }
        val current = holder?.takeIf { width > 0 && height > 0 && it.surface.isValid } ?: return false
        NativeCore.stopVirtualTestScene()
        if (!virtual.start(current.surface, width, height)) {
            virtualWanted = false
            restart()
            return false
        }
        virtualOn = true
        virtualWanted = true
        return true
    }

    fun release() {
        virtual.stop()
        virtualOn = false
        NativeCore.stopVirtualTestScene()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        this.holder = holder
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        this.holder = holder
        val resized = width != this.width || height != this.height
        this.width = width
        this.height = height
        if (!virtualOn && virtualWanted) {
            // Back from another app: the virtual display again, as the button left it.
            if (!setVirtual(true)) restart()
        } else if (!virtualOn) {
            restart()
        } else if (resized) {
            // The display is remade at the view's new size.
            virtual.stop()
            if (!virtual.start(holder.surface, width, height)) {
                virtualOn = false
                restart()
            }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // The view hidden or gone: the virtual display stops with it, and the button shows so.
        release()
        this.holder = null
    }
}

@Composable
private fun frameGenTestScreen(surface: SceneSurface, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var settings by remember { mutableStateOf(FrameGenTestSettings()) }
    var panelOpen by remember { mutableStateOf(false) }
    var yaw by remember { mutableFloatStateOf(0f) }
    var pitch by remember { mutableFloatStateOf(0f) }
    var fling by remember { mutableStateOf<Job?>(null) }
    var realFps by remember { mutableIntStateOf(0) }
    var generatedFps by remember { mutableIntStateOf(0) }
    var frameMs by remember { mutableFloatStateOf(0f) }
    var benchmarkJob by remember { mutableStateOf<Job?>(null) }
    var benchmarkProgress by remember { mutableStateOf<Triple<Int, BenchmarkVariant, Int>?>(null) }
    var benchmarkResults by remember { mutableStateOf<List<BenchmarkRun>?>(null) }

    fun push() = NativeCore.setVirtualTestCamera(yaw, pitch)

    fun change(next: FrameGenTestSettings) {
        val restart = next.enabled != settings.enabled
        settings = next
        surface.settings = next
        FrameGenTest.apply(next)
        if (restart) surface.restart()
    }

    LaunchedEffect(Unit) { FrameGenTest.apply(settings) }
    // Back from the whole phone: the floating menu's settings show here too.
    LaunchedEffect(surface.settingsVersion) { if (surface.settingsVersion > 0) settings = surface.settings }
    LaunchedEffect(Unit) {
        while (true) {
            // On the virtual display its session counts the frames: {native, generated, shown, tenths of a ms}.
            if (surface.virtualOn) {
                val stats = NativeCore.getDisplayGameStats()
                if (stats != null && stats.size >= 4) {
                    realFps = stats[0]
                    generatedFps = stats[1]
                    frameMs = stats[3] / 10f
                }
            } else {
                val stats = NativeCore.getVirtualTestStats()
                if (stats != null && stats.size >= 3) {
                    realFps = stats[0]
                    generatedFps = stats[1]
                    frameMs = stats[2] / 10f
                }
            }
            delay(STATS_INTERVAL_MS)
        }
    }
    DisposableEffect(Unit) { onDispose { surface.release() } }
    BackHandler(enabled = panelOpen) { panelOpen = false }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context -> SurfaceView(context).apply { holder.addCallback(surface) } },
        )
        Box(
            Modifier.fillMaxSize().pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    fling?.cancel()
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    drag(down.id) { change ->
                        tracker.addPosition(change.uptimeMillis, change.position)
                        val delta = change.positionChange()
                        yaw -= delta.x * DRAG_RADIANS_PER_PIXEL
                        pitch = (pitch + delta.y * DRAG_RADIANS_PER_PIXEL).coerceIn(MIN_PITCH, MAX_PITCH)
                        push()
                        change.consume()
                    }
                    val velocity = tracker.calculateVelocity()
                    fling = scope.launch {
                        var turn = -velocity.x * DRAG_RADIANS_PER_PIXEL
                        var tilt = velocity.y * DRAG_RADIANS_PER_PIXEL
                        var last = withFrameNanos { it }
                        while (abs(turn) > 0.01f || abs(tilt) > 0.01f) {
                            val now = withFrameNanos { it }
                            val seconds = (now - last) / 1_000_000_000f
                            last = now
                            yaw += turn * seconds
                            pitch = (pitch + tilt * seconds).coerceIn(MIN_PITCH, MAX_PITCH)
                            val decay = exp(-FLING_DECAY_PER_SECOND * seconds)
                            turn *= decay
                            tilt *= decay
                            push()
                        }
                    }
                }
            },
        )
        Box(Modifier.fillMaxSize().screenPadding().padding(12.dp)) {
            IconButton(onClick = onBack, modifier = Modifier.align(Alignment.TopStart)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back), tint = Color.White)
            }
            val gearTurn by animateFloatAsState(if (panelOpen) 90f else 0f, label = "gearTurn")
            IconButton(onClick = { panelOpen = !panelOpen }, modifier = Modifier.align(Alignment.TopEnd)) {
                Icon(
                    Icons.Default.Settings,
                    contentDescription = stringResource(R.string.frame_test_settings),
                    tint = Color.White,
                    modifier = Modifier.graphicsLayer { rotationZ = gearTurn },
                )
            }
            val counterStyle = TextStyle(
                color = Color.White,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 15.sp,
                shadow = Shadow(Color.Black, blurRadius = 6f),
            )
            Column(Modifier.align(Alignment.BottomStart)) {
                Text(stringResource(R.string.frame_test_fps_value, realFps + generatedFps), style = counterStyle)
                Text(stringResource(R.string.frame_test_ms_value, frameMs), style = counterStyle)
            }
        }
        AnimatedVisibility(
            visible = panelOpen,
            modifier = Modifier.align(Alignment.CenterEnd),
            enter = slideInHorizontally { it } + fadeIn(),
            exit = slideOutHorizontally { it } + fadeOut(),
        ) {
            frameGenTestPanel(
                settings,
                ::change,
                onClose = { panelOpen = false },
                onBenchmark = {
                    panelOpen = false
                    val base = settings
                    benchmarkJob = scope.launch {
                        try {
                            val runs = FrameGenBenchmark.run(
                                base,
                                apply = ::change,
                                onProgress = { index, variant, load -> benchmarkProgress = Triple(index + 1, variant, load) },
                            )
                            benchmarkResults = runs
                        } finally {
                            benchmarkProgress = null
                            change(base)
                        }
                    }
                },
                virtualOn = surface.virtualOn,
                onVirtual = {
                    if (!surface.setVirtual(!surface.virtualOn)) {
                        Toast.makeText(context, R.string.frame_test_virtual_screen_failed, Toast.LENGTH_LONG).show()
                    }
                },
            )
        }
        AnimatedVisibility(
            visible = benchmarkProgress != null,
            modifier = Modifier.align(Alignment.TopCenter).screenPadding().padding(top = 12.dp),
            enter = fadeIn() + slideInVertically { -it },
            exit = fadeOut() + slideOutVertically { -it },
        ) {
            val progress = benchmarkProgress
            if (progress != null) {
                Column(
                    Modifier.background(Color(0xCC101018), RoundedCornerShape(12.dp)).padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(R.string.frame_test_benchmark_running, progress.first, FrameGenBenchmark.total),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        "${benchmarkName(progress.second)} - ${stringResource(R.string.frame_test_benchmark_load, progress.third)}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    LinearProgressIndicator(
                        progress = { progress.first / FrameGenBenchmark.total.toFloat() },
                        modifier = Modifier.padding(vertical = 8.dp).width(240.dp),
                    )
                    TextButton(onClick = { benchmarkJob?.cancel() }) { Text(stringResource(R.string.action_cancel)) }
                }
            }
        }
        benchmarkResults?.let { runs ->
            val ranking = FrameGenBenchmark.average(runs)
            appDialog(
                onDismissRequest = { benchmarkResults = null },
                title = { Text(stringResource(R.string.frame_test_benchmark_results)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        Text(stringResource(R.string.frame_test_benchmark_note), style = MaterialTheme.typography.bodySmall)
                        benchmarkHeading(stringResource(R.string.frame_test_benchmark_best))
                        ranking.take(5).forEach { benchmarkRow(it) }
                        FrameGenBenchmark.reference(runs)?.let { benchmarkRow(it) }
                        for (load in FrameGenBenchmark.loads) {
                            benchmarkHeading(stringResource(R.string.frame_test_benchmark_load, load))
                            runs.filter { it.load == load }.sortedByDescending { it.outputFps }.take(3).forEach { benchmarkRow(it) }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        ranking.firstOrNull()?.let { change(it.variant.transform(settings)) }
                        benchmarkResults = null
                    }) { Text(stringResource(R.string.frame_test_benchmark_apply)) }
                },
                dismissButton = {
                    TextButton(onClick = { benchmarkResults = null }) { Text(stringResource(R.string.action_close)) }
                },
            )
        }
    }
}

@Composable
private fun benchmarkName(variant: BenchmarkVariant): String = when {
    variant.label == null -> stringResource(
        if (variant.transform(FrameGenTestSettings()).enabled) R.string.frame_test_variant_default else R.string.frame_test_variant_off,
    )
    variant.on == true -> stringResource(R.string.frame_test_variant_on, stringResource(variant.label))
    else -> stringResource(R.string.frame_test_variant_option_off, stringResource(variant.label))
}

@Composable
private fun benchmarkHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(top = 12.dp))
}

@Composable
private fun benchmarkRow(run: BenchmarkRun) {
    Text(
        stringResource(R.string.frame_test_benchmark_row, benchmarkName(run.variant), run.outputFps.roundToInt(), run.realFps.roundToInt()),
        style = MaterialTheme.typography.bodyMedium,
    )
}
