package com.yassernull.robiangameturbo

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.yassernull.robiangameturbo.core.managers.DeviceStats
import com.yassernull.robiangameturbo.services.overlay.OverlayItem
import com.yassernull.robiangameturbo.ui.components.FrameStats
import com.yassernull.robiangameturbo.ui.components.floatingCounterText
import com.yassernull.robiangameturbo.ui.menu.GameMenuHost
import com.yassernull.robiangameturbo.ui.menu.MenuLook
import com.yassernull.robiangameturbo.ui.menu.MenuStyle
import com.yassernull.robiangameturbo.ui.menu.MenuTab
import com.yassernull.robiangameturbo.ui.menu.gameMenu
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.util.Locale

class FloatingPanelTest {
    @get:Rule val compose = createComposeRule()

    private class Host : GameMenuHost {
        var closed = false
        override val game = "com.example.game"
        override val values = emptyMap<String, String>()
        override val frames = FrameStats(60, 60, 16.6)
        override val stats = DeviceStats()
        override val frameTimes = listOf(16f, 17f, 16f)
        override val temperatures = listOf(50f, 51f)
        override val deviceName = "Phone"
        override val gpuName = "GPU"
        override val rooted = false
        override val virtualMode = true
        override val patched = false
        override val gameFiles = null
        override fun save(changes: Map<String, String?>) = Unit
        override fun saveCpuModel(socModel: String?, socManufacturer: String?, cpuInfo: String) = Unit
        override fun cpuInfo() = ""
        override fun reset() = Unit
        override suspend fun sessionLog() = ""
        override val canPickIcon = true
        override fun pickIcon() = Unit
        override fun setTyping(typing: Boolean) = Unit
        override fun pickFile(picker: Intent, done: (Uri?) -> Unit) = Unit
        override fun openPage(page: Uri) = Unit
        override fun close() {
            closed = true
        }
    }

    @Test
    fun everySectionOpensInEveryLook() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = Host()
        val style = MenuStyle(context)
        compose.setContent { Box(Modifier.size(420.dp, 360.dp)) { gameMenu(host, style, picture = null) } }
        for (look in MenuLook.entries) {
            compose.runOnIdle { style.choose(look) }
            for (tab in MenuTab.entries) {
                compose.onNodeWithContentDescription(context.getString(tab.title)).performScrollTo().performClick()
                compose.runOnIdle { assertEquals(tab, style.tab) }
                compose.onNodeWithTag("floating_panel_settings").assertIsDisplayed()
            }
        }
    }

    @Test
    fun hideButtonRemainsVisibleWhenSettingsScroll() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = Host()
        val style = MenuStyle(context).apply { open(MenuTab.GRAPHICS) }
        compose.setContent { Box(Modifier.size(320.dp, 240.dp)) { gameMenu(host, style, picture = null) } }
        compose.onNodeWithTag("floating_panel_settings").performTouchInput { swipeUp() }
        compose.onNodeWithContentDescription(context.getString(R.string.menu_close)).assertIsDisplayed().performClick()
        compose.runOnIdle { assertTrue(host.closed) }
    }

    @Test
    fun counterShowsTheChosenFiguresInOrder() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val english = context.createConfigurationContext(Configuration(context.resources.configuration).apply { setLocale(Locale.US) })
        val items = listOf(OverlayItem.PING, OverlayItem.FPS, OverlayItem.GENERATED)
        assertEquals("ping : 24 ms\nfps : 60\ngenerated : 59", floatingCounterText(english, items, FrameStats(60, 59), DeviceStats(ping = 24)))
    }
}
