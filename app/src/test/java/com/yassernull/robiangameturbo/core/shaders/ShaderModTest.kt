// What may be in a shader mod, what is refused, and the file made of it for the engine
package com.yassernull.robiangameturbo.core.shaders

import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.contract.SourceTree
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

private const val GAME = "com.example.game"

class ShaderModTest {
    private val example = File(SourceTree.root, "tests/device/shadermods/example")
    private val manifest = File(example, "manifest.json").readText()
    private val config = File(example, "config.json").readText()

    private fun zip(vararg files: Pair<String, Any>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            files.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                if (!name.endsWith("/")) zip.write(if (content is ByteArray) content else content.toString().toByteArray())
                zip.closeEntry()
            }
        }
    }.toByteArray()

    // The pictures of these tests are text: "WIDTHxHEIGHT PIXELS".
    private fun decode(bytes: ByteArray): ShaderPicture? {
        val (size, pixels) = String(bytes).split(' ', limit = 2).takeIf { it.size == 2 } ?: return null
        val (width, height) = size.split('x').map(String::toInt)
        return ShaderPicture(width, height, pixels.toByteArray())
    }

    private fun readZip(bytes: ByteArray): ShaderPackage {
        val file = File.createTempFile("mod", ".zip").also { it.writeBytes(bytes) }
        return try {
            ShaderPackage.read(file, GAME, ::decode)
        } finally {
            file.delete()
        }
    }

    private fun read(vararg files: Pair<String, Any>) = readZip(zip(*files))

    private fun refused(reason: Int, detail: String? = null, what: () -> Unit) {
        try {
            what()
        } catch (e: ShaderException) {
            assertEquals("another reason: ${e.message}", reason, e.reason)
            if (detail != null) assertTrue("${e.message} does not name $detail", e.details.any { it == detail })
            return
        }
        fail("Not refused: $detail")
    }

    private fun spirv(vararg words: Int = intArrayOf(5 shl 16 or 15, 5, 1, 0x6e69616d, 0)): ByteArray {
        val all = intArrayOf(0x07230203, 0x10000, 0, 9, 0) + words
        return ByteBuffer.allocate(all.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { it.asIntBuffer().put(all) }.array()
    }

    // The same files are read by the engine's own test, tests/device/shadermods/mod_checks.cpp.
    @Test
    fun theEngineGetsWhatItReads() {
        val shader = "gles/source/00c0ffee00c0ffee.fragment.glsl"
        val files = listOf(shader, "patches/20-night.glsl", "lib/edge.glsl", "passes/10-glow.glsl", "passes/20-add.glsl").map { it to File(example, it).readBytes() }
        val made = read("manifest.json" to manifest, "config.json" to config, "textures/grain.png" to "1x2 top!low!", *files.toTypedArray())
        assertEquals(File(example, "plan.txt").readText(), String(ShaderPlan.bytes(made)))
    }

    private val good = "manifest.json" to bareManifest()

    private fun bareManifest() = manifest.replace(Regex("\"patches\": \\[.*]", RegexOption.DOT_MATCHES_ALL), "\"patches\": []")

    private fun file(text: String, vararg lib: Pair<String, String>) = read(good, "patches/a.glsl" to text, *lib).files.single()

    @Test
    fun readsAFileOfPatches() {
        val made = file("// Hello\r\n//! stage vertex\r\n//!  contains  uniform \$p vec4 _A;\n\n//! replace\na = \$p\n  + 1;\n//! with\n\nb = \$p;\n\n//! insert start\n#extension X : enable\n//! insert after vec4 _A;\nfloat x;")
        assertEquals("vertex" to listOf("uniform \$p vec4 _A;"), made.stage to made.contains)
        // The name is not in the pattern of the edit, but in it itself.
        assertEquals(ShaderEdit("replace", "a = \$p\n  + 1;", "b = \$p;"), made.edits[0])
        assertEquals(ShaderEdit("start", null, "//robian-line patches/a.glsl 13\n#extension X : enable\n//robian-line"), made.edits[1])
        assertEquals("after" to "vec4 _A;", made.edits[2].kind to made.edits[2].at)
    }

    @Test
    fun includesFiles() {
        val lib = arrayOf("lib/a.glsl" to "#include \"lib/b.glsl\"\nfloat a;\n", "lib/b.glsl" to "float b;")
        val text = file("//! wrap main\n#include \"lib/a.glsl\" // both\n  #  include \"lib/b.glsl\"\nvoid main() { game_main(); }", *lib).edits.single().text
        val guards = Regex("#ifndef (\\w+)").findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(3, guards.size)
        assertEquals(guards[1], guards[2])
        assertFalse("a reserved name", "__" in text)
        assertTrue("//robian-line lib/a.glsl 2\nfloat a;\n#endif\n//robian-line patches/a.glsl 3\n" in text)
        assertTrue(text.endsWith("//robian-line patches/a.glsl 4\nvoid main() { game_main(); }\n//robian-line"))
        refused(R.string.shader_error_include, "lib/x.glsl") { file("//! wrap main\n#include \"lib/x.glsl\"\nvoid main() {}") }
        refused(R.string.shader_error_line, "lib/b.glsl") { file("//! wrap main\n#include \"lib/b.glsl\"\nvoid main() {}", "lib/b.glsl" to "#include \"lib/b.glsl\"") }
        // Each includes the next one ten times.
        val many = (0..9).map { "lib/$it.glsl" to "#include \"lib/${it + 1}.glsl\"\n".repeat(10) }.toTypedArray()
        refused(R.string.shader_error_big) { file("//! wrap main\n#include \"lib/0.glsl\"\nvoid main() {}", *many, "lib/10.glsl" to "x") }
    }

    @Test
    fun namesTheWrongLineOfAFile() {
        val end = "\n//! wrap main\nvoid main() {}"
        val wrongs = listOf(
            1 to "", 1 to "// nothing", 1 to "float x;$end", 1 to "//! stage pixel$end", 1 to "//! contain x$end", 1 to "//! contains$end", 1 to "//! contains \$a b$end",
            1 to "//! contains a \$$end", 1 to "//! contains a \$\$b$end", 1 to "//! contains a \$\$b, \$\$c, \$\$d;$end", 1 to "//! wrap surf\nvoid main() {}", 1 to "//! wrap main\nfloat x;",
            3 to "//! wrap main\nvoid main() {}\n//! stage vertex", 1 to "//! insert main\nx", 1 to "//! insert after\nx", 1 to "//! insert after \$x\nx", 1 to "//! replace a \$b\n\$c", 1 to "//! replace\na\n//! replace b\nc",
            1 to "//! replace\na", 2 to "//! replace a\n#include \"lib/a.glsl\"",
        )
        wrongs.forEach { (line, text) ->
            try {
                file(text)
                fail("Not refused: $text")
            } catch (e: ShaderException) {
                assertEquals(text, listOf(R.string.shader_error_line, "patches/a.glsl", line), listOf(e.reason) + e.details.take(2))
            }
        }
    }

    // Authors copy them.
    @Test
    fun theExamplesOfTheGuideAreRight() {
        val guide = File(SourceTree.root, "docs/shader-mods.md").readText()
        val (patches, manifest, config) = Regex("```json\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(guide).map { it.groupValues[1] }.toList()
        val mod = ShaderMod.parse(manifest.replace("\"patches\": []", patches), config)
        assertEquals(GAME to 1, mod.packageName to mod.patches.size)
        assertEquals(6, mod.rows.size)
        val code = Regex("```glsl\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(guide).map { it.groupValues[1] }.toList()
        assertEquals("wrap", file(code[0], "lib/noise.glsl" to code[1]).edits.single().kind)
    }

    @Test
    fun readsWhatTheAuthorWrote() {
        val mod = ShaderMod.parse(manifest, config)
        assertEquals("Warm light", mod.name)
        assertEquals("https://github.com/example/warm-light", mod.source)
        assertTrue("two lines", '\n' in mod.description)
        assertEquals(listOf("Light", "Warmth", "Fog colour", "Quality", "Shadows", "Samples", "Tone", "Night", "", "Weather", "Seed", "Glass", "Season", "Mood"), mod.rows.map { it.control.title })
        val night = mod.rows[7].control as ShaderControl.Button
        assertEquals(mapOf("warmth" to "0.1", "fog" to "101830", "shadows" to "false"), night.set)
        assertEquals(listOf(false, false, true, true, true, true, false, true, true, false, false), mod.values.map { it.atStart })
        assertEquals(emptyList<ShaderRow>(), ShaderMod.parse(manifest, null).rows)
    }

    @Test
    fun namesTheWrongPartOfTheManifest() {
        val lines = mapOf(
            "\"id\": \"warm-light\"" to listOf("\"id\": \"Warm\"", "\"id\": \"../x\"", "\"id\": \".x\"", "\"id\": 5", "\"id\": \"a;b\"", "\"x\": 1", "\"id\": \"${"a".repeat(65)}\""),
            "\"name\": \"Warm light\"" to listOf("\"name\": \"\"", "\"name\": \" \"", "\"name\": null", "\"name\": \"${"a".repeat(65)}\""),
            "\"format\": 1" to listOf("\"format\": 0", "\"format\": \"1\"", "\"format\": 0.5"),
            "\"version\": \"1.2\"" to listOf("\"version\": 1.2"),
        )
        lines.forEach { (line, wrongs) ->
            val key = line.substring(1).substringBefore('"')
            wrongs.forEach { wrong -> refused(R.string.shader_error_field, key) { ShaderMod.parse(manifest.replace(line, wrong), null) } }
        }
        refused(R.string.shader_error_format) { ShaderMod.parse(manifest.replace("\"format\": 1", "\"format\": 2"), null) }
        refused(R.string.shader_error_json, "manifest.json") { ShaderMod.parse(manifest.dropLast(5), null) }
        refused(R.string.shader_error_json, "manifest.json") { ShaderMod.parse("[".repeat(200_000), null) }
        refused(R.string.shader_error_field, "patches[0].stage") { ShaderMod.parse(manifest.replace("\"stage\": \"fragment\"", "\"stage\": \"pixel\""), null) }
        refused(R.string.shader_error_field, "patches[0].replace[1].find") { ShaderMod.parse(manifest.replace("\"find\": \"gl_FragColor = color;\"", "\"find\": \"\""), null) }
    }

    @Test
    fun takesASourceOnTwoSitesOnly() {
        fun source(link: String) = ShaderMod.parse(manifest.replace("https://github.com/example/warm-light", link), null).source
        listOf("https://github.com/a/b", "https://gitlab.com/a/b/-/tree/main", "https://github.com/a/b/").forEach { assertEquals(it, source(it)) }
        assertNull(source(""))
        listOf(
            "http://github.com/a/b", "https://github.com", "https://github.com.evil.example/a", "https://github.com@evil.example/a", "https://evil.example/github.com/a",
            "https://www.github.com/a", "https://gist.github.com/a", "https://githubXcom/a", "https://github.com/a?x=https://evil.example", "https://github.com/a b", "https://github.com//evil.example",
            "javascript:alert(1)", "https://github.com/a#b", "https://GitHub.com/a", "https://github.com:81/a",
        ).forEach { link -> refused(R.string.shader_error_source, link) { source(link) } }
    }

    // Text that turns what stands around it could show another link or name than the real one.
    @Test
    fun showsTextAsItIs() {
        val mod = ShaderMod.parse(manifest.replace("Warm light", "Warm\\u202e\\u0007 li\\nght"), null)
        assertEquals("Warm li ght", mod.name)
    }

    @Test
    fun namesTheWrongPartOfTheSettings() {
        fun settings(vararg rows: String) = "{\"settings\": [${rows.joinToString()}]}"
        val slider = """{"type":"slider","id":"a","title":"A","min":0,"max":2,"default":1,"uniform":"u_a"}"""
        val choice = """{"type":"dropdown","id":"b","title":"B","default":"x","uniform":"u_b","options":[{"id":"x","title":"X","value":"1, 2"}]}"""
        assertEquals(2, ShaderControl.parse(settings(slider, choice)).size)
        val wrongs = listOf(
            "settings[0].type" to slider.replace("slider", "knob"),
            "settings[0].id" to slider.replace("\"a\"", "\"a b\""),
            "settings[0].title" to slider.replace("\"title\":\"A\",", ""),
            "settings[0].min" to slider.replace("\"min\":0", "\"min\":\"0\""),
            "settings[0].max" to slider.replace("\"max\":2", "\"max\":0"),
            "settings[0].default" to slider.replace("\"default\":1", "\"default\":3"),
            "settings[0].default" to slider.replace("\"default\":1", "\"whole\":true,\"default\":0.5"),
            "settings[0].step" to slider.replace("\"max\"", "\"step\":0,\"max\""),
            "settings[0].uniform" to slider.replace(",\"uniform\":\"u_a\"", ""),
            "settings[0].uniform" to slider.replace("u_a", "gl_x"),
            "settings[0].define" to slider.replace("\"uniform\":\"u_a\"", "\"define\":\"A 1\\n#define B\""),
            "settings[0].constant" to slider.replace("\"uniform\":\"u_a\"", "\"constant\":-1"),
            "settings[0].default" to choice.replace("\"default\":\"x\"", "\"default\":\"y\""),
            "settings[0].options" to choice.replace(Regex("\\[.*]"), "[]"),
            "settings[0].options[0].value" to choice.replace("1, 2", "1, 2, 3, 4, 5"),
            "settings[0].options[0].value" to choice.replace("1, 2", "1f"),
            "settings[0].options[0].value" to choice.replace("uniform\":\"u_b", "define\":\"B").replace("1, 2", "1\\n#undef C"),
            "settings[0].set.z" to """{"type":"button","title":"T","set":{"z":1}}""",
            "settings[0].default" to """{"type":"color","id":"c","title":"C","default":"red","uniform":"u_c"}""",
            "settings[0].constant" to """{"type":"color","id":"c","title":"C","default":"#ff0000","constant":1}""",
        )
        wrongs.forEach { (place, row) -> refused(R.string.shader_error_field, place) { ShaderControl.parse(settings(row)) } }
        refused(R.string.shader_error_field, "settings[1].id") { ShaderControl.parse(settings(slider, slider)) }
        refused(R.string.shader_error_field, "settings[1].set.a") { ShaderControl.parse(settings(slider, """{"type":"button","title":"T","set":{"a":9}}""")) }
    }

    @Test
    fun knowsEveryKindOfSetting() {
        val mod = ShaderMod.parse(manifest, config)
        val byId = mod.values.associateBy { it.id }
        assertEquals("rain 20,300 0.5,0 7 ffffff80 summer".split(' '), listOf("weather", "haze", "wind", "seed", "glass", "season").map { byId.getValue(it).default })
        val weather = byId.getValue("weather") as ShaderControl.Checklist
        assertEquals(listOf("rain,snow", "-"), listOf(weather.of(listOf("snow", "rain")), weather.of(emptyList())))
        assertEquals(listOf(true, true, false, false, false), listOf("-", "rain,snow", "", "rain,rain", "hail").map(weather::fits))
        val haze = byId.getValue("haze") as ShaderControl.Pair
        assertEquals(listOf(true, false, false, false, false), listOf("0,500", "300,20", "0,501", "1", "1,2,").map(haze::fits))
        val wind = byId.getValue("wind") as ShaderControl.Pair
        assertTrue(wind.fits("1,-1"))
        assertEquals("-1,0.3", wind.at(-7.0, 0.32))
        val seed = byId.getValue("seed") as ShaderControl.Slider
        assertEquals(listOf("12", null, null, null), listOf(" 12 ", "1.5", "-1", "x").map(seed::typed))
        val glass = byId.getValue("glass")
        assertEquals(listOf(true, false), listOf("00000000", "000000").map(glass::fits))
    }

    @Test
    fun showsARowForTheSettingsItNames() {
        val mod = ShaderMod.parse(manifest, config)
        val group = mod.rows.first { it.control is ShaderControl.Group }
        val haze = (group.control as ShaderControl.Group).rows[2]

        fun shown(row: ShaderRow, values: String) = row.shown { ShaderSettings.value(mapOf(ShaderSettings.VALUES_KEY to values), mod, it) }
        assertTrue(shown(group, ""))
        assertFalse(shown(group, "warm-light/shadows false"))
        assertTrue(shown(haze, "warm-light/weather leaves,snow"))
        assertFalse(shown(haze, "warm-light/weather leaves"))
        assertFalse(shown(haze, "warm-light/weather -"))
    }

    @Test
    fun knowsThePresetTheSettingsAreAt() {
        val mod = ShaderMod.parse(manifest, config)
        val moods = mod.rows.last().control as ShaderControl.Presets
        assertEquals(mapOf("weather" to "rain,leaves", "wind" to "1,-1", "seed" to "8"), moods.options[1].set)
        assertEquals(-1, ShaderSettings.preset(emptyMap(), mod, moods))
        moods.options.forEachIndexed { index, mood -> assertEquals(index, ShaderSettings.preset(mapOf(ShaderSettings.VALUES_KEY to ShaderSettings.change(emptyMap(), mod, mood.set)[ShaderSettings.VALUES_KEY]!!), mod, moods)) }
    }

    @Test
    fun namesTheWrongPartOfTheOtherKinds() {
        val range = """{"type":"range","id":"r","title":"R","min":0,"max":2,"default":[0,1],"uniform":"u_r"}"""
        val list = """{"type":"checklist","id":"l","title":"L","default":["x"],"options":[{"id":"x","title":"X","define":"X"}]}"""
        val group = """{"type":"group","title":"G","settings":[$range]}"""
        val segments = (1..6).joinToString { """{"id":"$it","title":"X"}""" }
        val wrongs = listOf(
            "settings[0].default" to range.replace("[0,1]", "[1,0]"),
            "settings[0].default" to range.replace("[0,1]", "[0,1,2]"),
            "settings[0].default" to range.replace("[0,1]", "1"),
            "settings[0].constant" to range.replace("\"uniform\":\"u_r\"", "\"constant\":1"),
            "settings[0].default" to list.replace("[\"x\"]", "\"x\""),
            "settings[0].default" to list.replace("[\"x\"]", "[\"y\"]"),
            "settings[0].uniform" to list.replace(",\"define\":\"X\"", ""),
            "settings[0].options[0].define" to list.replace("\"define\":\"X\"", "\"define\":\"X(a)\""),
            "settings[0].settings" to """{"type":"group","title":"G"}""",
            "settings[0].settings[0].type" to """{"type":"group","title":"G","settings":[$group]}""",
            "settings[0].settings[1].id" to group.replace("[$range]", "[$range,$range]"),
            "settings[0].options" to """{"type":"segments","id":"s","title":"S","default":"1","uniform":"u_s","options":[$segments]}""",
            "settings[0].image" to """{"type":"image","image":"../x.png"}""",
            "settings[0].text" to """{"type":"text"}""",
            "settings[0].options" to """{"type":"presets","title":"P"}""",
            "settings[0].options[0].set.z" to """{"type":"presets","title":"P","options":[{"title":"A","set":{"z":1}}]}""",
            "settings[0].showIf.z" to """{"type":"divider","showIf":{"z":1}}""",
            "settings[0].showIf.r" to range.replace("}", ",\"showIf\":{\"r\":[[0,1]]}}"),
            "settings[0].default" to """{"type":"color","id":"c","title":"C","alpha":true,"default":"#ff0000","uniform":"u_c"}""",
        )
        wrongs.forEach { (place, row) -> refused(R.string.shader_error_field, place) { ShaderControl.parse("{\"settings\": [$row]}") } }
        assertEquals(2, ShaderControl.values(ShaderControl.parse("{\"settings\": [$group, $list]}")).size)
    }

    @Test
    fun keepsThePicturesOfThePage() = inTemporary { folder ->
        val mods = ShaderFolder(File(folder, GAME), GAME)
        val config = "config.json" to """{"settings":[{"type":"group","title":"G","settings":[{"type":"image","image":"images/a.png"}]}]}"""
        val zipped = zip(good, config, shader to "void main() {}", "images/a.png" to byteArrayOf(1, 2), "images/other.png" to byteArrayOf(3))
        val mod = mods.add(ByteArrayInputStream(zipped), ::decode)
        assertEquals(listOf<Byte>(1, 2), mods.image(mod, ShaderControl.images(mod.rows).single()).readBytes().toList())
        assertEquals(setOf("a.png"), File(folder, "shaders/$GAME/mods/${mod.id}/images").list()!!.toSet())
        refused(R.string.shader_error_include, "images/a.png") { read(good, config, shader to "void main() {}") }
    }

    @Test
    fun readsPasses() {
        val code = "void main() { robian_Color = vec4(1); }"
        fun pass(text: String) = read(good, "config.json" to config, "passes/a.glsl" to text).passes.single()
        val bare = pass(code)
        assertEquals(listOf(false, null, "rgba8", null), listOf(bare.world, bare.output, bare.format, bare.setting))
        val full = pass("// Blur\n//! at world\n//! output blur_1\n//! size 256 0.5\n//! format r16f\n//! mipmaps\n//! when weather rain snow\n$code")
        assertEquals(ShaderPass("passes/a.glsl", true, "blur_1", 256.0 to 0.5, "r16f", true, "weather" to listOf("rain", "snow"), "//robian-line passes/a.glsl 1\n// Blur\n\n\n\n\n\n\n$code\n//robian-line"), full)
        // By line: what is not known, twice, of no setting, or of the picture that has a size already.
        val wrongs = listOf(
            "//! at sky", "//! output a__b", "//! output 1a", "//! size 0", "//! size a", "//! size 1 1 1", "//! format rgba32f", "//! mipmaps yes", "//! when", "//! when nothing", "//! when tone loud",
            "//! wrap main", "//! size 0.5", "//! at world\n//! at world", "//! format r8", "//! mipmaps",
        )
        wrongs.forEach { refused(R.string.shader_error_line, "passes/a.glsl") { pass("$it\n$code") } }
        refused(R.string.shader_error_line, "passes/a.glsl") { pass("//! at world") }
        refused(R.string.shader_error_include, "lib/none.glsl") { pass("#include \"lib/none.glsl\"\n$code") }
        // A setting may be there for a pass alone.
        val switch = """{"settings":[{"type":"toggle","id":"glow","title":"Glow","default":true}]}"""
        assertEquals("glow", read(good, "config.json" to switch, "passes/a.glsl" to "//! when glow\n$code").passes.single().setting!!.first)
        refused(R.string.shader_error_field, "settings[0].uniform") { read(good, "config.json" to switch, "passes/a.glsl" to code) }
        inTemporary { folder ->
            val mods = ShaderFolder(File(folder, GAME), GAME)
            mods.add(ByteArrayInputStream(zip(good, "config.json" to switch, "passes/a.glsl" to "//! when glow\n$code")), ::decode)
            assertEquals(1, mods.list().size)
        }
        val glow = "//! output glow\n$code"
        refused(R.string.shader_error_line, "passes/b.glsl") { read(good, "passes/a.glsl" to glow, "passes/b.glsl" to glow) }
    }

    @Test
    fun readsTextures() {
        val shader = "gles/source/00c0ffee00c0ffee.fragment.glsl" to "void main() {}"
        fun textures(look: String, vararg files: Pair<String, Any>) = read("manifest.json" to bareManifest().replace("\"patches\": []", "\"textures\": $look"), shader, *files).textures
        val noise = "textures/noise.png" to "2x2 abcdefghABCDEFGH"
        val made = textures("""{"noise": {"wrap": "clamp", "filter": "nearest", "mipmaps": true}}""", noise, "textures/lut.webp" to "1x1 1234")
        assertEquals(listOf("lut" to ShaderTextureLook(), "noise" to ShaderTextureLook(clamp = true, nearest = true, mipmaps = true)), made.map { it.name to it.look })
        assertEquals("ABCDEFGHabcdefgh", String(made[1].upright))
        refused(R.string.shader_error_include, "textures/other") { textures("""{"other": {}}""", noise) }
        refused(R.string.shader_error_field, "textures.noise.wrap") { textures("""{"noise": {"wrap": "mirror"}}""", noise) }
        refused(R.string.shader_error_picture, "textures/noise.png") { textures("{}", "textures/noise.png" to "none") }
        refused(R.string.shader_error_file, "textures/a b.png") { textures("{}", "textures/a b.png" to "1x1 1234") }
        refused(R.string.shader_error_file, "textures/noise.webp") { textures("{}", noise, "textures/noise.webp" to "1x1 1234") }
        refused(R.string.shader_error_big) { textures("{}", *(1..3).map { "textures/t$it.png" to "1x1 " + "x".repeat(6 shl 20) }.toTypedArray(), *(4..6).map { "textures/t$it.png" to "1x1 " + "x".repeat(7 shl 20) }.toTypedArray()) }
    }

    @Test
    fun slidersStopAtTheirSteps() {
        val slider = ShaderMod.parse(manifest, config).rows[1].control as ShaderControl.Slider
        assertEquals(listOf("0", "0.35", "0.35", "1", "1"), listOf(0.0, 0.34, 0.3501, 0.99, 5.0).map(slider::at))
        assertEquals("1000000", ShaderControl.plain(1_000_000.0))
        assertEquals("0", ShaderControl.plain(-0.0000001))
    }

    private val shader = "gles/source/0123456789abcdef.vertex.glsl"
    private val module = "vulkan/spirv/0123456789abcdef.spv"
    private val bare = bareManifest()

    @Test
    fun takesShadersAndDocuments() {
        val made = read(
            "mod-main/" to "", "mod-main/README.md" to "Hello", "mod-main/LICENSE" to "MIT", "mod-main/docs/a.png" to byteArrayOf(0, 1), "mod-main/.gitignore" to "x", "mod-main/.github/workflows/x.yml" to "x",
            "mod-main/manifest.json" to "\uFEFF$bare", "mod-main/$shader" to "void main() {}", "mod-main/$module" to spirv(), "__MACOSX/mod-main/._x" to "x",
        )
        assertEquals(setOf("0123456789abcdef"), made.gles.keys)
        assertEquals(setOf("0123456789abcdef"), made.spirv.keys)
        // Windows makes such names.
        assertEquals(1, read("mod\\manifest.json" to bare, "mod\\${shader.replace('/', '\\')}" to "void main() {}").gles.size)
    }

    @Test
    fun refusesEverythingElse() {
        val good = "manifest.json" to bare
        val elf = byteArrayOf(0x7f, 'E'.code.toByte(), 'L'.code.toByte(), 'F'.code.toByte(), 0, 1, 2, 3)
        val native = R.string.shader_error_native
        val code = R.string.shader_error_code
        val file = R.string.shader_error_file
        refused(native, "lib/arm64-v8a/libx.so") { read(good, shader to "x", "lib/arm64-v8a/libx.so" to elf) }
        refused(native, "classes.dex") { read(good, shader to "x", "classes.dex" to "dex") }
        refused(native, "gles/source/libx.so.1") { read(good, "gles/source/libx.so.1" to elf) }
        refused(code, shader) { read(good, shader to elf) }
        refused(code, shader) { read(good, shader to byteArrayOf(0xc3.toByte(), 0x28)) }
        refused(code, shader) { read(good, shader to "") }
        refused(code, module) { read(good, module to elf) }
        refused(code, module) { read(good, module to spirv(200 shl 16 or 71)) }
        refused(code, module) { read(good, module to spirv(1 shl 16 or 71)) }
        refused(file, "gles/source/x.glsl") { read(good, "gles/source/x.glsl" to "x") }
        refused(file, "../../$shader") { read(good, "../../$shader" to "x") }
        refused(file, "lib/../a.glsl") { read(good, "lib/../a.glsl" to "x") }
        refused(file, "patches/a.txt.glsl.bin") { read(good, "patches/a.txt.glsl.bin" to "x") }
        refused(code, "lib/a.glsl") { read(good, "lib/a.glsl" to elf) }
        refused(R.string.shader_error_empty) { read(good, "lib/a.glsl" to "float x;") }
        refused(file, "data.bin") { read(good, "data.bin" to "x") }
        refused(R.string.shader_error_compiled, "gles/program_binary/0123456789abcdef.8740.bin") { read(good, shader to "x", "gles/program_binary/0123456789abcdef.8740.bin" to "x") }
        refused(R.string.shader_error_manifest) { read(shader to "x") }
        refused(R.string.shader_error_empty) { read(good) }
        refused(R.string.shader_error_package, "com.other.game") { read("manifest.json" to bare.replace(GAME, "com.other.game"), shader to "x") }
        refused(R.string.shader_error_zip) { readZip("no zip".toByteArray()) }
        val whole = zip(good, shader to (1..2000).joinToString("\n") { "// $it" })
        refused(R.string.shader_error_zip) { readZip(whole.copyOf(whole.size / 2)) }
        // A changed byte in the shader, which is most of the zip.
        val broken = whole.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        refused(R.string.shader_error_zip) { readZip(broken) }
        refused(R.string.shader_error_big) { read(good, shader to ByteArray(49 shl 20) { 'a'.code.toByte() }) }
    }

    // The engine names a shader with its own FNV-1a (engine/shader_hash.h).
    @Test
    fun hashesAsTheEngine() {
        assertEquals("14650fb0739d0383", ShaderHash.of(ByteArray(0)))
        assertEquals("3f2e01a44f236fd7", ShaderHash.of("void main() {}\n".toByteArray()))
        val start = Regex("kShaderHashStart = (\\d+)ull").find(SourceTree.text("engine/shader_hash.h"))!!.groupValues[1].toLong()
        assertEquals("%016x".format(start), ShaderHash.of(ByteArray(0)))
    }

    private fun inTemporary(run: (File) -> Unit) {
        val folder = File.createTempFile("shaders", null).also { it.delete() }
        try {
            run(folder)
        } finally {
            folder.deleteRecursively()
        }
    }

    // What Export gives can be edited and imported again whole: only the edited shaders are the mod's.
    @Test
    fun anEditedExportIsAMod() = inTemporary { folder ->
        val texts = listOf("void main() { /* a */ }", "void main() { /* b */ }").associateBy { "gles/source/${ShaderHash.of(it.toByteArray())}.fragment.glsl" }
        val binary = "gles/program_binary/${ShaderHash.of("driver".toByteArray())}.8740.bin"
        (texts + (binary to "driver") + ("index.tsv" to "time\tapi\n1\tgles\n") + ("gles/source/0123456789abcdef.vertex.glsl.tmp" to "half") + ("notes.txt" to "x")).forEach { (path, text) ->
            File(folder, path).also { it.parentFile!!.mkdirs() }.writeText(text)
        }
        val capture = ShaderCapture(GAME, listOf(LocalCaptured(folder), LocalCaptured(folder)))
        assertEquals(3, capture.files().size)
        val out = ByteArrayOutputStream()
        assertEquals(3, capture.export(out))
        val exported = HashMap<String, ByteArray>()
        ZipInputStream(ByteArrayInputStream(out.toByteArray())).use { zip -> generateSequence { zip.nextEntry }.forEach { exported[it.name] = zip.readBytes() } }
        assertEquals(texts.keys + binary + setOf("index.tsv", "manifest.json"), exported.keys)
        assertEquals("time\tapi\n1\tgles\n", String(exported.getValue("index.tsv")))
        refused(R.string.shader_error_empty) { readZip(out.toByteArray()) }
        val edited = texts.keys.first()
        exported[edited] = "void main() { /* mine */ }".toByteArray()
        val made = read(*exported.map { it.key to it.value }.toTypedArray())
        assertEquals("my-mod", made.mod.id)
        assertEquals(setOf(edited.substringAfterLast('/').substringBefore('.')), made.gles.keys)
        capture.clear()
        // The game may be running, and goes on with these.
        assertEquals(setOf("gles", "gles/source", "gles/program_binary", "index.tsv"), folder.walk().drop(1).map { it.relativeTo(folder).invariantSeparatorsPath }.toSet())
        assertEquals("time\tapi\n", File(folder, "index.tsv").readText())
        refused(R.string.shader_error_nothing) { capture.export(ByteArrayOutputStream()) }
    }

    @Test
    fun keepsTheModsOfAGame() = inTemporary { folder ->
        val mods = ShaderFolder(File(folder, GAME), GAME)
        assertEquals(emptyList<ShaderMod>(), mods.list())
        fun add(id: String, name: String, config: String? = null) {
            val text = bare.replace("warm-light", id).replace("Warm light", name)
            mods.add(ByteArrayInputStream(zip(*listOfNotNull("manifest.json" to text, config?.let { "config.json" to it }, shader to "void main() {}").toTypedArray())), ::decode)
        }
        add("b", "beta", config)
        add("a", "Alpha")
        assertEquals(listOf("a", "b"), mods.list().map { it.id })
        assertTrue(File(folder, "shaders/$GAME/plans/b").readText().startsWith("robian-shader-mod 1\nid b\n"))
        // Another version, without settings now.
        add("b", "zeta")
        assertEquals(listOf("Alpha", "zeta"), mods.list().map { it.name })
        assertTrue(mods.list().all { it.rows.isEmpty() })
        // A refused one leaves the old one as it was.
        refused(R.string.shader_error_field) { add("b", "") }
        assertEquals(2, mods.list().size)
        File(folder, "shaders/$GAME/mods/a/manifest.json").writeText("{")
        assertEquals(listOf("b"), mods.list().map { it.id })
        mods.remove("b")
        assertEquals(emptyList<ShaderMod>(), mods.list())
        assertEquals(listOf("a"), File(folder, "shaders/$GAME/plans").list()!!.toList())
    }

    @Test
    fun keepsTheSettingsOfTheMods() {
        val mod = ShaderMod.parse(manifest, config)
        val (warmth, fog) = mod.values
        var settings = emptyMap<String, String>()
        fun save(changes: Map<String, String?>) {
            settings = settings.toMutableMap().also { next -> changes.forEach { (key, value) -> if (value == null) next.remove(key) else next[key] = value } }
        }
        save(ShaderSettings.turn(settings, "b", true))
        save(ShaderSettings.turn(settings, "a", true))
        save(ShaderSettings.turn(settings, "b", true))
        assertEquals("a;b", settings[ShaderSettings.MODS_KEY])
        save(ShaderSettings.change(settings, mod, mapOf("warmth" to "0.1", "fog" to "101830")))
        assertEquals("warm-light/warmth 0.1;warm-light/fog 101830", settings[ShaderSettings.VALUES_KEY])
        assertEquals("0.1", ShaderSettings.value(settings, mod, warmth))
        save(ShaderSettings.change(settings, mod, mapOf("warmth" to "0.5")))
        assertEquals("warm-light/fog 101830", settings[ShaderSettings.VALUES_KEY])
        assertEquals("0.5", ShaderSettings.value(settings, mod, warmth))
        // A value another version of the mod had.
        assertEquals("c0d0ff", ShaderSettings.value(mapOf(ShaderSettings.VALUES_KEY to "warm-light/fog no"), mod, fog))
        save(ShaderSettings.turn(settings, "a", false))
        save(ShaderSettings.remove(settings + (ShaderSettings.VALUES_KEY to "warm-light/fog 101830;warm-light2/x 1"), "warm-light"))
        assertEquals(mapOf(ShaderSettings.MODS_KEY to "b", ShaderSettings.VALUES_KEY to "warm-light2/x 1"), settings)
        save(ShaderSettings.remove(settings, "b"))
        assertFalse(ShaderSettings.MODS_KEY in settings)
    }
}
