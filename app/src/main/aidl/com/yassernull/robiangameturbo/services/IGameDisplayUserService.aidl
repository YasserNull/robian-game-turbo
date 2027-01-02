package com.yassernull.robiangameturbo.services;

import android.os.Bundle;
import android.os.ParcelFileDescriptor;
import android.view.Surface;

/** What the app needs from Shizuku's process (shell or root). Numbers 1 to 8 were used before. */
interface IGameDisplayUserService {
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
