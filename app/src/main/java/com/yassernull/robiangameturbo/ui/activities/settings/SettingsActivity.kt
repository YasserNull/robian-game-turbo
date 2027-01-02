package com.yassernull.robiangameturbo.ui.activities.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.Palette
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.managers.LocaleManager
import com.yassernull.robiangameturbo.core.managers.ShizukuFileProxy
import com.yassernull.robiangameturbo.core.preferences.Preferences
import com.yassernull.robiangameturbo.data.models.LaunchMode
import com.yassernull.robiangameturbo.ui.components.DISABLED_ALPHA
import com.yassernull.robiangameturbo.ui.components.appScreen
import com.yassernull.robiangameturbo.ui.dialogs.choicePickerDialog
import com.yassernull.robiangameturbo.ui.dialogs.contributorsDialog
import com.yassernull.robiangameturbo.ui.dialogs.languageName
import com.yassernull.robiangameturbo.ui.dialogs.languagePickerDialog
import com.yassernull.robiangameturbo.ui.dialogs.themeLabel
import com.yassernull.robiangameturbo.ui.dialogs.themePickerDialog
import com.yassernull.robiangameturbo.ui.theme.ThemeSetting
import com.yassernull.robiangameturbo.ui.theme.robianGameTurboTheme

private val PLAY_MODES = listOf(LaunchMode.AUTO, LaunchMode.ROOT.id, LaunchMode.VIRTUAL.id, LaunchMode.OVERLAY.id)

private fun playModeLabel(mode: String): Int = when (mode) {
    LaunchMode.ROOT.id -> R.string.play_mode_root
    LaunchMode.VIRTUAL.id -> R.string.play_mode_virtual
    LaunchMode.OVERLAY.id -> R.string.launch_over_game
    else -> R.string.play_mode_auto
}

class SettingsActivity : ComponentActivity() {
    private var currentLanguage = "en"
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        currentLanguage = Preferences.getLanguage(this)
        super.onCreate(savedInstanceState)
        setContent {
            robianGameTurboTheme {
                var language by remember { mutableStateOf(Preferences.getLanguage(this)) }
                var showLanguagePicker by remember { mutableStateOf(false) }
                var showThemePicker by remember { mutableStateOf(false) }
                var playMode by remember { mutableStateOf(Preferences.getPlayMode(this)) }
                var showPlayModePicker by remember { mutableStateOf(false) }
                var showContributors by remember { mutableStateOf(false) }
                val themeMode = ThemeSetting.mode(this)
                var shizukuEnabled by remember { mutableStateOf(ShizukuFileProxy.isEnabled(this)) }
                var repathEnabled by remember { mutableStateOf(ShizukuFileProxy.isRepathEnabled(this)) }
                appScreen(stringResource(R.string.menu_settings), onBack = ::finish) {
                    Text(stringResource(R.string.settings_appearance), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp))
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.settings_theme)) },
                        supportingContent = { Text(themeLabel(themeMode)) },
                        leadingContent = { Icon(Icons.Default.Palette, null) },
                        modifier = Modifier.clickable { showThemePicker = true },
                    )
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.settings_language)) },
                        supportingContent = { Text(stringResource(languageName(language))) },
                        leadingContent = { Icon(Icons.Default.Language, null) },
                        modifier = Modifier.clickable { showLanguagePicker = true },
                    )
                    Spacer(Modifier.height(20.dp))
                    Text(stringResource(R.string.settings_games), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp))
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.settings_play_mode)) },
                        supportingContent = { Text(if (playMode == LaunchMode.AUTO) stringResource(R.string.play_mode_auto_note) else stringResource(R.string.play_mode_note, stringResource(playModeLabel(playMode)))) },
                        leadingContent = { Icon(Icons.Default.PlayArrow, null) },
                        modifier = Modifier.clickable { showPlayModePicker = true },
                    )
                    Spacer(Modifier.height(20.dp))
                    Text(stringResource(R.string.settings_shizuku_title), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp))
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.settings_shizuku_toggle)) },
                        supportingContent = { Text(stringResource(R.string.settings_shizuku_toggle_summary)) },
                        trailingContent = {
                            Switch(checked = shizukuEnabled, onCheckedChange = { enabled ->
                                shizukuEnabled = enabled
                                ShizukuFileProxy.setEnabled(this@SettingsActivity, enabled)
                                // Turning it on asks Shizuku for its permission, if it runs and has not given it.
                                if (enabled) ShizukuFileProxy.requestPermission()
                            })
                        },
                    )
                    // Shown with Shizuku off too, grayed, so the screen does not jump.
                    ListItem(
                        headlineContent = { Text(stringResource(R.string.settings_shizuku_repath)) },
                        supportingContent = { Text(stringResource(R.string.settings_shizuku_repath_summary)) },
                        trailingContent = {
                            Switch(checked = repathEnabled, enabled = shizukuEnabled, onCheckedChange = { enabled ->
                                repathEnabled = enabled
                                ShizukuFileProxy.setRepathEnabled(this@SettingsActivity, enabled)
                            })
                        },
                        modifier = Modifier.alpha(if (shizukuEnabled) 1f else DISABLED_ALPHA),
                    )
                    Spacer(Modifier.height(20.dp))
                    Text(stringResource(R.string.settings_contributors), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp))
                    ListItem(headlineContent = { Text(stringResource(R.string.settings_contributors_list)) }, leadingContent = { Icon(Icons.Default.Group, null) }, modifier = Modifier.clickable { showContributors = true })
                    Spacer(Modifier.height(20.dp))
                    recorderSection()
                    Spacer(Modifier.height(20.dp))
                    Text(stringResource(R.string.settings_section_about), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(vertical = 8.dp))
                    ListItem(headlineContent = { Text(stringResource(R.string.menu_source_code)) }, leadingContent = { Icon(Icons.Default.Code, null) }, modifier = Modifier.clickable { openUrl(R.string.url_source_code) })
                    ListItem(headlineContent = { Text(stringResource(R.string.menu_donate)) }, leadingContent = { Icon(Icons.Default.Favorite, null) }, modifier = Modifier.clickable { openUrl(R.string.url_donate) })
                }
                if (showLanguagePicker) {
                    languagePickerDialog(language, onLanguageSelected = { selected ->
                        language = selected
                        currentLanguage = selected
                        Preferences.saveLanguage(this, selected)
                        showLanguagePicker = false
                        recreate()
                    }, onDismiss = { showLanguagePicker = false })
                }
                if (showPlayModePicker) {
                    choicePickerDialog(
                        title = stringResource(R.string.settings_play_mode),
                        options = PLAY_MODES.map { it to stringResource(playModeLabel(it)) },
                        selected = playMode,
                        onSelected = { selected ->
                            playMode = selected
                            Preferences.savePlayMode(this, selected)
                            showPlayModePicker = false
                        },
                        onDismiss = { showPlayModePicker = false },
                    )
                }
                if (showContributors) contributorsDialog(onDismiss = { showContributors = false })
                if (showThemePicker) {
                    themePickerDialog(themeMode, onSelected = { selected ->
                        ThemeSetting.set(this, selected)
                        showThemePicker = false
                    }, onDismiss = { showThemePicker = false })
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (Preferences.getLanguage(this) != currentLanguage) recreate()
    }

    private fun openUrl(id: Int) {
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(getString(id)))) }
    }
}
