import Foundation
import Testing
@testable import OdysseyKit

private let start = PlanOrigin(lat: Fixtures.soho.lat, lng: Fixtures.soho.lng, label: Fixtures.soho.label)
private let noon = WallClock(string: "\(Fixtures.date)T12:40")!

private func request(_ venues: [Venue] = [Fixtures.art, Fixtures.design, Fixtures.market], keepOrder: Bool? = nil) -> PlanRequest {
    PlanRequest(
        origin: start, localTime: noon.localTimeString, mode: .walk, keepOrder: keepOrder, timeFormat: .h12,
        stops: venues.map { PlanRequestStop(venue: $0, at: noon) }
    )
}

private func stop(_ arrive: String?, _ depart: String?) -> TripStop { TripStop(name: "x", lat: 1, lng: 2, arrive: arrive, depart: depart) }

@Suite("The times of a day")
struct DayTimesTests {
    private let late = [stop("22:30", "23:40"), stop("23:55", "00:50"), stop("01:10", "02:00")]

    private func next(_ stops: [TripStop], _ date: String?, _ now: String) throws -> Int? {
        DayPlanning.nextStopIndex(TripPlan(date: date, stops: stops), at: try #require(WallClock(string: now)))
    }

    @Test func onlyGoForward() throws {
        let times = DayPlanning.timeline(TripPlan(stops: late))
        #expect(times.map(\.arrive) == [1350, 1435, 1510])
        #expect(times.map(\.depart) == [1420, 1490, 1560])
        #expect(DayPlanning.minutes(into: Fixtures.date, at: try #require(WallClock(string: "2026-12-24T00:30"))) == 1470)
        #expect(DayPlanning.minutes(into: Fixtures.date, at: try #require(WallClock(string: "2026-12-22T23:00"))) == -60)
    }

    @Test(arguments: [
        ("2026-12-20T09:00", 0), ("2026-12-23T23:39", 0), ("2026-12-23T23:40", 1), ("2026-12-24T00:49", 1),
        ("2026-12-24T01:59", 2), ("2026-12-24T02:00", nil), ("2026-12-24T22:30", nil),
    ] as [(String, Int?)])
    func theNextStopBeforeDuringBetweenAfterPastMidnight(now: String, index: Int?) throws {
        #expect(try next(late, Fixtures.date, now) == index)
    }

    /// The first stop is on the next morning already, which only the time to set off tells.
    @Test func aDayThatSetsOffBeforeMidnightIsReadRight() throws {
        let night = TripPlan(date: Fixtures.date, startTime: "23:55", stops: [stop("00:05", "01:05"), stop("01:15", "02:15")])
        #expect(DayPlanning.timeline(night).map(\.arrive) == [1445, 1515])
        #expect(DayPlanning.timeline(night).map(\.depart) == [1505, 1575])
        func at(_ time: String) throws -> WallClock { try #require(WallClock(string: time)) }
        #expect(DayPlanning.nextStopIndex(night, at: try at("2026-12-23T23:55")) == 0)
        #expect(DayPlanning.nextStopIndex(night, at: try at("2026-12-24T01:05")) == 1)
        #expect(!DayPlanning.hasPassed(night, at: try at("2026-12-24T00:10")))
        #expect(DayPlanning.hasPassed(night, at: try at("2026-12-24T03:00")))
    }

    @Test func aDayWithoutADateIsTonightsUntilTheNightIsNearerThanTheNextEvening() throws {
        #expect(try next(late, nil, "2026-12-24T00:30") == 1)
        #expect(try next(late, nil, "2026-12-24T03:00") == nil)
        #expect(try next(late, nil, "2026-12-24T18:00") == 0)
        // The next evening begins when it sets off, not at its first stop.
        let night = TripPlan(startTime: "22:00", stops: [stop("00:30", "02:30")])
        #expect(DayPlanning.nextStopIndex(night, at: try #require(WallClock(string: "2026-12-24T12:20"))) == 0)
    }

    @Test func stopsWithoutTimesAreNeverOverAndNoStopsAreNoNextOne() throws {
        #expect(try next([stop(nil, nil)], "2026-12-01", "2026-12-23T12:00") == 0)
        #expect(try next([], Fixtures.date, "2026-12-23T12:00") == nil)
    }
}

@Suite("What a trip or a link gets of a day")
struct SharedDayTests {
    private let plan = Fixtures.answer(request(), polyline: "abc")

    @Test func stopsAndTimesNeverWhereItStartsAndNoRoute() throws {
        let shared = TripPlan(plan, timeZone: Fixtures.newYorkZone)
        let sent = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(shared)) as? [String: Any])
        #expect(Set(sent.keys) == ["date", "mode", "timeZone", "startTime", "stops"])
        let stops = try #require(sent["stops"] as? [[String: Any]])
        #expect(stops.count == 3)
        #expect(stops.allSatisfy { Set($0.keys) == ["name", "kind", "lat", "lng", "arrive", "depart"] })
        #expect(shared.stops.map(\.arrive) == plan.stops.map(\.arrive))
        #expect(shared.date == Fixtures.date)
        // Says no place, and that the first stop of a day which sets off at 23:55 is on the next morning.
        #expect(shared.startTime == plan.startTime)
    }

    @Test func isTheSameDayOrAnother() {
        let shared = TripPlan(plan, timeZone: Fixtures.newYorkZone)
        #expect(DayPlanning.isSame(plan, as: shared))
        #expect(!DayPlanning.isSame(plan, as: nil))
        func changed(_ change: (inout DayPlan) -> Void) -> DayPlan {
            var other = plan
            change(&other)
            return other
        }
        #expect(!DayPlanning.isSame(changed { $0.date = "2026-12-24" }, as: shared))
        #expect(!DayPlanning.isSame(changed { $0.mode = .drive }, as: shared))
        #expect(!DayPlanning.isSame(changed { $0.stops.removeFirst() }, as: shared))
        #expect(!DayPlanning.isSame(changed { $0.stops[0].depart = "14:05" }, as: shared))
        // An app from before there was a date.
        #expect(DayPlanning.isSame(plan, as: TripPlan(stops: shared.stops)))
    }
}

@Suite("A stop as a plan is asked for with it")
struct StopRequestTests {
    @Test func hasTheHoursOfTheDayItIsForAndHowItIsThen() throws {
        #expect(PlanRequestStop(venue: Fixtures.kitchen, at: noon).hours == PlanStopHours(status: .closed, alwaysOpen: false, today: Fixtures.windows([("17:00", "24:00")])))
        let night = try #require(WallClock(string: "\(Fixtures.date)T23:00"))
        #expect(PlanRequestStop(venue: Fixtures.kitchen, at: night).hours.status == .closingSoon)
        #expect(PlanRequestStop(venue: Fixtures.park, at: noon).hours == PlanStopHours(status: .unknown, alwaysOpen: false, today: []))
        #expect(PlanRequestStop(venue: Fixtures.park, at: noon).address == nil)
    }

    @Test func hasAStayOnlyWhenSomebodyChoseOneAndFitsWhatTheServerTakes() {
        #expect(PlanRequestStop(venue: Fixtures.art, at: noon).dwellMinutes == nil)
        #expect(PlanRequestStop(venue: Fixtures.art, at: noon, dwellMinutes: 45).dwellMinutes == 45)
        let long = PlanRequestStop(venue: Fixtures.venue("x", String(repeating: "n", count: 300), kind: String(repeating: "k", count: 300), address: String(repeating: "a", count: 300)), at: noon)
        #expect([long.name.count, long.kind.count, long.address?.count] == [160, 80, 240])
        let tips = (1...5).map { TryThis(name: "Item \($0)", source: .wellKnown) }
        #expect(PlanRequestStop(venue: Fixtures.venue(tryThis: tips), at: noon).tryThis?.count == 3)
    }
}

@Suite("A day changed by hand")
struct ChangedDayTests {
    private let plan = Fixtures.answer(request())

    @Test func keepsTheNotesItHad() {
        let changed = Fixtures.answer(request([Fixtures.market, Fixtures.design, Fixtures.art], keepOrder: true))
        #expect(changed.stops.map(\.note) == ["", "", ""])
        #expect(DayPlanning.withNotes(changed, from: plan).stops.map(\.note) == ["About Market Hall.", "About Museum of Design.", "About City Museum of Art."])
        #expect(DayPlanning.withNotes(changed, from: nil).stops[0].note == "")
    }

    @Test func knowsTheWaysThatWereMeasuredInBothDirectionsAndNoOthers() {
        func leg(_ from: String?, _ to: String?) -> [Double]? {
            DayPlanning.leg(in: plan, from: from, to: to).map { [Double($0.minutes), $0.meters] }
        }
        #expect(leg(nil, Fixtures.art.id) == [10, 800])
        #expect(leg(Fixtures.design.id, Fixtures.art.id) == [10, 800])
        #expect(leg(nil, Fixtures.market.id) == [10, 800])
        #expect(leg(Fixtures.art.id, Fixtures.market.id) == nil)
        #expect(leg(nil, Fixtures.design.id) == nil)
    }
}
