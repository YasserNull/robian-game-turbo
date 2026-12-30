package com.yassernull.robiangameturbo.services

import android.content.ComponentName
import android.content.Context
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.preferences.readAppConfig
import com.yassernull.robiangameturbo.core.recorder.RecorderControl
import com.yassernull.robiangameturbo.core.recorder.RecorderHost
import com.yassernull.robiangameturbo.core.recorder.RecorderSettings

/**
 * The Screen recorder tile of Quick Settings: starts or stops recording the game the in-game menu
 * is shown for. It cannot reach a patched game, which runs its menu itself.
 */
class ScreenRecorderTileService : TileService() {
    override fun onStartListening() = update()

    override fun onClick() {
        val game = RecorderControl.shownGame?.takeIf { RecorderControl.shownHost != RecorderHost.PATCHED } ?: return
        RecorderControl.toggle(applicationContext, game, RecorderControl.shownHost)
        update()
    }

    private fun update() {
        val tile = qsTile ?: return
        val game = RecorderControl.shownGame?.takeIf { RecorderControl.shownHost != RecorderHost.PATCHED }
        val on = game != null && RecorderSettings.enabled(readAppConfig(this, game).let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } })
        val recording = RecorderControl.running != null || RecorderControl.countdown > 0
        tile.state = when {
            recording -> Tile.STATE_ACTIVE
            on -> Tile.STATE_INACTIVE
            else -> Tile.STATE_UNAVAILABLE
        }
        tile.label = getString(R.string.recorder_title)
        tile.updateTile()
    }

    companion object {
        /** The recording started or stopped: the tile shows it at once. */
        fun refresh(context: Context) {
            runCatching { requestListeningState(context, ComponentName(context, ScreenRecorderTileService::class.java)) }
        }
    }
}
