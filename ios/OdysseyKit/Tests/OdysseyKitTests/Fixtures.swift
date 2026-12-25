import Foundation
import Testing
@testable import OdysseyKit

// Shapes and values as the API sends them: taken from its answers with mock providers, on Wednesday,
// 23 December 2026. The website's tests/fixtures.ts holds the same ones.

enum Fixtures {
    static let date = "2026-12-23"
    /// 12:40 in New York, 17:40 in Lisbon.
    static let now = moment("2026-12-23T17:40:00Z")
    static let newYorkZone = "America/New_York"
    static let lisbonZone = "Europe/Lisbon"
    static let newYork = TimeZone(identifier: newYorkZone)!

    static func moment(_ text: String) -> Date { APIClient.parseISO8601(text)! }

    /// The API writes "neighbourhood · city".
    static let soho = LocationResult(label: "SoHo · New York", city: "New York", lat: 40.7233, lng: -74)
    static let lisbon = LocationResult(label: "Alfama · Lisbon", city: "Lisbon", lat: 38.7118, lng: -9.13)
    static let midtown = LocationResult(label: "Midtown · New York", city: "New York", lat: 40.758, lng: -73.985)
    static let springfields = [
        LocationResult(label: "Springfield", city: "Springfield", detail: "Illinois, United States", lat: 39.7817, lng: -89.6501),
        LocationResult(label: "Springfield", city: "Springfield", detail: "Missouri, United States", lat: 37.209, lng: -93.2923),
        LocationResult(label: "Springfield", city: "Springfield", detail: "Massachusetts, United States", lat: 42.1015, lng: -72.5898),
    ]

    static func windows(_ pairs: [(String, String)]) -> [HoursWindow] {
        pairs.map { HoursWindow(open: $0.0, close: $0.1) }
    }

    /// The same windows every day, but for the dates (a holiday) and the weekdays (1 = Monday) given.
    static func hours(
        _ pairs: [(String, String)] = [("10:00", "18:00")], status: HoursStatus? = nil,
        onDates: [String: [(String, String)]] = [:], onWeekdays: [Int: [(String, String)]] = [:]
    ) -> Hours {
        Hours(
            status: status ?? (pairs.isEmpty ? .closed : .open),
            statusText: pairs.first.map { "Open until \($0.1)" } ?? "Closed today", alwaysOpen: false, today: windows(pairs),
            week: (0..<7).map { offset in
                let day = CalendarDay.adding(offset, to: date)
                return DatedWindows(date: day, windows: windows(onDates[day] ?? onWeekdays[CalendarDay.weekday(of: day)] ?? pairs))
            },
            usual: (1...7).map { WeekdayWindows(weekday: $0, windows: windows(onWeekdays[$0] ?? pairs)) }
        )
    }

    /// What the API says about a place without opening hours, such as a park.
    static let unknownHours = Hours(status: .unknown, statusText: "Hours unknown", alwaysOpen: false, today: [])

    static func venue(
        _ id: String = "mock-city-museum-of-art", _ name: String = "City Museum of Art", kind: String = "Art museum",
        at location: Coordinate = Coordinate(lat: 40.727838, lng: -73.995807), distance: Double = 616, walk: Int = 8,
        address: String? = "Mock Street 19", hours: Hours = hours(), knownFor: String? = "Impressionist collection and rooftop view",
        tryThis: [TryThis] = [TryThis(name: "Water Lilies room", source: .reviews)], rated: Bool = true, website: String? = "https://example.com/art"
    ) -> Venue {
        Venue(
            id: id, name: name, kind: kind, blurb: "Impressionists on the top floor, and a quiet courtyard.", knownFor: knownFor,
            tryThis: tryThis, location: location, address: address, distanceMeters: distance, walkMinutes: walk,
            rating: rated ? 4.8 : nil, ratingCount: rated ? 5210 : nil, priceLevel: rated ? 2 : nil, hours: hours,
            googleMapsUrl: "https://maps.google.com/?cid=19", websiteUrl: website
        )
    }

    static let art = venue()
    static let design = venue(
        "mock-museum-of-design", "Museum of Design", kind: "Design & architecture", at: Coordinate(lat: 40.72483, lng: -74.011453),
        distance: 980, walk: 12, address: "Mock Street 17", hours: hours([("11:00", "20:00")]), knownFor: nil, tryThis: []
    )
    static let maritime = venue(
        "mock-maritime-museum", "Maritime Museum", kind: "History", at: Coordinate(lat: 40.716374, lng: -73.984176),
        distance: 1540, walk: 19, address: "Mock Street 16", hours: hours([("10:00", "17:00")])
    )
    static let market = venue(
        "mock-market-hall", "Market Hall", kind: "Food hall", at: Coordinate(lat: 40.726276, lng: -73.999308),
        distance: 336, walk: 4, address: "Mock Street 12", hours: hours([("08:00", "20:00")])
    )
    static let kitchen = venue(
        "mock-nordic-kitchen", "Nordic Kitchen", kind: "Restaurant", at: Coordinate(lat: 40.715206, lng: -73.987275),
        distance: 1400, walk: 18, address: "Mock Street 14", hours: hours([("17:00", "24:00")], status: .closed)
    )
    static let park = venue(
        "mock-riverside-park", "Riverside Park", kind: "Park", at: Coordinate(lat: 40.7205, lng: -73.991),
        distance: 820, walk: 10, address: nil, hours: unknownHours, rated: false, website: nil
    )

    static let museums = [maritime, art, design]
    static let lunch = [market, kitchen]

    static func response(_ venues: [Venue] = museums) -> VenueSearchResponse {
        VenueSearchResponse(
            intent: Intent(key: "museums", label: "Museums · today"), summary: "\(venues.count) places for museums nearby.", venues: venues,
            meta: SearchMeta(radiusMeters: 1850, candidatesChecked: 38, providers: SearchProviders(llm: "heuristic", places: "mock"))
        )
    }

    static func context(zone: String? = newYorkZone) -> ContextResponse {
        ContextResponse(
            weather: Weather(temperatureC: 8, temperatureF: 46.4, condition: "Clear"),
            daylight: Daylight(sunrise: "07:17", sunset: "16:32", remainingMinutes: 232), timeZone: zone
        )
    }

    /// Minutes the server allows without being told how long.
    static let defaultStay = 60

    /// Answers a plan request the way the server does, with ten minutes between any two places: it
    /// leaves later when the first place is not open yet, waits at the door, and cuts a stay at
    /// closing time.
    static func answer(_ request: PlanRequest, polyline: String? = nil) -> DayPlan {
        let walk = 10, meters = 800.0, byHand = request.keepOrder == true
        func window(_ hours: PlanStopHours) -> (open: Int, close: Int)? {
            guard let first = hours.today.first, let open = HoursLogic.minutes(first.open), let close = HoursLogic.minutes(first.close) else { return nil }
            return (open, close <= open ? close + 1440 : close)
        }
        let asked = HoursLogic.minutes(String(request.localTime.suffix(5))) ?? 0
        let start = max(asked, (window(request.stops[0].hours)?.open ?? 0) - walk)
        var at = start
        var stops: [PlanStop] = []
        for (index, stop) in request.stops.enumerated() {
            let open = window(stop.hours)
            let reached = at + walk
            let arrive = max(reached, open?.open ?? 0)
            let intended = stop.dwellMinutes ?? defaultStay
            let late = open.map { arrive >= $0.close } ?? false
            let stay = late ? intended : min(intended, open.map { $0.close - arrive } ?? intended)
            at = arrive + stay
            stops.append(PlanStop(
                id: stop.id, order: index + 1, name: stop.name, kind: stop.kind, location: Coordinate(lat: stop.lat, lng: stop.lng),
                address: stop.address, knownFor: stop.knownFor, tryThis: stop.tryThis ?? [], travelMinutes: walk, distanceMeters: meters,
                arrive: HoursLogic.clockText(arrive % 1440), depart: HoursLogic.clockText(at % 1440), waitMinutes: arrive - reached,
                dwellMinutes: stay, intendedMinutes: intended, note: byHand ? "" : "About \(stop.name).",
                warning: late ? "Likely closed when you get there." : nil
            ))
        }
        let end = at + walk
        return DayPlan(
            headline: byHand ? nil : "A loop through your picks, ordered to keep the road time short.", mode: request.mode,
            date: String(request.localTime.prefix(10)), startTime: HoursLogic.clockText(start), endTime: HoursLogic.clockText(end % 1440),
            endsNextDay: end >= 1440, totalMinutes: end - start, travelMinutes: walk * (stops.count + 1),
            visitMinutes: stops.map(\.dwellMinutes).reduce(0, +), waitMinutes: stops.map(\.waitMinutes).reduce(0, +),
            distanceMeters: meters * Double(stops.count + 1), stops: stops,
            returnLeg: PlanReturnLeg(travelMinutes: walk, distanceMeters: meters, arrive: HoursLogic.clockText(end % 1440)),
            encodedPolyline: polyline,
            meta: PlanMeta(providers: .init(llm: byHand ? nil : "heuristic", routing: "estimate", orderedBy: byHand ? "person" : "optimizer"))
        )
    }

    static let ana = Account(id: "account-ana", displayName: "Ana", email: "ana@example.com", provider: "apple")

    static func member(_ id: String = "member-ana", _ name: String = "Ana", host: Bool = true, you: Bool = true, at: Coordinate? = nil) -> TripMember {
        TripMember(
            id: id, displayName: name, isHost: host, isYou: you, sharing: at != nil,
            position: at.map { TripPosition(lat: $0.lat, lng: $0.lng, accuracyM: 12, at: "2026-12-23T17:40:00Z") }
        )
    }

    /// The moment that day is over in that zone.
    static func midnight(after day: String, _ zone: String) -> Date {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: zone)!
        let parts = CalendarDay.adding(1, to: day).split(separator: "-").map { Int($0)! }
        return calendar.date(from: DateComponents(year: parts[0], month: parts[1], day: parts[2]))!
    }

    static func trip(
        _ code: String = "K7M2PQ4T", name: String = "SoHo, Dec 23", host: Bool = true, plan: SharedPlan? = nil, members: [TripMember] = [member()]
    ) -> Trip {
        Trip(
            code: code, name: name, shareUrl: "https://odyssey.example/t/\(code)", expiresAt: "2027-01-22T17:40:00Z",
            youAreHost: host, sharedPlan: plan, members: members
        )
    }
}

// MARK: - HTTP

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

// MARK: - The API

extension APIError {
    static let broken = APIError(code: "upstream_failed", status: 502, message: "Venue search is unavailable.")
    static func tooMany(_ seconds: TimeInterval) -> APIError {
        APIError(code: "rate_limited", status: 429, message: "Too many requests.", retryAfter: seconds)
    }
    static func says(_ code: String, _ status: Int) -> APIError { APIError(code: code, status: status, message: "x") }
}

/// An answer that comes when the test says so, or never.
@MainActor
final class Later<Value: Sendable> {
    private var result: Result<Value, Error>?
    private var waiting: [UnsafeContinuation<Value, Error>] = []

    func resolve(_ value: Value) { finish(.success(value)) }
    func reject(_ error: Error) { finish(.failure(error)) }

    private func finish(_ next: Result<Value, Error>) {
        result = next
        for continuation in waiting { continuation.resume(with: next) }
        waiting = []
    }

    func value() async throws -> Value {
        if let result { return try result.get() }
        return try await withUnsafeThrowingContinuation { waiting.append($0) }
    }
}

/// One kind of request: what was asked, and the answers that differ from the usual one.
@MainActor
final class Endpoint<Request, Value: Sendable> {
    private(set) var asked: [Request] = []
    /// Used up one by one, before the usual answer.
    private var once: [@MainActor () async throws -> Value] = []
    var usual: @MainActor (Request) async throws -> Value

    init(_ usual: @escaping @MainActor (Request) async throws -> Value) {
        self.usual = usual
    }

    var count: Int { asked.count }
    var last: Request? { asked.last }

    func next(_ value: Value) { once.append { value } }
    func fail(_ error: Error) { once.append { throw error } }
    @discardableResult func wait() -> Later<Value> {
        let later = Later<Value>()
        once.append { try await later.value() }
        return later
    }
    /// From now on nothing is answered.
    func hang() {
        usual = { _ in try await Later<Value>().value() }
    }

    func answer(_ request: Request) async throws -> Value {
        asked.append(request)
        if !once.isEmpty { return try await once.removeFirst()() }
        return try await usual(request)
    }
}

struct PositionSent: Equatable {
    var code: String
    var pass: String
    var at: Coordinate
    var accuracy: Int?
}

struct TripAsked: Equatable {
    var name: String
    var lastDay: String
    var timeZone: String
}

/// About one of the people in a trip. Nil = about the day on it.
struct MemberAsked: Equatable {
    var code: String
    var pass: String
    var memberID: String?
    var reason: ReportReason?
    var blocked: Bool?
}

struct RouteAsked: Equatable {
    var origin: Coordinate
    var mode: TravelMode
    var localTime: String
    var stopIndex: Int?
}

@MainActor
final class FakeAPI: OdysseyAPI, TripAPI {
    /// What a search for these words finds; anything else finds the museums.
    var lists: [String: [Venue]] = ["museums": Fixtures.museums, "lunch": Fixtures.lunch, "parks": [Fixtures.park, Fixtures.art], "nothing": []]
    var places: [String: [LocationResult]] = ["soho": [Fixtures.soho], "lisbon": [Fixtures.lisbon], "springfield": Fixtures.springfields]
    var warmedUp = 0

    lazy var locations = Endpoint<String, [LocationResult]> { [unowned self] query in
        guard let found = places[query.lowercased()] else { throw APIError.says("location_not_found", 404) }
        return found
    }
    let names = Endpoint<Coordinate, LocationResult> { LocationResult(label: Fixtures.soho.label, city: Fixtures.soho.city, lat: $0.lat, lng: $0.lng) }
    let contexts = Endpoint<(at: Coordinate, localTime: String), ContextResponse> {
        Fixtures.context(zone: $0.at.lng > -20 ? Fixtures.lisbonZone : Fixtures.newYorkZone)
    }
    lazy var searches = Endpoint<VenueSearchRequest, VenueSearchResponse> { [unowned self] in Fixtures.response(lists[$0.query.lowercased()] ?? Fixtures.museums) }
    let travel = Endpoint<TravelTimesRequest, TravelTimesResponse> { request in
        TravelTimesResponse(mode: request.mode, source: "estimate", results: request.destinations.enumerated().map {
            TravelTime(id: $0.element.id, minutes: 5 + $0.offset, distanceMeters: 1000 + Double($0.offset), estimated: false)
        })
    }
    let plans = Endpoint<PlanRequest, DayPlan> { Fixtures.answer($0) }
    let pdfs = Endpoint<PlanPdfRequest, Data> { _ in Data("%PDF".utf8) }
    let madeLinks = Endpoint<(title: String, plan: TripPlan), CreatedPlanLink> { _ in
        CreatedPlanLink(id: "K7M2PQ4TXH", shareUrl: "https://odyssey.example/p/K7M2PQ4TXH", expiresAt: "2027-01-22T17:40:00Z")
    }
    let openedLinks = Endpoint<String, PlanLink> { _ in throw APIError.says("shared_plan_not_found", 404) }
    let legalTexts = Endpoint<String?, LegalFetch> { _ in .modified(LegalContent.bundled, etag: "W/\"bundled\"") }

    func warmUp() async { warmedUp += 1 }
    func searchLocations(query: String) async throws -> [LocationResult] { try await locations.answer(query) }
    func reverseGeocode(_ coordinate: Coordinate) async throws -> LocationResult { try await names.answer(coordinate) }
    func context(location: Coordinate, localTime: String) async throws -> ContextResponse { try await contexts.answer((location, localTime)) }
    func searchVenues(_ request: VenueSearchRequest) async throws -> VenueSearchResponse { try await searches.answer(request) }
    func travelTimes(_ request: TravelTimesRequest) async throws -> TravelTimesResponse { try await travel.answer(request) }
    func plan(_ request: PlanRequest) async throws -> DayPlan { try await plans.answer(request) }
    func planPdf(_ request: PlanPdfRequest) async throws -> Data { try await pdfs.answer(request) }
    func createPlanLink(title: String, plan: TripPlan) async throws -> CreatedPlanLink { try await madeLinks.answer((title, plan)) }
    func planLink(id: String) async throws -> PlanLink { try await openedLinks.answer(id) }
    func legal(ifNoneMatch etag: String?) async throws -> LegalFetch { try await legalTexts.answer(etag) }

    // Accounts and trips. `trip` is the one trip there is, as the server has it; answers carry it.
    // `second` is there for whoever is in two.

    var isSignedIn = false
    var signInProviders: [String] = []
    var trip = Fixtures.trip()
    var second: Trip?
    let providersAsked = Endpoint<Void, [String]> { ["apple", "google"] }
    let signIns = Endpoint<(provider: String, idToken: String, name: String?), Account> { _ in Fixtures.ana }
    let accounts = Endpoint<Void, Account> { Fixtures.ana }
    /// Whether Apple has to be asked before the account is deleted. Nil = an older server.
    var confirmsWithApple: Bool?
    /// With the passes that were sent along. False = Odyssey may still be on the list at Apple.
    let deletions = Endpoint<[String], Bool> { _ in true }
    private(set) var confirmations: [AppleConfirmation?] = []
    lazy var created = Endpoint<TripAsked, TripResponse> { [unowned self] asked in
        if trip.lastDay != nil { end(on: asked.lastDay, asked.timeZone) }
        return TripResponse(trip: trip, tripToken: "pass-host")
    }
    let mine = Endpoint<Void, [Trip]> { [] }
    lazy var joins = Endpoint<(code: String, name: String), TripResponse> { [unowned self] _ in TripResponse(trip: trip, tripToken: "pass-joined") }
    let openness = Endpoint<String, Bool> { _ in true }
    lazy var tripsRead = Endpoint<(code: String, pass: String), Trip> { [unowned self] asked in held(asked.code) }
    lazy var positions = Endpoint<PositionSent, Trip> { [unowned self] sent in
        put(sent.at, in: sent.code)
        return held(sent.code)
    }
    lazy var stops = Endpoint<(code: String, pass: String), Trip> { [unowned self] asked in
        put(nil, in: asked.code)
        return held(asked.code)
    }
    /// Whoever sent it is not the host, so nothing of it is in the answer.
    lazy var reports = Endpoint<MemberAsked, Trip> { [unowned self] _ in trip }
    lazy var dismissals = Endpoint<MemberAsked, Trip> { [unowned self] asked in
        if let id = asked.memberID { change(id) { $0.reports = [] } } else { trip.sharedPlan?.reports = [] }
        return trip
    }
    lazy var blocks = Endpoint<MemberAsked, Trip> { [unowned self] asked in
        change(asked.memberID) {
            if asked.blocked == true { $0 = $0.offTheMap }
            $0.blocked = asked.blocked
        }
        return trip
    }
    lazy var removals = Endpoint<MemberAsked, Trip> { [unowned self] asked in
        trip.members.removeAll { $0.id == asked.memberID }
        trip.inviteOpen = false
        return trip
    }
    lazy var reopenings = Endpoint<(code: String, pass: String), Trip> { [unowned self] _ in
        trip.inviteOpen = true
        return trip
    }
    /// Something about one of them, as the server has it.
    func change(_ id: String?, _ change: (inout TripMember) -> Void) {
        for index in trip.members.indices where trip.members[index].id == id { change(&trip.members[index]) }
    }

    private func held(_ code: String) -> Trip { second.flatMap { $0.code == code ? $0 : nil } ?? trip }
    let leaves = Endpoint<(code: String, pass: String), Bool> { _ in true }
    let ends = Endpoint<(code: String, pass: String), Bool> { _ in true }
    lazy var lastDays = Endpoint<(lastDay: String, timeZone: String), Trip> { [unowned self] sent in
        end(on: sent.lastDay, sent.timeZone)
        return trip
    }
    lazy var shared = Endpoint<(title: String, plan: TripPlan), Trip> { [unowned self] sent in
        setPlan(sent.plan, title: sent.title)
        // A later day moves the last one.
        if let lastDay = trip.lastDay, let date = sent.plan.date, date > lastDay { end(on: date, sent.plan.timeZone ?? "UTC") }
        return trip
    }
    /// Which trips a day was sent to.
    private(set) var sharedIn: [String] = []
    lazy var unshared = Endpoint<Void, Trip> { [unowned self] in
        setPlan(nil)
        return trip
    }
    lazy var routes = Endpoint<RouteAsked, MemberRoute> { [unowned self] asked in
        let index = asked.stopIndex ?? 0
        guard let stop = trip.sharedPlan?.plan.stops[index] else { throw APIError.says("no_shared_plan", 404) }
        return Self.route(to: stop, index)
    }

    static func route(to stop: TripStop, _ index: Int, minutes: Int = 12, polyline: String? = nil) -> MemberRoute {
        MemberRoute(
            stop: .init(index: index, name: stop.name, lat: stop.lat, lng: stop.lng, arrive: stop.arrive, depart: stop.depart),
            minutes: minutes, distanceMeters: 950, encodedPolyline: polyline, estimated: false
        )
    }

    /// A new pass, in the next answer that carries the trip.
    var newPass: String?
    /// What the clock of the server says. Nil = an answer does not say.
    var clock: (() -> Date)?

    private func answer(_ trip: Trip) -> TripAnswer {
        defer { newPass = nil }
        return TripAnswer(trip: timed(trip), tripToken: newPass)
    }

    /// The trip as the server sends it at this moment, for an answer that arrives later.
    var answered: Trip { timed(trip) }

    /// As the server sends it at that moment: over or not, and then with nobody on the map. An answer
    /// that was given before keeps the time it was given at.
    private func timed(_ trip: Trip) -> Trip {
        guard let clock, trip.now == nil else { return trip }
        var trip = trip
        trip.now = clock()
        trip.over = trip.endsAt.map { clock() >= $0 } ?? false
        if trip.over == true { trip.members = trip.members.map(\.offTheMap) }
        return trip
    }

    /// The end of that day, by the clock there.
    func end(on lastDay: String, _ timeZone: String) {
        trip.lastDay = lastDay
        trip.timeZone = timeZone
        trip.endsAt = Fixtures.midnight(after: lastDay, timeZone)
    }

    /// Puts this phone's person somewhere on the server's map, or takes them off it.
    func put(_ at: Coordinate?, in code: String? = nil) {
        func put(_ members: [TripMember]) -> [TripMember] {
            members.map { $0.isYou ? Fixtures.member($0.id, $0.displayName, host: $0.isHost, at: at) : $0 }
        }
        if var other = second, other.code == code {
            other.members = put(other.members)
            second = other
        } else {
            trip.members = put(trip.members)
        }
    }

    /// The same, sent at another moment than the usual one.
    func change(positionAt moment: String, _ at: Coordinate) {
        trip.members = trip.members.map {
            $0.isYou ? TripMember(
                id: $0.id, displayName: $0.displayName, isHost: $0.isHost, isYou: true, sharing: true,
                position: TripPosition(lat: at.lat, lng: at.lng, accuracyM: 12, at: moment)
            ) : $0
        }
    }

    private var plansSet = 0
    func setPlan(_ plan: TripPlan?, title: String = "SoHo, Dec 23", by: String = "Ana") {
        plansSet += 1
        let next = plan.map { SharedPlan(title: title, setBy: by, setAt: "2026-12-23T17:40:0\(plansSet)Z", plan: $0) }
        trip = Trip(
            code: trip.code, name: trip.name, shareUrl: trip.shareUrl, expiresAt: trip.expiresAt, lastDay: trip.lastDay, timeZone: trip.timeZone,
            endsAt: trip.endsAt, youAreHost: trip.youAreHost, inviteOpen: trip.inviteOpen, sharedPlan: next, members: trip.members
        )
    }

    func loadSignInProviders() async throws -> [String] {
        signInProviders = try await providersAsked.answer(())
        return signInProviders
    }
    func signIn(provider: String, idToken: String, name: String?) async throws -> SignedIn {
        let account = try await signIns.answer((provider, idToken, name))
        isSignedIn = true
        return SignedIn(account: account, confirmsWithApple: confirmsWithApple)
    }
    func signOut() async { isSignedIn = false }
    func me() async throws -> SignedIn { SignedIn(account: try await accounts.answer(()), confirmsWithApple: confirmsWithApple) }
    func deleteAccount(passes: [String], apple: AppleConfirmation?) async throws -> Bool {
        confirmations.append(apple)
        let ended = try await deletions.answer(passes.sorted())
        isSignedIn = false
        return ended
    }
    func createTrip(name: String, lastDay: String, timeZone: String) async throws -> TripResponse {
        let answer = try await created.answer(TripAsked(name: name, lastDay: lastDay, timeZone: timeZone))
        return TripResponse(trip: timed(answer.trip), tripToken: answer.tripToken)
    }
    func myTrips() async throws -> [Trip] { try await mine.answer(()).map(timed) }
    func joinTrip(code: String, displayName: String) async throws -> TripResponse {
        let answer = try await joins.answer((code, displayName))
        return TripResponse(trip: timed(answer.trip), tripToken: answer.tripToken)
    }
    func tripIsOpen(code: String) async throws -> Bool { try await openness.answer(code) }
    func trip(code: String, pass: String) async throws -> TripAnswer { answer(try await tripsRead.answer((code, pass))) }
    func putPosition(code: String, pass: String, lat: Double, lng: Double, accuracyM: Int?) async throws -> TripAnswer {
        answer(try await positions.answer(PositionSent(code: code, pass: pass, at: Coordinate(lat: lat, lng: lng), accuracy: accuracyM)))
    }
    func stopSharing(code: String, pass: String) async throws -> TripAnswer { answer(try await stops.answer((code, pass))) }
    func leaveTrip(code: String, pass: String) async throws { _ = try await leaves.answer((code, pass)) }
    func endTrip(code: String, pass: String) async throws { _ = try await ends.answer((code, pass)) }
    func changeLastDay(code: String, pass: String, lastDay: String, timeZone: String) async throws -> TripAnswer {
        answer(try await lastDays.answer((lastDay, timeZone)))
    }
    func sharePlan(code: String, pass: String, title: String, plan: TripPlan) async throws -> TripAnswer {
        sharedIn.append(code)
        return answer(try await shared.answer((title, plan)))
    }
    func unsharePlan(code: String, pass: String) async throws -> TripAnswer { answer(try await unshared.answer(())) }
    func report(code: String, pass: String, memberID: String?, reason: ReportReason) async throws -> TripAnswer {
        answer(try await reports.answer(MemberAsked(code: code, pass: pass, memberID: memberID, reason: reason)))
    }
    func dismissReports(code: String, pass: String, memberID: String?) async throws -> TripAnswer {
        answer(try await dismissals.answer(MemberAsked(code: code, pass: pass, memberID: memberID)))
    }
    func setBlocked(code: String, pass: String, memberID: String, blocked: Bool) async throws -> TripAnswer {
        answer(try await blocks.answer(MemberAsked(code: code, pass: pass, memberID: memberID, blocked: blocked)))
    }
    func removeMember(code: String, pass: String, memberID: String) async throws -> TripAnswer {
        answer(try await removals.answer(MemberAsked(code: code, pass: pass, memberID: memberID)))
    }
    func openInvite(code: String, pass: String) async throws -> TripAnswer { answer(try await reopenings.answer((code, pass))) }
    func memberRoute(code: String, pass: String, origin: Coordinate, mode: TravelMode, localTime: String, stopIndex: Int?) async throws -> MemberRoute {
        try await routes.answer(RouteAsked(origin: origin, mode: mode, localTime: localTime, stopIndex: stopIndex))
    }
}

// MARK: - The phone

/// Lets every answer that is ready arrive.
@MainActor
func settle() async {
    for _ in 0..<60 { await Task.yield() }
}

/// A clock that moves when the test says so.
@MainActor
final class FakeTimers: Timers {
    private struct Entry {
        var id: Int
        var due: Date
        var interval: TimeInterval?
        var run: @MainActor () -> Void
    }

    var now: Date
    private var entries: [Entry] = []
    private var lastID = 0
    var running: Int { entries.count }

    init(now: Date = Fixtures.now) {
        self.now = now
    }

    private func add(_ delay: Duration, repeats: Bool, _ run: @escaping @MainActor () -> Void) -> Waiting {
        lastID += 1
        let id = lastID
        entries.append(Entry(id: id, due: now.addingTimeInterval(delay.seconds), interval: repeats ? delay.seconds : nil, run: run))
        return Waiting { [weak self] in self?.entries.removeAll { $0.id == id } }
    }

    func after(_ delay: Duration, _ run: @escaping @MainActor () -> Void) -> Waiting { add(delay, repeats: false, run) }
    func every(_ interval: Duration, _ run: @escaping @MainActor () -> Void) -> Waiting { add(interval, repeats: true, run) }

    /// Time goes by, and everything that was waiting for it happens.
    func advance(_ time: Duration) async {
        let end = now.addingTimeInterval(time.seconds)
        await settle()
        while let next = entries.filter({ $0.due <= end.addingTimeInterval(0.0001) }).min(by: { ($0.due, $0.id) < ($1.due, $1.id) }) {
            now = max(now, next.due)
            if let interval = next.interval, let index = entries.firstIndex(where: { $0.id == next.id }) {
                entries[index].due = next.due.addingTimeInterval(interval)
            } else {
                entries.removeAll { $0.id == next.id }
            }
            next.run()
            await settle()
        }
        now = max(now, end)
        await settle()
    }
}

extension Duration {
    var seconds: TimeInterval { TimeInterval(components.seconds) + TimeInterval(components.attoseconds) / 1e18 }
}

@MainActor
final class FakeLocation: DeviceLocation {
    nonisolated static let here = Coordinate(lat: Fixtures.soho.lat, lng: Fixtures.soho.lng)

    private(set) var permission: LocationPermission
    private var permissionListeners: [@MainActor (LocationPermission) -> Void] = []
    private var watches: [Int: (onFix: @MainActor (DeviceFix) -> Void, onError: @MainActor (LocationError) -> Void)] = [:]
    private var lastWatch = 0
    private(set) var stopped = 0
    let fixes = Endpoint<Void, Coordinate> { FakeLocation.here }

    init(_ permission: LocationPermission = .prompt) {
        self.permission = permission
    }

    var isWatched: Bool { !watches.isEmpty }

    func watchPermission(_ onState: @escaping @MainActor (LocationPermission) -> Void) {
        permissionListeners.append(onState)
        onState(permission)
    }

    func currentPosition() async throws -> Coordinate { try await fixes.answer(()) }

    func watch(onFix: @escaping @MainActor (DeviceFix) -> Void, onError: @escaping @MainActor (LocationError) -> Void) -> LocationWatch {
        lastWatch += 1
        let id = lastWatch
        watches[id] = (onFix, onError)
        return LocationWatch { [weak self] in
            self?.watches[id] = nil
            self?.stopped += 1
        }
    }

    /// The person answers the question, or changes it in Settings.
    func answer(_ state: LocationPermission) {
        permission = state
        for listener in permissionListeners { listener(state) }
    }
    func move(to at: Coordinate, accuracy: Int? = 12) {
        for watch in Array(watches.values) { watch.onFix(DeviceFix(at, accuracy: accuracy)) }
    }
    func fail(_ error: LocationError) {
        for watch in Array(watches.values) { watch.onError(error) }
    }
}

@MainActor
final class MemoryPreferences: PreferencesStoring {
    var stored: Preferences
    init(_ stored: Preferences = Preferences()) { self.stored = stored }
    func load() -> Preferences { stored }
    func save(_ preferences: Preferences) { stored = preferences }
}

extension Coordinate {
    /// So many metres away.
    func offset(east: Double = 0, north: Double = 0) -> Coordinate {
        let perDegree = Coordinate(lat: 0, lng: 0).distance(to: Coordinate(lat: 1, lng: 0))
        return Coordinate(lat: lat + north / perDegree, lng: lng + east / (perDegree * cos(lat * .pi / 180)))
    }
}

extension When {
    static func local(_ text: String) -> When { .at(WallClock(string: text)!) }
}

// MARK: - The planner on a phone

/// A planner on a phone in New York at 12:40, and everything around it.
@MainActor
final class Rig {
    let api = FakeAPI()
    let timers: FakeTimers
    let location: FakeLocation
    let store: MemoryDayStore
    let preferences: MemoryPreferences
    let trail = MemoryTrail()
    let planner: PlannerModel

    init(
        permission: LocationPermission = .prompt, zone: TimeZone = Fixtures.newYork, locale: String = "en_US",
        preferences: Preferences = Preferences(), store: MemoryDayStore = MemoryDayStore(), now: Date = Fixtures.now, run: Int = 1
    ) {
        timers = FakeTimers(now: now)
        location = FakeLocation(permission)
        self.store = store
        self.preferences = MemoryPreferences(preferences)
        planner = PlannerModel(
            api: api, location: location, trail: trail, timers: timers, preferences: self.preferences, dayStore: store,
            locale: Locale(identifier: locale), deviceTimeZone: zone, run: run
        )
        planner.start()
    }

    /// SoHo is known, and "museums" have been looked for.
    static func withList(
        permission: LocationPermission = .prompt, words: String = "museums", place: LocationResult = Fixtures.soho,
        store: MemoryDayStore = MemoryDayStore(), now: Date = Fixtures.now
    ) async -> Rig {
        let rig = Rig(permission: permission, store: store, now: now)
        rig.planner.setPlace(place)
        await settle()
        rig.planner.say(words)
        await settle()
        return rig
    }

    /// A finished day of the art museum, the design museum and the market.
    static func withDay(
        _ venues: [Venue] = [Fixtures.art, Fixtures.design, Fixtures.market], permission: LocationPermission = .prompt,
        store: MemoryDayStore = MemoryDayStore(), now: Date = Fixtures.now
    ) async -> Rig {
        let rig = await withList(permission: permission, store: store, now: now)
        rig.pick(venues)
        rig.planner.openDay()
        await settle()
        return rig
    }

    func pick(_ venues: [Venue]) { for venue in venues { planner.togglePick(venue) } }
    func pick(_ venues: Venue...) { pick(venues) }

    /// The clock moves on, and the planner notices.
    func pass(minutes: Double) {
        timers.now = timers.now.addingTimeInterval(minutes * 60)
        planner.tick()
    }

    var pickNames: [String] { planner.picks.map(\.name) }
    var stopNames: [String] { planner.stopRows.map(\.stop.name) }
    var lastPlan: PlanRequest { api.plans.last! }
    /// Which screens lie behind the one on screen, the present one last.
    var steps: [String] {
        trail.entries.map { "\($0.screen)\($0.screen == .pick ? "\($0.n)" : "")\($0.open || $0.edit ? "+" : "")\($0.sheet.map { ":\($0)" } ?? "")" }
    }
    /// What is in the phone's storage.
    var stored: StoredDay? { store.data.flatMap(StoredDay.parse) }
    var storedText: String { store.data.map { String(decoding: $0, as: UTF8.self) } ?? "" }

    /// The app is opened again, some time later.
    func reopen(permission: LocationPermission = .prompt, now: Date? = nil) -> Rig {
        Rig(permission: permission, store: store, now: now ?? timers.now, run: 2)
    }
}
