package com.eugenebednik.odyssey.core

import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

// Twin of web/tests/unit/hours.test.ts.
class HoursLogicTest {
    private val museum = makeHours()

    private fun at(hour: Int, minute: Int = 0) = hour * 60 + minute
    private fun kind(hours: Hours, minutes: Int, date: String = DATE) = HoursLogic.status(hours, date, minutes).kind

    /** What a row says about a place with these hours. 23 December 2026 is a Wednesday, and today. */
    private fun says(hours: Hours, minutes: Int, date: String = DATE) =
        HoursLogic.status(hours, date, minutes).text(DATE, TimeFormat.H12).replace(NBSP, " ")

    @Test
    fun `open well before closing, and from the opening minute on`() {
        assertEquals(PlaceStatus(StatusKind.Open, DATE, opens = null, closes = "18:00"), HoursLogic.status(museum, DATE, at(12, 40)))
        assertEquals("Open until 6 PM", says(museum, at(12, 40)))
        assertEquals(StatusKind.Open, kind(museum, at(10)))
    }

    @Test
    fun `closes soon in the last ninety minutes both ends included`() {
        assertEquals(StatusKind.Open, kind(museum, at(16, 29)))
        assertEquals(StatusKind.Soon, kind(museum, at(16, 30)))
        assertEquals("Closes soon, at 6 PM", says(museum, at(17, 59)))
    }

    @Test
    fun `opens later says until when, so that a visit can be thought of`() {
        assertEquals("Opens at 10 AM, closes 6 PM", says(museum, at(9)))
        assertEquals(PlaceStatus(StatusKind.Later, DATE, opens = "10:00", closes = "18:00"), HoursLogic.status(museum, DATE, at(9)))
    }

    @Test
    fun `closed since, closed today, and closed on another day`() {
        assertEquals("Closed since 6 PM", says(museum, at(18)))
        assertEquals("Closed today", says(makeHours(emptyList()), at(12)))
        assertEquals("Closed on Thursday", says(makeHours(emptyList()), at(12), "2026-12-24"))
    }

    @Test
    fun `a midnight close is the end of the day`() {
        assertEquals("Opens at 5 PM, closes 12 AM", says(KITCHEN.hours, at(12, 40)))
        assertEquals("Open until 24:00", HoursLogic.status(KITCHEN.hours, DATE, at(20)).text(DATE, TimeFormat.H24))
        assertEquals(StatusKind.Soon, kind(KITCHEN.hours, at(22, 30)))
    }

    @Test
    fun `always open, and open around the clock from one day to the next`() {
        val allDay = makeHours(listOf(window("00:00", "24:00")))
        assertEquals("Open 24 hours", says(allDay.copy(alwaysOpen = true), at(3)))
        assertEquals("Open 24 hours", says(allDay, at(23, 30)))
        // Without a word about that date, "always" is what is known.
        assertEquals("Open 24 hours", says(UNKNOWN_HOURS.copy(alwaysOpen = true), at(3)))
    }

    @Test
    fun openPastMidnightIsNotOpen24Hours() {
        // Today and tomorrow around the clock, and shut the day after.
        val twoDays = makeHours(listOf(window("00:00", "24:00"))).onDates("2026-12-25" to emptyList())
        assertEquals("Open past midnight", says(twoDays, at(12)))
        assertEquals("Open until 12 AM", says(twoDays, at(12), "2026-12-24"))
        // Opens at ten this morning, and then stays open all of tomorrow.
        val sinceTen = makeHours(listOf(window("00:00", "24:00"))).onDates(DATE to listOf(window("10:00", "24:00")))
        assertEquals("Open past midnight", says(sinceTen, at(12)))
        // An ordinary week with a Sunday off is no "24 hours" either, whatever the seven dates say.
        assertEquals("Open past midnight", says(makeHours(listOf(window("00:00", "24:00"))).onWeekdays(7 to emptyList()).copy(week = null), at(12)))
        // And until two is until two.
        assertEquals("Open until 2 AM", says(makeHours(listOf(window("18:00", "02:00"))), at(20)))
    }

    @Test
    fun `shut on a holiday also when it never closes otherwise`() {
        val hours = makeHours(listOf(window("00:00", "24:00"))).copy(alwaysOpen = true).onDates("2026-12-24" to emptyList(), "2026-12-25" to listOf(window("12:00", "18:00")))
        assertEquals("Open until 12 AM", says(hours, at(12)))
        assertEquals(StatusKind.Closed, HoursLogic.status(hours, "2026-12-24", at(12)).kind)
        assertEquals(StatusKind.Later, HoursLogic.status(hours, "2026-12-25", at(9)).kind)
        assertEquals("18:00", HoursLogic.status(hours, "2026-12-25", at(12)).closes)
    }

    @Test
    fun `a day in two halves`() {
        val bistro = makeHours(listOf(window("19:00", "23:00"), window("12:00", "15:00")))
        assertEquals("Open until 3 PM", says(bistro, at(12, 30)))
        assertEquals("Opens at 7 PM, closes 11 PM", says(bistro, at(16)))
        assertEquals("Closed since 11 PM", says(bistro, at(23, 10)))
    }

    @Test
    fun `no hours at all is not closed`() {
        assertEquals("Hours unknown", says(UNKNOWN_HOURS, at(12)))
        // Nor is a list without that day.
        assertEquals("Hours unknown", says(museum.copy(usual = null), at(12), "2027-02-01"))
    }

    @Test
    fun `goes by the windows, not by what was true when the list was made`() {
        assertEquals(StatusKind.Open, kind(museum.copy(status = HoursStatus.Closed, statusText = "Closed for today"), at(12)))
    }

    @Test
    fun hoursAfterMidnightBelongToYesterday() {
        // Shut on Wednesdays; on Tuesday it was open until 2 in the morning.
        val weekly = makeHours(listOf(window("18:00", "02:00"))).onWeekdays(3 to emptyList()).copy(week = null)
        assertEquals(PlaceStatus(StatusKind.Open, DATE, closes = "02:00"), HoursLogic.status(weekly, DATE, at(0, 15)))
        assertEquals("Closes soon, at 2 AM", says(weekly, at(1)))
        // Not "closed since 2 AM": today it does not open.
        assertEquals("Closed today", says(weekly, at(2)))
        assertEquals("Closed today", says(weekly, at(23, 30)))
        // The evening before, the same window is one piece.
        assertEquals("Open until 2 AM", says(weekly, at(23), "2026-12-22"))
        assertEquals("Opens at 6 PM, closes 2 AM", says(weekly, at(17), "2026-12-22"))

        // The dated week knows about last night's holiday; the ordinary week must not contradict it.
        val holiday = makeHours(listOf(window("18:00", "02:00"))).onDates("2026-12-24" to emptyList())
        assertEquals(StatusKind.Later, kind(holiday, at(1), "2026-12-25"))
        assertEquals(StatusKind.Soon, kind(holiday, at(1), "2026-12-24"))
    }

    @Test
    fun `takes the hours of the date itself, then of its weekday`() {
        val hours = museum.onWeekdays(1 to emptyList()).onDates("2026-12-25" to listOf(window("12:00", "16:00")))
        assertEquals(listOf(window("12:00", "16:00")), HoursLogic.windowsOn(hours, "2026-12-25"))
        assertEquals(emptyList(), HoursLogic.windowsOn(hours, "2027-01-04"))
        assertEquals(listOf(window("10:00", "18:00")), HoursLogic.windowsOn(hours, "2027-01-05"))
        assertNull(HoursLogic.windowsOn(UNKNOWN_HOURS, DATE))
    }

    @Test
    fun daylightSavingNight() {
        // New York, Sunday 8 March 2026: after 1:59 comes 3:00. And 1 November: 1 AM comes twice.
        val bar = makeHours(listOf(window("18:00", "04:00"))).copy(week = null)
        val expected = mapOf(
            "2026-03-08T06:59:00Z" to ("2026-03-08T01:59" to StatusKind.Open), "2026-03-08T07:00:00Z" to ("2026-03-08T03:00" to StatusKind.Soon),
            "2026-03-08T08:00:00Z" to ("2026-03-08T04:00" to StatusKind.Later), "2026-11-01T05:30:00Z" to ("2026-11-01T01:30" to StatusKind.Open),
            "2026-11-01T06:30:00Z" to ("2026-11-01T01:30" to StatusKind.Open), "2026-11-01T09:00:00Z" to ("2026-11-01T04:00" to StatusKind.Later),
        )
        for ((instant, status) in expected) {
            val local = WallClock.of(Instant.parse(instant), ZoneId.of(NEW_YORK))
            assertEquals(status, local.localTimeString to HoursLogic.status(bar, local).kind, instant)
        }
    }

    @Test
    fun `open first then later then unknown then closed in the server's order`() {
        fun venue(id: String, hours: Hours) = ART.copy(id = id, hours = hours)
        val venues = listOf(
            venue("closed", makeHours(emptyList())), venue("unknown", UNKNOWN_HOURS), venue("later", KITCHEN.hours),
            venue("soon", makeHours(listOf(window("09:00", "13:00")))), venue("open", makeHours()),
            venue("closed too", makeHours(listOf(window("08:00", "09:00")))), venue("open too", makeHours()),
        )
        assertEquals(
            listOf("soon", "open", "open too", "later", "unknown", "closed", "closed too"),
            HoursLogic.sorted(venues, WallClock.parse("${DATE}T12:40")!!).map { it.id },
        )
    }

    @Test
    fun `reads a time, and nothing that is none`() {
        assertEquals(listOf(0, 1440, 18 * 60 + 5), listOf("00:00", "24:00", "18:05").map(HoursLogic::minutes))
        for (other in listOf("", "noon", "25:00", "24:01", "12:60", "12", "-1:00")) assertNull(HoursLogic.minutes(other), other)
        assertEquals(listOf("18:00", "02:00", "00:00"), listOf(1080, 1560, 1440).map(HoursLogic::clockText))
    }
}
