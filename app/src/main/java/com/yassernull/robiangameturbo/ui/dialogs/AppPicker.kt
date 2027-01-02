// The list where games are added to and removed from the home screen
package com.yassernull.robiangameturbo.ui.dialogs

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.util.Log
import android.util.LruCache
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.drawable.toBitmap
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.virtual.VirtualApps
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** [onPhone] is false for an app only in the virtual environment, added from an APK file. */
internal data class InstalledApp(val packageName: String, val label: String, val icon: Drawable, val system: Boolean, val onPhone: Boolean = true)

// The last list loaded, kept while the process lives, so a screen built again
// (after a language change, say) shows the games at once.
@Volatile private var lastApps: List<InstalledApp>? = null

/**
 * The installed apps, and those only in the virtual environment: the last list at
 * once where there is one, then a fresh one loaded off the main thread, again each
 * time [version] changes. Null until the first list is loaded. Reading every app and
 * its icon takes long enough to freeze the screen on the main thread.
 */
@Composable
internal fun rememberInstalledApps(version: Int = 0): List<InstalledApp>? {
    val context = LocalContext.current.applicationContext
    val apps by produceState(lastApps, version) {
        value = withContext(Dispatchers.IO) { loadApps(context) }.also { lastApps = it }
    }
    return apps
}

private fun loadApps(context: Context): List<InstalledApp> {
    val packageManager = context.packageManager
    @Suppress("DEPRECATION")
    val onPhone = packageManager.getInstalledApplications(0)
        .map { info ->
            InstalledApp(
                info.packageName,
                packageManager.getApplicationLabel(info).toString(),
                packageManager.getApplicationIcon(info),
                system = (info.flags and ApplicationInfo.FLAG_SYSTEM) != 0,
            )
        }
    // Their source is the APK kept in the virtual environment, read for the name and icon.
    // The list still loads when the virtual service is not up.
    val virtualOnly = runCatching { VirtualApps.notOnPhone(context) }
        .onFailure { Log.w(TAG, "Cannot list the apps in the virtual environment", it) }
        .getOrDefault(emptyList())
        .map { info ->
            InstalledApp(
                info.packageName,
                runCatching { packageManager.getApplicationLabel(info).toString() }.getOrDefault(info.packageName),
                runCatching { packageManager.getApplicationIcon(info) }.getOrElse { packageManager.defaultActivityIcon },
                system = false,
                onPhone = false,
            )
        }
    return (onPhone + virtualOnly)
        .distinctBy { it.packageName }
        .sortedBy { it.label.lowercase() }
}

private const val TAG = "AppPicker"

// How long the list takes to grow in and to shrink away.
private const val OPEN_MS = 220
private const val CLOSE_MS = 160

/**
 * The list where games are added and removed. It is kept compact so a
 * landscape screen shows as many apps as it can: a slim search bar and the
 * three-dot menu at the top, the list filling the rest, and slim Select APK,
 * Cancel and Save buttons at the bottom. Select APK adds a game from an APK file
 * to the virtual environment without installing it on the phone; [apkAdding] is
 * true while it is copied and installed, and [apkError] says why the last one
 * failed. It grows in when it opens and shrinks away before it closes; rows fade
 * as the search changes them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun appPicker(
    apps: List<InstalledApp>,
    selected: Set<String>,
    pending: Set<String>,
    onPendingChange: (Set<String>) -> Unit,
    search: String,
    onSearchChange: (String) -> Unit,
    showSystemApps: Boolean,
    onShowSystemAppsChange: (Boolean) -> Unit,
    onSelectApk: () -> Unit,
    apkAdding: Boolean,
    apkError: String?,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val ownPackage = LocalContext.current.packageName
    // Shown at once and animated in; Cancel, Save and Back wait for it to shrink away.
    val visible = remember { MutableTransitionState(false).apply { targetState = true } }
    var afterClose by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun close(then: () -> Unit) {
        if (afterClose != null) return
        afterClose = then
        visible.targetState = false
    }
    LaunchedEffect(visible.isIdle, visible.currentState) {
        if (visible.isIdle && !visible.currentState) afterClose?.invoke()
    }
    // Filtered again only when what it depends on changes, not on each frame.
    // Games already added stay listed even when system apps are hidden.
    val matchingApps = remember(apps, selected, search, showSystemApps) {
        apps.filter {
            (showSystemApps || !it.system || it.packageName in selected) &&
                (it.label.contains(search, ignoreCase = true) || it.packageName.contains(search, ignoreCase = true))
        }
    }
    Dialog(onDismissRequest = { close(onDismiss) }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        // No extra room around small controls; the rows are tapped as a whole.
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
            AnimatedVisibility(
                visibleState = visible,
                enter = fadeIn(tween(OPEN_MS)) + scaleIn(tween(OPEN_MS, easing = FastOutSlowInEasing), initialScale = .92f),
                exit = fadeOut(tween(CLOSE_MS)) + scaleOut(tween(CLOSE_MS), targetScale = .95f),
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    modifier = Modifier.fillMaxWidth(.9f).fillMaxHeight(.94f),
                ) {
                    Column(Modifier.padding(horizontal = 8.dp, vertical = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            compactSearchField(search, onSearchChange, Modifier.weight(1f))
                            // The three-dot menu next to the search bar.
                            var pickerMenu by remember { mutableStateOf(false) }
                            Box {
                                IconButton(onClick = { pickerMenu = true }, modifier = Modifier.size(36.dp)) {
                                    Icon(Icons.Default.MoreVert, contentDescription = stringResource(R.string.more_options))
                                }
                                DropdownMenu(expanded = pickerMenu, onDismissRequest = { pickerMenu = false }) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.system_apps)) },
                                        leadingIcon = { Checkbox(checked = showSystemApps, onCheckedChange = null) },
                                        onClick = { onShowSystemAppsChange(!showSystemApps) },
                                    )
                                }
                            }
                        }
                        LazyColumn(Modifier.weight(1f).fillMaxWidth().padding(top = 4.dp)) {
                            items(matchingApps, key = { it.packageName }) { app ->
                                val toggle = { onPendingChange(if (app.packageName in pending) pending - app.packageName else pending + app.packageName) }
                                // Robian Game Turbo itself is listed gray and cannot be picked.
                                val pickable = app.packageName != ownPackage
                                // Slim rows: a small icon and little space above and below.
                                Row(
                                    Modifier.animateItem().fillMaxWidth().alpha(if (pickable) 1f else .38f).clickable(enabled = pickable, onClick = toggle)
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = pickable && app.packageName in pending, onCheckedChange = { toggle() }, enabled = pickable)
                                    appIcon(app, size = 30.dp)
                                    Text(app.label, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                                }
                            }
                        }
                        apkError?.let {
                            Text(
                                it,
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                            )
                        }
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            val slim = PaddingValues(horizontal = 12.dp)
                            TextButton(onClick = onSelectApk, enabled = !apkAdding, contentPadding = slim, modifier = Modifier.height(36.dp)) {
                                Text(stringResource(R.string.select_apk))
                            }
                            if (apkAdding) CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.weight(1f))
                            TextButton(onClick = { close(onDismiss) }, contentPadding = slim, modifier = Modifier.height(36.dp)) {
                                Text(stringResource(R.string.action_cancel))
                            }
                            TextButton(onClick = { close(onSave) }, contentPadding = slim, modifier = Modifier.height(36.dp)) {
                                Text(stringResource(R.string.action_save))
                            }
                        }
                    }
                }
            }
        }
    }
}

// A search box about two thirds the height of a standard text field.
@Composable
private fun compactSearchField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography.bodyLarge
    Row(
        modifier.height(40.dp).border(1.dp, colors.outline, RoundedCornerShape(20.dp)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Search, contentDescription = null, tint = colors.onSurfaceVariant, modifier = Modifier.size(20.dp))
        Box(Modifier.weight(1f).padding(start = 8.dp), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(stringResource(R.string.search_apps), style = style, color = colors.onSurfaceVariant, maxLines = 1)
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = style.copy(color = colors.onSurface),
                cursorBrush = SolidColor(colors.primary),
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

// Drawn app icons, kept so scrolling back does not draw them again: 96 px
// icons take 36 KiB each, so the cache holds a few hundred.
private val icons = object : LruCache<String, ImageBitmap>(16 * 1024 * 1024) {
    override fun sizeOf(key: String, value: ImageBitmap) = value.width * value.height * 4
}

/** The app's icon. One not drawn yet is drawn off the main thread and fades in, so the list scrolls smoothly. */
@Composable
internal fun appIcon(app: InstalledApp, size: Dp = 40.dp) {
    val icon by produceState(icons.get(app.packageName), app.packageName) {
        if (value == null) {
            value = withContext(Dispatchers.Default) { app.icon.toBitmap(96, 96).asImageBitmap() }.also { icons.put(app.packageName, it) }
        }
    }
    val shown by animateFloatAsState(if (icon != null) 1f else 0f, tween(150), label = "iconFade")
    Box(Modifier.size(size)) {
        icon?.let { Image(bitmap = it, contentDescription = app.label, modifier = Modifier.fillMaxSize().alpha(shown)) }
    }
}
