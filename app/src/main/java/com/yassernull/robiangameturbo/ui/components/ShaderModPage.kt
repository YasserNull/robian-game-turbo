// The settings page of a shader mod: the rows its author wrote in config.json (core/shaders/ShaderControl.kt)
package com.yassernull.robiangameturbo.ui.components

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.shaders.ShaderControl
import com.yassernull.robiangameturbo.core.shaders.ShaderJobs
import com.yassernull.robiangameturbo.core.shaders.ShaderMod
import com.yassernull.robiangameturbo.core.shaders.ShaderRow
import com.yassernull.robiangameturbo.core.shaders.ShaderSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/** The page the author of [mod] made in its config.json. */
@Composable
internal fun shaderModPage(host: ShaderModsHost, mod: ShaderMod, onBack: () -> Unit) {
    fun change(changes: Map<String, String>) {
        val atStart = mod.values.any { it.id in changes && it.atStart && changes[it.id] != ShaderSettings.value(host.values, mod, it) }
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
    rows(host, mod, mod.rows, ::change)
    Spacer(Modifier.height(8.dp))
    OutlinedButton(onClick = { change(mod.values.associate { it.id to it.default }) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.action_reset)) }
}

@Composable
private fun rows(host: ShaderModsHost, mod: ShaderMod, rows: List<ShaderRow>, change: (Map<String, String>) -> Unit) = rows.forEachIndexed { index, row ->
    // By its place: a row that hides must not give its state to the one below it.
    key(index) { if (row.shown { ShaderSettings.value(host.values, mod, it) }) controlRow(host, mod, row.control, change) }
}

@Composable
private fun controlRow(host: ShaderModsHost, mod: ShaderMod, control: ShaderControl, change: (Map<String, String>) -> Unit) {
    when (control) {
        is ShaderControl.Heading -> Text(
            control.title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
        )

        is ShaderControl.Text -> authorText(control.title, MaterialTheme.typography.bodyMedium, MaterialTheme.colorScheme.onSurfaceVariant, Modifier.padding(vertical = 6.dp), lines = Int.MAX_VALUE)

        ShaderControl.Divider -> HorizontalDivider(Modifier.padding(vertical = 8.dp))

        is ShaderControl.Image -> pictureRow(host, mod, control)

        is ShaderControl.Group -> groupRow(control) { rows(host, mod, control.rows, change) }

        is ShaderControl.Button -> {
            OutlinedButton(onClick = { change(control.set) }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) { Text(control.title) }
            noteOf(control.note)
        }

        is ShaderControl.Presets -> {
            val at = ShaderSettings.preset(host.values, mod, control)
            configDropdownRow(control.title, if (at < 0) "Custom" else at.toString(), control.options.indices.map(Int::toString), labels = control.options.map { it.title }) { change(control.options[it.toInt()].set) }
            noteOf(control.note)
        }

        is ShaderControl.Value -> valueRow(host, mod, control) { change(mapOf(control.id to it)) }
    }
}

@Composable
private fun noteOf(note: String) {
    if (note.isNotEmpty()) settingNote(note)
}

@Composable
private fun groupRow(group: ShaderControl.Group, content: @Composable () -> Unit) {
    var open by remember { mutableStateOf(group.open) }
    Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(group.title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
            noteOf(group.note)
        }
        Icon(if (open) Icons.Default.ExpandLess else Icons.Default.ExpandMore, contentDescription = null)
    }
    AnimatedVisibility(open) { Column(Modifier.fillMaxWidth().padding(start = 12.dp, bottom = 8.dp)) { content() } }
}

@Composable
private fun pictureRow(host: ShaderModsHost, mod: ShaderMod, control: ShaderControl.Image) {
    val context = LocalContext.current
    val picture by produceState<ImageBitmap?>(null, host.game, mod, control) {
        value = host.game?.let { game -> withContext(Dispatchers.IO) { runCatching { smallPicture(ShaderJobs.folder(context, game).image(mod, control)) }.getOrNull() } }
    }
    picture?.let { Image(it, contentDescription = control.title.ifEmpty { null }, Modifier.fillMaxWidth().padding(vertical = 6.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.FillWidth) }
    noteOf(control.title)
}

/** A picture no larger than a phone's page: the file is a stranger's, and may say that it is of any size. */
private fun smallPicture(file: File): ImageBitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    if (options.outWidth <= 0 || options.outHeight <= 0) return null
    var smaller = 1
    while (maxOf(options.outWidth, options.outHeight) / smaller > MOST_PIXELS) smaller *= 2
    return BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = smaller })?.asImageBitmap()
}

private const val MOST_PIXELS = 1600

@Composable
private fun valueRow(host: ShaderModsHost, mod: ShaderMod, control: ShaderControl.Value, onChange: (String) -> Unit) {
    val value = ShaderSettings.value(host.values, mod, control)
    val note = listOfNotNull(control.note.takeIf { it.isNotEmpty() }, if (control.atStart) stringResource(R.string.shader_at_start) else null).joinToString("\n")
    when (control) {
        is ShaderControl.Toggle -> switchRow(control.title, value == "true", note = note) { onChange(it.toString()) }
        is ShaderControl.Slider -> if (control.typed) numberRow(host, control, value, note, onChange) else sliderRow(control, value, note, onChange)
        is ShaderControl.Pair -> if (control.point) pointRow(control, value, note, onChange) else rangeRow(control, value, note, onChange)
        is ShaderControl.Dropdown -> optionRow(control, value, note, onChange)
        is ShaderControl.Checklist -> checklistRow(control, value, note, onChange)
        is ShaderControl.Color -> colorRow(host, control, value, note, onChange)
    }
}

/** The name of a setting and, at the other side, what it is at. */
@Composable
private fun titleRow(title: String, value: String, modifier: Modifier = Modifier) = Row(modifier.fillMaxWidth()) {
    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
    Text(value, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun sliderRow(control: ShaderControl.Slider, value: String, note: String, onChange: (String) -> Unit) {
    var position by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        titleRow(control.title, value + control.unit)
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
        noteOf(note)
    }
}

@Composable
private fun numberRow(host: ShaderModsHost, control: ShaderControl.Slider, value: String, note: String, onChange: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().clickable { askNumber(host, control, value, onChange) }.padding(vertical = 8.dp)) {
        titleRow(control.title, value + control.unit)
        noteOf(note)
    }
}

private fun askNumber(host: ShaderModsHost, control: ShaderControl.Slider, value: String, onChange: (String) -> Unit) {
    val text = mutableStateOf(value)
    host.ask(control.title, R.string.action_ok, { control.typed(text.value)?.let(onChange) }, typing = true) {
        OutlinedTextField(
            value = text.value,
            onValueChange = { text.value = it },
            singleLine = true,
            isError = control.typed(text.value) == null,
            suffix = { Text(control.unit) },
            supportingText = { Text("${ShaderControl.plain(control.min)} – ${ShaderControl.plain(control.max)}") },
            keyboardOptions = KeyboardOptions(keyboardType = if (control.min < 0) KeyboardType.Text else KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun rangeRow(control: ShaderControl.Pair, value: String, note: String, onChange: (String) -> Unit) {
    val numbers = control.numbers(value) ?: return
    var ends by remember(value) { mutableStateOf(numbers[0].toFloat()..numbers[1].toFloat()) }
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        titleRow(control.title, value.replace(",", " – "))
        RangeSlider(
            value = ends,
            onValueChange = {
                ends = it
                val next = control.at(it.start.toDouble(), it.endInclusive.toDouble())
                if (next != value) onChange(next)
            },
            valueRange = control.min.toFloat()..control.max.toFloat(),
            modifier = Modifier.semantics { contentDescription = control.title },
        )
        noteOf(note)
    }
}

/** A square with a dot in it: x to the right, y up, as in a shader. */
@Composable
private fun pointRow(control: ShaderControl.Pair, value: String, note: String, onChange: (String) -> Unit) {
    val numbers = control.numbers(value) ?: return
    val given by rememberUpdatedState(onChange)
    val colors = MaterialTheme.colorScheme
    val range = control.max - control.min

    fun at(place: Offset, width: Int, height: Int) = control.at(control.min + place.x / width * range, control.max - place.y / height * range)
    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        titleRow(control.title, value.replace(",", " , "))
        Canvas(
            Modifier.padding(vertical = 8.dp).align(Alignment.CenterHorizontally).widthIn(max = 220.dp).fillMaxWidth().aspectRatio(1f)
                .clip(RoundedCornerShape(12.dp)).background(colors.onSurface.copy(alpha = .06f)).border(1.dp, colors.outline, RoundedCornerShape(12.dp))
                .pointerInput(control) { detectTapGestures { given(at(it, size.width, size.height)) } }
                .pointerInput(control) {
                    detectDragGestures { change, _ ->
                        change.consume()
                        given(at(change.position, size.width, size.height))
                    }
                }
                .semantics { contentDescription = control.title },
        ) {
            val place = Offset(((numbers[0] - control.min) / range).toFloat() * size.width, ((control.max - numbers[1]) / range).toFloat() * size.height)
            val line = colors.outline.copy(alpha = .5f)
            drawLine(line, Offset(place.x, 0f), Offset(place.x, size.height))
            drawLine(line, Offset(0f, place.y), Offset(size.width, place.y))
            drawCircle(colors.primary, 8.dp.toPx(), place)
        }
        noteOf(note)
    }
}

@Composable
private fun optionRow(control: ShaderControl.Dropdown, value: String, note: String, onChange: (String) -> Unit) {
    val ids = control.options.map { it.id }
    val titles = control.options.map { it.title }
    when (control.look) {
        ShaderControl.Look.MENU -> {
            configDropdownRow(control.title, value, ids, labels = titles, onSelect = onChange)
            noteOf(note)
        }

        ShaderControl.Look.SEGMENTS -> choiceRow(control.title, ids, value, labels = titles, note = note, onSelect = onChange)

        ShaderControl.Look.LIST -> Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            Text(control.title, style = MaterialTheme.typography.titleMedium)
            noteOf(note)
            control.options.forEach { option ->
                Row(Modifier.fillMaxWidth().selectable(option.id == value, role = Role.RadioButton) { onChange(option.id) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = option.id == value, onClick = null)
                    Text(option.title, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
    }
}

@Composable
private fun checklistRow(control: ShaderControl.Checklist, value: String, note: String, onChange: (String) -> Unit) = Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
    val chosen = control.chosen(value)
    Text(control.title, style = MaterialTheme.typography.titleMedium)
    noteOf(note)
    control.options.forEach { option ->
        val on = option.id in chosen
        Row(
            Modifier.fillMaxWidth().toggleable(on, role = Role.Checkbox) { onChange(control.of(if (it) chosen + option.id else chosen - option.id)) }.padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(checked = on, onCheckedChange = null)
            Text(option.title, Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodyLarge)
        }
    }
}

@Composable
private fun colorRow(host: ShaderModsHost, control: ShaderControl.Color, value: String, note: String, onChange: (String) -> Unit) {
    val opaque = value.take(6).toInt(16) or (0xff shl 24)
    val alpha = if (control.alpha) value.drop(6).toInt(16) else 255
    Row(
        Modifier.fillMaxWidth().clickable { askColor(host, control, opaque, alpha, onChange) }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(control.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        Box(Modifier.size(28.dp).clip(CircleShape).background(Color(opaque).copy(alpha = alpha / 255f)).border(1.dp, MaterialTheme.colorScheme.outline, CircleShape))
    }
    noteOf(note)
}

private fun askColor(host: ShaderModsHost, control: ShaderControl.Color, color: Int, alpha: Int, onChange: (String) -> Unit) {
    val chosen = mutableIntStateOf(color)
    val seen = mutableFloatStateOf(alpha / 255f)
    fun text() = "%06x".format(Locale.ROOT, chosen.intValue and 0xffffff) + if (control.alpha) "%02x".format(Locale.ROOT, Math.round(seen.floatValue * 255)) else ""
    host.ask(control.title, R.string.action_ok, { onChange(text()) }) {
        Column {
            colorPicker(chosen.intValue, darkest = 0f) { chosen.intValue = it }
            if (control.alpha) {
                titleRow(stringResource(R.string.shader_opacity), "${Math.round(seen.floatValue * 100)}%", Modifier.padding(top = 12.dp))
                Slider(value = seen.floatValue, onValueChange = { seen.floatValue = it })
            }
        }
    }
}
