package com.yassernull.robiangameturbo.data.models

import com.yassernull.robiangameturbo.data.models.LaunchMode.Companion.AUTO
import com.yassernull.robiangameturbo.data.models.LaunchMode.Companion.forPlay
import org.junit.Assert.assertEquals
import org.junit.Test

class LaunchModeTest {
    @Test
    fun autoTakesTheModuleThenTheVirtualScreenThenTheVirtualEnvironment() {
        assertEquals(LaunchMode.ROOT, forPlay(AUTO, moduleUsable = true, screenUsable = true))
        assertEquals(LaunchMode.ROOT, forPlay(AUTO, moduleUsable = true, screenUsable = false))
        assertEquals(LaunchMode.OVERLAY, forPlay(AUTO, moduleUsable = false, screenUsable = true))
        assertEquals(LaunchMode.VIRTUAL, forPlay(AUTO, moduleUsable = false, screenUsable = false))
    }

    @Test
    fun aChoiceThatCanBeUsedWins() {
        for (mode in LaunchMode.entries) assertEquals(mode, forPlay(mode.id, moduleUsable = true, screenUsable = true))
    }

    @Test
    fun aChoiceThatCannotBeUsedGivesWay() {
        assertEquals(LaunchMode.OVERLAY, forPlay("root", moduleUsable = false, screenUsable = true))
        assertEquals(LaunchMode.ROOT, forPlay("virtual_screen", moduleUsable = true, screenUsable = false))
        assertEquals(LaunchMode.VIRTUAL, forPlay("?", moduleUsable = false, screenUsable = false))
    }
}
