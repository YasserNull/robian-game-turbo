// Edits a compiled AndroidManifest.xml in place, without decoding resources. The same as tools/apk_patch/axml.py
package com.yassernull.robiangameturbo.core.patch

import com.yassernull.robiangameturbo.R
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val NONE = -1
private const val STRING_POOL = 0x0001
private const val XML = 0x0003
private const val RESOURCE_MAP = 0x0180
private const val START_NAMESPACE = 0x0100
private const val END_NAMESPACE = 0x0101
private const val START = 0x0102
private const val END = 0x0103
private const val TEXT = 0x0104
private const val UTF8 = 1 shl 8
private const val REFERENCE = 0x01
private const val STRING = 0x03
private const val INT = 0x10
private const val BOOL = 0x12
private const val ATTRIBUTE_SIZE = 20
private const val ANDROID_NAMESPACE = "http://schemas.android.com/apk/res/android"

// Attribute names Android finds by resource id.
private val IDS = mapOf(
    "theme" to 0x01010000,
    "name" to 0x01010003,
    "hasCode" to 0x0101000C,
    "exported" to 0x01010010,
    "process" to 0x01010011,
    "authorities" to 0x01010018,
    "initOrder" to 0x0101001A,
    "value" to 0x01010024,
    "minSdkVersion" to 0x0101020C,
    "appComponentFactory" to 0x0101057A,
    "isSplitRequired" to 0x01010591,
    "requiredSplitTypes" to 0x0101064E,
)
private val NAMES = IDS.entries.associate { (name, id) -> id to name }

private fun buffer(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
private fun ByteBuffer.u8(at: Int) = get(at).toInt() and 0xFF
private fun ByteBuffer.u16(at: Int) = getShort(at).toInt() and 0xFFFF

/** A value that is the [id] of a resource. */
internal class Reference(val id: Int)

internal class BinaryManifest(raw: ByteArray) {
    private class Node(val kind: Int, bytes: ByteArray) {
        var data: ByteBuffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

        fun attributes(): List<Int> {
            val start = data.u16(24)
            val size = data.u16(26)
            return List(data.u16(28)) { 16 + start + it * size }
        }
    }

    // Strings stay in their stored form, so none of them changes.
    private val strings = mutableListOf<ByteArray>()
    private val ids = mutableListOf<Int>()
    private val nodes = mutableListOf<Node>()
    private var utf8 = false

    init {
        try {
            read(ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN), raw)
            elements()
        } catch (_: IndexOutOfBoundsException) {
            throw PatchException(R.string.patch_error_manifest)
        }
    }

    private fun read(all: ByteBuffer, raw: ByteArray) {
        val size = all.getInt(4)
        if (all.u16(0) != XML || size > raw.size) throw PatchException(R.string.patch_error_manifest)
        var at = all.u16(2)
        while (at < size) {
            val length = all.getInt(at + 4)
            if (length < 8 || length > size - at) throw PatchException(R.string.patch_error_manifest)
            val chunk = raw.copyOfRange(at, at + length)
            when (val kind = all.u16(at)) {
                STRING_POOL -> readStrings(chunk)
                RESOURCE_MAP -> for (index in 0 until (length - 8) / 4) ids += all.getInt(at + 8 + 4 * index)
                else -> nodes += Node(kind, chunk)
            }
            at += length
        }
    }

    private fun readStrings(chunk: ByteArray) {
        val data = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN)
        // Styled strings are not written, and no manifest needs them.
        if (data.getInt(12) != 0) throw PatchException(R.string.patch_error_manifest)
        utf8 = data.getInt(16) and UTF8 != 0
        val header = data.u16(2)
        val start = data.getInt(20)
        repeat(data.getInt(8)) { index ->
            var at = start + data.getInt(header + 4 * index)
            var length = 0
            if (utf8) {
                // The length in characters, then in bytes.
                repeat(2) {
                    length = data.u8(at++)
                    if (length and 0x80 != 0) length = (length and 0x7F shl 8) or data.u8(at++)
                }
            } else {
                length = data.u16(at)
                at += 2
                if (length and 0x8000 != 0) {
                    length = (length and 0x7FFF shl 16) or data.u16(at)
                    at += 2
                }
                length *= 2
            }
            if (at + length > chunk.size) throw IndexOutOfBoundsException()
            strings += chunk.copyOfRange(at, at + length)
        }
    }

    private fun text(index: Int): String = if (index == NONE) "" else String(strings[index], if (utf8) Charsets.UTF_8 else Charsets.UTF_16LE)

    // Counted, not decoded: characters beyond U+FFFF may be stored as surrogate pairs, which Java does not read.
    private fun utf16Length(utf8: ByteArray) = utf8.sumOf { byte ->
        val value = byte.toInt() and 0xFF
        when {
            value and 0xC0 == 0x80 -> 0
            value >= 0xF0 -> 2
            else -> 1
        }
    }

    private fun encode(value: String) = value.toByteArray(if (utf8) Charsets.UTF_8 else Charsets.UTF_16LE)

    /** The index of a plain string, added if missing. */
    private fun string(value: String): Int {
        val encoded = encode(value)
        for (index in ids.size until strings.size) if (strings[index].contentEquals(encoded)) return index
        strings += encoded
        return strings.lastIndex
    }

    /** The index of an attribute's name; new ones go behind the other names with an id. */
    private fun attributeName(name: String): Int {
        val id = IDS.getValue(name)
        ids.indexOf(id).let { if (it >= 0) return it }
        val at = ids.size
        strings.add(at, encode(name))
        ids += id
        nodes.forEach { shift(it, at) }
        return at
    }

    /** Moves the string indexes of [node] from [first] on up by one. */
    private fun shift(node: Node, first: Int) {
        val places = mutableListOf(12) // the comment
        when (node.kind) {
            START_NAMESPACE, END_NAMESPACE, START, END -> places += listOf(16, 20)

            TEXT -> {
                places += 16
                if (node.data.u8(27) == STRING) places += 28
            }
        }
        if (node.kind == START) {
            for (at in node.attributes()) {
                places += listOf(at, at + 4, at + 8)
                if (node.data.u8(at + 15) == STRING) places += at + 16
            }
        }
        for (at in places) {
            val value = node.data.getInt(at)
            if (value != NONE && value >= first) node.data.putInt(at, value + 1)
        }
    }

    /** The position of every element, and the names on the way to it. */
    fun elements(): List<Pair<Int, String>> {
        val path = mutableListOf<String>()
        val found = mutableListOf<Pair<Int, String>>()
        nodes.forEachIndexed { position, node ->
            when (node.kind) {
                START -> {
                    path += text(node.data.getInt(20))
                    found += position to path.joinToString("/")
                }

                END -> path.removeAt(path.lastIndex)
            }
        }
        return found
    }

    fun all(path: String): List<Int> = elements().filter { it.second == path }.map { it.first }

    fun first(path: String): Int? = all(path).firstOrNull()

    /** Where an attribute is in its element, by resource id or by plain name. */
    private fun attribute(node: Node, name: String): Int? = node.attributes().firstOrNull { at ->
        val index = node.data.getInt(at + 4)
        val known = ids.getOrNull(index)?.let(NAMES::get)
        known == name || (known == null && name !in IDS && text(index) == name)
    }

    /** The attribute's text, or its number; null when the element does not have it. */
    fun value(position: Int, name: String): Any? {
        val node = nodes[position]
        val at = attribute(node, name) ?: return null
        val data = node.data.getInt(at + 16)
        return if (node.data.u8(at + 15) == STRING) text(data) else data
    }

    fun textOf(position: Int, name: String): String = value(position, name) as? String ?: ""

    private fun endOf(position: Int): Int {
        var depth = 0
        for (at in position until nodes.size) {
            when (nodes[at].kind) {
                START -> depth++
                END -> depth--
            }
            if (depth == 0) return at
        }
        throw PatchException(R.string.patch_error_manifest)
    }

    private fun ByteBuffer.putAttribute(namespace: Int, key: Int, raw: Int, kind: Int, data: Int) {
        putInt(namespace).putInt(key).putInt(raw).putShort(8).put(0).put(kind.toByte()).putInt(data)
    }

    /** Adds an element at the end of [parent]; a value is a text, a number, a boolean or a [Reference]. */
    fun addElement(parent: Int, name: String, attributes: Map<String, Any>) {
        val ordered = attributes.entries.sortedBy { IDS.getValue(it.key) }
        // Names first: adding one moves the plain strings.
        ordered.forEach { attributeName(it.key) }
        val namespace = string(ANDROID_NAMESPACE)
        val tag = string(name)
        val line = nodes[parent].data.getInt(8)
        val size = 36 + ATTRIBUTE_SIZE * ordered.size
        val start = buffer(size)
        start.putShort(START.toShort()).putShort(16).putInt(size).putInt(line).putInt(NONE).putInt(NONE).putInt(tag)
        start.putShort(ATTRIBUTE_SIZE.toShort()).putShort(ATTRIBUTE_SIZE.toShort()).putShort(ordered.size.toShort()).putShort(0).putShort(0).putShort(0)
        for ((key, value) in ordered) {
            when (value) {
                is Boolean -> start.putAttribute(namespace, attributeName(key), NONE, BOOL, if (value) NONE else 0)
                is Reference -> start.putAttribute(namespace, attributeName(key), NONE, REFERENCE, value.id)
                is Int -> start.putAttribute(namespace, attributeName(key), NONE, INT, value)
                else -> string(value as String).let { start.putAttribute(namespace, attributeName(key), it, STRING, it) }
            }
        }
        val end = buffer(24).putShort(END.toShort()).putShort(16).putInt(24).putInt(line).putInt(NONE).putInt(NONE).putInt(tag)
        nodes.addAll(endOf(parent), listOf(Node(START, start.array()), Node(END, end.array())))
    }

    /** Gives an attribute with a resource id this text, in the place of its old value. */
    fun setText(position: Int, name: String, value: String) {
        val key = attributeName(name)
        val namespace = string(ANDROID_NAMESPACE)
        val text = string(value)
        val entry = buffer(ATTRIBUTE_SIZE).apply { putAttribute(namespace, key, text, STRING, text) }.array()
        val node = nodes[position]
        attribute(node, name)?.let { at ->
            entry.copyInto(node.data.array(), at)
            return
        }
        val old = node.data
        val start = old.u16(24)
        val count = old.u16(28)
        if (old.u16(26) != ATTRIBUTE_SIZE) throw PatchException(R.string.patch_error_manifest)
        // Android searches them by id, so they stay in that order; those without one come last.
        val after = node.attributes().firstOrNull { at -> ids.getOrNull(old.getInt(at + 4)).let { it == null || it.toUInt() > IDS.getValue(name).toUInt() } }
        val at = after ?: (16 + start + ATTRIBUTE_SIZE * count)
        val place = (at - 16 - start) / ATTRIBUTE_SIZE
        val bytes = old.array()
        node.data = ByteBuffer.wrap(bytes.copyOfRange(0, at) + entry + bytes.copyOfRange(at, bytes.size)).order(ByteOrder.LITTLE_ENDIAN)
        node.data.putInt(4, bytes.size + ATTRIBUTE_SIZE).putShort(28, (count + 1).toShort())
        // The id, class and style attributes are named by their place, counted from one.
        for (special in listOf(30, 32, 34)) {
            val index = old.u16(special)
            if (index > place) node.data.putShort(special, (index + 1).toShort())
        }
    }

    /** Turns a false boolean attribute true. */
    fun setTrue(position: Int, name: String) {
        val node = nodes[position]
        val at = attribute(node, name) ?: return
        if (node.data.u8(at + 15) == BOOL) node.data.putInt(at + 16, NONE).putInt(at + 8, NONE)
    }

    fun pack(): ByteArray {
        val data = ByteArrayOutputStream()
        fun short(value: Int) {
            data.write(value and 0xFF)
            data.write(value shr 8 and 0xFF)
        }
        val offsets = strings.map { value ->
            data.size().also {
                if (utf8) {
                    for (size in listOf(utf16Length(value), value.size)) {
                        if (size >= 0x80) data.write(0x80 or (size shr 8))
                        data.write(size and 0xFF)
                    }
                    data.write(value)
                    data.write(0)
                } else {
                    val units = value.size / 2
                    if (units >= 0x8000) short(0x8000 or (units shr 16))
                    short(units and 0xFFFF)
                    data.write(value)
                    short(0)
                }
            }
        }
        while (data.size() % 4 != 0) data.write(0)
        val start = 28 + 4 * offsets.size
        val poolSize = start + data.size()
        val idsSize = 8 + 4 * ids.size
        val size = 8 + poolSize + idsSize + nodes.sumOf { it.data.capacity() }
        val out = buffer(size).putShort(XML.toShort()).putShort(8).putInt(size)
        out.putShort(STRING_POOL.toShort()).putShort(28).putInt(poolSize).putInt(offsets.size).putInt(0).putInt(if (utf8) UTF8 else 0).putInt(start).putInt(0)
        offsets.forEach(out::putInt)
        out.put(data.toByteArray())
        out.putShort(RESOURCE_MAP.toShort()).putShort(8).putInt(idsSize)
        ids.forEach(out::putInt)
        nodes.forEach { out.put(it.data.array()) }
        return out.array()
    }
}
