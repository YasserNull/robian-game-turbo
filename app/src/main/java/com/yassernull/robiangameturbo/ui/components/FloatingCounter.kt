// Text of the floating counter
package com.yassernull.robiangameturbo.ui.components

import android.content.Context
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import com.yassernull.robiangameturbo.R
import com.yassernull.robiangameturbo.core.managers.DeviceStats
import com.yassernull.robiangameturbo.services.overlay.CounterLevels
import com.yassernull.robiangameturbo.services.overlay.OverlayItem

internal data class FrameStats(val native: Int = 0, val generated: Int = 0, val frameMs: Double? = null)

/**
 * One line for each of [items], in their order; "-" where the phone does not
 * tell. With [colored], each line is green, yellow or red for how heavy its
 * figure is.
 */
internal fun floatingCounterText(context: Context, items: List<OverlayItem>, frames: FrameStats, stats: DeviceStats, colored: Boolean = false, recording: String? = null): CharSequence {
    val text = SpannableStringBuilder()
    // The recording's time has a line only while a recording runs.
    items.filter { it != OverlayItem.RECORDING || recording != null }.forEachIndexed { index, item ->
        if (index > 0) text.append('\n')
        val start = text.length
        text.append(if (item == OverlayItem.RECORDING) recording.orEmpty() else counterLine(context, item, frames, stats))
        val level = if (colored) CounterLevels.of(item, frames, stats) else null
        level?.let { text.setSpan(ForegroundColorSpan(it.color), start, text.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
    }
    // Plain text without colors, so the counter can tell the two apart.
    return if (colored) text else text.toString()
}

private fun counterLine(context: Context, item: OverlayItem, frames: FrameStats, stats: DeviceStats): String {
    fun temperature(value: Int?) = value?.let { "$it°" } ?: "-"
    return when (item) {
        OverlayItem.FPS -> context.getString(R.string.floating_fps, frames.native)
        OverlayItem.GENERATED -> context.getString(R.string.floating_generated, frames.generated)
        OverlayItem.MS -> frames.frameMs?.let { context.getString(R.string.floating_ms, it) } ?: context.getString(R.string.floating_ms_unknown)
        OverlayItem.CPU_TEMPERATURE -> context.getString(R.string.floating_cpu, temperature(stats.cpuTemperature))
        OverlayItem.DEVICE_TEMPERATURE -> context.getString(R.string.floating_device, temperature(stats.deviceTemperature))
        OverlayItem.RAM -> context.getString(R.string.floating_ram, stats.memoryGib?.let { (used, total) -> context.getString(R.string.memory_gib, used, total) } ?: "-")
        OverlayItem.PING -> context.getString(R.string.floating_ping, stats.ping?.let { context.getString(R.string.unit_ms, it.toString()) } ?: "-")
        OverlayItem.RECORDING -> ""
    }
}
