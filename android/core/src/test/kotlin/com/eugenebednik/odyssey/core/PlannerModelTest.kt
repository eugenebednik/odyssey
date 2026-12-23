@file:OptIn(ExperimentalCoroutinesApi::class)

package com.eugenebednik.odyssey.core

import java.time.ZoneId
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

// The Kotlin twin of PlannerModelTests.swift.

/** A planner with fixed defaults, the way every OdysseyKit planner test builds one. */
internal fun testPlanner(
    api: OdysseyApi = FakeApi(),
    locator: LocationProviding = FakeLocator(),
    preferences: PreferencesStoring = MemoryPreferences(),
    now: WallClock = Fixtures.afternoon,
    deviceTimeZone: ZoneId = Fixtures.lisbonZone,
    units: UnitSystem = UnitSystem.Metric,
    time: TimeFormat = TimeFormat.H24,
    temperature: TemperatureUnit = TemperatureUnit.Celsius,
    radiusDebounce: Duration = Duration.ZERO,
) = PlannerModel(
    api, locator, preferences, assertNotNull(now.toInstant(deviceTimeZone)), deviceTimeZone,
    units, time, temperature, radiusDebounce,
)

/** The minute tick, given as what this phone's clock now reads. */
internal suspend fun PlannerModel.tick(time: WallClock) = tick(assertNotNull(time.toInstant(deviceTimeZone)), deviceTimeZone)

class PlannerModelTest {
    /** A model that already has a device location and search results. */
    private suspend fun modelWithResults(
        api: FakeApi = FakeApi(),
        preferences: MemoryPreferences = MemoryPreferences(),
    ): PlannerModel {
        val model = testPlanner(api, preferences = preferences)
        model.useDeviceLocation()
        model.prompt = "Show me museums"
        model.submit()
        return model
    }

    // region State A / B: location

    @Test
    fun `starts at the location gate`() {
        val model = testPlanner()
        assertEquals(PlannerPhase.NeedsLocation, model.phase)
        assertTrue(model.needsLocation)
        assertFalse(model.hasLocation)
        assertTrue(model.isMapDimmed)
        assertEquals(0.0, model.sheetHeight)
        assertTrue(model.venues.isEmpty())
        assertEquals(Fixtures.afternoon, model.planningTime)
        assertEquals(TimeSource.Device, model.timeSource)
        assertEquals(Radius.Default, model.radius)
    }

    @Test
    fun `device fix names the location and tags it device`() = runTest {
        val api = FakeApi()
        val model = testPlanner(api)

        model.useDeviceLocation()

        assertEquals(PlannerPhase.Idle, model.phase)
        assertEquals(
            PlannerLocation(label = "Alfama · Lisbon", coordinate = Coordinate(38.7118, -9.13), source = LocationSource.Device),
            model.location,
        )
        // A device value is not "edited": the views leave it in the plain tint.
        assertEquals(false, model.location?.source?.isEdited)
        assertFalse(model.isLocating)
        assertFalse(model.isMapDimmed)
        assertNull(model.locationError)
        assertEquals(210.0, model.sheetHeight)
        // The idle tiles are fed right away.
        assertEquals(listOf("2026-09-20T14:20"), api.contextCalls)
        assertEquals(22.0, model.context?.weather?.temperatureC)
    }

    @Test
    fun `reverse geocode failure falls back to coordinates`() = runTest {
        val api = FakeApi()
        api.reverseResult = Result.failure(ApiError.Upstream("down"))
        val model = testPlanner(api)

        model.useDeviceLocation()

        assertEquals("38.7118, -9.1300", model.location?.label)
        assertEquals(LocationSource.Device, model.location?.source)
    }

    @Test
    fun `device failure stays at the gate with a message`() = runTest {
        val cases = listOf(
            LocationError.Denied to "Location access is off",
            LocationError.TimedOut to "find where you are in time",
            LocationError.Unavailable to "couldn’t get your location",
        )
        for ((failure, fragment) in cases) {
            val model = testPlanner(locator = FakeLocator(Result.failure(failure)))

            model.useDeviceLocation()

            assertEquals(PlannerPhase.NeedsLocation, model.phase, "$failure")
            assertNull(model.location, "$failure")
            assertEquals(true, model.locationError?.contains(fragment), "$failure: ${model.locationError}")
        }
    }

    @Test
    fun `typed location is tagged set by you`() = runTest {
        val api = FakeApi()
        val model = testPlanner(api)
        model.locationText = "  Lisbon Alfama  "

        model.submitLocationText()

        assertEquals(listOf("Lisbon Alfama"), api.locationQueries)
        assertEquals("Alfama · Lisbon", model.location?.label)
        assertEquals(LocationSource.Manual, model.location?.source)
        assertEquals(true, model.location?.source?.isEdited)
        assertTrue(model.locationText.isEmpty())
        assertEquals(PlannerPhase.Idle, model.phase)
    }

    @Test
    fun `location chips submit immediately`() = runTest {
        val api = FakeApi()
        val model = testPlanner(api)

        model.pickLocation("Porto")

        assertEquals(listOf("Porto"), api.locationQueries)
        assertEquals(LocationSource.Manual, model.location?.source)
        assertEquals(listOf("Lisbon", "Porto", "Barcelona"), PlannerModel.QUICK_LOCATIONS)
    }

    @Test
    fun `empty location text does nothing`() = runTest {
        val api = FakeApi()
        val model = testPlanner(api)
        model.locationText = "   "

        model.submitLocationText()

        assertTrue(api.locationQueries.isEmpty())
        assertEquals(PlannerPhase.NeedsLocation, model.phase)
    }

    @Test
    fun `unknown place shows a friendly error`() = runTest {
        val api = FakeApi()
        api.locationResults = Result.failure(ApiError.NotFound("location_not_found", "No match."))
        val model = testPlanner(api)
        model.locationText = "zzzz"

        model.submitLocationText()

        assertEquals(PlannerPhase.NeedsLocation, model.phase)
        assertEquals(true, model.locationError?.contains("couldn’t find that place"))
        // The typed text is kept so it can be corrected.
        assertEquals("zzzz", model.locationText)

        api.locationResults = Result.success(emptyList())
        model.submitLocationText()
        assertEquals(true, model.locationError?.contains("couldn’t find that place"))
    }

    @Test
    fun `locating message distinguishes gps from lookup`() = runTest {
        val model = testPlanner()
        assertEquals("Finding where you are…", model.locatingMessage)
        model.pickLocation("Porto")
        assertEquals("Finding Porto…", model.locatingMessage)
    }

    // endregion

    // region State C / D / E: search

    @Test
    fun `empty prompt does nothing`() = runTest {
        val api = FakeApi()
        val model = testPlanner(api)
        model.useDeviceLocation()
        model.prompt = "   "

        model.submit()

        assertTrue(api.searchRequests.isEmpty())
        assertEquals(PlannerPhase.Idle, model.phase)
    }

    @Test
    fun `searching without a location does nothing`() = runTest {
        val api = FakeApi()
        val model = testPlanner(api)
        model.prompt = "museums"

        model.submit()

        assertTrue(api.searchRequests.isEmpty())
        assertEquals(PlannerPhase.NeedsLocation, model.phase)
    }

    @Test
    fun `submit builds the contract request and shows results`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)

        val request = api.searchRequests.first()
        assertEquals("Show me museums", request.query)
        assertEquals("2026-09-20T14:20", request.localTime)
        assertEquals(Radius(2.0, DistanceUnit.Km), request.radius)
        assertEquals(SearchLocation(38.7118, -9.13, "Alfama · Lisbon"), request.location)
        assertEquals(TimeFormat.H24, request.timeFormat) // for the times inside the summary

        assertEquals(PlannerPhase.Results, model.phase)
        assertTrue(model.hasResults)
        assertFalse(model.isThinking)
        assertEquals("Museums · today", model.result?.intent?.label)
        assertEquals(listOf("01", "02"), model.venues.map { it.indexText })
        assertEquals("Open until 18:00", model.venues[0].hours.statusText)
        assertEquals("520 m", model.venues[0].distanceText) // routed, see FakeApi.travelTimes
        assertEquals("6 min", model.venues[0].walkText)
        assertEquals(listOf(HoursBarSegment(12.5, 50.0)), model.venues[0].barSegments)
        assertEquals(320.0, model.sheetHeight)
        assertTrue(model.steps.isEmpty())
    }

    @Test
    fun `thinking state shows steps and the taller sheet`() = runTest {
        val api = FakeApi()
        val gate = Gate()
        api.searchGate = gate
        val model = testPlanner(api)
        model.useDeviceLocation()

        val search = launch { model.runQuick("I want to bike today") }
        runCurrent()
        assertEquals(1, gate.waitingCount)

        assertEquals(PlannerPhase.Thinking, model.phase)
        assertEquals("I want to bike today", model.prompt)
        assertEquals(170.0, model.sheetHeight)
        assertEquals(
            listOf(
                "Understanding “I want to bike today”",
                "Locating you · Alfama · Lisbon",
                "Checking today’s hours across nearby venues",
            ),
            model.steps.map { it.text },
        )
        assertEquals(listOf(true, true, false), model.steps.map { it.isActive })
        assertTrue(model.venues.isEmpty())

        gate.open()
        search.join()
        assertEquals(PlannerPhase.Results, model.phase)
    }

    @Test
    fun `quick prompts match the design`() {
        assertEquals(listOf("Bike", "Museums", "Eat now", "Explore"), PlannerModel.QUICK_PROMPTS.map { it.chip })
        assertEquals("I want to bike today", PlannerModel.QUICK_PROMPTS[0].prompt)
    }

    @Test
    fun `long inputs are trimmed to the api limits`() = runTest {
        val api = FakeApi()
        val model = testPlanner(api)
        model.useDeviceLocation()

        model.runQuick("a".repeat(500))

        assertEquals(200, api.searchRequests.first().query.length)
    }

    @Test
    fun `search failure returns to idle with a message`() = runTest {
        val api = FakeApi()
        api.searchResult = Result.failure(ApiError.RateLimited(9.0, "slow"))
        val model = testPlanner(api)
        model.useDeviceLocation()

        model.runQuick("museums")

        assertEquals(PlannerPhase.Idle, model.phase)
        assertEquals("Too many requests — try again in 9s.", model.searchError)
        assertNotNull(model.location)

        api.searchResult = Result.success(Fixtures.response())
        model.runQuick("museums")
        assertNull(model.searchError)
        assertEquals(PlannerPhase.Results, model.phase)
    }

    // Without this, "Try again" after a failed change of distance would have to guess what was
    // asked, and the ticks would be gone.
    @Test
    fun `try again repeats the failed search and keeps the picks`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)
        model.toggleDaySelection("a")
        model.toggleDaySelection("b")
        assertFalse(model.canRetrySearch)

        api.searchResult = Result.failure(ApiError.Transport("offline"))
        model.setRadius(Radius(5.0, DistanceUnit.Km))
        assertEquals(PlannerPhase.Idle, model.phase)
        assertEquals("Can’t reach Odyssey. Check your connection.", model.searchError)
        assertTrue(model.canRetrySearch)
        assertEquals(listOf("a", "b"), model.daySelection)

        model.prompt = "I want to" // started typing something else, then thought better of it
        api.searchResult = Result.success(Fixtures.response())
        model.retrySearch()

        assertEquals("Show me museums", api.searchRequests.last().query)
        assertEquals(Radius(5.0, DistanceUnit.Km), api.searchRequests.last().radius)
        assertEquals("Show me museums", model.prompt)
        assertEquals(PlannerPhase.Results, model.phase)
        assertEquals(listOf("a", "b"), model.daySelection)
        assertNull(model.searchError)
        assertFalse(model.canRetrySearch)

        // Nothing failed, so there is nothing to repeat.
        val asked = api.searchRequests.size
        model.retrySearch()
        assertEquals(asked, api.searchRequests.size)
    }

    @Test
    fun `an old complaint goes when a later request works`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)
        val offline = ApiError.Transport("offline")
        suspend fun failToPlan() {
            model.toggleDaySelection("a")
            model.toggleDaySelection("b")
            api.planResult = Result.failure(offline)
            model.planDay()
            assertEquals("Can’t reach Odyssey. Check your connection.", model.toast?.message)
            api.planResult = null
        }

        failToPlan()
        model.runQuick("museums")
        assertNull(model.toast)

        failToPlan()
        model.pickLocation("Lisbon")
        assertNull(model.toast)

        // A plan that works takes down what sharing the last one had to say.
        model.runQuick("museums")
        model.toggleDaySelection("a")
        model.toggleDaySelection("b")
        model.planDay()
        api.planLinkResult = Result.failure(offline)
        assertNull(model.sharePlanLink())
        assertNotNull(model.toast)
        api.planLinkResult = Result.success(CreatedPlanLink("K7M2PQ4TXH", "https://odyssey.eugenebednik.com/p/K7M2PQ4TXH", "2099-01-01T00:00:00Z"))
        assertNotNull(model.sharePlanLink())
        assertNull(model.toast)
    }

    @Test
    fun `empty results are still a results state`() = runTest {
        val api = FakeApi()
        api.searchResult = Result.success(Fixtures.response(emptyList()))
        val model = modelWithResults(api)

        assertEquals(PlannerPhase.Results, model.phase)
        assertTrue(model.venues.isEmpty())
        assertEquals("Two museums nearby.", model.result?.summary)
    }

    @Test
    fun `stale search responses are dropped`() = runTest {
        val api = FakeApi()
        val gate = Gate()
        api.searchGate = gate
        val model = testPlanner(api)
        model.useDeviceLocation()

        val search = launch { model.runQuick("museums") }
        runCurrent()
        assertEquals(1, gate.waitingCount)
        model.newRequest()
        gate.open()
        search.join()

        assertEquals(PlannerPhase.Idle, model.phase)
        assertNull(model.result)
        assertTrue(model.prompt.isEmpty())
    }

    // endregion

    // region Selection & sheet

    @Test
    fun `row and pin taps toggle selection`() = runTest {
        val model = modelWithResults()

        model.toggleSelection("b")
        assertEquals("b", model.selectedVenueId)
        assertEquals("Museum of Design", model.selectedVenue?.venue?.name)
        assertEquals(listOf(false, true), model.venues.map { it.isSelected })
        assertTrue(model.hasSelection)
        assertEquals(440.0, model.sheetHeight)

        model.toggleSelection("a")
        assertEquals("a", model.selectedVenueId)

        model.toggleSelection("a")
        assertNull(model.selectedVenueId)
        assertEquals(320.0, model.sheetHeight)

        model.toggleSelection("not-a-venue")
        assertNull(model.selectedVenueId)
    }

    @Test
    fun `sheet toggles half and full and selecting returns to half`() = runTest {
        val model = modelWithResults()

        model.toggleSheet()
        assertEquals(SheetDetent.Full, model.sheet)
        assertEquals(640.0, model.sheetHeight)

        model.toggleSelection("a")
        assertEquals(SheetDetent.Half, model.sheet)
        assertEquals(440.0, model.sheetHeight)

        model.setSheet(SheetDetent.Full)
        assertEquals(640.0, model.sheetHeight)
        model.toggleSheet()
        assertEquals(440.0, model.sheetHeight)
    }

    // What sits under the prompt can be taller than the idle sheet (somebody else's trip, larger
    // text). A sheet that cannot be pulled up hid it, with a handle that did nothing.
    @Test
    fun `the idle sheet can be pulled up`() = runTest {
        val model = testPlanner()
        model.useDeviceLocation()
        assertTrue(model.canResizeSheet)

        model.toggleSheet()
        assertEquals(640.0, model.sheetHeight)

        model.toggleSheet()
        assertEquals(210.0, model.sheetHeight)
    }

    @Test
    fun `a search from a pulled up idle sheet still arrives at half height`() = runTest {
        val model = testPlanner()
        model.useDeviceLocation()
        model.setSheet(SheetDetent.Full)

        model.prompt = "Show me museums"
        model.submit()

        assertEquals(PlannerPhase.Results, model.phase)
        assertEquals(320.0, model.sheetHeight)
    }

    @Test
    fun `the gate has no sheet to pull up`() {
        val model = testPlanner()
        assertFalse(model.canResizeSheet)
        model.toggleSheet()
        assertEquals(0.0, model.sheetHeight)
    }

    // After a refusal only the system settings can turn location back on, and the gate has to
    // know that to offer the button that works instead of one that silently does nothing.
    @Test
    fun `a refusal is remembered as a refusal`() = runTest {
        val refused = testPlanner(locator = FakeLocator(Result.failure(LocationError.Denied)))
        refused.useDeviceLocation()
        assertTrue(refused.locationDenied)

        val timedOut = testPlanner(locator = FakeLocator(Result.failure(LocationError.TimedOut)))
        timedOut.useDeviceLocation()
        assertFalse(timedOut.locationDenied)
    }

    @Test
    fun `sheet heights match the design`() {
        val heights = PlannerModel.SHEET_HEIGHTS
        // idle is 210 rather than the mockup's 150: it also carries the weather chip and the
        // About · Legal footer now.
        assertEquals(
            listOf(210.0, 170.0, 320.0, 440.0, 640.0),
            listOf(heights.idle, heights.thinking, heights.results, heights.selected, heights.full),
        )
    }

    // endregion

    // region Change location / new request

    @Test
    fun `new request keeps the location`() = runTest {
        val model = modelWithResults()
        model.toggleSelection("a")

        model.newRequest()

        assertEquals(PlannerPhase.Idle, model.phase)
        assertTrue(model.prompt.isEmpty())
        assertNull(model.result)
        assertNull(model.selectedVenueId)
        assertEquals("Alfama · Lisbon", model.location?.label)
        assertEquals(210.0, model.sheetHeight)
    }

    @Test
    fun `a new search clears the selection`() = runTest {
        val model = modelWithResults()
        model.toggleSelection("a")

        model.runQuick("I'm here and I want to eat")

        assertNull(model.selectedVenueId)
        assertEquals(320.0, model.sheetHeight)
    }

    // endregion

    // region Time setter

    @Test
    fun `moving the time re-derives statuses without a new search`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)

        model.setTime(WallClock(2026, 9, 20, 17, 0))

        assertEquals(TimeSource.Manual, model.timeSource)
        assertTrue(model.timeSource.isEdited)
        assertEquals("17:00", model.planningTime.clockText)
        assertEquals(HoursStatus.ClosingSoon, model.venues[0].hours.status)
        assertEquals("Closing soon · 18:00", model.venues[0].hours.statusText)
        assertTrue(abs(model.nowMarker - 56.25) < 0.0001)
        assertEquals(1, api.searchRequests.size)

        model.setTime(WallClock(2026, 9, 20, 21, 0))
        assertEquals("Closed for today", model.venues[0].hours.statusText)
        assertTrue(model.venues[0].hours.isClosed)
        assertEquals(1, api.searchRequests.size)
    }

    @Test
    fun `a different date re-runs the search and context`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)

        model.setTime(WallClock(2026, 9, 21, 10, 30))

        assertEquals(2, api.searchRequests.size)
        assertEquals("2026-09-21T10:30", api.searchRequests.last().localTime)
        assertEquals("Show me museums", api.searchRequests.last().query)
        assertEquals("2026-09-21T10:30", api.contextCalls.last())
        assertEquals(PlannerPhase.Results, model.phase)
    }

    @Test
    fun `now returns to the device clock`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)
        model.setTime(WallClock(2026, 9, 21, 10, 30))

        model.resetTimeToNow()

        assertNull(model.timeOverride)
        assertEquals(TimeSource.Device, model.timeSource)
        assertEquals(Fixtures.afternoon, model.planningTime)
        // Back on the 20th: hours are re-queried again.
        assertEquals(3, api.searchRequests.size)
        assertEquals("2026-09-20T14:20", api.searchRequests.last().localTime)
    }

    @Test
    fun `changing the time before any search does not search`() = runTest {
        val api = FakeApi()
        val model = testPlanner(api)
        model.useDeviceLocation()

        model.setTime(WallClock(2026, 9, 25, 9, 0))
        model.prompt = "museums"
        model.submit()

        assertEquals(1, api.searchRequests.size)
        assertEquals("2026-09-25T09:00", api.searchRequests.first().localTime)
    }

    @Test
    fun `clock ticks follow the device unless overridden`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)

        model.tick(WallClock(2026, 9, 20, 14, 21))
        assertEquals("14:21", model.planningTime.clockText)
        assertEquals(1, api.searchRequests.size)

        model.setTime(WallClock(2026, 9, 20, 9, 0))
        model.tick(WallClock(2026, 9, 20, 14, 22))
        assertEquals("09:00", model.planningTime.clockText)
        assertEquals("14:22", model.deviceTime.clockText)
    }

    @Test
    fun `midnight rollover refreshes results`() = runTest {
        val api = FakeApi()
        val model = modelWithResults(api)

        model.tick(WallClock(2026, 9, 21, 0, 0))

        assertEquals(2, api.searchRequests.size)
        assertEquals("2026-09-21T00:00", api.searchRequests.last().localTime)
    }

    @Test
    fun `daylight remaining follows the planning time`() = runTest {
        val model = testPlanner()
        assertNull(model.daylightRemainingMinutes)
        model.useDeviceLocation()

        assertEquals(328, model.daylightRemainingMinutes) // 19:48 − 14:20
        model.setTime(WallClock(2026, 9, 20, 19, 0))
        assertEquals(48, model.daylightRemainingMinutes)
        model.setTime(WallClock(2026, 9, 20, 22, 0))
        assertEquals(0, model.daylightRemainingMinutes)
    }

    @Test
    fun `context failure leaves tiles empty`() = runTest {
        val api = FakeApi()
        api.contextResult = Result.failure(ApiError.Upstream("weather down"))
        val model = testPlanner(api)

        model.useDeviceLocation()

        assertNull(model.context)
        assertEquals(PlannerPhase.Idle, model.phase)
    }

    // endregion

    // region Radius preference

    @Test
    fun `loads the stored radius`() {
        val model = testPlanner(preferences = MemoryPreferences(Radius(3.0, DistanceUnit.Mi)))
        assertEquals(Radius(3.0, DistanceUnit.Mi), model.radius)
    }

    @Test
    fun `changing the radius persists and re-runs the search`() = runTest {
        val api = FakeApi()
        val preferences = MemoryPreferences()
        val model = modelWithResults(api, preferences)

        model.setRadius(Radius(5.0, DistanceUnit.Km))

        assertEquals(Radius(5.0, DistanceUnit.Km), model.radius)
        assertEquals(Radius(5.0, DistanceUnit.Km), preferences.saved)
        assertEquals(2, api.searchRequests.size)
        assertEquals(Radius(5.0, DistanceUnit.Km), api.searchRequests.last().radius)

        model.setRadius(Radius(5.0, DistanceUnit.Km))
        assertEquals(2, api.searchRequests.size)
    }

    @Test
    fun `radius is clamped to the api limits`() = runTest {
        val preferences = MemoryPreferences()
        val model = testPlanner(preferences = preferences)

        model.setRadius(Radius(500.0, DistanceUnit.Km))
        assertEquals(Radius(160.0, DistanceUnit.Km), model.radius)

        model.setRadius(Radius(0.0, DistanceUnit.Km))
        assertEquals(Radius(0.5, DistanceUnit.Km), model.radius)
        assertEquals(Radius(0.5, DistanceUnit.Km), preferences.saved)
    }

    @Test
    fun `switching units reformats without searching`() = runTest {
        val api = FakeApi()
        val preferences = MemoryPreferences()
        val model = modelWithResults(api, preferences)

        model.setUnit(DistanceUnit.Mi)

        assertEquals(Radius(1.2, DistanceUnit.Mi), model.radius)
        assertEquals(Radius(1.2, DistanceUnit.Mi), preferences.saved)
        assertEquals("0.3 mi", model.venues[0].distanceText)
        assertEquals(1, api.searchRequests.size)
        assertEquals(1, api.travelRequests.size)

        model.setUnit(DistanceUnit.Mi)
        assertEquals(Radius(1.2, DistanceUnit.Mi), model.radius)
    }

    // endregion

    // region Units

    @Test
    fun `first run units come from the locale default`() {
        val imperial = PlannerModel(
            api = FakeApi(), locator = FakeLocator(), preferences = MemoryPreferences(),
            defaultUnits = UnitSystem.Imperial, defaultTimeFormat = TimeFormat.H24, defaultTemperature = TemperatureUnit.Celsius,
        )
        assertEquals(UnitSystem.Imperial, imperial.unitSystem)
        assertEquals(Radius(1.2, DistanceUnit.Mi), imperial.radius)

        // A saved choice beats the locale.
        val saved = PlannerModel(
            api = FakeApi(), locator = FakeLocator(), preferences = MemoryPreferences(Radius(3.0, DistanceUnit.Km)),
            defaultUnits = UnitSystem.Imperial, defaultTimeFormat = TimeFormat.H24, defaultTemperature = TemperatureUnit.Celsius,
        )
        assertEquals(UnitSystem.Metric, saved.unitSystem)
        assertEquals(Radius(3.0, DistanceUnit.Km), saved.radius)
    }

    @Test
    fun `unit switch keeps results converts the radius and never searches`() = runTest {
        val api = FakeApi()
        val preferences = MemoryPreferences()
        val model = modelWithResults(api, preferences)
        model.toggleSelection("a")
        val before = model.result

        model.setUnitSystem(UnitSystem.Imperial)

        assertEquals(UnitSystem.Imperial, model.unitSystem)
        assertEquals(Radius(1.2, DistanceUnit.Mi), model.radius)
        assertEquals(Radius(1.2, DistanceUnit.Mi), preferences.saved)
        assertEquals(before, model.result)
        assertEquals("a", model.selectedVenueId)
        assertEquals("0.3 mi", model.venues[0].distanceText)
        assertEquals("22°", model.temperatureText) // temperature is its own preference
        assertEquals(1, api.travelRequests.size) // units only reformat
        assertEquals(1, api.searchRequests.size)

        model.setUnitSystem(UnitSystem.Metric)
        assertEquals(Radius(1.9, DistanceUnit.Km), model.radius)
        assertEquals("520 m", model.venues[0].distanceText)
        assertEquals("22°", model.temperatureText)
        assertEquals(1, api.searchRequests.size)

        // The next search sends the chosen unit on the wire.
        model.setUnitSystem(UnitSystem.Imperial)
        model.runQuick("museums")
        assertEquals(Radius(1.2, DistanceUnit.Mi), api.searchRequests.last().radius)
    }

    @Test
    fun `short imperial distances use feet`() = runTest {
        val api = FakeApi()
        api.searchResult = Result.success(Fixtures.response(listOf(Fixtures.venue("a", distance = 120.0, walk = 2))))
        api.travelResult = Result.failure(ApiError.Upstream("routes down"))
        val model = modelWithResults(api)
        model.setUnitSystem(UnitSystem.Imperial)
        assertEquals("390 ft", model.venues[0].distanceText)
    }

    // endregion

    // region Radius slider (live radar)

    @Test
    fun `sliding previews the radar without searching or saving`() = runTest {
        val api = FakeApi()
        val preferences = MemoryPreferences()
        val model = modelWithResults(api, preferences)
        val cameraCommand = model.camera.commandId

        model.previewRadius(Radius(3.04, DistanceUnit.Km))
        model.previewRadius(Radius(7.3, DistanceUnit.Km))

        assertEquals(Radius(7.5, DistanceUnit.Km), model.radius)
        assertEquals(7500.0, model.camera.radiusMeters)
        // The camera is not re-framed while the finger is on the slider: it is only asked to zoom
        // out if the radar outgrows the viewport.
        assertEquals(MapCameraCommand.EnsureRadar(Coordinate(38.7118, -9.13), 7500.0), model.camera.command)
        assertTrue(model.camera.commandId > cameraCommand)
        assertEquals(1, api.searchRequests.size)
        assertNull(preferences.saved)
        assertEquals(PlannerPhase.Results, model.phase)
    }

    @Test
    fun `releasing the slider re-runs the query only when results are showing`() = runTest {
        val api = FakeApi()
        val preferences = MemoryPreferences()
        val model = modelWithResults(api, preferences)

        model.previewRadius(Radius(4.0, DistanceUnit.Km))
        model.commitRadius()

        assertEquals(Radius(4.0, DistanceUnit.Km), preferences.saved)
        assertEquals(2, api.searchRequests.size)
        assertEquals(Radius(4.0, DistanceUnit.Km), api.searchRequests.last().radius)
        assertEquals("Show me museums", api.searchRequests.last().query)

        // Released where it started: nothing to re-query.
        model.commitRadius()
        assertEquals(2, api.searchRequests.size)
    }

    @Test
    fun `releasing the slider while idle only reframes the radar`() = runTest {
        val api = FakeApi()
        val preferences = MemoryPreferences()
        val model = testPlanner(api, preferences = preferences)
        model.useDeviceLocation()

        model.previewRadius(Radius(8.0, DistanceUnit.Km))
        model.commitRadius()

        assertTrue(api.searchRequests.isEmpty())
        assertEquals(Radius(8.0, DistanceUnit.Km), preferences.saved)
        assertEquals(MapCameraCommand.Frame(Coordinate(38.7118, -9.13), 8000.0), model.camera.command)
    }

    @Test
    fun `quick successive releases are debounced into one search`() = runTest {
        val api = FakeApi()
        val model = testPlanner(api, radiusDebounce = 60.milliseconds)
        model.useDeviceLocation()
        model.runQuick("museums")

        model.previewRadius(Radius(3.0, DistanceUnit.Km))
        val first = launch { model.commitRadius() }
        runCurrent()
        model.previewRadius(Radius(6.0, DistanceUnit.Km))
        val second = launch { model.commitRadius() }
        first.join()
        second.join()

        assertEquals(2, api.searchRequests.size)
        assertEquals(Radius(6.0, DistanceUnit.Km), api.searchRequests.last().radius)
    }

    // endregion
}
