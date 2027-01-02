// The game being patched and saved beside its file. It goes on when its screen is left
package com.yassernull.robiangameturbo.core.patch

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yassernull.robiangameturbo.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private const val TAG = "PatchJob"
private const val SPARE_BYTES = 128L shl 20

internal sealed interface PatchState {
    data object Idle : PatchState

    /** [progress] from 0 to 1, or null while it is not known. */
    data class Working(val name: String, val title: Int, val progress: Float? = null) : PatchState
}

internal object PatchJob {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    var state by mutableStateOf<PatchState>(PatchState.Idle)
        private set

    // Not the cache: Android may empty that to make room for the very game being installed.
    private fun folder(context: Context) = File(context.noBackupFilesDir, "apk_patch")

    /** Patches [source] and saves the copy in [target]; how it ended goes in [PatchHistory]. */
    fun start(context: Context, source: Uri, sign: Boolean, replaceEngine: Boolean, target: PatchTarget) {
        val app = context.applicationContext
        val before = job
        job = scope.launch {
            val own = coroutineContext.job
            before?.cancel()
            before?.join()
            var name = ""
            var packageName: String? = null
            var output: PatchOutputFile? = null
            state = PatchState.Working(name, PatchStep.COPYING.title)
            try {
                val (label, path) = withContext(Dispatchers.IO) {
                    val alive = { ensureActive() }
                    fun show(title: Int, progress: Float? = null) = post(own, PatchState.Working(name, title, progress))
                    val work = folder(app)
                    work.deleteRecursively()
                    if (!work.mkdirs()) throw PatchException(R.string.patch_error_folder)
                    val (shown, size) = describe(app, source)
                    name = shown
                    checkSpace(work, size)
                    val copy = File(work, "game")
                    show(PatchStep.COPYING.title)
                    val input = app.contentResolver.openInputStream(source) ?: throw PatchException(R.string.patch_error_open)
                    input.use { from ->
                        copy.outputStream().use { to ->
                            from.copyWhile(to, alive) { if (size > 0) show(PatchStep.COPYING.title, (it.toFloat() / size).coerceAtMost(1f)) }
                        }
                    }
                    // A split game is copied out of its archive as well.
                    checkSpace(work, copy.length(), if (GameArchive.apks(copy).isEmpty()) 1 else 3)
                    fun asset(path: String) = app.assets.open("patch/$path").use { it.readBytes() }
                    val parts = PatchParts({ asset("classes.dex") }, { asset("$it/librobian_embed.so") }, File(app.applicationInfo.sourceDir), app.packageName)
                    val game = GamePatcher(parts, work, alive) { show(it.title) }.patch(copy, if (sign) ApkKey.of(File(app.filesDir, "patched_games.key")) else null, replaceEngine)
                    packageName = game.packageName
                    show(PatchStep.SAVING.title)
                    val file = PatchOutput.create(app, target, outputName(name)).also { output = it }
                    file.open(app).use { game.save(it, alive) }
                    val saved = file.finish(app)
                    output = null
                    gameLabel(app, game.sets.first().base.file) to saved
                }
                PatchHistory.add(app, PatchRecord(ok = true, name = label ?: name, packageName = packageName, at = System.currentTimeMillis(), path = path))
            } catch (error: CancellationException) {
                end(app, output)
                PatchHistory.add(app, PatchRecord(ok = false, name = name.ifEmpty { source.lastPathSegment.orEmpty() }, packageName = packageName, at = System.currentTimeMillis(), reason = app.getString(R.string.patch_cancelled)))
                state = PatchState.Idle
                throw error
            } catch (error: Throwable) {
                Log.e(TAG, "The game cannot be patched", error)
                end(app, output)
                PatchHistory.add(app, PatchRecord(ok = false, name = name.ifEmpty { source.lastPathSegment.orEmpty() }, packageName = packageName, at = System.currentTimeMillis(), reason = message(app, error)))
            }
            withContext(Dispatchers.IO) { folder(app).deleteRecursively() }
            state = PatchState.Idle
        }
    }

    // A copy that was not finished goes, with the work folder.
    private suspend fun end(app: Context, output: PatchOutputFile?) = withContext(NonCancellable + Dispatchers.IO) {
        output?.delete(app)
        folder(app).deleteRecursively()
    }

    /** The name the game shows on the phone, read from its base APK; null if it cannot be read. */
    private fun gameLabel(context: Context, apk: File): String? = runCatching {
        val manager = context.packageManager
        val info = manager.getPackageArchiveInfo(apk.path, 0)?.applicationInfo ?: return null
        info.sourceDir = apk.path
        info.publicSourceDir = apk.path
        info.loadLabel(manager).toString().ifBlank { null }
    }.getOrNull()

    /** Stops what is being done, and deletes its files. */
    fun reset(context: Context) {
        val app = context.applicationContext
        val before = job
        before?.cancel()
        job = scope.launch {
            before?.join()
            withContext(Dispatchers.IO) { folder(app).deleteRecursively() }
            state = PatchState.Idle
        }
    }

    fun message(context: Context, error: Throwable): String = if (error is PatchException) {
        context.getString(error.reason, *error.details)
    } else {
        context.getString(R.string.patch_error_other, error.message ?: error.javaClass.simpleName)
    }

    // Steps of a job that was stopped come too late to be shown.
    private fun post(from: Job, working: PatchState.Working) {
        scope.launch { if (from.isActive && state is PatchState.Working) state = working }
    }

    private fun checkSpace(folder: File, size: Long, copies: Int = 2) {
        val needed = size * copies + SPARE_BYTES
        val free = folder.usableSpace
        if (size > 0 && free < needed) throw PatchException(R.string.patch_error_space, needed shr 20, free shr 20)
    }

    /** The file's name, and its size or 0. */
    private fun describe(context: Context, source: Uri): Pair<String, Long> {
        context.contentResolver.query(source, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { row ->
            if (row.moveToFirst()) return (row.getString(0) ?: "game.apk") to (if (row.isNull(1)) 0L else row.getLong(1))
        }
        return (source.lastPathSegment?.substringAfterLast('/') ?: "game.apk") to 0L
    }
}
