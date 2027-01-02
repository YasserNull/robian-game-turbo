// One recording over the whole screen, with a pause button and a bar to move through it
package com.yassernull.robiangameturbo.ui.activities.recordings

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.util.Log
import android.view.WindowManager
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.managers.LocaleManager
import com.yassernull.robiangameturbo.core.recorder.RecordingLibrary.Clip
import com.yassernull.robiangameturbo.ui.theme.robianGameTurboTheme
import kotlinx.coroutines.delay

private const val WIDE = 16f / 9f
private const val CONTROLS_MS = 3_000L
private const val POSITION_EVERY_MS = 100L
private val SHADE = Color.Black.copy(alpha = .6f)

class PlayerActivity : ComponentActivity() {
    private var video: VideoView? = null

    // Null until the video is ready, and again while the screen is left: Android takes the player away with its surface.
    private var player: MediaPlayer? = null
    private var playing by mutableStateOf(true)
    private var positionMs by mutableIntStateOf(0)
    private var lengthMs by mutableIntStateOf(0)
    private var ratio by mutableFloatStateOf(WIDE)

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.getStringExtra(URI)?.let(Uri::parse) ?: return finish()
        ratio = intent.getFloatExtra(RATIO, WIDE)
        positionMs = savedInstanceState?.getInt(POSITION) ?: 0
        playing = savedInstanceState?.getBoolean(PLAYING) ?: true
        requestedOrientation = if (ratio >= 1f) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        coverScreen()
        setContent { robianGameTurboTheme { screen(uri, intent.getStringExtra(NAME).orEmpty()) } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(POSITION, positionMs)
        outState.putBoolean(PLAYING, playing)
    }

    override fun onPause() {
        pause()
        super.onPause()
    }

    override fun onStop() {
        player = null
        super.onStop()
    }

    override fun onDestroy() {
        video?.stopPlayback()
        super.onDestroy()
    }

    private fun coverScreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply { layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES }
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun ready(opened: MediaPlayer) {
        player = opened
        lengthMs = opened.duration.coerceAtLeast(0)
        if (opened.videoWidth > 0 && opened.videoHeight > 0) ratio = opened.videoWidth.toFloat() / opened.videoHeight
        // Also where it was left, when the screen comes back.
        seek(positionMs, exact = true)
        if (playing) video?.start()
    }

    private fun play() {
        if (player == null) return
        // At the end, from the start again.
        if (positionMs >= lengthMs - END_MS) seek(0, exact = true)
        video?.start()
        playing = true
    }

    private fun pause() {
        if (player != null) video?.pause()
        playing = false
    }

    /** [exact] shows that very moment, which takes longer than the key frame nearest to it. */
    private fun seek(ms: Int, exact: Boolean) {
        positionMs = ms
        val open = player ?: return
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                open.seekTo(ms.toLong(), if (exact) MediaPlayer.SEEK_CLOSEST else MediaPlayer.SEEK_CLOSEST_SYNC)
            } else {
                open.seekTo(ms)
            }
        }.onFailure { Log.w(TAG, "Could not move in the recording", it) }
    }

    private fun failed() {
        Toast.makeText(this, R.string.recordings_play_failed, Toast.LENGTH_LONG).show()
        finish()
    }

    @Composable
    private fun screen(uri: Uri, name: String) {
        var controls by remember { mutableStateOf(true) }
        var dragging by remember { mutableStateOf(false) }
        // Counts touches of the controls: each one keeps them a while longer.
        var touches by remember { mutableIntStateOf(0) }
        LaunchedEffect(playing, dragging) {
            while (playing && !dragging) {
                if (player != null) video?.takeIf { it.isPlaying }?.let { positionMs = it.currentPosition }
                delay(POSITION_EVERY_MS)
            }
        }
        LaunchedEffect(controls, playing, dragging, touches) {
            if (!controls || !playing || dragging) return@LaunchedEffect
            delay(CONTROLS_MS)
            controls = false
        }
        Box(
            Modifier.fillMaxSize().background(Color.Black).clickable(remember { MutableInteractionSource() }, indication = null) { controls = !controls },
            contentAlignment = Alignment.Center,
        ) {
            AndroidView(
                factory = { context ->
                    VideoView(context).apply {
                        setOnPreparedListener(::ready)
                        setOnCompletionListener {
                            positionMs = lengthMs
                            playing = false
                            controls = true
                        }
                        setOnErrorListener { _, what, extra ->
                            Log.w(TAG, "The recording could not be played: $what, $extra")
                            failed()
                            true
                        }
                        setVideoURI(uri)
                        video = this
                    }
                },
                modifier = Modifier.aspectRatio(ratio, matchHeightConstraintsFirst = true),
            )
            AnimatedVisibility(controls, enter = fadeIn(), exit = fadeOut(), modifier = Modifier.fillMaxSize()) {
                // A video runs from left to right in every language.
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    controls(
                        name,
                        onPlay = {
                            touches++
                            if (playing) pause() else play()
                        },
                        onDrag = {
                            dragging = true
                            seek(it, exact = false)
                        },
                        onDragged = {
                            dragging = false
                            touches++
                            seek(positionMs, exact = true)
                        },
                    )
                }
            }
        }
    }

    @Composable
    private fun controls(name: String, onPlay: () -> Unit, onDrag: (Int) -> Unit, onDragged: () -> Unit) {
        Box(Modifier.fillMaxSize()) {
            Row(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(SHADE, Color.Transparent))).padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = ::finish) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back), tint = Color.White) }
                Text(name, color = Color.White, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onPlay, modifier = Modifier.align(Alignment.Center).size(72.dp).clip(CircleShape).background(SHADE)) {
                Icon(
                    if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                    contentDescription = stringResource(if (playing) R.string.recordings_pause else R.string.recordings_play),
                    tint = Color.White,
                    modifier = Modifier.size(44.dp),
                )
            }
            Row(
                Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, SHADE))).padding(horizontal = 32.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                time(positionMs)
                Slider(
                    value = positionMs.toFloat().coerceIn(0f, lengthMs.toFloat()),
                    onValueChange = { onDrag(it.toInt()) },
                    onValueChangeFinished = onDragged,
                    valueRange = 0f..lengthMs.coerceAtLeast(1).toFloat(),
                    enabled = lengthMs > 0,
                    modifier = Modifier.weight(1f).padding(horizontal = 16.dp),
                )
                time(lengthMs)
            }
        }
    }

    @Composable
    private fun time(ms: Int) = Text(DateUtils.formatElapsedTime(ms / 1000L), color = Color.White, style = MaterialTheme.typography.labelLarge)

    internal companion object {
        private const val TAG = "PlayerActivity"
        private const val URI = "uri"
        private const val NAME = "name"
        private const val RATIO = "ratio"
        private const val POSITION = "position"
        private const val PLAYING = "playing"
        private const val END_MS = 250

        fun intent(context: Context, clip: Clip): Intent = Intent(context, PlayerActivity::class.java)
            // As text: Android refuses a file's path as an intent's own address, even within the app.
            .putExtra(URI, clip.uri.toString())
            .putExtra(NAME, clip.name)
            .putExtra(RATIO, if (clip.width > 0 && clip.height > 0) clip.width.toFloat() / clip.height else WIDE)
    }
}
