@file:OptIn(ExperimentalCoroutinesApi::class)

package com.eugenebednik.odyssey.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

// The Kotlin twin of LocationNamingTests.swift.

private val detroit = Coordinate(42.2076, -83.3608)

/** Location naming: pill vs sheet. */
class LocationNamingTest {
    @Test
    fun `named device fix`() {
        val location = PlannerLocation("Alfama · Lisbon", city = "Lisbon", coordinate = Fixtures.lisbon.coordinate, source = LocationSource.Device)
        assertFalse(location.isCoordinateOnly)
        assertEquals("Alfama · Lisbon", location.pillText)
        assertEquals("Lisbon", location.placeName) // the sheet shows the nearest town / city
    }

    @Test
    fun `named device fix without a city falls back to the label`() {
        val location = PlannerLocation("Alfama · Lisbon", coordinate = Fixtures.lisbon.coordinate, source = LocationSource.Device)
        assertEquals("Alfama · Lisbon", location.placeName)
    }

    @Test
    fun `unnamed device fix`() {
        val location = PlannerLocation("42.2076, -83.3608", coordinate = detroit, source = LocationSource.Device)
        assertTrue(location.isCoordinateOnly)
        assertEquals("LAT 42.2076 · LNG -83.3608", location.pillText)
        // Never the raw coordinates a second time.
        assertEquals("Current location", location.placeName)
    }

    @Test
    fun `unnamed device fix that still knows its city`() {
        val location = PlannerLocation("42.2076, -83.3608", city = "Romulus", coordinate = detroit, source = LocationSource.Device)
        assertEquals("LAT 42.2076 · LNG -83.3608", location.pillText)
        assertEquals("Romulus", location.placeName)
    }

    @Test
    fun `manual location prefers what the user picked`() {
        val picked = PlannerLocation("Ribeira · Porto", "Porto", "porto ribeira", detroit, LocationSource.Manual)
        assertEquals("Ribeira · Porto", picked.pillText)
        assertEquals("Ribeira · Porto", picked.placeName)

        val cityOnly = PlannerLocation("41.1400, -8.6100", "Porto", "porto", detroit, LocationSource.Manual)
        assertEquals("Porto", cityOnly.placeName)

        val typedOnly = PlannerLocation("41.1400, -8.6100", typedText = "my hotel", coordinate = detroit, source = LocationSource.Manual)
        assertEquals("my hotel", typedOnly.placeName)
        assertEquals("LAT 42.2076 · LNG -83.3608", typedOnly.pillText)

        // Even typed coordinates are not echoed back in the sheet.
        val typedNumbers = PlannerLocation("41.1400, -8.6100", typedText = "41.14, -8.61", coordinate = detroit, source = LocationSource.Manual)
        assertEquals("Current location", typedNumbers.placeName)
    }

    @Test
    fun `recognises coordinate labels`() {
        val cases = listOf(
            "38.7118, -9.1300" to true, "42.2076,-83.3608" to true, " -12.5 , 130 " to true,
            "Alfama · Lisbon" to false, "Springfield, IL" to false, "10 Downing St, London" to false,
            "1, 2, 3" to false, "" to false,
        )
        for ((label, expected) in cases) {
            assertEquals(expected, Format.isCoordinateLabel(label), "\"$label\"")
        }
    }

    @Test
    fun `pill coordinates formatting`() {
        assertEquals("LAT 42.2076 · LNG -83.3608", Format.pillCoordinates(detroit))
        assertEquals("LAT -33.8688 · LNG 151.2000", Format.pillCoordinates(Coordinate(-33.86882, 151.2)))
    }
}

/** PlannerModel keeps the city with the location. */
class PlannerLocationNamingTest {
    private fun makeModel(api: FakeApi) = testPlanner(api, locator = FakeLocator(Result.success(detroit)))

    @Test
    fun `named device fix`() = runTest {
        val api = FakeApi()
        api.reverseResult = Result.success(LocationResult("Downtown · Romulus", "Romulus", 42.2076, -83.3608))
        val model = makeModel(api)

        model.useDeviceLocation()

        assertEquals("Romulus", model.location?.city)
        assertEquals("Downtown · Romulus", model.location?.pillText)
        assertEquals("Romulus", model.location?.placeName)
    }

    @Test
    fun `unnamed device fix`() = runTest {
        val api = FakeApi()
        api.reverseResult = Result.success(LocationResult("42.2076, -83.3608", null, 42.2076, -83.3608))
        val gate = Gate()
        api.searchGate = gate
        val model = makeModel(api)

        model.useDeviceLocation()
        assertEquals("LAT 42.2076 · LNG -83.3608", model.location?.pillText)
        assertEquals("Current location", model.location?.placeName)

        // The thinking step and the request follow the same rule.
        val search = launch { model.runQuick("museums") }
        runCurrent()
        assertEquals(1, gate.waitingCount)
        assertEquals("Locating you · Current location", model.steps[1].text)
        assertNull(api.searchRequests.first().location.label)
        gate.open()
        search.join()
    }

    @Test
    fun `reverse geocoding failure is an unnamed fix`() = runTest {
        val api = FakeApi()
        api.reverseResult = Result.failure(ApiError.Upstream("down"))
        val model = makeModel(api)

        model.useDeviceLocation()

        assertEquals(true, model.location?.isCoordinateOnly)
        assertEquals(false, model.location?.isNaming)
        assertEquals("Current location", model.location?.placeName)
    }

    // The search box needs a position, not a name: on a slow connection the name takes a second.
    @Test
    fun `the place is usable before its name and weather arrive`() = runTest {
        val api = FakeApi()
        api.reverseResult = Result.success(LocationResult("Downtown · Romulus", "Romulus", 42.2076, -83.3608))
        val naming = Gate()
        val weather = Gate()
        api.reverseGate = naming
        api.contextGate = weather
        val model = makeModel(api)

        val locating = launch { model.useDeviceLocation() }
        runCurrent()

        assertEquals(PlannerPhase.Idle, model.phase)
        assertFalse(model.isLocating)
        assertEquals(detroit, model.location?.coordinate)
        // Words while the name is on its way, not a flash of coordinates.
        assertEquals(true, model.location?.isNaming)
        assertEquals("Current location", model.location?.pillText)
        assertEquals("Current location", model.location?.placeName)

        model.runQuick("museums")
        assertNull(api.searchRequests.first().location.label)
        model.toggleDaySelection("a")
        model.toggleSelection("b")
        val result = model.result
        val camera = model.camera.commandId

        naming.open()
        runCurrent()
        // Only the words change: results, picks and the map stay as they are.
        assertEquals("Downtown · Romulus", model.location?.pillText)
        assertEquals("Romulus", model.location?.placeName)
        assertEquals(LocationSource.Device, model.location?.source)
        assertEquals(false, model.location?.isNaming)
        assertNull(model.context) // the weather is slower still, and holds nothing up

        weather.open()
        locating.join()
        assertEquals("22°", model.temperatureText)
        assertEquals(PlannerPhase.Results, model.phase)
        assertEquals(result, model.result)
        assertEquals(listOf("a"), model.daySelection)
        assertEquals("b", model.selectedVenueId)
        assertEquals(camera, model.camera.commandId)
        assertEquals(1, api.searchRequests.size)
    }

    @Test
    fun `a name that arrives after another place was chosen is dropped`() = runTest {
        val api = FakeApi()
        api.reverseResult = Result.success(LocationResult("Downtown · Romulus", "Romulus", 42.2076, -83.3608))
        api.locationResults = Result.success(listOf(LocationResult("Ribeira · Porto", "Porto", 41.14, -8.61)))
        val naming = Gate()
        api.reverseGate = naming
        val model = makeModel(api)
        val locating = launch { model.useDeviceLocation() }
        runCurrent()

        model.pickLocation("Porto")
        naming.open()
        locating.join()

        assertEquals("Ribeira · Porto", model.location?.label)
        assertEquals("Porto", model.location?.city)
    }

    @Test
    fun `manual location`() = runTest {
        val api = FakeApi()
        api.locationResults = Result.success(listOf(LocationResult("Ribeira · Porto", "Porto", 41.14, -8.61)))
        val model = makeModel(api)
        model.locationText = " porto ribeira "

        model.submitLocationText()

        assertEquals(LocationSource.Manual, model.location?.source)
        assertEquals("Porto", model.location?.city)
        assertEquals("porto ribeira", model.location?.typedText)
        assertEquals("Ribeira · Porto", model.location?.placeName)
        assertEquals("Ribeira · Porto", model.location?.pillText)
    }
}
