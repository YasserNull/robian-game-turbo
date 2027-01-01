package com.yassernull.robiangameturbo.services;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.view.KeyEvent;
import android.view.MotionEvent;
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
    /** A touch on the app's view, already in the screen's pixels; it is given to the screen's windows. */
    oneway void injectMotion(in MotionEvent event) = 7;
    /** A key or gamepad button the app received while the game had no focus on the phone's screen. */
    oneway void injectKey(in KeyEvent event) = 8;

    // Over the game: the game stays on the phone's screen, and the app shows its frames over it.

    /**
     * A screen that copies the phone's screen into |reader|, made as shell: Android asks nothing.
     * |refreshRate| 0 keeps the phone's own rate. Returns its display id, or a negative code.
     */
    int mirrorPhone(in Surface reader, int width, int height, int dpi, float refreshRate) = 9;
    /** null stops the copy drawing; the copy stays. */
    void setMirrorSurface(in Surface reader) = 10;
    void resizeMirror(int width, int height, int dpi) = 11;
    /**
     * A layer over the phone's screen, |width| x |height|, just above the layer |anchor| holds under
     * "anchor" (a SurfaceControl of one of the app's windows), marked trusted so touches pass to
     * the game, and left out of screen copies. Returns the surface the app draws into, or null.
     */
    Surface showOver(in Bundle anchor, int width, int height) = 12;
    void setOverShown(boolean shown) = 13;
    /** The copy and the layer go. */
    void releaseOver() = 14;
    /** The package of the app in front on the phone's screen, or null. */
    String frontPackage() = 15;
    /** What mirrorPhone and showOver managed, for the app's log. */
    String describeOver() = 17;
    /**
     * The layer |window| holds under "anchor" (a SurfaceControl of one of the app's windows, such as
     * its floating menu) left out of screen copies, so the copy shows no late picture of it.
     * Returns what happened, for the app's log.
     */
    String leaveOutOfCopies(in Bundle window) = 19;

    // The screen recorder: the phone's screen copied as shell, with no screen sharing.

    /**
     * A copy of the phone's screen drawn into |encoder|, the recorder's encoder. |refreshRate| 0
     * keeps a virtual display's own rate. Returns its display id, or a negative code.
     */
    int mirrorForRecording(in Surface encoder, int width, int height, int dpi, float refreshRate) = 20;
    /** The recording's copy goes. */
    void releaseRecordingMirror() = 21;
    /** What the recording's copy managed, for the app's log. */
    String describeRecording() = 22;
    /**
     * What the phone plays, but the apps |leftOut| (uids), as 16-bit PCM at |sampleRate| Hz with
     * |channels| channels, read from the pipe returned; the phone keeps playing it. null where it
     * cannot be captured.
     */
    ParcelFileDescriptor recordSound(in int[] leftOut, int sampleRate, int channels) = 23;
    /** The app |uid|'s sound is left out from now, in the same pipe. */
    void leaveOutOfSound(int uid) = 24;
    /** The sound's capture and its pipe end. */
    void stopSound() = 25;

    void destroy() = 16777114;
}
