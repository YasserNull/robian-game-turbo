// What the in-game menu shows for a game on a separate screen (Shizuku) or with frame generation over
// it: settings that need code inside the game are grayed, with the reason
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
 * [content] shown grayed and closed to touch, under the reason: on a separate screen, or with frame
 * generation over it ([overGame]), the game runs untouched, so what needs the engine inside it has no
 * effect. Elsewhere [content] as it is.
 */
@Composable
internal fun needsGameCode(displayMode: Boolean, overGame: Boolean = false, content: @Composable () -> Unit) {
    if (!displayMode) {
        content()
        return
    }
    grayed(stringResource(if (overGame) R.string.over_game_needs_game_code else R.string.display_needs_game_code), content)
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
 * Frames on a separate screen: the frame cap is the screen's own rate, set as it is made; frame
 * generation and blending work on the finished picture; low latency asks the game itself for each
 * touch, which only code inside it can do. Over the game the game draws on the phone's own screen,
 * at the rate it chooses.
 */
@Composable
internal fun displayFramesSection(menu: MenuActions) {
    val values = menu.host.values
    val overGame = menu.host.overGame
    if (overGame) {
        grayed(stringResource(R.string.over_game_fps_note)) { gameFpsSlider(storedValue = values["GAME_FPS"].orEmpty()) { menu.save("GAME_FPS", it) } }
    } else {
        gameFpsSlider(storedValue = values["GAME_FPS"].orEmpty()) { menu.save("GAME_FPS", it) }
        settingNote(stringResource(R.string.display_game_fps_note))
    }
    frameGenerationSettings(values = values, onSettingChange = menu::save)
    needsGameCode(true, overGame) { lowLatencySwitch(values = values, onSettingChange = menu::save) }
    frameBlendingSettings(values = values, onSettingChange = menu::save)
}

/** Graphics on a separate screen: motion blur is drawn on the picture; texture quality is the game's own drawing. */
@Composable
internal fun displayGraphicsSection(menu: MenuActions) {
    val values = menu.host.values
    needsGameCode(true, menu.host.overGame) { textureQualitySettings(values = values, onSettingChange = menu::save) }
    motionBlurSettings(values = values, onSettingChange = menu::save)
}
