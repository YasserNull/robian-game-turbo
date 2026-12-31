// Asks Android to capture the game for frame generation over it, and hands its answer to the capture
package com.yassernull.robiangameturbo.ui.activities.overlayGame

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.services.OverlayCaptureService

/**
 * No screen of its own: it shows Android's question over the game and closes. The user picks "A
 * single app" and the game, so only the game is captured: a capture of the whole screen would take
 * in the frames shown over it too. Android asks again each time.
 */
class OverlayConsentActivity : Activity() {
    private lateinit var game: String

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        game = intent.getStringExtra(EXTRA_GAME).orEmpty()
        if (savedInstanceState != null) return
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null || game.isEmpty() || Build.VERSION.SDK_INT < 34) {
            refused()
            return
        }
        val ask = manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForUserChoice())
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(ask, ASK)
        }.onFailure { refused() }
    }

    @Deprecated("Activity's own result, with no AndroidX here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != ASK) return
        if (resultCode == RESULT_OK && data != null) {
            runCatching { OverlayCaptureService.start(applicationContext, game, resultCode, data) }.onFailure { refused() }
        } else {
            refused()
        }
        finish()
    }

    private fun refused() {
        Toast.makeText(applicationContext, R.string.over_game_refused, Toast.LENGTH_LONG).show()
        finish()
    }

    companion object {
        private const val ASK = 1
        private const val EXTRA_GAME = "game"

        fun intent(context: Context, game: String): Intent = Intent(context, OverlayConsentActivity::class.java)
            .putExtra(EXTRA_GAME, game)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
    }
}
