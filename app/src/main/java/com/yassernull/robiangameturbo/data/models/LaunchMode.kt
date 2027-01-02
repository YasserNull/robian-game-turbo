package com.yassernull.robiangameturbo.data.models

/**
 * Where a game is opened: in the virtual environment, as itself with the root module, on a separate
 * screen through Shizuku, or as itself with frame generation shown over it.
 */
enum class LaunchMode { VIRTUAL, ROOT, DISPLAY, OVERLAY }
