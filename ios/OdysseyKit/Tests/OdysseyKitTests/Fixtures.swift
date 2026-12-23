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
        hours: Hours = Fixtures.hours([("10:00", "18:00")]),
        knownFor: String? = "Impressionist collection and rooftop view",
        tryThis: [TryThis] = [TryThis(name: "Water Lilies room", source: .reviews)]
    ) -> Venue {
        Venue(
            id: id, name: name, kind: "Art museum", blurb: "Free entry after 16:00 today.",
            knownFor: knownFor, tryThis: tryThis,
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
    /// Where the tests' phone lives, unless a test says otherwise: the place `lisbon` is in.
    static let lisbonZone = TimeZone(identifier: "Europe/Lisbon")!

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
          "knownFor": "Impressionist collection and rooftop view",
          "tryThis": [ { "name": "Water Lilies room", "source": "reviews" } ],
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
    fileprivate var _planRequests: [PlanRequest] = []
    fileprivate var _legalETags: [String?] = []
    fileprivate var _planLinkRequests: [(title: String, plan: PlanLinkPlan)] = []

    var locationResults: Result<[LocationResult], Error> = .success([Fixtures.lisbon])
    var reverseResult: Result<LocationResult, Error> = .success(Fixtures.lisbon)
    /// When set, `reverseGeocode` suspends until the test opens it: the name comes late.
    var reverseGate: Gate?
    var contextResult: Result<ContextResponse, Error> = .success(
        ContextResponse(
            weather: Weather(temperatureC: 22, temperatureF: 71.6, condition: "Clear"),
            daylight: Daylight(sunrise: "07:21", sunset: "19:48", remainingMinutes: 328),
            timeZone: "Europe/Lisbon"
        )
    )
    /// When set, `context` suspends until the test opens it: weather and time zone come late.
    var contextGate: Gate?
    var searchResult: Result<VenueSearchResponse, Error> = .success(Fixtures.response())
    /// When set, `searchVenues` suspends until the test resumes it.
    var searchGate: Gate?
    /// `nil` answers every destination with a routed time derived from the mode.
    var travelResult: Result<TravelTimesResponse, Error>?
    /// Gates by mode, so one slow answer can be overtaken by a later request.
    var travelGates: [TravelMode: Gate] = [:]
    /// `nil` builds a plan that visits the requested stops in reverse order.
    var planResult: Result<DayPlan, Error>?
    var planGate: Gate?
    var legalResult: Result<LegalFetch, Error> = .success(.modified(LegalContent.bundled, etag: "W/\"bundled\""))
    var planLinkResult: Result<CreatedPlanLink, Error> = .success(CreatedPlanLink(
        id: "K7M2PQ4TXH", shareUrl: "https://odyssey.eugenebednik.com/p/K7M2PQ4TXH", expiresAt: "2099-01-01T00:00:00Z"
    ))

    var searchRequests: [VenueSearchRequest] { lock.withLock { _searchRequests } }
    var locationQueries: [String] { lock.withLock { _locationQueries } }
    var contextCalls: [String] { lock.withLock { _contextCalls } }
    var travelRequests: [TravelTimesRequest] { lock.withLock { _travelRequests } }

    func searchLocations(query: String) async throws -> [LocationResult] {
        lock.withLock { _locationQueries.append(query) }
        return try locationResults.get()
    }

    func reverseGeocode(_ coordinate: Coordinate) async throws -> LocationResult {
        let result = reverseResult
        if let reverseGate { await reverseGate.wait() }
        return try result.get()
    }

    func context(location: Coordinate, localTime: String) async throws -> ContextResponse {
        lock.withLock { _contextCalls.append(localTime) }
        let result = contextResult
        if let contextGate { await contextGate.wait() }
        return try result.get()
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

extension FakeAPI {
    var planRequests: [PlanRequest] { lock.withLock { _planRequests } }
    var planLinkRequests: [(title: String, plan: PlanLinkPlan)] { lock.withLock { _planLinkRequests } }

    func plan(_ request: PlanRequest) async throws -> PlanResult {
        lock.withLock { _planRequests.append(request) }
        let scripted = planResult
        if let planGate { await planGate.wait() }
        if let scripted { return PlanResult(plan: try scripted.get()) }
        return PlanResult(plan: Fixtures.plan(for: request))
    }

    /// Every `ifNoneMatch` the model sent, in order.
    var legalETags: [String?] { lock.withLock { _legalETags } }

    func legal(ifNoneMatch etag: String?) async throws -> LegalFetch {
        lock.withLock { _legalETags.append(etag) }
        return try legalResult.get()
    }

    func createPlanLink(title: String, plan: PlanLinkPlan) async throws -> CreatedPlanLink {
        lock.withLock { _planLinkRequests.append((title, plan)) }
        return try planLinkResult.get()
    }
}

extension Fixtures {
    /// A plausible answer: the requested stops in reverse order, 90 minutes each.
    static func plan(for request: PlanRequest, polyline: String? = nil) -> DayPlan {
        let ordered = Array(request.stops.reversed())
        let stops = ordered.enumerated().map { index, stop in
            PlanStop(
                id: stop.id, order: index + 1, name: stop.name, kind: stop.kind,
                location: Coordinate(lat: stop.lat, lng: stop.lng),
                // The API echoes back what it was given.
                address: stop.address, knownFor: stop.knownFor, tryThis: stop.tryThis ?? [],
                travelMinutes: 12, distanceMeters: 950,
                arrive: "10:12", depart: "11:42", dwellMinutes: 90, note: "Start here while it is quiet.",
                warning: index == 1 ? "Likely closed when you get there." : nil
            )
        }
        return DayPlan(
            headline: "Museums first while they are quiet.", mode: request.mode, date: String(request.localTime.prefix(10)),
            startTime: String(request.localTime.suffix(5)), endTime: "19:55", totalMinutes: 335, travelMinutes: 65,
            visitMinutes: 270, distanceMeters: 5200, stops: stops,
            returnLeg: PlanReturnLeg(travelMinutes: 14, distanceMeters: 1100, arrive: "19:55"),
            encodedPolyline: polyline, meta: PlanMeta(providers: .init(llm: "mock", routing: "estimate", orderedBy: "optimizer"))
        )
    }

    static func manyVenues(_ count: Int) -> [Venue] {
        (1...count).map { venue("v\($0)", name: "Venue \($0)") }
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

extension PlannerModel {
    /// A model on a phone whose clock reads `now`, in Lisbon unless a test says otherwise.
    convenience init(
        api: OdysseyAPI, locator: LocationProviding = FakeLocator(), preferences: PreferencesStoring = MemoryPreferences(),
        now: WallClock, deviceTimeZone: TimeZone = Fixtures.lisbonZone, defaultUnits: UnitSystem = .metric,
        defaultTimeFormat: TimeFormat = .h24, defaultTemperature: TemperatureUnit = .celsius,
        radiusDebounce: Duration = .zero, placeClockWait: Duration = PlannerModel.placeClockWait
    ) {
        self.init(
            api: api, locator: locator, preferences: preferences, now: now.date(in: deviceTimeZone)!, deviceTimeZone: deviceTimeZone,
            defaultUnits: defaultUnits, defaultTimeFormat: defaultTimeFormat, defaultTemperature: defaultTemperature,
            radiusDebounce: radiusDebounce, placeClockWait: placeClockWait
        )
    }

    /// The minute tick, given as what this phone's clock now reads.
    func tick(_ now: WallClock) async {
        await tick(now.date(in: deviceTimeZone)!, in: deviceTimeZone)
    }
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
    private var timeFormat: TimeFormat?
    private var temperature: TemperatureUnit?

    init(_ initial: Radius? = nil, mode: TravelMode? = nil, timeFormat: TimeFormat? = nil, temperature: TemperatureUnit? = nil) {
        stored = initial
        self.mode = mode
        self.timeFormat = timeFormat
        self.temperature = temperature
    }

    var savedTimeFormat: TimeFormat? { lock.withLock { timeFormat } }
    var savedTemperature: TemperatureUnit? { lock.withLock { temperature } }
    func loadTimeFormat() -> TimeFormat? { lock.withLock { timeFormat } }
    func saveTimeFormat(_ new: TimeFormat) { lock.withLock { timeFormat = new } }
    func loadTemperatureUnit() -> TemperatureUnit? { lock.withLock { temperature } }
    func saveTemperatureUnit(_ new: TemperatureUnit) { lock.withLock { temperature = new } }

    var savedMode: TravelMode? { lock.withLock { mode } }
    func loadTravelMode() -> TravelMode? { lock.withLock { mode } }
    func saveTravelMode(_ new: TravelMode) { lock.withLock { mode = new } }

    var saved: Radius? { lock.withLock { stored } }
    func loadRadius() -> Radius? { lock.withLock { stored } }
    func saveRadius(_ radius: Radius) { lock.withLock { stored = radius } }
}
