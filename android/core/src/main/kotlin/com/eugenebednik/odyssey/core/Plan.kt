package com.eugenebednik.odyssey.core

import kotlin.math.abs
import kotlin.math.pow
import kotlinx.serialization.Serializable

// "Plan my day": wire models for POST /v1/plans, plus the pure helpers the plan view needs:
// polyline decoding and display formatting. The PDF is the website's; the app shares a link.

// region Request

@Serializable
data class PlanOrigin(val lat: Double, val lng: Double, val label: String? = null)

/** A venue's `hours` exactly as the contract's request shows it (no display text). */
@Serializable
data class PlanStopHours(val status: HoursStatus, val alwaysOpen: Boolean, val today: List<HoursWindow>) {
    constructor(hours: Hours) : this(hours.status, hours.alwaysOpen, hours.today)
}

@Serializable
data class PlanRequestStop(
    val id: String,
    val name: String,
    val kind: String,
    val lat: Double,
    val lng: Double,
    val hours: PlanStopHours,
    /** Passed through as received so the plan can show where to go, why, and what to try. The stop echoes them back. */
    val address: String? = null,
    val knownFor: String? = null,
    val tryThis: List<TryThis>? = null,
) {
    constructor(venue: Venue) : this(
        id = venue.id,
        name = venue.name,
        kind = venue.kind,
        lat = venue.location.lat,
        lng = venue.location.lng,
        hours = PlanStopHours(venue.hours),
        address = venue.address?.take(240),
        knownFor = venue.knownFor?.take(160),
        tryThis = venue.tryThis.takeIf { it.isNotEmpty() }?.take(3),
    )
}

@Serializable
data class PlanRequest(
    /** The traveller's real position: start and end of the loop. */
    val origin: PlanOrigin,
    val localTime: String,
    val mode: TravelMode,
    /** Only affects clock times the server writes into notes; omitted = 24h. */
    val timeFormat: TimeFormat? = null,
    val stops: List<PlanRequestStop>,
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
    val arrive: String,
    val depart: String,
    val waitMinutes: Int = 0,
    val dwellMinutes: Int,
    val note: String = "",
    val warning: String? = null,
)

@Serializable
data class PlanReturnLeg(val travelMinutes: Int, val distanceMeters: Double, val arrive: String)

@Serializable
data class PlanMeta(val providers: Providers? = null) {
    @Serializable
    data class Providers(
        val llm: String? = null,
        val routing: String? = null,
        /** `llm` when the model's order was kept, `optimizer` when it was corrected. */
        val orderedBy: String? = null,
    )
}

@Serializable
data class DayPlan(
    val headline: String,
    val mode: TravelMode,
    val date: String,
    val startTime: String,
    val endTime: String,
    val endsNextDay: Boolean = false,
    val totalMinutes: Int,
    val travelMinutes: Int,
    val visitMinutes: Int,
    val waitMinutes: Int = 0,
    val distanceMeters: Double,
    /** In visiting order. */
    val stops: List<PlanStop>,
    val returnLeg: PlanReturnLeg,
    /** Road geometry of the whole loop (Google encoded polyline, precision 5), or null. */
    val encodedPolyline: String? = null,
    val meta: PlanMeta? = null,
) {
    /**
     * The loop on the map: the road geometry when there is one, otherwise straight segments
     * origin → stops → origin.
     */
    fun route(origin: Coordinate): List<Coordinate> {
        val decoded = encodedPolyline?.let { Polyline.decode(it) }
        if (decoded != null && decoded.size >= 2) return decoded
        return listOf(origin) + stops.map { it.location } + listOf(origin)
    }
}

/**
 * The decoded plan plus the exact JSON it came in, for anything that needs the plan "as
 * received", including fields this client does not model.
 */
data class PlanResult(val plan: DayPlan, val rawJson: String) {
    /** For fakes and previews: the raw JSON is this client's own encoding. */
    constructor(plan: DayPlan) : this(plan, OdysseyJson.encodeToString(DayPlan.serializer(), plan))
}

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

// region Display

/** Everything the plan view prints, in the chosen units. */
data class PlanPresentation(
    val headline: String,
    val tiles: List<Tile>,
    val stops: List<Stop>,
    /** `14 min · 1.1 km · home by 15:35` */
    val returnText: String,
    val mode: TravelMode,
) {
    data class Tile(val label: String, val value: String, val caption: String? = null) {
        val id: String get() = label
    }

    data class Stop(
        val id: String,
        val indexText: String,
        val name: String,
        val kind: String,
        /** Muted mono line above the card: `12 min · 950 m`. */
        val legText: String,
        /** `10:12–11:42` */
        val timesText: String,
        /** `1 h 30 min here` */
        val dwellText: String,
        /** Muted line under the name; null when the API sent none. */
        val address: String?,
        /** `Known for …` / `Try …`, compact, null when empty. */
        val knownForText: String?,
        val tryText: String?,
        val note: String,
        val warning: String?,
        val isFocused: Boolean,
    )

    companion object {
        /** Waits this long get a client-built warning with the opening time in the user's format. */
        const val LONG_WAIT_MINUTES = 20

        operator fun invoke(
            plan: DayPlan,
            unit: DistanceUnit,
            timeFormat: TimeFormat = TimeFormat.H24,
            focusedStopId: String? = null,
        ): PlanPresentation {
            fun clock(text: String) = Format.clock(text, timeFormat)
            val end = if (plan.endsNextDay) "${clock(plan.endTime)} +1" else clock(plan.endTime)
            val tiles = listOf(
                Tile("Start → back", "${clock(plan.startTime)} → $end"),
                Tile(
                    "Total", Format.walk(plan.totalMinutes),
                    if (plan.waitMinutes > 0) "${Format.walk(plan.waitMinutes)} waiting"
                    else "${Format.walk(plan.visitMinutes)} visiting",
                ),
                Tile(if (plan.mode == TravelMode.Walk) "Walking" else "Driving", Format.walk(plan.travelMinutes)),
                Tile("Distance", Format.distance(plan.distanceMeters, unit)),
            )
            val stops = plan.stops.mapIndexed { offset, stop ->
                var warning = stop.warning?.takeIf { it.isNotEmpty() }
                // The API's wait warning carries a 24-hour time; rebuild it in the user's format.
                val arrive = HoursLogic.minutes(stop.arrive)
                if (stop.waitMinutes >= LONG_WAIT_MINUTES && arrive != null) {
                    val opens = Format.clock(arrive + stop.waitMinutes, timeFormat)
                    warning = "Opens at $opens — about ${Format.walk(stop.waitMinutes)} to wait."
                }
                Stop(
                    id = stop.id,
                    indexText = Format.index(if (stop.order > 0) stop.order else offset + 1),
                    name = stop.name,
                    kind = stop.kind,
                    legText = "${Format.walk(stop.travelMinutes)} · ${Format.distance(stop.distanceMeters, unit)}",
                    timesText = "${clock(stop.arrive)}–${clock(stop.depart)}",
                    dwellText = "${Format.walk(stop.dwellMinutes)} here",
                    address = stop.address?.takeIf { it.isNotEmpty() },
                    knownForText = stop.knownFor?.takeIf { it.isNotEmpty() }?.let { "Known for $it" },
                    tryText = if (stop.tryThis.isEmpty()) null else "Try ${stop.tryThis.joinToString(" · ") { it.name }}",
                    note = stop.note,
                    warning = warning,
                    isFocused = stop.id == focusedStopId,
                )
            }
            val returnText = "${Format.walk(plan.returnLeg.travelMinutes)} · " +
                "${Format.distance(plan.returnLeg.distanceMeters, unit)} · home by ${clock(plan.returnLeg.arrive)}"
            return PlanPresentation(plan.headline, tiles, stops, returnText, plan.mode)
        }
    }
}

// endregion
