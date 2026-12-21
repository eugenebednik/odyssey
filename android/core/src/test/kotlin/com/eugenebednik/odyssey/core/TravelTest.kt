@file:OptIn(ExperimentalCoroutinesApi::class)

package com.eugenebednik.odyssey.core

import java.net.URI
import java.net.URLDecoder
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// The Kotlin twin of TravelTests.swift. Skipped, iOS-only:
// - modeVocabulary's symbolName assertion: SF Symbol names; the Android app picks its own icons.
// - travelModePreferenceRoundTrip: UserDefaultsPreferences; the SharedPreferences store lives
//   in :app.

/** Travel times: models, client, formatting. */
class TravelTimesTest {
    @Test
    fun `decodes the contract response`() {
        val response = ApiClient.decode(
            TravelTimesResponse.serializer(),
            """{"mode":"drive","source":"google","results":[{"id":"ChIJ…","minutes":7,"distanceMeters":2890,"estimated":false}]}""",
        )
        assertEquals(TravelMode.Drive, response.mode)
        assertEquals("google", response.source)
        assertEquals(listOf(TravelTime("ChIJ…", 7, 2890.0, estimated = false)), response.results)
    }

    @Test
    fun `encodes the contract request`() {
        val request = TravelTimesRequest(
            origin = Coordinate(38.7118, -9.13), mode = TravelMode.Drive,
            destinations = listOf(TravelDestination("ChIJ…", 38.7139, -9.1334)),
        )
        val json = OdysseyJson.parseToJsonElement(OdysseyJson.encodeToString(TravelTimesRequest.serializer(), request)).jsonObject
        val destination = json.getValue("destinations").jsonArray.first().jsonObject

        assertEquals(setOf("origin", "mode", "destinations"), json.keys)
        assertEquals(mapOf("lat" to 38.7118, "lng" to -9.13), json.getValue("origin").jsonObject.mapValues { it.value.jsonPrimitive.double })
        assertEquals("drive", json.getValue("mode").jsonPrimitive.content)
        assertEquals("ChIJ…", destination.getValue("id").jsonPrimitive.content)
        assertEquals(38.7139, destination.getValue("lat").jsonPrimitive.double)
        assertEquals(-9.1334, destination.getValue("lng").jsonPrimitive.double)
    }

    @Test
    fun `mode vocabulary`() {
        assertEquals(listOf("walk", "drive"), TravelMode.entries.map { it.wire })
        assertEquals(listOf("on foot", "by car"), TravelMode.entries.map { it.caption })
        assertEquals(listOf("walking", "driving"), TravelMode.entries.map { it.googleMapsValue })
        assertEquals(listOf("WALK", "DRIVE"), TravelMode.entries.map { it.label })
    }

    @Test
    fun `client posts with the bearer token and retries once on 401`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession(token = "old")
        transport.enqueue(401, """{"error":{"code":"token_expired","message":"expired"}}""")
        transport.enqueueSession(token = "new")
        transport.enqueue(200, """{"mode":"walk","source":"estimate","results":[{"id":"a","minutes":6,"distanceMeters":450,"estimated":true}]}""")
        val api = ApiClient("https://api.example.test", transport, now = { Instant.EPOCH })

        val response = api.travelTimes(
            TravelTimesRequest(Coordinate(1.0, 2.0), TravelMode.Walk, listOf(TravelDestination("a", 3.0, 4.0))),
        )

        assertEquals(true, response.results.firstOrNull()?.estimated)
        assertEquals("estimate", response.source)
        assertEquals(listOf("/v1/session", "/v1/travel-times", "/v1/session", "/v1/travel-times"), transport.paths)
        assertEquals("POST", transport.requests[1].method)
        assertNull(URI(transport.requests[1].url).rawQuery) // coordinates stay in the body
        assertEquals("Bearer old", transport.requests[1].header("Authorization"))
        assertEquals("Bearer new", transport.requests[3].header("Authorization"))
        assertContentEquals(transport.requests[1].body, transport.requests[3].body)
    }

    @Test
    fun `travel text`() {
        assertEquals("7 min", Format.travel(7, estimated = false))
        assertEquals("≈7 min", Format.travel(7, estimated = true))
        assertEquals("≈1 h 15 min", Format.travel(75, estimated = true))
    }

    @Test
    fun `directions link`() {
        val origin = Coordinate(38.7118, -9.13)
        val real = Format.directionsUrl(origin, Fixtures.venue("ChIJabc"), TravelMode.Walk)
        val items = URI(real).rawQuery.split("&").associate { item ->
            val (name, value) = item.split("=", limit = 2)
            URLDecoder.decode(name, Charsets.UTF_8) to URLDecoder.decode(value, Charsets.UTF_8)
        }

        assertTrue(real.startsWith("https://www.google.com/maps/dir/?api=1&"), real)
        assertEquals(
            mapOf(
                "api" to "1", "origin" to "38.7118,-9.13", "destination" to "38.7139,-9.1334",
                "destination_place_id" to "ChIJabc", "travelmode" to "walking",
            ),
            items,
        )

        // Mock venues have no Place id to hand over.
        val mock = Format.directionsUrl(origin, Fixtures.venue("mock-3"), TravelMode.Drive)
        assertFalse(mock.contains("destination_place_id"), mock)
        assertTrue(mock.endsWith("travelmode=driving"), mock)
    }
}

/** PlannerModel: WALK / DRIVE. */
class PlannerTravelTest {
    private fun makeModel(api: FakeApi, preferences: MemoryPreferences = MemoryPreferences()) =
        testPlanner(api, preferences = preferences)

    @Test
    fun `defaults to walk and restores the saved mode`() {
        assertEquals(TravelMode.Walk, makeModel(FakeApi()).travelMode)
        assertEquals(TravelMode.Drive, makeModel(FakeApi(), MemoryPreferences(mode = TravelMode.Drive)).travelMode)
    }

    @Test
    fun `fetches routed times after a search from the users position`() = runTest {
        val api = FakeApi()
        val model = makeModel(api)
        model.useDeviceLocation()
        model.runQuick("museums")

        val request = api.travelRequests.first()
        assertEquals(1, api.travelRequests.size)
        assertEquals(Coordinate(38.7118, -9.13), request.origin)
        assertEquals(TravelMode.Walk, request.mode)
        assertEquals(listOf("a", "b"), request.destinations.map { it.id })
        assertEquals(38.7139, request.destinations.first().lat)

        assertEquals("7 min", model.venues[0].travelText)
        assertEquals(TravelMode.Walk, model.venues[0].travelMode)
        assertEquals("520 m", model.venues[0].distanceText)
    }

    @Test
    fun `shows the fallback until the answer arrives`() = runTest {
        val api = FakeApi()
        val gate = Gate()
        api.travelGates[TravelMode.Walk] = gate
        val model = makeModel(api)
        model.useDeviceLocation()

        val search = launch { model.runQuick("museums") }
        runCurrent()
        assertEquals(1, gate.waitingCount)

        // Results are already on screen with the straight-line estimate.
        assertEquals(PlannerPhase.Results, model.phase)
        assertEquals("≈6 min", model.venues[0].travelText)
        assertEquals("450 m", model.venues[0].distanceText)

        gate.open()
        search.join()
        assertEquals("7 min", model.venues[0].travelText)
    }

    @Test
    fun `toggling the mode refetches without re-running the search`() = runTest {
        val api = FakeApi()
        val preferences = MemoryPreferences()
        val gate = Gate()
        api.travelGates[TravelMode.Drive] = gate
        val model = makeModel(api, preferences)
        model.useDeviceLocation()
        model.runQuick("museums")
        model.toggleSelection("a")

        val toggle = launch { model.setTravelMode(TravelMode.Drive) }
        runCurrent()
        assertEquals(1, gate.waitingCount)

        assertEquals(TravelMode.Drive, model.travelMode)
        assertEquals(TravelMode.Drive, preferences.savedMode)
        assertEquals("…", model.venues[0].travelText) // no straight-line guess for driving
        assertEquals("450 m", model.venues[0].distanceText)

        gate.open()
        toggle.join()

        assertEquals("3 min", model.venues[0].travelText)
        assertEquals("1.4 km", model.venues[0].distanceText)
        assertEquals(listOf(TravelMode.Walk, TravelMode.Drive), api.travelRequests.map { it.mode })
        assertEquals(1, api.searchRequests.size)
        assertEquals("a", model.selectedVenueId)

        model.setTravelMode(TravelMode.Drive) // unchanged: nothing to do
        assertEquals(2, api.travelRequests.size)
    }

    @Test
    fun `estimated times carry the approx sign`() = runTest {
        val api = FakeApi()
        api.travelResult = Result.success(
            TravelTimesResponse(TravelMode.Walk, "estimate", listOf(TravelTime("a", 9, 700.0, estimated = true))),
        )
        val model = makeModel(api)
        model.useDeviceLocation()
        model.runQuick("museums")

        assertEquals("≈9 min", model.venues[0].travelText)
        // A venue missing from the answer keeps its fallback.
        assertEquals("≈6 min", model.venues[1].travelText)
    }

    @Test
    fun `a stale answer for the old mode is ignored`() = runTest {
        val api = FakeApi()
        val model = makeModel(api)
        model.useDeviceLocation()
        model.runQuick("museums")

        val slowDrive = Gate()
        api.travelGates[TravelMode.Drive] = slowDrive
        val toDrive = launch { model.setTravelMode(TravelMode.Drive) }
        runCurrent()
        assertEquals(1, slowDrive.waitingCount)

        // The user flips back before driving times arrive.
        model.setTravelMode(TravelMode.Walk)
        assertEquals("7 min", model.venues[0].travelText)

        slowDrive.open()
        toDrive.join()
        assertEquals(TravelMode.Walk, model.travelMode)
        assertEquals("7 min", model.venues[0].travelText)
        assertEquals("520 m", model.venues[0].distanceText)
    }

    @Test
    fun `errors keep the fallback silently`() = runTest {
        val api = FakeApi()
        api.travelResult = Result.failure(ApiError.Upstream("routes down"))
        val model = makeModel(api)
        model.useDeviceLocation()
        model.runQuick("museums")

        assertEquals(PlannerPhase.Results, model.phase)
        assertNull(model.searchError)
        assertEquals("≈6 min", model.venues[0].travelText)

        model.setTravelMode(TravelMode.Drive)
        assertEquals("…", model.venues[0].travelText)
        assertNull(model.searchError)
    }

    @Test
    fun `a new result set or position drops the old times`() = runTest {
        val api = FakeApi()
        val model = makeModel(api)
        model.useDeviceLocation()
        model.runQuick("museums")
        assertTrue(model.travelTimes.isNotEmpty())

        // Radius change → new result set → re-timed.
        model.previewRadius(Radius(4.0, DistanceUnit.Km))
        model.commitRadius()
        assertEquals(2, api.travelRequests.size)

        model.newRequest()
        assertTrue(model.travelTimes.isEmpty())

        model.runQuick("museums")

        // A new position drops the old times; the next search times from there.
        model.beginChangeLocation()
        model.pickLocation("Porto")
        assertTrue(model.travelTimes.isEmpty())
        model.runQuick("museums")
        assertEquals(Fixtures.lisbon.coordinate, api.travelRequests.last().origin)
        assertEquals(4, api.travelRequests.size)
    }

    @Test
    fun `no request without venues`() = runTest {
        val api = FakeApi()
        api.searchResult = Result.success(Fixtures.response(emptyList()))
        val model = makeModel(api)
        model.useDeviceLocation()
        model.runQuick("museums")
        model.setTravelMode(TravelMode.Drive)
        assertTrue(api.travelRequests.isEmpty())
    }

    @Test
    fun `directions use the users position and the mode`() = runTest {
        val api = FakeApi()
        val model = makeModel(api)
        val venue = Fixtures.venue("ChIJabc")
        // Before a location is known, fall back to the venue's own Maps link.
        assertEquals(venue.googleMapsUrl, model.directionsUrl(venue))

        model.useDeviceLocation()
        model.setTravelMode(TravelMode.Drive)
        val url = model.directionsUrl(venue)
        assertTrue(url.contains("origin=38.7118,-9.13"), url)
        assertTrue(url.contains("travelmode=driving"), url)
    }
}
