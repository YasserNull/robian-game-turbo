package com.yassernull.robiangameturbo.services

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.recorder.RecorderControl

/**
 * The Screen recorder tile of Quick Settings: starts a recording, or stops the one running, from
 * anywhere, with the app open or not. In front of a game whose frames the engine records it
 * records them, anywhere else the whole screen, after Android asks.
 */
class ScreenRecorderTileService : TileService() {
    override fun onStartListening() = update()

    override fun onClick() {
        if (isLocked) unlockAndRun(::toggle) else toggle()
    }

    private fun toggle() {
        RecorderControl.toggle(applicationContext) { ask -> askOverPanel(ask) }
        update()
    }

    // Android's question shows over the closed panel: from a tile, an activity may only start that way.
    private fun askOverPanel(ask: Intent) {
        val shown = runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 0, ask, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(ask)
            }
        }
        if (shown.isFailure) RecorderControl.screenRefused(applicationContext)
    }

    private fun update() {
        val tile = qsTile ?: return
        tile.state = if (RecorderControl.busy) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.recorder_title)
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (RecorderControl.busy) getString(R.string.recorder_tile_recording) else null
        tile.updateTile()
    }

    companion object {
        /** The recording started or stopped: the tile shows it at once. */
        fun refresh(context: Context) {
            runCatching { requestListeningState(context, ComponentName(context, ScreenRecorderTileService::class.java)) }
        }
    }
}
