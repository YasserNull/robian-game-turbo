// What FloatingControls needs from the app or the patched game that shows it
package com.yassernull.robiangameturbo.services.overlay

import android.content.Context
import android.os.IBinder
import com.yassernull.robiangameturbo.core.files.GameFiles

/** Where the controls are shown, and for which game. */
internal interface FloatingControlsOwner {
    val windowType: Int

    /** The window the controls belong to, null for windows over all apps. */
    val windowToken: IBinder?

    /** The game's package, which its settings are saved under. */
    val game: String?
    val virtualMode: Boolean

    /** The engine is in the game's own APK. */
    val patched: Boolean
    fun translated(context: Context): Context
    fun sessionLog(): String

    /** The game's switches and logs (a patched or module game), null in the virtual environment. */
    fun gameFiles(): GameFiles?

    /** The icon could not be shown. */
    fun failed()

    /** The app's package, where the menu runs outside it (a patched game): its settings for all games are there. */
    val app: String? get() = null

    /** The app's recording, where it runs in another process (a patched game); null in the app's own. */
    val recording: RecordingLink? get() = null
}
