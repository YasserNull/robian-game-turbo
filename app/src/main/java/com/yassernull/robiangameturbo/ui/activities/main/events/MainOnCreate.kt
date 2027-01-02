// MainActivity.onCreate: the home screen and the dialogs over it
package com.yassernull.robiangameturbo.ui.activities.main.events

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.managers.RootModule
import com.yassernull.robiangameturbo.core.preferences.Preferences
import com.yassernull.robiangameturbo.core.virtual.VirtualPermissionGate
import com.yassernull.robiangameturbo.core.virtual.VirtualSessionLog
import com.yassernull.robiangameturbo.core.virtual.shareVirtualDiagnostics
import com.yassernull.robiangameturbo.ui.activities.main.MainActivity
import com.yassernull.robiangameturbo.ui.activities.main.segments.mainContent
import com.yassernull.robiangameturbo.ui.activities.settings.SettingsActivity
import com.yassernull.robiangameturbo.ui.components.appEntrance
import com.yassernull.robiangameturbo.ui.components.applyStatusBarColor
import com.yassernull.robiangameturbo.ui.components.virtualCrashDialog
import com.yassernull.robiangameturbo.ui.dialogs.startupPermissionDialogs
import com.yassernull.robiangameturbo.ui.theme.robianGameTurboTheme

internal fun MainActivity.handleOnCreate() {
    currentLanguage = Preferences.getLanguage(this)
    currentModulePresent = RootModule.isInstalled(this)
    virtualPermissionGate = VirtualPermissionGate(this)
    // Holding Play says why the installed root module cannot be used, when it does not run.
    Thread {
        if (RootModule.refresh(applicationContext)) runOnUiThread { if (!isDestroyed) recreate() }
    }.start()
    setContent {
        robianGameTurboTheme {
            applyStatusBarColor(MaterialTheme.colorScheme.surface)
            appEntrance { entered ->
                mainContent(
                    onSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
                    onLaunchVirtualApp = { packageName, onReady, onError ->
                        virtualPermissionGate.request(packageName, onReady, onError)
                    },
                    onExit = { finishAndRemoveTask() },
                )
                // Once the home screen is in, ask for the permissions the app still needs.
                startupPermissionDialogs(ready = entered)
            }
            pendingVirtualCrash?.let { report ->
                virtualCrashDialog(
                    report = report,
                    onCopyDiagnostics = {
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText(getString(R.string.virtual_crash_title), report))
                    },
                    onShareFiles = { shareVirtualDiagnostics(this) },
                    onClose = {
                        VirtualSessionLog.markCrashShown(applicationContext)
                        pendingVirtualCrash = null
                    },
                )
            }
        }
    }
}
