// The floating menu's windows through a recording, kept for a screen recording that cannot see them
package com.yassernull.robiangameturbo.core.recorder

import android.graphics.Bitmap
import android.util.Log
import java.io.BufferedOutputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Over the game, the floating menu's windows are left out of screen copies, so that the frames shown
 * over the game do not hold a late picture of them (OverGameService). Android leaves them out of
 * the screen's recording as well, so this file keeps them for it: each window's picture whenever it
 * changes, and where it is at each frame of the phone's screen, on System.nanoTime. ScreenComposer
 * draws them over the video where they were.
 *
 * Records, after the header: a screen size, a picture (its pixels as a Bitmap holds them, RGBA with
 * alpha premultiplied, deflated), a place, or a window gone from the screen.
 */
internal object MenuTrack {
    const val FILE = "menu"
    private const val TAG = "MenuTrack"
    private const val MAGIC = 0x4d454e55 // "MENU"
    private const val VERSION = 1
    private const val SCREEN = 1
    private const val PICTURE = 2
    private const val PLACE = 3
    private const val GONE = 4

    /** Where a window is at [ns], in the screen's pixels; [blur] and [corner] are its backdrop's. */
    class Place(
        val ns: Long,
        val x: Int,
        val y: Int,
        val alpha: Float,
        val blur: Float,
        val corner: Float,
        val gone: Boolean = false,
    ) {
        fun sameAs(other: Place?): Boolean =
            other != null && !other.gone && other.x == x && other.y == y && other.alpha == alpha && other.blur == blur && other.corner == corner
    }

    /** A picture of a window from [ns] on, its pixels at [offset] in the file. */
    class Picture(val ns: Long, val width: Int, val height: Int, val offset: Long, val length: Int)

    class Window(val id: Int) {
        val places = ArrayList<Place>()
        val pictures = ArrayList<Picture>()
    }

    class Screen(val ns: Long, val width: Int, val height: Int)

    class Track(private val file: File, val screens: List<Screen>, val windows: List<Window>) {
        private var reader: RandomAccessFile? = null

        /** [picture]'s pixels, RGBA premultiplied, top row first; null when they cannot be read. */
        fun pixels(picture: Picture): ByteBuffer? = runCatching {
            val input = reader ?: RandomAccessFile(file, "r").also { reader = it }
            val packed = ByteArray(picture.length)
            input.seek(picture.offset)
            input.readFully(packed)
            val inflater = Inflater()
            try {
                inflater.setInput(packed)
                val pixels = ByteArray(picture.width * picture.height * 4)
                var at = 0
                while (at < pixels.size && !inflater.finished()) {
                    val got = inflater.inflate(pixels, at, pixels.size - at)
                    if (got == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                    at += got
                }
                check(at == pixels.size) { "picture cut short" }
                ByteBuffer.allocateDirect(pixels.size).put(pixels).also { it.rewind() }
            } finally {
                inflater.end()
            }
        }.onFailure { Log.w(TAG, "A picture of the menu could not be read", it) }.getOrNull()

        fun close() {
            runCatching { reader?.close() }
            reader = null
        }
    }

    /**
     * Writes a track, in order, on a thread of its own: a caller never waits for the file. A picture
     * like the window's last one is not written again.
     */
    class Writer(private val file: File) {
        private val work = Executors.newSingleThreadExecutor()
        private val out: DataOutputStream
        private val last = HashMap<Int, Bitmap>()
        private val deflater = Deflater(Deflater.BEST_SPEED)
        private var broken = false

        init {
            file.parentFile?.mkdirs()
            out = DataOutputStream(BufferedOutputStream(FileOutputStream(file), 1 shl 16))
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
        }

        fun screen(ns: Long, width: Int, height: Int) = record {
            writeByte(SCREEN)
            writeLong(ns)
            writeInt(width)
            writeInt(height)
        }

        fun place(id: Int, place: Place) = record {
            writeByte(PLACE)
            writeInt(id)
            writeLong(place.ns)
            writeInt(place.x)
            writeInt(place.y)
            writeFloat(place.alpha)
            writeFloat(place.blur)
            writeFloat(place.corner)
        }

        fun gone(id: Int, ns: Long) = record {
            writeByte(GONE)
            writeInt(id)
            writeLong(ns)
        }

        /** [bitmap] is the writer's from now; [done] runs once it is written or left out. */
        fun picture(id: Int, ns: Long, bitmap: Bitmap, done: () -> Unit) {
            work.execute {
                try {
                    val before = last[id]
                    if (before != null && before.sameAs(bitmap)) {
                        bitmap.recycle()
                        return@execute
                    }
                    val pixels = ByteBuffer.allocate(bitmap.byteCount)
                    bitmap.copyPixelsToBuffer(pixels)
                    deflater.reset()
                    deflater.setInput(pixels.array(), 0, pixels.position())
                    deflater.finish()
                    val packed = java.io.ByteArrayOutputStream(pixels.position() / 4)
                    val chunk = ByteArray(1 shl 16)
                    while (!deflater.finished()) packed.write(chunk, 0, deflater.deflate(chunk))
                    if (!broken) {
                        runCatching {
                            out.writeByte(PICTURE)
                            out.writeInt(id)
                            out.writeLong(ns)
                            out.writeInt(bitmap.width)
                            out.writeInt(bitmap.height)
                            out.writeInt(packed.size())
                            packed.writeTo(out)
                        }.onFailure(::fail)
                    }
                    before?.recycle()
                    last[id] = bitmap
                } finally {
                    done()
                }
            }
        }

        /** Whatever is queued is written, then the file closes. */
        fun close() {
            work.execute {
                runCatching { out.close() }.onFailure { Log.w(TAG, "The menu's track did not close", it) }
                runCatching { done(file).createNewFile() }
                last.values.forEach(Bitmap::recycle)
                last.clear()
                deflater.end()
            }
            work.shutdown()
        }

        private fun record(write: DataOutputStream.() -> Unit) {
            work.execute { if (!broken) runCatching { out.write() }.onFailure(::fail) }
        }

        private fun fail(error: Throwable) {
            broken = true
            Log.w(TAG, "The menu's track could not be written", error)
        }
    }

    /** Made once [file] is closed and whole. */
    fun done(file: File): File = File(file.parentFile, file.name + ".done")

    /** Waits up to [waitMs] for [file] to be closed, if a track was started in it. */
    fun awaitDone(file: File, waitMs: Long) {
        if (!file.isFile) return
        val until = System.currentTimeMillis() + waitMs
        while (!done(file).isFile && System.currentTimeMillis() < until) Thread.sleep(50)
    }

    /** The track in [file], null when there is none; a record cut short at its end is left out. */
    fun read(file: File): Track? {
        if (!file.isFile || file.length() < 8) return null
        val screens = ArrayList<Screen>()
        val windows = LinkedHashMap<Int, Window>()
        return runCatching {
            RandomAccessFile(file, "r").use { input ->
                if (input.readInt() != MAGIC || input.readInt() != VERSION) return null
                try {
                    while (true) {
                        when (input.readByte().toInt()) {
                            SCREEN -> screens += Screen(input.readLong(), input.readInt(), input.readInt())
                            PLACE -> {
                                val id = input.readInt()
                                val place = Place(input.readLong(), input.readInt(), input.readInt(), input.readFloat(), input.readFloat(), input.readFloat())
                                windows.getOrPut(id) { Window(id) }.places += place
                            }
                            GONE -> {
                                val id = input.readInt()
                                windows.getOrPut(id) { Window(id) }.places += Place(input.readLong(), 0, 0, 0f, 0f, 0f, gone = true)
                            }
                            PICTURE -> {
                                val id = input.readInt()
                                val ns = input.readLong()
                                val width = input.readInt()
                                val height = input.readInt()
                                val length = input.readInt()
                                val offset = input.filePointer
                                if (offset + length > input.length()) break
                                input.seek(offset + length)
                                if (width > 0 && height > 0) windows.getOrPut(id) { Window(id) }.pictures += Picture(ns, width, height, offset, length)
                            }
                            else -> break
                        }
                    }
                } catch (_: EOFException) {
                    // The last record was being written when the recording stopped.
                }
            }
            val shown = windows.values.filter { it.pictures.isNotEmpty() && it.places.isNotEmpty() }
            if (shown.isEmpty() || screens.isEmpty()) null else Track(file, screens, shown)
        }.onFailure { Log.w(TAG, "The menu's track could not be read", it) }.getOrNull()
    }
}
