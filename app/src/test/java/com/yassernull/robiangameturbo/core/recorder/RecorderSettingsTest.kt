package com.yassernull.robiangameturbo.core.recorder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecorderSettingsTest {
    @Test
    fun captureFps() {
        assertEquals(0, RecorderSettings.captureFps(null))
        assertEquals(0, RecorderSettings.captureFps("all"))
        assertEquals(0, RecorderSettings.captureFps("-5"))
        assertEquals(0, RecorderSettings.captureFps("x"))
        assertEquals(240, RecorderSettings.captureFps("240"))
        assertEquals(1000, RecorderSettings.captureFps("5000"))
    }

    @Test
    fun resolution() {
        assertEquals(0, RecorderSettings.resolution(null))
        assertEquals(0, RecorderSettings.resolution("game"))
        assertEquals(1080, RecorderSettings.resolution("1080"))
        assertEquals(0, RecorderSettings.resolution("20"))
        assertEquals(-70, RecorderSettings.resolution("70%"))
        assertEquals(-10, RecorderSettings.resolution("2%"))
        assertEquals(-100, RecorderSettings.resolution("300 %"))
        assertEquals(0, RecorderSettings.resolution("a%"))
    }

    @Test
    fun choicesFallBackToTheirDefaults() {
        assertEquals(RecorderSettings.HEVC, RecorderSettings.codec("vp9"))
        assertEquals(RecorderSettings.AVC, RecorderSettings.codec("avc"))
        assertEquals(RecorderSettings.VBR, RecorderSettings.bitrateMode(null))
        assertEquals(RecorderSettings.INTERNAL, RecorderSettings.audio("loud"))
        assertEquals(RecorderSettings.BOTH, RecorderSettings.audio("both"))
        assertEquals(RecorderSettings.MIX, RecorderSettings.audioTracks(""))
        assertEquals(192, RecorderSettings.audioBitrateKbps("100"))
        assertEquals(320, RecorderSettings.audioBitrateKbps("320"))
        assertEquals(48000, RecorderSettings.sampleRate("22050"))
        assertEquals(1, RecorderSettings.channels("mono"))
        assertEquals(2, RecorderSettings.channels(null))
    }

    @Test
    fun numbers() {
        assertEquals(0, RecorderSettings.bitrateMbps("auto"))
        assertEquals(50, RecorderSettings.bitrateMbps("50"))
        assertEquals(60, RecorderSettings.outputFps(null))
        assertEquals(30, RecorderSettings.outputFps("30"))
        assertEquals(240, RecorderSettings.outputFps("999"))
        assertEquals(100, RecorderSettings.shutter("NaN"))
        assertEquals(10, RecorderSettings.shutter("0"))
        assertEquals(55, RecorderSettings.shutter("55"))
        assertEquals(200, RecorderSettings.volume("900"))
        assertEquals(0, RecorderSettings.volume("-1"))
        assertEquals(100, RecorderSettings.volume(null))
        assertEquals(0, RecorderSettings.limitMinutes("0"))
        assertEquals(15, RecorderSettings.limitMinutes("15"))
        assertEquals(5, RecorderSettings.countdownSeconds("5"))
    }

    @Test
    fun switches() {
        assertFalse(RecorderSettings.enabled(emptyMap()))
        assertTrue(RecorderSettings.enabled(mapOf(RecorderSettings.KEY to "true")))
        assertTrue(RecorderSettings.blend(emptyMap()))
        assertFalse(RecorderSettings.blend(mapOf(RecorderSettings.BLEND_KEY to "false")))
        assertTrue(RecorderSettings.timer(emptyMap()))
        assertFalse(RecorderSettings.keepOriginal(emptyMap()))
    }

    @Test
    fun fileName() {
        assertEquals("Game 2026-12-30 10.15.03", RecorderSettings.fileName(RecorderSettings.NAME_GAME_FIRST, "Game", "2026-12-30", "10.15.03"))
        assertEquals("2026-12-30 10.15.03", RecorderSettings.fileName("{date} {time}", "Game", "2026-12-30", "10.15.03"))
        // What a file name may not hold goes; a name left empty is the date and time.
        assertEquals("ab Game", RecorderSettings.fileName("a/b: {game}", "Game", "d", "t"))
        assertEquals("d t", RecorderSettings.fileName("///", "Game", "d", "t"))
        assertEquals(RecorderSettings.NAME_GAME_FIRST, RecorderSettings.fileName(" "))
    }

    @Test
    fun qualityAndControls() {
        assertEquals(RecorderSettings.HIGH, RecorderSettings.quality(null))
        assertEquals(1.6f, RecorderSettings.qualityFactor("nonsense"))
        assertEquals(0f, RecorderSettings.qualityFactor(RecorderSettings.CUSTOM))
        assertEquals(.5f, RecorderSettings.qualityFactor(RecorderSettings.LOW))
        assertEquals(5, RecorderSettings.keyframeSeconds("5"))
        assertEquals(10, RecorderSettings.keyframeSeconds("99"))
        assertEquals(1, RecorderSettings.keyframeSeconds("x"))
        // Leaving the game: the whole screen goes on, the game's frames wait for the game.
        assertEquals(RecorderSettings.PAUSE, RecorderSettings.leaveGame(emptyMap()))
        assertEquals(RecorderSettings.CONTINUE, RecorderSettings.leaveGame(mapOf(RecorderSettings.MODE_KEY to RecorderSettings.SCREEN_MODE)))
        assertEquals(RecorderSettings.STOP, RecorderSettings.leaveGame(mapOf(RecorderSettings.LEAVE_GAME_KEY to "stop")))
        assertTrue(RecorderSettings.stopOnScreenOff(emptyMap()))
        assertTrue(RecorderSettings.micNoise(emptyMap()))
        assertFalse(RecorderSettings.micEcho(emptyMap()))
        assertEquals(RecorderSettings.AUTO, RecorderSettings.orientation("sideways"))
    }
}
