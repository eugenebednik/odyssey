package com.eugenebednik.odyssey.core

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Twin of web/tests/unit/time.test.ts.
class WallClockTest {
    private fun at(local: String) = WallClock.parse(local)!!

    @Test
    fun `reads and writes wall-clock time with no offset`() {
        val time = at("2026-09-20T14:05")
        assertEquals(WallClock(2026, 9, 20, 14, 5), time)
        assertEquals(listOf("2026-09-20T14:05", "2026-09-20", "14:05"), listOf(time.localTimeString, time.dateKey, time.clockText))
        assertEquals(845, time.minutesOfDay)
        assertEquals("2026-01-03T00:00", WallClock(2026, 1, 3, 0, 0).localTimeString)
    }

    @Test
    fun `validates shape and calendar`() {
        assertNotNull(WallClock.parse("2026-09-20T14:20"))
        val none = listOf(
            "2026-02-30T10:00", "2026-09-20T24:00", "2026-09-20T14:60", "2026-13-01T10:00", "2026-09-20 14:20", "2026-09-20T14:20:00Z", "",
        )
        for (text in none) assertNull(WallClock.parse(text), text)
    }

    @Test
    fun `reads the same instant on the clock of a zone`() {
        val instant = Instant.parse("2026-12-23T15:06:00Z")
        val expected = mapOf(
            "Europe/Lisbon" to "2026-12-23T15:06", "America/Los_Angeles" to "2026-12-23T07:06",
            // Tomorrow, and midnight is 00.
            "Asia/Tokyo" to "2026-12-24T00:06", "Asia/Kathmandu" to "2026-12-23T20:51",
        )
        for ((zone, local) in expected) assertEquals(local, WallClock.of(instant, ZoneId.of(zone)).localTimeString)
        // Summer time.
        assertEquals("2026-07-01T16:06", WallClock.of(Instant.parse("2026-07-01T15:06:00Z"), ZoneId.of("Europe/Lisbon")).localTimeString)
    }

    @Test
    fun `knows a zone from a word that is not one`() {
        assertEquals(ZoneId.of("Europe/Lisbon"), zoneOrNull("Europe/Lisbon"))
        for (other in listOf("Mars/Olympus_Mons", "", null)) assertNull(zoneOrNull(other), other)
    }

    // region Counting days

    @Test
    fun `goes over the end of a month, a year and a February`() {
        assertEquals("2027-01-01", CalendarDay.adding(1, "2026-12-31"))
        assertEquals("2027-02-28", CalendarDay.adding(-1, "2027-03-01"))
        assertEquals("2028-02-29", CalendarDay.adding(1, "2028-02-28"))
        // Two nights the clocks change in New York: still one day each.
        assertEquals("2026-03-09", CalendarDay.adding(2, "2026-03-07"))
        assertEquals("2026-11-02", CalendarDay.adding(2, "2026-10-31"))
    }

    @Test
    fun `names days`() {
        assertEquals(listOf(1, 3, 7, 3), listOf("2026-12-21", "2026-12-23", "2026-12-27", "1969-12-31").map(CalendarDay::weekday))
        assertEquals("Thursday", CalendarDay.weekdayName("2026-12-24"))
        assertEquals("Jan 4", CalendarDay.monthDay("2027-01-04"))
        assertEquals("Wed, Dec 23", CalendarDay.text("2026-12-23"))
    }

    @Test
    fun `counts minutes on the wall clock across midnight`() {
        assertEquals(45, at("2026-12-23T23:30").minutesTo(at("2026-12-24T00:15")))
        assertEquals(-20, at("2026-12-23T12:40").minutesTo(at("2026-12-23T12:20")))
        assertEquals("2026-12-24T02:00", WallClock.at("2026-12-23", 26 * 60).localTimeString)
    }

    // endregion

    // region The choices behind "When"

    @Test
    fun `this evening is 6 PM, from 5 PM on 8-30 PM, and from 8 PM on there is none`() {
        assertEquals(at("2026-12-23T18:00"), at("2026-12-23T12:40").thisEvening)
        assertEquals(at("2026-12-23T18:00"), at("2026-12-23T16:59").thisEvening)
        assertEquals(at("2026-12-23T20:30"), at("2026-12-23T17:00").thisEvening)
        assertNull(at("2026-12-23T20:00").thisEvening)
    }

    @Test
    fun `tomorrow, over the end of a year too`() {
        assertEquals(at("2027-01-01T10:00"), at("2026-12-31T23:59").tomorrowMorning)
        assertEquals(at("2026-12-24T11:00"), at("2026-12-23T12:40").anotherTime)
    }

    @Test
    fun `this very minute has not passed`() {
        assertTrue(at("2026-12-23T12:39").hasPassed(at("2026-12-23T12:40")))
        assertFalse(at("2026-12-23T12:40").hasPassed(at("2026-12-23T12:40")))
        assertTrue(at("2026-12-22T23:00").hasPassed(at("2026-12-23T00:10")))
    }

    // endregion

    // region On the clock

    @Test
    fun `formats a time both ways`() {
        val expected = mapOf(
            "00:05" to ("00:05" to "12:05 AM"), "09:30" to ("09:30" to "9:30 AM"), "12:00" to ("12:00" to "12 PM"), "12:30" to ("12:30" to "12:30 PM"),
            "18:00" to ("18:00" to "6 PM"), "23:59" to ("23:59" to "11:59 PM"), "24:00" to ("24:00" to "12 AM"),
        )
        for ((input, both) in expected) {
            assertEquals(both.first, Format.clock(input, TimeFormat.H24))
            // The number and AM / PM never end up on different lines.
            assertEquals(both.second.replace(" ", NBSP), Format.clock(input, TimeFormat.H12))
        }
    }

    @Test
    fun `ranges say AM or PM once when it is the same`() {
        assertEquals("12:51 – 1:36${S}PM", Format.clockRange("12:51", "13:36", TimeFormat.H12))
        assertEquals("11${S}AM – 1${S}PM", Format.clockRange("11:00", "13:00", TimeFormat.H12))
        assertEquals("12:51 – 13:36", Format.clockRange("12:51", "13:36", TimeFormat.H24))
    }

    @Test
    fun `leaves alone what is no time`() {
        assertEquals("", Format.clock(null, TimeFormat.H12))
        assertEquals("soon", Format.clock("soon", TimeFormat.H12))
    }

    @Test
    fun `default from the locale's hour cycle`() {
        assertEquals(TimeFormat.H12, TimeFormat.default(Locale.US))
        for (tag in listOf("en-GB", "de-DE", "ja-JP")) assertEquals(TimeFormat.H24, TimeFormat.default(Locale.forLanguageTag(tag)), tag)
        assertEquals("1:30${S}PM" to "13:30", TimeFormat.H12.label to TimeFormat.H24.label)
    }

    // endregion
}
