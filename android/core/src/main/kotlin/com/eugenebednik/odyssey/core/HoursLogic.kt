package com.eugenebednik.odyssey.core

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Status derived on-device from `hours.today`, so moving the time setter updates every row and
 * pin without another API call. Strings match the design prototype exactly.
 */
data class DerivedHours(
    val status: HoursStatus,
    val statusText: String,
    /** e.g. `10:00–18:00`, `Open 24h`, or empty when unknown / closed all day. */
    val hoursText: String,
) {
    /** Closed venues get the grey pin / dot treatment. */
    val isClosed: Boolean get() = status == HoursStatus.Closed
}

/** One accent segment of the 3px hours bar, in percent of the track. */
data class HoursBarSegment(val start: Double, val width: Double)

object HoursLogic {
    const val CLOSING_SOON_MINUTES = 90

    /** The hours bar spans 08:00–24:00, as in the prototype. */
    const val BAR_START_MINUTES = 8 * 60
    const val BAR_END_MINUTES = 24 * 60

    internal const val MINUTES_PER_DAY = 24 * 60

    internal data class Window(val open: Int, val close: Int)

    /** `HH:mm` → minutes since midnight. Accepts `24:00`. */
    fun minutes(text: String): Int? {
        val parts = text.split(":")
        if (parts.size != 2 || parts[0].length != 2 || parts[1].length != 2) return null
        if (!parts.all { part -> part.all { it in '0'..'9' } }) return null
        val h = parts[0].toInt()
        val m = parts[1].toInt()
        if (h !in 0..24 || m !in 0..59 || (h == 24 && m != 0)) return null
        return h * 60 + m
    }

    /** Minutes → `HH:mm`; 1440 renders as `24:00`, anything later wraps past midnight. */
    fun clockText(minutes: Int): String {
        if (minutes == MINUTES_PER_DAY) return "24:00"
        val m = ((minutes % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY
        return String.format(Locale.ROOT, "%02d:%02d", m / 60, m % 60)
    }

    /**
     * Today's windows as (open, close) minutes, close extended past 1440 for after-midnight
     * closes, sorted by opening time. Malformed windows are dropped.
     */
    internal fun windows(hours: Hours): List<Window> = hours.today.mapNotNull { window ->
        val open = minutes(window.open) ?: return@mapNotNull null
        var close = minutes(window.close) ?: return@mapNotNull null
        if (close <= open) close += MINUTES_PER_DAY
        Window(open, close)
    }.sortedBy { it.open }

    fun derive(hours: Hours, minutesOfDay: Int, timeFormat: TimeFormat = TimeFormat.H24): DerivedHours {
        fun clock(minutes: Int) = Format.clock(minutes, timeFormat)

        if (hours.alwaysOpen) return DerivedHours(HoursStatus.Open, "Always open", "Open 24h")
        val windows = windows(hours)
        if (windows.isEmpty()) {
            // No usable windows: either genuinely unknown, or closed all day.
            if (hours.status == HoursStatus.Unknown) return DerivedHours(HoursStatus.Unknown, "Hours unknown", "")
            return DerivedHours(HoursStatus.Closed, "Closed for today", "")
        }

        val text = windows.joinToString(", ") { "${clock(it.open)}–${clock(it.close)}" }

        // `now + 1440` also matches the tail of an after-midnight window (01:00 inside
        // 18:00–02:00), assuming last night's schedule equals tonight's.
        for (window in windows) {
            for (now in listOf(minutesOfDay, minutesOfDay + MINUTES_PER_DAY)) {
                if (now >= window.open && now < window.close) {
                    val remaining = window.close - now
                    val closes = clock(window.close)
                    if (remaining <= CLOSING_SOON_MINUTES) {
                        return DerivedHours(HoursStatus.ClosingSoon, "Closing soon · $closes", text)
                    }
                    return DerivedHours(HoursStatus.Open, "Open until $closes", text)
                }
            }
        }

        val next = windows.firstOrNull { it.open > minutesOfDay }
        if (next != null) return DerivedHours(HoursStatus.Closed, "Opens ${clock(next.open)}", text)
        return DerivedHours(HoursStatus.Closed, "Closed for today", text)
    }

    fun derive(hours: Hours, time: WallClock, timeFormat: TimeFormat = TimeFormat.H24): DerivedHours =
        derive(hours, time.minutesOfDay, timeFormat)

    /** Accent segments for the hours bar, clipped to the 08:00–24:00 scale. */
    fun barSegments(hours: Hours): List<HoursBarSegment> {
        if (hours.alwaysOpen) return listOf(HoursBarSegment(0.0, 100.0))
        val span = (BAR_END_MINUTES - BAR_START_MINUTES).toDouble()
        return windows(hours).mapNotNull { window ->
            val start = max(window.open, BAR_START_MINUTES)
            val end = min(window.close, BAR_END_MINUTES)
            if (end <= start) null
            else HoursBarSegment(
                start = (start - BAR_START_MINUTES) / span * 100,
                width = (end - start) / span * 100,
            )
        }
    }

    /** Position of the 1px "now" marker in percent of the track, clamped to the scale. */
    fun nowMarker(minutesOfDay: Int): Double {
        val span = (BAR_END_MINUTES - BAR_START_MINUTES).toDouble()
        return min(100.0, max(0.0, (minutesOfDay - BAR_START_MINUTES) / span * 100))
    }
}
