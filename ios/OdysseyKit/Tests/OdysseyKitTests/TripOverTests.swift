import Foundation
import Testing
@testable import OdysseyKit

// When a group trip is over, and what goes on until then: section 16 of the spec.

private let code = "K7M2PQ4T"
private let ben = Coordinate(lat: 40.7241, lng: -74.0012)
private let ended = APIError.says("trip_ended", 410)

private func plan(_ date: String?, _ zone: String? = Fixtures.newYorkZone, from start: String? = nil, at times: [(String, String)] = [("11:50", "13:20"), ("13:42", "15:12")]) -> TripPlan {
    TripPlan(date: date, mode: .walk, timeZone: zone, startTime: start, stops: times.enumerated().map { index, time in
        TripStop(name: "Stop \(index + 1)", lat: 40.7278 + Double(index) / 1_000, lng: -73.9958, arrive: time.0, depart: time.1)
    })
}

/// A phone in a trip with that last day, at that moment, and a server with a clock of its own. Ben is
/// on the map.
@MainActor
private func trip(
    until lastDay: String = "2026-12-28", _ zone: String = Fixtures.newYorkZone, host: Bool = false, day: TripPlan? = plan(Fixtures.date),
    now: String = "2026-12-23T18:30:00Z", server: TimeInterval = 0, device: TimeZone = Fixtures.newYork, listed: Bool = false
) async -> TripRig {
    let me = Fixtures.member("member-me", "Mia", host: host), other = Fixtures.member("member-ben", "Ben", host: !host, you: false, at: ben)
    let shared = day.map { SharedPlan(title: "SoHo", setBy: host ? "Mia" : "Ben", setAt: "2026-12-23T16:20:00Z", plan: $0) }
    let rig = TripRig(trip: Fixtures.trip(host: host, plan: shared, members: [me, other]), now: Fixtures.moment(now), device: device)
    rig.api.end(on: lastDay, zone)
    rig.api.clock = { [timers = rig.timers] in timers.now.addingTimeInterval(server) }
    rig.passes.kept[code] = "pass-1"
    if listed {
        rig.api.isSignedIn = true
        rig.api.mine.usual = { [mine = rig.api.trip] _ in [mine] }
        await rig.model.restore()
    }
    await rig.model.open(code: code)
    await settle()
    return rig
}

@MainActor
extension TripRig {
    fileprivate func share() async {
        model.startSharing()
        await move()
        #expect(model.switchState == .on)
    }

    fileprivate func sleep(until moment: String) {
        model.offScreen()
        timers.now = Fixtures.moment(moment)
    }

    /// By what this phone knows it is over, and nobody could say so: nothing is sent and nobody is shown, but
    /// what was turned on is not turned off, and nothing is said.
    fileprivate func expectUndecided(sent: Int, _ comment: Comment? = nil) {
        #expect(!model.over && model.wanted, comment)
        #expect(!location.isWatched, comment)
        #expect(model.switchState == .paused, comment)
        #expect(model.pins.isEmpty && model.members.allSatisfy { $0.status == "Not on the map" }, comment)
        #expect(model.mapScene.map { $0.people.isEmpty } == true, comment)
        #expect(api.positions.count == sent && api.stops.count == 0, comment)
        #expect(around.texts.isEmpty && model.error == nil, comment)
    }

    /// Nothing is sent, nobody is shown, and the switch cannot be turned on.
    fileprivate func expectOver(sent: Int, _ comment: Comment? = nil) {
        #expect(model.over, comment)
        #expect(!location.isWatched, comment)
        #expect(model.switchState == .off, comment)
        #expect(model.pins.isEmpty, comment)
        #expect(model.mapScene.map { $0.people.isEmpty && $0.marks.isEmpty } == true, comment)
        #expect(model.strip == nil, comment)
        #expect(api.positions.count == sent, comment)
        model.startSharing()
        #expect(!location.isWatched && !model.wanted, comment)
    }
}

@Suite("Trips: the moment it is over")
@MainActor
struct TripOverTests {
    private let off = "The trip is over, so you're off the map."

    @Test(arguments: ["with a signal", "without one", "on its own screen"])
    func sharingStopsTheMomentTheTripIsOver(_ way: String) async {
        // Between two positions: neither the next one nor the next look is waited for.
        let rig = await trip(until: Fixtures.date, now: "2026-12-24T04:59:02Z"), model = rig.model
        await rig.share()
        if way != "on its own screen" { model.leaveView() }
        if way == "without one" {
            rig.api.tripsRead.usual = { _ in throw APIError.offline }
            rig.api.positions.usual = { _ in throw APIError.offline }
        }
        await rig.timers.advance(.seconds(57.9))
        #expect(rig.location.isWatched)
        #expect(model.pins.count == 2)
        await rig.timers.advance(.seconds(0.2))
        let sent = rig.api.positions.count
        rig.expectOver(sent: sent)
        #expect(rig.around.texts == (way == "on its own screen" ? [] : [off]))
        #expect(model.error == nil)
        await rig.timers.advance(.seconds(60))
        rig.expectOver(sent: sent)
        #expect(rig.around.texts.count <= 1)
        // It can be opened until it is deleted.
        #expect(model.trip?.code == code && rig.passes.kept[code] == "pass-1" && rig.passes.last?.code == code)
    }

    /// The server is the first to know when the host has made it shorter a moment ago.
    @Test func theServerSayingSoIsTheSameAndNoError() async {
        let rig = await trip(), model = rig.model
        await rig.share()
        model.leaveView()
        rig.api.end(on: "2026-12-22", Fixtures.newYorkZone)
        rig.api.positions.usual = { _ in throw APIError.says("trip_over", 409) }
        rig.api.tripsRead.usual = { _ in throw APIError.offline }
        await rig.move()
        await rig.tick()
        rig.expectOver(sent: rig.api.positions.count)
        #expect(rig.around.texts == [off])
        #expect(model.error == nil)
    }

    @Test func notOnePositionAfterTheEndWhenComingBack() async {
        let slept = await trip(until: Fixtures.date), model = slept.model
        await slept.share()
        model.leaveView()
        slept.sleep(until: "2026-12-24T12:00:00Z")
        await model.backOnScreen()
        await slept.move()
        slept.expectOver(sent: 1)
        #expect(slept.around.texts == [off])

        // Asleep without a word from the system: the position that was due is not sent.
        let frozen = await trip(until: Fixtures.date)
        await frozen.share()
        frozen.model.leaveView()
        await frozen.move()
        frozen.timers.now = Fixtures.moment("2026-12-24T12:00:00Z")
        await frozen.timers.advance(.seconds(1))
        frozen.expectOver(sent: 1)

        // The host made it shorter meanwhile: only the server can say so, and it is asked first.
        let shorter = await trip()
        await shorter.share()
        shorter.model.leaveView()
        shorter.sleep(until: "2026-12-24T12:00:00Z")
        shorter.api.end(on: Fixtures.date, Fixtures.newYorkZone)
        let answer = shorter.api.tripsRead.wait()
        let back = Task { await shorter.model.backOnScreen() }
        await settle()
        #expect(!shorter.location.isWatched)
        answer.resolve(shorter.api.trip)
        await back.value
        await shorter.move()
        shorter.expectOver(sent: 1)
        #expect(shorter.around.texts.last == off)

        // Not over: it goes on, once that is known.
        let on = await trip()
        await on.share()
        on.sleep(until: "2026-12-24T12:00:00Z")
        await on.model.backOnScreen()
        await on.move()
        #expect(on.model.switchState == .on)
        #expect(on.api.positions.count == 2)
    }

    @Test func nobodyIsPutBackOnTheMap() async {
        // Over, and then the host moves the last day.
        let rig = await trip(until: Fixtures.date, now: "2026-12-24T04:59:00Z"), model = rig.model
        await rig.share()
        await rig.timers.advance(.seconds(61))
        rig.api.put(nil)
        rig.api.end(on: "2026-12-25", Fixtures.newYorkZone)
        await model.refresh()
        #expect(!model.over && model.running?.code == code)
        #expect(rig.around.texts == ["The last day is now Fri, Dec 25."])
        let sent = rig.api.positions.count
        await rig.move()
        await rig.timers.advance(.seconds(20))
        #expect(model.switchState == .off && !rig.location.isWatched)
        #expect(rig.api.positions.count == sent)
        // By their own hand they are.
        await rig.share()

        // The same while the phone was asleep, whether or not it knew of the end.
        for (lastDay, said) in [(Fixtures.date, "The trip was over, so you're off the map. "), ("2026-12-28", "")] {
            let slept = await trip(until: lastDay)
            await slept.share()
            slept.model.leaveView()
            slept.sleep(until: "2026-12-24T12:00:00Z")
            slept.api.put(nil)
            slept.api.end(on: "2026-12-29", Fixtures.newYorkZone)
            await slept.model.backOnScreen()
            await slept.move()
            #expect(slept.model.switchState == .off && !slept.location.isWatched)
            #expect(slept.api.positions.count == 1)
            #expect(slept.around.texts == ["\(said)The last day is now Tue, Dec 29."])
        }
    }

    /// The host made it longer just before the end, and this phone had not heard of it: for the server
    /// it never ended, so it still shows where they were.
    @Test(arguments: ["awake", "without a signal at first"])
    func whoeverWasTakenOffAtTheEndIsOffOnTheServerToo(_ way: String) async {
        let rig = await trip(until: Fixtures.date, now: "2026-12-24T04:59:58Z"), model = rig.model
        await rig.share()
        rig.api.end(on: "2026-12-25", Fixtures.newYorkZone)
        if way != "awake" { rig.api.tripsRead.fail(APIError.offline) }
        await rig.timers.advance(.seconds(2.5))
        // Their screen is up, or it is asked again until the server has agreed.
        if way != "awake" {
            model.tick()
            model.leaveView()
            await rig.tick()
        }
        #expect(!model.over)
        #expect(rig.yours == nil)
        #expect(rig.api.stops.count == 1)
        #expect(model.switchState == .off && !model.wanted)
        // Once is enough: turned on again they are on it.
        await rig.share()
        await rig.tick()
        #expect(rig.yours != nil && model.switchState == .on)
    }

    @Test func thePhonesOwnClockZoneDoesNotMatter() async throws {
        let tokyo = try #require(TimeZone(identifier: "Asia/Tokyo"))
        // 8 AM on the 24th in Tokyo, eleven in the evening in Lisbon. The second day does not say which
        // clock it is on, so it is that of the trip.
        for zone in [Fixtures.lisbonZone, nil] {
            let evening = await trip(until: Fixtures.date, Fixtures.lisbonZone, day: plan(Fixtures.date, zone, at: [("22:00", "23:30")]), now: "2026-12-23T23:00:00Z", device: tokyo)
            #expect(evening.model.nextIndex == 0 && evening.model.today == Fixtures.date)
        }
        // 9 AM and midnight.
        let rig = await trip(
            until: Fixtures.date, Fixtures.lisbonZone, day: plan(Fixtures.date, Fixtures.lisbonZone, at: [("22:00", "23:59")]), now: "2026-12-23T23:59:00Z", device: tokyo
        ), model = rig.model
        #expect(model.nextIndex == nil && model.dayDone)
        #expect(model.today == Fixtures.date)
        #expect(!model.over)
        #expect(model.lastDays(for: nil, in: model.trip?.timeZone).lowerBound == Fixtures.date)
        await rig.share()
        await rig.timers.advance(.seconds(59))
        #expect(model.switchState == .on)
        await rig.timers.advance(.seconds(1.1))
        rig.expectOver(sent: rig.api.positions.count)
        #expect(model.today == "2026-12-24")
    }

    @Test func aWrongPhoneClockChangesNothing() async {
        // Three hours fast: by itself it would call the trip over at nine in the evening.
        let fast = await trip(until: Fixtures.date, now: "2026-12-24T07:59:00Z", server: -3 * 3600)
        await fast.share()
        await fast.timers.advance(.seconds(59))
        #expect(!fast.model.over && fast.model.switchState == .on)
        await fast.timers.advance(.seconds(1.1))
        fast.expectOver(sent: fast.api.positions.count, "fast")

        // Three hours slow: the same moment.
        let slow = await trip(until: Fixtures.date, now: "2026-12-24T01:59:00Z", server: 3 * 3600)
        #expect(slow.model.today == Fixtures.date)
        await slow.share()
        await slow.timers.advance(.seconds(60.1))
        slow.expectOver(sent: slow.api.positions.count, "slow")
    }

    @Test func aNightOutOnTheLastDayCounts() async {
        let night = plan(Fixtures.date, from: "21:00", at: [("22:00", "23:30"), ("23:50", "01:30")])
        let rig = await trip(until: Fixtures.date, day: night, now: "2026-12-24T05:30:00Z")
        // The server ends it with the last stop.
        rig.api.trip.endsAt = Fixtures.moment("2026-12-24T06:30:00Z")
        await rig.model.refresh()
        await rig.model.open(code: code)
        #expect(rig.model.nextIndex == 1)
        #expect(rig.model.running?.code == code)
        await rig.share()
        rig.sleep(until: "2026-12-24T06:29:00Z")
        await rig.model.backOnScreen()
        await rig.move()
        #expect(rig.model.switchState == .on)
        await rig.timers.advance(.seconds(61))
        rig.expectOver(sent: rig.api.positions.count)
    }

    @Test func whoeverWasNotOnTheMapIsToldNothing() async {
        let rig = await trip(until: Fixtures.date, now: "2026-12-24T04:59:00Z")
        rig.model.leaveView()
        await rig.timers.advance(.seconds(70))
        #expect(rig.model.over && rig.model.pins.isEmpty)
        #expect(rig.around.texts.isEmpty)
        // One look then, and no more of them.
        let looks = rig.api.tripsRead.count
        await rig.timers.advance(.seconds(60))
        #expect(rig.api.tripsRead.count == looks)
        #expect(rig.timers.running == 0)
    }

    @Test func onlyOfATripThatWasGoingOnItIsSaidThatTheHostEndedIt() async {
        for (now, text) in [("2026-12-23T18:30:00Z", "The host ended this trip."), ("2026-12-29T18:30:00Z", "This trip has ended.")] {
            let rig = await trip(now: now), model = rig.model
            rig.api.tripsRead.usual = { _ in throw ended }
            await rig.tick()
            #expect(model.trip == nil && model.dead && rig.passes.kept.isEmpty)
            #expect(model.endedByHost == (text == "The host ended this trip."))
            #expect(rig.around.texts == [text])
        }
    }
}

@Suite("Trips: answers from before the end, or before a sleep")
@MainActor
struct TripLateAnswerTests {
    private let off = "The trip is over, so you're off the map."

    @Test(arguments: ["a look", "a position"])
    func aSlowAnswerFromBeforeTheEndChangesNothing(_ what: String) async {
        /// Asked and answered 15 seconds before the end; the answer is still on its way.
        func asked() async -> (TripRig, Later<Trip>, Trip) {
            let rig = await trip(until: Fixtures.date, now: "2026-12-24T04:59:40Z")
            await rig.share()
            rig.model.leaveView()
            await rig.move()
            let late = what == "a look" ? rig.api.tripsRead.wait() : rig.api.positions.wait()
            await rig.tick()
            // No signal from here on.
            rig.api.tripsRead.usual = { _ in throw APIError.offline }
            rig.api.positions.usual = { _ in throw APIError.offline }
            return (rig, late, rig.api.answered)
        }
        // It arrives two seconds after the end.
        let (rig, late, answer) = await asked()
        await rig.timers.advance(.seconds(17))
        let sent = rig.api.positions.count
        rig.expectOver(sent: sent)
        late.resolve(answer)
        await settle()
        rig.expectOver(sent: sent)
        #expect(rig.around.texts == [off])

        // The host makes it shorter, and that is heard first.
        let (cut, first, earlier) = await asked()
        cut.api.end(on: "2026-12-22", Fixtures.newYorkZone)
        cut.api.tripsRead.usual = { [api = cut.api] _ in api.trip }
        await cut.model.refresh()
        let last = cut.api.positions.count
        cut.expectOver(sent: last)
        first.resolve(earlier)
        await settle()
        cut.expectOver(sent: last)

        // It arrives just before: the server's clock has gone on meanwhile, and the end stays where it is.
        let (soon, slow, before) = await asked()
        await soon.timers.advance(.seconds(12))
        slow.resolve(before)
        await settle()
        #expect(!soon.model.over && soon.model.pins.count == 2)
        await soon.timers.advance(.seconds(3.1))
        soon.expectOver(sent: soon.api.positions.count)

        // It is delivered as the phone wakes up, hours later, and there is no other one: that decides nothing.
        let (slept, old, given) = await asked()
        slept.sleep(until: "2026-12-24T12:00:00Z")
        let count = slept.api.positions.count
        let back = Task { await slept.model.backOnScreen() }
        old.resolve(given)
        await back.value
        await slept.move()
        await slept.timers.advance(.seconds(30))
        slept.expectUndecided(sent: count)
        slept.api.tripsRead.usual = { [api = slept.api] _ in api.trip }
        await slept.tick()
        slept.expectOver(sent: count)
        #expect(slept.around.texts == [off])
    }

    /// "Change", pressed just before the end: it is done, but what the answer says of the time is old.
    @Test func whatTheHostChangedJustBeforeTheEndIsDone() async {
        let rig = await trip(until: Fixtures.date, host: true, now: "2026-12-24T04:59:58Z"), model = rig.model
        await rig.share()
        let late = rig.api.lastDays.wait()
        let changing = Task { await model.changeLastDay(to: "2026-12-26") }
        await settle()
        rig.api.end(on: "2026-12-26", Fixtures.newYorkZone)
        let answer = rig.api.answered
        rig.api.tripsRead.usual = { _ in throw APIError.offline }
        await rig.timers.advance(.seconds(4))
        #expect(model.over)
        rig.api.tripsRead.usual = { [api = rig.api] _ in api.trip }
        late.resolve(answer)
        await changing.value
        #expect(!model.over && model.trip?.lastDay == "2026-12-26")
        #expect(rig.around.texts.last == "The last day is now Sat, Dec 26.")
        // The end has taken them off, and that is so.
        #expect(rig.yours == nil && model.switchState == .off)
    }

    @Test(arguments: ["awake", "asleep", "asleep without an answer", "the server first"])
    func theEndIsSaidOnce(_ way: String) async {
        let rig = await trip(until: Fixtures.date, now: "2026-12-24T04:59:52Z"), model = rig.model
        await rig.share()
        model.leaveView()
        switch way {
        case "awake": await rig.timers.advance(.seconds(10))
        case "the server first":
            rig.api.end(on: "2026-12-22", Fixtures.newYorkZone)
            rig.api.positions.usual = { _ in throw APIError.says("trip_over", 409) }
            let late = rig.api.tripsRead.wait()
            await rig.move()
            await rig.tick()
            late.reject(APIError.offline)
        default:
            if way != "asleep" { rig.api.tripsRead.fail(APIError.offline) }
            rig.sleep(until: "2026-12-24T12:00:00Z")
            await model.backOnScreen()
        }
        await rig.timers.advance(.seconds(60))
        // That the host moved the last day is news of its own.
        func said() -> [String] { rig.around.texts.filter { !$0.hasPrefix("The last day") } }
        #expect(said() == [off])
        rig.expectOver(sent: rig.api.positions.count)
        // The server agrees by now: nobody asks any more, until the next return, which says nothing either.
        #expect(rig.timers.running == 0)
        rig.sleep(until: "2026-12-25T12:00:00Z")
        await model.backOnScreen()
        #expect(said() == [off])
    }

    @Test func aTripMadeLongerWhileAsleepGoesOn() async {
        let rig = await trip(until: Fixtures.date), model = rig.model
        await rig.share()
        let ways = rig.api.routes.count
        // The host added days in the evening: for nobody was it ever over. Their position is too old to
        // be shown, but nobody has switched it off.
        rig.sleep(until: "2026-12-24T15:00:00Z")
        rig.api.end(on: "2026-12-28", Fixtures.newYorkZone)
        rig.api.setPlan(plan("2026-12-24"), by: "Ben")
        rig.goQuiet()
        let answer = rig.api.tripsRead.wait()
        let back = Task { await model.backOnScreen() }
        await settle()
        // Until the answer is there nothing is judged, sent, or asked for.
        rig.around.here = FakeLocation.here.offset(north: 900)
        model.keepRoute()
        await model.showStop(0)
        model.tick()
        await rig.timers.advance(.seconds(10))
        #expect(!model.over && model.strip != nil && rig.around.texts.isEmpty)
        // By what this phone knows it is over: nobody else is shown either.
        #expect(!model.pins.contains { !$0.isYou })
        #expect(!rig.location.isWatched)
        #expect(rig.api.positions.count == 1 && rig.api.routes.count == ways)
        answer.resolve(rig.api.trip)
        await back.value
        #expect(rig.location.isWatched && model.wanted)
        #expect(rig.api.routes.count == ways + 1)
        await rig.move()
        #expect(model.switchState == .on && rig.api.positions.count == 2)
        #expect(rig.around.texts == ["Ben added a new day. The last day is now Mon, Dec 28."])
        #expect(rig.api.stops.count == 0)
        await rig.timers.advance(.seconds(30))
        #expect(model.switchState == .on)
    }

    @Test(arguments: [1, 2, 12], [true, false])
    func oneFailedRequestAfterWakingDecidesNothing(_ failures: Int, onItsScreen: Bool) async {
        for longer in [true, false] {
            let rig = await trip(until: Fixtures.date), model = rig.model
            await rig.share()
            if !onItsScreen { model.leaveView() }
            rig.sleep(until: "2026-12-24T12:00:00Z")
            if longer {
                rig.api.end(on: "2026-12-28", Fixtures.newYorkZone)
                rig.goQuiet()
            }
            for _ in 0..<failures { rig.api.tripsRead.fail(APIError.offline) }
            await model.backOnScreen()
            // It is asked every five seconds, on every screen.
            for _ in 1..<failures {
                await rig.move()
                rig.expectUndecided(sent: 1)
                await rig.tick()
            }
            rig.expectUndecided(sent: 1)
            #expect(model.strip == "You're on the group's map: SoHo, Dec 23")
            await rig.tick()
            await rig.move()
            if longer {
                #expect(!model.over && model.switchState == .on && rig.api.positions.count == 2)
                #expect(rig.around.texts == ["The last day is now Mon, Dec 28."])
            } else {
                rig.expectOver(sent: 1)
                #expect(rig.around.texts == (onItsScreen ? [] : [off]))
            }
            #expect(rig.api.stops.count == 0)
        }
    }

    /// The end comes while Odyssey is on screen, and the last word from the server is old.
    @Test func anEndWithoutASignalIsNotFinalEither() async {
        for (minutes, isFinal) in [(4.0, true), (6, false)] {
            let rig = await trip(until: Fixtures.date, now: "2026-12-24T04:00:00Z"), model = rig.model
            await rig.share()
            model.leaveView()
            await rig.timers.advance(.seconds(60 * (60 - minutes)))
            rig.api.tripsRead.usual = { _ in throw APIError.offline }
            rig.api.positions.usual = { _ in throw APIError.offline }
            await rig.timers.advance(.seconds(60 * minutes - 1))
            #expect(!model.over && rig.location.isWatched)
            await rig.timers.advance(.seconds(1.1))
            model.dismissError()
            let sent = rig.api.positions.count
            if isFinal {
                rig.expectOver(sent: sent)
                #expect(rig.around.texts == [off])
                continue
            }
            rig.expectUndecided(sent: sent)
            await rig.timers.advance(.seconds(60))
            rig.expectUndecided(sent: sent)
            // The host had made it longer, which nobody could hear.
            rig.api.end(on: "2026-12-28", Fixtures.newYorkZone)
            rig.goQuiet()
            rig.api.positions.usual = { [api = rig.api] sent in
                api.put(sent.at)
                return api.trip
            }
            rig.api.tripsRead.usual = { [api = rig.api] _ in api.trip }
            await rig.tick()
            await rig.move()
            #expect(model.switchState == .on && rig.api.positions.count == sent + 1)
            #expect(rig.around.texts == ["The last day is now Mon, Dec 28."] && rig.api.stops.count == 0)
        }
    }

    /// A link is tapped, Odyssey put away, and the answer delivered the next day.
    @Test func anOldAnswerAboutATripBeingOpenedDecidesNothingEither() async {
        for longer in [true, false] {
            let rig = TripRig(trip: TripRig.guestTrip()), model = rig.model
            rig.api.clock = { [timers = rig.timers] in timers.now }
            rig.api.end(on: Fixtures.date, Fixtures.newYorkZone)
            rig.passes.kept[code] = "pass-1"
            let old = rig.api.answered, slow = rig.api.tripsRead.wait()
            let opening = Task { await model.open(code: code) }
            await settle()
            rig.sleep(until: "2026-12-24T12:00:00Z")
            await model.backOnScreen()
            rig.api.tripsRead.usual = { _ in throw APIError.offline }
            slow.resolve(old)
            await opening.value
            await settle()
            #expect(model.trip != nil && !model.over && model.pins.isEmpty)
            if longer { rig.api.end(on: "2026-12-28", Fixtures.newYorkZone) }
            rig.api.tripsRead.usual = { [api = rig.api] _ in api.trip }
            await rig.tick()
            #expect(model.over == !longer)
        }
    }

    @Test func withoutAnAnswerNothingIsSentUntilThereIsOne() async {
        // It has not passed: sharing goes on with the first answer, and not before.
        let rig = await trip(), model = rig.model
        await rig.share()
        model.leaveView()
        rig.sleep(until: "2026-12-24T15:00:00Z")
        rig.api.tripsRead.fail(APIError.offline)
        await model.backOnScreen()
        // Not by hand either: nobody knows whether these people are still travelling.
        model.startSharing()
        await rig.move()
        #expect(!model.over && !rig.location.isWatched && rig.api.positions.count == 1)
        #expect(model.switchState == .waiting)
        await rig.tick()
        await rig.move()
        #expect(model.switchState == .on && rig.api.positions.count == 2)
        #expect(rig.around.texts.isEmpty)

        // It passes before anybody answers.
        rig.sleep(until: "2026-12-29T04:59:50Z")
        rig.api.tripsRead.usual = { _ in throw APIError.offline }
        await model.backOnScreen()
        await rig.timers.advance(.seconds(20))
        rig.expectUndecided(sent: 2)
        rig.api.tripsRead.usual = { [api = rig.api] _ in api.trip }
        await rig.tick()
        rig.expectOver(sent: 2)
        #expect(rig.around.texts == [off])
    }

    /// It says how things were in the evening. The host may have ended the trip since.
    @Test func anAnswerFromBeforeTheSleepStartsNothing() async {
        let rig = await trip(), model = rig.model
        await rig.share()
        model.leaveView()
        let late = rig.api.tripsRead.wait()
        await rig.tick()
        let answer = rig.api.answered, sent = rig.api.positions.count
        rig.sleep(until: "2026-12-24T15:00:00Z")
        rig.api.tripsRead.usual = { _ in throw APIError.offline }
        let back = Task { await model.backOnScreen() }
        late.resolve(answer)
        await back.value
        await rig.move()
        #expect(!rig.location.isWatched && rig.api.positions.count == sent)

        // Nor does one that was to open a trip: who was where is long past.
        let new = await trip(day: plan("2026-12-24"))
        await new.model.leave()
        new.passes.kept[code] = "pass-1"
        let slow = new.api.tripsRead.wait()
        let opening = Task { await new.model.open(code: code) }
        await settle()
        let evening = new.api.answered
        new.sleep(until: "2026-12-24T15:00:00Z")
        await new.model.backOnScreen()
        new.api.tripsRead.usual = { _ in throw APIError.offline }
        new.around.here = FakeLocation.here
        let ways = new.api.routes.count
        slow.resolve(evening)
        await opening.value
        await settle()
        #expect(new.model.trip?.code == code && new.model.viewing)
        #expect(new.model.pins.isEmpty && new.api.routes.count == ways)
        // The next answer says who is there now.
        new.api.tripsRead.usual = { [api = new.api] _ in api.trip }
        await new.tick()
        #expect(new.model.pins.count == 1 && new.api.routes.count == ways + 1)
    }

    /// Gone again before the answer: it is of no use to anybody.
    @Test func leavingTheScreenAgainBeforeTheAnswerStartsNothing() async {
        let rig = await trip(), model = rig.model
        await rig.share()
        model.offScreen()
        let answer = rig.api.tripsRead.wait()
        let back = Task { await model.backOnScreen() }
        await settle()
        // The way that is known stays on screen meanwhile.
        let way = model.route
        rig.around.here = FakeLocation.here.offset(north: 900)
        model.keepRoute()
        #expect(way != nil && model.route == way)
        model.offScreen()
        answer.resolve(rig.api.trip)
        await back.value
        #expect(!rig.location.isWatched && rig.timers.running == 0)
        await model.backOnScreen()
        #expect(rig.location.isWatched)
    }
}

@Suite("Trips: until it is over")
@MainActor
struct TripOfSeveralDaysTests {
    /// An old pin sends the group to the wrong place.
    @Test func nobodyStaysOnTheMapWithoutASignal() async {
        let rig = await trip(), model = rig.model
        await rig.share()
        rig.api.tripsRead.usual = { _ in throw APIError.offline }
        rig.api.positions.usual = { _ in throw APIError.offline }
        await rig.timers.advance(.seconds(295))
        #expect(model.pins.count == 2 && model.mapScene?.people.map(\.name) == ["Ben"])
        #expect(model.members.map(\.status) == ["On the map", "On the map"])
        await rig.timers.advance(.seconds(10))
        #expect(model.pins.isEmpty && model.mapScene?.people.isEmpty == true)
        #expect(model.members.map(\.displayName) == ["Mia", "Ben"] && model.members.allSatisfy { $0.status == "Not on the map" })
        #expect(model.switchState == .paused)
        // This phone knows where it is itself.
        #expect(model.mapScene?.marks.count == 1)
        // They come back with the next answer.
        rig.api.tripsRead.usual = { [api = rig.api] _ in api.trip }
        await rig.tick()
        #expect(model.pins.count == 2 && model.mapScene?.people.map(\.name) == ["Ben"])

        // The next morning, in a trip that goes on.
        rig.sleep(until: "2026-12-24T15:00:00Z")
        rig.api.tripsRead.usual = { _ in throw APIError.offline }
        await model.backOnScreen()
        #expect(!model.over && model.pins.isEmpty && model.mapScene?.people.isEmpty == true)
        // A minute away from it is no reason to hide anybody.
        let short = await trip()
        short.sleep(until: "2026-12-23T18:31:00Z")
        short.api.tripsRead.usual = { _ in throw APIError.offline }
        await short.model.backOnScreen()
        #expect(short.model.pins.map(\.displayName) == ["Ben"])
    }

    @Test func lookingAtAStopDoesNotUndoTheEndOfTheDay() async {
        // Ten in the evening, with four days to go; and on the last day, for a guest, and with nobody else.
        let host = await trip(host: true, now: "2026-12-24T03:00:00Z")
        let last = await trip(until: Fixtures.date, host: true, now: "2026-12-24T03:00:00Z")
        let guest = await trip(now: "2026-12-24T03:00:00Z")
        let alone = await trip(until: Fixtures.date, host: true, now: "2026-12-24T03:00:00Z")
        alone.change(members: Array(alone.api.trip.members.prefix(1)))
        await alone.model.refresh()
        for (rig, next, waits) in [(host, TripNext.nextDay, true), (last, nil, false), (guest, nil, true), (alone, .invite, false)] as [(TripRig, TripNext?, Bool)] {
            let model = rig.model, morning = model.nextDayStart
            for picked in [nil, 0, 1] as [Int?] {
                if let picked { await model.showStop(picked) }
                #expect(model.dayDone && model.awaitsNextDay == waits)
                #expect(model.next == next && model.nextDayStart == morning)
                // The stop is there to look at, with the way to it.
                #expect(model.card?.index == picked && model.stopRows.firstIndex(where: \.shown) == picked)
                #expect((model.card?.directions != nil) == (picked != nil))
            }
        }
        // While the day goes on, the one tapped is the one to go to.
        let day = await trip()
        await day.model.showStop(0)
        #expect(day.model.next == day.model.card.map(TripNext.directions) && day.model.card?.index == 0)
    }

    @Test func aTripWithoutADayAsksTheHostForOne() async {
        let host = await trip(host: true, day: nil)
        #expect(host.model.next == .firstDay)
        host.api.setPlan(plan(Fixtures.date))
        await host.model.refresh()
        #expect(host.model.next == host.model.card.map(TripNext.directions))
        host.timers.now = Fixtures.moment("2026-12-24T03:00:00Z")
        await host.model.refresh()
        #expect(host.model.next == .nextDay)
        // Guests wait for it, and one that is over asks nobody.
        #expect(await trip(day: nil).model.next == nil)
        #expect(await trip(host: true, day: nil, now: "2026-12-29T18:30:00Z").model.next == .ownDay)

        // Started around a day, it does not ask for one while that is on its way.
        let new = TripRig(signedIn: true), late = new.api.shared.wait()
        let starting = Task { await new.model.createAround(name: "SoHo", title: "SoHo", plan: plan(Fixtures.date)) }
        await settle()
        #expect(new.model.trip != nil && new.model.plan == nil)
        #expect(new.model.next == .invite)
        late.reject(APIError.offline)
        _ = await starting.value
        #expect(new.model.next == .firstDay)
    }

    @Test func theTimesThereAreExplained() async throws {
        let tokyo = try #require(TimeZone(identifier: "Asia/Tokyo")), lisbon = try #require(TimeZone(identifier: Fixtures.lisbonZone))
        let london = try #require(TimeZone(identifier: "Europe/London"))
        let evening = plan(Fixtures.date, Fixtures.lisbonZone, at: [("22:00", "23:30")])
        func line(_ device: TimeZone, day: TripPlan? = evening, until: String = "2026-12-28") async -> String? {
            await trip(until: until, Fixtures.lisbonZone, day: day, now: "2026-12-23T23:00:00Z", device: device).model.clockThere
        }
        // 8 AM in Tokyo.
        #expect(await line(tokyo) == "These are the times there. It's 11\(nb)PM there now.")
        // London is another zone with the same clock.
        #expect(await line(lisbon) == nil)
        #expect(await line(london) == nil)
        // A day that does not say is on the clock of the trip; without a day there is nothing to explain.
        #expect(await line(tokyo, day: plan(Fixtures.date, nil)) != nil)
        #expect(await line(tokyo, day: nil) == nil)
        #expect(await line(tokyo, until: "2026-12-22") == nil)
    }

    @Test func aDayWithoutAClockKeepsTheTripsClock() async throws {
        let tokyo = try #require(TimeZone(identifier: "Asia/Tokyo"))
        let rig = await trip(until: Fixtures.date, Fixtures.lisbonZone, host: true, day: nil, device: tokyo)
        // One day longer: the end is midnight in Lisbon, not in Tokyo.
        await rig.model.sharePlan(title: "Alfama", plan: plan("2026-12-24", nil))
        #expect(rig.api.shared.last?.plan.timeZone == Fixtures.lisbonZone)
        #expect(rig.api.shared.last?.plan.date == "2026-12-24")
        #expect(rig.model.trip?.endsAt == Fixtures.moment("2026-12-25T00:00:00Z"))
        // Its own comes first.
        await rig.model.sharePlan(title: "SoHo", plan: plan("2026-12-24"))
        #expect(rig.api.shared.last?.plan.timeZone == Fixtures.newYorkZone)
        // With neither, that of the phone is the best there is.
        let open = TripRig(device: tokyo)
        open.passes.kept[code] = "pass-1"
        await open.model.open(code: code)
        await open.model.sharePlan(title: "SoHo", plan: plan("2026-12-24", nil))
        #expect(open.api.shared.last?.plan.timeZone == "Asia/Tokyo")
    }

    @Test func leavingATripThatIsOverPromisesNothing() async {
        let rig = await trip(now: "2026-12-29T18:30:00Z"), model = rig.model
        #expect(model.leaveQuestion == "Your name is deleted from the trip.")
        await model.leave()
        #expect(rig.around.told.map(\.text) == ["You left the trip."])
        #expect(rig.around.told.last?.action == nil)
        #expect(model.left == nil && rig.leftTrips.kept == nil)
        #expect(model.trip == nil && model.opened == nil && rig.passes.kept.isEmpty && !model.viewing)
        // While it goes on there is a way back.
        #expect(await trip().model.leaveQuestion == "Your name and place on the map are deleted. You can join again with the same link.")
    }

    @Test func theMenuShowsTheTripAsItIs() async {
        let rig = await trip(until: Fixtures.date, host: true, listed: true), model = rig.model
        await model.changeLastDay(to: "2026-12-28")
        rig.api.trip.members.append(Fixtures.member("member-cleo", "Cleo", host: false, you: false))
        await model.refresh()
        model.leaveView()
        // Also once another one is open, and what the list knew is older.
        rig.api.second = Fixtures.trip("AAAA2222", name: "Porto", host: false)
        rig.passes.kept["AAAA2222"] = "pass-2"
        await model.open(code: "AAAA2222")
        rig.timers.now = Fixtures.moment("2026-12-24T15:00:00Z")
        model.tick()
        #expect(model.trips.first { $0.code == code }.map(model.line(of:)) == "3 people, until Dec 28")

        // Opened, it is asked for again; without a signal it stays as it was.
        let asked = rig.api.mine.count
        rig.api.end(on: "2026-12-30", Fixtures.newYorkZone)
        rig.api.mine.usual = { [api = rig.api] _ in [api.trip] }
        await model.menuOpened()
        #expect(rig.api.mine.count == asked + 1)
        #expect(model.trips.first { $0.code == code }.map(model.line(of:)) == "3 people, until Dec 30")
        rig.api.mine.usual = { _ in throw APIError.offline }
        await model.menuOpened()
        #expect(model.trips.count == 2)

        // Nobody asks for a trip that is over any more, but the Menu does as it opens.
        let guest = await trip(until: Fixtures.date, now: "2026-12-24T15:00:00Z")
        guest.model.leaveView()
        await guest.timers.advance(.seconds(10))
        guest.api.end(on: "2026-12-28", Fixtures.newYorkZone)
        #expect(guest.model.trips.map(guest.model.line(of:)) == ["Over"])
        await guest.model.menuOpened()
        #expect(guest.model.trips.map(guest.model.line(of:)) == ["2 people, until Dec 28"])
        #expect(guest.model.strip != nil)
    }

    @Test func aRememberedTripIsAskedForAtEveryReturn() async {
        let before = await trip(until: Fixtures.date)
        let rig = TripRig(trip: before.api.trip), model = rig.model
        rig.passes.kept = before.passes.kept
        rig.passes.last = before.passes.last
        // When it is over, not whether.
        #expect(rig.passes.last?.until == Fixtures.moment("2026-12-24T05:00:00Z"))
        rig.api.tripsRead.usual = { _ in throw APIError.offline }
        model.begin()
        await model.restore()
        #expect(model.trip == nil && model.strip != nil)
        rig.sleep(until: "2026-12-24T15:00:00Z")
        await model.backOnScreen()
        #expect(rig.api.tripsRead.count == 2 && model.strip == nil)
        // The host has added days: the next return knows.
        rig.api.end(on: "2026-12-28", Fixtures.newYorkZone)
        rig.api.tripsRead.usual = { [api = rig.api] _ in api.trip }
        rig.sleep(until: "2026-12-24T16:00:00Z")
        await model.backOnScreen()
        #expect(model.strip == "You're in a group trip: SoHo, Dec 23")
        #expect(rig.passes.last?.until == Fixtures.moment("2026-12-29T05:00:00Z"))
        let asked = rig.api.tripsRead.count
        rig.sleep(until: "2026-12-24T17:00:00Z")
        await model.backOnScreen()
        #expect(rig.api.tripsRead.count == asked + 1)
    }

    @Test func aTripGoesOnBetweenTwoDays() async {
        let rig = await trip(host: true, now: "2026-12-24T15:00:00Z"), model = rig.model
        #expect(model.running == KnownTrip(code: code, name: "SoHo, Dec 23"))
        #expect(model.dayDone && model.awaitsNextDay && !model.over)
        #expect(model.hosted?.code == code)
        model.leaveView()
        #expect(model.strip == "You're in a group trip: SoHo, Dec 23")
        let looks = rig.api.tripsRead.count
        await rig.timers.advance(.seconds(10))
        #expect(rig.api.tripsRead.count == looks + 2)
        await rig.share()

        // Closed, and opened again without a signal: the same, and not any more once it is over.
        for (now, runs) in [("2026-12-26T15:00:00Z", true), ("2026-12-29T15:00:00Z", false)] {
            let again = TripRig(now: Fixtures.moment(now))
            again.passes.kept = rig.passes.kept
            again.passes.last = rig.passes.last
            again.api.tripsRead.usual = { _ in throw APIError.offline }
            again.model.begin()
            await again.model.restore()
            #expect((again.model.strip != nil) == runs)
            #expect(again.model.opened?.code == code)
        }
    }

    @Test func theLastDayAsksForNoNextDay() async {
        let rig = await trip(until: Fixtures.date, host: true, now: "2026-12-23T21:00:00Z")
        #expect(rig.model.dayDone && !rig.model.over)
        #expect(!rig.model.awaitsNextDay)
        // Nor does a trip without a last day.
        let open = await TripRig.guest(plan: SharedPlan(title: "x", setBy: "Ana", setAt: "x", plan: plan(Fixtures.date, at: [("09:00", "10:00")])))
        #expect(open.model.dayDone && !open.model.awaitsNextDay)
    }

    @Test func aLaterDayMovesTheLastDay() async {
        let host = await trip(until: Fixtures.date, host: true)
        await host.model.sharePlan(title: "SoHo", plan: plan("2026-12-24"))
        #expect(host.model.trip?.lastDay == "2026-12-24")
        #expect(host.around.texts == ["The group sees this day now. The last day is now Thu, Dec 24."])
        // An earlier one leaves it as it is.
        await host.model.sharePlan(title: "SoHo", plan: plan(Fixtures.date))
        #expect(host.model.trip?.lastDay == "2026-12-24")
        #expect(host.around.texts.last == "The group sees this day now.")

        let guest = await trip(until: Fixtures.date)
        guest.api.setPlan(plan("2026-12-24"), by: "Ben")
        guest.api.end(on: "2026-12-24", Fixtures.newYorkZone)
        await guest.tick()
        #expect(guest.around.texts == ["Ben added a new day. The last day is now Thu, Dec 24."])
        guest.api.setPlan(plan("2026-12-24", at: [("11:00", "12:00")]), by: "Ben")
        await guest.tick()
        #expect(guest.around.texts.last == "Ben changed the day.")
    }

    @Test func theHostMovesTheLastDayAlsoOfATripThatIsOver() async throws {
        let rig = await trip(until: Fixtures.date, host: true, now: "2026-12-24T15:00:00Z"), model = rig.model
        #expect(model.over && model.running == nil)
        await model.changeLastDay(to: Fixtures.date) // as it is
        #expect(rig.api.lastDays.count == 0)
        rig.api.lastDays.fail(APIError.offline)
        await model.changeLastDay(to: "2026-12-27")
        #expect(model.error == "You seem to be offline." && model.over)
        await model.retry()
        let asked = try #require(rig.api.lastDays.last)
        #expect(asked.lastDay == "2026-12-27" && asked.timeZone == Fixtures.newYorkZone)
        #expect(!model.over && model.running?.code == code)
        #expect(rig.around.texts == ["The last day is now Sun, Dec 27."])

        // One that never had any is on the clock of its day, or of the phone.
        for (day, zone) in [(plan(Fixtures.date, Fixtures.lisbonZone), Fixtures.lisbonZone), (nil, Fixtures.newYorkZone)] {
            let open = TripRig(trip: Fixtures.trip(plan: day.map { SharedPlan(title: "x", setBy: "Ana", setAt: "x", plan: $0) }))
            open.passes.kept[code] = "pass-1"
            await open.model.open(code: code)
            await open.model.changeLastDay(to: "2026-12-27")
            #expect(open.api.lastDays.last?.timeZone == zone)
        }
    }

    @Test func aTripStartsWithItsLastDayAndADayAlwaysHasAClock() async {
        let rig = TripRig(signedIn: true)
        await rig.model.createAround(name: "Lisbon", title: "Alfama", plan: plan("2026-12-26", Fixtures.lisbonZone), lastDay: "2026-12-29")
        #expect(rig.api.created.asked == [TripAsked(name: "Lisbon", lastDay: "2026-12-29", timeZone: Fixtures.lisbonZone)])
        // The clock at the place is not known: the phone's own.
        await rig.model.createAround(name: "SoHo", title: "SoHo", plan: plan("2026-12-26", nil))
        #expect(rig.api.created.last == TripAsked(name: "SoHo", lastDay: "2026-12-26", timeZone: Fixtures.newYorkZone))
        #expect(rig.api.shared.last?.plan.timeZone == Fixtures.newYorkZone)
    }

    @Test func theMenuSaysUntilWhenAndThatItIsOver() async {
        let rig = await trip(listed: true), model = rig.model
        // What the list knew is older than what the open trip says.
        rig.api.end(on: "2026-12-29", Fixtures.newYorkZone)
        await model.refresh()
        #expect(model.trips.map(model.line(of:)) == ["2 people, until Dec 29"])
        model.leaveView()
        rig.timers.now = Fixtures.moment("2026-12-30T05:00:00Z")
        model.tick()
        await settle()
        #expect(model.trips.map(model.line(of:)) == ["Over"])
        // After a start without a signal its name is all there is.
        #expect(model.opened.map(model.line(of:)) == "Over")
        #expect(model.line(of: KnownTrip(code: code, name: "x", until: Fixtures.moment("2026-12-30T05:00:01Z"))) == "You're in this trip.")
        #expect(model.line(of: KnownTrip(code: code, name: "x")) == "You're in this trip.")
        // Without a last day it is until it is deleted.
        #expect(model.line(of: Fixtures.trip()) == "1 person, until Jan 22")
    }

    @Test func theDaysATripCanEndOn() {
        let noon = WallClock(string: "2026-12-23T12:00")!
        #expect(DayPlanning.lastDays(plan("2026-12-26"), at: noon) == "2026-12-26"..."2027-12-23")
        #expect(DayPlanning.lastDays(plan("2026-12-20"), at: noon).lowerBound == "2026-12-23")
        #expect(DayPlanning.lastDays(nil, at: noon).lowerBound == "2026-12-23")
        // The evening of yesterday that is still going on.
        let night = plan("2026-12-22", from: "21:00", at: [("23:50", "01:30")])
        #expect(DayPlanning.lastDays(night, at: WallClock(string: "2026-12-23T00:30")!).lowerBound == "2026-12-22")
        #expect(DayPlanning.isApart("2026-12-23", from: plan("2026-12-31"), until: nil))
        #expect(!DayPlanning.isApart("2026-12-23", from: plan("2026-12-30"), until: "2027-01-05"))
        #expect(!DayPlanning.isApart("2026-12-23", from: plan(nil), until: nil) && !DayPlanning.isApart("2026-12-23", from: nil, until: nil))
    }

    /// Started before there was a last day, or by an older app: over when it is deleted.
    @Test func aTripWithoutALastDay() async {
        let rig = await TripRig.guest(), model = rig.model
        rig.api.trip.endsAt = Fixtures.moment(rig.api.trip.expiresAt)
        rig.api.clock = { [timers = rig.timers] in timers.now }
        rig.api.trip.members[0] = Fixtures.member(you: false, at: ben)
        await rig.share()
        model.leaveView()
        await rig.later(minutes: 11 * 60) // half past midnight at the place
        // Its day has passed, but the others see them: the strip says so until that is turned off.
        #expect(!model.over && model.pins.count == 2)
        #expect(model.strip == "You're on the group's map: SoHo, Dec 23")
        await model.stopSharing()
        #expect(model.strip == nil && model.running == nil)
        #expect(model.trip?.code == code)
        // Until then everything works in it.
        await model.open(code: code)
        await rig.share()
        rig.sleep(until: "2027-01-22T17:41:00Z")
        await model.backOnScreen()
        rig.expectOver(sent: 2)
    }

    @Test func aNewPassIsKeptWhenTheTripLivesLonger() async {
        let rig = await trip(), model = rig.model
        rig.api.newPass = "pass-2"
        let slow = rig.api.positions.wait()
        model.startSharing()
        await rig.move()
        await model.refresh()
        #expect(rig.passes.kept[code] == "pass-2")
        // An answer to a question asked with the old one still counts.
        rig.api.put(ben)
        slow.resolve(rig.api.trip)
        await settle()
        #expect(model.switchState == .on)
        await model.refresh()
        #expect(rig.api.tripsRead.last?.pass == "pass-2")
        #expect(rig.passes.kept[code] == "pass-2")

        // Found again after a start, too.
        let again = TripRig(trip: rig.api.trip)
        again.passes.kept[code] = "pass-2"
        again.passes.last = rig.passes.last
        again.api.newPass = "pass-3"
        again.model.begin()
        await again.model.restore()
        #expect(again.passes.kept[code] == "pass-3")
    }

    @Test func theStripSaysWhoSeesMe() async {
        let rig = await trip(), model = rig.model
        let seen = "You're on the group's map: SoHo, Dec 23", inIt = "You're in a group trip: SoHo, Dec 23"
        #expect(model.strip == inIt)
        model.startSharing()
        #expect(model.strip == inIt) // nobody sees them yet
        await rig.move()
        #expect(model.strip == seen)
        rig.goQuiet()
        await model.refresh()
        #expect(model.switchState == .paused && model.strip == seen)
        rig.api.stops.fail(APIError.offline)
        await model.stopSharing()
        #expect(model.switchState == .stuck && model.strip == seen)
        await model.refresh()
        #expect(model.strip == inIt)
    }

    @Test func aDayOfTheGroupThatSetsOffBeforeMidnightIsReadRight() async {
        let night = plan(Fixtures.date, from: "23:50", at: [("00:00", "01:00"), ("01:10", "02:30")])
        let rig = await trip(until: Fixtures.date, day: night, now: "2026-12-24T04:52:00Z")
        #expect(rig.model.nextIndex == 0 && !rig.model.dayDone)
        // Ten past midnight is the middle of it, not the day after.
        rig.timers.now = Fixtures.moment("2026-12-24T05:10:00Z")
        rig.api.trip.endsAt = Fixtures.moment("2026-12-24T07:30:00Z")
        await rig.model.refresh()
        #expect(rig.model.nextIndex == 0)
        #expect(!DayPlanning.hasPassed(night, at: WallClock(string: "2026-12-24T00:10")!))
    }

    // MARK: Somebody far away

    @Test func somebodyFarAwayReadsHowFarAndGetsNoWayOfTravelling() async throws {
        let rig = await trip(), model = rig.model
        func way(_ minutes: Int, _ meters: Double, estimated: Bool = false) -> MemberRoute {
            let stop = plan(nil).stops[1]
            return MemberRoute(
                stop: .init(index: 1, name: stop.name, lat: stop.lat, lng: stop.lng, arrive: nil, depart: nil),
                minutes: minutes, distanceMeters: meters, encodedPolyline: nil, estimated: estimated
            )
        }
        func card(_ route: MemberRoute) async throws -> TripCard {
            rig.api.routes.next(route)
            await model.showStop(1)
            return try #require(model.card)
        }
        let near = try await card(way(180, 14_000))
        #expect(near.way == "3 h walk for you." && !near.far)
        #expect(near.directions?.absoluteString.contains("travelmode=walking") == true)
        let far = try await card(way(181, 14_100))
        #expect(far.way == "You're about 14 km away." && far.far)
        #expect(far.directions?.absoluteString.contains("travelmode") == false)
        // No way was found at all: across the sea.
        #expect(try await card(way(60, 5_567_400, estimated: true)).way == "You're about 5,570 km away.")
        rig.around.units = .imperial
        #expect(model.card?.way == "You're about 3,460 mi away.")
    }

    @Test func theMapOpensOnTheDayOfTheGroupNotOnAnOcean() async throws {
        let lisbon = Coordinate(lat: Fixtures.lisbon.lat, lng: Fixtures.lisbon.lng)
        let rig = await trip()
        rig.api.trip.members[1] = Fixtures.member("member-ben", "Ben", you: false, at: lisbon)
        await rig.model.refresh()
        let scene = try #require(rig.model.mapScene)
        #expect(scene.people.map(\.at) == [lisbon])
        #expect(!scene.fit.contains(lisbon))
        #expect(scene.fit.count == 3) // two stops, and this phone
        // Without a day there is nothing else to show.
        rig.api.setPlan(nil)
        await rig.model.refresh()
        #expect(rig.model.mapScene?.fit.contains(lisbon) == true)
    }
}

@Suite("Trips: what is asked, and what is taken back")
@MainActor
struct TripRestraintTests {
    @Test func theWayIsAskedForOnTheTripScreenOnly() async {
        let before = await trip()
        let rig = TripRig(trip: before.api.trip), model = rig.model
        rig.passes.kept = before.passes.kept
        rig.passes.last = before.passes.last
        model.begin()
        await model.restore()
        #expect(model.trip?.code == code)
        // Looking for places on the three steps, and walking on.
        for north in [0.0, 200, 400] {
            rig.around.here = FakeLocation.here.offset(north: north)
            model.keepRoute()
            await settle()
        }
        #expect(rig.api.routes.count == 0)
        await model.open(code: code)
        await settle()
        #expect(rig.api.routes.count == 1)
        #expect(model.card?.way != nil)
        model.leaveView()
        rig.around.here = FakeLocation.here
        model.keepRoute()
        await settle()
        #expect(rig.api.routes.count == 1)

        // Nor for a trip that is over.
        let over = await trip(now: "2026-12-29T18:30:00Z")
        await over.model.showStop(0)
        #expect(over.api.routes.count == 0)
    }

    @Test func offAtTheEndIsOffOnTheServer() async {
        let rig = await trip(), model = rig.model
        await rig.share()
        let slow = rig.api.stops.wait()
        let off = Task { await model.stopSharing() }
        await settle()
        model.startSharing()
        await rig.move()
        await rig.tick()
        let offAgain = Task { await model.stopSharing() }
        await settle()
        // The first "off" gets through at last, and after it whatever was sent meanwhile.
        let on = rig.yours?.coordinate
        rig.api.put(nil)
        slow.resolve(rig.api.trip)
        if rig.api.positions.count > 1 { rig.api.put(on) }
        await off.value
        await offAgain.value
        await rig.timers.advance(.seconds(30))
        #expect(rig.yours == nil)
        #expect(model.switchState == .off && !model.wanted)

        // Left on at the end, it is on.
        let last = rig.api.stops.wait()
        await rig.share()
        let once = Task { await model.stopSharing() }
        await settle()
        model.startSharing()
        await rig.move()
        rig.api.put(nil)
        last.resolve(rig.api.trip)
        await once.value
        await rig.move()
        await rig.tick()
        #expect(model.switchState == .on && rig.yours != nil)
    }

    /// The server dropped them long ago: "Trying again" would go on for ever.
    @Test(arguments: ["trip_not_found", "not_a_member"])
    func whoeverIsNotInItAnyMoreIsNotTakenOffForEver(answer: String) async {
        let rig = await trip(), model = rig.model
        await rig.share()
        rig.api.stops.fail(APIError.offline)
        await model.stopSharing()
        #expect(model.stuck)
        rig.api.stops.usual = { _ in throw APIError.says(answer, answer == "not_a_member" ? 401 : 404) }
        await rig.timers.advance(.seconds(60))
        #expect(rig.api.stops.count == 2)
        #expect(!model.stuck && model.trip == nil && model.dead)
    }

    @Test func signingOutTakesTheLastPositionOffTheMap() async {
        let before = await trip()
        // Odyssey was closed and opened again, without a signal at first: only the pass is known.
        for signal in [true, false] {
            let rig = TripRig(trip: before.api.trip, signedIn: true)
            rig.api.put(ben)
            rig.passes.kept = before.passes.kept
            rig.passes.last = before.passes.last
            if !signal { rig.api.tripsRead.usual = { _ in throw APIError.offline } }
            rig.model.begin()
            await rig.model.restore()
            #expect((rig.model.trip != nil) == signal)
            await rig.model.signOut()
            #expect(rig.api.stops.asked.map(\.pass) == ["pass-1"])
            #expect(rig.yours == nil)
            #expect(rig.passes.kept.isEmpty && rig.passes.last == nil)
        }
    }
}
