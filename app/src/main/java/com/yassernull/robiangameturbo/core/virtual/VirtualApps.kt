// The games the home screen puts into and takes out of the virtual environment
package com.yassernull.robiangameturbo.core.virtual

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.util.Log
import com.yassernull.robiangameturbo.R
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.system.pm.IBPackageManagerService
import java.io.File
import java.util.UUID

internal object VirtualApps {
    private const val TAG = "VirtualApps"
    private const val USER_ID = 0

    // The virtual service itself: the convenience calls fall back to the phone's package manager.
    private fun service(): IBPackageManagerService = checkNotNull(BlackBoxCore.getBPackageManager().getServiceWithFallback()) {
        BlackBoxCore.getContext().getString(R.string.virtual_error_service)
    }

    /** Whether [packageName] is installed on the phone itself, outside the virtual environment. */
    fun onPhone(context: Context, packageName: String): Boolean =
        runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.isSuccess

    /**
     * Apps in the virtual environment that are not on the phone, as added with Select APK.
     * Each one's source is its APK in the virtual environment, so its name and icon load from
     * there. Empty while the virtual service is not up. Call from a worker thread.
     */
    fun notOnPhone(context: Context): List<ApplicationInfo> {
        val service = BlackBoxCore.getBPackageManager().getServiceWithFallback() ?: return emptyList()
        return service.getInstalledApplications(0, USER_ID).orEmpty().filter { !onPhone(context, it.packageName) }
    }

    /**
     * Installs the APK at [uri] in the virtual environment, without installing it on the
     * phone, and returns its package name. The file is copied into the app's cache first and
     * the virtual environment keeps its own copy in the app's private data; nothing is left on
     * shared storage. A 32-bit only game is accepted where the ARM32 runtime can translate it.
     * Blocks while it copies and installs; call from a worker thread.
     */
    fun addApk(context: Context, uri: Uri): String {
        val apk = File(context.cacheDir, "picked-${UUID.randomUUID()}.apk")
        try {
            val input = checkNotNull(context.contentResolver.openInputStream(uri)) { context.getString(R.string.apk_error_invalid) }
            input.use { from -> apk.outputStream().use { from.copyTo(it) } }
            val packageName = checkNotNull(context.packageManager.getPackageArchiveInfo(apk.path, 0)?.packageName) {
                context.getString(R.string.apk_error_invalid)
            }
            val installed = BlackBoxCore.get().installPackageAsUser(apk, USER_ID)
            check(installed.success) {
                context.getString(R.string.apk_error_install, installed.msg ?: context.getString(R.string.virtual_error_unknown))
            }
            check(service().isInstalled(packageName, USER_ID)) { context.getString(R.string.virtual_error_not_installed) }
            Log.i(TAG, "Added $packageName from an APK to virtual user $USER_ID")
            return packageName
        } finally {
            apk.delete()
        }
    }

    /** Those of [packages] installed in the virtual environment. Call from a worker thread. */
    fun installed(packages: Collection<String>): Set<String> {
        if (packages.isEmpty()) return emptySet()
        val service = service()
        return packages.filterTo(mutableSetOf()) { service.isInstalled(it, USER_ID) }
    }

    /**
     * Removes each of [packages] from the virtual environment, its data with it. A game
     * unticked in the app picker leaves the virtual environment entirely; the installed
     * game on the phone is not touched. Blocks on the virtual service; call from a worker thread.
     */
    fun remove(packages: Collection<String>) {
        if (packages.isEmpty()) return
        val service = service()
        for (packageName in packages) {
            if (!service.isInstalled(packageName, USER_ID)) continue
            service.uninstallPackageAsUser(packageName, USER_ID)
            Log.i(TAG, "Removed $packageName from virtual user $USER_ID")
        }
    }
}
