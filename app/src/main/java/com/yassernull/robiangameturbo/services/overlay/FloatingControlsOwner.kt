// What FloatingControls needs from the app or the patched game that shows it
package com.yassernull.robiangameturbo.services.overlay

import android.content.Context
import android.content.Intent
import android.net.Uri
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

    /** Opens a file picker over the game; [done] gets the file, or null when the phone has none. */
    fun pickFile(picker: Intent, done: (Uri?) -> Unit)

    /** The icon could not be shown. */
    fun failed()
}
