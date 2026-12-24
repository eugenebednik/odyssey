package com.eugenebednik.odyssey.core

import java.util.Locale

/**
 * [Soon] is open too. [Later] opens on that day, but not yet. [Closed] is over for that day, so
 * there is nothing to add; [Unknown] is not closed: many parks have no hours at all.
 */
enum class StatusKind(internal val rank: Int) {
    // What can be visited comes first; "unknown" is a maybe, so it goes above "closed" only.
    Open(0), Soon(0), Later(1), Unknown(2), Closed(3)
}

/** Whether a place is open at one minute of one day. */
data class PlaceStatus(
    val kind: StatusKind,
    /** The day it is about. */
    val date: String,
    /** `HH:mm`, for [StatusKind.Later]. */
    val opens: String? = null,
    /**
     * `HH:mm`: when it closes or, for [StatusKind.Closed], since when it is. Null = not today and not
     * tomorrow, or closed all day.
     */
    val closes: String? = null,
    /** Open around the clock on every day that is known, not only today and tomorrow. */
    val neverCloses: Boolean = false,
) {
    /** [today] is the date at the place now: "Closed today" is not for another day. */
    fun text(today: String, format: TimeFormat): String {
        val closing = Format.clock(closes, format)
        return when (kind) {
            StatusKind.Open -> when {
                closing.isNotEmpty() -> "Open until $closing"
                neverCloses -> "Open 24 hours"
                else -> "Open past midnight"
            }
            StatusKind.Soon -> "Closes soon, at $closing"
            StatusKind.Later -> "Opens at ${Format.clock(opens, format)}, closes $closing"
            StatusKind.Closed -> when {
                closing.isNotEmpty() -> "Closed since $closing"
                date == today -> "Closed today"
                else -> "Closed on ${CalendarDay.weekdayName(date)}"
            }
            StatusKind.Unknown -> "Hours unknown"
        }
    }
}

/**
 * Status and order worked out on the phone from the hours that came with the list, so that a new
 * date or time needs no new search.
 */
object HoursLogic {
    /** Closes within this many minutes: "Closes soon". */
    const val CLOSING_SOON_MINUTES = 90

    /** A window from midnight to before this is the night before, not a morning of its own. */
    private const val EARLY_MORNING = 6 * 60
    private const val DAY = 24 * 60

    private data class Span(val open: Int, val close: Int)

    /** `HH:mm` → minutes since midnight. Accepts `24:00`. */
    fun minutes(text: String): Int? {
        val parts = text.split(":")
        if (parts.size != 2 || parts[0].length !in 1..2 || parts[1].length != 2) return null
        if (!parts.all { part -> part.all { it in '0'..'9' } }) return null
        val h = parts[0].toInt()
        val m = parts[1].toInt()
        if (h !in 0..24 || m !in 0..59 || (h == 24 && m != 0)) return null
        return h * 60 + m
    }

    /** Minutes → `HH:mm`, wrapping past midnight. */
    fun clockText(minutes: Int): String {
        val m = Math.floorMod(minutes, DAY)
        return String.format(Locale.ROOT, "%02d:%02d", m / 60, m % 60)
    }

    /** Windows as minutes of their day; a close at or before the open rolls past midnight. Malformed ones are dropped. */
    private fun spans(windows: List<HoursWindow>): List<Span> = windows.mapNotNull { window ->
        val open = minutes(window.open) ?: return@mapNotNull null
        val close = minutes(window.close) ?: return@mapNotNull null
        Span(open, if (close <= open) close + DAY else close)
    }.sortedBy { it.open }

    /** The windows of a date: that date itself, else its weekday in an ordinary week, else null = unknown. */
    fun windowsOn(hours: Hours, date: String): List<HoursWindow>? =
        hours.week?.firstOrNull { it.date == date }?.windows
            ?: hours.usual?.firstOrNull { it.weekday == CalendarDay.weekday(date) }?.windows

    /** The day before or after, from the same list as the day itself: a holiday beats the ordinary week on both sides. */
    private fun neighbour(hours: Hours, date: String, days: Int): List<HoursWindow> {
        val other = CalendarDay.adding(days, date)
        val week = hours.week
        if (week != null && week.any { it.date == date }) return week.firstOrNull { it.date == other }?.windows ?: emptyList()
        return windowsOn(hours, other) ?: emptyList()
    }

    /** Said of all the days that can be asked about next, so it has to be true of each of them. */
    private fun neverCloses(hours: Hours): Boolean {
        val known = hours.week.orEmpty().map { it.windows } + hours.usual.orEmpty().map { it.windows }
        return if (known.isEmpty()) hours.alwaysOpen else known.all { windows -> spans(windows).any { it.open == 0 && it.close >= DAY } }
    }

    fun status(hours: Hours, at: WallClock): PlaceStatus = status(hours, at.dateKey, at.minutesOfDay)

    /** Whether a place is open on [date] at [minutes] after midnight, by the clock at the place. */
    fun status(hours: Hours, date: String, minutes: Int): PlaceStatus {
        fun status(kind: StatusKind, opens: Int? = null, closes: Int? = null) = PlaceStatus(
            kind, date,
            opens = opens?.let(::clockText),
            // A midnight close is the end of this day, "24:00", not the beginning of it.
            closes = closes?.let { if (it == DAY) "24:00" else clockText(it) },
        )

        val open = PlaceStatus(StatusKind.Open, date, neverCloses = neverCloses(hours))
        // The date's own hours come first: a place that never closes can be shut on a holiday.
        val windows = windowsOn(hours, date) ?: return if (hours.alwaysOpen) open else status(StatusKind.Unknown)
        if (open.neverCloses) return open

        // The night before can still be going on: a bar that closes at 2 is open at 1.
        val lastNight = spans(neighbour(hours, date, -1))
            .map { Span(it.open - DAY, it.close - DAY) }
            .filter { it.close > 0 }
        val spans = lastNight + spans(windows)

        val current = spans.filter { minutes >= it.open && minutes < it.close }.maxByOrNull { it.close }
        if (current != null) {
            var close = current.close
            // Midnight is not the end where the next day begins open.
            if (close == DAY) spans(neighbour(hours, date, 1)).firstOrNull { it.open == 0 }?.let { close += it.close }
            if (close >= 2 * DAY) return open
            return status(if (close - minutes <= CLOSING_SOON_MINUTES) StatusKind.Soon else StatusKind.Open, closes = close)
        }

        val next = spans.filter { it.open > minutes }.minByOrNull { it.open }
        if (next != null) return status(StatusKind.Later, next.open, next.close)
        // The end of last night is not when a place that stays shut today closed.
        val ofToday = spans.filter { it.open > 0 || it.close > EARLY_MORNING }
        return status(StatusKind.Closed, closes = ofToday.maxOfOrNull { it.close })
    }

    /** What can be visited comes first, in the server's own order. */
    fun sorted(venues: List<Venue>, at: WallClock): List<Venue> = venues.sortedBy { status(it.hours, at).kind.rank }
}
