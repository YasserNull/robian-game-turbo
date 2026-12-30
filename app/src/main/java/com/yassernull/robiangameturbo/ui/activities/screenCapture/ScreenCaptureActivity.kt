// Asks Android to let the recorder take the whole screen, and hands its answer to the recording service
package com.yassernull.robiangameturbo.ui.activities.screenCapture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import com.yassernull.robiangameturbo.core.recorder.RecorderControl
import com.yassernull.robiangameturbo.services.RecordingService

/**
 * No screen of its own: it shows Android's question to record the screen, over the game, and
 * closes. Android asks it again for each recording.
 */
class ScreenCaptureActivity : Activity() {
    private var game: String? = null
    private var id: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        game = intent.getStringExtra(EXTRA_GAME)
        id = intent.getStringExtra(EXTRA_ID)
        if (savedInstanceState != null) return
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null || game == null || id == null) {
            refused()
            return
        }
        // The whole display: a single app could leave the game's own window out.
        val ask = if (Build.VERSION.SDK_INT >= 34) manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay()) else manager.createScreenCaptureIntent()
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
        val game = game
        val id = id
        if (resultCode == RESULT_OK && data != null && game != null && id != null) {
            RecordingService.startedScreen(applicationContext, game, id, intent.getBooleanExtra(EXTRA_MIC, false), resultCode, data)
            finish()
        } else {
            refused()
        }
    }

    private fun refused() {
        RecorderControl.cancel(applicationContext)
        finish()
    }

    companion object {
        private const val ASK = 1
        private const val EXTRA_GAME = "game"
        private const val EXTRA_ID = "id"
        private const val EXTRA_MIC = "mic"

        fun open(context: Context, game: String, id: String, mic: Boolean) {
            val intent = Intent(context, ScreenCaptureActivity::class.java)
                .putExtra(EXTRA_GAME, game)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_MIC, mic)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
            runCatching { context.startActivity(intent) }.onFailure { RecorderControl.cancel(context) }
        }
    }
}
