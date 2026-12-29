// Rows of the device settings: a setting picked from a list
package com.yassernull.robiangameturbo.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R

/** One of [options], shown as [labels]. "Default" is also shown for no value, and "Custom" for one that is not among them. */
@Composable
internal fun configDropdownRow(
    label: String,
    value: String,
    options: List<String>,
    enabled: Boolean = true,
    dividerAfterFirst: Boolean = false,
    onCustomOptionClick: (() -> Unit)? = null,
    labels: List<String> = options.map { optionLabel(it) },
    onSelect: (String) -> Unit,
) {
    var expanded by remember(label) { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().alpha(if (enabled) 1f else DISABLED_ALPHA), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).clickable(enabled = enabled) { expanded = true }.padding(vertical = 8.dp)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            val displayValue = labels.getOrNull(options.indexOf(value)) ?: optionLabel(value.ifBlank { "Default" })
            Text(displayValue, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(Modifier.wrapContentSize(Alignment.TopEnd)) {
            IconButton(onClick = { expanded = true }, enabled = enabled) {
                Icon(Icons.Default.ArrowDropDown, contentDescription = stringResource(R.string.select_value, label))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                Column(Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState())) {
                    options.forEachIndexed { index, option ->
                        val selected = value == option ||
                            (value.isBlank() && option == "Default") ||
                            (option == "Custom" && value.isNotBlank() && value !in options)
                        DropdownMenuItem(
                            modifier = if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier,
                            text = { Text(labels[index], color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface) },
                            trailingIcon = if (option == "Custom" && onCustomOptionClick != null) {
                                { Icon(Icons.Default.Edit, contentDescription = stringResource(R.string.edit_custom_value, label)) }
                            } else {
                                null
                            },
                            onClick = {
                                if (option == "Custom" && onCustomOptionClick != null) onCustomOptionClick() else onSelect(option)
                                expanded = false
                            },
                        )
                        if ((options.contains("Custom") && option == "Custom") || (!options.contains("Custom") && dividerAfterFirst && index == 0)) {
                            HorizontalDivider()
                        }
                    }
                }
            }
        }
    }
}

/** How strongly a setting that cannot be changed is still drawn. */
internal const val DISABLED_ALPHA = .38f
