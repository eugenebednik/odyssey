package com.eugenebednik.odyssey.core

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlinx.serialization.Serializable

/** JavaScript's `Math.round`: halves go up. Kotlin's `round()` sends them to the even neighbour. */
private fun Double.rounded(): Long = floor(this + 0.5).toLong()

/** No-break space, between a number and AM / PM: the two never end up on different lines. */
internal const val NBSP = "\u00A0"

@Serializable(with = DistanceUnit.Serializer::class)
enum class DistanceUnit(val wire: String, val metersPerUnit: Double) {
    Km("km", 1_000.0),
    Mi("mi", 1_609.344);

    object Serializer : WireEnumSerializer<DistanceUnit>("DistanceUnit", entries, { it.wire })

    companion object {
        fun fromWire(raw: String?): DistanceUnit? = Serializer.fromWire(raw)
    }
}

/** A search radius as the API takes it. People choose a [Reach]. */
@Serializable
data class Radius(val value: Double, val unit: DistanceUnit) {
    val meters: Double get() = value * unit.metersPerUnit
}

/** How distances are shown: everything follows it, except the temperature. */
@Serializable(with = UnitSystem.Serializer::class)
enum class UnitSystem(val wire: String) {
    Metric("metric"), Imperial("imperial");

    val distanceUnit: DistanceUnit get() = if (this == Imperial) DistanceUnit.Mi else DistanceUnit.Km

    /** What the choice in the menu is called. */
    val label: String get() = if (this == Imperial) "Miles" else "Km"

    object Serializer : WireEnumSerializer<UnitSystem>("UnitSystem", entries, { it.wire })

    companion object {
        /** Regions that think in miles: the US measurement system, and the UK's. */
        private val imperialRegions = setOf("US", "GB", "LR", "MM")

        fun fromWire(raw: String?): UnitSystem? = Serializer.fromWire(raw)

        fun of(unit: DistanceUnit): UnitSystem = if (unit == DistanceUnit.Mi) Imperial else Metric

        /** First-run default: miles where people think in miles (US and UK), kilometres elsewhere. */
        fun default(locale: Locale = Locale.getDefault()): UnitSystem =
            if (locale.country.uppercase() in imperialRegions) Imperial else Metric
    }
}

/**
 * 12-hour or 24-hour clock. The API always speaks 24-hour `HH:mm`; this only affects display
 * (and the clock times the server writes into its sentences).
 */
@Serializable(with = TimeFormat.Serializer::class)
enum class TimeFormat(val wire: String) {
    H24("24h"), H12("12h");

    /** The choice in the menu is its own example. */
    val label: String get() = Format.clock("13:30", this)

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

    object Serializer : WireEnumSerializer<TemperatureUnit>("TemperatureUnit", entries, { it.wire })

    companion object {
        /** Regions that use Fahrenheit day to day. */
        private val fahrenheitRegions = setOf("US", "BS", "BZ", "KY", "PW", "LR", "FM", "MH")

        fun fromWire(raw: String?): TemperatureUnit? = Serializer.fromWire(raw)

        fun default(locale: Locale = Locale.getDefault()): TemperatureUnit =
            if (locale.country.uppercase() in fahrenheitRegions) Fahrenheit else Celsius
    }
}

/** Everything the app writes out: numbers, times and the short texts made of them. */
object Format {
    /** "1 place", "4 places". */
    fun plural(n: Int, one: String, many: String = "${one}s"): String = "$n ${if (n == 1) one else many}"

    /** "Your place stays", "Your 3 places stay": the promise that nothing picked is ever lost. */
    fun yourPlaces(count: Int, one: String, many: String): String = if (count == 1) "Your place $one" else "Your $count places $many"

    /** One decimal, without a trailing `.0`. */
    private fun trimmed(value: Double): String =
        BigDecimal(value).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()

    /** `350 m` / `1.2 km`, or `500 ft` / `0.8 mi`. */
    fun distance(meters: Double, unit: DistanceUnit): String = when (unit) {
        DistanceUnit.Km -> {
            // Rounded first, then the unit is chosen: 996 m is "1 km", not "1000 m".
            val rounded = max(10, (meters / 10).rounded() * 10)
            if (rounded < 1000) "$rounded m" else "${trimmed(meters / unit.metersPerUnit)} km"
        }
        DistanceUnit.Mi -> {
            val miles = meters / unit.metersPerUnit
            if (miles < 0.1) "${max(10, (meters * 3.28084 / 10).rounded() * 10)} ft" else "${trimmed(miles)} mi"
        }
    }

    /** For somebody who is far away: "17 km", "5,570 km". */
    fun roughDistance(meters: Double, unit: DistanceUnit): String {
        val far = meters / unit.metersPerUnit
        if (far < 10) return distance(meters, unit)
        val rounded = if (far < 100) far.rounded() else (far / 10).rounded() * 10
        return String.format(Locale.US, "%,d %s", rounded, unit.wire)
    }

    /** "45 min", "1 h", "1 h 15 min". */
    fun minutes(minutes: Int): String {
        val total = max(0, minutes)
        val hours = total / 60
        val rest = total % 60
        return when {
            hours == 0 -> "$rest min"
            rest == 0 -> "$hours h"
            else -> "$hours h $rest min"
        }
    }

    /** "30 min walk", "20 min drive". */
    fun travel(minutes: Int, mode: TravelMode): String = "${minutes(minutes)} ${mode.wire}"

    // region Times

    /**
     * THE clock formatter: every time on screen goes through here. "14:05" → "14:05" | "2:05 PM",
     * "18:00" → "18:00" | "6 PM". A midnight close, "24:00", reads "24:00" | "12 AM". Anything
     * that is no time comes back unchanged.
     */
    fun clock(hhmm: String?, format: TimeFormat): String {
        if (hhmm.isNullOrEmpty()) return ""
        if (format == TimeFormat.H24) return hhmm
        val total = HoursLogic.minutes(hhmm) ?: return hhmm
        val hour = total / 60 % 24
        val minute = total % 60
        val shown = if (hour % 12 == 0) 12 else hour % 12
        val past = if (minute == 0) "" else ":${minute.toString().padStart(2, '0')}"
        return "$shown$past$NBSP${if (hour < 12) "AM" else "PM"}"
    }

    /** "12:51 – 1:36 PM"; "11 AM – 1 PM" when the halves of the day differ; "12:51 – 13:36". */
    fun clockRange(from: String, to: String, format: TimeFormat): String {
        val start = clock(from, format)
        val end = clock(to, format)
        val shared = format == TimeFormat.H12 && start.takeLast(3) == end.takeLast(3)
        return "${if (shared) start.dropLast(3) else start} – $end"
    }

    /** "Now, 12:40 PM", "Today, 6 PM", "Tomorrow, 10 AM", "Fri, 11 AM", and "Jan 4, 11 AM" a week or more away. */
    fun whenText(chosen: WallClock?, now: WallClock, format: TimeFormat): String {
        if (chosen == null) return "Now, ${now.clockText(format)}"
        val day = chosen.dateKey
        val name = when (CalendarDay.number(day) - CalendarDay.number(now.dateKey)) {
            0L -> "Today"
            1L -> "Tomorrow"
            in 2L..6L -> CalendarDay.weekdayName(day).take(3)
            else -> CalendarDay.monthDay(day)
        }
        return "$name, ${chosen.clockText(format)}"
    }

    /** The same inside a sentence: "Hours are for tomorrow, 10 AM." */
    fun whenInSentence(chosen: WallClock, now: WallClock, format: TimeFormat): String {
        val day = chosen.dateKey
        val name = when (CalendarDay.number(day) - CalendarDay.number(now.dateKey)) {
            0L -> "today"
            1L -> "tomorrow"
            else -> CalendarDay.text(day)
        }
        return "$name, ${chosen.clockText(format)}"
    }

    /** When a day starts, above that day: "Today, 3:25 PM", "Yesterday, 12:10 PM", "Sat, Dec 26, 9 AM". */
    fun dayStart(start: WallClock, now: WallClock, format: TimeFormat): String {
        val day = start.dateKey
        val name = when (CalendarDay.number(day) - CalendarDay.number(now.dateKey)) {
            -1L -> "Yesterday"
            0L -> "Today"
            1L -> "Tomorrow"
            else -> CalendarDay.text(day)
        }
        return "$name, ${start.clockText(format)}"
    }

    // endregion

    // region What is known about a place

    /** 1 to 4. No currency signs: the API names no currency, and "€€" in New York is wrong. */
    fun price(level: Int?): String? = when (level) {
        1 -> "low prices"
        2 -> "medium prices"
        3 -> "high prices"
        4 -> "very high prices"
        else -> null
    }

    /** "★ 4.8 from 5,210 reviews · medium prices", or as much of it as is known. */
    fun rating(venue: Venue): String? {
        val count = venue.ratingCount ?: 0
        val from = if (count > 0) " from ${String.format(Locale.US, "%,d", count)} ${if (count == 1) "review" else "reviews"}" else ""
        val stars = venue.rating?.let { "★ ${String.format(Locale.US, "%.1f", it)}$from" }
        return listOfNotNull(stars, price(venue.priceLevel)).joinToString(" · ").ifEmpty { null }
    }

    /** "Try: Water Lilies room (praised in reviews)" */
    fun tryText(item: TryThis): String =
        "Try: ${item.name} (${if (item.source == TryThis.Source.Reviews) "praised in reviews" else "widely known"})"

    // endregion

    /**
     * "46°F and clear. Dark from 4:32 PM." when deciding what to do; [short] is the end of the
     * day's own line: "46°F, dark from 4:32 PM." Parts the server does not know are left out.
     */
    fun weather(sky: ContextResponse?, unit: TemperatureUnit, format: TimeFormat, short: Boolean = false): String? {
        val now = sky?.weather
        val degrees = now?.let {
            "${(if (unit == TemperatureUnit.Fahrenheit) it.temperatureF else it.temperatureC).rounded()}${unit.label}"
        }
        val dark = sky?.daylight?.let { "ark from ${clock(it.sunset, format)}" }
        if (short) {
            val end = dark?.let { if (degrees == null) "D$it" else "d$it" }
            return listOfNotNull(degrees, end).joinToString(", ").ifEmpty { null }?.let { "$it." }
        }
        val first = degrees?.let {
            val condition = now.condition.lowercase(Locale.ROOT)
            if (condition.isEmpty()) "$it." else "$it and $condition."
        }
        return listOfNotNull(first, dark?.let { "D$it." }).joinToString(" ").ifEmpty { null }
    }

    /**
     * Google Maps directions. Without [from] Google starts where the phone is, which is what
     * somebody on the way wants, and keeps their position out of the link. Without [mode] it offers every
     * way of travelling, a flight included.
     */
    fun directionsUrl(to: MapPlace, mode: TravelMode?, from: MapPlace? = null): String {
        fun text(at: Coordinate) = "${at.lat},${at.lng}"
        val items = mutableListOf("api" to "1")
        if (from != null) {
            items += "origin" to text(from.at)
            from.placeId?.let { items += "origin_place_id" to it }
        }
        items += "destination" to text(to.at)
        to.placeId?.let { items += "destination_place_id" to it }
        if (mode != null) items += "travelmode" to mode.googleMapsValue
        return "https://www.google.com/maps/dir/?" + Url.query(items)
    }
}

/** Where a map link leads: a place, with its Google Places id when it has one. */
data class MapPlace(val at: Coordinate, val id: String? = null) {
    /** Mock providers hand out made-up ids; a real one pins the exact venue. */
    internal val placeId: String? get() = id?.takeIf { it.isNotEmpty() && !it.startsWith("mock-") }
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

    /** One path segment: only letters, digits and the hyphen of an id pass, so a value can never add a segment. */
    fun pathSegment(value: String): String = buildString {
        for (byte in value.encodeToByteArray()) {
            val char = (byte.toInt() and 0xFF).toChar()
            if ((char.isLetterOrDigit() && char.code < 128) || char == '-') append(char)
            else append('%').append(String.format(Locale.ROOT, "%02X", byte.toInt() and 0xFF))
        }
    }
}
