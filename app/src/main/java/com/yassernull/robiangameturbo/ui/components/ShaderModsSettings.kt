// The Shaders section: a game's mods, each one's own settings, and what saves and exports the game's shaders.
// Shared by the game settings and the in-game menu
package com.yassernull.robiangameturbo.ui.components

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.Formatter
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.FileUpload
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.shaders.CapturedFile
import com.yassernull.robiangameturbo.core.shaders.ShaderControl
import com.yassernull.robiangameturbo.core.shaders.ShaderJobs
import com.yassernull.robiangameturbo.core.shaders.ShaderMod
import com.yassernull.robiangameturbo.core.shaders.ShaderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the section asks of the screen it is on. */
internal interface ShaderModsHost {
    /** The game's package, null when none is chosen. */
    val game: String?
    val values: Map<String, String>

    /** Saves the settings (null removes one). A running game follows them unless they are read [atStart]. */
    fun save(changes: Map<String, String?>, atStart: Boolean)

    /** Opens a file picker; [done] gets the file, or null when the phone has none. */
    fun pickFile(picker: Intent, done: (Uri?) -> Unit)

    /** A dialog with a button that closes it beside [confirm]. */
    fun ask(title: String, confirm: Int, onConfirm: () -> Unit, content: @Composable () -> Unit)

    /** Opens the page of a mod's author in the browser. */
    fun openPage(page: Uri)
}

@Composable
internal fun shaderModsSettings(host: ShaderModsHost) {
    val context = LocalContext.current
    val game = host.game
    var mods by remember(game) { mutableStateOf<List<ShaderMod>?>(null) }
    var open by remember(game) { mutableStateOf<String?>(null) }
    LaunchedEffect(game, ShaderJobs.version) {
        mods = game?.let { withContext(Dispatchers.IO) { ShaderJobs.folder(context, it).list() } }.orEmpty()
    }

    // In the place of the list, as the filters of a profile are.
    mods?.firstOrNull { it.id == open }?.let {
        modSettings(host, it) { open = null }
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val ready = game != null && !ShaderJobs.working
        Button(
            onClick = { game?.let { host.pickFile(ShaderJobs.importPicker) { zip -> ShaderJobs.import(context, it, zip) } } },
            enabled = ready,
            contentPadding = NARROW,
            modifier = Modifier.weight(1f),
        ) { iconLabel(Icons.Default.FileDownload, R.string.shader_import) }
        OutlinedButton(
            onClick = { game?.let { host.pickFile(ShaderJobs.exportPicker(it)) { zip -> ShaderJobs.export(context, it, zip) } } },
            enabled = ready,
            contentPadding = NARROW,
            modifier = Modifier.weight(1f),
        ) { iconLabel(Icons.Default.FileUpload, R.string.shader_export) }
    }
    jobState(game)
    val enabled = ShaderSettings.enabled(host.values)
    mods?.forEach { mod ->
        key(mod.id) {
            modItem(
                mod = mod,
                on = mod.id in enabled,
                onTurn = { host.save(ShaderSettings.turn(host.values, mod.id, it), true) },
                onDetails = { askDetails(context, host, mod) },
                onDelete = { askDelete(context, host, mod) },
                onConfig = { open = mod.id },
            )
        }
    }
    if (mods?.isEmpty() == true) settingNote(stringResource(R.string.shader_none), Modifier.padding(vertical = 8.dp))
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    captureSettings(host)
}

// The names fit side by side in the narrow menu too.
private val NARROW = PaddingValues(horizontal = 10.dp, vertical = 8.dp)

@Composable
private fun iconLabel(icon: ImageVector, label: Int) {
    Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
    Text(stringResource(label), Modifier.padding(start = 6.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** The job at work, or how the last one of [game] ended. */
@Composable
private fun jobState(game: String?) {
    val message = ShaderJobs.message?.takeIf { it.game == game }
    when {
        ShaderJobs.working -> Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            settingNote(stringResource(R.string.shader_working))
            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 4.dp))
        }

        message != null -> Text(
            message.show(LocalContext.current),
            style = MaterialTheme.typography.bodyMedium,
            color = if (message.failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(vertical = 8.dp),
        )
    }
}

/** A text of a mod, cut off with dots. It reads in the direction of its own language, or the dots of an English one would stand in the middle of an Arabic menu's line. */
@Composable
private fun authorText(text: String, style: TextStyle, color: Color, modifier: Modifier = Modifier, lines: Int = 1) = Text(
    text,
    modifier = modifier.fillMaxWidth(),
    color = color,
    style = style.copy(textDirection = TextDirection.Content),
    textAlign = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextAlign.Right else TextAlign.Left,
    maxLines = lines,
    overflow = TextOverflow.Ellipsis,
)

/** A mod in the list, like a module in a root manager. Held down, it shows everything about itself. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun modItem(mod: ShaderMod, on: Boolean, onTurn: (Boolean) -> Unit, onDetails: () -> Unit, onDelete: () -> Unit, onConfig: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    var turned by remember(on) { mutableStateOf(on) }
    Surface(Modifier.fillMaxWidth().padding(vertical = 4.dp), shape = RoundedCornerShape(16.dp), color = colors.onSurface.copy(alpha = .06f), contentColor = colors.onSurface) {
        Column(
            Modifier.combinedClickable(onLongClickLabel = stringResource(R.string.shader_details), onLongClick = onDetails, onClick = {})
                .padding(start = 14.dp, end = 14.dp, top = 10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    authorText(mod.name, MaterialTheme.typography.titleMedium, colors.onSurface)
                    authorText(mod.author, MaterialTheme.typography.bodySmall, colors.primary)
                    // Short, so that every item keeps the same size; the details have it whole.
                    if (mod.description.isNotEmpty()) authorText(mod.description.replace('\n', ' '), MaterialTheme.typography.bodySmall, colors.onSurfaceVariant, Modifier.padding(top = 4.dp), lines = 2)
                }
                Spacer(Modifier.width(12.dp))
                Switch(
                    checked = turned,
                    onCheckedChange = {
                        turned = it
                        onTurn(it)
                    },
                    modifier = Modifier.semantics { contentDescription = mod.name },
                )
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = onDelete, enabled = !ShaderJobs.working) { iconLabel(Icons.Default.Delete, R.string.shader_delete) }
                TextButton(onClick = onConfig, enabled = mod.controls.isNotEmpty()) { iconLabel(Icons.Default.Tune, R.string.shader_config) }
            }
        }
    }
}

private fun askDelete(context: Context, host: ShaderModsHost, mod: ShaderMod) = host.ask(mod.name, R.string.shader_delete, {
    host.game?.let { game ->
        host.save(ShaderSettings.remove(host.values, mod.id), mod.id in ShaderSettings.enabled(host.values))
        ShaderJobs.remove(context, game, mod.id)
    }
}) { Text(stringResource(R.string.shader_delete_question, mod.name)) }

private fun askDetails(context: Context, host: ShaderModsHost, mod: ShaderMod) {
    // Only GitHub and GitLab pages come this far: ShaderMod refuses any other.
    val page = mod.source?.let(Uri::parse)
    host.ask(mod.name, if (page != null) R.string.shader_open_source else R.string.action_ok, { page?.let(host::openPage) }) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (mod.description.isNotEmpty()) Text(mod.description, Modifier.padding(bottom = 8.dp))
            listOf(
                R.string.shader_version to mod.version,
                R.string.shader_author to mod.author,
                R.string.shader_game to mod.packageName,
                R.string.shader_license to mod.license,
                R.string.shader_source to mod.source.orEmpty(),
            ).filter { it.second.isNotEmpty() }.forEach { (label, value) ->
                Text(stringResource(R.string.label_value, stringResource(label), value), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** Saves the game's shaders while it loads them: the authors of mods start from these. */
@Composable
private fun captureSettings(host: ShaderModsHost) {
    val context = LocalContext.current
    val game = host.game
    var files by remember(game) { mutableStateOf<List<CapturedFile>?>(null) }
    LaunchedEffect(game, ShaderJobs.version) {
        files = game?.let { withContext(Dispatchers.IO) { runCatching { ShaderJobs.capture(context, it).files() }.getOrDefault(emptyList()) } }
    }
    switchRow(
        stringResource(R.string.shader_capture),
        checked = host.values[ShaderSettings.CAPTURE_KEY] == "true",
        enabled = game != null,
        note = stringResource(R.string.shader_capture_note),
    ) { host.save(mapOf(ShaderSettings.CAPTURE_KEY to if (it) "true" else null), true) }
    val saved = files ?: return
    if (saved.isEmpty()) {
        settingNote(stringResource(R.string.shader_captured_none), Modifier.padding(top = 4.dp))
        return
    }
    val count = stringResource(R.string.shader_captured, saved.size, Formatter.formatShortFileSize(context, saved.sumOf { it.bytes }))
    val clear = stringResource(R.string.shader_clear)
    Text(count, Modifier.padding(vertical = 4.dp), style = MaterialTheme.typography.bodyMedium)
    OutlinedButton(
        onClick = { host.ask(clear, R.string.shader_delete, { game?.let { ShaderJobs.clear(context, it) } }) { Text(count) } },
        enabled = !ShaderJobs.working,
        modifier = Modifier.fillMaxWidth(),
    ) { Text(clear) }
}

/** The page the author of [mod] made in its config.json. */
@Composable
private fun modSettings(host: ShaderModsHost, mod: ShaderMod, onBack: () -> Unit) {
    fun change(changes: Map<String, String>) {
        val atStart = ShaderControl.values(mod.controls).any { it.id in changes && it.target.atStart && changes[it.id] != ShaderSettings.value(host.values, mod, it) }
        host.save(ShaderSettings.change(host.values, mod, changes), atStart)
    }
    // The list may have been scrolled down to this mod: its page starts at the top.
    val top = remember { BringIntoViewRequester() }
    LaunchedEffect(mod.id) { top.bringIntoView() }
    Row(Modifier.bringIntoViewRequester(top), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back)) }
        Column(Modifier.padding(start = 4.dp)) {
            Text(stringResource(R.string.shader_settings), style = MaterialTheme.typography.titleMedium)
            Text(mod.name, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    mod.controls.forEach { control ->
        when (control) {
            is ShaderControl.Heading -> Text(
                control.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
            )

            is ShaderControl.Button -> {
                OutlinedButton(onClick = { change(control.set) }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) { Text(control.title) }
                if (control.note.isNotEmpty()) settingNote(control.note)
            }

            is ShaderControl.Value -> valueRow(host, mod, control) { change(mapOf(control.id to it)) }
        }
    }
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = { change(ShaderControl.values(mod.controls).associate { it.id to it.default }) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_reset)) }
}

@Composable
private fun valueRow(host: ShaderModsHost, mod: ShaderMod, control: ShaderControl.Value, onChange: (String) -> Unit) {
    val value = ShaderSettings.value(host.values, mod, control)
    val note = listOfNotNull(control.note.takeIf { it.isNotEmpty() }, if (control.target.atStart) stringResource(R.string.shader_at_start) else null).joinToString("\n")
    when (control) {
        is ShaderControl.Toggle -> switchRow(control.title, value == "true", note = note) { onChange(it.toString()) }

        is ShaderControl.Slider -> {
            var position by remember(value) { mutableFloatStateOf(value.toFloat()) }
            Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Row {
                    Text(control.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                }
                Slider(
                    value = position,
                    onValueChange = {
                        position = it
                        val next = control.at(it.toDouble())
                        if (next != value) onChange(next)
                    },
                    valueRange = control.min.toFloat()..control.max.toFloat(),
                    modifier = Modifier.semantics { contentDescription = control.title },
                )
                if (note.isNotEmpty()) settingNote(note)
            }
        }

        is ShaderControl.Dropdown -> {
            configDropdownRow(control.title, value, control.options.map { it.id }, labels = control.options.map { it.title }, onSelect = onChange)
            if (note.isNotEmpty()) settingNote(note)
        }

        is ShaderControl.Color -> {
            val argb = value.toInt(16) or (0xff shl 24)
            Row(
                Modifier.fillMaxWidth().clickable { askColor(host, control.title, argb, onChange) }.padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(control.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Box(Modifier.size(28.dp).clip(CircleShape).background(Color(argb)).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
            }
            if (note.isNotEmpty()) settingNote(note)
        }
    }
}

private fun askColor(host: ShaderModsHost, title: String, color: Int, onChange: (String) -> Unit) {
    val chosen = mutableIntStateOf(color)
    host.ask(title, R.string.action_ok, { onChange("%06x".format(java.util.Locale.ROOT, chosen.intValue and 0xffffff)) }) {
        colorPicker(chosen.intValue, darkest = 0f) { chosen.intValue = it }
    }
}
