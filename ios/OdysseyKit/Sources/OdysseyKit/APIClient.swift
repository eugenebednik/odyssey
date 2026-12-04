import Foundation

// MARK: - Errors

public enum APIError: Error, Equatable, Sendable {
    case unauthenticated(message: String)
    case tokenExpired(message: String)
    case validation(message: String, details: [String: [String]])
    case notFound(code: String, message: String)
    /// The trip is gone and you were in it: the host ended it early.
    case tripEnded(message: String)
    case rateLimited(retryAfter: TimeInterval?, message: String)
    case upstream(message: String)
    case server(status: Int, code: String, message: String)
    case transport(message: String)
    case decoding(message: String)

    /// Short copy that is safe to show in the UI.
    public var userMessage: String {
        switch self {
        case .unauthenticated, .tokenExpired:
            return "Your session expired. Please try again."
        case .validation(let message, let details):
            return details.values.first?.first ?? message
        case .notFound(let code, let message):
            return code == "location_not_found" ? "I couldn’t find that place. Try a city or neighbourhood." : message
        case .tripEnded(let message):
            return message
        case .rateLimited(let retryAfter, _):
            if let retryAfter, retryAfter > 0 { return "Too many requests — try again in \(Int(retryAfter.rounded(.up)))s." }
            return "Too many requests — try again in a moment."
        case .upstream:
            return "The venue service is unavailable right now. Try again shortly."
        case .server:
            return "Something went wrong on our side. Try again."
        case .transport:
            return "Can’t reach Odyssey. Check your connection."
        case .decoding:
            return "Odyssey sent something I couldn’t read."
        }
    }
}

// MARK: - Transport

/// The seam tests use to replace the network.
public protocol HTTPTransport: Sendable {
    func send(_ request: URLRequest) async throws -> (Data, HTTPURLResponse)
}

public struct URLSessionTransport: HTTPTransport {
    private let session: URLSession

    /// Ephemeral by default: no cookies, no disk cache — the app keeps no user data.
    public init(session: URLSession? = nil) {
        if let session {
            self.session = session
        } else {
            let configuration = URLSessionConfiguration.ephemeral
            configuration.timeoutIntervalForRequest = 30
            configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
            self.session = URLSession(configuration: configuration)
        }
    }

    public func send(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else {
            throw URLError(.badServerResponse)
        }
        return (data, http)
    }
}

// MARK: - API surface

/// What the planner needs from the backend; `APIClient` in production, fakes in tests.
public protocol OdysseyAPI: Sendable {
    func searchLocations(query: String) async throws -> [LocationResult]
    func reverseGeocode(_ coordinate: Coordinate) async throws -> LocationResult
    func context(location: Coordinate, localTime: String) async throws -> ContextResponse
    func searchVenues(_ request: VenueSearchRequest) async throws -> VenueSearchResponse
    func travelTimes(_ request: TravelTimesRequest) async throws -> TravelTimesResponse
    func plan(_ request: PlanRequest) async throws -> PlanResult
    /// `planJSON` is the /v1/plans response exactly as received.
    func planPDF(units: UnitSystem, timeFormat: TimeFormat, locationLabel: String, planJSON: Data, fallbackDate: String) async throws -> PlanPDF
    /// Public endpoint: no session, no token.
    func legal(ifNoneMatch etag: String?) async throws -> LegalFetch
}

// MARK: - Client

public actor APIClient: OdysseyAPI {
    public static let defaultBaseURL = URL(string: "http://localhost:8080")!

    /// Refresh this long before `expiresAt` so a request never leaves with a dying token.
    static let expiryLeeway: TimeInterval = 30

    private let baseURL: URL
    private let transport: HTTPTransport
    private let now: @Sendable () -> Date

    // The anonymous session token lives in memory only — never on disk.
    private var session: Session?
    private var sessionTask: Task<Session, Error>?

    /// Set while signed in, and kept in the keychain so an account survives a relaunch.
    private var accountToken: String?
    private let accountStore: AccountTokenStoring

    /// Which sign-in providers this deployment can use, learned from the session response.
    /// Empty until the first session — the honest answer, and better than offering a button
    /// that can only fail.
    private var providers: [String] = []
    /// Whether a session response has been read yet: only that says which providers exist.
    private var providersKnown = false

    public init(
        baseURL: URL = APIClient.defaultBaseURL,
        transport: HTTPTransport = URLSessionTransport(),
        now: @escaping @Sendable () -> Date = { Date() },
        accountStore: AccountTokenStoring = KeychainAccountTokenStore()
    ) {
        self.baseURL = baseURL
        self.transport = transport
        self.now = now
        self.accountStore = accountStore
        self.accountToken = accountStore.read()
    }

    public var isSignedIn: Bool { accountToken != nil }

    public var signInProviders: [String] { providers }

    /// The same list, asked for when no session response has been read yet. A launch that starts
    /// signed in sends its account token with every call and never asks for a session, so the list
    /// would still be empty at the one moment it is needed: right after signing out, when the
    /// trip screen would then say that signing in is not set up.
    public func loadSignInProviders() async throws -> [String] {
        if providersKnown { return providers }
        return try await freshSession().signInProviders
    }

    // MARK: Accounts

    /// Exchanges an identity token from Apple or Google for an Odyssey session that carries the
    /// account. The API verifies the token's signature against the provider's published keys
    /// before believing any of it.
    public func signIn(provider: String, idToken: String, name: String?) async throws -> Account {
        var body: [String: String] = ["provider": provider, "idToken": idToken]
        if let name, !name.isEmpty { body["name"] = name }

        let payload = try JSONEncoder().encode(body)
        let (data, response) = try await perform(makeRequest("v1/auth/sign-in", payload: payload, token: try await validToken()))
        guard (200..<300).contains(response.statusCode) else { throw Self.error(from: data, response: response) }

        let result = try Self.decode(SignInResult.self, from: data)
        accountToken = result.token
        accountStore.write(result.token)
        return result.account
    }

    public func signOut() {
        accountToken = nil
        accountStore.write(nil)
    }

    public func me() async throws -> Account {
        struct Wrapper: Decodable { let account: Account }
        let (data, _) = try await send("v1/me", payload: nil, method: "GET")
        return try Self.decode(Wrapper.self, from: data).account
    }

    /// Erasure: the account, its trips, everyone's position inside them, and its saved plans.
    public func deleteAccount() async throws {
        _ = try await send("v1/me", payload: nil, method: "DELETE")
        signOut()
    }

    // MARK: Group trips

    public func createTrip(name: String) async throws -> TripResponse {
        let payload = try JSONEncoder().encode(["name": name])
        let (data, _) = try await send("v1/trips", payload: payload)
        return try Self.decode(TripResponse.self, from: data)
    }

    public func myTrips() async throws -> [Trip] {
        struct Wrapper: Decodable { let trips: [Trip] }
        let (data, _) = try await send("v1/trips", payload: nil, method: "GET")
        return try Self.decode(Wrapper.self, from: data).trips
    }

    public func joinTrip(code: String, displayName: String) async throws -> TripResponse {
        let payload = try JSONEncoder().encode(["displayName": displayName])
        let (data, _) = try await send("v1/trips/\(code)/join", payload: payload)
        return try Self.decode(TripResponse.self, from: data)
    }

    public func trip(code: String, pass: String) async throws -> Trip {
        struct Wrapper: Decodable { let trip: Trip }
        let (data, _) = try await send("v1/trips/\(code)", payload: nil, method: "GET", headers: Self.pass(pass))
        return try Self.decode(Wrapper.self, from: data).trip
    }

    /// Overwrites the one position held for you. There is no second row to write.
    public func putPosition(code: String, pass: String, lat: Double, lng: Double, accuracyM: Int?) async throws -> Trip {
        struct Body: Encodable { let lat: Double; let lng: Double; let accuracyM: Int? }
        struct Wrapper: Decodable { let trip: Trip }
        let payload = try JSONEncoder().encode(Body(lat: lat, lng: lng, accuracyM: accuracyM))
        let (data, _) = try await send("v1/trips/\(code)/me/position", payload: payload, method: "PUT", headers: Self.pass(pass))
        return try Self.decode(Wrapper.self, from: data).trip
    }

    /// Withdrawing: the coordinates are erased on the server, not merely no longer sent.
    public func stopSharing(code: String, pass: String) async throws -> Trip {
        struct Wrapper: Decodable { let trip: Trip }
        let (data, _) = try await send("v1/trips/\(code)/me/position", payload: nil, method: "DELETE", headers: Self.pass(pass))
        return try Self.decode(Wrapper.self, from: data).trip
    }

    public func leaveTrip(code: String, pass: String) async throws {
        _ = try await send("v1/trips/\(code)/me", payload: nil, method: "DELETE", headers: Self.pass(pass))
    }

    public func endTrip(code: String, pass: String) async throws {
        _ = try await send("v1/trips/\(code)", payload: nil, method: "DELETE", headers: Self.pass(pass))
    }

    /// Puts the day plan on the trip, where everyone in it sees the same one. A trip holds one,
    /// so this replaces whatever was there.
    public func sharePlan(code: String, pass: String, title: String, stops: [SharedPlanStop]) async throws -> Trip {
        struct Body: Encodable { let title: String; let plan: SharedPlanPayload }
        struct Wrapper: Decodable { let trip: Trip }
        let payload = try JSONEncoder().encode(Body(title: title, plan: SharedPlanPayload(stops: stops)))
        let (data, _) = try await send("v1/trips/\(code)/plan", payload: payload, method: "PUT", headers: Self.pass(pass))
        return try Self.decode(Wrapper.self, from: data).trip
    }

    /// Your own way to where the group is going. Without `stopIndex` the server reads the plan's
    /// timetable, so three clients cannot disagree about where the group is.
    public func memberRoute(
        code: String,
        pass: String,
        origin: Coordinate,
        mode: TravelMode,
        localTime: String,
        stopIndex: Int? = nil
    ) async throws -> MemberRoute {
        struct Body: Encodable {
            let origin: Coordinate
            let mode: String
            let localTime: String
            let stopIndex: Int?
        }
        let payload = try JSONEncoder().encode(Body(
            origin: origin, mode: mode == .drive ? "drive" : "walk", localTime: localTime, stopIndex: stopIndex,
        ))
        let (data, _) = try await send("v1/trips/\(code)/me/route", payload: payload, headers: Self.pass(pass))
        return try Self.decode(MemberRoute.self, from: data)
    }

    public func unsharePlan(code: String, pass: String) async throws -> Trip {
        struct Wrapper: Decodable { let trip: Trip }
        let (data, _) = try await send("v1/trips/\(code)/plan", payload: nil, method: "DELETE", headers: Self.pass(pass))
        return try Self.decode(Wrapper.self, from: data).trip
    }

    private static func pass(_ token: String) -> [String: String] {
        ["X-Trip-Token": token]
    }

    // MARK: Endpoints

    public func health() async throws -> Bool {
        struct Health: Decodable { let status: String }
        var request = URLRequest(url: baseURL.appendingPathComponent("healthz"))
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        let (data, response) = try await perform(request)
        guard (200..<300).contains(response.statusCode) else { throw Self.error(from: data, response: response) }
        return try Self.decode(Health.self, from: data).status == "ok"
    }

    public func searchLocations(query: String) async throws -> [LocationResult] {
        let response: LocationSearchResponse = try await post("v1/locations/search", body: LocationSearchRequest(query: query))
        return response.results
    }

    public func reverseGeocode(_ coordinate: Coordinate) async throws -> LocationResult {
        let response: ReverseGeocodeResponse = try await post("v1/locations/reverse", body: coordinate)
        return response.location
    }

    public func context(location: Coordinate, localTime: String) async throws -> ContextResponse {
        try await post("v1/context", body: ContextRequest(location: location, localTime: localTime))
    }

    public func searchVenues(_ request: VenueSearchRequest) async throws -> VenueSearchResponse {
        try await post("v1/venues/search", body: request)
    }

    public func travelTimes(_ request: TravelTimesRequest) async throws -> TravelTimesResponse {
        try await post("v1/travel-times", body: request)
    }

    public func plan(_ request: PlanRequest) async throws -> PlanResult {
        let (data, _) = try await send("v1/plans", payload: JSONEncoder().encode(request))
        return PlanResult(plan: try Self.decode(DayPlan.self, from: data), rawJSON: data)
    }

    public func planPDF(units: UnitSystem, timeFormat: TimeFormat, locationLabel: String, planJSON: Data, fallbackDate: String) async throws -> PlanPDF {
        // The plan goes back verbatim, so nothing the server sent is lost in a re-encode.
        guard let plan = try? JSONSerialization.jsonObject(with: planJSON) as? [String: Any] else {
            throw APIError.decoding(message: "The plan is not a JSON object.")
        }
        let body: [String: Any] = ["units": units.rawValue, "timeFormat": timeFormat.rawValue, "locationLabel": String(locationLabel.prefix(120)), "plan": plan]
        let payload = try JSONSerialization.data(withJSONObject: body)

        let (data, response) = try await send("v1/plans/pdf", payload: payload, accept: "application/pdf, application/json")
        guard data.starts(with: Data("%PDF".utf8)) else {
            throw APIError.decoding(message: "The export was not a PDF.")
        }
        let name = PDFFilename.parse(contentDisposition: response.value(forHTTPHeaderField: "Content-Disposition"))
        return PlanPDF(data: data, filename: name ?? PDFFilename.fallback(date: fallbackDate))
    }

    /// The About / Legal text. Cacheable and unauthenticated — this request deliberately
    /// carries no Authorization header, and revalidates with `If-None-Match`.
    public func legal(ifNoneMatch etag: String? = nil) async throws -> LegalFetch {
        var request = URLRequest(url: baseURL.appendingPathComponent("v1/legal"))
        request.setValue("application/json", forHTTPHeaderField: "Accept")
        if let etag, !etag.isEmpty {
            request.setValue(etag, forHTTPHeaderField: "If-None-Match")
        }

        let (data, response) = try await perform(request)
        if response.statusCode == 304 { return .notModified }
        guard (200..<300).contains(response.statusCode) else {
            throw Self.error(from: data, response: response)
        }
        return .modified(try Self.decode(LegalContent.self, from: data), etag: response.value(forHTTPHeaderField: "ETag"))
    }

    // MARK: Plumbing

    private func post<Body: Encodable & Sendable, Response: Decodable>(_ path: String, body: Body) async throws -> Response {
        let (data, _) = try await send(path, payload: JSONEncoder().encode(body))
        return try Self.decode(Response.self, from: data)
    }

    /// The one authenticated request path — JSON and raw-data endpoints share the Bearer token,
    /// the single 401 refresh-and-retry and the error mapping.
    private func send(
        _ path: String,
        payload: Data?,
        accept: String = "application/json",
        method: String = "POST",
        headers: [String: String] = [:]
    ) async throws -> (Data, HTTPURLResponse) {
        var token = try await validToken()
        var (data, response) = try await perform(makeRequest(path, payload: payload, token: token, accept: accept, method: method, headers: headers))

        // A rejected token is replaced once; a second 401 is surfaced to the caller.
        if response.statusCode == 401 {
            // A dead account token cannot be refreshed — the person has to sign in again — so
            // it is dropped and the retry goes out on a fresh anonymous session.
            if accountToken != nil { signOut() }
            session = nil
            token = try await validToken()
            (data, response) = try await perform(makeRequest(path, payload: payload, token: token, accept: accept, method: method, headers: headers))
        }

        guard (200..<300).contains(response.statusCode) else {
            throw Self.error(from: data, response: response)
        }
        return (data, response)
    }

    private func validToken() async throws -> String {
        // Signed in: that token stands in for the session and lasts far longer.
        if let accountToken { return accountToken }
        if let session, session.expiresAt.timeIntervalSince(now()) > Self.expiryLeeway {
            return session.token
        }
        return try await freshSession().token
    }

    /// Asks for an anonymous session and keeps it. Concurrent callers share one in-flight request.
    private func freshSession() async throws -> Session {
        if let sessionTask {
            return try await sessionTask.value
        }
        let task = Task { try await self.requestSession() }
        sessionTask = task
        defer { sessionTask = nil }
        let fresh = try await task.value
        session = fresh
        providers = fresh.signInProviders
        providersKnown = true
        return fresh
    }

    private func requestSession() async throws -> Session {
        let payload = try JSONEncoder().encode(SessionRequest(client: .ios))
        let (data, response) = try await perform(makeRequest("v1/session", payload: payload, token: nil))
        guard (200..<300).contains(response.statusCode) else {
            throw Self.error(from: data, response: response)
        }
        return try Self.decode(Session.self, from: data)
    }

    private func makeRequest(
        _ path: String,
        payload: Data?,
        token: String?,
        accept: String = "application/json",
        method: String = "POST",
        headers: [String: String] = [:]
    ) -> URLRequest {
        var request = URLRequest(url: baseURL.appendingPathComponent(path))
        request.httpMethod = method
        request.httpBody = payload
        request.cachePolicy = .reloadIgnoringLocalCacheData
        request.setValue("application/json", forHTTPHeaderField: "Content-Type")
        request.setValue(accept, forHTTPHeaderField: "Accept")
        if let token {
            request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization")
        }
        for (name, value) in headers {
            request.setValue(value, forHTTPHeaderField: name)
        }
        return request
    }

    private func perform(_ request: URLRequest) async throws -> (Data, HTTPURLResponse) {
        do {
            return try await transport.send(request)
        } catch let error as APIError {
            throw error
        } catch is CancellationError {
            throw CancellationError()
        } catch let error as URLError where error.code == .cancelled {
            throw CancellationError()
        } catch {
            throw APIError.transport(message: error.localizedDescription)
        }
    }

    // MARK: Decoding

    static func decode<T: Decodable>(_ type: T.Type, from data: Data) throws -> T {
        let decoder = JSONDecoder()
        decoder.dateDecodingStrategy = .custom { decoder in
            let text = try decoder.singleValueContainer().decode(String.self)
            guard let date = parseISO8601(text) else {
                throw DecodingError.dataCorrupted(.init(codingPath: decoder.codingPath, debugDescription: "Not an ISO 8601 date: \(text)"))
            }
            return date
        }
        do {
            return try decoder.decode(type, from: data)
        } catch {
            throw APIError.decoding(message: String(describing: error))
        }
    }

    /// Accepts both `2026-09-20T15:20:00Z` and the fractional-second form Laravel can emit.
    static func parseISO8601(_ text: String) -> Date? {
        let plain = ISO8601DateFormatter()
        plain.formatOptions = [.withInternetDateTime]
        if let date = plain.date(from: text) { return date }
        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return fractional.date(from: text)
    }

    static func error(from data: Data, response: HTTPURLResponse) -> APIError {
        let status = response.statusCode
        let envelope = try? JSONDecoder().decode(ErrorEnvelope.self, from: data)
        let code = envelope?.error.code ?? ""
        let message = envelope?.error.message ?? HTTPURLResponse.localizedString(forStatusCode: status)

        switch status {
        case 401:
            return code == "token_expired" ? .tokenExpired(message: message) : .unauthenticated(message: message)
        case 404:
            return .notFound(code: code.isEmpty ? "not_found" : code, message: message)
        case 410:
            return .tripEnded(message: message)
        case 422:
            return .validation(message: message, details: envelope?.error.details ?? [:])
        case 429:
            let retryAfter = response.value(forHTTPHeaderField: "Retry-After").flatMap(TimeInterval.init)
            return .rateLimited(retryAfter: retryAfter, message: message)
        case 502, 503, 504:
            return .upstream(message: message)
        default:
            return .server(status: status, code: code.isEmpty ? "server_error" : code, message: message)
        }
    }
}
