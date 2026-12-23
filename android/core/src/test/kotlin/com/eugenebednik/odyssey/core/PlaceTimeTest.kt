@file:OptIn(ExperimentalCoroutinesApi::class)

package com.eugenebednik.odyssey.core

import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

// The Kotlin twin of PlaceTimeTests.swift.

/**
 * PlannerModel: "now" is now at the place. Somebody at home in Los Angeles at 7:06 in the morning
 * looks at Lisbon, where it is 15:06 and the museums are open.
 */
class PlaceTimeTest {
    private val losAngeles = ZoneId.of("America/Los_Angeles")
    private val morningAtHome = WallClock(2026, 12, 23, 7, 6)

    /** The API's own answer for Lisbon, asked at 07:06 because the zone was not known yet. */
    private val lisbonContext = """
        {"weather":{"temperatureC":22,"temperatureF":71.6,"condition":"Clear"},
         "daylight":{"sunrise":"07:51","sunset":"17:19","remainingMinutes":568},"timeZone":"Europe/Lisbon"}
    """.trimIndent()

    /** The museums as the API sends them for Lisbon on that day. */
    private fun lisbonApi() = FakeApi().apply {
        locationResults = Result.success(listOf(LocationResult("Alfama · Lisbon", "Lisbon", 38.7118, -9.13)))
        contextResult = Result.success(ApiClient.decode(ContextResponse.serializer(), lisbonContext))
        searchResult = Result.success(
            Fixtures.response(
                listOf(
                    Fixtures.venue("mock-city-museum-of-art", hours = Fixtures.hours(listOf("10:00" to "18:00"))),
                    Fixtures.venue("mock-natural-history", name = "Natural History", hours = Fixtures.hours(listOf("09:00" to "17:00"))),
                    Fixtures.venue("mock-museum-of-design", name = "Museum of Design", hours = Fixtures.hours(listOf("11:00" to "20:00"))),
                ),
            ),
        )
    }

    private fun atHome(api: FakeApi, now: WallClock = morningAtHome, time: TimeFormat = TimeFormat.H12) =
        testPlanner(api, now = now, deviceTimeZone = losAngeles, time = time)

    // region Whose clock

    @Test
    fun `a faraway place is judged by its own clock`() = runTest {
        val api = lisbonApi()
        val model = atHome(api)

        model.pickLocation("Lisbon")
        model.runQuick("museums")

        assertEquals(WallClock(2026, 12, 23, 15, 6), model.planningTime)
        assertEquals("2026-12-23T15:06", api.searchRequests.first().localTime)
        assertEquals("Open until 6:00 PM", model.venues[0].hours.statusText)
        assertTrue(model.venues.none { it.hours.isClosed })
        assertEquals(TimeSource.Device, model.timeSource) // still live, nobody moved it
        assertEquals(133, model.daylightRemainingMinutes) // 17:19 − 15:06
        // The phone's own clock is still there for whoever needs it.
        assertEquals(morningAtHome, model.deviceTime)
        assertEquals(WallClock(2026, 12, 23, 15, 6), model.placeTime)
    }

    @Test
    fun `the state says whose clock it is when the two differ`() = runTest {
        val api = lisbonApi()
        val model = atHome(api)
        assertFalse(model.placeClockDiffers)

        model.pickLocation("Lisbon")

        assertTrue(model.placeClockDiffers)
        assertEquals("3:06 PM in Lisbon", model.placeClockText)

        // Another zone with the same clock is nothing to explain.
        api.contextResult = Result.success(ContextResponse(timeZone = "America/Tijuana"))
        model.pickLocation("Tijuana")
        assertEquals(ZoneId.of("America/Tijuana"), model.placeTimeZone)
        assertFalse(model.placeClockDiffers)
        assertNull(model.placeClockText)
    }

    @Test
    fun `a place without a name still says its time is local`() = runTest {
        val api = lisbonApi()
        api.locationResults = Result.success(listOf(LocationResult("38.7118, -9.1300", null, 38.7118, -9.13)))
        val model = atHome(api)

        model.pickLocation("38.7118, -9.13")

        assertEquals("3:06 PM local time", model.placeClockText)
    }

    @Test
    fun `at home there is nothing to say`() = runTest {
        val model = testPlanner()
        model.useDeviceLocation()
        assertFalse(model.placeClockDiffers)
        assertNull(model.placeClockText)
    }

    @Test
    fun `minutes and midnight pass at the place`() = runTest {
        val api = lisbonApi()
        val model = atHome(api)
        model.pickLocation("Lisbon")
        model.runQuick("museums")

        model.tick(WallClock(2026, 12, 23, 7, 7))
        assertEquals("15:07", model.planningTime.clockText)
        assertEquals(1, api.searchRequests.size)

        // Midnight in Lisbon is 16:00 in Los Angeles: a new day of opening hours.
        model.tick(WallClock(2026, 12, 23, 16, 0))
        assertEquals(2, api.searchRequests.size)
        assertEquals("2026-12-24T00:00", api.searchRequests.last().localTime)

        // Midnight at home is not.
        model.tick(WallClock(2026, 12, 24, 0, 0))
        assertEquals(2, api.searchRequests.size)
    }

    @Test
    fun `a chosen time is the time on the clock at the place`() = runTest {
        val api = lisbonApi()
        val gate = Gate()
        api.contextGate = gate
        val model = atHome(api)
        model.setTime(WallClock(2026, 12, 24, 10, 30))

        val picking = launch { model.pickLocation("Lisbon") }
        runCurrent()
        // Chosen by hand, so there is no zone to wait for.
        val search = launch { model.runQuick("museums") }
        runCurrent()
        assertEquals("2026-12-24T10:30", api.searchRequests.first().localTime)

        gate.open()
        picking.join()
        search.join()
        assertEquals(WallClock(2026, 12, 24, 10, 30), model.planningTime)
        assertEquals(1, api.searchRequests.size)
        assertEquals("10:30 AM in Lisbon", model.placeClockText)

        model.resetTimeToNow()
        assertEquals(WallClock(2026, 12, 23, 15, 6), model.planningTime)
    }

    @Test
    fun `another place starts without the last one's zone`() = runTest {
        val api = lisbonApi()
        val model = atHome(api)
        model.pickLocation("Lisbon")
        val gate = Gate()
        api.contextGate = gate
        api.contextResult = Result.success(ContextResponse(timeZone = "Asia/Tokyo"))

        val picking = launch { model.pickLocation("Tokyo") }
        runCurrent()
        assertNull(model.placeTimeZone)
        assertEquals(morningAtHome, model.planningTime)

        gate.open()
        picking.join()
        assertEquals(WallClock(2026, 12, 24, 0, 6), model.planningTime)
    }

    @Test
    fun `no zone or one this phone does not know leaves the device's clock`() = runTest {
        for (zone in listOf(null, "Mars/Olympus_Mons")) {
            val api = lisbonApi()
            api.contextResult = Result.success(ContextResponse(timeZone = zone))
            val model = atHome(api)

            model.pickLocation("Lisbon")
            model.runQuick("museums")

            assertNull(model.placeTimeZone)
            assertEquals("2026-12-23T07:06", api.searchRequests.first().localTime)
        }
    }

    @Test
    fun `losing the weather later does not lose the zone`() = runTest {
        val api = lisbonApi()
        val model = atHome(api)
        model.pickLocation("Lisbon")

        api.contextResult = Result.failure(ApiError.Upstream("weather down"))
        model.refreshContext()

        assertNull(model.context)
        assertEquals(WallClock(2026, 12, 23, 15, 6), model.planningTime)
    }

    // endregion

    // region Waiting for the zone

    @Test
    fun `a zone that could not be fetched is asked for again by the next search`() = runTest {
        val api = lisbonApi()
        val answer = api.contextResult
        api.contextResult = Result.failure(ApiError.Transport("offline"))
        val model = atHome(api)
        model.pickLocation("Lisbon")
        assertNull(model.placeTimeZone)

        api.contextResult = answer
        model.runQuick("museums")

        // One dropped request must not leave Lisbon on Los Angeles time for good.
        assertEquals(2, api.contextCalls.size)
        assertEquals(listOf("2026-12-23T15:06"), api.searchRequests.map { it.localTime })
    }

    @Test
    fun `a search in a typed place waits for its zone`() = runTest {
        val api = lisbonApi()
        val gate = Gate()
        api.contextGate = gate
        val model = atHome(api)

        val picking = launch { model.pickLocation("Lisbon") }
        runCurrent()
        val search = launch { model.runQuick("museums") }
        runCurrent()
        // Under way as far as anybody can see, but not yet asked with the wrong clock.
        assertEquals(PlannerPhase.Thinking, model.phase)
        assertEquals("Understanding “museums”", model.steps.first().text)
        assertTrue(api.searchRequests.isEmpty())

        gate.open()
        picking.join()
        search.join()

        assertEquals(listOf("2026-12-23T15:06"), api.searchRequests.map { it.localTime })
        assertEquals(PlannerPhase.Results, model.phase)
    }

    @Test
    fun `the wait is short and a late zone keeps results and picks`() = runTest {
        val api = lisbonApi()
        val gate = Gate()
        api.contextGate = gate
        val model = atHome(api)

        val picking = launch { model.pickLocation("Lisbon") }
        runCurrent()
        val search = launch { model.runQuick("museums") }
        advanceTimeBy(2.9.seconds)
        assertTrue(api.searchRequests.isEmpty())
        advanceTimeBy(0.2.seconds)
        search.join()
        assertEquals(listOf("2026-12-23T07:06"), api.searchRequests.map { it.localTime })
        assertEquals("Opens 10:00 AM", model.venues[0].hours.statusText)
        model.toggleDaySelection("mock-city-museum-of-art")
        model.toggleSelection("mock-natural-history")
        val result = model.result

        gate.open()
        picking.join()

        // Same day there: the statuses follow the clock on the phone, and nothing is asked again.
        assertEquals("Open until 6:00 PM", model.venues[0].hours.statusText)
        assertEquals(1, api.searchRequests.size)
        assertEquals(result, model.result)
        assertEquals(listOf("mock-city-museum-of-art"), model.daySelection)
        assertEquals("mock-natural-history", model.selectedVenueId)
        assertEquals("Lisbon", model.location?.city)
    }

    @Test
    fun `a late zone where it is another day asks again and keeps the picks`() = runTest {
        val api = lisbonApi()
        val gate = Gate()
        api.contextGate = gate
        api.contextResult = Result.success(ContextResponse(timeZone = "Asia/Tokyo"))
        val model = atHome(api, now = WallClock(2026, 12, 23, 20, 0))

        val picking = launch { model.pickLocation("Tokyo") }
        runCurrent()
        val search = launch { model.runQuick("museums") }
        advanceTimeBy(3.1.seconds)
        search.join()
        assertEquals("2026-12-23T20:00", api.searchRequests.last().localTime)
        model.toggleDaySelection("mock-city-museum-of-art")

        gate.open()
        picking.join()

        // Wednesday's hours were asked for on what is already Thursday there.
        assertEquals(listOf("2026-12-23T20:00", "2026-12-24T13:00"), api.searchRequests.map { it.localTime })
        assertEquals(PlannerPhase.Results, model.phase)
        assertEquals(listOf("mock-city-museum-of-art"), model.daySelection)
    }

    @Test
    fun `a zone that arrives during a second search does not bring back the first`() = runTest {
        val api = lisbonApi()
        val gate = Gate()
        api.contextGate = gate
        api.contextResult = Result.success(ContextResponse(timeZone = "Asia/Tokyo"))
        val model = atHome(api, now = WallClock(2026, 12, 23, 20, 0))
        val picking = launch { model.pickLocation("Tokyo") }
        runCurrent()
        val first = launch { model.runQuick("museums") }
        advanceTimeBy(3.1.seconds)
        first.join()

        val second = launch { model.runQuick("ramen") }
        runCurrent()
        gate.open()
        picking.join()
        second.join()

        assertEquals(listOf("museums", "ramen"), api.searchRequests.map { it.query })
        assertEquals("2026-12-24T13:00", api.searchRequests.last().localTime)
        assertEquals(PlannerPhase.Results, model.phase)
    }

    @Test
    fun `where the phone is, its own clock will do`() = runTest {
        val api = lisbonApi()
        api.contextGate = Gate()
        val model = testPlanner(api)
        backgroundScope.launch { model.useDeviceLocation() }
        runCurrent()

        val search = launch { model.runQuick("museums") }
        runCurrent()

        assertEquals(listOf("2026-09-20T14:20"), api.searchRequests.map { it.localTime })
        search.join()
    }

    @Test
    fun `a plan in a typed place waits for the zone too`() = runTest {
        val api = lisbonApi()
        val gate = Gate()
        api.contextGate = gate
        val model = atHome(api)
        val picking = launch { model.pickLocation("Lisbon") }
        runCurrent()
        val search = launch { model.runQuick("museums") }
        advanceTimeBy(3.1.seconds)
        search.join()
        model.toggleDaySelection("mock-city-museum-of-art")
        model.toggleDaySelection("mock-museum-of-design")

        val planning = launch { model.planDay() }
        runCurrent()
        assertEquals(PlannerPhase.Planning, model.phase)
        assertTrue(api.planRequests.isEmpty())

        gate.open()
        picking.join()
        planning.join()

        assertEquals(listOf("2026-12-23T15:06"), api.planRequests.map { it.localTime })
        assertEquals(PlannerPhase.Plan, model.phase)
        assertFalse(model.isPlanStale)
    }

    @Test
    fun `a plan made on the wrong clock is out of date once the zone is known`() = runTest {
        val api = lisbonApi()
        val gate = Gate()
        api.contextGate = gate
        val model = atHome(api)
        val picking = launch { model.pickLocation("Lisbon") }
        runCurrent()
        val search = launch { model.runQuick("museums") }
        advanceTimeBy(3.1.seconds)
        search.join()
        model.toggleDaySelection("mock-city-museum-of-art")
        model.toggleDaySelection("mock-museum-of-design")
        val planning = launch { model.planDay() }
        advanceTimeBy(3.1.seconds)
        planning.join()
        assertEquals(listOf("2026-12-23T07:06"), api.planRequests.map { it.localTime })
        assertFalse(model.isPlanStale)

        gate.open()
        picking.join()

        // Never dropped and never made again by itself, but it sets off eight hours ago.
        assertEquals(PlannerPhase.Plan, model.phase)
        assertTrue(model.isPlanStale)

        model.planDay()
        assertEquals("2026-12-23T15:06", api.planRequests.last().localTime)
        assertFalse(model.isPlanStale)
    }

    @Test
    fun `a zone that reads the same leaves a plan as it is`() = runTest {
        val api = lisbonApi()
        val gate = Gate()
        api.contextGate = gate
        val model = testPlanner(api, deviceTimeZone = ZoneId.of("Europe/London"))
        val locating = launch { model.useDeviceLocation() }
        runCurrent()
        model.runQuick("museums")
        model.toggleDaySelection("mock-city-museum-of-art")
        model.toggleDaySelection("mock-museum-of-design")
        model.planDay()

        gate.open()
        locating.join()

        assertEquals("Europe/Lisbon", model.placeTimeZone?.id)
        assertFalse(model.isPlanStale)
    }

    @Test
    fun `midnight there leaves a finished plan alone`() = runTest {
        val api = lisbonApi()
        val model = atHome(api)
        model.pickLocation("Lisbon")
        model.runQuick("museums")
        model.toggleDaySelection("mock-city-museum-of-art")
        model.toggleDaySelection("mock-museum-of-design")
        model.planDay()

        // 16:00 in Los Angeles: the middle of the day for the person looking at it.
        model.tick(WallClock(2026, 12, 23, 16, 0))
        assertEquals(PlannerPhase.Plan, model.phase)
        assertFalse(model.isPlanStale)
        assertEquals(1, api.searchRequests.size)

        // The new day's hours come once the plan is closed, and the ticks stay.
        model.backToResults()
        model.tick(WallClock(2026, 12, 23, 16, 1))
        assertEquals("2026-12-24T00:01", api.searchRequests.last().localTime)
        assertEquals(listOf("mock-city-museum-of-art", "mock-museum-of-design"), model.daySelection)
    }

    @Test
    fun `giving up during the wait sends nothing`() = runTest {
        val api = lisbonApi()
        api.contextGate = Gate()
        val model = atHome(api)
        backgroundScope.launch { model.pickLocation("Lisbon") }
        runCurrent()

        val search = launch { model.runQuick("museums") }
        runCurrent()
        model.newRequest()
        search.join()

        assertTrue(api.searchRequests.isEmpty())
        assertEquals(PlannerPhase.Idle, model.phase)
    }

    // endregion
}
