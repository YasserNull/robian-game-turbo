// The in-game menu inside a patched game: loaded from the game's APK by tools/apk_patch
package com.yassernull.robiangameturbo.core.embed

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import android.webkit.ValueCallback
import android.widget.Toast
import androidx.annotation.Keep
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.files.LocalGameFiles
import com.yassernull.robiangameturbo.services.overlay.FloatingControls
import com.yassernull.robiangameturbo.services.overlay.FloatingControlsOwner
import com.yassernull.robiangameturbo.services.overlay.RecordingLink
import java.io.File

private const val TAG = "EmbeddedMenu"
private const val REFRESH_MS = 500L

/**
 * The app's own floating controls, in a process of the game that draws nothing else.
 * robian.embed.MenuService calls this by name, on the main thread. [archive] is the app's APK.
 */
@Keep
class EmbeddedMenu(private val host: Context, archive: String) {
    private val context = ArchiveContext.open(host, archive)
    private val handler = Handler(Looper.getMainLooper())
    private var controls: FloatingControls? = null
    private var shownOn: IBinder? = null

    // The app this archive is of: where it is installed, the icon controls its recordings, and the
    // menu's settings for all games are its own.
    private val app: String? = runCatching { host.packageManager.getPackageArchiveInfo(archive, 0)?.packageName }.getOrNull()
    private val recording: RecordingLink? = app?.let { RemoteRecording(host, it) }

    private val refresher = object : Runnable {
        override fun run() {
            val shown = controls ?: return
            shown.refresh(SystemClock.elapsedRealtime())
            if (controls != null) handler.postDelayed(this, REFRESH_MS)
        }
    }

    /**
     * Shows the icon over all apps where the user allows it. Otherwise it is a window of the
     * game's activity, whose window [activity] is, and waits while that is null.
     */
    @Keep
    fun show(activity: IBinder?) {
        val overlay = Settings.canDrawOverlays(host)
        if (!overlay) askForOverlay()
        val token = if (overlay) null else activity ?: return
        if (controls != null && shownOn == token) return
        hide()
        shownOn = token
        followScreen()
        controls = FloatingControls(context, Owner(token))
        handler.post(refresher)
    }

    @Keep
    fun hide() {
        handler.removeCallbacks(refresher)
        controls?.close()
        controls = null
        shownOn = null
    }

    @Keep
    fun screenTurned() {
        followScreen()
        controls?.screenTurned()
    }

    // Android updates the game's resources when the screen turns, not those of an archive.
    @Suppress("DEPRECATION")
    private fun followScreen() = context.resources.updateConfiguration(host.resources.configuration, host.resources.displayMetrics)

    // Once: a refusal stands, and the menu then stays a window of the game.
    private fun askForOverlay() {
        val prefs = context.getSharedPreferences("embedded_menu", Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked_overlay", false)) return
        prefs.edit().putBoolean("asked_overlay", true).apply()
        val page = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${host.packageName}"))
        runCatching { host.startActivity(page.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onSuccess { Toast.makeText(context, R.string.menu_allow_overlay, Toast.LENGTH_LONG).show() }
            .onFailure { Log.w(TAG, "The permission page cannot be opened", it) }
    }

    private inner class Owner(override val windowToken: IBinder?) : FloatingControlsOwner {
        @Suppress("DEPRECATION")
        override val windowType = when {
            windowToken != null -> WindowManager.LayoutParams.TYPE_APPLICATION_SUB_PANEL
            Build.VERSION.SDK_INT >= 26 -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> WindowManager.LayoutParams.TYPE_PHONE
        }
        override val game: String = host.packageName
        override val virtualMode = false
        override val patched = true
        override val recording = this@EmbeddedMenu.recording
        override val app = this@EmbeddedMenu.app

        // In the phone's language already: the game has no setting for another one.
        override fun translated(context: Context) = context
        override fun sessionLog() = ""

        // The game's files/robian: the archive context keeps its own files there already.
        override fun gameFiles() = LocalGameFiles(context.filesDir.let { if (it.name == "robian") it else File(it, "robian") })

        // An activity of the game's own APK (tools/apk_patch): those of the app are not installed with it.
        override fun pickFile(picker: Intent, done: (Uri?) -> Unit) {
            val activity = Class.forName("robian.embed.PickFileActivity", true, host.classLoader)
            activity.getMethod("pick", Context::class.java, Intent::class.java, ValueCallback::class.java).invoke(null, host, picker, ValueCallback<Uri?> { done(it) })
        }

        // The window of the activity went away; the next one brings the icon back.
        override fun failed() = hide()
    }
}
