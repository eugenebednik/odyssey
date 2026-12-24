package com.eugenebednik.odyssey.core

import kotlin.math.min

// Which pins show their name, and which shrink to a dot. A name that covers another pin, or runs
// under the sheet, is worse than none: the list says it too. Pure, so that the live map, the
// placeholder and the other clients draw the same.

/** More important ones get their place first. */
enum class PinRank { Open, Picked, Other, Closed }

data class PinToPlace(
    val id: String,
    /** Where its foot stands, in dp of the map. */
    val at: MapPoint,
    val rank: PinRank,
    /** Width of its name as drawn, in dp. */
    val nameWidth: Double,
)

data class PlacedPin(
    /** A small dot that still opens its row. */
    val dot: Boolean,
    /** Null = only its number. Else how far the box is shifted sideways, so that it fits. */
    val nameShift: Double? = null,
)

object PinLabels {
    /** From this width of the window on there is room for names at all. */
    const val NAMES_FROM_WIDTH = 1_000.0

    /** A longer name ends in "…". */
    const val NAME_MAX_WIDTH = 210.0

    // The box with the number stands on a 12 dp stem and is 30 dp high.
    private const val HEAD_HALF = 15.0
    private const val HEAD_TOP = 42.0
    private const val HEAD_BOTTOM = 12.0

    /** Number, gap and padding beside the name. */
    private const val NAME_EXTRA = 42.0
    private const val EDGE = 6.0

    private fun box(at: MapPoint, half: Double, pad: Double, shift: Double = 0.0) = MapRect(
        left = at.x + shift - half - pad, top = at.y - HEAD_TOP - pad, right = at.x + shift + half + pad, bottom = at.y - HEAD_BOTTOM + pad,
    )

    private fun square(at: MapPoint, half: Double) = MapRect(at.x - half, at.y - half, at.x + half, at.y + half)

    /** [free] is the part of the map nothing lies over, [you] the person's own mark, which no pin may cover either. */
    fun place(pins: List<PinToPlace>, free: MapRect, names: Boolean, you: MapPoint? = null): Map<String, PlacedPin> {
        val byRank = pins.sortedBy { it.rank }
        val placed = mutableMapOf<String, PlacedPin>()

        // A pin that would hide a more important one shrinks, so that no number is ever covered.
        // Those that are open or picked never do.
        val heads = mutableListOf<MapRect>()
        if (you != null) heads += square(you, 9.0)
        for (pin in byRank) {
            val head = box(pin.at, HEAD_HALF - 2, 0.0)
            val dot = pin.rank > PinRank.Picked && heads.any { head.touches(it) }
            if (!dot) heads += head
            placed[pin.id] = PlacedPin(dot)
        }
        if (!names) return placed

        val taken = pins.associateTo(mutableMapOf<String?, MapRect>()) {
            it.id to if (placed.getValue(it.id).dot) square(it.at, 7.0) else box(it.at, HEAD_HALF, 2.0)
        }
        // With its label under it.
        if (you != null) taken[null] = MapRect(you.x - 22, you.y - 8, you.x + 22, you.y + 32)

        for (pin in byRank) {
            if (placed.getValue(pin.id).dot) continue
            val half = (min(NAME_MAX_WIDTH, pin.nameWidth) + NAME_EXTRA) / 2
            // Over its stem, or out to one side as far as the stem still meets it.
            val out = half - HEAD_HALF
            for (shift in listOf(0.0, out, -out)) {
                val spot = box(pin.at, half, 3.0, shift)
                if (spot.left <= free.left + EDGE || spot.right >= free.right - EDGE) continue
                if (taken.any { (id, other) -> id != pin.id && spot.touches(other) }) continue
                placed[pin.id] = PlacedPin(dot = false, nameShift = shift)
                taken[pin.id] = spot
                break
            }
        }
        return placed
    }
}
