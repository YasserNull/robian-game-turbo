// How heavy each counter's figure is, for the counter's green, yellow and red
package com.yassernull.robiangameturbo.services.overlay

import android.graphics.Color
import com.yassernull.robiangameturbo.core.managers.DeviceStats
import com.yassernull.robiangameturbo.ui.components.FrameStats

internal enum class CounterLevel(val color: Int) {
    GOOD(Color.rgb(0x00, 0xFF, 0x00)),
    FAIR(Color.rgb(0xFF, 0xFF, 0x00)),
    BAD(Color.rgb(0xFF, 0x00, 0x00)),
}

internal object CounterLevels {
    /**
     * The level of [item]'s figure, or null while it is unknown. Frame rates are
     * good from 55 fps and bad under 30; frame time good to 18 ms and bad past 34;
     * the CPU good under 60° and bad from 75°; the phone good under 40° and bad
     * from 45°; memory good under 70% used and bad from 85%; ping good under 60 ms
     * and bad from 120.
     */
    fun of(item: OverlayItem, frames: FrameStats, stats: DeviceStats): CounterLevel? = when (item) {
        OverlayItem.FPS -> higherIsBetter(frames.native, fair = 30, good = 55)
        OverlayItem.GENERATED -> higherIsBetter(frames.generated, fair = 30, good = 55)
        OverlayItem.MS -> frames.frameMs?.let { lowerIsBetter(it, good = 18.0, bad = 34.0) }
        OverlayItem.CPU_TEMPERATURE -> stats.cpuTemperature?.let { lowerIsBetter(it.toDouble(), good = 60.0, bad = 75.0) }
        OverlayItem.DEVICE_TEMPERATURE -> stats.deviceTemperature?.let { lowerIsBetter(it.toDouble(), good = 40.0, bad = 45.0) }
        OverlayItem.RAM -> stats.totalMemory.takeIf { it > 0 }?.let { lowerIsBetter(stats.usedMemory * 100.0 / it, good = 70.0, bad = 85.0) }
        OverlayItem.PING -> stats.ping?.let { lowerIsBetter(it.toDouble(), good = 60.0, bad = 120.0) }
        OverlayItem.RECORDING -> null
    }

    private fun higherIsBetter(value: Int, fair: Int, good: Int): CounterLevel? = when {
        value <= 0 -> null
        value >= good -> CounterLevel.GOOD
        value >= fair -> CounterLevel.FAIR
        else -> CounterLevel.BAD
    }

    private fun lowerIsBetter(value: Double, good: Double, bad: Double): CounterLevel = when {
        value < good -> CounterLevel.GOOD
        value < bad -> CounterLevel.FAIR
        else -> CounterLevel.BAD
    }
}
