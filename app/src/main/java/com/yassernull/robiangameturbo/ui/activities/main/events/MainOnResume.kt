// MainActivity.onResume: recreate after a language or root module change, save cut-off recordings, give games the recorder's settings, and show a crash report
package com.yassernull.robiangameturbo.ui.activities.main.events

import com.yassernull.robiangameturbo.core.managers.RootModule
import com.yassernull.robiangameturbo.core.preferences.Preferences
import com.yassernull.robiangameturbo.core.recorder.RecorderConfig
import com.yassernull.robiangameturbo.core.virtual.VirtualSessionLog
import com.yassernull.robiangameturbo.services.RecordingService
import com.yassernull.robiangameturbo.ui.activities.main.MainActivity

internal fun MainActivity.handleOnResume() {
    if (Preferences.getLanguage(this) != currentLanguage || RootModule.isInstalled(this) != currentModulePresent) {
        recreate()
        return
    }
    // A recording whose saving was cut off (the phone restarted, the app was stopped) is saved now.
    RecordingService.resumePending(applicationContext)
    // Games added since get the recorder's settings, which their engine reads when they start.
    Thread { runCatching { RecorderConfig.syncAll(applicationContext) } }.start()
    Thread {
        repeat(4) { attempt ->
            if (attempt > 0) Thread.sleep(500)
            val report = runCatching { VirtualSessionLog.pendingCrash(applicationContext) }.getOrNull()
            if (report != null) {
                runOnUiThread { if (!isDestroyed) pendingVirtualCrash = report }
                return@Thread
            }
        }
    }.start()
}
