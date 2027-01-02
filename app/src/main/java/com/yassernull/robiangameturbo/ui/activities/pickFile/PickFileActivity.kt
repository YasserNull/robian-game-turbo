// Lets the user choose a file from where there is no activity, such as the in-game menu
package com.yassernull.robiangameturbo.ui.activities.pickFile

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/** Nothing of it is seen: it opens the phone's file picker and goes. A patched game has the same in tools/apk_patch. */
class PickFileActivity : ComponentActivity() {
    private var asked: Request? = null
    private val picker = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        result.data?.data?.takeIf { result.resultCode == RESULT_OK }?.let { asked?.done?.invoke(it) }
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        asked = request
        // Made again as the screen turned under the picker, whose answer still comes.
        if (savedInstanceState != null) return
        val asked = asked ?: return finish()
        try {
            picker.launch(asked.picker)
        } catch (_: ActivityNotFoundException) {
            asked.done(null)
            finish()
        }
    }

    override fun onDestroy() {
        // One left open is cleared away by the next, whose request is there already.
        if (isFinishing && request === asked) request = null
        super.onDestroy()
    }

    private class Request(val picker: Intent, val done: (Uri?) -> Unit)

    companion object {
        // Not in the intent: a function cannot be. If Android ends the process meanwhile, nothing is left to call either.
        private var request: Request? = null

        /** Opens [picker]. [done] gets the file, or null when the phone has no picker; it is not called if none is chosen. */
        internal fun pick(context: Context, picker: Intent, done: (Uri?) -> Unit) {
            request = Request(picker, done)
            context.startActivity(Intent(context, PickFileActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        }
    }
}
