import Foundation
import Testing
@testable import OdysseyKit

@MainActor
@Suite("PlannerModel state machine")
struct PlannerModelTests {
    private func makeModel(
        api: FakeAPI = FakeAPI(),
        locator: FakeLocator = FakeLocator(),
        preferences: MemoryPreferences = MemoryPreferences(),
        now: WallClock = Fixtures.afternoon
    ) -> PlannerModel {
        PlannerModel(api: api, locator: locator, preferences: preferences, now: now, defaultUnits: .metric, defaultTimeFormat: .h24, defaultTemperature: .celsius, radiusDebounce: .zero)
    }

    /// A model that already has a device location and search results.
    private func modelWithResults(api: FakeAPI = FakeAPI(), preferences: MemoryPreferences = MemoryPreferences()) async -> PlannerModel {
        let model = makeModel(api: api, preferences: preferences)
        await model.useDeviceLocation()
        model.prompt = "Show me museums"
        await model.submit()
        return model
    }

    /// Spins until `condition` holds (the model hops through suspension points).
    private func eventually(_ condition: () async -> Bool) async {
        for _ in 0..<2000 {
            if await condition() { return }
            await Task.yield()
        }
    }

    // MARK: State A / B — location

    @Test func startsAtTheLocationGate() {
        let model = makeModel()
        #expect(model.phase == .needsLocation)
        #expect(model.needsLocation)
        #expect(!model.hasLocation)
        #expect(model.isMapDimmed)
        #expect(model.sheetHeight == 0)
        #expect(model.venues.isEmpty)
        #expect(model.planningTime == Fixtures.afternoon)
        #expect(model.timeSource == .device)
        #expect(model.radius == .default)
    }

    @Test func deviceFixNamesTheLocationAndTagsItDevice() async {
        let api = FakeAPI()
        let model = makeModel(api: api)

        await model.useDeviceLocation()

        #expect(model.phase == .idle)
        #expect(model.location == PlannerLocation(label: "Alfama · Lisbon", coordinate: Coordinate(lat: 38.7118, lng: -9.13), source: .device))
        // A device value is not "edited": the views leave it in the plain tint.
        #expect(model.location?.source.isEdited == false)
        #expect(!model.isLocating)
        #expect(!model.isMapDimmed)
        #expect(model.locationError == nil)
        #expect(model.sheetHeight == 210)
        // The idle tiles are fed right away.
        #expect(api.contextCalls == ["2026-09-20T14:20"])
        #expect(model.context?.weather?.temperatureC == 22)
    }

    @Test func reverseGeocodeFailureFallsBackToCoordinates() async {
        let api = FakeAPI()
        api.reverseResult = .failure(APIError.upstream(message: "down"))
        let model = makeModel(api: api)

        await model.useDeviceLocation()

        #expect(model.location?.label == "38.7118, -9.1300")
        #expect(model.location?.source == .device)
    }

    @Test(arguments: [
        (LocationError.denied, "Location access is off"),
        (LocationError.timedOut, "find where you are in time"),
        (LocationError.unavailable, "couldn’t get your location"),
    ])
    func deviceFailureStaysAtTheGateWithAMessage(failure: LocationError, fragment: String) async {
        let model = makeModel(locator: FakeLocator(result: .failure(failure)))

        await model.useDeviceLocation()

        #expect(model.phase == .needsLocation)
        #expect(model.location == nil)
        #expect(model.locationError?.contains(fragment) == true)
    }

    @Test func typedLocationIsTaggedSetByYou() async {
        let api = FakeAPI()
        let model = makeModel(api: api)
        model.locationText = "  Lisbon Alfama  "

        await model.submitLocationText()

        #expect(api.locationQueries == ["Lisbon Alfama"])
        #expect(model.location?.label == "Alfama · Lisbon")
        #expect(model.location?.source == .manual)
        #expect(model.location?.source.isEdited == true)
        #expect(model.locationText.isEmpty)
        #expect(model.phase == .idle)
    }

    @Test func locationChipsSubmitImmediately() async {
        let api = FakeAPI()
        let model = makeModel(api: api)

        await model.pickLocation("Porto")

        #expect(api.locationQueries == ["Porto"])
        #expect(model.location?.source == .manual)
        #expect(PlannerModel.quickLocations == ["Lisbon", "Porto", "Barcelona"])
    }

    @Test func emptyLocationTextDoesNothing() async {
        let api = FakeAPI()
        let model = makeModel(api: api)
        model.locationText = "   "

        await model.submitLocationText()

        #expect(api.locationQueries.isEmpty)
        #expect(model.phase == .needsLocation)
    }

    @Test func unknownPlaceShowsAFriendlyError() async {
        let api = FakeAPI()
        api.locationResults = .failure(APIError.notFound(code: "location_not_found", message: "No match."))
        let model = makeModel(api: api)
        model.locationText = "zzzz"

        await model.submitLocationText()

        #expect(model.phase == .needsLocation)
        #expect(model.locationError?.contains("couldn’t find that place") == true)
        // The typed text is kept so it can be corrected.
        #expect(model.locationText == "zzzz")

        api.locationResults = .success([])
        await model.submitLocationText()
        #expect(model.locationError?.contains("couldn’t find that place") == true)
    }

    @Test func locatingMessageDistinguishesGpsFromLookup() async {
        let model = makeModel()
        #expect(model.locatingMessage == "Finding where you are…")
        await model.pickLocation("Porto")
        #expect(model.locatingMessage == "Finding Porto…")
    }

    // MARK: State C / D / E — search

    @Test func emptyPromptDoesNothing() async {
        let api = FakeAPI()
        let model = makeModel(api: api)
        await model.useDeviceLocation()
        model.prompt = "   "

        await model.submit()

        #expect(api.searchRequests.isEmpty)
        #expect(model.phase == .idle)
    }

    @Test func searchingWithoutALocationDoesNothing() async {
        let api = FakeAPI()
        let model = makeModel(api: api)
        model.prompt = "museums"

        await model.submit()

        #expect(api.searchRequests.isEmpty)
        #expect(model.phase == .needsLocation)
    }

    @Test func submitBuildsTheContractRequestAndShowsResults() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)

        let request = api.searchRequests.first
        #expect(request?.query == "Show me museums")
        #expect(request?.localTime == "2026-09-20T14:20")
        #expect(request?.radius == Radius(value: 2, unit: .km))
        #expect(request?.location == SearchLocation(lat: 38.7118, lng: -9.13, label: "Alfama · Lisbon"))
        #expect(request?.timeFormat == .h24) // for the times inside the summary

        #expect(model.phase == .results)
        #expect(model.hasResults)
        #expect(!model.isThinking)
        #expect(model.result?.intent.label == "Museums · today")
        #expect(model.venues.map(\.indexText) == ["01", "02"])
        #expect(model.venues[0].hours.statusText == "Open until 18:00")
        #expect(model.venues[0].distanceText == "520 m") // routed, see FakeAPI.travelTimes
        #expect(model.venues[0].walkText == "6 min")
        #expect(model.venues[0].barSegments == [HoursBarSegment(start: 12.5, width: 50)])
        #expect(model.sheetHeight == 320)
        #expect(model.steps.isEmpty)
    }

    @Test func thinkingStateShowsStepsAndTheTallerSheet() async {
        let api = FakeAPI()
        let gate = Gate()
        api.searchGate = gate
        let model = makeModel(api: api)
        await model.useDeviceLocation()

        let search = Task { await model.runQuick("I want to bike today") }
        await eventually { await gate.waitingCount == 1 }

        #expect(model.phase == .thinking)
        #expect(model.prompt == "I want to bike today")
        #expect(model.sheetHeight == 170)
        #expect(model.steps.map(\.text) == [
            "Understanding “I want to bike today”",
            "Locating you · Alfama · Lisbon",
            "Checking today’s hours across nearby venues",
        ])
        #expect(model.steps.map(\.isActive) == [true, true, false])
        #expect(model.venues.isEmpty)

        await gate.open()
        await search.value
        #expect(model.phase == .results)
    }

    @Test func quickPromptsMatchTheDesign() {
        #expect(PlannerModel.quickPrompts.map(\.chip) == ["Bike", "Museums", "Eat now", "Explore"])
        #expect(PlannerModel.quickPrompts[0].prompt == "I want to bike today")
    }

    @Test func longInputsAreTrimmedToTheApiLimits() async {
        let api = FakeAPI()
        let model = makeModel(api: api)
        await model.useDeviceLocation()

        await model.runQuick(String(repeating: "a", count: 500))

        #expect(api.searchRequests.first?.query.count == 200)
    }

    @Test func searchFailureReturnsToIdleWithAMessage() async {
        let api = FakeAPI()
        api.searchResult = .failure(APIError.rateLimited(retryAfter: 9, message: "slow"))
        let model = makeModel(api: api)
        await model.useDeviceLocation()

        await model.runQuick("museums")

        #expect(model.phase == .idle)
        #expect(model.searchError == "Too many requests — try again in 9s.")
        #expect(model.location != nil)

        api.searchResult = .success(Fixtures.response())
        await model.runQuick("museums")
        #expect(model.searchError == nil)
        #expect(model.phase == .results)
    }

    // Without this, "Try again" after a failed change of distance would have to guess what was
    // asked, and the ticks would be gone.
    @Test func tryAgainRepeatsTheFailedSearchAndKeepsThePicks() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)
        model.toggleDaySelection("a")
        model.toggleDaySelection("b")
        #expect(!model.canRetrySearch)

        api.searchResult = .failure(APIError.transport(message: "offline"))
        await model.setRadius(Radius(value: 5, unit: .km))
        #expect(model.phase == .idle)
        #expect(model.searchError == "Can’t reach Odyssey. Check your connection.")
        #expect(model.canRetrySearch)
        #expect(model.daySelection == ["a", "b"])

        model.prompt = "I want to" // started typing something else, then thought better of it
        api.searchResult = .success(Fixtures.response())
        await model.retrySearch()

        #expect(api.searchRequests.last?.query == "Show me museums")
        #expect(api.searchRequests.last?.radius == Radius(value: 5, unit: .km))
        #expect(model.prompt == "Show me museums")
        #expect(model.phase == .results)
        #expect(model.daySelection == ["a", "b"])
        #expect(model.searchError == nil)
        #expect(!model.canRetrySearch)

        // Nothing failed, so there is nothing to repeat.
        let asked = api.searchRequests.count
        await model.retrySearch()
        #expect(api.searchRequests.count == asked)
    }

    @Test func anOldComplaintGoesWhenALaterRequestWorks() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)
        let offline = APIError.transport(message: "offline")
        func failToPlan() async {
            model.toggleDaySelection("a")
            model.toggleDaySelection("b")
            api.planResult = .failure(offline)
            await model.planDay()
            #expect(model.toast?.message == "Can’t reach Odyssey. Check your connection.")
            api.planResult = nil
        }

        await failToPlan()
        await model.runQuick("museums")
        #expect(model.toast == nil)

        await failToPlan()
        await model.pickLocation("Lisbon")
        #expect(model.toast == nil)

        // A link that works takes down what the one before it had to say.
        await model.runQuick("museums")
        model.toggleDaySelection("a")
        model.toggleDaySelection("b")
        await model.planDay()
        let link = api.planLinkResult
        api.planLinkResult = .failure(offline)
        #expect(await model.sharePlanLink() == nil)
        #expect(model.toast?.isProblem == true)
        api.planLinkResult = link
        #expect(await model.sharePlanLink() != nil)
        #expect(model.toast == nil)
    }

    @Test func emptyResultsAreStillAResultsState() async {
        let api = FakeAPI()
        api.searchResult = .success(Fixtures.response([]))
        let model = await modelWithResults(api: api)

        #expect(model.phase == .results)
        #expect(model.venues.isEmpty)
        #expect(model.result?.summary == "Two museums nearby.")
    }

    @Test func staleSearchResponsesAreDropped() async {
        let api = FakeAPI()
        let gate = Gate()
        api.searchGate = gate
        let model = makeModel(api: api)
        await model.useDeviceLocation()

        let search = Task { await model.runQuick("museums") }
        await eventually { await gate.waitingCount == 1 }
        model.newRequest()
        await gate.open()
        await search.value

        #expect(model.phase == .idle)
        #expect(model.result == nil)
        #expect(model.prompt.isEmpty)
    }

    // MARK: Selection & sheet

    @Test func rowAndPinTapsToggleSelection() async {
        let model = await modelWithResults()

        model.toggleSelection("b")
        #expect(model.selectedVenueID == "b")
        #expect(model.selectedVenue?.venue.name == "Museum of Design")
        #expect(model.venues.map(\.isSelected) == [false, true])
        #expect(model.hasSelection)
        #expect(model.sheetHeight == 440)

        model.toggleSelection("a")
        #expect(model.selectedVenueID == "a")

        model.toggleSelection("a")
        #expect(model.selectedVenueID == nil)
        #expect(model.sheetHeight == 320)

        model.toggleSelection("not-a-venue")
        #expect(model.selectedVenueID == nil)
    }

    @Test func sheetTogglesHalfAndFullAndSelectingReturnsToHalf() async {
        let model = await modelWithResults()

        model.toggleSheet()
        #expect(model.sheet == .full)
        #expect(model.sheetHeight == 640)

        model.toggleSelection("a")
        #expect(model.sheet == .half)
        #expect(model.sheetHeight == 440)

        model.setSheet(.full)
        #expect(model.sheetHeight == 640)
        model.toggleSheet()
        #expect(model.sheetHeight == 440)
    }

    // What sits under the prompt can be taller than the idle sheet (somebody else's trip, larger
    // text). A sheet that cannot be pulled up hid it, with a handle that did nothing.
    @Test func theIdleSheetCanBePulledUp() async {
        let model = makeModel()
        await model.useDeviceLocation()
        #expect(model.canResizeSheet)

        model.toggleSheet()
        #expect(model.sheetHeight == 640)

        model.toggleSheet()
        #expect(model.sheetHeight == 210)
    }

    @Test func aSearchFromAPulledUpIdleSheetStillArrivesAtHalfHeight() async {
        let model = makeModel()
        await model.useDeviceLocation()
        model.setSheet(.full)

        model.prompt = "Show me museums"
        await model.submit()

        #expect(model.phase == .results)
        #expect(model.sheetHeight == 320)
    }

    @Test func theGateHasNoSheetToPullUp() {
        let model = makeModel()
        #expect(!model.canResizeSheet)
        model.toggleSheet()
        #expect(model.sheetHeight == 0)
    }

    // iOS asks once. After that only Settings can turn location back on, and the gate has to
    // know that to offer the button that works instead of one that silently does nothing.
    @Test func aRefusalIsRememberedAsARefusal() async {
        let refused = makeModel(locator: FakeLocator(result: .failure(LocationError.denied)))
        await refused.useDeviceLocation()
        #expect(refused.locationDenied)

        let timedOut = makeModel(locator: FakeLocator(result: .failure(LocationError.timedOut)))
        await timedOut.useDeviceLocation()
        #expect(!timedOut.locationDenied)
    }

    @Test func sheetHeightsMatchTheDesign() {
        let heights = PlannerModel.sheetHeights
        // idle is 210 rather than the mockup's 150: it also carries the weather chip and the
        // About · Legal footer now.
        #expect([heights.idle, heights.thinking, heights.results, heights.selected, heights.full] == [210, 170, 320, 440, 640])
    }

    // MARK: Change location / new request

    @Test func newRequestKeepsTheLocation() async {
        let model = await modelWithResults()
        model.toggleSelection("a")

        model.newRequest()

        #expect(model.phase == .idle)
        #expect(model.prompt.isEmpty)
        #expect(model.result == nil)
        #expect(model.selectedVenueID == nil)
        #expect(model.location?.label == "Alfama · Lisbon")
        #expect(model.sheetHeight == 210)
    }

    @Test func aNewSearchClearsTheSelection() async {
        let model = await modelWithResults()
        model.toggleSelection("a")

        await model.runQuick("I'm here and I want to eat")

        #expect(model.selectedVenueID == nil)
        #expect(model.sheetHeight == 320)
    }

    // MARK: Time setter

    @Test func movingTheTimeReDerivesStatusesWithoutANewSearch() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)

        await model.setTime(WallClock(year: 2026, month: 9, day: 20, hour: 17, minute: 0))

        #expect(model.timeSource == .manual)
        #expect(model.timeSource.isEdited == true)
        #expect(model.planningTime.clockText == "17:00")
        #expect(model.venues[0].hours.status == .closingSoon)
        #expect(model.venues[0].hours.statusText == "Closing soon · 18:00")
        #expect(abs(model.nowMarker - 56.25) < 0.0001)
        #expect(api.searchRequests.count == 1)

        await model.setTime(WallClock(year: 2026, month: 9, day: 20, hour: 21, minute: 0))
        #expect(model.venues[0].hours.statusText == "Closed for today")
        #expect(model.venues[0].hours.isClosed)
        #expect(api.searchRequests.count == 1)
    }

    @Test func aDifferentDateReRunsTheSearchAndContext() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)

        await model.setTime(WallClock(year: 2026, month: 9, day: 21, hour: 10, minute: 30))

        #expect(api.searchRequests.count == 2)
        #expect(api.searchRequests.last?.localTime == "2026-09-21T10:30")
        #expect(api.searchRequests.last?.query == "Show me museums")
        #expect(api.contextCalls.last == "2026-09-21T10:30")
        #expect(model.phase == .results)
    }

    @Test func nowReturnsToTheDeviceClock() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)
        await model.setTime(WallClock(year: 2026, month: 9, day: 21, hour: 10, minute: 30))

        await model.resetTimeToNow()

        #expect(model.timeOverride == nil)
        #expect(model.timeSource == .device)
        #expect(model.planningTime == Fixtures.afternoon)
        // Back on the 20th: hours are re-queried again.
        #expect(api.searchRequests.count == 3)
        #expect(api.searchRequests.last?.localTime == "2026-09-20T14:20")
    }

    @Test func changingTheTimeBeforeAnySearchDoesNotSearch() async {
        let api = FakeAPI()
        let model = makeModel(api: api)
        await model.useDeviceLocation()

        await model.setTime(WallClock(year: 2026, month: 9, day: 25, hour: 9, minute: 0))
        model.prompt = "museums"
        await model.submit()

        #expect(api.searchRequests.count == 1)
        #expect(api.searchRequests.first?.localTime == "2026-09-25T09:00")
    }

    @Test func clockTicksFollowTheDeviceUnlessOverridden() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)

        await model.tick(WallClock(year: 2026, month: 9, day: 20, hour: 14, minute: 21))
        #expect(model.planningTime.clockText == "14:21")
        #expect(api.searchRequests.count == 1)

        await model.setTime(WallClock(year: 2026, month: 9, day: 20, hour: 9, minute: 0))
        await model.tick(WallClock(year: 2026, month: 9, day: 20, hour: 14, minute: 22))
        #expect(model.planningTime.clockText == "09:00")
        #expect(model.deviceTime.clockText == "14:22")
    }

    @Test func midnightRolloverRefreshesResults() async {
        let api = FakeAPI()
        let model = await modelWithResults(api: api)

        await model.tick(WallClock(year: 2026, month: 9, day: 21, hour: 0, minute: 0))

        #expect(api.searchRequests.count == 2)
        #expect(api.searchRequests.last?.localTime == "2026-09-21T00:00")
    }

    @Test func daylightRemainingFollowsThePlanningTime() async {
        let model = makeModel()
        #expect(model.daylightRemainingMinutes == nil)
        await model.useDeviceLocation()

        #expect(model.daylightRemainingMinutes == 328) // 19:48 − 14:20
        await model.setTime(WallClock(year: 2026, month: 9, day: 20, hour: 19, minute: 0))
        #expect(model.daylightRemainingMinutes == 48)
        await model.setTime(WallClock(year: 2026, month: 9, day: 20, hour: 22, minute: 0))
        #expect(model.daylightRemainingMinutes == 0)
    }

    @Test func contextFailureLeavesTilesEmpty() async {
        let api = FakeAPI()
        api.contextResult = .failure(APIError.upstream(message: "weather down"))
        let model = makeModel(api: api)

        await model.useDeviceLocation()

        #expect(model.context == nil)
        #expect(model.phase == .idle)
    }

    // MARK: Radius preference

    @Test func loadsTheStoredRadius() {
        let model = makeModel(preferences: MemoryPreferences(Radius(value: 3, unit: .mi)))
        #expect(model.radius == Radius(value: 3, unit: .mi))
    }

    @Test func changingTheRadiusPersistsAndReRunsTheSearch() async {
        let api = FakeAPI()
        let preferences = MemoryPreferences()
        let model = await modelWithResults(api: api, preferences: preferences)

        await model.setRadius(Radius(value: 5, unit: .km))

        #expect(model.radius == Radius(value: 5, unit: .km))
        #expect(preferences.saved == Radius(value: 5, unit: .km))
        #expect(api.searchRequests.count == 2)
        #expect(api.searchRequests.last?.radius == Radius(value: 5, unit: .km))

        await model.setRadius(Radius(value: 5, unit: .km))
        #expect(api.searchRequests.count == 2)
    }

    @Test func radiusIsClampedToTheApiLimits() async {
        let preferences = MemoryPreferences()
        let model = makeModel(preferences: preferences)

        await model.setRadius(Radius(value: 500, unit: .km))
        #expect(model.radius == Radius(value: 160, unit: .km))

        await model.setRadius(Radius(value: 0, unit: .km))
        #expect(model.radius == Radius(value: 0.5, unit: .km))
        #expect(preferences.saved == Radius(value: 0.5, unit: .km))
    }

    @Test func switchingUnitsReformatsWithoutSearching() async {
        let api = FakeAPI()
        let preferences = MemoryPreferences()
        let model = await modelWithResults(api: api, preferences: preferences)

        model.setUnit(.mi)

        #expect(model.radius == Radius(value: 1.2, unit: .mi))
        #expect(preferences.saved == Radius(value: 1.2, unit: .mi))
        #expect(model.venues[0].distanceText == "0.3 mi")
        #expect(api.searchRequests.count == 1)
        #expect(api.travelRequests.count == 1)

        model.setUnit(.mi)
        #expect(model.radius == Radius(value: 1.2, unit: .mi))
    }

    // MARK: Units

    @Test func firstRunUnitsComeFromTheLocaleDefault() {
        let imperial = PlannerModel(api: FakeAPI(), locator: FakeLocator(), preferences: MemoryPreferences(), defaultUnits: .imperial, defaultTimeFormat: .h24, defaultTemperature: .celsius)
        #expect(imperial.unitSystem == .imperial)
        #expect(imperial.radius == Radius(value: 1.2, unit: .mi))

        // A saved choice beats the locale.
        let saved = PlannerModel(api: FakeAPI(), locator: FakeLocator(), preferences: MemoryPreferences(Radius(value: 3, unit: .km)), defaultUnits: .imperial, defaultTimeFormat: .h24, defaultTemperature: .celsius)
        #expect(saved.unitSystem == .metric)
        #expect(saved.radius == Radius(value: 3, unit: .km))
    }

    @Test func unitSwitchKeepsResultsConvertsTheRadiusAndNeverSearches() async {
        let api = FakeAPI()
        let preferences = MemoryPreferences()
        let model = await modelWithResults(api: api, preferences: preferences)
        model.toggleSelection("a")
        let before = model.result

        model.setUnitSystem(.imperial)

        #expect(model.unitSystem == .imperial)
        #expect(model.radius == Radius(value: 1.2, unit: .mi))
        #expect(preferences.saved == Radius(value: 1.2, unit: .mi))
        #expect(model.result == before)
        #expect(model.selectedVenueID == "a")
        #expect(model.venues[0].distanceText == "0.3 mi")
        #expect(model.temperatureText == "22°") // temperature is its own preference
        #expect(api.travelRequests.count == 1) // units only reformat
        #expect(api.searchRequests.count == 1)

        model.setUnitSystem(.metric)
        #expect(model.radius == Radius(value: 1.9, unit: .km))
        #expect(model.venues[0].distanceText == "520 m")
        #expect(model.temperatureText == "22°")
        #expect(api.searchRequests.count == 1)

        // The next search sends the chosen unit on the wire.
        model.setUnitSystem(.imperial)
        await model.runQuick("museums")
        #expect(api.searchRequests.last?.radius == Radius(value: 1.2, unit: .mi))
    }

    @Test func shortImperialDistancesUseFeet() async {
        let api = FakeAPI()
        api.searchResult = .success(Fixtures.response([Fixtures.venue("a", distance: 120, walk: 2)]))
        api.travelResult = .failure(APIError.upstream(message: "routes down"))
        let model = await modelWithResults(api: api)
        model.setUnitSystem(.imperial)
        #expect(model.venues[0].distanceText == "390 ft")
    }

    // MARK: Radius slider (live radar)

    @Test func slidingPreviewsTheRadarWithoutSearchingOrSaving() async {
        let api = FakeAPI()
        let preferences = MemoryPreferences()
        let model = await modelWithResults(api: api, preferences: preferences)
        let cameraCommand = model.camera.commandID

        model.previewRadius(Radius(value: 3.04, unit: .km))
        model.previewRadius(Radius(value: 7.3, unit: .km))

        #expect(model.radius == Radius(value: 7.5, unit: .km))
        #expect(model.camera.radiusMeters == 7500)
        // The camera is not re-framed while the finger is on the slider — it is only asked to
        // zoom out if the radar outgrows the viewport.
        #expect(model.camera.command == .ensureRadar(center: Coordinate(lat: 38.7118, lng: -9.13), radiusMeters: 7500))
        #expect(model.camera.commandID > cameraCommand)
        #expect(api.searchRequests.count == 1)
        #expect(preferences.saved == nil)
        #expect(model.phase == .results)
    }

    @Test func releasingTheSliderReRunsTheQueryOnlyWhenResultsAreShowing() async {
        let api = FakeAPI()
        let preferences = MemoryPreferences()
        let model = await modelWithResults(api: api, preferences: preferences)

        model.previewRadius(Radius(value: 4, unit: .km))
        await model.commitRadius()

        #expect(preferences.saved == Radius(value: 4, unit: .km))
        #expect(api.searchRequests.count == 2)
        #expect(api.searchRequests.last?.radius == Radius(value: 4, unit: .km))
        #expect(api.searchRequests.last?.query == "Show me museums")

        // Released where it started: nothing to re-query.
        await model.commitRadius()
        #expect(api.searchRequests.count == 2)
    }

    @Test func releasingTheSliderWhileIdleOnlyReframesTheRadar() async {
        let api = FakeAPI()
        let preferences = MemoryPreferences()
        let model = makeModel(api: api, preferences: preferences)
        await model.useDeviceLocation()

        model.previewRadius(Radius(value: 8, unit: .km))
        await model.commitRadius()

        #expect(api.searchRequests.isEmpty)
        #expect(preferences.saved == Radius(value: 8, unit: .km))
        #expect(model.camera.command == .frame(center: Coordinate(lat: 38.7118, lng: -9.13), radiusMeters: 8000))
    }

    @Test func quickSuccessiveReleasesAreDebouncedIntoOneSearch() async {
        let api = FakeAPI()
        let model = PlannerModel(
            api: api, locator: FakeLocator(), preferences: MemoryPreferences(), now: Fixtures.afternoon,
            defaultUnits: .metric, defaultTimeFormat: .h24, defaultTemperature: .celsius, radiusDebounce: .milliseconds(60)
        )
        await model.useDeviceLocation()
        await model.runQuick("museums")

        model.previewRadius(Radius(value: 3, unit: .km))
        let first = Task { await model.commitRadius() }
        await Task.yield()
        model.previewRadius(Radius(value: 6, unit: .km))
        let second = Task { await model.commitRadius() }
        await first.value
        await second.value

        #expect(api.searchRequests.count == 2)
        #expect(api.searchRequests.last?.radius == Radius(value: 6, unit: .km))
    }

    @Test func userDefaultsPreferencesRoundTrip() throws {
        let suite = "odyssey.tests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let preferences = UserDefaultsPreferences(defaults: defaults)

        #expect(preferences.loadRadius() == nil)
        preferences.saveRadius(Radius(value: 4.5, unit: .mi))
        #expect(preferences.loadRadius() == Radius(value: 4.5, unit: .mi))

        // Corrupt or out-of-range values are ignored rather than sent to the API.
        defaults.set(9999.0, forKey: "odyssey.radius.value")
        #expect(preferences.loadRadius() == nil)
        defaults.set("furlongs", forKey: "odyssey.radius.unit")
        #expect(preferences.loadRadius() == nil)
    }
}
