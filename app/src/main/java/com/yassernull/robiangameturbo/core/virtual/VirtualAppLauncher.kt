package com.yassernull.robiangameturbo.core.virtual

import android.os.Build
import android.util.Log
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.managers.ShizukuFileProxy
import com.yassernull.robiangameturbo.services.showVirtualFloatingControls
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.HookSwitch
import java.io.File

internal object VirtualAppLauncher {
    private const val TAG = "VirtualAppLauncher"
    private val googlePackages = listOf(
        "com.google.android.gsf",
        "com.google.android.gms",
        "com.android.vending",
    )

    // Installation and launch can block on the virtual service; call from a worker thread.
    fun launch(packageName: String) {
        val core = BlackBoxCore.get()
        val hostContext = BlackBoxCore.getContext()
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) { hostContext.getString(R.string.virtual_error_android) }
        hostContext.getSharedPreferences("virtual_session", 0).edit().putString("package", packageName).apply()
        val userId = 0
        // The convenience isInstalled() falls back to the phone's PackageManager.
        // Query the virtual service so a real installation cannot skip cloning.
        val packageManager = checkNotNull(BlackBoxCore.getBPackageManager().getServiceWithFallback()) {
            hostContext.getString(R.string.virtual_error_service)
        }
        // Google APIs query these packages through the virtual package manager.
        // The host installations are intentionally hidden from guest apps because
        // their services cannot authenticate a process running under the host UID.
        val availableGooglePackages = googlePackages.filter { googlePackage ->
            runCatching { hostContext.packageManager.getApplicationInfo(googlePackage, 0) }.isSuccess
        }
        if (availableGooglePackages.size == googlePackages.size) {
            for (googlePackage in googlePackages) {
                if (!packageManager.isInstalled(googlePackage, userId) ||
                    packageManager.getPackageInfo(googlePackage, 0, userId) == null
                ) {
                    val installed = core.installPackageAsUser(googlePackage, userId)
                    check(installed.success) {
                        hostContext.getString(R.string.virtual_error_google_install, googlePackage, installed.msg ?: hostContext.getString(R.string.virtual_error_unknown))
                    }
                    Log.i(TAG, "Installed $googlePackage in virtual user $userId")
                }
                check(
                    packageManager.isInstalled(googlePackage, userId) &&
                        packageManager.getPackageInfo(googlePackage, 0, userId) != null,
                ) {
                    hostContext.getString(R.string.virtual_error_google_missing, googlePackage)
                }
            }
        } else {
            Log.w(TAG, "Virtual Google setup skipped, not on this phone: ${googlePackages - availableGooglePackages.toSet()}")
        }
        // A game added from an APK file is only in the virtual environment: there is no
        // installation on the phone to install or refresh it from.
        val onPhone = VirtualApps.onPhone(hostContext, packageName)
        if (!packageManager.isInstalled(packageName, userId)) {
            check(onPhone) { hostContext.getString(R.string.virtual_error_apk_missing) }
            val installed = core.installPackageAsUser(packageName, userId)
            check(installed.success) { installed.msg ?: hostContext.getString(R.string.virtual_error_install) }
        }
        check(packageManager.isInstalled(packageName, userId)) { hostContext.getString(R.string.virtual_error_not_installed) }
        val intent = checkNotNull(BlackBoxCore.getPackageManager().getLaunchIntentForPackage(packageName)) {
            hostContext.getString(R.string.virtual_error_no_launch)
        }
        // Refresh installations created with incomplete component metadata.
        if (onPhone && packageManager.resolveActivity(intent, 0, null, userId)?.activityInfo == null) {
            val installed = core.installPackageAsUser(packageName, userId)
            check(installed.success) { installed.msg ?: hostContext.getString(R.string.virtual_error_install) }
        }
        checkNotNull(packageManager.resolveActivity(intent, 0, null, userId)?.activityInfo) {
            hostContext.getString(R.string.virtual_error_launch_missing)
        }
        // Graphics libraries cache the renderer. A fresh guest process reads the latest config.
        packageManager.stopPackage(packageName, userId)
        File(hostContext.filesDir, "config").listFiles { file ->
            file.name.startsWith("$packageName.fps.")
        }?.forEach(File::delete)
        VirtualSessionLog.start(hostContext, packageName)
        // The proxy serves the native IO hooks.
        if (HookSwitch.isOff(packageName, HookSwitch.Part.NATIVE_HOOKS)) {
            ShizukuFileProxy.stop(hostContext)
            Log.w(TAG, "Native hooks are off in Settings: no Shizuku data proxy for $packageName")
        } else if (ShizukuFileProxy.ensureStarted(hostContext, packageName)) {
            Log.i(TAG, "Shizuku external-data proxy is active for $packageName")
        } else {
            Log.w(TAG, "Shizuku external-data proxy unavailable: ${ShizukuFileProxy.error()}")
        }
        val result = BlackBoxCore.getBActivityManager().startActivityAms(userId, intent, null, null, null, -1, 0, null)
        check(result >= 0) { hostContext.getString(R.string.virtual_error_start, result) }
        showVirtualFloatingControls(hostContext)
    }
}
