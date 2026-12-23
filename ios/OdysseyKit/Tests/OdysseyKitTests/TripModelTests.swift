import Foundation
import Testing
@testable import OdysseyKit

// A fake watcher: the test decides when a fix arrives, and whether one ever does.
private final class FakeWatcher: LocationWatching, @unchecked Sendable {
    final class Handle: LocationWatch, @unchecked Sendable {
        let onStop: @Sendable () -> Void
        init(onStop: @escaping @Sendable () -> Void) { self.onStop = onStop }
        func stop() { onStop() }
    }

    private let lock = NSLock()
    private var fix: ((Coordinate, Int?) -> Void)?
    private var fail: ((Error) -> Void)?
    private(set) var stopped = false
    private(set) var started = false

    func watch(onFix: @escaping @Sendable (Coordinate, Int?) -> Void, onError: @escaping @Sendable (Error) -> Void) -> LocationWatch {
        lock.withLock {
            fix = onFix
            fail = onError
            started = true
            stopped = false
        }
        return Handle { [weak self] in
            self?.lock.withLock { self?.stopped = true }
        }
    }

    func send(_ coordinate: Coordinate, accuracy: Int? = 10) {
        lock.withLock { fix }?(coordinate, accuracy)
    }

    func refuse() {
        lock.withLock { fail }?(LocationError.denied)
    }

    var didStop: Bool { lock.withLock { stopped } }
    var didStart: Bool { lock.withLock { started } }
}

private final class MemoryPasses: TripPassStoring, @unchecked Sendable {
    private let lock = NSLock()
    private var store: [String: String] = [:]

    init(_ seed: [String: String] = [:]) { store = seed }

    func pass(for code: String) -> String? { lock.withLock { store[code] } }

    func setPass(_ pass: String?, for code: String) {
        lock.withLock { store[code] = pass }
    }
}

/// Sends the scripted answers, but holds the one for a member's route until the gate opens.
private struct SlowRouteTransport: HTTPTransport {
    let scripted: FakeTransport
    let gate: Gate

    func send(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let answer = try await scripted.send(request)
        if request.url?.path.hasSuffix("/me/route") == true { await gate.wait() }
        return answer
    }
}

private func member(_ name: String, you: Bool = false, host: Bool = false, sharing: Bool = false, at: TripPosition? = nil) -> TripMember {
    let json = """
    {"id":"\(name)","displayName":"\(name)","isHost":\(host),"isYou":\(you),"sharing":\(sharing),
     "position":\(at == nil ? "null" : "{\"lat\":38.71,\"lng\":-9.13,\"accuracyM\":10,\"at\":\"2026-09-25T10:00:00Z\"}")}
    """
    return try! JSONDecoder().decode(TripMember.self, from: Data(json.utf8))
}

private let somewhere = TripPosition(lat: 38.71, lng: -9.13, accuracyM: 10, at: "2026-09-25T10:00:00Z")

@Suite("TripModel: what a member is, and what the map draws")
struct TripMemberTests {
    @Test func onlyThePeopleWorthDrawingBecomePins() {
        let trip = Trip(
            code: "K7M2PQ4T", name: "Lisbon", shareUrl: "https://x/t/K7M2PQ4T",
            expiresAt: "2026-10-25T15:20:00Z", youAreHost: true, sharedPlan: nil,
            members: [
                member("Roman", you: true, host: true, sharing: true, at: somewhere),
                member("Eugene"),
                member("Ana", sharing: true),
            ]
        )

        // Ana has sharing on but has gone quiet: in the list, not on the map.
        #expect(trip.members.count == 3)
        #expect(trip.pins.map(\.displayName) == ["Roman"])
        #expect(trip.you?.displayName == "Roman")
    }

    @Test func theStatusBesideAName() {
        #expect(member("A", sharing: true, at: somewhere).status == "On the map")
        #expect(member("B", sharing: true).status == "Gone quiet")
        #expect(member("C").status == "Not sharing")
    }
}

@Suite("Trip passes")
struct TripPassTests {
    // A guest who relaunches must not become a second pin, which is the whole reason the pass
    // is kept apart from the session token.
    @Test func aPassIsKeptPerTripAndClearedOnLeaving() {
        let passes = MemoryPasses()

        passes.setPass("pass-1", for: "K7M2PQ4T")
        passes.setPass("pass-2", for: "OTHER123")

        #expect(passes.pass(for: "K7M2PQ4T") == "pass-1")
        #expect(passes.pass(for: "OTHER123") == "pass-2")

        passes.setPass(nil, for: "K7M2PQ4T")
        #expect(passes.pass(for: "K7M2PQ4T") == nil)
        #expect(passes.pass(for: "OTHER123") == "pass-2")
    }
}

@Suite("Account token storage")
struct AccountTokenTests {
    @Test func aStoredTokenComesBack() {
        let store = InMemoryAccountTokenStore()
        #expect(store.read() == nil)

        store.write("token")
        #expect(store.read() == "token")

        // Signing out is an erasure, not a flag.
        store.write(nil)
        #expect(store.read() == nil)
    }
}

@Suite("The sharing switch tells the truth")
@MainActor
struct SharingTruthTests {
    private func model(_ watcher: FakeWatcher) -> TripModel {
        TripModel(api: APIClient(baseURL: URL(string: "http://localhost:1")!), watcher: watcher, passes: MemoryPasses())
    }

    // Nothing to share into: startSharing must not begin watching, because there is no trip to
    // send a position to and the switch would be lying about something that cannot happen.
    @Test func doesNothingWithoutATrip() {
        let watcher = FakeWatcher()
        let trips = model(watcher)

        trips.startSharing()

        #expect(watcher.didStart == false)
        #expect(trips.sharing == false)
        #expect(trips.awaitingFix == false)
    }

    @Test func stoppingTheWatchLeavesNothingRunning() {
        let watcher = FakeWatcher()
        let trips = model(watcher)

        trips.stopWatching()

        #expect(trips.sharing == false)
        #expect(trips.awaitingFix == false)
    }
}

@Suite("When the host ends the trip")
@MainActor
struct EndedTripTests {
    private let base = URL(string: "https://api.test")!

    private func tripBody(_ name: String = "Lisbon weekend") -> String {
        """
        {"trip":{"code":"K7M2PQ4T","name":"\(name)","shareUrl":"https://x/t/K7M2PQ4T",
          "expiresAt":"2099-01-01T00:00:00Z","youAreHost":false,
          "members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":false,"position":null}]}}
        """
    }

    private let endedBody = #"{"error":{"code":"trip_ended","message":"This trip has ended."}}"#

    private func opened(_ transport: FakeTransport) async -> TripModel {
        let model = TripModel(
            api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore()),
            watcher: FakeWatcher(),
            passes: MemoryPasses(["K7M2PQ4T": "pass-1"])
        )
        transport.enqueueSession()
        transport.enqueue(200, tripBody())
        await model.open(code: "K7M2PQ4T")
        return model
    }

    @Test func aMemberIsToldByName() async {
        let transport = FakeTransport()
        let model = await opened(transport)
        #expect(model.trip != nil)

        transport.enqueue(410, endedBody)
        await model.refresh()

        #expect(model.notice?.contains("Lisbon weekend") == true)
        #expect(model.notice?.contains("ended") == true)
        // Not an error: nothing failed, and dressing it as one sends people hunting a problem.
        #expect(model.error == nil)
        #expect(model.trip == nil)
    }

    @Test func theNoticeOutlivesTheTripUntilDismissed() async {
        let transport = FakeTransport()
        let model = await opened(transport)
        transport.enqueue(410, endedBody)
        await model.refresh()

        #expect(model.notice != nil)
        model.dismissNotice()
        #expect(model.notice == nil)
    }

    @Test func reopeningAnEndedTripExplainsRatherThanAsksToRejoin() async {
        let transport = FakeTransport()
        let model = TripModel(
            api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore()),
            watcher: FakeWatcher(),
            passes: MemoryPasses(["K7M2PQ4T": "pass-1"])
        )
        transport.enqueueSession()
        transport.enqueue(410, endedBody)

        await model.open(code: "K7M2PQ4T")

        #expect(model.notice?.contains("ended") == true)
        #expect(model.joiningCode == nil)
        #expect(transport.paths == ["/v1/session", "/v1/trips/K7M2PQ4T"])
    }

    // The bug the web client had first: closing on any failure threw someone out of a live trip
    // for one bad request out of a refresh every five seconds.
    @Test func aBlipDoesNotCloseALiveTrip() async {
        let transport = FakeTransport()
        let model = await opened(transport)

        transport.enqueue(503, #"{"error":{"code":"upstream_failed","message":"hiccup"}}"#)
        await model.refresh()

        #expect(model.trip != nil)
        #expect(model.notice == nil)
    }

    @Test func aTripThatIsGenuinelyGoneStillCloses() async {
        let transport = FakeTransport()
        let model = await opened(transport)

        transport.enqueue(404, #"{"error":{"code":"trip_not_found","message":"That trip link is not valid any more."}}"#)
        await model.refresh()

        #expect(model.trip == nil)
        #expect(model.notice == nil)
    }
}

@Suite("What the map is given")
struct TripMapTests {
    private func trip(_ members: [TripMember]) -> Trip {
        Trip(code: "K7M2PQ4T", name: "Lisbon", shareUrl: "https://x/t/K7M2PQ4T",
             expiresAt: "2026-10-25T15:20:00Z", youAreHost: true, sharedPlan: nil, members: members)
    }

    // The map draws a pin for someone sharing *and* recently heard from. Not sharing, or gone
    // quiet, are different reasons for the same nothing.
    @Test func onlyMembersWorthDrawingReachTheMap() {
        let somewhere = TripPosition(lat: 38.71, lng: -9.13, accuracyM: 10, at: "2026-09-25T10:00:00Z")
        let t = trip([
            member("Roman", you: true, host: true, sharing: true, at: somewhere),
            member("Eugene"),
            member("Ana", sharing: true),
        ])

        #expect(t.pins.map(\.displayName) == ["Roman"])
        #expect(t.pins.first?.position?.coordinate == Coordinate(lat: 38.71, lng: -9.13))
    }

    @Test func noTripMeansNoPins() {
        #expect(trip([]).pins.isEmpty)
    }
}

@Suite("Handing a plan to the group")
@MainActor
struct SharedPlanTests {
    private let base = URL(string: "https://api.test")!

    private func tripBody(sharedPlan: String = "null") -> String {
        """
        {"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T",
          "expiresAt":"2099-01-01T00:00:00Z","youAreHost":true,"sharedPlan":\(sharedPlan),
          "members":[{"id":"m1","displayName":"Roman","isHost":true,"isYou":true,"sharing":false,"position":null}]}}
        """
    }

    private let plan = """
    {"title":"Museums · Mon 5 Oct","setBy":"Ana","setAt":"2026-10-05T09:20:00Z",
     "plan":{"stops":[{"name":"Montreal Museum of Fine Arts","lat":45.4986,"lng":-73.5795},
                      {"name":"Mount Royal","lat":45.5048,"lng":-73.5878}]}}
    """

    private func opened(_ transport: FakeTransport) async -> TripModel {
        let model = TripModel(
            api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore()),
            watcher: FakeWatcher(),
            passes: MemoryPasses(["K7M2PQ4T": "pass-1"])
        )
        transport.enqueueSession()
        transport.enqueue(200, tripBody())
        await model.open(code: "K7M2PQ4T")
        return model
    }

    @Test func aPlanTheWholeTripCanSee() async {
        let transport = FakeTransport()
        let model = await opened(transport)
        #expect(model.trip?.sharedPlan == nil)

        transport.enqueue(200, tripBody(sharedPlan: plan))
        await model.sharePlan(title: "Museums · Mon 5 Oct", stops: [
            SharedPlanStop(name: "Montreal Museum of Fine Arts", lat: 45.4986, lng: -73.5795),
            SharedPlanStop(name: "Mount Royal", lat: 45.5048, lng: -73.5878),
        ])

        #expect(model.trip?.sharedPlan?.title == "Museums · Mon 5 Oct")
        #expect(model.trip?.sharedPlan?.plan.stops.count == 2)
        // Naming who changed the group's day is what makes a surprise change answerable.
        #expect(model.trip?.sharedPlan?.setBy == "Ana")
        #expect(transport.paths.last == "/v1/trips/K7M2PQ4T/plan")
        #expect(model.error == nil)
    }

    @Test func takingItBackOff() async {
        let transport = FakeTransport()
        let model = await opened(transport)
        transport.enqueue(200, tripBody(sharedPlan: plan))
        await model.sharePlan(title: "Museums", stops: [SharedPlanStop(name: "A", lat: 1, lng: 2)])

        transport.enqueue(200, tripBody())
        await model.unsharePlan()

        #expect(model.trip?.sharedPlan == nil)
        #expect(model.trip != nil)
    }

    @Test func nothingHappensWithoutATrip() async {
        let transport = FakeTransport()
        let model = TripModel(
            api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore()),
            watcher: FakeWatcher(),
            passes: MemoryPasses()
        )

        await model.sharePlan(title: "Museums", stops: [SharedPlanStop(name: "A", lat: 1, lng: 2)])

        #expect(transport.paths.isEmpty)
    }

    // A trip ended while someone was handing it a plan is still news, not a failed request.
    @Test func anEndedTripIsSaidSoHereToo() async {
        let transport = FakeTransport()
        let model = await opened(transport)

        transport.enqueue(410, #"{"error":{"code":"trip_ended","message":"This trip has ended."}}"#)
        await model.sharePlan(title: "Museums", stops: [SharedPlanStop(name: "A", lat: 1, lng: 2)])

        #expect(model.notice?.contains("ended") == true)
        #expect(model.trip == nil)
    }

    // What most people do: plan the day, then decide who is coming. One tap, not "start a trip,
    // find it, come back for the plan".
    @Test func startingATripAroundThePlan() async {
        let transport = FakeTransport()
        let model = TripModel(
            api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore()),
            watcher: FakeWatcher(),
            passes: MemoryPasses()
        )
        transport.enqueueSession()
        transport.enqueue(201, #"{"trip":{"code":"K7M2PQ4T","name":"Museums · Mon 5 Oct","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":true,"sharedPlan":null,"members":[]},"tripToken":"pass-1"}"#)
        transport.enqueue(200, tripBody(sharedPlan: plan))

        await model.createAround(title: "Museums · Mon 5 Oct", stops: [
            SharedPlanStop(name: "Montreal Museum of Fine Arts", lat: 45.4986, lng: -73.5795),
        ])

        // The trip is named after the plan, and already carries it: no second step.
        #expect(model.trip?.sharedPlan?.title == "Museums · Mon 5 Oct")
        // Created, then given the plan — in that order, before the trip list is refreshed.
        #expect(transport.paths.prefix(3) == ["/v1/session", "/v1/trips", "/v1/trips/K7M2PQ4T/plan"])
        #expect(model.error == nil)
    }

    // The one that matters, and the one that was in doubt: the trip ends while you are sitting
    // in it, and the panel has to say so without anybody tapping anything. Driven through the
    // refresh *loop* rather than by calling refresh() directly, because the loop is the part the
    // app actually runs.
    @Test func aTripEndingUnderYouIsAnnouncedByTheRefreshLoop() async throws {
        let transport = FakeTransport()
        let passes = MemoryPasses(["K7M2PQ4T": "pass-1"])
        let model = TripModel(
            api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore()),
            watcher: FakeWatcher(),
            passes: passes,
            refreshInterval: .milliseconds(20)
        )
        transport.enqueueSession()
        transport.enqueue(200, tripBody())
        await model.open(code: "K7M2PQ4T")
        #expect(model.trip != nil)

        // The host ends it. Nothing else happens — no tap, no reopen.
        transport.enqueue(410, #"{"error":{"code":"trip_ended","message":"This trip has ended."}}"#)

        var waited = 0
        while model.notice == nil, waited < 100 {
            try await Task.sleep(for: .milliseconds(20))
            waited += 1
        }

        #expect(model.notice?.contains("Lisbon weekend") == true)
        #expect(model.notice?.contains("ended") == true)
        #expect(model.trip == nil)
        #expect(model.error == nil)
        // The pass goes with the trip: there is nothing left to hold a place in.
        #expect(passes.pass(for: "K7M2PQ4T") == nil)
    }

    // The API sent `youAreHost: null` on every join, because the model returned by create()
    // carried no such attribute. Trip takes a plain Bool, so a member's app could not read
    // the trip it had just joined — this is the test that would have said so.
    @Test func aJoinedTripIsReadable() async {
        let transport = FakeTransport()
        let model = TripModel(
            api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore()),
            watcher: FakeWatcher(),
            passes: MemoryPasses()
        )
        transport.enqueueSession()
        transport.enqueue(201, #"{"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":false,"sharedPlan":null,"members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":false,"position":null}]},"tripToken":"pass-2"}"#)

        await model.join(code: "K7M2PQ4T", displayName: "Ana")

        #expect(model.trip?.code == "K7M2PQ4T")
        #expect(model.isMember)
        #expect(model.error == nil)
    }

    // Older responses have no sharedPlan at all; decoding must not fall over on them.
    @Test func aTripWithoutTheFieldStillDecodes() throws {
        let json = #"{"code":"K7M2PQ4T","name":"Lisbon","shareUrl":"https://x","expiresAt":"2099-01-01T00:00:00Z","youAreHost":true,"members":[]}"#
        let trip = try JSONDecoder().decode(Trip.self, from: Data(json.utf8))

        #expect(trip.sharedPlan == nil)
    }
}

@Suite("Being on somebody else's trip")
@MainActor
struct MemberViewTests {
    private let base = URL(string: "https://api.test")!

    private let sharedPlan = """
    {"title":"Museums · Mon 5 Oct","setBy":"Roman","setAt":"2026-10-08T09:20:00Z",
     "plan":{"stops":[{"name":"Museum","lat":45.4986,"lng":-73.5795,"arrive":"10:00","depart":"11:30"},
                      {"name":"Mount Royal","lat":45.5048,"lng":-73.5878,"arrive":"12:00","depart":"14:00"}]}}
    """

    private func tripBody(host: Bool, plan: String) -> String {
        """
        {"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T",
          "expiresAt":"2099-01-01T00:00:00Z","youAreHost":\(host),"sharedPlan":\(plan),
          "members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":false,"position":null}]}}
        """
    }

    private let routeBody = """
    {"stop":{"index":1,"name":"Mount Royal","lat":45.5048,"lng":-73.5878,"arrive":"12:00","depart":"14:00"},
     "minutes":14,"distanceMeters":1120,"encodedPolyline":null,"estimated":false}
    """

    private func model(_ transport: FakeTransport) -> TripModel {
        TripModel(
            api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore()),
            watcher: FakeWatcher(),
            passes: MemoryPasses(["K7M2PQ4T": "pass-1"])
        )
    }

    @Test func hostingIsNotJoining() async {
        let hostTransport = FakeTransport()
        let host = model(hostTransport)
        hostTransport.enqueueSession()
        hostTransport.enqueue(200, tripBody(host: true, plan: "null"))
        await host.open(code: "K7M2PQ4T")
        #expect(host.isMember == false)

        let guestTransport = FakeTransport()
        let guest = model(guestTransport)
        guestTransport.enqueueSession()
        guestTransport.enqueue(200, tripBody(host: false, plan: sharedPlan))
        await guest.open(code: "K7M2PQ4T")
        #expect(guest.isMember)
        #expect(guest.sharedStops.count == 2)
    }

    @Test func aMemberIsSentWhereTheGroupIs() async {
        let transport = FakeTransport()
        let trips = model(transport)
        transport.enqueueSession()
        transport.enqueue(200, tripBody(host: false, plan: sharedPlan))
        await trips.open(code: "K7M2PQ4T")

        transport.enqueue(200, routeBody)
        await trips.routeToStop(from: Coordinate(lat: 45.52, lng: -73.57), mode: .walk, localTime: "2026-10-08T12:30")

        #expect(trips.route?.stop.name == "Mount Royal")
        #expect(trips.route?.minutes == 14)
        #expect(transport.paths.last == "/v1/trips/K7M2PQ4T/me/route")
        #expect(trips.error == nil)
    }

    // Coordinates travel in the body, never the URL, and are never logged.
    @Test func wherePeopleAreStaysOutOfTheURL() async throws {
        let transport = FakeTransport()
        let trips = model(transport)
        transport.enqueueSession()
        transport.enqueue(200, tripBody(host: false, plan: sharedPlan))
        await trips.open(code: "K7M2PQ4T")

        transport.enqueue(200, routeBody)
        await trips.routeToStop(from: Coordinate(lat: 45.52, lng: -73.57), mode: .walk, localTime: "2026-10-08T12:30")

        let request = try #require(transport.requests.last)
        let url = try #require(request.url?.absoluteString)
        #expect(!url.contains("45.52"))
        let body = String(decoding: request.httpBody ?? Data(), as: UTF8.self)
        #expect(body.contains("45.52"))
    }

    // The host's plan is a loop from the host's doorstep: drawing it for a member would trace a
    // path they are not on, from a place they are not at.
    @Test func withoutGeometryTheLineIsStraightRatherThanTheHostsLoop() async {
        let transport = FakeTransport()
        let trips = model(transport)
        transport.enqueueSession()
        transport.enqueue(200, tripBody(host: false, plan: sharedPlan))
        await trips.open(code: "K7M2PQ4T")
        transport.enqueue(200, routeBody)

        let me = Coordinate(lat: 45.52, lng: -73.57)
        await trips.routeToStop(from: me, mode: .walk, localTime: "2026-10-08T12:30")

        let path = trips.routePath(from: me)
        #expect(path.count == 2)
        #expect(path.first == me)
        #expect(path.last == Coordinate(lat: 45.5048, lng: -73.5878))
    }

    @Test func nothingIsAskedWithoutAPlanOrAPosition() async {
        let transport = FakeTransport()
        let trips = model(transport)
        transport.enqueueSession()
        transport.enqueue(200, tripBody(host: false, plan: "null"))
        await trips.open(code: "K7M2PQ4T")
        let afterOpen = transport.paths.count

        await trips.routeToStop(from: Coordinate(lat: 45.52, lng: -73.57), mode: .walk, localTime: "2026-10-08T12:30")
        #expect(transport.paths.count == afterOpen)

        #expect(trips.route == nil)
    }

    private let here = Coordinate(lat: 45.52, lng: -73.57)

    /// A member with a plan and their way to it on screen.
    private func headed(_ transport: FakeTransport) async -> TripModel {
        let trips = model(transport)
        transport.enqueueSession()
        transport.enqueue(200, tripBody(host: false, plan: sharedPlan))
        await trips.open(code: "K7M2PQ4T")
        transport.enqueue(200, routeBody)
        await trips.routeToStop(from: here, mode: .walk, localTime: "2026-10-08T12:30")
        #expect(trips.route?.stop.name == "Mount Royal")
        return trips
    }

    // "Head for Mount Royal" stayed on screen after everyone had been told the plan was gone.
    @Test func aPlanTakenOffTheTripTakesTheWayThereWithIt() async {
        let removed = FakeTransport()
        let remover = await headed(removed)
        removed.enqueue(200, tripBody(host: false, plan: "null"))
        await remover.unsharePlan()
        #expect(remover.route == nil)
        #expect(remover.routePath(from: here).isEmpty)

        // Somebody else took it off: this phone hears it from the next refresh.
        let told = FakeTransport()
        let member = await headed(told)
        told.enqueue(200, tripBody(host: false, plan: "null"))
        await member.refresh()
        #expect(member.route == nil)

        // And asking again without a plan leaves it cleared.
        await member.routeToStop(from: here, mode: .walk, localTime: "2026-10-08T12:31")
        #expect(member.route == nil)
        #expect(member.error == nil)
    }

    @Test func aRefreshThatChangesNothingKeepsTheWayThere() async {
        let transport = FakeTransport()
        let trips = await headed(transport)
        transport.enqueue(200, tripBody(host: false, plan: sharedPlan))
        await trips.refresh()
        #expect(trips.route?.stop.name == "Mount Royal")
    }

    @Test func anotherPlanInItsPlaceStartsOver() async {
        let transport = FakeTransport()
        let trips = await headed(transport)
        let other = sharedPlan.replacingOccurrences(of: "2026-10-08T09:20:00Z", with: "2026-10-08T12:40:00Z")
            .replacingOccurrences(of: "Mount Royal", with: "Old Port")
        transport.enqueue(200, tripBody(host: false, plan: other))
        await trips.refresh()
        #expect(trips.route == nil)
    }

    @Test func anAnswerThatComesAfterThePlanIsGoneIsDropped() async {
        let scripted = FakeTransport()
        let gate = Gate()
        let trips = TripModel(
            api: APIClient(baseURL: base, transport: SlowRouteTransport(scripted: scripted, gate: gate), accountStore: InMemoryAccountTokenStore()),
            watcher: FakeWatcher(),
            passes: MemoryPasses(["K7M2PQ4T": "pass-1"])
        )
        scripted.enqueueSession()
        scripted.enqueue(200, tripBody(host: false, plan: sharedPlan))
        await trips.open(code: "K7M2PQ4T")

        scripted.enqueue(200, routeBody)
        let asking = Task { await trips.routeToStop(from: here, mode: .walk, localTime: "2026-10-08T12:30") }
        for _ in 0..<2000 {
            if await gate.waitingCount == 1 { break }
            await Task.yield()
        }
        #expect(trips.routing)
        scripted.enqueue(200, tripBody(host: false, plan: "null"))
        await trips.refresh()
        await gate.open()
        await asking.value

        #expect(trips.route == nil)
        #expect(!trips.routing)
    }

    @Test func leavingTakesTheWayThereOffTheMap() async {
        let trips = await headed(FakeTransport())
        trips.close()
        #expect(trips.route == nil)
    }

    // The trip is gone. The way to a stop fails first and says so; then the refresh closes the trip,
    // and the one sentence that explains it must not go with the route.
    @Test func aTripThatIsGoneSaysSoEvenAfterARouteFailedForIt() async {
        let transport = FakeTransport()
        let trips = await headed(transport)
        let gone = #"{"error":{"code":"trip_not_found","message":"That trip link is not valid any more."}}"#
        transport.enqueue(404, gone)
        await trips.routeToStop(0, from: here, mode: .walk, localTime: "2026-10-08T12:31")
        let said = trips.error
        #expect(said != nil)

        transport.enqueue(404, gone)
        await trips.refresh()
        #expect(trips.trip == nil)
        #expect(trips.error == said)
        #expect(!trips.canRetryRoute)
    }

    // Tapping stop 1 and hearing "can't reach Odyssey" must not turn into directions to whatever
    // stop the timetable says when they try again.
    @Test func tryingAgainAsksForTheSameStop() async throws {
        let transport = FakeTransport()
        let trips = await headed(transport)
        transport.enqueue(error: URLError(.notConnectedToInternet))
        await trips.routeToStop(0, from: here, mode: .drive, localTime: "2026-10-08T12:31")
        #expect(trips.error == "Can’t reach Odyssey. Check your connection.")
        #expect(trips.canRetryRoute)

        transport.enqueue(200, routeBody)
        await trips.retryRoute(from: here, mode: .drive, localTime: "2026-10-08T12:32")

        let body = try #require(transport.requests.last?.httpBody)
        let sent = try #require(JSONSerialization.jsonObject(with: body) as? [String: Any])
        #expect(sent["stopIndex"] as? Int == 0)
        #expect(sent["localTime"] as? String == "2026-10-08T12:32") // the stop is kept, the clock is not
        #expect(trips.error == nil)
        #expect(!trips.canRetryRoute)
    }

    @Test func theHostIsNeverRouted() async {
        let transport = FakeTransport()
        let trips = model(transport)
        transport.enqueueSession()
        transport.enqueue(200, tripBody(host: true, plan: sharedPlan))
        await trips.open(code: "K7M2PQ4T")
        let afterOpen = transport.paths.count

        await trips.routeToStop(from: Coordinate(lat: 45.52, lng: -73.57), mode: .walk, localTime: "2026-10-08T12:30")

        #expect(transport.paths.count == afterOpen)
        #expect(trips.route == nil)
    }
}

@Suite("Which sign-in buttons to show")
@MainActor
struct SignInProviderTests {
    private let base = URL(string: "https://api.test")!
    private let sessionWithGoogle = #"{"token":"anonymous","tokenType":"Bearer","expiresAt":"2099-01-01T00:00:00Z","signInProviders":["google"]}"#
    private let account = #"{"account":{"id":"u1","displayName":"Roman","email":null,"provider":"google"}}"#

    private func model(_ transport: FakeTransport, token: String?) -> TripModel {
        TripModel(
            api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore(token: token)),
            watcher: FakeWatcher(),
            passes: MemoryPasses()
        )
    }

    @Test func aSignedOutLaunchLearnsThemFromItsSession() async {
        let transport = FakeTransport()
        transport.enqueue(201, sessionWithGoogle)
        let model = model(transport, token: nil)

        await model.restore()

        #expect(model.providers == ["google"])
        #expect(!model.isSignedIn)
        #expect(transport.paths == ["/v1/session"])
    }

    // A launch that starts signed in never asks for a session by itself, and the provider list
    // comes with one. Signing out then showed "signing in is not set up" where it is.
    @Test func signingOutOfALaunchThatStartedSignedInStillOffersThem() async {
        let transport = FakeTransport()
        transport.enqueue(201, sessionWithGoogle)
        transport.enqueue(200, account)
        transport.enqueue(200, #"{"trips":[]}"#)
        let model = model(transport, token: "account-token")

        await model.restore()
        #expect(model.isSignedIn)
        #expect(model.providers == ["google"])
        #expect(transport.paths == ["/v1/session", "/v1/me", "/v1/trips"])

        await model.signOut()

        #expect(!model.isSignedIn)
        #expect(model.providers == ["google"])
    }

    @Test func aDeploymentWithNoSignInOffersNone() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        let model = model(transport, token: nil)

        await model.restore()

        #expect(model.providers.isEmpty)
    }
}

@Suite("Leaving a trip, and coming back")
@MainActor
struct LeavingTests {
    private let base = URL(string: "https://api.test")!

    private final class MemoryLeft: LeftTripStoring, @unchecked Sendable {
        private let lock = NSLock()
        private var stored: LeftTrip?
        func left() -> LeftTrip? { lock.withLock { stored } }
        func remember(_ trip: LeftTrip?) { lock.withLock { stored = trip } }
    }

    private let tripJSON = #"{"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":false,"sharedPlan":null,"members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":false,"position":null}]},"tripToken":"pass-2"}"#

    private func opened(_ transport: FakeTransport, _ memory: MemoryLeft, passes: MemoryPasses) async -> TripModel {
        let model = TripModel(
            api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore()),
            watcher: FakeWatcher(),
            passes: passes,
            leftTrips: memory
        )
        transport.enqueueSession()
        transport.enqueue(200, #"{"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":false,"sharedPlan":null,"members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":false,"position":null}]}}"#)
        await model.open(code: "K7M2PQ4T")
        return model
    }

    // The point of leaving: you get your own app back.
    @Test func leavingHandsTheAppBack() async {
        let transport = FakeTransport()
        let memory = MemoryLeft()
        let passes = MemoryPasses(["K7M2PQ4T": "pass-1"])
        let model = await opened(transport, memory, passes: passes)
        #expect(model.isMember)

        transport.enqueue(200, #"{"left":true}"#)
        await model.leave()

        #expect(model.trip == nil)
        #expect(model.isMember == false)
        #expect(model.route == nil)
        // The pass goes: the row and the position went with it on the server.
        #expect(passes.pass(for: "K7M2PQ4T") == nil)
    }

    @Test func whatYouLeftIsRememberedByName() async {
        let transport = FakeTransport()
        let memory = MemoryLeft()
        let model = await opened(transport, memory, passes: MemoryPasses(["K7M2PQ4T": "pass-1"]))

        transport.enqueue(200, #"{"left":true}"#)
        await model.leave()

        #expect(model.left?.code == "K7M2PQ4T")
        #expect(model.left?.name == "Lisbon weekend")
        // Across launches, not just this one.
        #expect(memory.left()?.code == "K7M2PQ4T")
    }

    @Test func rejoiningPutsYouBackAndClearsTheOffer() async {
        let transport = FakeTransport()
        let memory = MemoryLeft()
        let model = await opened(transport, memory, passes: MemoryPasses(["K7M2PQ4T": "pass-1"]))
        transport.enqueue(200, #"{"left":true}"#)
        await model.leave()

        transport.enqueue(201, tripJSON)
        await model.rejoin(displayName: "Ana")

        #expect(model.trip?.code == "K7M2PQ4T")
        #expect(model.left == nil)
        #expect(memory.left() == nil)
    }

    @Test func forgettingItIsAlsoAllowed() async {
        let transport = FakeTransport()
        let memory = MemoryLeft()
        let model = await opened(transport, memory, passes: MemoryPasses(["K7M2PQ4T": "pass-1"]))
        transport.enqueue(200, #"{"left":true}"#)
        await model.leave()

        model.forgetLeftTrip()

        #expect(model.left == nil)
        #expect(memory.left() == nil)
    }

    // A trip left on a previous launch is still offered: the memory is the point.
    @Test func theOfferSurvivesALaunch() {
        let memory = MemoryLeft()
        memory.remember(LeftTrip(code: "K7M2PQ4T", name: "Lisbon weekend"))

        let model = TripModel(
            api: APIClient(baseURL: base, transport: FakeTransport(), accountStore: InMemoryAccountTokenStore()),
            watcher: FakeWatcher(),
            passes: MemoryPasses(),
            leftTrips: memory
        )

        #expect(model.left?.name == "Lisbon weekend")
    }
}

@Suite("Getting out of the way")
@MainActor
struct TripExitsTests {
    private let base = URL(string: "https://api.test")!
    private let tripJSON = #"{"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":false,"sharedPlan":null,"members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":false,"position":null}]}}"#

    private func model(_ transport: FakeTransport, watcher: FakeWatcher = FakeWatcher(), passes: MemoryPasses = MemoryPasses(), token: String? = nil) -> TripModel {
        TripModel(
            api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore(token: token)),
            watcher: watcher,
            passes: passes
        )
    }

    // An invite opened on a phone that has no name for you yet. "Not now" has to be a real way
    // out: nothing was joined, so nothing is sent and nothing is left half-done.
    @Test func notNowOnAnInviteSendsNothing() async {
        let transport = FakeTransport()
        let trips = model(transport)

        await trips.open(code: "K7M2PQ4T")
        #expect(trips.joiningCode == "K7M2PQ4T")

        trips.cancelJoining()

        #expect(trips.joiningCode == nil)
        #expect(trips.trip == nil)
        #expect(transport.paths.isEmpty)
    }

    // Turning location off for Odyssey is the usual reason a position never arrives. The switch
    // flicking back to off with no word said reads as a bug, and "Try again" cannot fix it.
    @Test func aRefusedLocationSaysSoAndPointsAtSettings() async {
        let transport = FakeTransport()
        let watcher = FakeWatcher()
        let trips = model(transport, watcher: watcher, passes: MemoryPasses(["K7M2PQ4T": "pass-1"]))
        transport.enqueueSession()
        transport.enqueue(200, tripJSON)
        await trips.open(code: "K7M2PQ4T")
        #expect(trips.trip != nil)

        trips.startSharing()
        #expect(trips.sharing)

        transport.enqueue(200, tripJSON) // stopSharing erases what the server holds
        watcher.refuse()
        for _ in 0..<2000 where !trips.sharingBlocked { await Task.yield() }

        #expect(trips.sharingBlocked)
        #expect(!trips.sharing)
        #expect(trips.error?.contains("Settings") == true)

        // The trip keeps refreshing, and one that works must not wipe the way out.
        transport.enqueue(200, tripJSON)
        await trips.refresh()
        #expect(trips.error?.contains("Settings") == true)

        // Switching it on again starts clean.
        trips.startSharing()
        #expect(!trips.sharingBlocked)
        #expect(trips.error == nil)
        trips.stopWatching()
    }

    private func opened(_ transport: FakeTransport) async -> TripModel {
        let trips = model(transport, passes: MemoryPasses(["K7M2PQ4T": "pass-1"]))
        transport.enqueueSession()
        transport.enqueue(200, tripJSON)
        await trips.open(code: "K7M2PQ4T")
        return trips
    }

    @Test func switchingOffThatWorksTheSecondTimeTakesTheComplaintDown() async {
        let transport = FakeTransport()
        let trips = await opened(transport)
        transport.enqueue(error: URLError(.notConnectedToInternet))
        await trips.stopSharing()
        #expect(trips.error == "Can’t reach Odyssey. Check your connection.")

        transport.enqueue(200, tripJSON)
        await trips.stopSharing()
        #expect(trips.error == nil)
    }

    @Test func openingATripThatWorksTakesAnOlderComplaintDown() async {
        let transport = FakeTransport()
        let trips = await opened(transport)
        transport.enqueue(error: URLError(.notConnectedToInternet))
        await trips.sharePlan(title: "Museums", stops: [SharedPlanStop(name: "A", lat: 1, lng: 2)])
        #expect(trips.error != nil)

        transport.enqueue(200, tripJSON)
        await trips.open(code: "K7M2PQ4T")
        #expect(trips.error == nil)
    }

    // Offline at launch is not "this version has no sign-in", and must not say it is.
    @Test func anUnreachableAPIIsNotTheSameAsNoSignIn() async {
        let transport = FakeTransport()
        transport.enqueue(error: URLError(.notConnectedToInternet))
        let trips = model(transport)

        await trips.restore()

        #expect(trips.providersUnavailable)
        #expect(trips.providers.isEmpty)

        transport.enqueue(201, #"{"token":"anonymous","tokenType":"Bearer","expiresAt":"2099-01-01T00:00:00Z","signInProviders":["apple","google"]}"#)
        await trips.reloadProviders()

        #expect(!trips.providersUnavailable)
        #expect(trips.providers == ["apple", "google"])
    }

    @Test func deletingTheAccountSaysWhatWentAndSignsOut() async {
        let transport = FakeTransport()
        transport.enqueue(201, #"{"token":"anonymous","tokenType":"Bearer","expiresAt":"2099-01-01T00:00:00Z","signInProviders":["google"]}"#)
        transport.enqueue(200, #"{"account":{"id":"u1","displayName":"Roman","email":null,"provider":"google"}}"#)
        transport.enqueue(200, #"{"trips":[]}"#)
        let trips = model(transport, token: "account-token")
        await trips.restore()
        #expect(trips.isSignedIn)

        transport.enqueue(200, #"{"deleted":true}"#)
        await trips.deleteAccount()

        #expect(trips.error == nil)
        #expect(!trips.isSignedIn)
        #expect(trips.notice?.contains("account is deleted") == true)
        #expect(transport.paths.last == "/v1/me")
    }
}

@Suite("Starting a group trip from a plan someone sent")
@MainActor
struct PendingTripPlanTests {
    private let base = URL(string: "https://api.test")!
    private let stops = [SharedPlanStop(name: "Museu do Fado", lat: 38.7118, lng: -9.1264)]
    private let tripJSON = #"{"trip":{"code":"K7M2PQ4T","name":"Museums","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":true,"sharedPlan":null,"members":[{"id":"m1","displayName":"Roman","isHost":true,"isYou":true,"sharing":false,"position":null}]},"tripToken":"pass-1"}"#
    private let sharedJSON = #"{"trip":{"code":"K7M2PQ4T","name":"Museums","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":true,"sharedPlan":{"title":"Museums","setBy":"Roman","setAt":"2026-12-20T10:00:00Z","plan":{"stops":[{"name":"Museu do Fado","lat":38.7118,"lng":-9.1264}]}},"members":[{"id":"m1","displayName":"Roman","isHost":true,"isYou":true,"sharing":false,"position":null}]}}"#

    private func model(_ transport: FakeTransport) -> TripModel {
        TripModel(api: APIClient(baseURL: base, transport: transport, accountStore: InMemoryAccountTokenStore()), watcher: FakeWatcher(), passes: MemoryPasses())
    }

    // Signing in is a detour, not the end of the errand: the trip starts as soon as it is done.
    @Test func signingInFirstStillStartsTheTrip() async {
        let transport = FakeTransport()
        let trips = model(transport)

        await trips.startTrip(title: "Museums", stops: stops)
        #expect(trips.pendingPlan?.title == "Museums")
        #expect(transport.paths.isEmpty)

        transport.enqueueSession()
        transport.enqueue(200, #"{"token":"acct-1","expiresAt":"2099-01-01T00:00:00Z","account":{"id":"u1","displayName":"Roman","email":null,"provider":"google"}}"#)
        transport.enqueue(200, #"{"trips":[]}"#)
        transport.enqueue(201, tripJSON)
        transport.enqueue(200, sharedJSON)
        transport.enqueue(200, #"{"trips":[]}"#)
        await trips.signIn(provider: "google", idToken: "id-token", name: nil)

        #expect(trips.pendingPlan == nil)
        #expect(trips.trip?.sharedPlan?.title == "Museums")
        #expect(transport.paths.contains("/v1/trips/K7M2PQ4T/plan"))
    }

    // Closing the trip screen without signing in is changing your mind. A trip must not appear
    // out of nowhere the next time this person signs in for some other reason.
    @Test func closingTheTripScreenForgetsThePlan() async {
        let transport = FakeTransport()
        let trips = model(transport)

        await trips.startTrip(title: "Museums", stops: stops)
        trips.forgetPendingPlan()

        #expect(trips.pendingPlan == nil)
    }
}
