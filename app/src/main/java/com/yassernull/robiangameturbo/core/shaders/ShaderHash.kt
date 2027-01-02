package com.yassernull.robiangameturbo.core.shaders

/** The name the engine gives a shader (engine/shader_hash.h): FNV-1a with a start of its own. */
internal class ShaderHash {
    private var hash = 1469598103934665603L

    fun add(bytes: ByteArray, count: Int = bytes.size) {
        var next = hash
        for (i in 0 until count) next = (next xor (bytes[i].toLong() and 0xff)) * 1099511628211L
        hash = next
    }

    override fun toString() = String.format(java.util.Locale.ROOT, "%016x", hash)

    companion object {
        fun of(bytes: ByteArray): String = ShaderHash().apply { add(bytes) }.toString()
    }
}
