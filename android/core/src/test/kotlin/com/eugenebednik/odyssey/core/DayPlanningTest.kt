package com.eugenebednik.odyssey.core

import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject

// Twin of web/tests/unit/dayPlan.test.ts.
class DayPlanningTest {
    private class Stop(override val arrive: String?, override val depart: String?) : TimedStop
    private class TheDay(override val date: String?, override val stops: List<TimedStop>, override val startTime: String? = null) : TimedDay

    private fun at(local: String) = WallClock.parse(local)!!
    private val noon = at("${DATE}T12:40")

    private fun request(stops: List<Venue> = listOf(ART, DESIGN, MARKET), keepOrder: Boolean? = null) = PlanRequest(
        PlanOrigin(SOHO.lat, SOHO.lng, SOHO.label), "${DATE}T12:40", TravelMode.Walk, keepOrder, TimeFormat.H12, stops.map { DayPlanning.stopRequest(it, noon) },
    )

    private val plan = answerPlan(request())
    private val late = listOf(Stop("22:30", "23:40"), Stop("23:55", "00:50"), Stop("01:10", "02:00"))

    // region The times of a day

    @Test
    fun `only go forward`() {
        assertEquals(
            listOf(DayPlanning.Span(1350, 1420), DayPlanning.Span(1435, 1490), DayPlanning.Span(1510, 1560)),
            DayPlanning.timeline(TheDay(DATE, late)),
        )
        assertEquals(1470, DayPlanning.minutesInto(DATE, at("2026-12-24T00:30")))
        assertEquals(-60, DayPlanning.minutesInto(DATE, at("2026-12-22T23:00")))
    }

    @Test
    fun `the next stop before, during, between, after, past midnight`() {
        val next = mapOf(
            "2026-12-20T09:00" to 0, "${DATE}T23:39" to 0, "${DATE}T23:40" to 1, "2026-12-24T00:49" to 1, "2026-12-24T01:59" to 2,
            "2026-12-24T02:00" to null, "2026-12-24T22:30" to null,
        )
        for ((now, index) in next) assertEquals(index, DayPlanning.nextStopIndex(TheDay(DATE, late), at(now)), now)
    }

    @Test
    fun aDayThatSetsOffBeforeMidnightIsReadRight() {
        // Two bars, off at five to midnight. The first stop is on the next morning, and only the start says so.
        val bars = TheDay(DATE, listOf(Stop("00:05", "01:05"), Stop("01:15", "02:15")), startTime = "23:55")
        assertEquals(listOf(DayPlanning.Span(1445, 1505), DayPlanning.Span(1515, 1575)), DayPlanning.timeline(bars))
        val next = mapOf(
            "${DATE}T00:30" to 0, "${DATE}T23:55" to 0, "2026-12-24T00:10" to 0, "2026-12-24T01:05" to 1, "2026-12-24T02:14" to 1, "2026-12-24T02:15" to null,
        )
        for ((now, index) in next) assertEquals(index, DayPlanning.nextStopIndex(bars, at(now)), now)
        assertFalse(DayPlanning.hasPassed(bars, at("2026-12-24T00:10")))
        assertFalse(DayPlanning.hasPassed(bars, at("2026-12-24T02:14")))
        assertTrue(DayPlanning.hasPassed(bars, at("2026-12-24T03:00")))
        // A link has the date of its first stop and no start: its times climb from midnight.
        val link = TheDay("2026-12-24", bars.stops)
        assertEquals(0, DayPlanning.nextStopIndex(link, at("2026-12-24T00:10")))
        assertFalse(DayPlanning.hasPassed(link, at("2026-12-24T03:00")))
        // Without a date it is tonight's, also a little after midnight.
        val tonight = TheDay(null, bars.stops, startTime = "23:55")
        assertEquals(0, DayPlanning.nextStopIndex(tonight, at("2026-12-23T23:56")))
        assertEquals(1, DayPlanning.nextStopIndex(tonight, at("2026-12-24T01:20")))
    }

    @Test
    fun `a day without a date is tonight's, until the night is nearer than the next evening`() {
        assertEquals(1, DayPlanning.nextStopIndex(TheDay(null, late), at("2026-12-24T00:30")))
        assertNull(DayPlanning.nextStopIndex(TheDay(null, late), at("2026-12-24T03:00")))
        assertEquals(0, DayPlanning.nextStopIndex(TheDay(null, late), at("2026-12-24T18:00")))
    }

    @Test
    fun `stops without times are never over, and no stops are no next one`() {
        assertEquals(0, DayPlanning.nextStopIndex(TheDay("2026-12-01", listOf(Stop(null, null))), noon))
        assertNull(DayPlanning.nextStopIndex(TheDay(DATE, emptyList()), noon))
    }

    // endregion

    // region What a trip or a link gets of a day

    @Test
    fun `stops and times, never where it starts and no route`() {
        val shared = DayPlanning.sharedDay(plan.copy(encodedPolyline = "abc"), NEW_YORK)
        assertEquals(
            TripPlan(
                DATE, TravelMode.Walk, NEW_YORK, plan.startTime,
                plan.stops.map { TripStop(it.name, it.kind, it.location.lat, it.location.lng, it.arrive, it.depart) },
            ),
            shared,
        )
        val sent = OdysseyJson.encodeToJsonElement(TripPlan.serializer(), shared) as JsonObject
        assertEquals(setOf("date", "mode", "timeZone", "startTime", "stops"), sent.keys)
    }

    @Test
    fun `is the same day or another`() {
        val shared = DayPlanning.sharedDay(plan, NEW_YORK)
        assertTrue(DayPlanning.isSameDay(plan, shared))
        assertFalse(DayPlanning.isSameDay(plan, null))
        val others = listOf(
            plan.copy(date = "2026-12-24"), plan.copy(mode = TravelMode.Drive), plan.copy(stops = plan.stops.drop(1)),
            plan.copy(stops = plan.stops.mapIndexed { i, stop -> if (i == 0) stop.copy(depart = "14:05") else stop }),
        )
        for (other in others) assertFalse(DayPlanning.isSameDay(other, shared))
        // An app from before there was a date.
        assertTrue(DayPlanning.isSameDay(plan, TripPlan(stops = shared.stops)))
    }

    // endregion

    // region The days of a trip

    @Test
    fun `it can end on any day from the one that is sent, for a year`() {
        val shared = DayPlanning.sharedDay(plan, NEW_YORK)
        assertEquals("2026-12-26".."2027-12-23", DayPlanning.lastDays(shared.copy(date = "2026-12-26"), noon))
        // Today, when there is no day yet or it is over.
        assertEquals("$DATE".."2027-12-23", DayPlanning.lastDays(null, noon))
        assertEquals("$DATE".."2027-12-23", DayPlanning.lastDays(shared.copy(date = "2026-12-20"), noon))
        // A night out that is still going on is yesterday's.
        val night = shared.copy(date = "2026-12-22", stops = shared.stops + shared.stops.last().copy(arrive = "23:30", depart = "01:10"))
        assertEquals("2026-12-22", DayPlanning.lastDays(night, at("${DATE}T01:00")).start)
        assertEquals(DATE, DayPlanning.lastDays(night, at("${DATE}T01:10")).start)
    }

    @Test
    fun `the moment a day is over is the one from which it has passed`() {
        val shared = DayPlanning.sharedDay(plan, NEW_YORK)
        val zone = ZoneId.of(NEW_YORK)
        val night = shared.copy(stops = shared.stops + shared.stops.last().copy(arrive = "23:30", depart = "01:10"))
        for ((day, end) in listOf(shared to "2026-12-24T05:00:00Z", night to "2026-12-24T06:10:00Z")) {
            assertEquals(Instant.parse(end), DayPlanning.endOf(day, zone))
            assertTrue(DayPlanning.hasPassed(day, WallClock.of(Instant.parse(end), zone)))
            assertFalse(DayPlanning.hasPassed(day, WallClock.of(Instant.parse(end).minusSeconds(60), zone)))
        }
        assertNull(DayPlanning.endOf(shared.copy(date = null), zone))
    }

    @Test
    fun `a day long after the trip belongs to no trip`() {
        assertTrue(DayPlanning.isLongAfter("2026-12-31", "2026-12-23"))
        assertFalse(DayPlanning.isLongAfter("2026-12-30", "2026-12-23"))
        assertFalse(DayPlanning.isLongAfter("2026-12-01", "2026-12-23"))
        assertFalse(DayPlanning.isLongAfter("2026-12-31", null))
    }

    @Test
    fun `a day long before the trip belongs to no trip`() {
        val shared = DayPlanning.sharedDay(plan, NEW_YORK)
        assertTrue(DayPlanning.isLongBefore("2026-12-23", shared.copy(date = "2026-12-31")))
        assertFalse(DayPlanning.isLongBefore("2026-12-23", shared.copy(date = "2026-12-30")))
        assertFalse(DayPlanning.isLongBefore("2027-03-01", shared))
        assertFalse(DayPlanning.isLongBefore("2026-12-23", shared.copy(date = null)))
        assertFalse(DayPlanning.isLongBefore("2026-12-23", null))
    }

    // endregion

    // region A stop as a plan is asked for with it

    @Test
    fun `has the hours of the day it is for, and how it is then`() {
        assertEquals(PlanStopHours(HoursStatus.Closed, false, listOf(window("17:00", "24:00"))), DayPlanning.stopRequest(KITCHEN, noon).hours)
        assertEquals(HoursStatus.ClosingSoon, DayPlanning.stopRequest(KITCHEN, at("${DATE}T23:00")).hours.status)
        assertEquals(PlanStopHours(HoursStatus.Unknown, false, emptyList()), DayPlanning.stopRequest(PARK, noon).hours)
        assertNull(DayPlanning.stopRequest(PARK, noon).address)
    }

    @Test
    fun `a place that never closes, shut on that day, is not sent as always open`() {
        val always = ART.copy(hours = makeHours(listOf(window("00:00", "24:00"))).copy(alwaysOpen = true).onDates("2026-12-24" to emptyList()))
        assertEquals(HoursStatus.Open to true, DayPlanning.stopRequest(always, noon).hours.let { it.status to it.alwaysOpen })
        assertEquals(PlanStopHours(HoursStatus.Closed, false, emptyList()), DayPlanning.stopRequest(always, at("2026-12-24T12:00")).hours)
    }

    @Test
    fun `has a stay only when somebody chose one, and fits what the server takes`() {
        assertNull(DayPlanning.stopRequest(ART, noon).dwellMinutes)
        assertEquals(45, DayPlanning.stopRequest(ART, noon, 45).dwellMinutes)
        val long = DayPlanning.stopRequest(ART.copy(name = "n".repeat(300), kind = "k".repeat(300), address = "a".repeat(300)), noon)
        assertEquals(listOf(160, 80, 240), listOf(long.name.length, long.kind.length, long.address!!.length))
    }

    // endregion

    // region A day changed by hand

    @Test
    fun `keeps the notes it had`() {
        val changed = answerPlan(request(listOf(MARKET, DESIGN, ART), keepOrder = true))
        assertEquals(listOf("", "", ""), changed.stops.map { it.note })
        assertEquals(
            listOf("About Market Hall.", "About Museum of Design.", "About City Museum of Art."),
            DayPlanning.withNotes(changed, plan).stops.map { it.note },
        )
        assertEquals("", DayPlanning.withNotes(changed, null).stops[0].note)
    }

    @Test
    fun `knows the ways that were measured, in both directions, and no others`() {
        val leg = DayPlanning.Leg(10, 800.0)
        assertEquals(leg, DayPlanning.legBetween(plan, null, ART.id))
        assertEquals(leg, DayPlanning.legBetween(plan, DESIGN.id, ART.id))
        assertEquals(leg, DayPlanning.legBetween(plan, null, MARKET.id))
        assertNull(DayPlanning.legBetween(plan, ART.id, MARKET.id))
        assertNull(DayPlanning.legBetween(plan, null, DESIGN.id))
    }

    // endregion
}
