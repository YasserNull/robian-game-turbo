// Asks Android to let the recorder take the whole screen, and hands its answer to the recorder
package com.yassernull.robiangameturbo.ui.activities.screenCapture

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import com.yassernull.robiangameturbo.core.recorder.RecorderControl

/**
 * No screen of its own: it shows Android's question to record the screen, over whatever is in
 * front, and closes. Android asks again for each recording.
 */
class ScreenCaptureActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val manager = getSystemService(MediaProjectionManager::class.java)
        if (manager == null) {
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
        if (resultCode == RESULT_OK && data != null) RecorderControl.screenAllowed(applicationContext, resultCode, data) else RecorderControl.screenRefused(applicationContext)
        finish()
    }

    private fun refused() {
        RecorderControl.screenRefused(applicationContext)
        finish()
    }

    companion object {
        private const val ASK = 1

        fun intent(context: Context): Intent = Intent(context, ScreenCaptureActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)

        fun open(context: Context, intent: Intent) {
            runCatching { context.startActivity(intent) }.onFailure { RecorderControl.screenRefused(context) }
        }
    }
}
