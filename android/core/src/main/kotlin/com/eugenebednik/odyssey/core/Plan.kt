package com.eugenebednik.odyssey.core

import kotlin.math.abs
import kotlin.math.pow
import kotlinx.serialization.Serializable

// "Your day": wire models for POST /v1/plans and its PDF, and the polyline it draws. What is worked out from
// a day is in DayPlanning.kt.

// region Request

/** [label] is read by the language model: left out for a place without a name. */
@Serializable
data class PlanOrigin(val lat: Double, val lng: Double, val label: String? = null)

/** [today] holds the windows of the date being planned; `week` and `usual` stay out. */
@Serializable
data class PlanStopHours(val status: HoursStatus, val alwaysOpen: Boolean, val today: List<HoursWindow>)

@Serializable
data class PlanRequestStop(
    val id: String,
    val name: String,
    val kind: String,
    val lat: Double,
    val lng: Double,
    val hours: PlanStopHours,
    /** The stay the person chose, 15 to 480. Wins over the advice. */
    val dwellMinutes: Int? = null,
    /** Passed through as received so the plan can show where to go, why, and what to try. The stop echoes them back. */
    val address: String? = null,
    val knownFor: String? = null,
    val tryThis: List<TryThis> = emptyList(),
)

@Serializable
data class PlanRequest(
    /** Start and end of the loop. */
    val origin: PlanOrigin,
    val localTime: String,
    val mode: TravelMode,
    /** The stops stay in the order given, and no model is asked. Null = false. */
    val keepOrder: Boolean? = null,
    /** So the times inside the API's sentences (warnings, notes, headline) read in the person's clock. */
    val timeFormat: TimeFormat? = null,
    /** 2–8 (1–8 with [keepOrder]), unique ids. */
    val stops: List<PlanRequestStop>,
)

// endregion

// region PDF

@Serializable
data class PlanPdfRequest(
    val units: UnitSystem,
    val timeFormat: TimeFormat,
    /** The name of the place it starts from, for the heading. */
    val locationLabel: String,
    val plan: DayPlan,
)

// endregion

// region Response

@Serializable
data class PlanStop(
    val id: String,
    val order: Int,
    val name: String,
    val kind: String,
    val location: Coordinate,
    /** Echoed back from the request (nullable). */
    val address: String? = null,
    val knownFor: String? = null,
    val tryThis: List<TryThis> = emptyList(),
    /** The leg TO this stop. */
    val travelMinutes: Int,
    val distanceMeters: Double,
    /** When the visit starts. A wait at the door is already in it: never add [waitMinutes]. */
    override val arrive: String,
    override val depart: String,
    /** At the door before it opens. */
    val waitMinutes: Int = 0,
    /** Already shortened when the place closes before the stay is over. */
    val dwellMinutes: Int,
    /** The stay before it was shortened: the number to send back as `dwellMinutes`. */
    val intendedMinutes: Int = dwellMinutes,
    /** "" for a day changed by hand: the note from before is kept, by [id]. */
    val note: String = "",
    val warning: String? = null,
) : TimedStop

@Serializable
data class PlanReturnLeg(val travelMinutes: Int, val distanceMeters: Double, val arrive: String)

@Serializable
data class PlanMeta(val providers: Providers? = null) {
    @Serializable
    data class Providers(
        val llm: String? = null,
        val routing: String? = null,
        /** `llm`: the model's order was kept; `optimizer`: it was corrected; `person`: made by hand. */
        val orderedBy: String? = null,
    )
}

@Serializable
data class DayPlan(
    /** Null for a day changed by hand. */
    val headline: String? = null,
    val mode: TravelMode,
    override val date: String,
    /** The time to leave. Later than the one asked for when the first place is not open yet. */
    override val startTime: String,
    val endTime: String,
    val endsNextDay: Boolean = false,
    val totalMinutes: Int,
    val travelMinutes: Int,
    val visitMinutes: Int,
    val waitMinutes: Int = 0,
    val distanceMeters: Double,
    /** In visiting order. */
    override val stops: List<PlanStop>,
    val returnLeg: PlanReturnLeg,
    /** Road geometry of the whole loop (Google encoded polyline, precision 5); null → straight lines. */
    val encodedPolyline: String? = null,
    val meta: PlanMeta? = null,
) : TimedDay

// endregion

// region Polyline

object Polyline {
    /**
     * Google's encoded polyline algorithm. Malformed tails are dropped rather than thrown on: a
     * slightly short route beats no route.
     */
    fun decode(encoded: String, precision: Int = 5): List<Coordinate> {
        val factor = 10.0.pow(precision)
        val bytes = encoded.encodeToByteArray()
        var index = 0
        var lat = 0L
        var lng = 0L
        val coordinates = mutableListOf<Coordinate>()

        fun nextDelta(): Long? {
            var result = 0L
            var shift = 0
            while (index < bytes.size) {
                val value = (bytes[index].toInt() and 0xFF) - 63
                index += 1
                if (value < 0 || shift >= 60) return null
                result = result or ((value and 0x1F).toLong() shl shift)
                shift += 5
                if (value < 0x20) {
                    return if (result and 1L != 0L) (result shr 1).inv() else result shr 1
                }
            }
            return null // ran out mid-number
        }

        while (index < bytes.size) {
            val dLat = nextDelta() ?: break
            val dLng = nextDelta() ?: break
            lat += dLat
            lng += dLng
            val coordinate = Coordinate(lat / factor, lng / factor)
            if (abs(coordinate.lat) > 90 || abs(coordinate.lng) > 180) break
            coordinates += coordinate
        }
        return coordinates
    }
}

// endregion
