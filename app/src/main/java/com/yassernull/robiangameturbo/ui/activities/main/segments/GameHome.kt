package com.yassernull.robiangameturbo.ui.activities.main.segments

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.display.GameDisplay
import com.yassernull.robiangameturbo.core.recorder.RecorderControl
import com.yassernull.robiangameturbo.core.preferences.Preferences
import com.yassernull.robiangameturbo.data.models.LaunchMode
import com.yassernull.robiangameturbo.ui.activities.settings.recordLabel
import com.yassernull.robiangameturbo.ui.components.CAN_BLUR
import com.yassernull.robiangameturbo.ui.components.LocalBlurBackdrop
import com.yassernull.robiangameturbo.ui.components.backgroundTaps
import com.yassernull.robiangameturbo.ui.components.blurButton
import com.yassernull.robiangameturbo.ui.components.onScreenLeft
import com.yassernull.robiangameturbo.ui.components.pressBounce
import com.yassernull.robiangameturbo.ui.components.pressTurn
import com.yassernull.robiangameturbo.ui.components.rememberTapRippleState
import com.yassernull.robiangameturbo.ui.components.screenPadding
import com.yassernull.robiangameturbo.ui.components.spacetimeBackground
import com.yassernull.robiangameturbo.ui.components.tapRipples
import com.yassernull.robiangameturbo.ui.dialogs.launchDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.absoluteValue
import kotlin.math.round

/** [onPhone] is false for a game only in the virtual environment: it never opens with the root module. */
data class HomeGame(val packageName: String, val label: String, val icon: ImageBitmap, val onPhone: Boolean = true)

private val MAX_TILE_SIZE = 128.dp
private val MIN_TILE_SIZE = 72.dp

// Height of everything around the centered games (the name and the buttons
// below them, and the same room mirrored above), so the icons shrink to fit a
// short landscape screen.
private val HOME_CHROME_HEIGHT = 244.dp

// Gap between the buttons and the bottom of the screen.
internal val BUTTONS_BOTTOM_MARGIN = 12.dp

// How far the games sit above the screen's middle, so their name stays clear
// of the buttons at the bottom.
internal val CAROUSEL_LIFT = 36.dp

// Gap between the top bar and the screen's sides.
private val TOP_BAR_MARGIN = 8.dp
private val CORNER_BUTTON_SIZE = 48.dp
private val ADD_SIZE = 32.dp

private const val TEST_TAPS = 3
private const val TEST_TAP_WINDOW_MS = 700L
private val TEST_TAP_AREA = 72.dp

// How much larger the centered game grows while it starts.
internal const val LAUNCH_ZOOM = .2f

// If the game's window has not covered the home screen by then, the launch
// animation stops so the screen is usable again.
private const val LAUNCH_TIMEOUT_MS = 45_000L

// Pause between pressing Play and opening the game, so the launch animation shows.
private const val LAUNCH_DELAY_MS = 200L

/**
 * Home screen: a moving background, the selected games in a horizontal
 * carousel where the centered game is large and the others shrink and fade with
 * distance, and under it Game settings, Play and Exit. App settings and Patch
 * a game sit at the bottom left.
 */
@Composable
fun gameHome(
    games: List<HomeGame>,
    activePackage: String?,
    starting: Boolean,
    error: String?,
    onActiveChange: (String) -> Unit,
    moduleRuns: Boolean,
    moduleIdle: Boolean,
    autoStart: (String) -> Boolean,
    onAutoStart: (String, Boolean) -> Unit,
    onPlay: (game: String, mode: LaunchMode) -> Unit,
    onGameSettings: (String?) -> Unit,
    onAddGames: () -> Unit,
    onExit: () -> Unit,
    onTestScreen: () -> Unit,
    /** Null where this phone cannot patch games. */
    onPatchGame: (() -> Unit)?,
    onAppSettings: () -> Unit,
    /** Starts recording the screen, or stops the recording running. */
    onRecord: () -> Unit,
    /** Opens the saved recordings; held down on the record button. */
    onRecordings: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var scroll by remember { mutableFloatStateOf(0f) }
    // The game being opened. A 32-bit game can take a while before its window
    // appears, so the home screen keeps animating until the game covers it.
    var launching by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(error) { if (error != null) launching = null }
    LaunchedEffect(launching) {
        if (launching != null) {
            delay(LAUNCH_TIMEOUT_MS)
            launching = null
        }
    }
    // 0 on the home screen, 1 once the game being opened has taken the stage.
    val entrance = remember { Animatable(0f) }
    val entering by entrance.asState()
    LaunchedEffect(launching) {
        entrance.animateTo(if (launching != null) 1f else 0f, tween(650, easing = FastOutSlowInEasing))
    }
    val context = LocalContext.current
    val taps = rememberTapRippleState()
    val homeScope = rememberCoroutineScope()

    // Plays the launch animation, then starts the game.
    fun startAnimated(game: String, start: () -> Unit) {
        launching = game
        homeScope.launch {
            delay(LAUNCH_DELAY_MS)
            start()
        }
    }
    // A game added from an APK file is not on the phone: the root module cannot open it.
    fun canUseModule(game: String) = moduleRuns && games.firstOrNull { it.packageName == game }?.onPhone != false

    // Android cannot open it as itself on the virtual screen either.
    fun canUseScreen(game: String) = GameDisplay.available() && games.firstOrNull { it.packageName == game }?.onPhone != false
    var choosing by remember { mutableStateOf<String?>(null) }
    choosing?.let { game ->
        launchDialog(
            title = games.firstOrNull { it.packageName == game }?.label ?: game,
            moduleUsable = canUseModule(game),
            moduleIdle = moduleIdle,
            overGameAvailable = remember(game) { canUseScreen(game) },
            autoStart = remember(game) { autoStart(game) },
            onAutoStart = { onAutoStart(game, it) },
            onOpen = { mode ->
                choosing = null
                startAnimated(game) { onPlay(game, mode) }
            },
            onDismiss = { choosing = null },
        )
    }
    // The game has the screen now, or had it. At once: a hidden screen draws no
    // frames, so a fade would run only when the user comes back.
    onScreenLeft(returned = !starting) {
        launching = null
        homeScope.launch { entrance.snapTo(0f) }
    }
    // Where the home screen and the carousel are laid out, to put the fabric's
    // gravity well right under the selected game.
    var homeArea by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var carouselArea by remember { mutableStateOf<LayoutCoordinates?>(null) }
    // The well forms once there are games, and deepens as a game opens.
    val hasGames by animateFloatAsState(
        targetValue = if (games.isEmpty()) 0f else 1f,
        animationSpec = tween(900),
        label = "hasGames",
    )
    // The buttons blur this layer: the fabric, the dimming and the ripples.
    val behindButtons = if (CAN_BLUR) rememberLayerBackdrop() else null
    CompositionLocalProvider(LocalBlurBackdrop provides behindButtons) {
        Box(Modifier.fillMaxSize().backgroundTaps(taps).onGloballyPositioned { homeArea = it }) {
            Box(Modifier.fillMaxSize().then(if (behindButtons != null) Modifier.layerBackdrop(behindButtons) else Modifier)) {
                spacetimeBackground(
                    scroll = { scroll },
                    focus = {
                        val home = homeArea
                        val carousel = carouselArea
                        if (home != null && carousel != null && home.isAttached && carousel.isAttached) {
                            home.localBoundingBoxOf(carousel).center
                        } else {
                            Offset.Unspecified
                        }
                    },
                    gravity = {
                        // Full when a game sits in the middle, flat halfway between two games.
                        val between = ((scroll - round(scroll)).absoluteValue * 2f).coerceAtMost(1f)
                        (1f - between) * hasGames * (1f + .4f * entering)
                    },
                )
                // The room dims as the game opens.
                Box(Modifier.fillMaxSize().graphicsLayer { alpha = entering }.background(Color.Black.copy(alpha = .55f)))
                tapRipples(taps, Modifier.fillMaxSize())
            }
            // Add and the app name at the top left in either language: right under
            // the status bar and about 8dp from the screen's side. It keeps clear of
            // the system bars only, not of a camera cutout on that side, so it sits as
            // close to the edge as it does on the right.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    Modifier.align(Alignment.TopStart).fillMaxWidth()
                        .screenPadding(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)
                        .padding(horizontal = TOP_BAR_MARGIN)
                        .graphicsLayer { alpha = 1f - entering },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    blurButton(onClick = onAddGames, size = ADD_SIZE, modifier = Modifier.padding(end = 8.dp)) {
                        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_apps), modifier = Modifier.size(20.dp))
                    }
                    Text(
                        stringResource(R.string.app_name),
                        // No space above or below the letters.
                        style = MaterialTheme.typography.titleLarge.copy(
                            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
                        ),
                        color = colors.onBackground,
                        maxLines = 1,
                    )
                }
            }
            BoxWithConstraints(Modifier.fillMaxSize().screenPadding()) {
                val tile = ((maxHeight - HOME_CHROME_HEIGHT) / (1f + LAUNCH_ZOOM)).coerceIn(MIN_TILE_SIZE, MAX_TILE_SIZE)
                // The games sit a little above the middle of the screen, their name below
                // them and the buttons at the bottom.
                if (games.isEmpty()) {
                    emptyHome(tile, onAddGames, onGameSettings, onExit)
                } else {
                    gameCarousel(
                        games, tile, activePackage, starting, error, { entering }, { scroll = it }, { carouselArea = it }, onActiveChange,
                        // With the root module the installed game opens; without it, the virtual environment.
                        onPlay = { game -> startAnimated(game) { onPlay(game, LaunchMode.forPlay(Preferences.getPlayMode(context), canUseModule(game), canUseScreen(game))) } },
                        onChoosePlay = { choosing = it },
                        onGameSettings, onExit,
                    )
                }
            }
            // App settings in the bottom corner that reading starts from, the screen recorder
            // and Patch a game after it: on the left in English, on the right in Arabic. As close to the
            // corner as Add is to the top one: 8dp from the side and from the bottom, clear
            // of the side system bars only.
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.align(Alignment.BottomStart)
                    .screenPadding(WindowInsetsSides.Horizontal)
                    .padding(start = TOP_BAR_MARGIN, bottom = TOP_BAR_MARGIN)
                    .graphicsLayer { alpha = 1f - entering },
            ) {
                val appSettingsPress = remember { MutableInteractionSource() }
                blurButton(
                    onClick = onAppSettings,
                    enabled = launching == null,
                    size = CORNER_BUTTON_SIZE,
                    interactionSource = appSettingsPress,
                    modifier = Modifier.pressBounce(appSettingsPress),
                ) {
                    Icon(
                        Icons.Default.Settings,
                        contentDescription = stringResource(R.string.home_app_settings),
                        modifier = Modifier.pressTurn(appSettingsPress),
                    )
                }
                // Red while a recording runs, with Stop in place of Record. Held down, it opens the
                // saved recordings.
                val recording = RecorderControl.busy
                blurButton(onClick = onRecord, enabled = launching == null, size = CORNER_BUTTON_SIZE, onLongClick = onRecordings) {
                    Icon(
                        if (recording) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                        contentDescription = recordLabel(),
                        tint = if (recording) colors.error else LocalContentColor.current,
                    )
                }
                if (onPatchGame != null) {
                    blurButton(onClick = onPatchGame, enabled = launching == null, size = CORNER_BUTTON_SIZE) {
                        Icon(Icons.Default.Build, contentDescription = stringResource(R.string.patch_game))
                    }
                }
            }
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Box(
                    Modifier.align(Alignment.BottomEnd).size(TEST_TAP_AREA).pointerInput(onTestScreen) {
                        var taps = 0
                        var last = 0L
                        detectTapGestures {
                            val now = SystemClock.uptimeMillis()
                            taps = if (now - last <= TEST_TAP_WINDOW_MS) taps + 1 else 1
                            last = now
                            if (taps >= TEST_TAPS) {
                                taps = 0
                                onTestScreen()
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun BoxWithConstraintsScope.emptyHome(tile: Dp, onAddGames: () -> Unit, onGameSettings: (String?) -> Unit, onExit: () -> Unit) {
    // The Add tile takes the place of the games, right in the middle.
    blurButton(
        onClick = onAddGames,
        size = tile,
        shape = RoundedCornerShape(32.dp),
        modifier = Modifier.align(Alignment.Center).offset(y = -CAROUSEL_LIFT),
    ) {
        Icon(Icons.Default.Add, contentDescription = stringResource(R.string.add_apps), modifier = Modifier.size(48.dp))
    }
    Column(
        Modifier.align(Alignment.TopCenter).padding(top = (maxHeight + tile) / 2 - CAROUSEL_LIFT),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            stringResource(R.string.home_empty),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onBackground,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(24.dp),
        )
    }
    // No game to select yet: Play stays gray and the game settings open locked.
    homeButtons(
        selected = null,
        starting = false,
        opening = false,
        onPlay = {},
        onChoosePlay = {},
        onGameSettings = onGameSettings,
        onExit = onExit,
        modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = BUTTONS_BOTTOM_MARGIN),
    )
}
