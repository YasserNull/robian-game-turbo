// The games the home screen puts into and takes out of the virtual environment
package com.yassernull.robiangameturbo.core.virtual

import android.util.Log
import com.yassernull.robiangameturbo.R
import top.niunaijun.blackbox.BlackBoxCore
import top.niunaijun.blackbox.core.system.pm.IBPackageManagerService

internal object VirtualApps {
    private const val TAG = "VirtualApps"
    private const val USER_ID = 0

    // The virtual service itself: the convenience calls fall back to the phone's package manager.
    private fun service(): IBPackageManagerService = checkNotNull(BlackBoxCore.getBPackageManager().getServiceWithFallback()) {
        BlackBoxCore.getContext().getString(R.string.virtual_error_service)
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
