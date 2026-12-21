package com.eugenebednik.odyssey.core

import java.time.LocalDate
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlinx.serialization.Serializable

/**
 * Swift's `rounded()`: halves go away from zero (2.5 → 3, -2.5 → -3). Kotlin's `round()` sends
 * them to the even neighbour instead, which would print different numbers than the iPhone.
 */
internal fun Double.roundedHalfAway(): Double = if (this >= 0) floor(this + 0.5) else -floor(-this + 0.5)

@Serializable(with = DistanceUnit.Serializer::class)
enum class DistanceUnit(val wire: String, val metersPerUnit: Double) {
    Km("km", 1_000.0),
    Mi("mi", 1_609.344);

    /** What the radar / slider offer: 0.5–160 km or 0.3–100 mi (the API accepts 100 m – 100 mi). */
    val radiusRange: ClosedFloatingPointRange<Double>
        get() = if (this == Km) 0.5..160.0 else 0.3..100.0

    object Serializer : WireEnumSerializer<DistanceUnit>("DistanceUnit", entries, { it.wire })

    companion object {
        fun fromWire(raw: String?): DistanceUnit? = Serializer.fromWire(raw)
    }
}

/**
 * The non-linear radius scale: steps of 0.1 below 5, 0.5 up to 20, 1 up to 50 and 5 above, so
 * the slider is precise at walking distances yet reaches 160 km / 100 mi. Slider positions are
 * spread evenly over the stops.
 */
object RadiusScale {
    /** Every value the slider can land on, ascending. Built in integer tenths: no binary noise. */
    fun stops(unit: DistanceUnit): List<Double> {
        val range = unit.radiusRange
        val low = (range.start * 10).roundedHalfAway().toInt()
        val high = (range.endInclusive * 10).roundedHalfAway().toInt()
        val tenths = mutableListOf<Int>()
        var value = low
        while (value <= high) {
            tenths += value
            value += if (value < 50) 1 else if (value < 200) 5 else if (value < 500) 10 else 50
        }
        return tenths.map { it / 10.0 }
    }

    fun step(value: Double): Double = if (value < 5) 0.1 else if (value < 20) 0.5 else if (value < 50) 1.0 else 5.0

    internal fun indexNearest(value: Double, stops: List<Double>): Int {
        if (!value.isFinite()) return 0
        var best = 0
        stops.forEachIndexed { index, stop ->
            if (abs(stop - value) < abs(stops[best] - value) - 1e-9) best = index
        }
        return best
    }

    /** The nearest stop to a value, clamped to the unit's range. */
    fun snap(value: Double, unit: DistanceUnit): Double {
        val stops = stops(unit)
        return stops[indexNearest(value, stops)]
    }

    /** Slider position 0…1 → radius value. */
    fun value(position: Double, unit: DistanceUnit): Double {
        val stops = stops(unit)
        val clamped = if (position.isFinite()) min(1.0, max(0.0, position)) else 0.0
        return stops[(clamped * (stops.size - 1)).roundedHalfAway().toInt()]
    }

    /** Radius value → slider position 0…1. */
    fun position(value: Double, unit: DistanceUnit): Double {
        val stops = stops(unit)
        return indexNearest(value, stops).toDouble() / (stops.size - 1)
    }

    /** One stop up (+1) or down (−1): the accessibility increment / decrement. */
    fun stepped(value: Double, direction: Int, unit: DistanceUnit): Double {
        val stops = stops(unit)
        val index = indexNearest(value, stops) + if (direction < 0) -1 else 1
        return stops[min(stops.size - 1, max(0, index))]
    }
}

/**
 * The user's unit choice on the main screen ("KM · MI"). Everything follows it: distances,
 * radius, radar label and weather.
 */
@Serializable(with = UnitSystem.Serializer::class)
enum class UnitSystem(val wire: String) {
    Metric("metric"), Imperial("imperial");

    val distanceUnit: DistanceUnit get() = if (this == Imperial) DistanceUnit.Mi else DistanceUnit.Km

    /** Segment label in the unit control. */
    val label: String get() = if (this == Imperial) "MI" else "KM"
    val accessibilityName: String get() = if (this == Imperial) "Miles" else "Kilometres"

    /** Starting radius: 2 km, or its nearest sensible step in miles (1.2 mi). */
    val defaultRadius: Radius get() = Radius.Default.converted(distanceUnit)

    object Serializer : WireEnumSerializer<UnitSystem>("UnitSystem", entries, { it.wire })

    companion object {
        /** Regions that think in miles: the US measurement system, and the UK's. */
        private val imperialRegions = setOf("US", "GB", "LR", "MM")

        fun of(unit: DistanceUnit): UnitSystem = if (unit == DistanceUnit.Mi) Imperial else Metric

        /** First-run default: miles where people think in miles (US and UK), kilometres elsewhere. */
        fun default(locale: Locale = Locale.getDefault()): UnitSystem =
            if (locale.country.uppercase() in imperialRegions) Imperial else Metric
    }
}

/**
 * 12-hour or 24-hour clock. The API always speaks 24-hour `HH:mm`; this only affects display
 * (and the clock times the server writes into plan notes).
 */
@Serializable(with = TimeFormat.Serializer::class)
enum class TimeFormat(val wire: String) {
    H24("24h"), H12("12h");

    val label: String get() = if (this == H12) "12H" else "24H"
    val accessibilityName: String get() = if (this == H12) "12-hour clock" else "24-hour clock"

    object Serializer : WireEnumSerializer<TimeFormat>("TimeFormat", entries, { it.wire })

    companion object {
        fun fromWire(raw: String?): TimeFormat? = Serializer.fromWire(raw)

        /**
         * First-run default from the locale's short time pattern: an `a` (AM/PM marker) means a
         * 12-hour clock. The app prefers the phone's own 24-hour switch when it can read it.
         */
        fun default(locale: Locale = Locale.getDefault()): TimeFormat {
            val pattern = DateTimeFormatterBuilder.getLocalizedDateTimePattern(
                null, FormatStyle.SHORT, IsoChronology.INSTANCE, locale,
            )
            return if (pattern.contains('a') || pattern.contains('B')) H12 else H24
        }
    }
}

/** Its own preference, never inferred from km / mi. */
@Serializable(with = TemperatureUnit.Serializer::class)
enum class TemperatureUnit(val wire: String) {
    Celsius("celsius"), Fahrenheit("fahrenheit");

    val label: String get() = if (this == Fahrenheit) "°F" else "°C"
    val accessibilityName: String get() = if (this == Fahrenheit) "Fahrenheit" else "Celsius"

    object Serializer : WireEnumSerializer<TemperatureUnit>("TemperatureUnit", entries, { it.wire })

    companion object {
        /** Regions that use Fahrenheit day to day. */
        internal val fahrenheitRegions = setOf("US", "BS", "BZ", "KY", "PW", "LR", "FM", "MH")

        fun fromWire(raw: String?): TemperatureUnit? = Serializer.fromWire(raw)

        fun default(locale: Locale = Locale.getDefault()): TemperatureUnit =
            if (locale.country.uppercase() in fahrenheitRegions) Fahrenheit else Celsius
    }
}

/** Search radius as the user sees it; the API validates 100 m – 100 mi. */
@Serializable
data class Radius(val value: Double, val unit: DistanceUnit) {
    val meters: Double get() = value * unit.metersPerUnit

    val isValid: Boolean
        get() = value.isFinite() && meters >= MIN_METERS - 0.001 && meters <= MAX_METERS + 0.001

    /** Pulled into the unit's range and snapped to the radius scale. */
    fun snapped(): Radius {
        val safe = if (value.isFinite()) value else Default.meters / unit.metersPerUnit
        return Radius(RadiusScale.snap(safe, unit), unit)
    }

    fun clamped(): Radius = snapped()

    /** Same distance expressed in another unit, at the nearest sensible step. */
    fun converted(newUnit: DistanceUnit): Radius =
        if (newUnit == unit) this else fromMeters(meters, newUnit).snapped()

    fun stepped(direction: Int): Radius = Radius(RadiusScale.stepped(value, direction, unit), unit)

    /**
     * Hint beside the radius: walking time only while the radius is walkable (≤ 5 km / 3 mi),
     * driving time at 50 km/h when driving, otherwise nothing.
     */
    fun travelHint(mode: TravelMode): String? = when (mode) {
        TravelMode.Walk -> {
            if (value > (if (unit == DistanceUnit.Km) 5.0 else 3.0) + 1e-9) null
            else "≈ ${Format.walk(Format.walkMinutes(meters))} on foot"
        }
        TravelMode.Drive -> {
            val minutes = max(1, ceil(meters / (50_000.0 / 60)).toInt())
            "≈ ${Format.walk(minutes)} by car"
        }
    }

    /** Slider / radar range in the current unit. */
    val sliderRange: ClosedFloatingPointRange<Double> get() = unit.radiusRange

    /** `2 km`, `0.5 mi` */
    val displayText: String get() = "${Format.trimmed(value)} ${unit.wire}"

    companion object {
        const val MIN_METERS = 100.0
        const val MAX_METERS = 160_934.4
        val Default = Radius(2.0, DistanceUnit.Km)

        fun fromMeters(meters: Double, unit: DistanceUnit) = Radius(meters / unit.metersPerUnit, unit)

        fun step(value: Double): Double = RadiusScale.step(value)
    }
}

object Format {
    internal const val WALKING_METERS_PER_MINUTE = 80.0

    private val weekdays = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")
    private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /**
     * `2026-10-05` → `Mon 5 Oct`. Locale-independent like the rest of the mono labels, and the
     * same wording the web plan header uses, so a plan shared from one reads the same on the
     * other. Anything that is not a date comes back unchanged.
     */
    fun planDate(date: String): String {
        val parts = date.split("-").map { it.toIntOrNull() }
        if (parts.size != 3 || parts.any { it == null }) return date
        val (year, month, day) = parts.map { it!! }
        if (month !in 1..12) return date
        val moment = try {
            LocalDate.of(year, month, 1).plusDays((day - 1).toLong())
        } catch (_: Exception) {
            return date
        }
        // Like the iPhone, an impossible day rolls over into the next month for the weekday,
        // while the printed day and month stay as written.
        return "${weekdays[moment.dayOfWeek.value - 1]} $day ${months[month - 1]}"
    }

    /** One decimal, without a trailing `.0`. Locale-independent on purpose (mono UI labels). */
    internal fun trimmed(value: Double): String {
        val rounded = (value * 10).roundedHalfAway() / 10
        return if (rounded == rounded.roundedHalfAway()) rounded.toLong().toString()
        else String.format(Locale.ROOT, "%.1f", rounded)
    }

    /** `350 m` / `1.2 km`, or `500 ft` / `0.8 mi`. */
    fun distance(meters: Double, unit: DistanceUnit): String {
        val m = max(0.0, meters)
        return when (unit) {
            DistanceUnit.Km -> {
                if (m < 1_000) {
                    val rounded = if (m < 100) m.roundedHalfAway() else (m / 10).roundedHalfAway() * 10
                    // 995–999 m would otherwise print "1000 m".
                    if (rounded >= 1_000) "1 km" else "${rounded.toInt()} m"
                } else {
                    "${trimmed(m / 1_000)} km"
                }
            }
            DistanceUnit.Mi -> {
                val miles = m / DistanceUnit.Mi.metersPerUnit
                if (miles < 0.1) {
                    val feet = (m * 3.28084 / 10).roundedHalfAway() * 10
                    "${feet.toInt()} ft"
                } else {
                    "${trimmed(miles)} mi"
                }
            }
        }
    }

    /** `6 min`, `1 h 5 min` */
    fun walk(minutes: Int): String {
        val total = max(1, minutes)
        if (total < 60) return "$total min"
        val hours = total / 60
        val rest = total % 60
        return if (rest == 0) "$hours h" else "$hours h $rest min"
    }

    /** `7 min`, or `≈7 min` for a straight-line estimate. */
    fun travel(minutes: Int, estimated: Boolean): String = (if (estimated) "≈" else "") + walk(minutes)

    /**
     * Google Maps directions from the user's real position. `destination_place_id` is only sent
     * for real Place ids: the API's mock providers use ids starting with `mock-`.
     */
    fun directionsUrl(origin: Coordinate, venue: Venue, mode: TravelMode): String {
        val items = mutableListOf(
            "api" to "1",
            "origin" to "${origin.lat},${origin.lng}",
            "destination" to "${venue.location.lat},${venue.location.lng}",
        )
        if (!venue.id.startsWith("mock-")) items += "destination_place_id" to venue.id
        items += "travelmode" to mode.googleMapsValue
        return "https://www.google.com/maps/dir/?" + Url.query(items)
    }

    /** Fallback when the API value is missing: ~80 m per minute on foot. */
    fun walkMinutes(meters: Double): Int = max(1, ceil(max(0.0, meters) / WALKING_METERS_PER_MINUTE).toInt())

    /** `5h 28m` for the Daylight tile; `—` once the sun is down. */
    fun daylight(remainingMinutes: Int): String {
        if (remainingMinutes <= 0) return "—"
        return "${remainingMinutes / 60}h ${String.format(Locale.ROOT, "%02d", remainingMinutes % 60)}m"
    }

    /** `22°` in the chosen temperature unit; `—` when there is no reading. */
    fun temperature(weather: Weather?, unit: TemperatureUnit): String {
        weather ?: return "—"
        val value = if (unit == TemperatureUnit.Fahrenheit) weather.temperatureF else weather.temperatureC
        return "${value.roundedHalfAway().toInt()}°"
    }

    /**
     * THE clock formatter: every time on screen goes through here.
     * `clock("14:05", H12)` → `2:05 PM`; `24:00` is midnight: `12:00 AM` in 12-hour, kept as
     * `24:00` in 24-hour. Anything that is not `HH:mm` comes back unchanged.
     */
    fun clock(hhmm: String, format: TimeFormat): String {
        val minutes = HoursLogic.minutes(hhmm) ?: return hhmm
        return clock(minutes, format)
    }

    /** Minutes since midnight; values past 24:00 wrap (an after-midnight close). */
    fun clock(minutes: Int, format: TimeFormat): String {
        if (format != TimeFormat.H12) return HoursLogic.clockText(minutes)
        val day = 24 * 60
        val wrapped = ((minutes % day) + day) % day
        val hour = wrapped / 60
        val hour12 = if (hour % 12 == 0) 12 else hour % 12
        return "$hour12:${String.format(Locale.ROOT, "%02d", wrapped % 60)} ${if (hour < 12) "AM" else "PM"}"
    }

    /** Two-digit mono index shown on rows and pins: `01`. */
    fun index(position: Int): String = String.format(Locale.ROOT, "%02d", position)

    /**
     * Labelled coordinates for the location pill when no place name is known:
     * `LAT 42.2076 · LNG -83.3608`.
     */
    fun pillCoordinates(coordinate: Coordinate): String =
        String.format(Locale.ROOT, "LAT %.4f · LNG %.4f", coordinate.lat, coordinate.lng)

    /**
     * True for the API's unnamed-fix fallback label (`"38.7118, -9.1300"`) and anything else that
     * is just a pair of numbers.
     */
    fun isCoordinateLabel(label: String): Boolean {
        val parts = label.split(",")
        if (parts.size != 2) return false
        return parts.all { part ->
            val text = part.trim(' ', '\t')
            text.isNotEmpty() && text.toDoubleOrNull() != null && !text.endsWith('d') && !text.endsWith('f') &&
                !text.endsWith('D') && !text.endsWith('F')
        }
    }

    /** Fallback pill label for a fix that could not be named. */
    fun coordinateLabel(coordinate: Coordinate): String =
        String.format(Locale.ROOT, "%.4f, %.4f", coordinate.lat, coordinate.lng)
}

/** Query strings for the links the app opens, encoded the way `URLComponents` encodes them. */
object Url {
    private const val ALLOWED = "-._~!$'()*+,;:@/?"

    fun encode(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val char = (byte.toInt() and 0xFF).toChar()
            if (char.isLetterOrDigit() && char.code < 128 || char in ALLOWED) append(char)
            else append('%').append(String.format(Locale.ROOT, "%02X", byte.toInt() and 0xFF))
        }
    }

    fun query(items: List<Pair<String, String>>): String = items.joinToString("&") { (name, value) ->
        "${encode(name)}=${encode(value)}"
    }

    /** One path segment: only unreserved characters pass, so a value can never add a segment. */
    fun pathSegment(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val char = (byte.toInt() and 0xFF).toChar()
            if (char.isLetterOrDigit() && char.code < 128) append(char)
            else append('%').append(String.format(Locale.ROOT, "%02X", byte.toInt() and 0xFF))
        }
    }
}
