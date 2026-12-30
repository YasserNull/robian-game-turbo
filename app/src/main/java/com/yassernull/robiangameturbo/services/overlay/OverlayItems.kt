// Which figures the floating counter shows, and in what order
package com.yassernull.robiangameturbo.services.overlay

/**
 * The figures of the floating counter, saved in the game's profile.
 *
 * - VIRTUAL_OVERLAY_ORDER: every item, in the order they are shown.
 * - One key per item. FPS, generated frames and ms come from the engine, which
 *   publishes them only while VIRTUAL_FPS_OVERLAY is on.
 * - VIRTUAL_OVERLAY_CORNER: how round the counter's corners are, in dp.
 * - VIRTUAL_OVERLAY_BLUR: how strongly the counter's background blurs the
 *   game behind it, 0 (no background) to 100.
 * - VIRTUAL_OVERLAY_GRAPH: a graph of the frame rate under the figures. It
 *   needs the engine's figures too.
 * - VIRTUAL_OVERLAY_COLORS: each figure green, yellow or red for how heavy it is.
 */
enum class OverlayItem(val id: String, val key: String, val default: Boolean, val fromEngine: Boolean) {
    FPS("fps", "VIRTUAL_OVERLAY_FPS", true, true),
    GENERATED("generated", "VIRTUAL_OVERLAY_GENERATED", true, true),
    MS("ms", "VIRTUAL_MS_COUNTER", false, true),
    CPU_TEMPERATURE("cpu", "VIRTUAL_OVERLAY_CPU_TEMPERATURE", false, false),
    DEVICE_TEMPERATURE("device", "VIRTUAL_OVERLAY_DEVICE_TEMPERATURE", false, false),
    RAM("ram", "VIRTUAL_OVERLAY_RAM", false, false),
    PING("ping", "VIRTUAL_OVERLAY_PING", false, false),

    // The running recording's time; nothing while none runs.
    RECORDING("recording", "VIRTUAL_OVERLAY_RECORDING", false, false),
}

object OverlayItems {
    const val ENGINE_KEY = "VIRTUAL_FPS_OVERLAY"
    const val ORDER_KEY = "VIRTUAL_OVERLAY_ORDER"
    const val CORNER_KEY = "VIRTUAL_OVERLAY_CORNER"
    const val GRAPH_KEY = "VIRTUAL_OVERLAY_GRAPH"
    const val BLUR_KEY = "VIRTUAL_OVERLAY_BLUR"
    const val COLORS_KEY = "VIRTUAL_OVERLAY_COLORS"
    const val DEFAULT_BLUR = 50
    const val DEFAULT_CORNER_DP = 8
    const val MAX_CORNER_DP = 24

    fun cornerDp(values: Map<String, String>): Int = values[CORNER_KEY]?.toIntOrNull()?.coerceIn(0, MAX_CORNER_DP) ?: DEFAULT_CORNER_DP

    /** Every item in the saved order; items the profile does not name follow in the usual one. */
    fun order(values: Map<String, String>): List<OverlayItem> {
        val saved = values[ORDER_KEY].orEmpty().split(',').mapNotNull { id -> OverlayItem.entries.firstOrNull { it.id == id.trim() } }
        return (saved + OverlayItem.entries).distinct()
    }

    fun isOn(item: OverlayItem, values: Map<String, String>): Boolean {
        if (item.fromEngine && !values[ENGINE_KEY].toBoolean()) return false
        return values[item.key]?.toBoolean() ?: item.default
    }

    fun shown(values: Map<String, String>): List<OverlayItem> = order(values).filter { isOn(it, values) }

    fun blur(values: Map<String, String>): Int = values[BLUR_KEY]?.toIntOrNull()?.coerceIn(0, 100) ?: DEFAULT_BLUR

    fun colored(values: Map<String, String>): Boolean = values[COLORS_KEY].toBoolean()

    fun graph(values: Map<String, String>): Boolean = values[GRAPH_KEY].toBoolean() && values[ENGINE_KEY].toBoolean()

    /** The keys to save so that [item] is on or off and every other item stays as it is. */
    fun toggle(item: OverlayItem, on: Boolean, values: Map<String, String>): Map<String, String> {
        if (!item.fromEngine) return mapOf(item.key to on.toString())
        return engineKeys(graph(values)) { if (it == item) on else isOn(it, values) }
    }

    /** The keys to save so that the graph is [on] and every item stays as it is. */
    fun toggleGraph(on: Boolean, values: Map<String, String>): Map<String, String> = engineKeys(on) { isOn(it, values) } + (GRAPH_KEY to on.toString())

    // Each engine item's state written out, so that turning the engine's figures
    // on for one of them or the graph does not bring back items left at their default.
    private fun engineKeys(graph: Boolean, state: (OverlayItem) -> Boolean): Map<String, String> {
        val states = OverlayItem.entries.filter { it.fromEngine }.associateWith(state)
        return states.entries.associate { (each, on) -> each.key to on.toString() } + (ENGINE_KEY to (graph || states.values.any { it }).toString())
    }

    /** The order after [item] moves by [steps] places. */
    fun move(item: OverlayItem, steps: Int, values: Map<String, String>): Map<String, String> {
        val items = order(values).toMutableList()
        val from = items.indexOf(item)
        items.add((from + steps).coerceIn(0, items.lastIndex), items.removeAt(from))
        return mapOf(ORDER_KEY to items.joinToString(",") { it.id })
    }
}
