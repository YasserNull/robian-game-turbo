// What FloatingControls needs from the app or the patched game that shows it
package com.yassernull.robiangameturbo.services.overlay

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.IBinder
import android.view.View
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

    /**
     * The game runs untouched on a separate screen (Shizuku) and the engine in the app, on its finished
     * picture: what needs code inside the game has no effect.
     */
    val displayMode: Boolean get() = false

    /**
     * Frame generation is shown over the game, which runs untouched on the phone's screen: as
     * [displayMode], and touches go to the game directly, never through the app.
     */
    val overGame: Boolean get() = false
    fun translated(context: Context): Context
    fun sessionLog(): String

    /** The game's switches and logs (a patched or module game), null in the virtual environment. */
    fun gameFiles(): GameFiles?

    /** Opens a file picker over the game; [done] gets the file, or null when the phone has none. */
    fun pickFile(picker: Intent, done: (Uri?) -> Unit)

    /** The icon could not be shown. */
    fun failed()

    /** The app's package, where the menu runs outside it (a patched game): its settings for all games are there. */
    val app: String? get() = null

    /** The app's recording, where it runs in another process (a patched game); null in the app's own. */
    val recording: RecordingLink? get() = null

    /** One of the controls' windows (the icon, the menu, the counter) was just shown, [root] its view. */
    fun windowShown(root: View) {}
}
