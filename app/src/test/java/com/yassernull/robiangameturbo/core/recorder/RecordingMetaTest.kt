// The engine's times of a game laid on the screen's recording's clock
package com.yassernull.robiangameturbo.core.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.nio.file.Files

class RecordingMetaTest {
    private fun meta(startNs: Long, vararg pauses: Pair<Long, Long>): RecordingMeta {
        val folder = Files.createTempDirectory("meta").toFile()
        File(folder, RecordingFiles.META).writeText("start_ns=$startNs\n" + pauses.joinToString("") { "pause=${it.first} ${it.second}\n" })
        return RecordingMeta.read(folder).also { folder.deleteRecursively() }
    }

    @Test
    fun startsLaterMoveForward() {
        // The engine started 250 ms after the screen.
        assertEquals(1_250_000L, meta(1_250_000_000L).timeOn(meta(1_000_000_000L), 1_000_000L))
        assertNull(meta(1_000_000_000L).timeOn(meta(1_250_000_000L), 100_000L))
    }

    @Test
    fun pausesOfEitherAreLeftOut() {
        val screen = meta(0L, 2_000_000L to 3_000_000L)
        val engine = meta(0L, 2_100_000L to 3_100_000L)
        // Before the pauses: the same time.
        assertEquals(1_000_000L, engine.timeOn(screen, 1_000_000L))
        // In the engine's time 2.5 s is 3.5 s since the start, 2.5 s on the screen's.
        assertEquals(2_500_000L, engine.timeOn(screen, 2_500_000L))
        // In the screen's pause: no place on its clock.
        assertNull(meta(0L).timeOn(screen, 2_500_000L))
    }
}
