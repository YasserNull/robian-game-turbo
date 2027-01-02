// Lets the user choose the floating icon's picture from their files
package com.yassernull.robiangameturbo.ui.activities.iconPicker

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.os.ResultReceiver
import android.widget.Toast
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.ui.menu.MenuIcon

/**
 * No screen of its own: it opens Android's file picker for a picture, keeps it in the app's files
 * (MenuIcon) and closes, telling the icon that asked through the ResultReceiver it was given: the
 * app's own icon, or a patched game's, from its process.
 */
class IconPickerActivity : Activity() {
    private val done: ResultReceiver? by lazy {
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(EXTRA_DONE, ResultReceiver::class.java) else @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DONE)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return
        val pick = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")
        runCatching {
            @Suppress("DEPRECATION")
            startActivityForResult(pick, PICK)
        }.onFailure { finishWith(false) }
    }

    @Deprecated("Activity's own result, with no AndroidX here")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != PICK) return
        val uri = data?.data
        if (resultCode != RESULT_OK || uri == null) {
            finishWith(false)
            return
        }
        // A large picture takes a moment to read.
        Thread {
            val kept = MenuIcon.decode(contentResolver, uri)?.let { MenuIcon.keep(applicationContext, it) } == true
            runOnUiThread {
                if (!kept) Toast.makeText(this, R.string.menu_icon_unreadable, Toast.LENGTH_LONG).show()
                finishWith(kept)
            }
        }.start()
    }

    private fun finishWith(kept: Boolean) {
        runCatching { done?.send(if (kept) RESULT_OK else RESULT_CANCELED, null) }
        finish()
    }

    companion object {
        private const val PICK = 1
        private const val EXTRA_DONE = "done"

        /** Opens it in the app installed as [app]; [done] hears RESULT_OK once a picture was kept. */
        fun intent(app: String, done: ResultReceiver): Intent = Intent().setClassName(app, IconPickerActivity::class.java.name)
            .putExtra(EXTRA_DONE, plain(done))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)

        // A subclass would be named in the parcel, and the other process might not know its class.
        private fun plain(receiver: ResultReceiver): ResultReceiver {
            val parcel = Parcel.obtain()
            return try {
                receiver.writeToParcel(parcel, 0)
                parcel.setDataPosition(0)
                ResultReceiver.CREATOR.createFromParcel(parcel)
            } finally {
                parcel.recycle()
            }
        }
    }
}
