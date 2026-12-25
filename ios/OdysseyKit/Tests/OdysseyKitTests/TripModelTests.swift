import Foundation
import Testing
@testable import OdysseyKit

private let code = "K7M2PQ4T"
private let here = FakeLocation.here
private let fix = Coordinate(lat: 40.7241, lng: -74.0012)

/// What POST /v1/trips/{code}/me/route is about: the design museum is open and next at 13:30.
private let day = TripPlan(date: Fixtures.date, mode: .walk, timeZone: Fixtures.newYorkZone, stops: [
    TripStop(name: "City Museum of Art", kind: "Art museum", lat: 40.727838, lng: -73.995807, arrive: "11:50", depart: "13:20"),
    TripStop(name: "Museum of Design", kind: "Design & architecture", lat: 40.72483, lng: -74.011453, arrive: "13:42", depart: "15:12"),
    TripStop(name: "Market Hall", kind: "Food hall", lat: 40.726276, lng: -73.999308, arrive: "15:29", depart: "16:09"),
])

private func shared(_ plan: TripPlan = day, by: String = "Ana", at: String = "2026-12-23T16:20:00Z") -> SharedPlan {
    SharedPlan(title: "SoHo, Dec 23", setBy: by, setAt: at, plan: plan)
}

private let ended = APIError(code: "trip_ended", status: 410, message: "This trip has ended.")
private let gone = APIError(code: "trip_not_found", status: 404, message: "That trip link is not valid any more.")
private let notMember = APIError(code: "not_a_member", status: 401, message: "x")

@MainActor
final class FakeSurroundings: TripSurroundings {
    var here: Coordinate?
    var mode: TravelMode = .walk
    var timeFormat: TimeFormat = .h12
    var units: UnitSystem = .metric
    private(set) var told: [Message] = []
    private(set) var forgotten = 0
    var texts: [String] { told.map(\.text) }

    init(here: Coordinate?) { self.here = here }
    func tell(_ message: Message) { told.append(message) }
    func forgetDay() { forgotten += 1 }
}

/// Used from the main actor only.
final class MemoryPasses: TripPassStoring, @unchecked Sendable {
    var kept: [String: String] = [:]
    var known: [KnownTrip] = []
    /// The one opened last.
    var last: KnownTrip? {
        get { known.first }
        set { known = newValue.map { [$0] } ?? [] }
    }
    func pass(for code: String) -> String? { kept[code] }
    func setPass(_ pass: String?, for code: String) { kept[code] = pass }
    func all() -> [String: String] { kept }
    func opened() -> [KnownTrip] { known }
    func rememberOpened(_ trips: [KnownTrip]) { known = trips }
    func clear() {
        kept = [:]
        known = []
    }
}

final class MemoryLeftTrip: LeftTripStoring, @unchecked Sendable {
    var kept: KnownTrip?
    func left() -> KnownTrip? { kept }
    func remember(_ trip: KnownTrip?) { kept = trip }
}

/// A phone in a group trip, at 1:30 PM in New York.
@MainActor
final class TripRig {
    let api = FakeAPI()
    let timers: FakeTimers
    let location: FakeLocation
    let passes = MemoryPasses()
    let leftTrips = MemoryLeftTrip()
    let around: FakeSurroundings
    let model: TripModel

    init(
        trip: Trip = Fixtures.trip(), signedIn: Bool = false, mine: [Trip] = [], permission: LocationPermission = .granted,
        at: Coordinate? = FakeLocation.here, now: Date = Fixtures.moment("2026-12-23T18:30:00Z"), device: TimeZone = Fixtures.newYork
    ) {
        timers = FakeTimers(now: now)
        api.trip = trip
        api.isSignedIn = signedIn
        api.mine.usual = { _ in mine }
        location = FakeLocation(permission)
        around = FakeSurroundings(here: at)
        model = TripModel(api: api, location: location, surroundings: around, passes: passes, leftTrips: leftTrips, timers: timers, deviceTimeZone: device)
    }

    static let ben = Fixtures.member("member-ben", "Ben", host: false, you: false)

    /// A trip of Ana's own, with Ben in it.
    static func hosting(plan: SharedPlan? = nil, signedIn: Bool = false, permission: LocationPermission = .granted) async -> TripRig {
        let rig = TripRig(trip: Fixtures.trip(plan: plan, members: [Fixtures.member(), ben]), signedIn: signedIn, permission: permission)
        await rig.model.create(name: "SoHo, Dec 23")
        await settle()
        return rig
    }

    static func guestTrip(_ plan: SharedPlan? = shared()) -> Trip {
        Fixtures.trip(host: false, plan: plan, members: [Fixtures.member(you: false), Fixtures.member("member-ben", "Ben", host: false)])
    }

    /// Ben, who came by the link, in a trip that has a day.
    static func guest(plan: SharedPlan? = shared(), at: Coordinate? = FakeLocation.here) async -> TripRig {
        let rig = TripRig(trip: guestTrip(plan), at: at)
        await rig.model.open(code: code)
        await rig.model.join(code: code, displayName: "Ben")
        await settle()
        return rig
    }

    static func onTheMap(signedIn: Bool = false) async -> TripRig {
        let rig = await hosting(signedIn: signedIn)
        rig.model.startSharing()
        await rig.move()
        #expect(rig.model.switchState == .on)
        return rig
    }

    func move(to at: Coordinate = Coordinate(lat: 40.7241, lng: -74.0012), accuracy: Int = 12) async {
        location.move(to: at, accuracy: accuracy)
        await settle()
    }

    /// Five seconds later: a refresh, and a position if there is one.
    func tick() async { await timers.advance(.seconds(5)) }

    /// Much later, and one look at the trip.
    func later(minutes: Double) async {
        timers.now = timers.now.addingTimeInterval(minutes * 60)
        await model.refresh()
        await settle()
    }

    func allow(_ state: LocationPermission) {
        location.answer(state)
        model.permissionChanged(state)
    }

    /// Five minutes without a word from this phone: the pin is no longer shown, `sharing` stays.
    func goQuiet() {
        change(members: api.trip.members.map { $0.isYou ? TripMember(id: $0.id, displayName: $0.displayName, isHost: $0.isHost, isYou: true, sharing: true, position: nil) : $0 })
    }

    func change(members: [TripMember]) {
        api.trip.members = members
    }

    /// Where the server has this phone's person.
    var yours: TripPosition? { api.trip.you?.position }
}

@Suite("Trips: opening an invite")
@MainActor
struct TripInviteTests {
    @Test func asksForANameOnlyWhenTheLinkLeadsSomewhere() async {
        let rig = TripRig(), model = rig.model
        let open = rig.api.openness.wait()
        let opening = Task { await model.open(code: code) }
        await settle()
        // Neither the form nor "doesn't work" may flash up before it is known.
        #expect(model.opening)
        #expect(model.joining == nil)
        #expect(!model.dead)
        open.resolve(true)
        await opening.value
        #expect(!model.opening)
        #expect(model.joining == code)
        #expect(!model.dead)
        #expect(rig.api.tripsRead.count == 0)
        #expect(model.inviteName == "")
    }

    @Test func aDeadInviteSaysSo() async {
        let rig = TripRig()
        rig.api.openness.usual = { _ in false }
        await rig.model.open(code: code)
        #expect(rig.model.dead)
        #expect(rig.model.joining == nil)
        #expect(rig.model.error == nil)

        // Somebody whose old pass opens nothing any more is told the same, and the pass goes.
        let old = TripRig()
        old.passes.kept[code] = "pass-old"
        old.api.tripsRead.fail(gone)
        old.api.openness.usual = { _ in false }
        await old.model.open(code: code)
        #expect(old.model.dead)
        #expect(old.passes.kept.isEmpty)

        // It ended while they were typing their name.
        let slow = TripRig()
        await slow.model.open(code: code)
        slow.api.joins.fail(gone)
        await slow.model.join(code: code, displayName: "Ben")
        #expect(slow.model.dead)
        #expect(slow.model.joining == nil)
        #expect(slow.model.error == nil)
    }

    @Test func aMemberGoesStraightIn() async {
        // A guest who opens the app again must not become a second pin, which is why the pass is kept.
        let again = TripRig(trip: TripRig.guestTrip())
        again.passes.kept[code] = "pass-guest"
        await again.model.open(code: code)
        #expect(again.api.tripsRead.last?.pass == "pass-guest")
        #expect(again.model.trip?.code == code)
        #expect(again.model.joining == nil)
        #expect(again.api.openness.count == 0)

        // The host on another phone has no pass there, but is not invited to their own trip.
        let host = TripRig(signedIn: true, mine: [Fixtures.trip()]), model = host.model
        let me = host.api.accounts.wait()
        let opening = Task { await model.open(code: code) }
        await settle()
        #expect(model.joining == nil)
        #expect(model.opening)
        me.resolve(Fixtures.ana)
        await opening.value
        #expect(host.api.joins.last?.name == "Ana")
        #expect(model.trip?.youAreHost == true)
        #expect(host.api.openness.count == 0)
    }

    @Test func fillsInTheNameOfSomebodyWhoIsSignedInAndLetsThemReadFirst() async {
        let rig = TripRig(signedIn: true)
        await rig.model.open(code: code)
        #expect(rig.model.joining == code)
        #expect(rig.model.inviteName == "Ana")
        #expect(rig.api.joins.count == 0)
    }

    @Test func invitesAgainWhenThePassIsNoLongerGoodButTheTripIs() async {
        let rig = TripRig()
        rig.passes.kept[code] = "stale"
        rig.api.tripsRead.fail(notMember)
        await rig.model.open(code: code)
        #expect(rig.model.joining == code)
        #expect(rig.passes.kept.isEmpty)
        // The form is the answer to that. "Open the invite link again", above it, is not.
        #expect(rig.model.error == nil)
    }

    @Test func invitesSomebodyWhoseSignInHasRunOut() async {
        let rig = TripRig(signedIn: true), api = rig.api
        // What the client does with a token the server no longer takes.
        api.accounts.usual = { _ in
            api.isSignedIn = false
            throw APIError.says("sign_in_required", 401)
        }
        await rig.model.open(code: code)
        #expect(rig.model.joining == code)
        #expect(rig.model.error == nil)
        #expect(rig.model.inviteName == "")
    }

    @Test func noConnectionIsNeitherAnInvitationNorADeadLink() async {
        let rig = TripRig(trip: TripRig.guestTrip()), model = rig.model
        rig.passes.kept[code] = "pass-guest"
        rig.api.tripsRead.fail(APIError.offline)
        await model.open(code: code)
        #expect(model.joining == nil)
        #expect(!model.dead)
        #expect(model.error == "You seem to be offline.")
        // It can be tried again, and the pass is kept.
        #expect(rig.passes.kept[code] == "pass-guest")
        await model.retry()
        #expect(model.trip?.code == code)
        #expect(rig.api.joins.count == 0)

        let stranger = TripRig()
        stranger.api.openness.fail(APIError.offline)
        await stranger.model.open(code: code)
        #expect(stranger.model.joining == nil)
        #expect(!stranger.model.dead)
        #expect(stranger.model.canRetry)
    }

    @Test func doesNotKeepAGuestWaitingForTheSignInButtons() async {
        let rig = TripRig(), model = rig.model
        rig.api.providersAsked.hang()
        let restoring = Task { await model.restore() }
        await settle()
        await model.open(code: code)
        #expect(model.joining == code)
        restoring.cancel()
    }

    @Test func looksTheAccountUpOnceHoweverManyPartsAsk() async {
        let rig = TripRig(signedIn: true), model = rig.model
        let asks = [Task { await model.restore() }, Task { await model.restore() }, Task { await model.open(code: code) }]
        for ask in asks { await ask.value }
        await model.restore()
        #expect(rig.api.accounts.count == 1)
        #expect(rig.api.providersAsked.count == 1)
    }

    @Test func joiningWantsANameAndSendsItWithoutTheSpacesAroundIt() async {
        let rig = TripRig(), model = rig.model
        await model.open(code: code)
        #expect(await model.join(code: code, displayName: "  ") == false)
        #expect(model.error == "Type a name first. A nickname is fine.")
        #expect(rig.api.joins.count == 0)
        #expect(await model.join(code: code, displayName: " Ben "))
        #expect(rig.api.joins.last?.name == "Ben")
        #expect(model.error == nil)
        #expect(model.joining == nil)
        #expect(rig.passes.kept[code] == "pass-joined")
    }

    @Test func aFullTripSaysWhatToDoAndTryingAgainWouldNotHelp() async {
        let rig = TripRig()
        rig.api.joins.fail(APIError.says("trip_full", 409))
        await rig.model.join(code: code, displayName: "Ben")
        #expect(rig.model.error == "This trip is full. Ask your friend to make room.")
        #expect(!rig.model.canRetry)
    }

    @Test func sharesNothingJustByJoining() async {
        let rig = await TripRig.guest()
        #expect(rig.model.switchState == .off)
        #expect(!rig.location.isWatched)
        #expect(rig.api.positions.count == 0)
    }
}

@Suite("Trips: opened again")
@MainActor
struct TripFoundAgainTests {
    /// The same phone, and Odyssey started again.
    private func again(_ before: TripRig, now: Date? = nil, _ prepare: (TripRig) -> Void = { _ in }) async -> TripRig {
        let rig = TripRig(trip: before.api.trip)
        rig.passes.kept = before.passes.kept
        rig.passes.last = before.passes.last
        if let now { rig.timers.now = now }
        prepare(rig)
        rig.model.begin()
        await rig.model.restore()
        await settle()
        return rig
    }

    @Test func aTripIsFoundAgainAfterAReload() async {
        for before in [await TripRig.hosting(), await TripRig.guest()] {
            let rig = await again(before), model = rig.model
            #expect(model.running == KnownTrip(code: code, name: "SoHo, Dec 23"))
            #expect(model.trips.map(\.code) == [code])
            #expect(model.hosted?.code == (before.api.trip.youAreHost ? code : nil))
            // Nobody asked for it: no screen, no word, no way to pay for, and above all no position.
            #expect(!model.viewing)
            #expect(rig.around.texts.isEmpty && model.error == nil)
            #expect(!rig.location.isWatched)
            #expect(rig.api.routes.count == 0)
            await model.open(code: code)
            #expect(model.trip?.code == code && model.joining == nil)
        }
        // Without a signal its name is known all the same, and the next look finds it.
        let quiet = await again(await TripRig.hosting()) { $0.api.tripsRead.fail(APIError.offline) }
        #expect(quiet.model.running?.code == code)
        #expect(quiet.model.trip == nil && quiet.model.error == nil)
        await quiet.model.backOnScreen()
        #expect(quiet.model.trip?.code == code)
        // Left, or over meanwhile: there is nothing to find.
        let left = await TripRig.hosting()
        await left.model.leave()
        #expect(await again(left).model.running == nil)
        for answer in [ended, gone] {
            let over = await again(await TripRig.hosting()) { $0.api.tripsRead.fail(answer) }
            #expect(over.model.running == nil && over.passes.last == nil && over.passes.kept.isEmpty)
            #expect(over.around.texts.isEmpty)
        }
    }

    @Test func aTripWhoseDayHasPassedIsNotRunning() async {
        let rig = await TripRig.guest(), model = rig.model
        #expect(model.running?.code == code)
        await rig.later(minutes: 11 * 60) // half past midnight at the place
        #expect(model.running == nil)
        // Nor is it one after a start without a signal, though the Menu still leads to it.
        let offline = await again(rig, now: rig.timers.now) { $0.api.tripsRead.fail(APIError.offline) }
        #expect(offline.model.running == nil)
        #expect(offline.model.opened?.code == code)
        // It is still in the list of trips, for somebody who wants to look.
        #expect(model.trips.map(\.code) == [code])
        // Another day for the group brings it back.
        rig.api.setPlan(TripPlan(date: "2026-12-24", mode: day.mode, timeZone: day.timeZone, stops: day.stops))
        await model.refresh()
        #expect(model.running?.code == code)

        // A trip without a day has none that could pass.
        let open = await TripRig.hosting()
        await open.later(minutes: 48 * 60)
        #expect(open.model.running?.code == code)
    }

    @Test func aTripThatIsOverIsNotAskedForEveryFiveSeconds() async {
        // Opened again days later: one look, and that was all.
        let rig = await again(await TripRig.guest(), now: Fixtures.moment("2026-12-27T17:40:00Z")), model = rig.model
        #expect(model.trip != nil && model.running == nil)
        #expect(rig.api.tripsRead.count == 1)
        await rig.timers.advance(.seconds(60))
        #expect(rig.api.tripsRead.count == 1)
        // Its own screen is a reason to ask, for as long as somebody looks at it.
        await model.open(code: code)
        #expect(rig.api.tripsRead.count == 2)
        await rig.timers.advance(.seconds(10))
        #expect(rig.api.tripsRead.count == 4)
        model.leaveView()
        await rig.timers.advance(.seconds(60))
        #expect(rig.api.tripsRead.count == 4)
        #expect(rig.timers.running == 0)
        // Each time Odyssey comes back there is one look, and the host may have made another day.
        model.offScreen()
        rig.api.setPlan(TripPlan(date: "2026-12-27", mode: day.mode, timeZone: day.timeZone, stops: day.stops))
        await model.backOnScreen()
        #expect(model.running?.code == code)
        await rig.timers.advance(.seconds(10))
        #expect(rig.api.tripsRead.count == 7)
    }

    @Test func aTripWhoseDayPassesMeanwhileIsLeftAloneFromThenOn() async {
        let rig = await again(await TripRig.guest()), model = rig.model
        await rig.tick()
        #expect(rig.api.tripsRead.count == 2)
        rig.timers.now = Fixtures.moment("2026-12-24T05:00:00Z")
        await rig.timers.advance(.seconds(60))
        #expect(model.running == nil)
        #expect(rig.api.tripsRead.count <= 3)
        #expect(rig.timers.running == 0)
    }

    /// "Tried again until it has" is a promise, whatever day it is.
    @Test func aPositionStillOnTheMapOfATripThatIsOverIsTakenOffAllTheSame() async {
        let before = await TripRig.guest()
        before.api.put(fix)
        let rig = await again(before, now: Fixtures.moment("2026-12-27T17:40:00Z")), model = rig.model
        await model.open(code: code)
        rig.api.stops.fail(APIError.offline)
        await model.stopSharing()
        #expect(model.stuck)
        model.leaveView()
        await rig.tick()
        #expect(!model.stuck)
        #expect(rig.yours == nil)
        await rig.timers.advance(.seconds(60))
        #expect(rig.timers.running == 0)
    }

    @Test func theLinkOfATripAsksForItsOwnOneOnly() async {
        let rig = TripRig(), model = rig.model
        rig.passes.kept = ["AAAA2222": "pass-1", code: "pass-2"]
        rig.passes.last = KnownTrip(code: "AAAA2222", name: "Porto")
        model.begin()
        async let opened: Void = model.open(code: code)
        async let restored: Void = model.restore()
        _ = await (opened, restored)
        await settle()
        #expect(model.trip?.code == code)
        #expect(rig.passes.last?.code == code)
    }

    /// The middle part of a pass says until when it is good.
    @Test func passesOfTripsThatAreOverGo() {
        func pass(_ end: String) -> String {
            let claims = Data("{\"exp\":\(Int(Fixtures.moment(end).timeIntervalSince1970))}".utf8).base64EncodedString()
            return "head.\(claims.replacingOccurrences(of: "=", with: "")).tail"
        }
        let rig = TripRig()
        let good = pass("2026-12-23T18:30:01Z")
        rig.passes.kept = ["AAAA2222": pass("2026-12-23T18:29:59Z"), code: good, "BBBB3333": "says nothing"]
        rig.passes.last = KnownTrip(code: "AAAA2222", name: "Porto")
        rig.model.begin()
        #expect(rig.passes.kept == [code: good, "BBBB3333": "says nothing"])
        #expect(rig.passes.last == nil)
        #expect(rig.model.running == nil)
    }
}

@Suite("Trips: two of them, one after the other")
@MainActor
struct TwoTripsTests {
    private let porto = Fixtures.trip("AAAA2222", name: "Porto")

    @Test func onlyTheTripOpenedLastCounts() async {
        let rig = TripRig(), model = rig.model
        rig.passes.kept = [code: "pass-1", porto.code: "pass-2"]
        let slow = rig.api.tripsRead.wait()
        let first = Task { await model.open(code: code) }
        await settle()
        rig.api.tripsRead.usual = { [porto] _ in porto }
        await model.open(code: porto.code)
        slow.resolve(Fixtures.trip())
        await first.value
        await settle()
        #expect(model.trip?.code == porto.code)
        #expect(!model.opening && !model.busy)
        #expect(rig.passes.last?.code == porto.code)
    }

    @Test func norDoesWhatWentWrongWithTheFirst() async {
        for answer in [ended, gone, APIError.offline] {
            let rig = TripRig(), model = rig.model
            rig.passes.kept = [code: "pass-1", porto.code: "pass-2"]
            let slow = rig.api.tripsRead.wait()
            let first = Task { await model.open(code: code) }
            await settle()
            rig.api.tripsRead.usual = { [porto] _ in porto }
            await model.open(code: porto.code)
            slow.reject(answer)
            await first.value
            await settle()
            #expect(model.trip?.code == porto.code)
            #expect(!model.dead && model.joining == nil && model.error == nil && rig.around.texts.isEmpty)
            #expect((rig.passes.kept[code] != nil) == (answer == APIError.offline))
        }
    }

    @Test func joinedAllTheSameAfterTheyHadGoneOnToAnotherThePassIsKept() async {
        let rig = TripRig(), model = rig.model
        rig.passes.kept[porto.code] = "pass-2"
        let slow = rig.api.joins.wait()
        let first = Task { await model.join(code: code, displayName: "Ben") }
        await settle()
        rig.api.tripsRead.usual = { [porto] _ in porto }
        await model.open(code: porto.code)
        slow.resolve(TripResponse(trip: Fixtures.trip(), tripToken: "pass-guest"))
        _ = await first.value
        #expect(model.trip?.code == porto.code)
        #expect(rig.passes.kept[code] == "pass-guest")
    }

    // MARK: On the map of the first

    /// A phone in both, on the screen of the first.
    private func inBoth() async -> TripRig {
        let rig = TripRig()
        rig.passes.kept = [code: "pass-1", porto.code: "pass-2"]
        rig.api.second = porto
        await rig.model.open(code: code)
        return rig
    }

    private func share(_ rig: TripRig) async {
        rig.model.startSharing()
        await rig.move()
        #expect(rig.model.switchState == .on)
    }

    private func isOnTheMapOfPorto(_ rig: TripRig) -> Bool { rig.api.second?.you?.position != nil }

    @Test(arguments: ["sharing", "a position under way", "an older position", "not known since Odyssey was closed"])
    func anotherTripTakesMeOffTheFirstMap(_ how: String) async {
        let rig: TripRig
        if how == "not known since Odyssey was closed" {
            rig = TripRig()
            rig.passes.kept = [code: "pass-1", porto.code: "pass-2"]
            rig.passes.last = KnownTrip(code: code, name: "SoHo, Dec 23")
            rig.api.second = porto
            rig.model.begin()
        } else {
            rig = await inBoth()
        }
        let model = rig.model
        switch how {
        case "sharing": await share(rig)
        case "a position under way":
            let slow = rig.api.positions.wait()
            model.startSharing()
            await rig.move()
            await model.open(code: porto.code)
            await settle()
            // It would arrive after the erasing.
            #expect(rig.api.stops.count == 0)
            rig.api.put(fix)
            slow.resolve(rig.api.trip)
            await settle()
        default:
            rig.api.put(fix)
            if model.trip != nil { await model.refresh() }
        }
        await model.open(code: porto.code)
        await settle()
        #expect(rig.api.stops.asked.map(\.code) == [code] && rig.api.stops.last?.pass == "pass-1")
        #expect(rig.yours == nil)
        #expect(model.trip?.code == porto.code && model.switchState == .off && !rig.location.isWatched)
        // Once is enough.
        await rig.timers.advance(.seconds(20))
        #expect(rig.api.stops.count == 1)
    }

    @Test func joiningAndStartingOneDoItTooAndWhoeverWasNotSeenIsNotTakenOff() async {
        for start in [true, false] {
            let rig = await inBoth(), model = rig.model
            await share(rig)
            rig.api.created.next(TripResponse(trip: porto, tripToken: "pass-host"))
            rig.api.joins.next(TripResponse(trip: porto, tripToken: "pass-guest"))
            if start { await model.create(name: "Porto") } else { await model.join(code: porto.code, displayName: "Ana") }
            await settle()
            #expect(model.trip?.code == porto.code)
            #expect(rig.yours == nil && rig.api.stops.last?.pass == "pass-1")
        }
        let quiet = await inBoth()
        await quiet.model.open(code: porto.code)
        await quiet.timers.advance(.seconds(20))
        #expect(quiet.api.stops.count == 0)
    }

    @Test func aFailedSwitchOffIsTriedAgainFromAnotherTrip() async {
        let rig = await inBoth(), model = rig.model
        await share(rig)
        for _ in 0..<3 { rig.api.stops.fail(APIError.offline) }
        await model.stopSharing()
        #expect(model.switchState == .stuck)
        await model.open(code: porto.code)
        await settle()
        // This switch is about these people.
        #expect(model.switchState == .off)
        #expect(rig.yours != nil && rig.api.stops.count == 2)
        // Back in it, it says so again.
        await model.open(code: code)
        #expect(model.switchState == .stuck)
        await model.open(code: porto.code)
        await settle()
        #expect(rig.api.stops.count == 3)
        // Not while nobody looks, and at once when they are back.
        model.offScreen()
        await rig.timers.advance(.seconds(20))
        #expect(rig.api.stops.count == 3 && rig.yours != nil)
        await model.backOnScreen()
        await settle()
        #expect(rig.yours == nil && rig.api.stops.count == 4)
        #expect(rig.api.stops.asked.allSatisfy { $0.pass == "pass-1" })
        await rig.timers.advance(.seconds(20))
        #expect(rig.api.stops.count == 4)
        #expect(rig.passes.kept[code] == "pass-1" && model.trip?.code == porto.code && model.error == nil)
    }

    /// The switch of the second works while the first is still being switched off.
    @Test func switchingOffBelongsToATripNotToTheApp() async {
        let rig = await inBoth(), model = rig.model
        await share(rig)
        let slow = rig.api.stops.wait()
        let off = Task { await model.stopSharing() }
        await settle()
        await model.open(code: porto.code)
        await share(rig)
        await model.stopSharing()
        #expect(!isOnTheMapOfPorto(rig) && model.switchState == .off)
        #expect(rig.api.stops.last?.pass == "pass-2")
        await share(rig)
        rig.api.put(nil)
        slow.resolve(rig.api.trip)
        await off.value
        // The answer about the first is none about this one.
        #expect(model.trip?.code == porto.code && model.switchState == .on && isOnTheMapOfPorto(rig))
    }

    /// The first was deleted meanwhile: nothing is left to take off, and that is as good as done.
    @Test func aFirstTripThatIsGoneIsForgotten() async {
        for answer in [ended, gone, notMember] {
            let rig = await inBoth(), model = rig.model
            await share(rig)
            rig.api.stops.fail(answer)
            await model.open(code: porto.code)
            await rig.timers.advance(.seconds(20))
            #expect(rig.api.stops.count == 1)
            #expect(rig.passes.kept == [porto.code: "pass-2"])
            #expect(model.trip?.code == porto.code && rig.around.texts == ["You're off the map of SoHo, Dec 23."] && !model.dead)
        }
    }

    @Test func goingToAnotherTripIsSaid() async {
        let said = ["You're off the map of SoHo, Dec 23."]
        let rig = await inBoth(), model = rig.model
        await share(rig)
        await model.open(code: porto.code)
        await rig.timers.advance(.seconds(20))
        #expect(rig.around.texts == said)

        // Once it is true, and not before.
        let slow = await inBoth()
        await share(slow)
        for _ in 0..<2 { slow.api.stops.fail(APIError.offline) }
        await slow.model.open(code: porto.code)
        await settle()
        #expect(slow.yours != nil && slow.around.texts.isEmpty)
        await slow.tick()
        #expect(slow.around.texts.isEmpty)
        await slow.tick()
        #expect(slow.yours == nil && slow.around.texts == said)
        await slow.timers.advance(.seconds(20))
        #expect(slow.around.texts == said)

        // Back in the first before it was: its switch says how things are.
        let back = await inBoth()
        await share(back)
        back.api.stops.fail(APIError.offline)
        await back.model.open(code: porto.code)
        await back.model.open(code: code)
        await back.timers.advance(.seconds(20))
        #expect(back.yours == nil && back.around.texts.isEmpty)

        // Nobody saw them, though they had turned it on.
        for on in [true, false] {
            let quiet = await inBoth()
            if on { quiet.model.startSharing() }
            await quiet.model.open(code: porto.code)
            await quiet.timers.advance(.seconds(20))
            #expect(quiet.around.texts.isEmpty && quiet.api.stops.count == (on ? 1 : 0))
        }

        // Whoever has signed out is told nothing, and nor is whoever is next.
        let out = await inBoth()
        await share(out)
        for _ in 0..<2 { out.api.stops.fail(APIError.offline) }
        await out.model.open(code: porto.code)
        await settle()
        await out.model.signOut()
        await out.timers.advance(.seconds(20))
        #expect(out.yours == nil && out.around.texts.isEmpty)
    }

    /// The invite, or why it could not be opened: never the trip they are in, in its place.
    @Test func anInviteShowsAlsoInAnotherTrip() async {
        let rig = await inBoth(), model = rig.model
        rig.passes.kept[porto.code] = nil
        await settle()
        let ways = rig.api.routes.count
        let slow = rig.api.openness.wait()
        let opening = Task { await model.open(code: porto.code) }
        await settle()
        #expect(model.screen == .opening)
        slow.reject(APIError.offline)
        await opening.value
        #expect(model.trip?.code == code)
        #expect(model.screen == .failed && model.error == "You seem to be offline.")
        await model.retry()
        #expect(model.screen == .invite(porto.code))
        await rig.timers.advance(.seconds(20))
        #expect(model.screen == .invite(porto.code) && model.trip?.code == code)
        rig.around.here = here.offset(north: 900)
        model.keepRoute()
        await settle()
        #expect(rig.api.routes.count == ways)

        // Back: they are in the first as before.
        model.leaveView()
        #expect(model.strip == "You're in a group trip: SoHo, Dec 23")
        await model.open(code: code)
        #expect(model.screen == .trip)
        // Or in the second.
        await model.open(code: porto.code)
        rig.api.joins.next(TripResponse(trip: porto, tripToken: "pass-guest"))
        await model.join(code: porto.code, displayName: "Ana")
        #expect(model.screen == .trip && model.trip?.code == porto.code)

        // A dead one says so.
        await model.open(code: code)
        rig.passes.kept[porto.code] = nil
        rig.api.openness.usual = { _ in false }
        await model.open(code: porto.code)
        #expect(model.screen == .dead && model.trip?.code == code)
    }

    /// "Try again" on the screen of the second would leave it, end it, or take its day off.
    @Test(arguments: ["leave", "end", "the day off", "the last day", "a day"])
    func nothingAskedForInTheFirstIsTriedAgainInTheSecond(_ what: String) async {
        // It fails or works once the second is open, or fails while that one is being opened.
        for (works, during) in [(false, false), (true, false), (false, true)] {
            let rig = await inBoth(), model = rig.model, api = rig.api
            func finish<Value>(_ later: Later<Value>, _ value: Value) {
                if works { later.resolve(value) } else { later.reject(APIError.offline) }
            }
            let answer: () -> Void, asking: Task<Void, Never>
            switch what {
            case "leave", "end":
                let later = what == "end" ? api.ends.wait() : api.leaves.wait()
                answer = { finish(later, true) }
                asking = Task { if what == "end" { await model.end() } else { await model.leave() } }
            default:
                let later = what == "the day off" ? api.unshared.wait() : what == "a day" ? api.shared.wait() : api.lastDays.wait()
                answer = { finish(later, api.trip) }
                asking = Task {
                    switch what {
                    case "the day off": await model.unsharePlan()
                    case "a day": await model.sharePlan(title: "SoHo", plan: day)
                    default: await model.changeLastDay(to: "2026-12-28")
                    }
                }
            }
            await settle()
            let second = during ? api.tripsRead.wait() : nil
            let opening = Task { await model.open(code: porto.code) }
            await settle()
            answer()
            await asking.value
            second?.resolve(porto)
            await opening.value
            await settle()
            #expect(model.trip?.code == porto.code && model.screen == .trip && model.viewing)
            #expect(model.error == nil && !model.canRetry)
            #expect(rig.passes.kept[porto.code] == "pass-2")
            #expect((rig.passes.kept[code] == nil) == (works && ["leave", "end"].contains(what)))
        }
    }

    /// It went to the trip that was open once the list of trips was there.
    @Test func theDayATripIsStartedAroundGoesToThatTrip() async {
        let rig = TripRig(signedIn: true), model = rig.model
        rig.passes.kept[porto.code] = "pass-2"
        rig.api.second = porto
        let list = rig.api.mine.wait()
        let starting = Task { await model.createAround(name: "SoHo", title: "SoHo", plan: day) }
        await settle()
        #expect(rig.api.sharedIn == [code])
        await model.open(code: porto.code)
        list.resolve([])
        _ = await starting.value
        #expect(rig.api.sharedIn == [code] && model.trip?.code == porto.code)
    }

    // MARK: The way back to both

    private func ending(_ trip: Trip, on lastDay: String) -> Trip {
        var trip = trip
        trip.lastDay = lastDay
        trip.timeZone = Fixtures.newYorkZone
        trip.endsAt = Fixtures.midnight(after: lastDay, Fixtures.newYorkZone)
        return trip
    }

    /// In SoHo until the 28th, and in Porto until `lastDay`: opened one after the other, as a guest.
    private func oneAfterTheOther(_ lastDay: String) async -> TripRig {
        let rig = TripRig(trip: ending(TripRig.guestTrip(nil), on: "2026-12-28"))
        rig.api.clock = { [timers = rig.timers] in timers.now }
        rig.api.second = ending(Fixtures.trip(porto.code, name: "Porto", host: false), on: lastDay)
        rig.passes.kept = [code: "pass-1", porto.code: "pass-2"]
        await rig.model.open(code: code)
        await rig.model.open(code: porto.code)
        rig.model.leaveView()
        return rig
    }

    private func reopened(_ before: TripRig) async -> TripRig {
        let rig = TripRig(trip: before.api.trip, now: before.timers.now)
        rig.api.clock = { [timers = rig.timers] in timers.now }
        rig.api.second = before.api.second
        rig.passes.kept = before.passes.kept
        rig.passes.known = before.passes.known
        rig.model.begin()
        await rig.model.restore()
        return rig
    }

    @Test func aTripThatIsOverDoesNotHideOneThatGoesOn() async {
        let inSoHo = "You're in a group trip: SoHo, Dec 23"
        let rig = await oneAfterTheOther("2026-12-20"), model = rig.model
        #expect(model.over && model.trip?.code == porto.code)
        #expect(model.strip == inSoHo && model.running?.code == code)
        #expect(rig.passes.known.map(\.code) == [code])
        #expect(model.alsoIn.map(\.name) == ["SoHo, Dec 23"] && model.trips.map(\.name) == ["Porto"])
        #expect(model.alsoIn.map(model.line(of:)) == ["You're in this trip."])
        // Nobody asks for the one that is over because of it.
        let looks = rig.api.tripsRead.count
        await rig.timers.advance(.seconds(20))
        #expect(rig.api.tripsRead.count == looks)
        // Closed and opened again, the one that goes on is open.
        let again = await reopened(rig)
        #expect(again.model.trip?.code == code && again.model.strip == inSoHo)

        // It goes with its own end.
        rig.timers.now = Fixtures.moment("2026-12-29T05:00:00Z")
        model.tick()
        #expect(model.strip == nil && model.alsoIn.isEmpty)
        #expect(!rig.passes.known.contains { $0.code == code })
    }

    @Test func aSecondTripThatGoesOnKeepsTheWayBackToTheFirst() async {
        let rig = await oneAfterTheOther("2026-12-26"), model = rig.model
        #expect(rig.passes.known.map(\.code) == [porto.code, code])
        #expect(rig.passes.known.map(\.until) == [Fixtures.moment("2026-12-27T05:00:00Z"), Fixtures.moment("2026-12-29T05:00:00Z")])
        #expect(model.strip == "You're in a group trip: Porto")
        #expect(model.alsoIn.map(\.code) == [code])
        // Closed and opened again: the one opened last, and nobody is taken off any map for that.
        let again = await reopened(rig)
        #expect(again.model.trip?.code == porto.code && again.model.alsoIn.map(\.code) == [code])
        await settle()
        #expect(again.api.stops.count == 0)
        // The other one opened, it is the first.
        await again.model.open(code: code)
        #expect(again.passes.known.map(\.code) == [code, porto.code] && again.model.alsoIn.map(\.code) == [porto.code])
        // Its host has it in the list of the account.
        again.api.isSignedIn = true
        again.api.mine.usual = { [porto] _ in [porto] }
        await again.model.restore()
        #expect(again.model.alsoIn.isEmpty && again.model.trips.map(\.code) == [code, porto.code])

        // The end of the one that is open brings the other to the strip; so does leaving it.
        rig.timers.now = Fixtures.moment("2026-12-27T05:00:00Z")
        await model.refresh()
        model.tick()
        #expect(model.over && model.running?.code == code)
        for gone in [false, true] {
            let left = await oneAfterTheOther("2026-12-26")
            if gone {
                left.api.tripsRead.usual = { _ in throw ended }
                await left.model.refresh()
            } else {
                await left.model.leave()
            }
            #expect(left.model.trip == nil && left.model.running?.code == code)
            #expect(left.passes.known.map(\.code) == [code])
            await left.model.signOut()
            #expect(left.passes.known.isEmpty && left.model.running == nil && left.model.alsoIn.isEmpty)
        }

        // The newest was deleted while Odyssey was closed: the other one is found.
        let closed = TripRig(trip: rig.api.trip)
        closed.passes.kept = rig.passes.kept
        closed.passes.known = [KnownTrip(code: porto.code, name: "Porto"), KnownTrip(code: code, name: "SoHo, Dec 23")]
        closed.api.tripsRead.fail(ended)
        closed.model.begin()
        await closed.model.restore()
        #expect(closed.model.trip?.code == code && closed.passes.known.map(\.code) == [code])
        #expect(closed.around.texts.isEmpty)

        // Neither could be asked for since Odyssey was closed: on to a third, they are taken off both.
        let third = TripRig()
        third.passes.kept = [code: "pass-1", porto.code: "pass-2", "BBBB3333": "pass-3"]
        third.passes.known = closed.passes.known + [KnownTrip(code: porto.code, name: "Porto")]
        third.model.begin()
        third.api.tripsRead.next(Fixtures.trip("BBBB3333", name: "Rome"))
        await third.model.open(code: "BBBB3333")
        await settle()
        #expect(Set(third.api.stops.asked.map(\.pass)) == ["pass-1", "pass-2"])
        #expect(third.passes.known.map(\.code) == ["BBBB3333", code, porto.code])
    }

    @Test func signingOutStopsEveryTrip() async {
        let rig = await inBoth(), model = rig.model
        await share(rig)
        rig.api.stops.fail(APIError.offline)
        await model.open(code: porto.code)
        await share(rig)
        await model.signOut()
        #expect(rig.yours == nil && !isOnTheMapOfPorto(rig))
        #expect(Set(rig.api.stops.asked.map(\.pass)) == ["pass-1", "pass-2"])
        #expect(rig.passes.kept.isEmpty && rig.timers.running == 0)

        // Whatever the switch says: the answer to a position was lost, and so was the switch-off. It is
        // tried until it worked, and brings nothing of the trip back.
        let lost = await inBoth()
        lost.api.positions.usual = { [api = lost.api] sent in
            api.put(sent.at)
            throw APIError.tooSlow
        }
        lost.model.startSharing()
        await lost.move()
        lost.api.stops.fail(APIError.offline)
        await lost.model.stopSharing()
        lost.api.stops.fail(APIError.offline)
        lost.api.stops.fail(APIError.offline)
        await lost.model.signOut()
        #expect(lost.yours != nil)
        await lost.tick()
        #expect(lost.yours == nil)
        await lost.tick()
        #expect(lost.timers.running == 0)
        #expect(lost.model.trip == nil && lost.passes.kept.isEmpty && lost.around.told.isEmpty && lost.model.error == nil)

        // This phone took them off at the end, and the host had made the trip longer.
        let longer = await inBoth()
        await share(longer)
        longer.api.tripsRead.usual = { _ in throw APIError.offline }
        longer.api.positions.usual = { _ in throw APIError.says("trip_over", 409) }
        await longer.move()
        await longer.tick()
        #expect(longer.model.over && longer.yours != nil)
        await longer.model.signOut()
        #expect(longer.yours == nil)
    }
}

@Suite("Trips: the switch \"Show me on the map\"")
@MainActor
struct TripSwitchTests {
    @Test func theSwitchFollowsTheServer() async {
        let rig = await TripRig.hosting(), model = rig.model
        #expect(model.switchState == .off)

        // Asked for, and nobody sees them yet.
        model.startSharing()
        #expect(model.switchState == .waiting)
        let sent = rig.api.positions.wait()
        await rig.move()
        #expect(model.switchState == .waiting)

        // On, from the moment the server's own answer has them on the map.
        rig.api.put(fix)
        sent.resolve(rig.api.trip)
        await settle()
        #expect(model.switchState == .on)

        // No signal: the last position stays with the others for five minutes, then it is gone.
        rig.location.fail(.unavailable)
        await rig.tick()
        #expect(model.switchState == .on)
        rig.goQuiet()
        await rig.tick()
        #expect(model.switchState == .paused)
        await rig.move()
        await rig.tick()
        #expect(model.switchState == .on)

        // Off, but it did not reach the server: the others still see them, and it says so.
        rig.api.stops.fail(APIError.offline)
        await model.stopSharing()
        #expect(model.switchState == .stuck)
        #expect(!rig.location.isWatched)
        // It tries again by itself.
        await rig.tick()
        #expect(model.switchState == .off)
        #expect(rig.yours == nil)

        // The phone does not let it.
        model.startSharing()
        rig.location.fail(.denied)
        await settle()
        #expect(model.switchState == .blocked)
        #expect(model.error == nil) // the switch itself says so
        // Allowed in Settings: it can be switched on again.
        rig.allow(.granted)
        #expect(model.switchState == .off)
    }

    @Test func twoQuickTapsDoItOnce() async {
        let rig = await TripRig.hosting(permission: .prompt), model = rig.model
        model.startSharing()
        model.startSharing()
        #expect(rig.timers.running == 2) // the refresh and the position
        await rig.move()
        #expect(rig.api.positions.count == 1)
        let slow = rig.api.stops.wait()
        let off = [Task { await model.stopSharing() }, Task { await model.stopSharing() }]
        await settle()
        rig.api.put(nil)
        slow.resolve(rig.api.trip)
        for tap in off { await tap.value }
        #expect(rig.api.stops.count == 1)
    }

    /// The answer to the switch-off is about the press before.
    @Test(arguments: ["finding", "paused"])
    func offAndOnAgainStaysOn(_ from: String) async {
        let rig = from == "paused" ? await TripRig.onTheMap() : await TripRig.hosting(), model = rig.model
        let slow: Later<Trip>
        if from == "paused" {
            rig.goQuiet()
            await model.refresh()
            slow = rig.api.positions.wait()
        } else {
            slow = rig.api.positions.wait()
            model.startSharing()
        }
        await rig.move()
        #expect(model.switchState == (from == "paused" ? .paused : .waiting))
        let answer = rig.api.stops.wait()
        let off = Task { await model.stopSharing() }
        await settle()
        model.startSharing()
        // First the answer to the position, which has them on the map, then the one to the switch-off.
        rig.api.put(fix)
        slow.resolve(rig.api.trip)
        await settle()
        #expect(model.wanted && rig.api.stops.count == 1)
        rig.api.put(nil)
        answer.resolve(rig.api.trip)
        await off.value
        #expect(model.wanted && model.switchState == .waiting)
        await model.refresh()
        #expect(model.wanted && model.switchState == .waiting)
        await rig.move()
        await rig.timers.advance(.seconds(60))
        #expect(model.switchState == .on && rig.yours != nil && rig.api.stops.count == 1)
        // Off is off all the same.
        await model.stopSharing()
        await rig.timers.advance(.seconds(20))
        #expect(model.switchState == .off && rig.yours == nil)
    }

    @Test func lostByTheOthersWhileItIsOnTheNextPositionGoesOutAtOnce() async {
        let rig = await TripRig.onTheMap(), model = rig.model
        rig.goQuiet()
        await model.refresh()
        #expect(model.switchState == .paused)
        await rig.move()
        #expect(rig.api.positions.count == 2)
        #expect(model.switchState == .on)
    }

    @Test func stillOnTheMapIsOverOnceThePositionHasGoneInAnotherWay() async {
        let rig = await TripRig.onTheMap(), model = rig.model
        rig.api.stops.fail(APIError.offline)
        await model.stopSharing()
        #expect(model.switchState == .stuck)
        rig.goQuiet()
        await model.sharePlan(title: "SoHo, Dec 23", plan: day)
        #expect(model.switchState == .off)
    }

    @Test func withoutAPositionInTimeWhatTheOthersStillSeeGoesToo() async throws {
        // Opened again: an older position is still on everyone's map, and "nobody sees you" is what
        // it says.
        let rig = TripRig(), model = rig.model
        rig.api.put(fix)
        rig.passes.kept[code] = "pass-host"
        await model.open(code: code)
        model.startSharing()
        await rig.timers.advance(TripModel.firstFixDeadline)
        #expect(try #require(model.error).contains("so nobody sees you"))
        #expect(rig.yours == nil)
        #expect(model.switchState == .off)
    }

    @Test func countsTheTwentySecondsOnce() async {
        let rig = await TripRig.hosting()
        rig.model.startSharing()
        let running = rig.timers.running
        rig.allow(.granted)
        #expect(rig.timers.running == running)
        #expect(running == 3) // the refresh, the position, and the twenty seconds
    }

    @Test func pausedTooWhenTheConnectionHasBeenGoneForFiveMinutes() async {
        let rig = await TripRig.onTheMap()
        rig.api.tripsRead.usual = { _ in throw APIError.offline }
        rig.api.positions.usual = { _ in throw APIError.offline }
        await rig.later(minutes: 4.99)
        #expect(rig.model.switchState == .on)
        await rig.later(minutes: 0.02)
        #expect(rig.model.switchState == .paused)
    }

    @Test func sendsTheFirstPositionAtOnceThenTheLatestEveryFiveSeconds() async {
        let rig = await TripRig.hosting()
        rig.model.startSharing()
        await rig.tick()
        #expect(rig.api.positions.count == 0)
        await rig.move()
        #expect(rig.api.positions.count == 1)
        await rig.move(to: Coordinate(lat: 40.725, lng: -74.002), accuracy: 9)
        await rig.move(to: Coordinate(lat: 40.726, lng: -74.003), accuracy: 8)
        #expect(rig.api.positions.count == 1)
        await rig.tick()
        #expect(rig.api.positions.count == 2)
        #expect(rig.api.positions.last == PositionSent(code: code, pass: "pass-host", at: Coordinate(lat: 40.726, lng: -74.003), accuracy: 8))
    }

    @Test func offErasesThePositionOnTheServerNotJustTheNextOnes() async {
        let rig = await TripRig.onTheMap()
        await rig.model.stopSharing()
        #expect(rig.api.stops.last?.pass == "pass-host")
        #expect(!rig.location.isWatched)
        #expect(rig.model.switchState == .off)
        #expect(rig.model.pins.isEmpty)
    }

    @Test func aPositionOnItsWayIsErasedToo() async {
        let rig = await TripRig.onTheMap(), model = rig.model
        let slow = rig.api.positions.wait()
        await rig.move()
        await rig.tick()
        let stopping = Task { await model.stopSharing() }
        await settle()
        #expect(rig.api.stops.count == 0) // it would be overtaken by the position
        rig.api.put(fix)
        slow.resolve(rig.api.trip)
        await stopping.value
        #expect(rig.yours == nil)
        #expect(model.switchState == .off)
    }

    @Test func aRefreshAskedBeforeSwitchingOffCannotPutAnybodyBack() async {
        let rig = await TripRig.onTheMap(), model = rig.model
        let slow = rig.api.tripsRead.wait()
        let before = rig.api.trip
        let refreshing = Task { await model.refresh() }
        await settle()
        await model.stopSharing()
        slow.resolve(before)
        await refreshing.value
        #expect(model.switchState == .off)
    }

    // The 20 seconds used to run while the person was still reading the question. A later "Allow" was
    // then ignored, and the app said that it could not find them.
    @Test func waitsAsLongAsTheQuestionIsOnScreenAndTwentySecondsAfterItIsAllowed() async {
        let rig = await TripRig.hosting(permission: .prompt), model = rig.model
        model.startSharing()
        await rig.timers.advance(.seconds(60))
        #expect(model.switchState == .waiting)
        #expect(model.error == nil)
        rig.allow(.granted)
        await rig.timers.advance(TripModel.firstFixDeadline - .milliseconds(1))
        #expect(model.switchState == .waiting)
        await rig.timers.advance(.milliseconds(1))
        #expect(model.switchState == .off)
        #expect(model.error == "I couldn't find where you are, so nobody sees you. Check that location is switched on for this phone, then try again.")
        #expect(!rig.location.isWatched)
        await model.retry()
        #expect(model.switchState == .waiting)
    }

    @Test func noSignalBeforeTheFirstPositionKeepsWaiting() async {
        let rig = await TripRig.hosting(permission: .prompt), model = rig.model
        model.startSharing()
        rig.location.fail(.unavailable)
        #expect(model.switchState == .waiting)
        #expect(rig.location.isWatched)
        await rig.move()
        #expect(model.switchState == .on)
        // Later on nothing is running out any more.
        await rig.timers.advance(.seconds(60))
        #expect(model.switchState == .on)
        #expect(model.error == nil)
    }

    @Test func blockedTheSwitchWorksTheSecondTimeAsWell() async {
        let rig = await TripRig.hosting(permission: .prompt), model = rig.model
        model.startSharing()
        rig.location.fail(.denied)
        await settle()
        #expect(model.switchState == .blocked)
        #expect(rig.timers.running == 1) // the refresh only
        model.startSharing()
        #expect(model.switchState == .waiting)
        await rig.move()
        #expect(model.switchState == .on)
    }

    @Test func doesNotBlameThePhoneWhenItIsTheConnectionThatIsSlow() async {
        let rig = await TripRig.hosting(), model = rig.model
        rig.api.positions.usual = { _ in throw APIError.offline }
        model.startSharing()
        await rig.move()
        await rig.timers.advance(TripModel.firstFixDeadline)
        #expect(model.error == "You seem to be offline.")
        #expect(model.switchState == .waiting)
    }

    @Test func stopsOffScreenAndGoesOnWhenItIsBackBecauseItWasTurnedOnHere() async {
        let rig = await TripRig.onTheMap(), model = rig.model
        model.stopWatching()
        #expect(!rig.location.isWatched)
        #expect(rig.api.stops.count == 0)
        model.resumeSharing()
        #expect(rig.location.isWatched)
        await rig.move(to: Coordinate(lat: 40.73, lng: -74.01), accuracy: 5)
        #expect(rig.api.positions.last?.at == Coordinate(lat: 40.73, lng: -74.01))
        #expect(model.switchState == .on)

        await model.stopSharing()
        model.stopWatching()
        model.resumeSharing()
        #expect(!rig.location.isWatched)
    }

    @Test func backWithoutAPositionInTimeItGoesOnLooking() async {
        let rig = await TripRig.onTheMap(), model = rig.model
        model.stopWatching()
        model.resumeSharing()
        await rig.timers.advance(TripModel.firstFixDeadline)
        #expect(rig.location.isWatched)
        // It says paused once the others have lost them.
        rig.goQuiet()
        await rig.tick()
        #expect(model.switchState == .paused)
    }

    /// After closing Odyssey the server still has it for five minutes, and nobody sends a new one.
    @Test func anOldPositionIsNotOn() async {
        let rig = TripRig(), model = rig.model
        rig.api.put(fix) // 12:40 PM
        rig.passes.kept[code] = "pass-host"
        await model.open(code: code)
        #expect(model.switchState == .old)
        #expect(model.seenUntil == "12:45\(nb)PM")
        // Turned on, it is a new position again.
        rig.api.positions.usual = { [api = rig.api] sent in
            api.change(positionAt: "2026-12-23T18:30:05Z", sent.at)
            return api.trip
        }
        model.startSharing()
        await rig.move()
        #expect(model.switchState == .on)
        #expect(rig.api.positions.count == 1)
        await model.stopSharing()
        #expect(model.switchState == .off)
    }

    @Test func openedAgainNothingStartsByItselfAndWhatTheOthersStillSeeCanBeErased() async {
        let rig = TripRig(), model = rig.model
        rig.api.put(fix)
        rig.passes.kept[code] = "pass-host"
        await model.open(code: code)
        model.stopWatching()
        model.resumeSharing()
        await rig.tick()
        #expect(!rig.location.isWatched)
        #expect(rig.api.positions.count == 0)

        await model.stopSharing()
        #expect(rig.yours == nil)
        #expect(model.switchState == .off)
    }

    @Test func openedAgainWithAPositionTooOldToBeShownItIsOffNotPaused() async {
        let rig = TripRig()
        rig.api.put(fix)
        rig.passes.kept[code] = "pass-host"
        await rig.model.open(code: code)
        rig.goQuiet()
        await rig.tick()
        #expect(rig.model.switchState == .off)
    }

    @Test func doesNotCarryOverToAnotherTrip() async {
        let rig = await TripRig.onTheMap(), model = rig.model
        rig.api.trip = Fixtures.trip("AAAA2222", name: "Porto")
        rig.passes.kept["AAAA2222"] = "pass-9"
        let sent = rig.api.positions.count
        await model.open(code: "AAAA2222")
        model.resumeSharing()
        await rig.tick()
        #expect(model.trip?.name == "Porto")
        #expect(model.switchState == .off)
        #expect(!rig.location.isWatched)
        #expect(rig.api.positions.count == sent)
    }

    // The position was already on its way when the phone said no.
    @Test func staysBlockedWhenAPositionLandsJustAfter() async {
        let rig = await TripRig.onTheMap(), model = rig.model
        let slow = rig.api.positions.wait()
        await rig.move()
        await rig.tick()
        rig.location.fail(.denied)
        await settle()
        slow.resolve(rig.api.trip)
        await settle()
        #expect(model.switchState == .blocked)
        #expect(rig.yours == nil)
    }
}

@Suite("Trips: the day of the group")
@MainActor
struct TripDayTests {
    private let straight = [here, Coordinate(lat: 40.72483, lng: -74.011453)]

    @Test func theNextStopIsTheOneTheClockAtThePlaceSaysWithTheWayThere() async throws {
        let rig = await TripRig.guest(), model = rig.model
        #expect(rig.api.routes.asked == [RouteAsked(origin: here, mode: .walk, localTime: "\(Fixtures.date)T13:30", stopIndex: 1)])
        let card = try #require(model.card)
        #expect(card.number == 2)
        #expect(card.isNext)
        #expect(card.stop.name == "Museum of Design")
        #expect(card.time == "The group is there 1:42 – 3:12\(nb)PM.")
        #expect(card.way == "12 min walk for you.")
        let url = try #require(card.directions)
        let destination = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems?.first { $0.name == "destination" }
        #expect(destination?.value == "40.72483,-74.011453")
        #expect(model.stopRows.map(\.time) == ["11:50\(nb)AM", "1:42\(nb)PM", "3:29\(nb)PM"])
        #expect(model.stopRows.map(\.state) == [.done, .next, .later])
        #expect(model.stopRows.map(\.shown) == [false, true, false])
        // Without roads, a straight line from them to the stop.
        #expect(model.routePath == straight)
    }

    @Test func goesOnToTheNextStopWhenTheGroupDoesAndIsDoneAfterTheLast() async {
        let rig = await TripRig.guest(), model = rig.model
        await rig.later(minutes: 105) // 3:15 PM
        #expect(model.card?.stop.name == "Market Hall")
        #expect(rig.api.routes.last?.stopIndex == 2)
        await rig.later(minutes: 60)
        #expect(model.dayDone)
        #expect(model.card == nil)
        #expect(model.routePath == nil)
        #expect(model.stopRows.allSatisfy { $0.state == .done })
    }

    @Test func aTappedStopIsTheOneInTheCardAndTheNextOneFollowsTheClockAgain() async {
        let rig = await TripRig.guest(), model = rig.model
        await model.showStop(2)
        #expect(model.card?.number == 3)
        #expect(model.card?.isNext == false)
        #expect(model.card?.way == "12 min walk for you.")
        #expect(model.nextIndex == 1)
        await model.showStop(1)
        #expect(model.card?.number == 2)
        #expect(model.card?.isNext == true)
        await rig.later(minutes: 105)
        #expect(model.cardIndex == 2)
    }

    @Test func goByCarChangesThisPersonsWayAndNobodysPlan() async {
        let rig = await TripRig.guest()
        await rig.model.setMode(.drive)
        #expect(rig.api.routes.last?.mode == .drive)
        #expect(rig.model.card?.way == "12 min drive for you.")
        #expect(rig.api.shared.count == 0)
    }

    @Test func onlyTheLastStopTappedCounts() async {
        let rig = await TripRig.guest(), model = rig.model
        let slow = rig.api.routes.wait()
        let first = Task { await model.showStop(0) }
        await settle()
        await model.showStop(2)
        slow.resolve(FakeAPI.route(to: day.stops[0], 0, minutes: 3))
        await first.value
        #expect(model.route?.stop.index == 2)
    }

    @Test func aStopThatIsNotThereOrTheWayTheyGoAlreadyAsksNothing() async {
        let rig = await TripRig.guest()
        let asked = rig.api.routes.count
        await rig.model.showStop(9)
        await rig.model.setMode(.walk)
        #expect(rig.model.cardIndex == 1)
        #expect(rig.api.routes.count == asked)
    }

    @Test func doesNotAskWhileAnAnswerIsOnItsWay() async {
        let rig = await TripRig.guest(), model = rig.model
        let asked = rig.api.routes.count
        let slow = rig.api.routes.wait()
        let first = Task { await model.showStop(2) }
        await settle()
        model.keepRoute()
        model.keepRoute()
        await settle()
        #expect(rig.api.routes.count == asked + 1)
        // Nor does it say anything about one nobody waits for any more.
        await model.showStop(0)
        slow.reject(APIError.offline)
        await first.value
        #expect(model.error == nil)
        #expect(model.card?.way != nil)
    }

    @Test func asksForTheWayAgainAfterAHundredMetresNotAtEveryStep() async {
        let rig = await TripRig.guest()
        rig.around.here = here.offset(north: 60)
        rig.model.keepRoute()
        await settle()
        #expect(rig.api.routes.count == 1)
        rig.around.here = here.offset(north: 110)
        rig.model.keepRoute()
        await settle()
        #expect(rig.api.routes.count == 2)
    }

    @Test func asksNothingWithoutAPlanOrAPositionAndMakesUpForItOnceThereIsOne() async {
        let rig = await TripRig.guest(at: nil)
        #expect(rig.api.routes.count == 0)
        #expect(rig.model.card != nil)
        #expect(rig.model.card?.way == nil)
        rig.around.here = here
        rig.model.keepRoute()
        await settle()
        #expect(rig.model.card?.way == "12 min walk for you.")

        let none = await TripRig.guest(plan: nil)
        none.model.keepRoute()
        await settle()
        #expect(none.api.routes.count == 0)
        #expect(none.model.plan == nil)
        #expect(none.model.card == nil)
        #expect(!none.model.dayDone)
    }

    @Test func aPlanFromAnOlderAppHasNoDateItIsTodays() async {
        let rig = await TripRig.guest(plan: shared(TripPlan(stops: day.stops)))
        #expect(rig.model.card?.stop.name == "Museum of Design")
        #expect(!rig.model.dayDone)
    }

    @Test func aWayThatCouldNotBeFoundDoesNotCostTheTripAndCanBeTriedAgain() async {
        let rig = TripRig(trip: TripRig.guestTrip()), model = rig.model
        rig.api.routes.fail(APIError.broken)
        await model.open(code: code)
        await model.join(code: code, displayName: "Ben")
        await settle()
        #expect(model.card?.number == 2)
        #expect(model.card?.way == nil)
        #expect(model.canRetry)
        await model.retry()
        #expect(model.card?.way == "12 min walk for you.")
        #expect(model.error == nil)
    }

    // MARK: The day changes

    // The way to a museum was still on screen eleven seconds after the plan had been taken off.
    @Test func aRemovedPlanRemovesTheRoute() async {
        let byRefresh = await TripRig.guest()
        byRefresh.api.setPlan(nil)
        await byRefresh.tick()
        // Somebody who is sharing hears it from the answer to their own position.
        let byPosition = await TripRig.guest()
        byPosition.model.startSharing()
        byPosition.api.setPlan(nil)
        await byPosition.move()
        // The one who took it off.
        let byHand = await TripRig.guest(plan: shared(by: "Ben"))
        await byHand.model.unsharePlan()

        for rig in [byRefresh, byPosition, byHand] {
            #expect(rig.model.route == nil)
            #expect(rig.model.routePath == nil)
            #expect(rig.model.card == nil)
            #expect(!rig.model.routing)
            #expect(rig.around.texts == ["The day was taken off the trip."])
        }
    }

    @Test func aWayStillBeingWorkedOutIsDroppedWithIt() async {
        let rig = await TripRig.guest(), model = rig.model
        let slow = rig.api.routes.wait()
        let asked = Task { await model.showStop(0) }
        await settle()
        rig.api.setPlan(nil)
        await model.refresh()
        slow.resolve(FakeAPI.route(to: day.stops[0], 0, minutes: 3))
        await asked.value
        #expect(model.route == nil)
    }

    @Test func aTapThatComesJustTooLateIsNotAnError() async {
        let rig = await TripRig.guest()
        rig.api.setPlan(nil)
        rig.api.routes.fail(APIError.says("no_shared_plan", 409))
        await rig.model.showStop(0)
        await settle()
        #expect(rig.model.error == nil)
        #expect(rig.model.plan == nil)
    }

    @Test func anotherDayIsToldByNameAndTheWayToItAskedAtOnce() async {
        let rig = await TripRig.guest(), model = rig.model
        await model.showStop(2)
        rig.api.setPlan(TripPlan(date: day.date, mode: day.mode, timeZone: day.timeZone, stops: Array(day.stops.dropFirst())))
        await rig.tick()
        #expect(rig.around.texts == ["Ana changed the day."])
        // The tapped stop was one of the old day.
        #expect(model.card?.number == 1)
        #expect(model.card?.isNext == true)
        #expect(model.card?.way == "12 min walk for you.")
    }

    @Test func somebodyNewIsToldByNameYourselfIsNot() async {
        let rig = await TripRig.hosting()
        rig.change(members: rig.api.trip.members + [Fixtures.member("member-cleo", "Cleo", host: false, you: false)])
        await rig.tick()
        await rig.tick()
        #expect(rig.around.texts == ["Cleo joined the trip."])
    }

    @Test func mayBeTakenOffByTheHostAndByWhoeverAddedItAndByNobodyElse() async {
        #expect(await TripRig.guest().model.canTakeOff == false)
        #expect(await TripRig.guest(plan: shared(by: "Ben")).model.canTakeOff)
        #expect(await TripRig.hosting(plan: shared(by: "Ben")).model.canTakeOff)
        #expect(await TripRig.hosting().model.canTakeOff == false)
    }

    @Test func sendingOneTheFirstIsNoNewsALaterOneIs() async throws {
        let rig = await TripRig.hosting(), model = rig.model
        await model.sharePlan(title: "SoHo, Dec 23", plan: day)
        let sent = try #require(rig.api.shared.last)
        #expect(sent.title == "SoHo, Dec 23")
        #expect(sent.plan == day)
        #expect(model.plan == day)
        #expect(rig.around.texts.isEmpty)
        await model.sharePlan(title: "SoHo, Dec 23", plan: TripPlan(date: day.date, mode: .drive, timeZone: day.timeZone, stops: day.stops))
        #expect(rig.around.texts == ["The group sees this day now."])
    }

    // MARK: Starting one

    @Test func startedAroundADayInOneStep() async {
        let rig = TripRig(signedIn: true), model = rig.model
        #expect(await model.createAround(name: "Museums with Ben", title: "SoHo, Dec 23", plan: day))
        #expect(rig.api.created.asked == [TripAsked(name: "Museums with Ben", lastDay: Fixtures.date, timeZone: Fixtures.newYorkZone)])
        #expect(model.plan == day)
        // Its screen is up: there is nothing to look for.
        #expect(model.viewing)
    }

    @Test func withoutAConnectionNothingHappenedAndItCanBeTriedAgain() async {
        let rig = TripRig(signedIn: true), model = rig.model
        rig.api.created.fail(APIError.offline)
        #expect(await model.createAround(name: "Museums with Ben", title: "SoHo, Dec 23", plan: day) == false)
        #expect(model.trip == nil)
        #expect(!model.viewing)
        await model.retry()
        #expect(rig.api.created.asked.map(\.name) == ["Museums with Ben", "Museums with Ben"])
        #expect(model.plan == day)
    }

    // MARK: The map

    @Test func drawsOnlyThoseWithSomethingToDraw() async throws {
        let rig = TripRig(trip: Fixtures.trip(host: false, plan: shared(), members: [
            Fixtures.member(you: false, at: Coordinate(lat: 40.73, lng: -74)), Fixtures.member("member-ben", "Ben", host: false),
            TripMember(id: "member-cleo", displayName: "Cleo", isHost: false, isYou: false, sharing: true, position: nil),
        ]))
        await rig.model.open(code: code)
        await rig.model.join(code: code, displayName: "Ben")
        await settle()
        // Cleo has it on but has gone quiet: in the list, not on the map.
        #expect(rig.model.members.count == 3)
        #expect(rig.model.pins.map(\.displayName) == ["Ana"])
        let scene = try #require(rig.model.mapScene)
        #expect(scene.people.map(\.name) == ["Ana"])
        #expect(scene.pins.map(\.label) == ["1", "2", "3"])
        #expect(scene.pins.map(\.rank) == [.other, .open, .picked])
        #expect(scene.marks.map(\.at) == [here])
        #expect(scene.path == straight)
    }
}

@Suite("Trips: leaving, and the end")
@MainActor
struct TripEndTests {
    @Test func leavingTheViewKeepsTheTrip() async {
        let rig = TripRig(), model = rig.model
        rig.passes.kept[code] = "pass-host"
        await model.open(code: code)
        model.startSharing()
        await rig.move()
        model.leaveView()
        #expect(!model.viewing)
        #expect(model.trip?.code == code)
        #expect(model.trips.map(\.code) == [code])
        await rig.tick()
        #expect(model.switchState == .on)
        #expect(rig.location.isWatched)
        #expect(rig.passes.kept[code] == "pass-host")
        // Back in it, with no question asked and a fresh picture.
        let calls = rig.api.tripsRead.count
        await model.open(code: code)
        #expect(rig.api.tripsRead.count == calls + 1)
        #expect(model.viewing)
        #expect(!model.opening)
    }

    @Test func anEndedTripIsForgotten() async {
        let rig = TripRig(signedIn: true, mine: [Fixtures.trip()]), model = rig.model
        await model.restore()
        await model.open(code: code)
        model.leaveView()
        rig.api.tripsRead.usual = { _ in throw ended }
        await rig.tick()
        #expect(model.trip == nil)
        #expect(model.trips.isEmpty)
        #expect(rig.passes.kept.isEmpty)
        #expect(rig.timers.running == 0)
        // News, not an error, and it stays until it is read.
        #expect(rig.around.texts == ["The host ended this trip."])
        #expect(rig.around.told.last?.seconds == nil)
        #expect(model.error == nil)

        // On its own screen, the screen says it, and the next visit does not invite.
        let onScreen = TripRig(trip: TripRig.guestTrip())
        onScreen.passes.kept[code] = "pass-guest"
        await onScreen.model.open(code: code)
        onScreen.api.tripsRead.usual = { _ in throw ended }
        await onScreen.tick()
        #expect(onScreen.model.trip == nil)
        #expect(onScreen.model.dead)
        onScreen.api.openness.usual = { _ in false }
        await onScreen.model.open(code: code)
        #expect(onScreen.model.joining == nil)
        #expect(onScreen.model.dead)
    }

    @Test func anEndedTripIsNoticedWhateverWasAsked() async {
        for ask in 0..<3 {
            let rig = await TripRig.guest(), model = rig.model
            if ask == 0 { rig.api.positions.usual = { _ in throw ended } }
            model.startSharing()
            await rig.move()
            if ask == 1 {
                rig.api.shared.fail(ended)
                await model.sharePlan(title: "x", plan: day)
            }
            if ask == 2 {
                rig.api.routes.fail(ended)
                await model.showStop(0)
            }
            await settle()
            #expect(model.trip == nil)
            #expect(rig.around.texts.contains("The host ended this trip."))
            #expect(!rig.location.isWatched)
        }
    }

    // One failed request out of one every five seconds used to throw people out of a live trip.
    @Test func ridesOutAHiccup() async {
        let rig = await TripRig.hosting()
        rig.api.tripsRead.usual = { _ in throw APIError.says("server_error", 503) }
        await rig.tick()
        #expect(rig.model.trip != nil)
        #expect(rig.model.error == nil)
        #expect(rig.passes.kept[code] == "pass-host")
    }

    @Test func leavingIsRememberedByNameAndJoinAgainGoesBackUnderTheSameName() async throws {
        let rig = await TripRig.guest(), model = rig.model
        await model.leave()
        #expect(model.trip == nil)
        #expect(!model.viewing)
        #expect(rig.passes.kept.isEmpty)
        #expect(rig.leftTrips.kept == KnownTrip(code: code, name: "SoHo, Dec 23"))
        let message = try #require(rig.around.told.last)
        #expect(message.text == "You left the trip. The same link lets you back in.")
        #expect(message.seconds == nil)
        #expect(message.action?.label == "Join again")

        let action = try #require(message.action)
        action.run()
        await settle()
        #expect(rig.api.joins.last?.code == code)
        #expect(rig.api.joins.last?.name == "Ben")
        #expect(model.trip?.code == code)
        #expect(model.viewing)
        #expect(model.left == nil)
        #expect(rig.leftTrips.kept == nil)
    }

    @Test func theOfferToJoinAgainSurvivesALaunch() async {
        let rig = TripRig()
        rig.leftTrips.kept = KnownTrip(code: code, name: "SoHo, Dec 23")
        await rig.model.restore()
        #expect(rig.model.left?.code == code)
    }

    @Test func aTripThatWasLeftIsForgottenAtItsEnd() async throws {
        let end = Fixtures.moment("2026-12-29T05:00:00Z")
        func left() async -> TripRig {
            let rig = TripRig(trip: TripRig.guestTrip())
            rig.api.end(on: "2026-12-28", Fixtures.newYorkZone)
            rig.passes.kept[code] = "pass-1"
            await rig.model.open(code: code)
            await rig.model.leave()
            #expect(rig.leftTrips.kept == KnownTrip(code: code, name: "SoHo, Dec 23", until: end))
            rig.model.offScreen()
            return rig
        }
        // At every return.
        let rig = await left()
        rig.timers.now = end.addingTimeInterval(-1)
        await rig.model.backOnScreen()
        #expect(rig.model.left?.code == code)
        rig.timers.now = end
        await rig.model.backOnScreen()
        #expect(rig.model.left == nil && rig.leftTrips.kept == nil)
        // "Join again" may still stand there, and says what became of it.
        rig.api.joins.fail(gone)
        try #require(rig.around.told.last?.action).run()
        await settle()
        #expect(rig.around.texts.last == "Your group trip is over.")

        // As the Menu opens.
        let menu = await left()
        menu.timers.now = end
        await menu.model.menuOpened()
        #expect(menu.model.left == nil && menu.leftTrips.kept == nil)

        // As Odyssey is started. Of one from an earlier version nobody knows.
        for (until, stays) in [(end, false), (end.addingTimeInterval(1), true), (nil, true)] {
            let start = TripRig(now: end)
            start.leftTrips.kept = KnownTrip(code: code, name: "SoHo, Dec 23", until: until)
            await start.model.restore()
            #expect((start.model.left != nil) == stays && (start.leftTrips.kept != nil) == stays)
        }
    }

    @Test func joinAgainWithoutAConnectionKeepsTheOffer() async {
        let rig = await TripRig.guest(), model = rig.model
        await model.leave()
        rig.api.joins.fail(APIError.offline)
        await model.rejoin(displayName: "Ben")
        #expect(model.error == "You seem to be offline.")
        #expect(rig.leftTrips.kept != nil)
        #expect(!model.viewing)
    }

    @Test func joinAgainForATripThatIsOverSaysSoAndTheOfferGoes() async {
        let rig = await TripRig.guest(), model = rig.model
        await model.leave()
        rig.api.joins.fail(gone)
        await model.rejoin(displayName: "Ben")
        #expect(rig.around.texts.last == "Your group trip is over.")
        #expect(model.left == nil)
        #expect(rig.leftTrips.kept == nil)
        #expect(!model.dead)
        #expect(!model.viewing)

        // By its link, its screen says it.
        let byLink = await TripRig.guest()
        await byLink.model.leave()
        byLink.api.openness.usual = { _ in false }
        await byLink.model.open(code: code)
        #expect(byLink.model.dead)
        #expect(byLink.leftTrips.kept == nil)
        #expect(!byLink.around.texts.contains("Your group trip is over."))
    }

    @Test func aTripNobodyCanSayAnythingAboutAnyMoreIsOverAsWell() async {
        let rig = await TripRig.guest()
        rig.model.leaveView()
        rig.api.tripsRead.usual = { _ in throw gone }
        await rig.tick()
        #expect(rig.model.trip == nil)
        #expect(rig.around.texts == ["Your group trip is over."])
        #expect(rig.passes.kept.isEmpty)
    }

    @Test func endedJustAsTheSwitchWasTurnedOff() async {
        let rig = await TripRig.onTheMap()
        rig.api.stops.fail(ended)
        await rig.model.stopSharing()
        #expect(rig.model.trip == nil)
        #expect(rig.around.texts == ["The host ended this trip."])
        #expect(rig.model.switchState == .off)
    }

    @Test func withNoTripOpenThereIsNothingToAsk() async {
        let rig = TripRig(), model = rig.model
        await model.leave()
        await model.end()
        await model.rejoin(displayName: "Ben")
        await model.sharePlan(title: "x", plan: day)
        await model.unsharePlan()
        await model.showStop(0)
        model.startSharing()
        await model.stopSharing()
        await model.refresh()
        model.keepRoute()
        await settle()
        #expect(rig.api.leaves.count + rig.api.ends.count + rig.api.joins.count + rig.api.shared.count + rig.api.unshared.count == 0)
        #expect(rig.api.routes.count + rig.api.positions.count + rig.api.stops.count + rig.api.tripsRead.count == 0)
        #expect(rig.around.told.isEmpty)
        #expect(model.error == nil)
        #expect(!rig.location.isWatched)
    }

    @Test func comingBackByTheLinkTakesTheOfferAwayToo() async {
        let rig = await TripRig.guest()
        await rig.model.leave()
        await rig.model.join(code: code, displayName: "Ben")
        #expect(rig.leftTrips.kept == nil)
        #expect(rig.model.left == nil)
    }

    @Test func endingItIsSaidAndLeavesNothingToJoinAgain() async {
        let rig = await TripRig.hosting()
        await rig.model.end()
        #expect(rig.around.texts == ["The trip has ended for everyone."])
        #expect(rig.model.trip == nil)
        #expect(!rig.model.viewing)
        #expect(rig.leftTrips.kept == nil)
        #expect(rig.passes.kept.isEmpty)
    }

    // Without a connection the person is still in it, and needs the pass to leave it with.
    @Test(arguments: ["leave", "end"])
    func keepsTheTripUntilItHasReallyHappened(action: String) async {
        let rig = await TripRig.hosting(), model = rig.model
        rig.api.leaves.fail(APIError.offline)
        rig.api.ends.fail(APIError.offline)
        if action == "leave" { await model.leave() } else { await model.end() }
        #expect(model.trip != nil)
        #expect(rig.passes.kept[code] == "pass-host")
        #expect(model.left == nil)
        await model.retry()
        #expect(model.trip == nil)
    }

    @Test func outOfItAlreadyIsAsGoodAsLeaving() async {
        let rig = await TripRig.guest()
        rig.api.leaves.fail(notMember)
        await rig.model.leave()
        #expect(rig.model.trip == nil)
        #expect(rig.model.error == nil)
    }

    // MARK: A message stays until it has been dealt with

    @Test func throughTheRefreshesThatFollowAndThroughWhatWorksAboutSomethingElse() async {
        let rig = await TripRig.guest(plan: shared(by: "Ben")), model = rig.model
        rig.api.unshared.fail(APIError.offline)
        await model.unsharePlan()
        await rig.tick()
        await model.showStop(0)
        #expect(model.error == "You seem to be offline.")
        model.dismissError()
        #expect(model.error == nil)
    }

    @Test func troubleInTheBackgroundDoesNotTalkOverIt() async {
        let rig = await TripRig.onTheMap(), model = rig.model
        rig.api.shared.fail(APIError.says("server_error", 500))
        await model.sharePlan(title: "x", plan: day)
        let said = model.error
        #expect(said != nil)
        rig.api.positions.usual = { _ in throw APIError.offline }
        await rig.move()
        await rig.tick()
        #expect(model.error == said)
    }

    @Test func troubleSendingAPositionIsOverOnceOneGetsThrough() async {
        let rig = await TripRig.hosting(), model = rig.model
        model.startSharing()
        rig.api.positions.fail(APIError.offline)
        await rig.move()
        #expect(model.error == "You seem to be offline.")
        await rig.tick()
        #expect(model.error == nil)
        #expect(model.switchState == .on)
    }
}

@Suite("Trips: the account")
@MainActor
struct TripAccountTests {
    @Test func isPickedUpFromTheLastVisitWithItsTrips() async {
        let rig = TripRig(signedIn: true, mine: [Fixtures.trip()])
        await rig.model.restore()
        #expect(rig.model.account == Fixtures.ana)
        #expect(rig.model.isSignedIn)
        #expect(rig.model.trips.count == 1)
        // It is in the menu; nothing is opened by itself.
        #expect(rig.model.trip == nil)
    }

    @Test func aSignInTheServerRefusesIsNobodyNotReachingItIsAskedAgain() async {
        let refused = TripRig(signedIn: true)
        refused.api.accounts.fail(APIError.says("sign_in_required", 401))
        await refused.model.restore()
        #expect(refused.model.account == nil)

        let away = TripRig(signedIn: true)
        away.api.accounts.fail(APIError.offline)
        await away.model.restore()
        #expect(away.model.account == nil)
        await away.model.restore()
        #expect(away.model.account == Fixtures.ana)
    }

    @Test func signingInLoadsTheTripsOfThatAccount() async {
        let rig = TripRig(mine: [Fixtures.trip()])
        await rig.model.signIn(provider: "apple", idToken: "token", name: "Ana")
        #expect(rig.model.account == Fixtures.ana)
        #expect(rig.model.trips.count == 1)
        #expect(rig.api.signIns.last?.provider == "apple")
    }

    @Test func aSignInThatHasRunOutIsNoticedWhenSomethingIsAskedFor() async {
        let rig = TripRig(signedIn: true), api = rig.api
        await rig.model.restore()
        #expect(rig.model.isSignedIn)
        api.created.usual = { _ in
            api.isSignedIn = false // the client lets go of it by itself
            throw APIError.says("sign_in_required", 401)
        }
        await rig.model.create(name: "Porto")
        #expect(!rig.model.isSignedIn)
        #expect(rig.model.error != nil)
    }

    @Test(arguments: [["google"], ["apple", "google"], []] as [[String]])
    func offersOnlyTheWaysOfSigningInThereAre(has: [String]) async {
        let rig = TripRig()
        rig.api.providersAsked.usual = { _ in has }
        await rig.model.restore()
        #expect(rig.model.providers == has)
    }

    // The client learns them from an anonymous session, and a launch that starts signed in never
    // asks for one.
    @Test func stillOffersThemAfterSigningOutAlsoWhenTheyWereNotKnownBefore() async {
        let rig = TripRig(signedIn: true)
        rig.api.providersAsked.usual = { _ in throw APIError.offline }
        await rig.model.restore()
        #expect(rig.model.providers.isEmpty)
        rig.api.signInProviders = ["google"]
        await rig.model.signOut()
        #expect(rig.model.providers == ["google"])
    }

    // MARK: Signing out leaves nothing behind for the next person

    private func signedInHost() async -> TripRig {
        let rig = TripRig(signedIn: true, mine: [Fixtures.trip()])
        await rig.model.restore()
        await rig.model.create(name: "SoHo, Dec 23")
        rig.passes.kept["AAAA2222"] = "pass-of-another-trip"
        return rig
    }

    @Test func signOutForgetsPassesAndClosesTheTrip() async {
        let rig = await signedInHost(), model = rig.model
        model.startSharing()
        await rig.move()
        await model.signOut()
        #expect(model.account == nil)
        #expect(model.trip == nil)
        #expect(model.trips.isEmpty)
        #expect(!model.viewing)
        #expect(rig.timers.running == 0)
        #expect(rig.passes.kept.isEmpty)
        #expect(!rig.location.isWatched)
        // The day that was being put together was theirs too.
        #expect(rig.around.forgotten == 1)
        // Off the map while the pass is still in hand; its answer does not open the trip again.
        await settle()
        #expect(rig.api.stops.asked.map(\.pass).sorted() == ["pass-host", "pass-of-another-trip"])
        #expect(rig.yours == nil)
        #expect(model.trip == nil)

        // The same link again: a stranger to this trip.
        let read = rig.api.tripsRead.count
        await model.open(code: code)
        #expect(rig.api.tripsRead.count == read)
        #expect(model.joining == code)
        #expect(model.inviteName == "")
    }

    @Test func forgetsTheTripItOfferedToGoBackTo() async {
        let rig = await signedInHost()
        await rig.model.leave()
        #expect(rig.leftTrips.kept != nil)
        await rig.model.signOut()
        #expect(rig.model.left == nil)
        #expect(rig.leftTrips.kept == nil)
    }

    @Test func answersStillOnTheirWayBringNothingBack() async {
        let rig = await signedInHost(), model = rig.model
        let picture = rig.api.tripsRead.wait()
        let refreshing = Task { await model.refresh() }
        await settle()
        let list = rig.api.mine.wait()
        let creating = Task { await model.create(name: "Porto") }
        await settle()
        await model.signOut()
        picture.resolve(Fixtures.trip())
        list.resolve([Fixtures.trip()])
        await refreshing.value
        await creating.value
        #expect(model.trip == nil)
        #expect(model.myTrips.isEmpty)
    }

    @Test func failuresStillOnTheirWayAreNobodysAnyMore() async {
        let rig = await TripRig.onTheMap(signedIn: true), model = rig.model
        let reading = rig.api.tripsRead.wait(), sending = rig.api.positions.wait(), sharing = rig.api.shared.wait()
        await rig.move()
        await rig.tick()
        let asked = Task { await model.sharePlan(title: "x", plan: day) }
        await settle()
        let leaving = Task { await model.signOut() }
        await settle()
        reading.reject(ended)
        sending.reject(ended)
        sharing.reject(ended)
        await asked.value
        await leaving.value
        await settle()
        #expect(model.error == nil)
        #expect(!model.dead)
        #expect(rig.around.told.isEmpty)
    }

    @Test func deletingTheAccountLeavesEveryTrip() async {
        let rig = await signedInHost(), model = rig.model
        // Joined before signing in: the server does not know that this is the same person.
        rig.passes.kept["AAAA2222"] = "pass-old"
        await model.deleteAccount()
        // In one step with the account: nothing is left to do that could fail.
        #expect(rig.api.deletions.asked == [["pass-host", "pass-old"]])
        #expect(rig.api.leaves.count == 0)
        #expect(rig.passes.kept.isEmpty && rig.passes.last == nil)
        #expect(model.running == nil && !model.isSignedIn)
        #expect(rig.around.texts.isEmpty)
    }

    /// The first try got through, and the answer to it did not: there is no such account any more.
    @Test func aLostAnswerToTheDeletionIsADeletion() async {
        let rig = await signedInHost(), model = rig.model, api = rig.api
        api.deletions.fail(APIError.tooSlow)
        await model.deleteAccount()
        #expect(model.error == "It took too long.")
        #expect(model.account != nil && !rig.passes.kept.isEmpty && rig.around.forgotten == 0)
        api.deletions.fail(APIError.says("sign_in_required", 401))
        await model.deleteAccount()
        #expect(model.error == nil)
        #expect(model.account == nil && !model.isSignedIn && !api.isSignedIn)
        #expect(model.trip == nil && model.trips.isEmpty)
        #expect(rig.passes.kept.isEmpty)
        #expect(rig.around.forgotten == 1)
    }

    @Test func aFailedDeletionKeepsEverything() async {
        // The last: the sign-in has run out, and the client has let go of it. The account is still there.
        for answer in [APIError.offline, APIError.broken, APIError.says("token_expired", 401)] {
            let rig = await signedInHost(), model = rig.model, api = rig.api
            let runOut = answer.code == "token_expired"
            api.deletions.usual = { _ in
                if runOut { api.isSignedIn = false }
                throw answer
            }
            await model.deleteAccount()
            #expect(model.error == answer.userMessage)
            #expect(model.isSignedIn == !runOut)
            #expect(model.trip?.code == code)
            #expect(rig.passes.kept.count == 2)
            #expect(rig.around.forgotten == 0)
        }
    }

    @Test func soDoesDeletingTheAccountOnceItHasReallyHappened() async {
        let rig = await signedInHost(), model = rig.model
        rig.api.deletions.fail(APIError.offline)
        await model.deleteAccount()
        #expect(model.account == Fixtures.ana)
        #expect(rig.around.forgotten == 0)
        await model.retry()
        #expect(model.account == nil)
        #expect(model.trip == nil)
        #expect(rig.passes.kept.isEmpty)
        #expect(rig.timers.running == 0)
        #expect(rig.around.forgotten == 1)
    }
}

@Suite("Group trip: when somebody should not be there")
@MainActor
struct TripReportTests {
    private static let cleo = Fixtures.member("member-cleo", "Cleo", host: false, you: false)
    private let out = APIError(code: "not_a_member", status: 404, message: "You are not part of this trip.")

    private func reports(_ rig: TripRig) -> [Message] { rig.around.told.filter { $0.text.contains("reported") } }

    /// Ben, with Cleo in the trip as well.
    private func guest() async -> TripRig {
        let rig = await TripRig.guest()
        rig.api.trip.members.append(Self.cleo)
        await rig.tick()
        return rig
    }

    @Test func theOrganizerIsToldWhatAndNotByWhom() async throws {
        let rig = await TripRig.hosting(), ben = TripRig.ben.id
        var looked: [(code: String, id: String?)] = []
        rig.model.lookInto = { looked.append(($0, $1)) }
        rig.api.change(ben) { $0.reports = ["offensive"] }
        await rig.tick()
        await rig.tick()
        #expect(reports(rig).map(\.text) == ["Somebody reported Ben."])
        #expect(reports(rig)[0].seconds == nil)
        #expect(reports(rig)[0].action?.label == "Look")
        reports(rig)[0].action?.run()
        await settle()
        #expect(looked.map(\.code) == [code] && looked.map(\.id) == [ben])
        // A new reason is news again, one that is not known yet as well.
        rig.api.change(ben) { $0.reports = ["offensive", "spam"] }
        await rig.tick()
        #expect(reports(rig).count == 2)
        #expect(ReportReason.reported(rig.model.members[1].reports) == "offensive name or words, something else")
        // Looked at from the list: then there is nothing to look into any more.
        #expect(reports(rig)[1].holds?() == true)
        #expect(await rig.model.dismissReports(rig.model.members[1]))
        #expect(rig.api.dismissals.asked == [MemberAsked(code: code, pass: "pass-host", memberID: ben)])
        #expect(reports(rig)[1].holds?() == false)
        // That says nothing: the row and the sheet do.
        #expect(rig.around.texts.last == "Somebody reported Ben.")
    }

    @Test func theOrganizerIsToldByTheFirstAnswerAfterANewLaunchAndOnce() async {
        var ben = TripRig.ben
        ben.reports = ["unkind"]
        let rig = TripRig(trip: Fixtures.trip(members: [Fixtures.member(), ben]))
        rig.passes.kept[code] = "pass-host"
        rig.passes.known = [KnownTrip(code: code, name: "SoHo, Dec 23")]
        rig.model.begin()
        await rig.model.restore()
        #expect(rig.around.texts == ["Somebody reported Ben."])
        await rig.model.open(code: code)
        await rig.tick()
        #expect(reports(rig).count == 1)
    }

    @Test func nobodyElseIsToldOfAReportWhateverAnAnswerSays() async {
        let rig = await TripRig.guest()
        rig.api.change("member-ana") { $0.reports = ["unkind"] }
        rig.api.trip.sharedPlan?.reports = ["other"]
        await rig.tick()
        #expect(rig.model.host?.reports == ["unkind"])
        #expect(reports(rig).isEmpty)
    }

    @Test func aPersonIsReportedWithTwoTaps() async throws {
        let rig = await guest(), model = rig.model
        #expect(await model.report(Self.cleo, .offensive))
        #expect(rig.api.reports.asked == [MemberAsked(code: code, pass: "pass-joined", memberID: Self.cleo.id, reason: .offensive)])
        let said = try #require(rig.around.told.last)
        #expect(said.text == "Ana sees this now.")
        #expect(said.action?.label == "Block Cleo")
        #expect(said.seconds == 12)
        #expect(said.trip == code)
        said.action?.run()
        await settle()
        #expect(rig.api.blocks.asked == [MemberAsked(code: code, pass: "pass-joined", memberID: Self.cleo.id, blocked: true)])
        #expect(rig.around.texts.last == "You and Cleo don't see each other on the map any more.")
        // Whoever is blocked already needs no button for it, and a day cannot be.
        await model.report(model.members[2], .stranger)
        #expect(rig.around.told.last?.action == nil)
        await model.report(nil, .unkind)
        #expect(rig.around.texts.last == "Ana sees this now.")
        #expect(rig.around.told.last?.action == nil)
        #expect(rig.api.reports.last == MemberAsked(code: code, pass: "pass-joined", memberID: nil, reason: .unkind))
    }

    @Test func aReportThatDidNotGetThereCanBeSentAgain() async {
        let rig = await guest(), model = rig.model
        rig.api.reports.fail(APIError.offline)
        #expect(await !model.report(Self.cleo, .unkind))
        #expect(model.error == APIError.offline.userMessage)
        #expect(model.canRetry)
        #expect(!rig.around.texts.contains("Ana sees this now."))
        await model.retry()
        #expect(rig.around.texts.last == "Ana sees this now.")
        #expect(rig.api.reports.asked == Array(repeating: MemberAsked(code: code, pass: "pass-joined", memberID: Self.cleo.id, reason: .unkind), count: 2))
        #expect(model.error == nil)
        // They have left meanwhile: once more would change nothing, and the trip goes on.
        rig.api.reports.fail(APIError(code: "not_in_trip", status: 404, message: "That person is not in this trip any more."))
        #expect(await !model.report(Self.cleo, .unkind))
        #expect(model.error == "That person is not in this trip any more.")
        #expect(!model.canRetry)
        #expect(model.trip != nil)
    }

    @Test func theOrganizerIsNotReportedToThemselves() async {
        let guest = await guest(), host = await TripRig.hosting(plan: shared(by: "Ben"))
        #expect(guest.model.members.map(guest.model.canReport) == [false, false, true])
        #expect(guest.model.canReportDay)
        #expect(host.model.members.map(host.model.canReport) == [false, false])
        #expect(!host.model.canReportDay)
        // Their own day is taken off, not reported.
        let own = await TripRig.guest(plan: shared(by: "Ben"))
        #expect(own.model.canTakeOff && !own.model.canReportDay)
    }

    @Test func blockedPeopleDoNotSeeEachOther() async throws {
        let rig = await TripRig.guest(), model = rig.model
        rig.api.trip.members[0] = Fixtures.member(you: false, at: fix)
        await rig.tick()
        #expect(model.host?.status == "On the map")
        #expect(model.pins.count == 1)
        #expect(await model.setBlocked(try #require(model.host), true))
        #expect(model.host?.status == "Blocked")
        #expect(model.pins.isEmpty)
        #expect(await model.setBlocked(try #require(model.host), false))
        #expect(model.host?.status == "Not on the map")
        #expect(rig.around.texts.last == "You and Ana see each other on the map again.")
        #expect(rig.api.blocks.last?.blocked == false)
    }

    @Test func removingClosesTheInviteAndItOpensAgain() async {
        let rig = await TripRig.hosting(plan: shared()), model = rig.model
        // An older server says nothing about it.
        #expect(model.inviteOpen)
        #expect(await model.removeMember(TripRig.ben))
        #expect(rig.api.removals.asked == [MemberAsked(code: code, pass: "pass-host", memberID: TripRig.ben.id)])
        #expect(model.members.map(\.displayName) == ["Ana"])
        #expect(rig.around.texts.last == "Ben is out of the trip.")
        // Sending a link that lets nobody in is not what comes next.
        #expect(!model.inviteOpen && !model.alone && model.next != .invite)
        #expect(await model.openInvite())
        #expect(rig.around.texts.last == "The link lets people in again.")
        #expect(model.inviteOpen && model.next == .invite)
    }

    @Test func aReportedDayIsTakenOffOrKept() async throws {
        for keeps in [true, false] {
            var day = shared()
            day.reports = ["unkind"]
            let rig = await TripRig.hosting(plan: day), model = rig.model
            var looked: [String?] = []
            model.lookInto = { looked.append($1) }
            let told = try #require(reports(rig).first)
            #expect(told.text == "Somebody reported the day.")
            told.action?.run()
            await settle()
            #expect(looked == [nil])
            if keeps { #expect(await model.dismissReports(nil)) } else { await model.unsharePlan() }
            #expect((model.plan != nil) == keeps)
            #expect(model.trip?.sharedPlan?.reports?.isEmpty != false)
            #expect(told.holds?() == false)
        }
    }

    @Test func whoWasRemovedIsToldSo() async {
        let rig = await TripRig.onTheMap(), out = out
        rig.model.leaveView()
        rig.api.tripsRead.usual = { _ in throw out }
        rig.api.positions.usual = { _ in throw out }
        await rig.tick()
        #expect(rig.model.trip == nil)
        #expect(!rig.location.isWatched)
        #expect(rig.passes.kept.isEmpty)
        #expect(rig.around.texts.last == "You're not in the group trip any more.")
        #expect(rig.around.told.last?.seconds == nil)
        #expect(rig.model.removed)
    }

    /// On its own screen, the screen says it. A link that is opened next is another matter.
    @Test func theScreenOfTheTripSaysItItself() async {
        let rig = await TripRig.guest(), model = rig.model, out = out
        rig.api.tripsRead.usual = { _ in throw out }
        await rig.tick()
        #expect(model.dead && model.removed && !model.endedByHost)
        #expect(rig.around.texts.isEmpty)
        rig.api.openness.usual = { _ in false }
        await model.open(code: code)
        #expect(model.dead && !model.removed)

        // A pass that is bad says nothing about the trip.
        let old = await TripRig.guest()
        old.model.leaveView()
        old.api.tripsRead.usual = { _ in throw notMember }
        await old.later(minutes: 1)
        #expect(old.model.trip == nil && !old.model.removed)
        #expect(old.around.texts.last == "Your group trip is over.")
    }
}
