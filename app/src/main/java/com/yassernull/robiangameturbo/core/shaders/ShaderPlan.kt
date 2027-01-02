// The file the engine reads of a mod (engine/shadermods/README.md): text, with sized blocks for code
package com.yassernull.robiangameturbo.core.shaders

import java.io.ByteArrayOutputStream
import java.io.OutputStream

internal object ShaderPlan {
    fun write(shaders: ShaderPackage, to: OutputStream) = Writer(to).run {
        line("robian-shader-mod 1")
        line("id ${shaders.mod.id}")
        shaders.mod.values.forEach(::setting)
        shaders.gles.forEach { (hash, bytes) -> block("gles $hash", bytes) }
        shaders.spirv.forEach { (hash, bytes) -> block("spirv $hash", bytes) }
        shaders.mod.patches.forEach(::patch)
        shaders.files.forEach(::file)
        shaders.textures.forEach(::texture)
        shaders.passes.forEach(::pass)
        line("end")
    }

    fun bytes(shaders: ShaderPackage): ByteArray = ByteArrayOutputStream().also { write(shaders, it) }.toByteArray()

    private class Writer(private val out: OutputStream) {
        fun line(text: String) = out.write("$text\n".toByteArray())

        fun block(head: String, bytes: ByteArray) {
            line("$head ${bytes.size}")
            out.write(bytes)
            line("")
        }

        fun setting(control: ShaderControl.Value) {
            val kind = when (control) {
                is ShaderControl.Toggle -> "toggle ${control.default} 0 1"
                is ShaderControl.Slider -> "${if (control.whole) "int" else "float"} ${control.default} ${ShaderControl.plain(control.min)} ${ShaderControl.plain(control.max)}"
                is ShaderControl.Dropdown -> "choice ${control.default} 0 0"
                is ShaderControl.Color -> "color ${control.default} 0 0"
                is ShaderControl.Pair -> "vector ${control.default} ${ShaderControl.plain(control.min)} ${ShaderControl.plain(control.max)}"
                is ShaderControl.Checklist -> "flags ${control.default} 0 0"
            }
            line("setting ${control.id} $kind")
            if (control is ShaderControl.Dropdown) control.options.forEach { block("choice ${control.id} ${it.id}", it.value.toByteArray()) }
            if (control is ShaderControl.Checklist) control.options.forEach { block("choice ${control.id} ${it.id}", it.define.orEmpty().toByteArray()) }
            control.target.uniform?.let { line("uniform ${control.id} $it") }
            control.target.define?.let { block("define ${control.id}", it.toByteArray()) }
            control.target.constant?.let { line("constant ${control.id} $it") }
        }

        fun file(file: ShaderFile) {
            block("file ${file.stage}", file.name.toByteArray())
            file.contains.forEach { block("contains", it.toByteArray()) }
            file.without.forEach { block("without", it.toByteArray()) }
            file.edits.forEach { edit ->
                val at = edit.at?.toByteArray()
                val text = edit.text.toByteArray()
                // Both sizes first, then the blocks.
                line(listOfNotNull(edit.kind, at?.size, text.size).joinToString(" "))
                listOfNotNull(at, text).forEach {
                    out.write(it)
                    line("")
                }
            }
        }

        fun texture(texture: ShaderTexture) {
            val look = texture.look
            val how = "${if (look.clamp) "clamp" else "repeat"} ${if (look.nearest) "nearest" else "linear"} ${if (look.mipmaps) 1 else 0}"
            block("texture ${texture.name} ${texture.picture.width} ${texture.picture.height} $how", texture.upright)
        }

        fun pass(pass: ShaderPass) {
            block("pass", pass.name.toByteArray())
            line(listOfNotNull("draws", if (pass.world) "world" else "frame", pass.output).joinToString(" "))
            line("size ${ShaderControl.plain(pass.size.first)} ${ShaderControl.plain(pass.size.second)} ${pass.format} ${if (pass.mipmaps) 1 else 0}")
            pass.setting?.let { (id, values) -> line((listOf("when", id) + values).joinToString(" ")) }
            block("code", pass.text.toByteArray())
        }

        // The engine takes the \r out of a shader before it looks for a patch's text.
        fun patch(patch: ShaderPatch) {
            line("patch ${patch.stage} ${patch.contains.size} ${patch.replace.size}")
            (patch.contains + patch.replace.flatMap { listOf(it.first, it.second) }).forEach { block("text", it.replace("\r", "").toByteArray()) }
        }
    }
}
