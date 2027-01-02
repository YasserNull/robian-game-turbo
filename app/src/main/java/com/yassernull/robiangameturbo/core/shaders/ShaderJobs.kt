// What is being done with the shader files of games. It goes on when the menu closes, as it does while a file is chosen
package com.yassernull.robiangameturbo.core.shaders

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.DocumentsContract
import android.util.Log
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.managers.RootModule
import com.yassernull.robiangameturbo.core.managers.RootShell
import com.yassernull.robiangameturbo.core.preferences.appConfigFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

private const val TAG = "ShaderJobs"

/** How the last job for [game] ended: a text with its [details]. */
internal class ShaderMessage(val game: String, val text: Int, val failed: Boolean, vararg val details: Any) {
    fun show(context: Context): String = context.getString(text, *details)
}

/** Used on the main thread; the files are read and written on another. */
internal object ShaderJobs {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Goes up when files of a game changed. */
    var version by mutableIntStateOf(0)
        private set
    var working by mutableStateOf(false)
        private set
    var message by mutableStateOf<ShaderMessage?>(null)
        private set

    fun folder(context: Context, game: String) = ShaderFolder(appConfigFile(context.applicationContext, game), game)

    /** The captured shaders of a game, in the virtual environment and, where the module runs games, in the game's own files. */
    fun capture(context: Context, game: String): ShaderCapture {
        val app = context.applicationContext
        val own = RootCaptured(game, Process.myUid() / 100000, app.cacheDir).takeIf { RootModule.isInstalled(app) }
        return ShaderCapture(game, listOfNotNull(LocalCaptured(folder(app, game).captured), own))
    }

    /** The shaders logs of a game that has any, in the places capture() looks. Calls may block: not on the main thread. */
    fun logs(context: Context, game: String): List<String> {
        val app = context.applicationContext
        require(game.matches(Regex("[A-Za-z0-9_.]+"))) { "Not a package name: $game" }
        val local = folder(app, game).log.takeIf(File::isFile)?.readText()
        val own = if (RootModule.isInstalled(app)) RootShell.run("cat '/data/user/${Process.myUid() / 100000}/$game/files/robian/shaders.log'")?.takeIf { it.isSuccess }?.out?.joinToString("\n") else null
        return listOfNotNull(local, own).filter { it.isNotBlank() }
    }

    val importPicker: Intent
        // Any type: file managers name zips in several ways, and the reader refuses what is not one.
        get() = Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")

    fun exportPicker(game: String): Intent = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip").putExtra(Intent.EXTRA_TITLE, "$game-shaders.zip")

    /** Adds the mod in [zip], or says why it cannot be. */
    fun import(context: Context, game: String, zip: Uri?) = run(context, game, zip, Intent.FLAG_GRANT_READ_URI_PERMISSION) { app, file ->
        val mods = folder(app, game)
        val before = mods.list().map { it.id }
        val mod = (app.contentResolver.openInputStream(file) ?: throw IOException("$file cannot be opened")).use { mods.add(it, ::decodeShaderPicture) }
        ShaderMessage(game, if (mod.id in before) R.string.shader_updated else R.string.shader_added, false, mod.name)
    }

    /** Writes the captured shaders to [zip]. */
    fun export(context: Context, game: String, zip: Uri?) = run(context, game, zip, Intent.FLAG_GRANT_WRITE_URI_PERMISSION) { app, file ->
        try {
            val count = (app.contentResolver.openOutputStream(file, "wt") ?: throw IOException("$file cannot be opened")).use(capture(app, game)::export)
            ShaderMessage(game, R.string.shader_exported, false, count)
        } catch (e: Exception) {
            // Half a zip, or an empty one, looks like a good file.
            runCatching { DocumentsContract.deleteDocument(app.contentResolver, file) }
            throw e
        }
    }

    fun remove(context: Context, game: String, id: String) = start(context, game) { app ->
        folder(app, game).remove(id)
        null
    }

    fun clear(context: Context, game: String) = start(context, game) { app ->
        capture(app, game).clear()
        null
    }

    private fun run(context: Context, game: String, file: Uri?, access: Int, work: (Context, Uri) -> ShaderMessage?) {
        if (file == null) return end(context, ShaderMessage(game, R.string.shader_no_picker, true))
        // The right to the file ends with the activity that asked for it, which is about to close.
        val resolver = context.applicationContext.contentResolver
        val kept = runCatching { resolver.takePersistableUriPermission(file, access) }.isSuccess
        start(context, game) { app ->
            try {
                work(app, file)
            } finally {
                if (kept) runCatching { resolver.releasePersistableUriPermission(file, access) }
            }
        }
    }

    private fun start(context: Context, game: String, work: (Context) -> ShaderMessage?) {
        val app = context.applicationContext
        scope.launch {
            working = true
            message = null
            val result = withContext(jobs) {
                try {
                    work(app)
                } catch (e: ShaderException) {
                    Log.w(TAG, "Refused for $game", e)
                    ShaderMessage(game, e.reason, true, *e.details)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed for $game", e)
                    ShaderMessage(game, R.string.shader_error, true, e.message ?: e.javaClass.simpleName)
                }
            }
            working = false
            version++
            result?.let { end(context, it) }
        }
    }

    // Shown over the game as well: the menu is closed then. [context] has the menu's language.
    private fun end(context: Context, result: ShaderMessage) {
        message = result
        Toast.makeText(context.applicationContext, result.show(context), Toast.LENGTH_LONG).show()
    }

    // One at a time: two could change the same files.
    private val jobs = Dispatchers.IO.limitedParallelism(1)
}
