package com.yassernull.robiangameturbo.services;

import android.view.Surface;

/**
 * A separate screen for one game, made in Shizuku's process (shell or root): the game is opened on
 * it and draws into |surface|, which the app reads its frames from.
 */
interface IGameDisplayUserService {
    /**
     * Makes the screen. |refreshRate| 0 keeps the phone's own rate. |secure| asks for a screen that
     * shows FLAG_SECURE windows too, which only root may make. Returns the display id, or a negative
     * code (GameDisplayCodes).
     */
    int createDisplay(in Surface surface, int width, int height, int dpi, float refreshRate, boolean secure) = 1;
    /** null turns the screen off: the game on it stops as with the phone's screen off. */
    void setSurface(in Surface surface) = 2;
    void resize(int width, int height, int dpi) = 3;
    /** Its windows move to the phone's screen. */
    void releaseDisplay() = 4;
    /** Whether the screen is trusted (its own focus and keyboard), and why not when it is not. */
    String describe() = 5;
    /**
     * Opens |packageName|'s launcher activity on the screen. Returns Android's start result (0 to
     * 3 when it was started or brought forward), or a negative code.
     */
    int launch(String packageName) = 6;
    void destroy() = 16777114;
}
