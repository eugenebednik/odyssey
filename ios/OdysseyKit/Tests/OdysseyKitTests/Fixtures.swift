import Foundation
@testable import OdysseyKit

enum Fixtures {
    static func hours(
        _ windows: [(String, String)],
        status: HoursStatus = .open,
        alwaysOpen: Bool = false
    ) -> Hours {
        Hours(status: status, statusText: "", alwaysOpen: alwaysOpen, today: windows.map { HoursWindow(open: $0.0, close: $0.1) })
    }

    static func venue(
        _ id: String,
        name: String = "City Museum of Art",
        distance: Double = 450,
        walk: Int = 6,
        hours: Hours = Fixtures.hours([("10:00", "18:00")])
    ) -> Venue {
        Venue(
            id: id, name: name, kind: "Art museum", blurb: "Free entry after 16:00 today.",
            location: Coordinate(lat: 38.7139, lng: -9.1334), address: "R. Example 1, Lisboa",
            distanceMeters: distance, walkMinutes: walk, rating: 4.6, ratingCount: 1832, priceLevel: 2,
            hours: hours, googleMapsUrl: "https://maps.google.com/?cid=1", websiteUrl: nil
        )
    }

    static func response(_ venues: [Venue] = [venue("a"), venue("b", name: "Museum of Design")]) -> VenueSearchResponse {
        VenueSearchResponse(
            intent: Intent(key: "museums", label: "Museums · today"),
            summary: "Two museums nearby.",
            venues: venues,
            meta: SearchMeta(radiusMeters: 2000, candidatesChecked: 38, providers: SearchProviders(llm: "mock", places: "mock"))
        )
    }

    static let lisbon = LocationResult(label: "Alfama · Lisbon", lat: 38.7118, lng: -9.13)
    static let afternoon = WallClock(year: 2026, month: 9, day: 20, hour: 14, minute: 20)

    /// The venue-search example from docs/api-contract.md, verbatim.
    static let contractSearchJSON = """
    {
      "intent": { "key": "museums", "label": "Museums · today" },
      "summary": "Four museums within a 20-minute walk. The Museum of Design stays open late tonight.",
      "venues": [
        {
          "id": "ChIJ…",
          "name": "City Museum of Art",
          "kind": "Art museum",
          "blurb": "Free entry after 16:00 today. Allow 90 minutes.",
          "location": { "lat": 38.7139, "lng": -9.1334 },
          "address": "R. Example 1, Lisboa",
          "distanceMeters": 450,
          "walkMinutes": 6,
          "rating": 4.6,
          "ratingCount": 1832,
          "priceLevel": 2,
          "hours": {
            "status": "open",
            "statusText": "Open until 18:00",
            "alwaysOpen": false,
            "today": [ { "open": "10:00", "close": "18:00" } ]
          },
          "googleMapsUrl": "https://maps.google.com/?cid=…",
          "websiteUrl": null
        }
      ],
      "meta": { "radiusMeters": 2000, "candidatesChecked": 38, "providers": { "llm": "gemini", "places": "google" } }
    }
    """
}

// MARK: - Fakes

/// Scripted HTTP transport: pops one canned response per request and records what was sent.
final class FakeTransport: HTTPTransport, @unchecked Sendable {
    struct Reply {
        var status: Int
        var body: String
        var headers: [String: String] = [:]
    }

    private let lock = NSLock()
    private var queue: [Result<Reply, Error>] = []
    private var recorded: [URLRequest] = []

    var requests: [URLRequest] { lock.withLock { recorded } }
    var paths: [String] { requests.map { $0.url?.path ?? "" } }

    func enqueue(_ status: Int, _ body: String, headers: [String: String] = [:]) {
        lock.withLock { queue.append(.success(Reply(status: status, body: body, headers: headers))) }
    }

    func enqueue(error: Error) {
        lock.withLock { queue.append(.failure(error)) }
    }

    func enqueueSession(token: String = "tok-1", expiresAt: String = "2099-01-01T00:00:00Z") {
        enqueue(201, #"{"token":"\#(token)","tokenType":"Bearer","expiresAt":"\#(expiresAt)"}"#)
    }

    func send(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let next: Result<Reply, Error>? = lock.withLock {
            recorded.append(request)
            return queue.isEmpty ? nil : queue.removeFirst()
        }
        guard let next else { throw URLError(.resourceUnavailable) }
        let reply = try next.get()
        let response = HTTPURLResponse(url: request.url!, statusCode: reply.status, httpVersion: "HTTP/1.1", headerFields: reply.headers)!
        return (Data(reply.body.utf8), response)
    }
}

final class FakeAPI: OdysseyAPI, @unchecked Sendable {
    fileprivate let lock = NSLock()
    private var _searchRequests: [VenueSearchRequest] = []
    private var _locationQueries: [String] = []
    private var _contextCalls: [String] = []
    fileprivate var _travelRequests: [TravelTimesRequest] = []

    var locationResults: Result<[LocationResult], Error> = .success([Fixtures.lisbon])
    var reverseResult: Result<LocationResult, Error> = .success(Fixtures.lisbon)
    var contextResult: Result<ContextResponse, Error> = .success(
        ContextResponse(
            weather: Weather(temperatureC: 22, temperatureF: 71.6, condition: "Clear"),
            daylight: Daylight(sunrise: "07:21", sunset: "19:48", remainingMinutes: 328),
            timeZone: "Europe/Lisbon"
        )
    )
    var searchResult: Result<VenueSearchResponse, Error> = .success(Fixtures.response())
    /// When set, `searchVenues` suspends until the test resumes it.
    var searchGate: Gate?
    /// `nil` answers every destination with a routed time derived from the mode.
    var travelResult: Result<TravelTimesResponse, Error>?
    /// Gates by mode, so one slow answer can be overtaken by a later request.
    var travelGates: [TravelMode: Gate] = [:]

    var searchRequests: [VenueSearchRequest] { lock.withLock { _searchRequests } }
    var locationQueries: [String] { lock.withLock { _locationQueries } }
    var contextCalls: [String] { lock.withLock { _contextCalls } }
    var travelRequests: [TravelTimesRequest] { lock.withLock { _travelRequests } }

    func searchLocations(query: String) async throws -> [LocationResult] {
        lock.withLock { _locationQueries.append(query) }
        return try locationResults.get()
    }

    func reverseGeocode(_ coordinate: Coordinate) async throws -> LocationResult {
        try reverseResult.get()
    }

    func context(location: Coordinate, localTime: String) async throws -> ContextResponse {
        lock.withLock { _contextCalls.append(localTime) }
        return try contextResult.get()
    }

    func searchVenues(_ request: VenueSearchRequest) async throws -> VenueSearchResponse {
        lock.withLock { _searchRequests.append(request) }
        let result = searchResult
        if let searchGate { await searchGate.wait() }
        return try result.get()
    }
}

extension FakeAPI {
    func travelTimes(_ request: TravelTimesRequest) async throws -> TravelTimesResponse {
        lock.withLock { _travelRequests.append(request) }
        let scripted = travelResult
        if let gate = travelGates[request.mode] { await gate.wait() }
        if let scripted { return try scripted.get() }
        // Walking: 7 min / 520 m; driving: 3 min / 1400 m — distinct from the search estimate.
        return TravelTimesResponse(
            mode: request.mode, source: "google",
            results: request.destinations.map {
                TravelTime(id: $0.id, minutes: request.mode == .walk ? 7 : 3, distanceMeters: request.mode == .walk ? 520 : 1400, estimated: false)
            }
        )
    }
}

/// Lets a test hold an async call open and release it later.
actor Gate {
    private var waiters: [CheckedContinuation<Void, Never>] = []
    private var isOpen = false

    func wait() async {
        if isOpen { return }
        await withCheckedContinuation { waiters.append($0) }
    }

    func open() {
        isOpen = true
        waiters.forEach { $0.resume() }
        waiters.removeAll()
    }

    var waitingCount: Int { waiters.count }
}

struct FakeLocator: LocationProviding {
    var result: Result<Coordinate, LocationError> = .success(Coordinate(lat: 38.7118, lng: -9.13))

    func currentLocation() async throws -> Coordinate {
        try result.get()
    }
}

final class MemoryPreferences: PreferencesStoring, @unchecked Sendable {
    private let lock = NSLock()
    private var stored: Radius?
    private var mode: TravelMode?

    init(_ initial: Radius? = nil, mode: TravelMode? = nil) {
        stored = initial
        self.mode = mode
    }

    var savedMode: TravelMode? { lock.withLock { mode } }
    func loadTravelMode() -> TravelMode? { lock.withLock { mode } }
    func saveTravelMode(_ new: TravelMode) { lock.withLock { mode = new } }

    var saved: Radius? { lock.withLock { stored } }
    func loadRadius() -> Radius? { lock.withLock { stored } }
    func saveRadius(_ radius: Radius) { lock.withLock { stored = radius } }
}
