// What the in-game menu shows with frame generation over the game: settings that need code inside the
// game are grayed, with the reason
package com.yassernull.robiangameturbo.ui.menu

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.ui.components.frameBlendingSettings
import com.yassernull.robiangameturbo.ui.components.frameGenerationSettings
import com.yassernull.robiangameturbo.ui.components.gameFpsSlider
import com.yassernull.robiangameturbo.ui.components.lowLatencySwitch
import com.yassernull.robiangameturbo.ui.components.motionBlurSettings
import com.yassernull.robiangameturbo.ui.components.settingNote
import com.yassernull.robiangameturbo.ui.components.textureQualitySettings

private const val GRAYED_ALPHA = .38f

/**
 * [content] shown grayed and closed to touch, under the reason, when frame generation is shown over the
 * game ([overGame]): the game runs untouched, so what needs the engine inside it has no effect.
 * Elsewhere [content] as it is.
 */
@Composable
internal fun needsGameCode(overGame: Boolean, content: @Composable () -> Unit) {
    if (overGame) grayed(stringResource(R.string.over_game_needs_game_code), content) else content()
}

/** [content] shown grayed and closed to touch, under [reason]. */
@Composable
internal fun grayed(reason: String, content: @Composable () -> Unit) {
    settingNote(reason)
    Column(
        Modifier.fillMaxWidth().alpha(GRAYED_ALPHA).pointerInput(Unit) {
            // Taken before the settings see them, so none of them changes.
            awaitPointerEventScope {
                while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
            }
        },
    ) { content() }
}

/**
 * Frames over the game, which draws on the phone's own screen at the rate it chooses: frame generation
 * and blending work on the finished picture; low latency asks the game itself for each touch, which
 * only code inside it can do.
 */
@Composable
internal fun overGameFramesSection(menu: MenuActions) {
    val values = menu.host.values
    grayed(stringResource(R.string.over_game_fps_note)) { gameFpsSlider(storedValue = values["GAME_FPS"].orEmpty()) { menu.save("GAME_FPS", it) } }
    frameGenerationSettings(values = values, onSettingChange = menu::save)
    needsGameCode(true) { lowLatencySwitch(values = values, onSettingChange = menu::save) }
    frameBlendingSettings(values = values, onSettingChange = menu::save)
}

/** Graphics over the game: motion blur is drawn on the picture; texture quality is the game's own drawing. */
@Composable
internal fun overGameGraphicsSection(menu: MenuActions) {
    val values = menu.host.values
    needsGameCode(true) { textureQualitySettings(values = values, onSettingChange = menu::save) }
    motionBlurSettings(values = values, onSettingChange = menu::save)
}
