import Foundation
import Testing
@testable import OdysseyKit

@Suite("APIClient: sessions, auth retry, error mapping")
struct APIClientTests {
    private let base = URL(string: "https://api.example.test")!
    private let locationsBody = #"{"results":[{"label":"Alfama · Lisbon","lat":38.7118,"lng":-9.13}]}"#

    private func client(_ transport: FakeTransport, now: @escaping @Sendable () -> Date = { Date(timeIntervalSince1970: 0) }) -> APIClient {
        APIClient(baseURL: base, transport: transport, now: now)
    }

    private func error(of body: () async throws -> some Sendable) async -> APIError? {
        do {
            _ = try await body()
            return nil
        } catch {
            return error as? APIError
        }
    }

    // MARK: Happy path

    @Test func fetchesASessionThenSendsTheBearerToken() async throws {
        let transport = FakeTransport()
        transport.enqueueSession(token: "abc")
        transport.enqueue(200, locationsBody)

        let results = try await client(transport).searchLocations(query: "Lisbon Alfama")

        #expect(results == [Fixtures.lisbon])
        #expect(transport.paths == ["/v1/session", "/v1/locations/search"])

        let session = transport.requests[0]
        #expect(session.httpMethod == "POST")
        #expect(session.value(forHTTPHeaderField: "Authorization") == nil)
        #expect(session.value(forHTTPHeaderField: "Content-Type") == "application/json")
        #expect(session.value(forHTTPHeaderField: "Accept") == "application/json")
        #expect(String(decoding: session.httpBody ?? Data(), as: UTF8.self) == #"{"client":"ios"}"#)

        let search = transport.requests[1]
        #expect(search.url?.absoluteString == "https://api.example.test/v1/locations/search")
        #expect(search.httpMethod == "POST")
        #expect(search.value(forHTTPHeaderField: "Authorization") == "Bearer abc")
        #expect(String(decoding: search.httpBody ?? Data(), as: UTF8.self) == #"{"query":"Lisbon Alfama"}"#)
    }

    @Test func defaultBaseURLIsTheLocalApi() {
        #expect(APIClient.defaultBaseURL.absoluteString == "http://localhost:8080")
    }

    @Test func reusesTheTokenAcrossCalls() async throws {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, locationsBody)
        transport.enqueue(200, locationsBody)

        let api = client(transport)
        _ = try await api.searchLocations(query: "one")
        _ = try await api.searchLocations(query: "two")

        #expect(transport.paths == ["/v1/session", "/v1/locations/search", "/v1/locations/search"])
    }

    @Test func coordinatesTravelInTheBodyNeverTheURL() async throws {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, #"{"location":{"label":"Alfama · Lisbon","lat":38.7118,"lng":-9.13}}"#)

        let location = try await client(transport).reverseGeocode(Coordinate(lat: 38.7118, lng: -9.13))

        #expect(location == Fixtures.lisbon)
        let request = transport.requests[1]
        #expect(request.url?.query == nil)
        #expect(request.httpMethod == "POST")
        let body = try #require(JSONSerialization.jsonObject(with: request.httpBody ?? Data()) as? [String: Double])
        #expect(body == ["lat": 38.7118, "lng": -9.13])
    }

    @Test func contextAndVenueSearchEndpoints() async throws {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, #"{"weather":null,"daylight":{"sunrise":"07:21","sunset":"19:48","remainingMinutes":328},"timeZone":null}"#)
        transport.enqueue(200, Fixtures.contractSearchJSON)
        let api = client(transport)

        let context = try await api.context(location: Coordinate(lat: 1, lng: 2), localTime: "2026-09-20T14:20")
        #expect(context.daylight?.sunset == "19:48")
        #expect(context.weather == nil)

        let response = try await api.searchVenues(VenueSearchRequest(
            location: SearchLocation(lat: 1, lng: 2), localTime: "2026-09-20T14:20",
            radius: Radius(value: 2, unit: .km), query: "museums"
        ))
        #expect(response.venues.count == 1)
        #expect(transport.paths == ["/v1/session", "/v1/context", "/v1/venues/search"])
    }

    @Test func healthNeedsNoSession() async throws {
        let transport = FakeTransport()
        transport.enqueue(200, #"{"status":"ok"}"#)

        #expect(try await client(transport).health())
        #expect(transport.paths == ["/healthz"])
        #expect(transport.requests[0].value(forHTTPHeaderField: "Authorization") == nil)
    }

    // MARK: Token lifecycle

    @Test(arguments: ["token_expired", "unauthenticated"])
    func refreshesAndRetriesOnceOn401(code: String) async throws {
        let transport = FakeTransport()
        transport.enqueueSession(token: "old")
        transport.enqueue(401, #"{"error":{"code":"\#(code)","message":"nope"}}"#)
        transport.enqueueSession(token: "new")
        transport.enqueue(200, locationsBody)

        let results = try await client(transport).searchLocations(query: "Lisbon")

        #expect(results.count == 1)
        #expect(transport.paths == ["/v1/session", "/v1/locations/search", "/v1/session", "/v1/locations/search"])
        #expect(transport.requests[1].value(forHTTPHeaderField: "Authorization") == "Bearer old")
        #expect(transport.requests[3].value(forHTTPHeaderField: "Authorization") == "Bearer new")
        // The retry re-sends the same payload.
        #expect(transport.requests[1].httpBody == transport.requests[3].httpBody)
    }

    @Test func aSecond401IsSurfacedNotLooped() async {
        let transport = FakeTransport()
        transport.enqueueSession(token: "old")
        transport.enqueue(401, #"{"error":{"code":"token_expired","message":"expired"}}"#)
        transport.enqueueSession(token: "new")
        transport.enqueue(401, #"{"error":{"code":"token_expired","message":"still expired"}}"#)

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "Lisbon") }

        #expect(thrown == .tokenExpired(message: "still expired"))
        #expect(transport.requests.count == 4)
    }

    @Test func refreshesProactivelyInsideTheExpiryLeeway() async throws {
        let transport = FakeTransport()
        // Expires at t=100; the clock reads t=80, inside the 30 s leeway.
        transport.enqueueSession(token: "short", expiresAt: "1970-01-01T00:01:40Z")
        transport.enqueue(200, locationsBody)
        transport.enqueueSession(token: "fresh")
        transport.enqueue(200, locationsBody)

        let api = client(transport, now: { Date(timeIntervalSince1970: 80) })
        _ = try await api.searchLocations(query: "one")
        _ = try await api.searchLocations(query: "two")

        #expect(transport.paths == ["/v1/session", "/v1/locations/search", "/v1/session", "/v1/locations/search"])
        #expect(transport.requests[3].value(forHTTPHeaderField: "Authorization") == "Bearer fresh")
    }

    @Test func failedSessionRequestSurfacesItsError() async {
        let transport = FakeTransport()
        transport.enqueue(429, #"{"error":{"code":"rate_limited","message":"Slow down"}}"#, headers: ["Retry-After": "42"])

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "Lisbon") }

        #expect(thrown == .rateLimited(retryAfter: 42, message: "Slow down"))
        #expect(transport.paths == ["/v1/session"])
    }

    // MARK: Error mapping

    @Test func validationErrorCarriesFieldDetails() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(422, #"{"error":{"code":"validation_failed","message":"The given data was invalid.","details":{"radius.value":["The radius is too large."]}}}"#)

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "x") }

        #expect(thrown == .validation(message: "The given data was invalid.", details: ["radius.value": ["The radius is too large."]]))
        #expect(thrown?.userMessage == "The radius is too large.")
    }

    @Test func rateLimitSurfacesRetryAfter() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(429, #"{"error":{"code":"rate_limited","message":"Too many requests."}}"#, headers: ["Retry-After": "17"])

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "x") }

        #expect(thrown == .rateLimited(retryAfter: 17, message: "Too many requests."))
        #expect(thrown?.userMessage == "Too many requests — try again in 17s.")
        // 429 is not retried automatically.
        #expect(transport.requests.count == 2)
    }

    @Test func rateLimitWithoutHeader() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(429, #"{"error":{"code":"rate_limited","message":"Too many requests."}}"#)

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "x") }
        #expect(thrown == .rateLimited(retryAfter: nil, message: "Too many requests."))
    }

    @Test func locationNotFound() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(404, #"{"error":{"code":"location_not_found","message":"No match."}}"#)

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "zzzz") }

        #expect(thrown == .notFound(code: "location_not_found", message: "No match."))
        #expect(thrown?.userMessage.contains("couldn’t find that place") == true)
    }

    @Test(arguments: [502, 503, 504])
    func upstreamFailures(status: Int) async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(status, #"{"error":{"code":"upstream_failed","message":"Places is down."}}"#)

        let api = client(transport)
        #expect(await error { try await api.searchLocations(query: "x") } == .upstream(message: "Places is down."))
    }

    @Test func serverErrorWithAnEnvelope() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(500, #"{"error":{"code":"server_error","message":"Something went wrong."}}"#)

        let api = client(transport)
        #expect(await error { try await api.searchLocations(query: "x") } == .server(status: 500, code: "server_error", message: "Something went wrong."))
    }

    @Test func nonJsonErrorBodyStillMaps() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(413, "<html>too big</html>")

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "x") }
        guard case .server(let status, let code, _) = thrown else {
            Issue.record("expected .server, got \(String(describing: thrown))")
            return
        }
        #expect(status == 413)
        #expect(code == "server_error")
    }

    @Test func undecodableSuccessBodyIsADecodingError() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, #"{"unexpected":true}"#)

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "x") }
        guard case .decoding = thrown else {
            Issue.record("expected .decoding, got \(String(describing: thrown))")
            return
        }
    }

    @Test func transportFailuresAreWrapped() async {
        let transport = FakeTransport()
        transport.enqueue(error: URLError(.notConnectedToInternet))

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "x") }
        guard case .transport = thrown else {
            Issue.record("expected .transport, got \(String(describing: thrown))")
            return
        }
        #expect(thrown?.userMessage == "Can’t reach Odyssey. Check your connection.")
    }

    @Test func cancellationIsNotReportedAsAnApiError() async {
        let transport = FakeTransport()
        transport.enqueue(error: URLError(.cancelled))

        let api = client(transport)
        await #expect(throws: CancellationError.self) {
            try await api.searchLocations(query: "x")
        }
    }

    @Test func concurrentCallsShareOneSessionRequest() async throws {
        let transport = FakeTransport()
        transport.enqueueSession()
        for _ in 0..<5 { transport.enqueue(200, locationsBody) }

        let api = client(transport)
        try await withThrowingTaskGroup(of: Void.self) { group in
            for index in 0..<5 {
                group.addTask { _ = try await api.searchLocations(query: "q\(index)") }
            }
            try await group.waitForAll()
        }

        #expect(transport.paths.filter { $0 == "/v1/session" }.count == 1)
        #expect(transport.paths.count == 6)
    }

    // MARK: Which sign-in providers the deployment has

    private let sessionWithGoogle = #"{"token":"anonymous","tokenType":"Bearer","expiresAt":"2099-01-01T00:00:00Z","signInProviders":["google"]}"#

    /// A client whose launch starts signed in: the token of an earlier launch is in the store.
    private func signedIn(_ transport: FakeTransport) -> APIClient {
        APIClient(
            baseURL: base, transport: transport, now: { Date(timeIntervalSince1970: 0) },
            accountStore: InMemoryAccountTokenStore(token: "account-token")
        )
    }

    // The bug this guards: signed in, every call carries the account token and no session is ever
    // asked for, so the list stayed empty and signing out said that signing in is not set up.
    @Test func aLaunchThatStartsSignedInNeverLearnsThemFromItsOwnCalls() async throws {
        let transport = FakeTransport()
        transport.enqueue(200, #"{"trips":[]}"#)
        let api = signedIn(transport)

        _ = try await api.myTrips()

        #expect(transport.paths == ["/v1/trips"])
        #expect(transport.requests[0].value(forHTTPHeaderField: "Authorization") == "Bearer account-token")
        let known = await api.signInProviders
        #expect(known.isEmpty)
    }

    @Test func asksForThemWhenTheLaunchStartsSignedInAndStaysSignedIn() async throws {
        let transport = FakeTransport()
        transport.enqueue(201, sessionWithGoogle)
        transport.enqueue(200, #"{"trips":[]}"#)
        let api = signedIn(transport)

        let providers = try await api.loadSignInProviders()
        #expect(providers == ["google"])
        let stillSignedIn = await api.isSignedIn
        #expect(stillSignedIn)

        // The session request carries no token, and later calls still carry the account's.
        _ = try await api.myTrips()
        #expect(transport.paths == ["/v1/session", "/v1/trips"])
        #expect(transport.requests[0].value(forHTTPHeaderField: "Authorization") == nil)
        #expect(transport.requests[1].value(forHTTPHeaderField: "Authorization") == "Bearer account-token")
    }

    @Test func asksOnceAndSigningOutAfterwardsReusesThatSession() async throws {
        let transport = FakeTransport()
        transport.enqueue(201, sessionWithGoogle)
        transport.enqueue(200, locationsBody)
        let api = signedIn(transport)

        _ = try await api.loadSignInProviders()
        _ = try await api.loadSignInProviders()
        await api.signOut()
        _ = try await api.searchLocations(query: "Lisbon")

        let known = await api.signInProviders
        #expect(known == ["google"])
        #expect(transport.paths == ["/v1/session", "/v1/locations/search"])
        #expect(transport.requests[1].value(forHTTPHeaderField: "Authorization") == "Bearer anonymous")
    }

    @Test func aDeploymentWithNoSignInIsAskedOnceToo() async throws {
        let transport = FakeTransport()
        transport.enqueueSession(token: "anonymous")
        let api = signedIn(transport)

        let first = try await api.loadSignInProviders()
        let second = try await api.loadSignInProviders()

        #expect(first.isEmpty)
        #expect(second.isEmpty)
        #expect(transport.paths == ["/v1/session"])
    }
}
