@file:OptIn(ExperimentalCoroutinesApi::class)

package com.eugenebednik.odyssey.core

import java.time.Instant
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// The Kotlin twin of PlanTests.swift.

private fun jsonOf(text: String): JsonObject = OdysseyJson.parseToJsonElement(text).jsonObject

private fun JsonElement.stringMaps(): List<Map<String, String>> =
    jsonArray.map { item -> item.jsonObject.mapValues { it.value.jsonPrimitive.content } }

/** Plan my day: models, polyline, presentation. */
class PlanModelTest {
    companion object {
        val contractJson = """
        {
          "headline": "Museums first while they are quiet, lunch in the middle, the waterfront to finish.",
          "mode": "walk", "date": "2026-09-20", "startTime": "10:00", "endTime": "15:35", "endsNextDay": false,
          "totalMinutes": 335, "travelMinutes": 65, "visitMinutes": 270, "waitMinutes": 0, "distanceMeters": 5200,
          "stops": [ { "id": "ChIJ…", "order": 1, "name": "City Museum of Art", "kind": "Art museum",
                       "location": { "lat": 38.709, "lng": -9.128 },
                       "address": "R. Example 1, Lisboa", "knownFor": "Impressionist collection",
                       "tryThis": [ { "name": "Water Lilies room", "source": "reviews" } ],
                       "travelMinutes": 12, "distanceMeters": 950,
                       "arrive": "10:12", "depart": "11:42", "waitMinutes": 0, "dwellMinutes": 90,
                       "note": "Start here while it is quiet.", "warning": null } ],
          "returnLeg": { "travelMinutes": 14, "distanceMeters": 1100, "arrive": "15:35" },
          "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@",
          "meta": { "providers": { "llm": "claude", "routing": "google", "orderedBy": "llm" } },
          "somethingNew": { "ignored": true }
        }
        """.trimIndent()

        /**
         * What the API really answered for these two places at 10:00, with `timeFormat` 12h: the
         * first closes at 11:30, the second opens at one and closes at two. The wait is already in
         * `arrive`.
         */
        val waitingJson = """
        {"headline":"A loop through your picks, ordered to keep the road time short.","mode":"walk","date":"2026-12-23",
         "startTime":"10:00","endTime":"14:15","endsNextDay":false,"totalMinutes":255,"travelMinutes":31,"visitMinutes":144,
         "waitMinutes":80,"distanceMeters":2469,
         "stops":[
           {"id":"a","order":1,"name":"City Museum","kind":"Museum","knownFor":null,"tryThis":[],"address":null,
            "location":{"lat":38.7139,"lng":-9.1334},"travelMinutes":6,"distanceMeters":489,"arrive":"10:06","depart":"11:30",
            "waitMinutes":0,"dwellMinutes":84,"note":"","warning":"Closes at 11:30 AM, so this visit is cut to 84 min."},
           {"id":"b","order":2,"name":"Old Town Grill","kind":"Restaurant","knownFor":null,"tryThis":[],"address":null,
            "location":{"lat":38.715,"lng":-9.14},"travelMinutes":10,"distanceMeters":761,"arrive":"13:00","depart":"14:00",
            "waitMinutes":80,"dwellMinutes":60,"note":"",
            "warning":"Opens at 1:00 PM — you will wait about 80 min. Closes at 2:00 PM, so this visit is cut to 60 min."}],
         "returnLeg":{"travelMinutes":15,"distanceMeters":1219,"arrive":"14:15"},"encodedPolyline":null,
         "meta":{"providers":{"llm":"heuristic","routing":"estimate","orderedBy":"optimizer"}}}
        """.trimIndent()

        fun contractPlan(json: String = contractJson): DayPlan = ApiClient.decode(DayPlan.serializer(), json)
    }

    @Test
    fun `decodes the contract response`() {
        val plan = contractPlan()
        assertEquals(TravelMode.Walk, plan.mode)
        assertEquals("2026-09-20", plan.date)
        assertFalse(plan.endsNextDay)
        assertEquals(335, plan.totalMinutes)
        assertEquals(5200.0, plan.distanceMeters)
        assertEquals(PlanReturnLeg(14, 1100.0, "15:35"), plan.returnLeg)
        assertEquals("llm", plan.meta?.providers?.orderedBy)

        val stop = plan.stops.first()
        assertEquals(1, stop.order)
        assertEquals(Coordinate(38.709, -9.128), stop.location)
        assertEquals("10:12", stop.arrive)
        assertEquals("11:42", stop.depart)
        assertEquals(90, stop.dwellMinutes)
        assertNull(stop.warning)
        assertEquals("R. Example 1, Lisboa", stop.address)
        assertEquals("Impressionist collection", stop.knownFor)
        assertEquals(listOf(TryThis("Water Lilies room", TryThis.Source.Reviews)), stop.tryThis)
    }

    @Test
    fun `null polyline and missing meta decode`() {
        val json = contractJson
            .replace("\"_p~iF~ps|U_ulLnnqC_mqNvxq`@\"", "null")
            .replace(""""meta": { "providers": { "llm": "claude", "routing": "google", "orderedBy": "llm" } },""", "")
        val plan = contractPlan(json)
        assertNull(plan.encodedPolyline)
        assertNull(plan.meta)
    }

    @Test
    fun `stops without the new keys still decode`() {
        val json = contractJson
            .replace(""""address": "R. Example 1, Lisboa", "knownFor": "Impressionist collection",""", "")
            .replace(""""tryThis": [ { "name": "Water Lilies room", "source": "reviews" } ],""", "")
        val stop = contractPlan(json).stops.first()
        assertNull(stop.address)
        assertNull(stop.knownFor)
        assertTrue(stop.tryThis.isEmpty())
    }

    @Test
    fun `request matches the contract shape`() {
        val venue = Fixtures.venue("ChIJ1", hours = Fixtures.hours(listOf("10:00" to "18:00")))
        val request = PlanRequest(
            origin = PlanOrigin(38.70, -9.14, "Lisbon"), localTime = "2026-09-20T10:00", mode = TravelMode.Walk,
            stops = listOf(PlanRequestStop(venue)),
        )
        val json = jsonOf(OdysseyJson.encodeToString(PlanRequest.serializer(), request))
        val origin = json.getValue("origin").jsonObject
        val stop = json.getValue("stops").jsonArray.first().jsonObject
        val hours = stop.getValue("hours").jsonObject

        assertEquals(setOf("origin", "localTime", "mode", "stops"), json.keys) // timeFormat omitted = 24h
        assertEquals("Lisbon", origin["label"]?.jsonPrimitive?.content)
        assertEquals("walk", json["mode"]?.jsonPrimitive?.content)
        assertEquals(setOf("id", "name", "kind", "lat", "lng", "hours", "address", "knownFor", "tryThis"), stop.keys)
        assertEquals(38.7139, stop.getValue("lat").jsonPrimitive.double)
        // The three extras travel exactly as received.
        assertEquals("R. Example 1, Lisboa", stop["address"]?.jsonPrimitive?.content)
        assertEquals("Impressionist collection and rooftop view", stop["knownFor"]?.jsonPrimitive?.content)
        assertEquals(listOf(mapOf("name" to "Water Lilies room", "source" to "reviews")), stop.getValue("tryThis").stringMaps())

        // Absent rather than null when the venue has none.
        val bare = Fixtures.venue("ChIJ2", knownFor = null, tryThis = emptyList()).copy(address = null)
        val bareStop = jsonOf(OdysseyJson.encodeToString(PlanRequestStop.serializer(), PlanRequestStop(bare)))
        assertEquals(setOf("id", "name", "kind", "lat", "lng", "hours"), bareStop.keys)

        // At most three items go out.
        val many = bare.copy(tryThis = (1..5).map { TryThis("Item $it", TryThis.Source.WellKnown) })
        assertEquals(3, PlanRequestStop(many).tryThis?.size)
        // Hours go back as received, minus the display text.
        assertEquals(setOf("status", "alwaysOpen", "today"), hours.keys)
        assertEquals("open", hours["status"]?.jsonPrimitive?.content)
        assertEquals(listOf(mapOf("open" to "10:00", "close" to "18:00")), hours.getValue("today").stringMaps())

        val unlabelled = jsonOf(OdysseyJson.encodeToString(PlanOrigin.serializer(), PlanOrigin(1.0, 2.0)))
        assertNull(unlabelled["label"])
    }

    // region Polyline

    @Test
    fun `decodes googles reference example`() {
        val points = Polyline.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@")
        assertEquals(listOf(Coordinate(38.5, -120.2), Coordinate(40.7, -120.95), Coordinate(43.252, -126.453)), points)
    }

    @Test
    fun `decoder edge cases`() {
        assertTrue(Polyline.decode("").isEmpty())
        assertEquals(listOf(Coordinate(0.0, 0.0)), Polyline.decode("??"))
        // A truncated tail keeps the complete points before it.
        assertEquals(1, Polyline.decode("_p~iF~ps|U_ulLnn").size)
        // Garbage never crashes and never yields impossible coordinates.
        for (junk in listOf("\u0001\u0002", "~~~~~~~~~~~~~~~~~~~~~~~~~~", "_p~iF", "日本語")) {
            assertTrue(Polyline.decode(junk).all { abs(it.lat) <= 90 && abs(it.lng) <= 180 }, junk)
        }
        // Precision 6 reads the same digits a tenth as large.
        assertEquals(listOf(Coordinate(3.85, -12.02)), Polyline.decode("_p~iF~ps|U", precision = 6))
    }

    @Test
    fun `route uses the polyline or straight segments`() {
        var plan = contractPlan()
        val origin = Coordinate(38.70, -9.14)
        assertEquals(Coordinate(38.5, -120.2), plan.route(origin).first())
        assertEquals(3, plan.route(origin).size)

        plan = plan.copy(encodedPolyline = null)
        assertEquals(listOf(origin, Coordinate(38.709, -9.128), origin), plan.route(origin))

        plan = plan.copy(encodedPolyline = "?") // undecodable → fall back rather than draw nothing
        assertEquals(3, plan.route(origin).size)
        assertEquals(origin, plan.route(origin).first())
    }

    // endregion

    // region Presentation

    @Test
    fun `presentation in both unit systems`() {
        val plan = contractPlan()
        val metric = PlanPresentation(plan, DistanceUnit.Km, focusedStopId = "ChIJ…")

        assertEquals(listOf("Start → back", "Total", "Walking", "Distance"), metric.tiles.map { it.label })
        assertEquals(listOf("10:00 → 15:35", "5 h 35 min", "1 h 5 min", "5.2 km"), metric.tiles.map { it.value })
        assertEquals("4 h 30 min visiting", metric.tiles[1].caption)
        assertEquals("01", metric.stops[0].indexText)
        assertEquals("12 min · 950 m", metric.stops[0].legText)
        assertEquals("10:12–11:42", metric.stops[0].timesText)
        assertEquals("1 h 30 min here", metric.stops[0].dwellText)
        assertEquals("R. Example 1, Lisboa", metric.stops[0].address)
        assertEquals("Known for Impressionist collection", metric.stops[0].knownForText)
        assertEquals("Try Water Lilies room", metric.stops[0].tryText)
        assertNull(metric.stops[0].warning)
        assertTrue(metric.stops[0].isFocused)
        assertEquals("14 min · 1.1 km · home by 15:35", metric.returnText)

        val imperial = PlanPresentation(plan, DistanceUnit.Mi)
        assertEquals("3.2 mi", imperial.tiles[3].value)
        assertEquals("12 min · 0.6 mi", imperial.stops[0].legText)
        assertEquals("14 min · 0.7 mi · home by 15:35", imperial.returnText)
        assertFalse(imperial.stops[0].isFocused)
    }

    @Test
    fun `stop card lines are hidden when empty`() {
        val contract = contractPlan()
        var plan = contract.copy(stops = listOf(contract.stops[0].copy(address = "", knownFor = null, tryThis = emptyList())))
        val shown = PlanPresentation(plan, DistanceUnit.Km).stops[0]
        assertNull(shown.address)
        assertNull(shown.knownForText)
        assertNull(shown.tryText)

        plan = plan.copy(
            stops = listOf(plan.stops[0].copy(tryThis = listOf(TryThis("A", TryThis.Source.Reviews), TryThis("B", TryThis.Source.WellKnown)))),
        )
        assertEquals("Try A · B", PlanPresentation(plan, DistanceUnit.Km).stops[0].tryText)
    }

    @Test
    fun `driving next day and waiting`() {
        val contract = contractPlan()
        val plan = contract.copy(
            mode = TravelMode.Drive, endsNextDay = true, endTime = "00:40", waitMinutes = 25,
            stops = listOf(contract.stops[0].copy(warning = "Likely closed when you get there.")),
        )
        val shown = PlanPresentation(plan, DistanceUnit.Km)

        assertEquals("10:00 → 00:40 +1", shown.tiles[0].value)
        assertEquals("25 min waiting", shown.tiles[1].caption)
        assertEquals("Driving", shown.tiles[2].label)
        assertEquals("Likely closed when you get there.", shown.stops[0].warning)
    }

    // `arrive` is when the visit starts, so it is also when the doors open. Adding the wait to it
    // said "Opens at 2:20 PM" beside a visit starting at one.
    @Test
    fun `a wait is told as the server tells it`() {
        val plan = contractPlan(waitingJson)
        val shown = PlanPresentation(plan, DistanceUnit.Km, TimeFormat.H12)

        assertEquals("1:00 PM–2:00 PM", shown.stops[1].timesText)
        assertEquals("1 h here", shown.stops[1].dwellText)
        // Both sentences: what it says about closing must not be lost to the one about opening.
        assertEquals(
            "Opens at 1:00 PM — you will wait about 80 min. Closes at 2:00 PM, so this visit is cut to 60 min.",
            shown.stops[1].warning,
        )
        // A shortened visit without a wait says so too.
        assertEquals("Closes at 11:30 AM, so this visit is cut to 84 min.", shown.stops[0].warning)
        assertEquals("1 h 20 min waiting", shown.tiles[1].caption)

        // The leg, the wait and the visit before it add up to the times shown.
        val left = assertNotNull(HoursLogic.minutes(plan.stops[0].depart))
        assertEquals(HoursLogic.minutes("13:00"), left + plan.stops[1].travelMinutes + plan.stops[1].waitMinutes)
    }

    // endregion
}

/** ApiClient: plans. */
class PlanClientTest {
    private val base = "https://api.example.test"

    @Test
    fun `plan keeps the raw json`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, PlanModelTest.contractJson)
        val api = ApiClient(base, transport, now = { Instant.EPOCH })

        val result = api.plan(PlanRequest(PlanOrigin(1.0, 2.0), "2026-09-20T10:00", TravelMode.Walk, stops = emptyList()))

        assertEquals(listOf("/v1/session", "/v1/plans"), transport.paths)
        assertEquals(1, result.plan.stops.size)
        // Fields this client does not model survive.
        assertTrue(result.rawJson.contains("somethingNew"))
    }

    // The one thing a plan link must never carry is where its maker was standing.
    @Test
    fun `a plan link sends the stops and not the origin`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(
            201,
            """{"sharedPlan":{"id":"K7M2PQ4TXH","shareUrl":"https://odyssey.eugenebednik.com/p/K7M2PQ4TXH","expiresAt":"2027-01-19T10:00:00Z"}}""",
        )
        val api = ApiClient(base, transport, now = { Instant.EPOCH })
        val plan = PlanModelTest.contractPlan()

        val created = api.createPlanLink("Museums · Sun 20 Sep", PlanLinkPlan(plan))

        assertEquals("https://odyssey.eugenebednik.com/p/K7M2PQ4TXH", created.shareUrl)
        assertEquals(listOf("/v1/session", "/v1/plans/shared"), transport.paths)
        val body = jsonOf(transport.requests[1].bodyText ?: "{}")
        val sent = body.getValue("plan").jsonObject
        assertEquals("Museums · Sun 20 Sep", body["title"]?.jsonPrimitive?.content)
        assertEquals(setOf("date", "mode", "stops"), sent.keys)
        val stop = sent.getValue("stops").jsonArray.first().jsonObject
        assertEquals(setOf("name", "kind", "lat", "lng", "arrive", "depart"), stop.keys)
    }

    @Test
    fun `an expired link is not found`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(404, """{"error":{"code":"shared_plan_not_found","message":"That plan link has expired or is not valid."}}""")
        val api = ApiClient(base, transport, now = { Instant.EPOCH })

        val error = assertFailsWith<ApiError> { api.planLink("K7M2PQ4TXH") }
        assertEquals(ApiError.NotFound("shared_plan_not_found", "That plan link has expired or is not valid."), error)
        assertEquals("/v1/plans/shared/K7M2PQ4TXH", transport.paths.last())
    }
}

/** PlannerModel: plan my day. */
class PlannerPlanTest {
    private suspend fun modelWithResults(api: FakeApi, venues: Int = 3): PlannerModel {
        api.searchResult = Result.success(Fixtures.response(Fixtures.manyVenues(venues)))
        val model = testPlanner(api)
        model.useDeviceLocation()
        model.runQuick("museums")
        return model
    }

    // region Selection rules

    @Test
    fun `ticking is independent of focusing a row`() = runTest {
        val model = modelWithResults(FakeApi())

        model.toggleDaySelection("v2")
        assertEquals(listOf("v2"), model.daySelection)
        assertTrue(model.isInDay("v2"))
        assertEquals(listOf(false, true, false), model.venues.map { it.isInDay })
        assertNull(model.selectedVenueId) // ticking does not focus
        assertEquals(320.0, model.sheetHeight)

        model.toggleSelection("v1") // focusing does not tick
        assertEquals(listOf("v2"), model.daySelection)

        model.toggleDaySelection("v2")
        assertTrue(model.daySelection.isEmpty())
        assertFalse(model.toggleDaySelection("not-a-venue"))
    }

    @Test
    fun `at most eight stops`() = runTest {
        val model = modelWithResults(FakeApi(), venues = 10)
        assertNull(model.dayLimitHint)

        for (index in 1..8) assertTrue(model.toggleDaySelection("v$index"), "v$index")
        assertTrue(model.dayLimitReached)
        assertEquals("8 stops max", model.dayLimitHint)

        assertFalse(model.toggleDaySelection("v9"))
        assertEquals(8, model.daySelection.size)

        // Unticking still works at the limit, and frees a slot.
        assertTrue(model.toggleDaySelection("v3"))
        assertTrue(model.toggleDaySelection("v9"))
        assertEquals("v9", model.daySelection.last())
        assertEquals(8, PlannerModel.MAX_DAY_STOPS)
    }

    @Test
    fun `button enablement and title`() = runTest {
        val model = modelWithResults(FakeApi())
        assertFalse(model.canPlanDay)
        assertEquals("Plan my day", model.planButtonTitle)
        assertNull(model.planRequest)

        model.toggleDaySelection("v1")
        assertFalse(model.canPlanDay)
        assertEquals("Plan my day", model.planButtonTitle)

        model.toggleDaySelection("v2")
        assertTrue(model.canPlanDay)
        assertEquals("Plan my day · 2", model.planButtonTitle)

        model.toggleDaySelection("v3")
        assertEquals("Plan my day · 3", model.planButtonTitle)
    }

    @Test
    fun `selection survives time unit and mode changes`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v3")

        model.setTime(WallClock(2026, 9, 20, 18, 0))
        model.setUnitSystem(UnitSystem.Imperial)
        model.setTravelMode(TravelMode.Drive)
        assertEquals(listOf("v1", "v3"), model.daySelection)

        // Even a re-run of the same query (another date, another radius) keeps the ticks of
        // venues that are still there…
        model.setTime(WallClock(2026, 9, 22, 10, 0))
        assertEquals(2, api.searchRequests.size)
        assertEquals(listOf("v1", "v3"), model.daySelection)

        // …and drops the ones that are gone.
        api.searchResult = Result.success(Fixtures.response(listOf(Fixtures.venue("v1"))))
        model.setRadius(Radius(1.0, DistanceUnit.Mi))
        assertEquals(listOf("v1"), model.daySelection)
    }

    @Test
    fun `what clears the selection`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)

        model.toggleDaySelection("v1")
        model.newRequest()
        assertTrue(model.daySelection.isEmpty())

        model.runQuick("museums")
        model.toggleDaySelection("v1")
        model.runQuick("I'm here and I want to eat") // a new search
        assertTrue(model.daySelection.isEmpty())

        model.toggleDaySelection("v1")
        model.beginChangeLocation()
        assertEquals(listOf("v1"), model.daySelection) // opening the sheet clears nothing
        model.pickLocation("Porto") // a new location does
        assertTrue(model.daySelection.isEmpty())
    }

    // endregion

    // region Planning

    @Test
    fun `request payload`() = runTest {
        val api = FakeApi()
        api.reverseResult = Result.success(LocationResult("Alfama · Lisbon", "Lisbon", 38.7118, -9.13))
        val model = modelWithResults(api)
        model.setTravelMode(TravelMode.Drive)
        model.setTime(WallClock(2026, 9, 20, 10, 0))
        model.toggleDaySelection("v3")
        model.toggleDaySelection("v1")

        model.planDay()

        val request = api.planRequests.first()
        assertEquals(PlanOrigin(38.7118, -9.13, "Lisbon"), request.origin) // the user's real position
        assertEquals("2026-09-20T10:00", request.localTime)
        assertEquals(TravelMode.Drive, request.mode)
        assertEquals(listOf("v3", "v1"), request.stops.map { it.id })
        assertEquals("Venue 3", request.stops[0].name)
        assertEquals("Art museum", request.stops[0].kind)
        assertEquals(38.7139, request.stops[0].lat)
        assertEquals(listOf(HoursWindow("10:00", "18:00")), request.stops[0].hours.today)
        assertEquals("R. Example 1, Lisboa", request.stops[0].address)
        assertEquals("Impressionist collection and rooftop view", request.stops[0].knownFor)
        assertEquals(listOf(TryThis("Water Lilies room", TryThis.Source.Reviews)), request.stops[0].tryThis)
    }

    @Test
    fun `unnamed location sends no label`() = runTest {
        val api = FakeApi()
        api.reverseResult = Result.failure(ApiError.Upstream("down"))
        val model = modelWithResults(api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        model.planDay()
        assertNull(api.planRequests.first().origin.label)
    }

    @Test
    fun `loading then shown full height with ordered badges`() = runTest {
        val api = FakeApi()
        val gate = Gate()
        api.planGate = gate
        val model = modelWithResults(api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        model.toggleSelection("v1")

        val planning = launch { model.planDay() }
        runCurrent()
        assertEquals(1, gate.waitingCount)

        assertEquals(PlannerPhase.Planning, model.phase)
        assertEquals(
            listOf("Measuring the roads between your picks", "Working out how long each deserves", "Closing the loop back to you"),
            model.steps.map { it.text },
        )
        assertEquals(170.0, model.sheetHeight)
        assertFalse(model.canPlanDay) // no double submit

        gate.open()
        planning.join()

        assertEquals(PlannerPhase.Plan, model.phase)
        assertTrue(model.isShowingPlan)
        assertEquals(SheetDetent.Full, model.sheet)
        assertEquals(640.0, model.sheetHeight)
        assertNull(model.selectedVenueId)
        assertFalse(model.isPlanStale)
        assertTrue(model.steps.isEmpty())

        // The fake visits in reverse: v2 first. Unplanned venues dim.
        assertEquals(listOf(2, 1, null), model.venues.map { it.planOrder })
        assertEquals(listOf("02", "01", "03"), model.venues.map { it.badgeText })
        assertEquals(listOf(false, false, true), model.venues.map { it.isDimmed })
        assertEquals(listOf("Venue 2", "Venue 1"), model.planPresentation?.stops?.map { it.name })
        assertEquals("Likely closed when you get there.", model.planPresentation?.stops?.get(1)?.warning)

        // Straight segments origin → stops → origin, and the camera fits the loop.
        val origin = Coordinate(38.7118, -9.13)
        assertEquals(origin, model.planRoute.first())
        assertEquals(origin, model.planRoute.last())
        assertEquals(4, model.planRoute.size)
        assertIs<MapCameraCommand.Fit>(model.camera.command, "expected the camera to fit the loop")

        model.toggleSheet()
        assertEquals(320.0, model.sheetHeight)
    }

    @Test
    fun `route comes from the polyline when there is one`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        api.planResult = Result.success(Fixtures.plan(assertNotNull(model.planRequest), polyline = "_p~iF~ps|U_ulLnnqC_mqNvxq`@"))

        model.planDay()

        assertEquals(3, model.planRoute.size)
        assertEquals(Coordinate(38.5, -120.2), model.planRoute.first())
    }

    @Test
    fun `errors become the quiet toast and results stay`() = runTest {
        val api = FakeApi()
        api.planResult = Result.failure(ApiError.RateLimited(20.0, "slow"))
        val model = modelWithResults(api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")

        model.planDay()

        assertEquals(PlannerPhase.Results, model.phase)
        assertNull(model.plan)
        assertEquals(Toast("Too many requests — try again in 20s.", Toast.Kind.Problem), model.toast)
        assertEquals(listOf("v1", "v2"), model.daySelection)
        assertNull(model.searchError)

        model.dismissToast()
        assertNull(model.toast)
    }

    @Test
    fun `a stale answer is ignored`() = runTest {
        val api = FakeApi()
        val gate = Gate()
        api.planGate = gate
        val model = modelWithResults(api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")

        val planning = launch { model.planDay() }
        runCurrent()
        assertEquals(1, gate.waitingCount)
        model.backToResults() // the user gave up waiting
        gate.open()
        planning.join()

        assertEquals(PlannerPhase.Results, model.phase)
        assertNull(model.plan)
        assertEquals(listOf("v1", "v2"), model.daySelection)
    }

    @Test
    fun `back to results keeps the selection and new request clears everything`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        model.planDay()

        model.backToResults()
        assertEquals(PlannerPhase.Results, model.phase)
        assertEquals(listOf("v1", "v2"), model.daySelection)
        assertEquals(SheetDetent.Half, model.sheet)
        assertTrue(model.venues.all { it.planOrder == null && !it.isDimmed })
        assertTrue(model.planRoute.isEmpty())

        model.planDay()
        model.newRequest()
        assertEquals(PlannerPhase.Idle, model.phase)
        assertNull(model.plan)
        assertTrue(model.daySelection.isEmpty())
    }

    @Test
    fun `tapping a stop focuses it on the map`() = runTest {
        val model = modelWithResults(FakeApi())
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        model.planDay()

        model.focusPlanStop("v2")
        assertEquals("v2", model.selectedVenueId)
        assertEquals(true, model.planPresentation?.stops?.firstOrNull()?.isFocused)
        val reveal = assertIs<MapCameraCommand.Reveal>(model.camera.command, "expected a reveal")
        assertEquals(Coordinate(38.7139, -9.1334), reveal.coordinate)

        model.focusPlanStop("v2")
        assertNull(model.selectedVenueId)
        model.focusPlanStop("v3") // not in the plan
        assertNull(model.selectedVenueId)
    }

    // endregion

    // region Stale flag

    @Test
    fun `mode or time changes mark the plan stale without refetching`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        model.planDay()
        assertFalse(model.isPlanStale)

        model.setTravelMode(TravelMode.Drive)
        assertTrue(model.isPlanStale)
        assertEquals(1, api.planRequests.size) // never automatic
        assertEquals(PlannerPhase.Plan, model.phase)

        model.setTravelMode(TravelMode.Walk) // back to what the plan was made with
        assertFalse(model.isPlanStale)

        model.setTime(WallClock(2026, 9, 20, 9, 0))
        assertTrue(model.isPlanStale)
        // Another *date* would normally re-run the search: not under a shown plan.
        model.setTime(WallClock(2026, 9, 23, 9, 0))
        assertEquals(1, api.searchRequests.size)
        assertEquals(PlannerPhase.Plan, model.phase)
        assertEquals(1, api.planRequests.size)

        // The device clock ticking on is not a change the user made.
        model.resetTimeToNow()
        assertFalse(model.isPlanStale)
        model.tick(WallClock(2026, 9, 20, 14, 45))
        assertFalse(model.isPlanStale)

        // Re-plan uses the new inputs and clears the flag.
        model.setTravelMode(TravelMode.Drive)
        model.planDay()
        assertEquals(2, api.planRequests.size)
        assertEquals(TravelMode.Drive, api.planRequests.last().mode)
        assertFalse(model.isPlanStale)
        assertEquals(TravelMode.Drive, model.plan?.mode)
    }

    @Test
    fun `a failed re-plan keeps the stale plan on screen`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        model.planDay()
        model.setTravelMode(TravelMode.Drive)

        api.planResult = Result.failure(ApiError.Upstream("routes down"))
        model.planDay()

        assertEquals(PlannerPhase.Plan, model.phase)
        assertEquals(TravelMode.Walk, model.plan?.mode)
        assertTrue(model.isPlanStale)
        assertNotNull(model.toast)
    }

    // endregion

    // region Sharing

    @Test
    fun `nothing to share without a plan`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)
        assertNull(model.sharePlanLink())
        assertTrue(api.planLinkRequests.isEmpty())
    }

    @Test
    fun `ui confirmations use the same quiet toast but are not a warning`() = runTest {
        val model = modelWithResults(FakeApi())
        assertNull(model.toast)
        model.showToast("Address copied")
        assertEquals(Toast("Address copied", Toast.Kind.Confirmation), model.toast)
        assertEquals(false, model.toast?.isProblem)
        model.dismissToast()
        assertNull(model.toast)
    }

    // endregion
}

/** PlannerModel: change-location sheet. */
class ChangeLocationTest {
    private suspend fun plannedModel(api: FakeApi, locator: LocationProviding = FakeLocator()): PlannerModel {
        api.searchResult = Result.success(Fixtures.response(Fixtures.manyVenues(3)))
        val model = testPlanner(api, locator = locator)
        model.useDeviceLocation()
        model.runQuick("museums")
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")
        return model
    }

    @Test
    fun `does nothing without a location`() {
        val model = PlannerModel(
            api = FakeApi(), locator = FakeLocator(), preferences = MemoryPreferences(),
            defaultUnits = UnitSystem.Metric, defaultTimeFormat = TimeFormat.H24, defaultTemperature = TemperatureUnit.Celsius,
        )
        model.beginChangeLocation()
        assertFalse(model.isChangingLocation)
        assertEquals(PlannerPhase.NeedsLocation, model.phase) // the first-run gate is not this sheet
    }

    @Test
    fun `opening and cancelling keeps everything`() = runTest {
        val api = FakeApi()
        val model = plannedModel(api)
        model.planDay()
        model.focusPlanStop("v1")
        val camera = model.camera.commandId
        val location = model.location
        val result = model.result
        val plan = model.plan
        val daySelection = model.daySelection
        val selected = model.selectedVenueId
        val prompt = model.prompt
        val sheet = model.sheet

        model.beginChangeLocation()
        assertTrue(model.isChangingLocation)
        assertEquals(PlannerPhase.Plan, model.phase) // nothing reset, map not dimmed
        assertFalse(model.isMapDimmed)
        model.locationText = "somewhere"

        model.cancelChangeLocation()

        assertFalse(model.isChangingLocation)
        assertEquals(location, model.location)
        assertEquals(result, model.result)
        assertEquals(plan, model.plan)
        assertEquals(daySelection, model.daySelection)
        assertEquals(selected, model.selectedVenueId)
        assertEquals(prompt, model.prompt)
        assertEquals(sheet, model.sheet)
        assertEquals(camera, model.camera.commandId)
        assertTrue(model.locationText.isEmpty())
        assertTrue(api.locationQueries.isEmpty())
    }

    @Test
    fun `only a successful new location clears and recentres`() = runTest {
        val api = FakeApi()
        val model = plannedModel(api)
        model.planDay()
        val porto = LocationResult("Ribeira · Porto", "Porto", 41.14, -8.61)

        // A place that cannot be found: the error shows in the sheet, everything stays.
        model.beginChangeLocation()
        api.locationResults = Result.failure(ApiError.NotFound("location_not_found", "No match."))
        model.pickLocation("zzzz")
        assertTrue(model.isChangingLocation)
        assertNotNull(model.locationError)
        assertEquals(PlannerPhase.Plan, model.phase)
        assertEquals(listOf("v1", "v2"), model.daySelection)
        assertEquals("Alfama · Lisbon", model.location?.label)

        api.locationResults = Result.success(listOf(porto))
        model.pickLocation("Porto")

        assertFalse(model.isChangingLocation)
        assertEquals("Ribeira · Porto", model.location?.label)
        assertEquals(LocationSource.Manual, model.location?.source)
        assertEquals(PlannerPhase.Idle, model.phase)
        assertNull(model.result)
        assertNull(model.plan)
        assertTrue(model.daySelection.isEmpty())
        assertEquals(MapCameraCommand.Frame(porto.coordinate, 2000.0), model.camera.command)
        assertEquals("museums", model.prompt) // the typed prompt survives
    }

    @Test
    fun `a failed device retry is a toast and keeps everything`() = runTest {
        val api = FakeApi()
        val denied = testPlanner(api, locator = FakeLocator(Result.failure(LocationError.Denied)))
        denied.useDeviceLocation()
        assertNotNull(denied.locationError) // first run: inline in the gate
        assertNull(denied.toast)

        // Same failure with a location already known → toast only.
        api.locationResults = Result.success(listOf(Fixtures.lisbon))
        api.searchResult = Result.success(Fixtures.response(Fixtures.manyVenues(3)))
        val retrying = testPlanner(api, locator = FlakyLocator())
        retrying.useDeviceLocation() // first call succeeds
        retrying.runQuick("museums")
        retrying.toggleDaySelection("v1")
        retrying.beginChangeLocation()

        retrying.useDeviceLocation() // second call fails

        assertEquals(true, retrying.toast?.message?.contains("in time"), "${retrying.toast}")
        assertEquals(true, retrying.toast?.isProblem)
        assertNull(retrying.locationError)
        assertNotNull(retrying.location)
        assertEquals(PlannerPhase.Results, retrying.phase)
        assertEquals(listOf("v1"), retrying.daySelection)
        assertTrue(retrying.isChangingLocation) // the sheet stays open for another try
    }

    @Test
    fun `cancelling abandons a lookup in flight`() = runTest {
        val api = SlowLocationApi()
        val model = testPlanner(api)
        model.useDeviceLocation()
        model.beginChangeLocation()

        val lookup = launch { model.pickLocation("Porto") }
        runCurrent()
        assertEquals(1, api.gate.waitingCount)
        model.cancelChangeLocation()
        api.gate.open()
        lookup.join()

        assertEquals("Alfama · Lisbon", model.location?.label)
        assertFalse(model.isLocating)
        assertFalse(model.isChangingLocation)
    }
}

/** Succeeds once, then times out. */
private class FlakyLocator : LocationProviding {
    private val calls = AtomicInteger()

    override suspend fun currentLocation(): Coordinate {
        if (calls.incrementAndGet() == 1) return Coordinate(38.7118, -9.13)
        throw LocationError.TimedOut
    }
}

/** Location search that waits on a gate; everything else is the ordinary fake. */
private class SlowLocationApi(inner: FakeApi = FakeApi()) : OdysseyApi by inner {
    val gate = Gate()

    override suspend fun searchLocations(query: String): List<LocationResult> {
        gate.await()
        return listOf(LocationResult("Ribeira · Porto", "Porto", 41.14, -8.61))
    }
}
