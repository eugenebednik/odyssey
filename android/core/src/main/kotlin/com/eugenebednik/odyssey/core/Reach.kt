package com.eugenebednik.odyssey.core

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.Serializable

/**
 * "How far can it be?": eight answers in minutes, because people know how long they want to walk
 * and not how many metres that is. One answer sets the distance and the way of getting there.
 */
@Serializable
data class Reach(val mode: TravelMode, val minutes: Int) {
    /** Straight-line radius: minutes × 80 m on foot or 833 m by car, divided by the detour of 1.3, rounded. */
    val meters: Double get() = METERS[this] ?: METERS.getValue(Default)

    /** As the API wants it: always in km, whatever unit is shown. */
    val radius: Radius get() = Radius(meters / 1000, DistanceUnit.Km)

    /** One of the eight. What comes out of storage need not be. */
    val isKnown: Boolean get() = this in METERS

    /** "30 min walk" */
    val text: String get() = "$minutes min ${mode.wire}"

    /**
     * The next one further out, for "Look within a … instead". After an hour on foot comes 20
     * minutes by car: 10 would hardly reach further. After an hour by car there is none.
     */
    val next: Reach?
        get() {
            if (mode == TravelMode.Walk && minutes == 60) return Reach(TravelMode.Drive, 20)
            return all.getOrNull(all.indexOf(this) + 1)?.takeIf { it.mode == mode }
        }

    /**
     * How long the way takes, from the straight line, until the routed time is known. Reckoned
     * with the same detour as the circle itself, so nothing inside "30 min walk" says 31.
     */
    fun estimatedMinutes(straightMeters: Double): Int {
        val perMinute = if (mode == TravelMode.Walk) 80.0 else 833.0
        val reckoned = max(1, ceil(straightMeters * DETOUR / perMinute).toInt())
        return if (straightMeters <= meters) min(reckoned, minutes) else reckoned
    }

    companion object {
        private const val DETOUR = 1.3
        private val METERS = linkedMapOf(
            Reach(TravelMode.Walk, 15) to 900.0, Reach(TravelMode.Walk, 30) to 1_850.0,
            Reach(TravelMode.Walk, 45) to 2_800.0, Reach(TravelMode.Walk, 60) to 3_700.0,
            Reach(TravelMode.Drive, 10) to 6_400.0, Reach(TravelMode.Drive, 20) to 12_800.0,
            Reach(TravelMode.Drive, 40) to 25_600.0, Reach(TravelMode.Drive, 60) to 38_500.0,
        )

        val all: List<Reach> = METERS.keys.toList()
        val Default = Reach(TravelMode.Walk, 30)

        /** A day can only be in one area: further than this from the nearest picked place is another one. */
        const val FAR_METERS = 100_000.0

        /**
         * The radius somebody had before there were eight choices, as the nearest of them. Somebody
         * who went by car keeps the car; a wide circle on foot becomes a drive.
         */
        fun nearest(meters: Double, mode: TravelMode = TravelMode.Walk): Reach =
            (if (mode == TravelMode.Drive) all.filter { it.mode == TravelMode.Drive } else all)
                .minBy { abs(it.meters - meters) }
    }
}
