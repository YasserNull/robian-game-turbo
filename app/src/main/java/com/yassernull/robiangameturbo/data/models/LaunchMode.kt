package com.yassernull.robiangameturbo.data.models

/**
 * Where a game is opened: in the virtual environment, as itself with the root module, or as
 * itself with frame generation shown over it (Shizuku), which the app calls the virtual screen.
 * [id] is what the app's settings save.
 */
enum class LaunchMode(val id: String) {
    VIRTUAL("virtual"),
    ROOT("root"),
    OVERLAY("virtual_screen"),
    ;

    companion object {
        /** The setting's value that leaves the choice to [forPlay]. */
        const val AUTO = "auto"

        /**
         * What Play does, with [setting] saved as its default. A choice that cannot be used now, or
         * not for this game, gives way to the automatic one: the module, which reaches the most in
         * the real game, then the virtual screen, then the virtual environment, which always works.
         */
        fun forPlay(setting: String, moduleUsable: Boolean, screenUsable: Boolean): LaunchMode {
            val usable = entries.filter { it == VIRTUAL || (it == ROOT && moduleUsable) || (it == OVERLAY && screenUsable) }
            return usable.firstOrNull { it.id == setting } ?: listOf(ROOT, OVERLAY, VIRTUAL).first { it in usable }
        }
    }
}
