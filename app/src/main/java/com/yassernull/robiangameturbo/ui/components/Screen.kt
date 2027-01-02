// What every screen of the app shares: full width, clear of the system bars only
package com.yassernull.robiangameturbo.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.yassernull.robiangameturbo.R

// Room between a screen's content and its sides.
private val SCREEN_MARGIN = 16.dp

/**
 * Keeps a screen's content clear of the system bars on [sides], and of nothing
 * else: not of a camera cutout, so every screen takes the whole width of a
 * landscape phone, edge to edge. Every screen goes through this, so they all
 * agree, and a new one does too.
 */
internal fun Modifier.screenPadding(sides: WindowInsetsSides = WindowInsetsSides.Horizontal + WindowInsetsSides.Vertical): Modifier = composed {
    windowInsetsPadding(WindowInsets.systemBars.only(sides))
}

/**
 * A screen with a back arrow and its title at the top, and [content] under them,
 * scrolling, across the whole width. App settings and Patch a game are built on it.
 * With [onRefresh], pulling the content down calls it; [refreshing] shows that it is at work.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun appScreen(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().screenPadding()) {
            Row(Modifier.fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.action_back)) }
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                actions()
            }
            val body = @Composable { modifier: Modifier ->
                Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = SCREEN_MARGIN, vertical = 8.dp)) { content() }
            }
            if (onRefresh == null) {
                body(Modifier.weight(1f))
            } else {
                // Filled, so that a short or empty list can be pulled too.
                PullToRefreshBox(refreshing, onRefresh, Modifier.weight(1f).fillMaxWidth()) { body(Modifier.fillMaxSize()) }
            }
        }
    }
}
