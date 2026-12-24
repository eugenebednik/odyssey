package com.eugenebednik.odyssey.core

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/**
 * Wall-clock time at the searched location: the API's `localTime` (`YYYY-MM-DDTHH:mm`, no
 * offset). Always a time on the clock of the place, never of the phone.
 */
@Serializable(with = WallClock.Serializer::class)
data class WallClock(
    val year: Int,
    val month: Int,
    val day: Int,
    val hour: Int,
    val minute: Int,
) : Comparable<WallClock> {

    val localTimeString: String get() = "${dateKey}T$clockText"

    /** `YYYY-MM-DD` */
    val dateKey: String get() = String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day)

    /** `HH:mm` */
    val clockText: String get() = String.format(Locale.ROOT, "%02d:%02d", hour, minute)

    val minutesOfDay: Int get() = hour * 60 + minute

    /** For display: `14:20` or `2:20 PM`. */
    fun clockText(format: TimeFormat): String = Format.clock(clockText, format)

    /** Minutes on the wall clock from here to [other]; below 0 when that is earlier. */
    fun minutesTo(other: WallClock): Int =
        ((CalendarDay.number(other.dateKey) - CalendarDay.number(dateKey)) * 1440).toInt() + other.minutesOfDay - minutesOfDay

    /** Over already at [now], so there is nothing to look for then. This very minute is not. */
    fun hasPassed(now: WallClock): Boolean = this < now

    fun toLocalDateTime(): LocalDateTime? = try {
        LocalDateTime.of(year, month, day, hour, minute)
    } catch (_: Exception) {
        null
    }

    /** The moment this wall-clock time names in [zone]. */
    fun toInstant(zone: ZoneId): Instant? = toLocalDateTime()?.atZone(zone)?.toInstant()

    override fun compareTo(other: WallClock): Int =
        compareValuesBy(this, other, { it.year }, { it.month }, { it.day }, { it.hour }, { it.minute })

    // The choices behind "When", all by the clock at the place.

    /** "This evening": 6 PM; from 5 PM on it means 8:30 PM; from 8 PM on there is none left. */
    val thisEvening: WallClock?
        get() = when {
            hour >= 20 -> null
            hour < 17 -> at(dateKey, 18 * 60)
            else -> at(dateKey, 20 * 60 + 30)
        }

    val tomorrowMorning: WallClock get() = at(dateKey, (24 + 10) * 60)

    /** Where the fields of "Another day or time" start. */
    val anotherTime: WallClock get() = at(dateKey, (24 + 11) * 60)

    /** Written as the API writes it, on this phone too. */
    object Serializer : KSerializer<WallClock> {
        override val descriptor: SerialDescriptor = PrimitiveSerialDescriptor("WallClock", PrimitiveKind.STRING)

        override fun serialize(encoder: Encoder, value: WallClock) = encoder.encodeString(value.localTimeString)

        override fun deserialize(decoder: Decoder): WallClock {
            val text = decoder.decodeString()
            return parse(text) ?: throw SerializationException("Not a local time: $text")
        }
    }

    companion object {
        /** [minutes] after midnight on [date]; what is past midnight belongs to the days after it. */
        fun at(date: String, minutes: Int = 0): WallClock {
            val day = CalendarDay.parse(CalendarDay.adding(Math.floorDiv(minutes, 1440), date))
            val rest = Math.floorMod(minutes, 1440)
            return WallClock(day.year, day.monthValue, day.dayOfMonth, rest / 60, rest % 60)
        }

        fun of(dateTime: LocalDateTime) =
            WallClock(dateTime.year, dateTime.monthValue, dateTime.dayOfMonth, dateTime.hour, dateTime.minute)

        /** What the clocks in [zone] read at [instant]. */
        fun of(instant: Instant, zone: ZoneId): WallClock =
            of(LocalDateTime.ofInstant(instant, zone))

        /** Parses `YYYY-MM-DDTHH:mm`; rejects out-of-range fields and impossible dates. */
        fun parse(text: String): WallClock? {
            val parts = text.split("T")
            if (parts.size != 2) return null
            val d = parts[0].split("-")
            val t = parts[1].split(":")
            if (d.size != 3 || t.size != 2) return null
            if (d[0].length != 4 || d[1].length != 2 || d[2].length != 2 || t[0].length != 2 || t[1].length != 2) return null
            if (!(d + t).all { part -> part.all { it in '0'..'9' } }) return null
            val y = d[0].toInt()
            val mo = d[1].toInt()
            val da = d[2].toInt()
            val h = t[0].toInt()
            val mi = t[1].toInt()
            if (mo !in 1..12 || h !in 0..23 || mi !in 0..59 || da !in 1..daysIn(mo, y)) return null
            return WallClock(y, mo, da, h, mi)
        }

        internal fun daysIn(month: Int, year: Int): Int = when (month) {
            2 -> if ((year % 4 == 0 && year % 100 != 0) || year % 400 == 0) 29 else 28
            4, 6, 9, 11 -> 30
            else -> 31
        }
    }
}

/** A zone id this phone can tell the time in, or null. An old phone may not know a new one. */
fun zoneOrNull(id: String?): ZoneId? {
    if (id.isNullOrEmpty()) return null
    return try {
        ZoneId.of(id)
    } catch (_: DateTimeException) {
        null
    }
}

/**
 * Dates as the API writes them, `YYYY-MM-DD`. They are counted as calendar days, never as 24
 * hours of a clock: on the two nights a year the clocks change, a day is 23 or 25 hours long.
 */
object CalendarDay {
    private val weekdays = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
    private val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")

    /** What is no date reads as 1970-01-01: it comes from a server, and is not worth a crash. */
    internal fun parse(date: String): LocalDate = try {
        LocalDate.parse(date)
    } catch (_: DateTimeException) {
        LocalDate.ofEpochDay(0)
    }

    /** Days since 1970-01-01, so that dates can be counted on from. */
    fun number(date: String): Long = parse(date).toEpochDay()

    fun adding(days: Int, date: String): String = parse(date).plusDays(days.toLong()).toString()

    /** 1 = Monday to 7 = Sunday, as in the API's `usual` hours. */
    fun weekday(date: String): Int = parse(date).dayOfWeek.value

    fun weekdayName(date: String): String = weekdays[weekday(date) - 1]

    /** "Dec 23" */
    fun monthDay(date: String): String = parse(date).let { "${months[it.monthValue - 1]} ${it.dayOfMonth}" }

    /** "Wed, Dec 23" */
    fun text(date: String): String = "${weekdayName(date).take(3)}, ${monthDay(date)}"
}
