import Foundation

// MARK: - Errors

/// Everything that can go wrong with a request, as the API names it: `code` is what to decide on.
public struct APIError: Error, Equatable, Sendable {
    /// The API's own code, or one of ours: `network_error` (no connection at all), `connection_lost`,
    /// `timeout`, `decoding_failed`.
    public var code: String
    /// 0 when there was no answer at all.
    public var status: Int
    /// The API's own words. Not for the screen as they are: see `userMessage`.
    public var message: String
    public var details: [String: [String]]
    /// Seconds, from `Retry-After` on 429.
    public var retryAfter: TimeInterval?

    public init(code: String, status: Int, message: String = "", details: [String: [String]] = [:], retryAfter: TimeInterval? = nil) {
        self.code = code
        self.status = status
        self.message = message
        self.details = details
        self.retryAfter = retryAfter
    }

    static let offline = APIError(code: "network_error", status: 0, message: "Network request failed.")
    static let lost = APIError(code: "connection_lost", status: 0, message: "The connection was lost.")
    static let tooSlow = APIError(code: "timeout", status: 0, message: "The request took too long.")

    /// Nothing came back, for whatever reason: the request itself may be fine.
    var isAboutTheConnection: Bool { [Self.offline.code, Self.lost.code, Self.tooSlow.code].contains(code) }

    /// Whether doing exactly the same thing again can work: no connection, too many requests, or a
    /// server that is having trouble. Everything else needs something to change first.
    public var canRetry: Bool {
        // A 503, but not a passing one: this deployment has no such sign-in.
        if code == "sign_in_unavailable" { return false }
        return status == 0 || status == 429 || status >= 500
    }

    /// Short copy that is safe to show.
    public var userMessage: String {
        switch code {
        case "network_error": return "You seem to be offline."
        case "connection_lost": return "The connection was lost."
        case "timeout": return "It took too long."
        case "rate_limited":
            guard let retryAfter, retryAfter > 0 else { return "That was a lot at once. Try again in a moment." }
            return "That was a lot at once. Try again in \(Format.plural(Int(retryAfter.rounded(.up)), "second"))."
        case "location_not_found": return "I couldn't find that place. Try a city or neighbourhood."
        case "validation_failed": return details.sorted { $0.key < $1.key }.first?.value.first ?? message
        case "upstream_failed": return "Venue data is unavailable right now. Try again shortly."

        // Group trips and accounts. The API writes these for people to read, so the useful ones are
        // worth saying rather than flattening.
        case "trip_ended": return "This trip has ended."
        case "trip_not_found": return "This invite doesn't work any more."
        case "not_a_member": return "Open the invite link again to rejoin this trip."
        case "not_the_host": return "Only the person who started this trip can do that."
        case "trip_full": return "This trip is full. Ask your friend to make room."
        case "sign_in_required": return "Sign in to start a group trip."
        case "token_expired": return "Your sign-in has run out. Sign in again, then try once more."
        case "sign_in_unavailable": return "That way of signing in is not set up yet."
        case "identity_rejected": return "That sign-in could not be verified. Try again."

        default:
            // The API's own message beats a shrug, but only for the errors it writes for people. A
            // 5xx can carry internals, and those are never shown, whatever the server said.
            if (1..<500).contains(status) {
                let said = message.trimmingCharacters(in: .whitespacesAndNewlines)
                if !said.isEmpty { return said }
            }
            return status >= 500 ? "Something went wrong on our side. Try again in a moment." : "Something went wrong. Please try again."
        }
    }

    /// The same for any error. One that is not the API's is a fault of our own.
    public static func describe(_ error: Error) -> String {
        (error as? APIError)?.userMessage ?? "Odyssey hit an unexpected problem. Closing it and opening it again usually clears it."
    }
}

// MARK: - Transport

/// The seam tests use to replace the network.
public protocol HTTPTransport: Sendable {
    func send(_ request: URLRequest) async throws -> (Data, HTTPURLResponse)
}

public struct URLSessionTransport: HTTPTransport {
    private let session: URLSession

    /// Ephemeral by default: no cookies, no disk cache.
    public init(session: URLSession? = nil) {
        if let session {
            self.session = session
        } else {
            let configuration = URLSessionConfiguration.ephemeral
            // Each request says how long it may take; this only must not be shorter.
            configuration.timeoutIntervalForRequest = 60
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

/// What planning, a shared day and the legal texts need from the backend; `APIClient` in
/// production, a fake in tests.
public protocol OdysseyAPI: Sendable {
    /// Gets the session before anybody needs it. It is also what wakes the API, which can take
    /// seconds, while the person is still typing.
    func warmUp() async
    func searchLocations(query: String) async throws -> [LocationResult]
    func reverseGeocode(_ coordinate: Coordinate) async throws -> LocationResult
    func context(location: Coordinate, localTime: String) async throws -> ContextResponse
    func searchVenues(_ request: VenueSearchRequest) async throws -> VenueSearchResponse
    func travelTimes(_ request: TravelTimesRequest) async throws -> TravelTimesResponse
    func plan(_ request: PlanRequest) async throws -> DayPlan
    func planPdf(_ request: PlanPdfRequest) async throws -> Data
    /// Keeps the day for 30 days under a link anyone can open. Pressing Share is the request.
    func createPlanLink(title: String, plan: TripPlan) async throws -> CreatedPlanLink
    func planLink(id: String) async throws -> PlanLink
    /// Public endpoint: no session, no token.
    func legal(ifNoneMatch etag: String?) async throws -> LegalFetch
}

/// What accounts and group trips need from it.
public protocol TripAPI: Sendable {
    var isSignedIn: Bool { get async }
    var signInProviders: [String] { get async }
    func loadSignInProviders() async throws -> [String]
    func signIn(provider: String, idToken: String, name: String?) async throws -> SignedIn
    func signOut() async
    func me() async throws -> SignedIn
    /// Takes the person out of every trip these passes are for as well, in the same step. When it
    /// throws, the account is still there, but for one answer: `sign_in_required` to somebody who was
    /// signed in means that there is no such account any more. False = Odyssey may still be in the
    /// person's list of apps at Apple.
    func deleteAccount(passes: [String], apple: AppleConfirmation?) async throws -> Bool
    /// `timeZone` is the clock `lastDay` is on.
    func createTrip(name: String, lastDay: String, timeZone: String) async throws -> TripResponse
    func myTrips() async throws -> [Trip]
    func joinTrip(code: String, displayName: String) async throws -> TripResponse
    /// Whether an invite still leads anywhere, asked before anybody types a name for it.
    func tripIsOpen(code: String) async throws -> Bool
    func trip(code: String, pass: String) async throws -> TripAnswer
    func putPosition(code: String, pass: String, lat: Double, lng: Double, accuracyM: Int?) async throws -> TripAnswer
    func stopSharing(code: String, pass: String) async throws -> TripAnswer
    func leaveTrip(code: String, pass: String) async throws
    func endTrip(code: String, pass: String) async throws
    /// The host only. `timeZone` counts for a trip that has none of its own.
    func changeLastDay(code: String, pass: String, lastDay: String, timeZone: String) async throws -> TripAnswer
    func sharePlan(code: String, pass: String, title: String, plan: TripPlan) async throws -> TripAnswer
    func unsharePlan(code: String, pass: String) async throws -> TripAnswer
    /// To the person who started the trip. `memberID` nil = the day on it.
    func report(code: String, pass: String, memberID: String?, reason: ReportReason) async throws -> TripAnswer
    /// The host has looked at it, and everything is fine.
    func dismissReports(code: String, pass: String, memberID: String?) async throws -> TripAnswer
    func setBlocked(code: String, pass: String, memberID: String, blocked: Bool) async throws -> TripAnswer
    /// The host only. It closes the invite as well.
    func removeMember(code: String, pass: String, memberID: String) async throws -> TripAnswer
    /// The host only.
    func openInvite(code: String, pass: String) async throws -> TripAnswer
    func memberRoute(code: String, pass: String, origin: Coordinate, mode: TravelMode, localTime: String, stopIndex: Int?) async throws -> MemberRoute
}

// MARK: - Client

public actor APIClient: OdysseyAPI, TripAPI {
    public static let defaultBaseURL = URL(string: "http://localhost:8080")!

    /// Refresh this long before `expiresAt` so a request never leaves with a dying token.
    static let expiryLeeway: TimeInterval = 30
    /// How long an answer may take, in seconds.
    static let timeout: TimeInterval = 15
    /// A search and a plan ask a language model and Google first.
    static let slowTimeout: TimeInterval = 35
    /// The first request of a launch can find the API asleep.
    static let sessionTimeout: TimeInterval = 30
    /// So many trip passes the deletion of an account takes along.
    static let mostPasses = 50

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
    public func signIn(provider: String, idToken: String, name: String?) async throws -> SignedIn {
        var body: [String: String] = ["provider": provider, "idToken": idToken]
        if let name, !name.isEmpty { body["name"] = String(name.prefix(40)) }

        let payload = try JSONEncoder().encode(body)
        let (data, response) = try await perform(makeRequest("v1/auth/sign-in", payload: payload, token: try await validToken()))
        guard (200..<300).contains(response.statusCode) else { throw Self.error(from: data, response: response) }

        let result = try Self.decode(SignInResult.self, from: data)
        accountToken = result.token
        accountStore.write(result.token)
        return SignedIn(account: result.account, confirmsWithApple: result.confirmsWithApple)
    }

    public func signOut() {
        accountToken = nil
        accountStore.write(nil)
    }

    public func me() async throws -> SignedIn {
        let (data, _) = try await send("v1/me", payload: nil, method: "GET")
        return try Self.decode(SignedIn.self, from: data)
    }

    /// Erasure: the account, its trips, and everyone's positions inside them. Asked once and with the
    /// sign-in only, unlike `send`: an anonymous session would be told `sign_in_required` as well, and
    /// that would look like an account that is gone.
    public func deleteAccount(passes: [String], apple: AppleConfirmation?) async throws -> Bool {
        struct Body: Encodable { let tripTokens: [String]; let apple: AppleConfirmation? }
        struct Deleted: Decodable { let signInEnded: Bool? }
        guard let accountToken else { throw APIError(code: "token_expired", status: 401) }
        let payload = try JSONEncoder().encode(Body(tripTokens: Array(passes.prefix(Self.mostPasses)), apple: apple))
        let (data, response) = try await perform(makeRequest("v1/me", payload: payload, token: accountToken, method: "DELETE"))
        if (200..<300).contains(response.statusCode) {
            signOut()
            // The account is gone, whatever else the answer says.
            return (try? Self.decode(Deleted.self, from: data))?.signInEnded != false
        }
        let error = Self.error(from: data, response: response)
        // The sign-in has run out. The account is still there, and signing in again is the way to it.
        if response.statusCode == 401, error.code != "sign_in_required" { signOut() }
        throw error
    }

    // MARK: Group trips

    public func createTrip(name: String, lastDay: String, timeZone: String) async throws -> TripResponse {
        let payload = try JSONEncoder().encode(["name": String(name.prefix(60)), "lastDay": lastDay, "timeZone": timeZone])
        let (data, _) = try await send("v1/trips", payload: payload)
        return try Self.decode(TripResponse.self, from: data)
    }

    public func myTrips() async throws -> [Trip] {
        struct Wrapper: Decodable { let trips: [Trip] }
        let (data, _) = try await send("v1/trips", payload: nil, method: "GET")
        return try Self.decode(Wrapper.self, from: data).trips
    }

    public func joinTrip(code: String, displayName: String) async throws -> TripResponse {
        let payload = try JSONEncoder().encode(["displayName": String(displayName.prefix(40))])
        let (data, _) = try await send("\(Self.path(ofTrip: code))/join", payload: payload)
        return try Self.decode(TripResponse.self, from: data)
    }

    /// The answer is yes or no: not what the trip is called, whose it is, or how many are in it.
    public func tripIsOpen(code: String) async throws -> Bool {
        do {
            _ = try await send("\(Self.path(ofTrip: code))/open", payload: nil, method: "GET")
            return true
        } catch let error as APIError where error.code == "trip_not_found" || error.code == "trip_ended" {
            return false
        }
    }

    public func trip(code: String, pass: String) async throws -> TripAnswer {
        let (data, _) = try await send("\(Self.path(ofTrip: code))", payload: nil, method: "GET", headers: Self.pass(pass))
        return try Self.decode(TripAnswer.self, from: data)
    }

    /// Overwrites the one position held for you. There is no second row to write.
    public func putPosition(code: String, pass: String, lat: Double, lng: Double, accuracyM: Int?) async throws -> TripAnswer {
        struct Body: Encodable { let lat: Double; let lng: Double; let accuracyM: Int? }
        let payload = try JSONEncoder().encode(Body(lat: lat, lng: lng, accuracyM: accuracyM))
        let (data, _) = try await send("\(Self.path(ofTrip: code))/me/position", payload: payload, method: "PUT", headers: Self.pass(pass))
        return try Self.decode(TripAnswer.self, from: data)
    }

    /// Withdrawing: the coordinates are erased on the server, not merely no longer sent.
    public func stopSharing(code: String, pass: String) async throws -> TripAnswer {
        let (data, _) = try await send("\(Self.path(ofTrip: code))/me/position", payload: nil, method: "DELETE", headers: Self.pass(pass))
        return try Self.decode(TripAnswer.self, from: data)
    }

    public func leaveTrip(code: String, pass: String) async throws {
        _ = try await send("\(Self.path(ofTrip: code))/me", payload: nil, method: "DELETE", headers: Self.pass(pass))
    }

    public func endTrip(code: String, pass: String) async throws {
        _ = try await send("\(Self.path(ofTrip: code))", payload: nil, method: "DELETE", headers: Self.pass(pass))
    }

    public func changeLastDay(code: String, pass: String, lastDay: String, timeZone: String) async throws -> TripAnswer {
        let payload = try JSONEncoder().encode(["lastDay": lastDay, "timeZone": timeZone])
        let (data, _) = try await send("\(Self.path(ofTrip: code))", payload: payload, method: "PATCH", headers: Self.pass(pass))
        return try Self.decode(TripAnswer.self, from: data)
    }

    /// Puts the day plan on the trip, where everyone in it sees the same one. A trip holds one,
    /// so this replaces whatever was there.
    public func sharePlan(code: String, pass: String, title: String, plan: TripPlan) async throws -> TripAnswer {
        struct Body: Encodable { let title: String; let plan: TripPlan }
        let payload = try JSONEncoder().encode(Body(title: String(title.prefix(80)), plan: plan))
        let (data, _) = try await send("\(Self.path(ofTrip: code))/plan", payload: payload, method: "PUT", headers: Self.pass(pass))
        return try Self.decode(TripAnswer.self, from: data)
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
            origin: origin, mode: mode.rawValue, localTime: localTime, stopIndex: stopIndex
        ))
        let (data, _) = try await send("\(Self.path(ofTrip: code))/me/route", payload: payload, headers: Self.pass(pass))
        return try Self.decode(MemberRoute.self, from: data)
    }

    public func unsharePlan(code: String, pass: String) async throws -> TripAnswer {
        let (data, _) = try await send("\(Self.path(ofTrip: code))/plan", payload: nil, method: "DELETE", headers: Self.pass(pass))
        return try Self.decode(TripAnswer.self, from: data)
    }

    public func report(code: String, pass: String, memberID: String?, reason: ReportReason) async throws -> TripAnswer {
        let payload = try JSONEncoder().encode(["reason": reason.rawValue])
        let (data, _) = try await send(Self.path(ofReportsIn: code, memberID), payload: payload, headers: Self.pass(pass))
        return try Self.decode(TripAnswer.self, from: data)
    }

    public func dismissReports(code: String, pass: String, memberID: String?) async throws -> TripAnswer {
        let (data, _) = try await send(Self.path(ofReportsIn: code, memberID), payload: nil, method: "DELETE", headers: Self.pass(pass))
        return try Self.decode(TripAnswer.self, from: data)
    }

    public func setBlocked(code: String, pass: String, memberID: String, blocked: Bool) async throws -> TripAnswer {
        let (data, _) = try await send("\(Self.path(ofMember: memberID, in: code))/block", payload: nil, method: blocked ? "PUT" : "DELETE", headers: Self.pass(pass))
        return try Self.decode(TripAnswer.self, from: data)
    }

    public func removeMember(code: String, pass: String, memberID: String) async throws -> TripAnswer {
        let (data, _) = try await send(Self.path(ofMember: memberID, in: code), payload: nil, method: "DELETE", headers: Self.pass(pass))
        return try Self.decode(TripAnswer.self, from: data)
    }

    public func openInvite(code: String, pass: String) async throws -> TripAnswer {
        let payload = try JSONEncoder().encode(["inviteOpen": true])
        let (data, _) = try await send(Self.path(ofTrip: code), payload: payload, method: "PATCH", headers: Self.pass(pass))
        return try Self.decode(TripAnswer.self, from: data)
    }

    private static func pass(_ token: String) -> [String: String] {
        ["X-Trip-Token": token]
    }

    /// The code comes out of a link somebody tapped, so it may hold anything.
    private static func path(ofTrip code: String) -> String {
        "v1/trips/\(safe(code))"
    }

    /// The id is the server's own: letters, digits and dashes.
    private static func path(ofMember id: String, in code: String) -> String {
        "\(path(ofTrip: code))/members/\(id.filter { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-") })"
    }

    /// Nil = those about the day on the trip.
    private static func path(ofReportsIn code: String, _ memberID: String?) -> String {
        "\(memberID.map { path(ofMember: $0, in: code) } ?? "\(path(ofTrip: code))/plan")/reports"
    }

    private static func safe(_ id: String) -> String {
        id.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ""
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

    public func warmUp() async {
        _ = try? await validToken()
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
        try await post("v1/venues/search", body: request, timeout: Self.slowTimeout)
    }

    public func travelTimes(_ request: TravelTimesRequest) async throws -> TravelTimesResponse {
        try await post("v1/travel-times", body: request)
    }

    public func plan(_ request: PlanRequest) async throws -> DayPlan {
        try await post("v1/plans", body: request, timeout: Self.slowTimeout)
    }

    /// A file, through the same session and the same retry as everything else. Errors are JSON.
    public func planPdf(_ request: PlanPdfRequest) async throws -> Data {
        try await send("v1/plans/pdf", payload: JSONEncoder().encode(request), accept: "application/pdf, application/json", timeout: Self.slowTimeout).0
    }

    public func createPlanLink(title: String, plan: TripPlan) async throws -> CreatedPlanLink {
        struct Body: Encodable { let title: String; let plan: TripPlan }
        struct Wrapper: Decodable { let sharedPlan: CreatedPlanLink }
        let payload = try JSONEncoder().encode(Body(title: String(title.prefix(80)), plan: plan))
        let (data, _) = try await send("v1/plans/shared", payload: payload)
        return try Self.decode(Wrapper.self, from: data).sharedPlan
    }

    /// Opens /p/{id}. An expired link and a wrong one both come back as `shared_plan_not_found`.
    public func planLink(id: String) async throws -> PlanLink {
        struct Wrapper: Decodable { let sharedPlan: PlanLink }
        let (data, _) = try await send("v1/plans/shared/\(Self.safe(id))", payload: nil, method: "GET")
        return try Self.decode(Wrapper.self, from: data).sharedPlan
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

    private func post<Body: Encodable & Sendable, Response: Decodable>(
        _ path: String, body: Body, timeout: TimeInterval = APIClient.timeout
    ) async throws -> Response {
        let (data, _) = try await send(path, payload: JSONEncoder().encode(body), timeout: timeout)
        return try Self.decode(Response.self, from: data)
    }

    /// The one authenticated request path — JSON and raw-data endpoints share the Bearer token,
    /// the single 401 refresh-and-retry and the error mapping.
    private func send(
        _ path: String,
        payload: Data?,
        accept: String = "application/json",
        method: String = "POST",
        headers: [String: String] = [:],
        timeout: TimeInterval = APIClient.timeout
    ) async throws -> (Data, HTTPURLResponse) {
        var token = try await validToken()
        func request() -> URLRequest {
            makeRequest(path, payload: payload, token: token, accept: accept, method: method, headers: headers, timeout: timeout)
        }
        var (data, response) = try await perform(request())

        // A rejected token is replaced once; a second 401 is surfaced to the caller.
        if response.statusCode == 401, sessionIsDead(Self.error(from: data, response: response)) {
            // A dead account token cannot be refreshed — the person has to sign in again — so
            // it is dropped and the retry goes out on a fresh anonymous session.
            if accountToken != nil { signOut() }
            session = nil
            token = try await validToken()
            (data, response) = try await perform(request())
        }

        guard (200..<300).contains(response.statusCode) else {
            throw Self.error(from: data, response: response)
        }
        return (data, response)
    }

    /// 401 is also the answer to a trip pass that is no longer good, and to a guest asking for
    /// something that needs an account. Neither says anything about the token that was sent: taking
    /// them for a dead session signed people out because of an old trip.
    private func sessionIsDead(_ error: APIError) -> Bool {
        if error.code == "not_a_member" { return false }
        return error.code != "sign_in_required" || accountToken != nil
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
        let (data, response) = try await perform(makeRequest("v1/session", payload: payload, token: nil, timeout: Self.sessionTimeout))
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
        headers: [String: String] = [:],
        timeout: TimeInterval = APIClient.timeout
    ) -> URLRequest {
        var request = URLRequest(url: baseURL.appendingPathComponent(path))
        request.timeoutInterval = timeout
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
        } catch let error as URLError where error.code == .timedOut {
            throw APIError.tooSlow
        } catch let error as URLError where [.notConnectedToInternet, .dataNotAllowed, .internationalRoamingOff].contains(error.code) {
            throw APIError.offline
        } catch {
            // There is a connection, so "offline" would send people looking for the wrong thing.
            throw APIError.lost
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
            throw APIError(code: "decoding_failed", status: 200, message: "")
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
        let envelope = try? JSONDecoder().decode(ErrorEnvelope.self, from: data)
        let retryAfter = response.value(forHTTPHeaderField: "Retry-After").flatMap(TimeInterval.init)
        return APIError(
            code: envelope?.error.code ?? "server_error", status: response.statusCode, message: envelope?.error.message ?? "",
            details: envelope?.error.details ?? [:], retryAfter: retryAfter.flatMap { $0 > 0 ? $0 : nil }
        )
    }
}
