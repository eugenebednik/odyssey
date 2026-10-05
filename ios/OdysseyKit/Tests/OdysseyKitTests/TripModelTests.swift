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
            expiresAt: "2026-10-25T15:20:00Z", youAreHost: true,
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

@Suite("What the map is given")
struct TripMapTests {
    private func trip(_ members: [TripMember]) -> Trip {
        Trip(code: "K7M2PQ4T", name: "Lisbon", shareUrl: "https://x/t/K7M2PQ4T",
             expiresAt: "2026-10-25T15:20:00Z", youAreHost: true, members: members)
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
