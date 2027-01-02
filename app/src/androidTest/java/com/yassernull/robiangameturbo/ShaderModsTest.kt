package com.yassernull.robiangameturbo

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import com.yassernull.robiangameturbo.core.shaders.ShaderJobs
import com.yassernull.robiangameturbo.core.shaders.ShaderSettings
import com.yassernull.robiangameturbo.services.overlay.applying
import com.yassernull.robiangameturbo.ui.components.ShaderModsHost
import com.yassernull.robiangameturbo.ui.components.shaderModsSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** The Shaders section from importing a mod to deleting it, on real files. */
class ShaderModsTest {
    @get:Rule val compose = createComposeRule()

    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val file = File(context.cacheDir, "shader_mods_test.zip")

    private class Question(val title: String, val confirm: Int, val onConfirm: () -> Unit, val content: @Composable () -> Unit)

    private inner class Host : ShaderModsHost {
        override val game = GAME
        override var values by mutableStateOf(emptyMap<String, String>())
        var question by mutableStateOf<Question?>(null)
        var starts = 0
        var page: Uri? = null
        override fun save(changes: Map<String, String?>, atStart: Boolean) {
            values = values applying changes
            if (atStart) ++starts
        }

        override fun pickFile(picker: Intent, done: (Uri?) -> Unit) = done(Uri.fromFile(file))
        override fun ask(title: String, confirm: Int, onConfirm: () -> Unit, typing: Boolean, content: @Composable () -> Unit) {
            question = Question(title, confirm, onConfirm, content)
        }

        override fun openPage(page: Uri) {
            this.page = page
        }
    }

    private val host = Host()

    @Before
    @After
    fun clean() {
        ShaderJobs.folder(context, GAME).apply { list().forEach { remove(it.id) } }.captured.deleteRecursively()
        file.delete()
    }

    private fun writeMod(packageName: String) = ZipOutputStream(file.outputStream()).use { zip ->
        fun add(name: String, text: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.toByteArray())
        }
        add("manifest.json", """{"format":1,"id":"warm","name":"Warm light","author":"Somebody","version":"1.2","description":"Warmer colors","license":"MIT","source":"https://github.com/a/b","package":"$packageName"}""")
        add(
            "config.json",
            """{"settings":[
                {"type":"slider","id":"warmth","title":"Warmth","min":0,"max":1,"step":0.05,"default":0.5,"uniform":"u_warmth"},
                {"type":"toggle","id":"shadows","title":"Shadows","default":true,"define":"SHADOWS"},
                {"type":"button","title":"Night","set":{"warmth":0.1,"shadows":false}},
                {"type":"group","title":"More","showIf":{"shadows":false},"settings":[
                    {"type":"checklist","id":"weather","title":"Weather","default":[],"uniform":"u_weather","options":[{"id":"rain","title":"Rain"},{"id":"snow","title":"Snow"}]},
                    {"type":"radio","id":"season","title":"Season","default":"summer","uniform":"u_season","options":[{"id":"summer","title":"Summer","value":"0"},{"id":"winter","title":"Winter","value":"1"}]},
                    {"type":"number","id":"seed","title":"Seed","min":0,"max":99,"default":1,"uniform":"u_seed"},
                    {"type":"point","id":"wind","title":"Wind","min":-1,"max":1,"default":[0,0],"uniform":"u_wind"}]}]}""",
        )
        add("gles/source/0123456789abcdef.fragment.glsl", "void main() {}")
    }

    private fun text(id: Int, vararg details: Any) = context.getString(id, *details)
    private fun waitFor(text: String, shown: Boolean = true) = compose.waitUntil(10_000) { compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() == shown }

    // The question stands where a dialog would, below the section.
    private fun show() = compose.setContent {
        Column(Modifier.width(400.dp).verticalScroll(rememberScrollState())) {
            shaderModsSettings(host)
            host.question?.let { question ->
                question.content()
                TextButton(onClick = {
                    question.onConfirm()
                    host.question = null
                }) { Text("Confirm") }
            }
        }
    }

    @Test
    fun aModFromItsImportToItsEnd() {
        show()
        waitFor(text(R.string.shader_none))
        writeMod(GAME)
        compose.onNodeWithText(text(R.string.shader_import)).performClick()
        waitFor(text(R.string.shader_added, "Warm light"))
        waitFor("Somebody")

        compose.onAllNodes(isToggleable())[0].performClick()
        compose.runOnIdle { assertEquals("warm" to 1, host.values[ShaderSettings.MODS_KEY] to host.starts) }

        compose.onNodeWithText("Warm light").performTouchInput { longClick() }
        waitFor(text(R.string.label_value, text(R.string.shader_license), "MIT"))
        compose.onNodeWithText("Confirm").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("https://github.com/a/b", host.page.toString()) }

        compose.onNodeWithText(text(R.string.shader_config)).performScrollTo().performClick()
        waitFor(text(R.string.shader_import), shown = false)
        compose.onNodeWithContentDescription("Warmth").performSemanticsAction(SemanticsActions.SetProgress) { it(.33f) }
        // A uniform: the running game follows it.
        compose.runOnIdle { assertEquals("warm/warmth 0.35" to 1, host.values[ShaderSettings.VALUES_KEY] to host.starts) }
        compose.onNodeWithText("Night").performScrollTo().performClick()
        compose.runOnIdle { assertEquals("warm/warmth 0.1;warm/shadows false" to 2, host.values[ShaderSettings.VALUES_KEY] to host.starts) }
        // There since the shadows are off, and closed at first.
        compose.onNodeWithText("Winter").assertDoesNotExist()
        compose.onNodeWithText("More").performScrollTo().performClick()
        compose.onNodeWithText("Snow").performScrollTo().performClick()
        compose.onNodeWithText("Winter").performScrollTo().performClick()
        compose.onNodeWithText("Seed").performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("42")
        compose.onNodeWithText("Confirm").performScrollTo().performClick()
        compose.onNodeWithContentDescription("Wind").performScrollTo().performTouchInput { click(topRight + Offset(-1f, 1f)) }
        compose.runOnIdle {
            val saved = host.values.getValue(ShaderSettings.VALUES_KEY)
            listOf("warm/weather snow", "warm/season winter", "warm/seed 42", "warm/wind 1,1").forEach { assertTrue("$it in $saved", it in saved) }
        }
        compose.onNodeWithContentDescription(text(R.string.action_back)).performScrollTo().performClick()

        compose.onNodeWithText(text(R.string.shader_delete)).performScrollTo().performClick()
        compose.onNodeWithText("Confirm").performScrollTo().performClick()
        waitFor("Warm light", shown = false)
        compose.runOnIdle { assertEquals(emptyMap<String, String>(), host.values) }
    }

    @Test
    fun saysWhyAModIsRefused() {
        show()
        writeMod("com.example.other")
        compose.onNodeWithText(text(R.string.shader_import)).performClick()
        waitFor(text(R.string.shader_error_package, "com.example.other"))
        compose.runOnIdle { assertEquals(emptyList<Any>(), ShaderJobs.folder(context, GAME).list()) }
    }

    @Test
    fun exportsWhatWasCaptured() {
        val captured = ShaderJobs.folder(context, GAME).captured
        File(captured, "gles/source").mkdirs()
        File(captured, "gles/source/0123456789abcdef.vertex.glsl").writeText("void main() {}")
        show()
        waitFor(text(R.string.shader_export))
        compose.onNodeWithText(text(R.string.shader_export)).performClick()
        waitFor(text(R.string.shader_exported, 1))
        ZipFile(file).use { zip ->
            assertEquals("void main() {}", zip.getInputStream(zip.getEntry("gles/source/0123456789abcdef.vertex.glsl")).reader().readText())
            assertEquals(false, zip.getEntry("manifest.json") == null)
        }
        assertNull(host.values[ShaderSettings.MODS_KEY])
    }

    private companion object {
        const val GAME = "com.example.shader.test"
    }
}
