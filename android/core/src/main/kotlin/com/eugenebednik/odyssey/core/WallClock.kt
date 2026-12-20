package com.eugenebednik.odyssey.core

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

/**
 * Wall-clock time at the searched location: the API's `localTime` (`YYYY-MM-DDTHH:mm`, no
 * offset). Defaults to the device clock and is user-adjustable via the time setter.
 */
data class WallClock(
    val year: Int,
    val month: Int,
    val day: Int,
    val hour: Int,
    val minute: Int,
) : Comparable<WallClock> {

    val localTimeString: String get() = "${dateKey}T$clockText"

    /** `YYYY-MM-DD`: a change here means opening hours must be re-queried. */
    val dateKey: String get() = String.format(Locale.ROOT, "%04d-%02d-%02d", year, month, day)

    /** `HH:mm` */
    val clockText: String get() = String.format(Locale.ROOT, "%02d:%02d", hour, minute)

    val minutesOfDay: Int get() = hour * 60 + minute

    /** For display: `14:20` or `2:20 PM`. */
    fun clockText(format: TimeFormat): String = Format.clock(minutesOfDay, format)

    fun toLocalDateTime(): LocalDateTime? = try {
        LocalDateTime.of(year, month, day, hour, minute)
    } catch (_: Exception) {
        null
    }

    /** The moment this wall-clock time names in [zone]. */
    fun toInstant(zone: ZoneId = ZoneId.systemDefault()): Instant? = toLocalDateTime()?.atZone(zone)?.toInstant()

    override fun compareTo(other: WallClock): Int =
        compareValuesBy(this, other, { it.year }, { it.month }, { it.day }, { it.hour }, { it.minute })

    companion object {
        fun of(dateTime: LocalDateTime) =
            WallClock(dateTime.year, dateTime.monthValue, dateTime.dayOfMonth, dateTime.hour, dateTime.minute)

        /** What the clocks in [zone] read at [instant]. */
        fun of(instant: Instant, zone: ZoneId = ZoneId.systemDefault()): WallClock =
            of(LocalDateTime.ofInstant(instant, zone))

        fun now(): WallClock = of(LocalDateTime.now())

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
