package com.yassernull.robiangameturbo.core.managers

import android.content.Context
import android.system.Os

/**
 * The app's root module, which applies a game's settings when the installed game itself is opened.
 *
 * Installed is not the same as running: with Zygisk off (KernelSU and APatch need a Zygisk module of
 * their own, turned on), or before the restart after installing it, the folder is there and nothing
 * loads the module. A game opened then would run without any setting, so only [isRunning] lets it.
 */
object RootModule {
    private const val PREFERENCES = "app_prefs"
    private const val INSTALLED_KEY = "root_module_present"

    // Where the root manager (Magisk, KernelSU or APatch) keeps the app's root module.
    private const val MODULE_DIR = "/data/adb/modules/robian-game-turbo"

    // Set in the app's own process by the module as the process starts (module/native/src/main.cpp).
    private const val RUNS_VARIABLE = "ROBIAN_MODULE_RUNS"

    private fun preferences(context: Context) = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /** Zygisk loaded the module into this app and its companion answered, so it reaches games too. Needs no root. */
    val isRunning: Boolean by lazy { Os.getenv(RUNS_VARIABLE) == "1" }

    /** True when the module was found installed and turned on the last time it was checked. */
    fun isInstalled(context: Context): Boolean = isRunning || preferences(context).getBoolean(INSTALLED_KEY, false)

    /**
     * Checks with root whether the module is installed and turned on, and saves
     * the answer. Blocks while root answers, so call it off the main thread.
     * Returns true when the answer changed.
     */
    fun refresh(context: Context): Boolean {
        val before = isInstalled(context)
        val installed = RootShell.run("test -d $MODULE_DIR && test ! -f $MODULE_DIR/disable")?.isSuccess == true
        preferences(context).edit().putBoolean(INSTALLED_KEY, installed).apply()
        return before != (isRunning || installed)
    }
}
