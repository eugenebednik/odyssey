import Foundation
import Testing
@testable import OdysseyKit

/// Somebody at home in Los Angeles at 7:06 in the morning looks at Lisbon, where it is 15:06 and
/// the museums are open.
@MainActor
@Suite("PlannerModel: \"now\" is now at the place")
struct PlaceTimeTests {
    private let losAngeles = TimeZone(identifier: "America/Los_Angeles")!
    private let morningAtHome = WallClock(year: 2026, month: 12, day: 23, hour: 7, minute: 6)

    /// The API's own answer for Lisbon, asked at 07:06 because the zone was not known yet.
    private let lisbonContext = """
    {"weather":{"temperatureC":22,"temperatureF":71.6,"condition":"Clear"},
     "daylight":{"sunrise":"07:51","sunset":"17:19","remainingMinutes":568},"timeZone":"Europe/Lisbon"}
    """

    private func lisbonAPI() -> FakeAPI {
        let api = FakeAPI()
        api.locationResults = .success([LocationResult(label: "Alfama · Lisbon", city: "Lisbon", lat: 38.7118, lng: -9.13)])
        api.contextResult = Result { try APIClient.decode(ContextResponse.self, from: Data(lisbonContext.utf8)) }
        api.searchResult = .success(Fixtures.response([
            Fixtures.venue("mock-city-museum-of-art", hours: Fixtures.hours([("10:00", "18:00")])),
            Fixtures.venue("mock-natural-history", name: "Natural History", hours: Fixtures.hours([("09:00", "17:00")])),
            Fixtures.venue("mock-museum-of-design", name: "Museum of Design", hours: Fixtures.hours([("11:00", "20:00")])),
        ]))
        return api
    }

    private func atHome(_ api: FakeAPI, now: WallClock? = nil, placeClockWait: Duration = PlannerModel.placeClockWait) -> PlannerModel {
        PlannerModel(api: api, now: now ?? morningAtHome, deviceTimeZone: losAngeles, defaultTimeFormat: .h12, placeClockWait: placeClockWait)
    }

    /// Spins until `condition` holds (the model hops through suspension points).
    private func eventually(_ condition: () async -> Bool) async {
        for _ in 0..<2000 {
            if await condition() { return }
            await Task.yield()
        }
    }

    /// Time for anything that is going to happen by itself to have happened.
    private func settle() async {
        for _ in 0..<200 { await Task.yield() }
    }

    // MARK: Whose clock

    @Test func aFarawayPlaceIsJudgedByItsOwnClock() async {
        let api = lisbonAPI()
        let model = atHome(api)

        await model.pickLocation("Lisbon")
        await model.runQuick("museums")

        #expect(model.planningTime == WallClock(year: 2026, month: 12, day: 23, hour: 15, minute: 6))
        #expect(api.searchRequests.first?.localTime == "2026-12-23T15:06")
        #expect(model.venues[0].hours.statusText == "Open until 6:00 PM")
        #expect(model.venues.allSatisfy { !$0.hours.isClosed })
        #expect(model.timeSource == .device) // still live, nobody moved it
        #expect(model.daylightRemainingMinutes == 133) // 17:19 − 15:06
        // The phone's own clock is still there for whoever needs it.
        #expect(model.deviceTime == morningAtHome)
        #expect(model.placeTime == WallClock(year: 2026, month: 12, day: 23, hour: 15, minute: 6))
    }

    @Test func theStateSaysWhoseClockItIsWhenTheTwoDiffer() async {
        let api = lisbonAPI()
        let model = atHome(api)
        #expect(!model.placeClockDiffers)

        await model.pickLocation("Lisbon")

        #expect(model.placeClockDiffers)
        #expect(model.placeClockText == "3:06 PM in Lisbon")

        // Another zone with the same clock is nothing to explain.
        api.contextResult = .success(ContextResponse(timeZone: "America/Tijuana"))
        await model.pickLocation("Tijuana")
        #expect(model.placeTimeZone?.identifier == "America/Tijuana")
        #expect(!model.placeClockDiffers)
        #expect(model.placeClockText == nil)
    }

    @Test func aPlaceWithoutANameStillSaysItsTimeIsLocal() async {
        let api = lisbonAPI()
        api.locationResults = .success([LocationResult(label: "38.7118, -9.1300", city: nil, lat: 38.7118, lng: -9.13)])
        let model = atHome(api)

        await model.pickLocation("38.7118, -9.13")

        #expect(model.placeClockText == "3:06 PM local time")
    }

    @Test func atHomeThereIsNothingToSay() async {
        let model = PlannerModel(api: FakeAPI(), now: Fixtures.afternoon)
        await model.useDeviceLocation()
        #expect(!model.placeClockDiffers)
        #expect(model.placeClockText == nil)
    }

    @Test func minutesAndMidnightPassAtThePlace() async {
        let api = lisbonAPI()
        let model = atHome(api)
        await model.pickLocation("Lisbon")
        await model.runQuick("museums")

        await model.tick(WallClock(year: 2026, month: 12, day: 23, hour: 7, minute: 7))
        #expect(model.planningTime.clockText == "15:07")
        #expect(api.searchRequests.count == 1)

        // Midnight in Lisbon is 16:00 in Los Angeles: a new day of opening hours.
        await model.tick(WallClock(year: 2026, month: 12, day: 23, hour: 16, minute: 0))
        #expect(api.searchRequests.count == 2)
        #expect(api.searchRequests.last?.localTime == "2026-12-24T00:00")

        // Midnight at home is not.
        await model.tick(WallClock(year: 2026, month: 12, day: 24, hour: 0, minute: 0))
        #expect(api.searchRequests.count == 2)
    }

    @Test func aChosenTimeIsTheTimeOnTheClockAtThePlace() async {
        let api = lisbonAPI()
        let gate = Gate()
        api.contextGate = gate
        let model = atHome(api)
        await model.setTime(WallClock(year: 2026, month: 12, day: 24, hour: 10, minute: 30))

        let picking = Task { await model.pickLocation("Lisbon") }
        await eventually { await gate.waitingCount == 1 }
        // Chosen by hand, so there is no zone to wait for.
        await model.runQuick("museums")
        #expect(api.searchRequests.first?.localTime == "2026-12-24T10:30")

        await gate.open()
        await picking.value
        #expect(model.planningTime == WallClock(year: 2026, month: 12, day: 24, hour: 10, minute: 30))
        #expect(api.searchRequests.count == 1)
        #expect(model.placeClockText == "10:30 AM in Lisbon")

        await model.resetTimeToNow()
        #expect(model.planningTime == WallClock(year: 2026, month: 12, day: 23, hour: 15, minute: 6))
    }

    @Test func anotherPlaceStartsWithoutTheLastOnesZone() async {
        let api = lisbonAPI()
        let model = atHome(api)
        await model.pickLocation("Lisbon")
        let gate = Gate()
        api.contextGate = gate
        api.contextResult = .success(ContextResponse(timeZone: "Asia/Tokyo"))

        let picking = Task { await model.pickLocation("Tokyo") }
        await eventually { await gate.waitingCount == 1 }
        #expect(model.placeTimeZone == nil)
        #expect(model.planningTime == morningAtHome)

        await gate.open()
        await picking.value
        #expect(model.planningTime == WallClock(year: 2026, month: 12, day: 24, hour: 0, minute: 6))
    }

    @Test(arguments: [nil, "Mars/Olympus_Mons"])
    func noZoneOrOneThisPhoneDoesNotKnowLeavesTheDevicesClock(zone: String?) async {
        let api = lisbonAPI()
        api.contextResult = .success(ContextResponse(timeZone: zone))
        let model = atHome(api)

        await model.pickLocation("Lisbon")
        await model.runQuick("museums")

        #expect(model.placeTimeZone == nil)
        #expect(api.searchRequests.first?.localTime == "2026-12-23T07:06")
    }

    @Test func losingTheWeatherLaterDoesNotLoseTheZone() async {
        let api = lisbonAPI()
        let model = atHome(api)
        await model.pickLocation("Lisbon")

        api.contextResult = .failure(APIError.upstream(message: "weather down"))
        await model.refreshContext()

        #expect(model.context == nil)
        #expect(model.planningTime == WallClock(year: 2026, month: 12, day: 23, hour: 15, minute: 6))
    }

    // MARK: Waiting for the zone

    @Test func aSearchInATypedPlaceWaitsForItsZone() async {
        #expect(PlannerModel.placeClockWait == .seconds(3))
        let api = lisbonAPI()
        let gate = Gate()
        api.contextGate = gate
        let model = atHome(api)

        let picking = Task { await model.pickLocation("Lisbon") }
        await eventually { await gate.waitingCount == 1 }
        let search = Task { await model.runQuick("museums") }
        await eventually { model.phase == .thinking }
        await settle()
        // Under way as far as anybody can see, but not yet asked with the wrong clock.
        #expect(model.phase == .thinking)
        #expect(model.steps.first?.text == "Understanding “museums”")
        #expect(api.searchRequests.isEmpty)

        await gate.open()
        await picking.value
        await search.value

        #expect(api.searchRequests.map(\.localTime) == ["2026-12-23T15:06"])
        #expect(model.phase == .results)
    }

    @Test func theWaitIsShortAndALateZoneKeepsResultsAndPicks() async {
        let api = lisbonAPI()
        let gate = Gate()
        api.contextGate = gate
        let model = atHome(api, placeClockWait: .milliseconds(20))

        let picking = Task { await model.pickLocation("Lisbon") }
        await eventually { await gate.waitingCount == 1 }
        await model.runQuick("museums")
        #expect(api.searchRequests.map(\.localTime) == ["2026-12-23T07:06"])
        #expect(model.venues[0].hours.statusText == "Opens 10:00 AM")
        model.toggleDaySelection("mock-city-museum-of-art")
        model.toggleSelection("mock-natural-history")
        let result = model.result

        await gate.open()
        await picking.value

        // Same day there: the statuses follow the clock on the phone, and nothing is asked again.
        #expect(model.venues[0].hours.statusText == "Open until 6:00 PM")
        #expect(api.searchRequests.count == 1)
        #expect(model.result == result)
        #expect(model.daySelection == ["mock-city-museum-of-art"])
        #expect(model.selectedVenueID == "mock-natural-history")
        #expect(model.location?.city == "Lisbon")
    }

    @Test func aLateZoneWhereItIsAnotherDayAsksAgainAndKeepsThePicks() async {
        let api = lisbonAPI()
        let gate = Gate()
        api.contextGate = gate
        api.contextResult = .success(ContextResponse(timeZone: "Asia/Tokyo"))
        let model = atHome(api, now: WallClock(year: 2026, month: 12, day: 23, hour: 20, minute: 0), placeClockWait: .milliseconds(20))

        let picking = Task { await model.pickLocation("Tokyo") }
        await eventually { await gate.waitingCount == 1 }
        await model.runQuick("museums")
        #expect(api.searchRequests.last?.localTime == "2026-12-23T20:00")
        model.toggleDaySelection("mock-city-museum-of-art")

        await gate.open()
        await picking.value

        // Wednesday's hours were asked for on what is already Thursday there.
        #expect(api.searchRequests.map(\.localTime) == ["2026-12-23T20:00", "2026-12-24T13:00"])
        #expect(model.phase == .results)
        #expect(model.daySelection == ["mock-city-museum-of-art"])
    }

    @Test func aZoneThatArrivesDuringASecondSearchDoesNotBringBackTheFirst() async {
        let api = lisbonAPI()
        let gate = Gate()
        api.contextGate = gate
        api.contextResult = .success(ContextResponse(timeZone: "Asia/Tokyo"))
        let evening = WallClock(year: 2026, month: 12, day: 23, hour: 20, minute: 0)
        let model = atHome(api, now: evening)
        let picking = Task { await model.pickLocation("Tokyo") }
        await eventually { await gate.waitingCount == 1 }
        await model.setTime(evening) // chosen by hand, so the first search does not wait
        await model.runQuick("museums")
        await model.resetTimeToNow()

        let second = Task { await model.runQuick("ramen") }
        await eventually { model.phase == .thinking }
        await gate.open()
        await picking.value
        await second.value

        #expect(api.searchRequests.map(\.query) == ["museums", "ramen"])
        #expect(api.searchRequests.last?.localTime == "2026-12-24T13:00")
        #expect(model.phase == .results)
    }

    @Test func aZoneThatCouldNotBeFetchedIsAskedForAgainByTheNextSearch() async {
        let api = lisbonAPI()
        let answer = api.contextResult
        api.contextResult = .failure(APIError.transport(message: "offline"))
        let model = atHome(api)
        await model.pickLocation("Lisbon")
        #expect(model.placeTimeZone == nil)

        api.contextResult = answer
        await model.runQuick("museums")

        // One dropped request must not leave Lisbon on Los Angeles time for good.
        #expect(api.contextCalls.count == 2)
        #expect(api.searchRequests.map(\.localTime) == ["2026-12-23T15:06"])
    }

    @Test func whereThePhoneIsItsOwnClockWillDo() async {
        let api = lisbonAPI()
        let gate = Gate()
        api.contextGate = gate
        let model = PlannerModel(api: api, now: Fixtures.afternoon)
        let locating = Task { await model.useDeviceLocation() }
        await eventually { await gate.waitingCount == 1 }

        await model.runQuick("museums")

        #expect(api.searchRequests.map(\.localTime) == ["2026-09-20T14:20"])
        await gate.open()
        await locating.value
    }

    @Test func aPlanInATypedPlaceWaitsForTheZoneToo() async {
        let api = lisbonAPI()
        let gate = Gate()
        api.contextGate = gate
        let model = atHome(api)
        let picking = Task { await model.pickLocation("Lisbon") }
        await eventually { await gate.waitingCount == 1 }
        await model.setTime(morningAtHome) // chosen by hand, so the search does not wait
        await model.runQuick("museums")
        await model.resetTimeToNow()
        model.toggleDaySelection("mock-city-museum-of-art")
        model.toggleDaySelection("mock-museum-of-design")

        let planning = Task { await model.planDay() }
        await eventually { model.phase == .planning }
        #expect(model.phase == .planning)
        #expect(api.planRequests.isEmpty)

        await gate.open()
        await picking.value
        await planning.value

        #expect(api.planRequests.map(\.localTime) == ["2026-12-23T15:06"])
        #expect(model.phase == .plan)
        #expect(!model.isPlanStale)
    }

    @Test func aPlanMadeOnTheWrongClockIsOutOfDateOnceTheZoneIsKnown() async {
        let api = lisbonAPI()
        let gate = Gate()
        api.contextGate = gate
        let model = atHome(api, placeClockWait: .milliseconds(20))
        let picking = Task { await model.pickLocation("Lisbon") }
        await eventually { await gate.waitingCount == 1 }
        await model.runQuick("museums")
        model.toggleDaySelection("mock-city-museum-of-art")
        model.toggleDaySelection("mock-museum-of-design")
        await model.planDay()
        #expect(api.planRequests.map(\.localTime) == ["2026-12-23T07:06"])
        #expect(!model.isPlanStale)

        await gate.open()
        await picking.value

        // Never dropped and never made again by itself, but it sets off eight hours ago.
        #expect(model.phase == .plan)
        #expect(model.isPlanStale)

        await model.planDay()
        #expect(api.planRequests.last?.localTime == "2026-12-23T15:06")
        #expect(!model.isPlanStale)
    }

    @Test func aZoneThatReadsTheSameLeavesAPlanAsItIs() async {
        let api = lisbonAPI()
        let gate = Gate()
        api.contextGate = gate
        let model = PlannerModel(api: api, now: Fixtures.afternoon, deviceTimeZone: TimeZone(identifier: "Europe/London")!)
        let locating = Task { await model.useDeviceLocation() }
        await eventually { await gate.waitingCount == 1 }
        await model.runQuick("museums")
        model.toggleDaySelection("mock-city-museum-of-art")
        model.toggleDaySelection("mock-museum-of-design")
        await model.planDay()

        await gate.open()
        await locating.value

        #expect(model.placeTimeZone?.identifier == "Europe/Lisbon")
        #expect(!model.isPlanStale)
    }

    @Test func midnightThereLeavesAFinishedPlanAlone() async {
        let api = lisbonAPI()
        let model = atHome(api)
        await model.pickLocation("Lisbon")
        await model.runQuick("museums")
        model.toggleDaySelection("mock-city-museum-of-art")
        model.toggleDaySelection("mock-museum-of-design")
        await model.planDay()

        // 16:00 in Los Angeles: the middle of the day for the person looking at it.
        await model.tick(WallClock(year: 2026, month: 12, day: 23, hour: 16, minute: 0))
        #expect(model.phase == .plan)
        #expect(!model.isPlanStale)
        #expect(api.searchRequests.count == 1)

        // The new day's hours come once the plan is closed, and the ticks stay.
        model.backToResults()
        await model.tick(WallClock(year: 2026, month: 12, day: 23, hour: 16, minute: 1))
        #expect(api.searchRequests.last?.localTime == "2026-12-24T00:01")
        #expect(model.daySelection == ["mock-city-museum-of-art", "mock-museum-of-design"])
    }

    @Test func givingUpDuringTheWaitSendsNothing() async {
        let api = lisbonAPI()
        let gate = Gate()
        api.contextGate = gate
        let model = atHome(api)
        let picking = Task { await model.pickLocation("Lisbon") }
        await eventually { await gate.waitingCount == 1 }

        let search = Task { await model.runQuick("museums") }
        await eventually { model.phase == .thinking }
        model.newRequest()
        await gate.open()
        await picking.value
        await search.value

        #expect(api.searchRequests.isEmpty)
        #expect(model.phase == .idle)
    }
}
