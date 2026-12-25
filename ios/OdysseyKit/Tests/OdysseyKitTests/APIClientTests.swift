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

        #expect(results == [LocationResult(label: "Alfama · Lisbon", lat: 38.7118, lng: -9.13)])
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

        #expect(location.label == "Alfama · Lisbon")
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

        #expect(thrown == APIError(code: "token_expired", status: 401, message: "still expired"))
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

        #expect(thrown == APIError(code: "rate_limited", status: 429, message: "Slow down", retryAfter: 42))
        #expect(transport.paths == ["/v1/session"])
    }

    // MARK: Error mapping

    @Test func validationErrorCarriesFieldDetails() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(422, #"{"error":{"code":"validation_failed","message":"The given data was invalid.","details":{"radius.value":["The radius is too large."]}}}"#)

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "x") }

        #expect(thrown == APIError(code: "validation_failed", status: 422, message: "The given data was invalid.", details: ["radius.value": ["The radius is too large."]]))
        #expect(thrown?.userMessage == "The radius is too large.")
    }

    @Test func rateLimitSurfacesRetryAfter() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(429, #"{"error":{"code":"rate_limited","message":"Too many requests."}}"#, headers: ["Retry-After": "17"])

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "x") }

        #expect(thrown == APIError(code: "rate_limited", status: 429, message: "Too many requests.", retryAfter: 17))
        #expect(thrown?.userMessage == "That was a lot at once. Try again in 17 seconds.")
        // 429 is not retried automatically.
        #expect(transport.requests.count == 2)
    }

    @Test func rateLimitWithoutHeader() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(429, #"{"error":{"code":"rate_limited","message":"Too many requests."}}"#)

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "x") }
        #expect(thrown == APIError(code: "rate_limited", status: 429, message: "Too many requests."))
    }

    @Test func locationNotFound() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(404, #"{"error":{"code":"location_not_found","message":"No match."}}"#)

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "zzzz") }

        #expect(thrown == APIError(code: "location_not_found", status: 404, message: "No match."))
        #expect(thrown?.userMessage == "I couldn't find that place. Try a city or neighbourhood.")
    }

    @Test(arguments: [502, 503, 504])
    func upstreamFailures(status: Int) async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(status, #"{"error":{"code":"upstream_failed","message":"Places is down."}}"#)

        let api = client(transport)
        #expect(await error { try await api.searchLocations(query: "x") } == APIError(code: "upstream_failed", status: status, message: "Places is down."))
    }

    @Test func serverErrorWithAnEnvelope() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(500, #"{"error":{"code":"server_error","message":"Something went wrong."}}"#)

        let api = client(transport)
        #expect(await error { try await api.searchLocations(query: "x") } == APIError(code: "server_error", status: 500, message: "Something went wrong."))
    }

    @Test func nonJsonErrorBodyStillMaps() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(413, "<html>too big</html>")

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "x") }
        #expect(thrown == APIError(code: "server_error", status: 413))
    }

    @Test func undecodableSuccessBodyIsADecodingError() async {
        let transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, #"{"unexpected":true}"#)

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "x") }
        #expect(thrown?.code == "decoding_failed")
        #expect(thrown?.canRetry == false)
    }

    @Test func transportFailuresAreWrapped() async {
        let transport = FakeTransport()
        transport.enqueue(error: URLError(.notConnectedToInternet))

        let api = client(transport)
        let thrown = await error { try await api.searchLocations(query: "x") }
        #expect(thrown == .offline)
        #expect(thrown?.userMessage == "You seem to be offline.")
    }

    /// Cut off on the way is not "offline": who reads that looks at their Wi-Fi, and it is on.
    @Test(arguments: [URLError.Code.networkConnectionLost, .cannotConnectToHost, .cannotFindHost, .secureConnectionFailed])
    func aConnectionThatWasLostIsNotCalledOffline(code: URLError.Code) async {
        let transport = FakeTransport()
        transport.enqueue(error: URLError(code))
        let thrown = await error { try await client(transport).searchLocations(query: "x") }
        #expect(thrown == .lost)
        #expect(thrown?.canRetry == true)
        #expect(thrown?.userMessage == "The connection was lost.")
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

    // MARK: Whose token it was that was refused

    // 401 is also how the API says "that is not your trip". It used to cost the person their
    // sign-in: opening a trip with an old pass signed them out.
    @Test func aTripPassThatIsNoLongerGoodDoesNotSignAnybodyOut() async {
        let transport = FakeTransport()
        transport.enqueue(401, #"{"error":{"code":"not_a_member","message":"That trip pass is not valid any more."}}"#)
        let api = signedIn(transport)

        #expect(await error { try await api.trip(code: "K7M2PQ4T", pass: "old-pass") }?.code == "not_a_member")

        #expect(await api.isSignedIn)
        #expect(transport.paths == ["/v1/trips/K7M2PQ4T"])
        #expect(transport.requests[0].value(forHTTPHeaderField: "X-Trip-Token") == "old-pass")
    }

    // MARK: Deleting the account

    @Test func theDeletionTakesTheTripPassesAlongFiftyAtMost() async throws {
        let transport = FakeTransport()
        transport.enqueue(204, "")
        let api = signedIn(transport)
        // 204 is what an older server says: nothing about Apple.
        #expect(try await api.deleteAccount(passes: (1...60).map { "pass-\($0)" }, apple: nil))
        #expect(transport.requests[0].httpMethod == "DELETE")
        #expect(transport.paths == ["/v1/me"])
        let sent = try JSONSerialization.jsonObject(with: transport.requests[0].httpBody ?? Data()) as? [String: [String]]
        #expect(sent?["tripTokens"]?.count == 50)
        #expect(await !api.isSignedIn)
    }

    @Test func whatAppleGaveGoesAlongAndTheAnswerSaysWhetherItsSignInEnded() async throws {
        let transport = FakeTransport()
        transport.enqueue(200, #"{"deleted":true,"signInEnded":true}"#)
        #expect(try await signedIn(transport).deleteAccount(passes: ["pass-1"], apple: AppleConfirmation(authorizationCode: "code-1", identityToken: "token-1")))
        let sent = try JSONSerialization.jsonObject(with: transport.requests[0].httpBody ?? Data()) as? [String: Any]
        #expect(sent?["apple"] as? [String: String] == ["authorizationCode": "code-1", "identityToken": "token-1"])
        #expect(sent?["tripTokens"] as? [String] == ["pass-1"])

        // Without it nothing is said of Apple, not even that there was nothing.
        transport.enqueue(200, #"{"deleted":true,"signInEnded":false}"#)
        #expect(try await !signedIn(transport).deleteAccount(passes: [], apple: nil))
        #expect(transport.requests[1].httpBody.map { String(decoding: $0, as: UTF8.self) } == #"{"tripTokens":[]}"#)
    }

    @Test func whoIsSignedInSaysWhetherAppleIsAskedBeforeTheAccountIsDeleted() async throws {
        let transport = FakeTransport(), api = signedIn(transport)
        for (body, asks) in [(#","confirmsWithApple":true"#, true), (#","confirmsWithApple":false"#, false), ("", nil)] as [(String, Bool?)] {
            transport.enqueue(200, #"{"account":{"id":"a1","displayName":"Ana","email":null,"provider":"apple"}\#(body)}"#)
            #expect(try await api.me().confirmsWithApple == asks)
        }
    }

    // MARK: Somebody who should not be there

    @Test func reportsBlocksAndRemovalsGoToThePersonAndThoseOfTheDayToTheDay() async throws {
        let transport = FakeTransport(), api = signedIn(transport), trip = "/v1/trips/K7M2PQ4T"
        let body = #"{"trip":{"code":"K7M2PQ4T","name":"SoHo","shareUrl":"https://odyssey.example/t/K7M2PQ4T","expiresAt":"2027-01-22T17:40:00Z","youAreHost":true,"members":[]}}"#
        for _ in 0..<8 { transport.enqueue(200, body) }
        _ = try await api.report(code: "K7M2PQ4T", pass: "pass-1", memberID: "m-2", reason: .offensive)
        _ = try await api.report(code: "K7M2PQ4T", pass: "pass-1", memberID: nil, reason: .unkind)
        _ = try await api.dismissReports(code: "K7M2PQ4T", pass: "pass-1", memberID: "m-2")
        _ = try await api.dismissReports(code: "K7M2PQ4T", pass: "pass-1", memberID: nil)
        _ = try await api.setBlocked(code: "K7M2PQ4T", pass: "pass-1", memberID: "m-2", blocked: true)
        _ = try await api.setBlocked(code: "K7M2PQ4T", pass: "pass-1", memberID: "m-2", blocked: false)
        _ = try await api.removeMember(code: "K7M2PQ4T", pass: "pass-1", memberID: "m-2")
        _ = try await api.openInvite(code: "K7M2PQ4T", pass: "pass-1")
        #expect(zip(transport.requests, transport.paths).map { "\($0.httpMethod ?? "") \($1)" } == [
            "POST \(trip)/members/m-2/reports", "POST \(trip)/plan/reports", "DELETE \(trip)/members/m-2/reports", "DELETE \(trip)/plan/reports",
            "PUT \(trip)/members/m-2/block", "DELETE \(trip)/members/m-2/block", "DELETE \(trip)/members/m-2", "PATCH \(trip)",
        ])
        #expect(transport.requests.allSatisfy { $0.value(forHTTPHeaderField: "X-Trip-Token") == "pass-1" })
        #expect(transport.requests.map { $0.httpBody.map { String(decoding: $0, as: UTF8.self) } ?? "" } == [
            #"{"reason":"offensive"}"#, #"{"reason":"unkind"}"#, "", "", "", "", "", #"{"inviteOpen":true}"#,
        ])
        // What the API says about it is said as it is.
        let says = "The organizer cannot be reported to themselves. Block them, leave the trip, or write to us."
        transport.enqueue(409, #"{"error":{"code":"organizer_reported","message":"\#(says)"}}"#)
        #expect(await error { try await api.report(code: "K7M2PQ4T", pass: "pass-1", memberID: "m-1", reason: .other) }?.userMessage == says)
    }

    /// An anonymous session would be told "sign in" as well, which would look like an account that is
    /// gone.
    @Test func aDeletionIsAskedWithTheSignInOnly() async {
        for code in ["token_expired", "sign_in_required"] {
            let transport = FakeTransport()
            transport.enqueue(401, #"{"error":{"code":"\#(code)","message":"x"}}"#)
            let api = signedIn(transport)
            #expect(await error { try await api.deleteAccount(passes: ["pass-1"], apple: nil) }?.code == code)
            #expect(transport.paths == ["/v1/me"])
            // It has run out: signing in again is the way to the account, which is still there.
            if code == "token_expired" {
                #expect(await !api.isSignedIn)
                #expect(await error { try await api.deleteAccount(passes: [], apple: nil) }?.code == "token_expired")
                #expect(transport.requests.count == 1)
            }
        }
        // Nothing came back: still signed in, to try again.
        let transport = FakeTransport()
        transport.enqueue(error: URLError(.timedOut))
        let api = signedIn(transport)
        #expect(await error { try await api.deleteAccount(passes: [], apple: nil) }?.code == "timeout")
        #expect(await api.isSignedIn)
    }

    @Test func anAccountThatIsGoneDoes() async {
        let gone = #"{"error":{"code":"sign_in_required","message":"That account no longer exists."}}"#
        let transport = FakeTransport()
        transport.enqueue(401, gone)
        transport.enqueue(201, sessionWithGoogle)
        transport.enqueue(401, gone)
        let store = InMemoryAccountTokenStore(token: "account-token")
        let api = APIClient(baseURL: base, transport: transport, now: { Date(timeIntervalSince1970: 0) }, accountStore: store)

        #expect(await error { try await api.me() }?.code == "sign_in_required")

        #expect(await !api.isSignedIn)
        #expect(store.read() == nil)
    }

    @Test func aGuestWhoHasToSignInIsToldSoAtOnce() async {
        let transport = FakeTransport()
        transport.enqueue(201, sessionWithGoogle)
        transport.enqueue(401, #"{"error":{"code":"sign_in_required","message":"Sign in first."}}"#)
        let api = client(transport)

        #expect(await error { try await api.myTrips() }?.code == "sign_in_required")

        // Another session would not change it.
        #expect(transport.paths == ["/v1/session", "/v1/trips"])
    }

    @Test func signingInKeepsTheTokenAndARefusedIdentityIsNotSentTwice() async throws {
        let transport = FakeTransport()
        transport.enqueueSession(token: "anonymous")
        transport.enqueue(401, #"{"error":{"code":"identity_rejected","message":"x"}}"#)
        transport.enqueue(200, #"{"token":"account-token","expiresAt":"2027-01-22T17:40:00Z","account":{"id":"1","displayName":"Ana","email":null,"provider":"apple"}}"#)
        transport.enqueue(200, #"{"trips":[]}"#)
        let store = InMemoryAccountTokenStore()
        let api = APIClient(baseURL: base, transport: transport, now: { Date(timeIntervalSince1970: 0) }, accountStore: store)

        #expect(await error { try await api.signIn(provider: "apple", idToken: "bad", name: nil) }?.code == "identity_rejected")
        #expect(transport.paths == ["/v1/session", "/v1/auth/sign-in"])

        let account = try await api.signIn(provider: "apple", idToken: "good", name: "Ana").account
        #expect(account.displayName == "Ana")
        #expect(store.read() == "account-token")
        _ = try await api.myTrips()
        #expect(transport.requests[3].value(forHTTPHeaderField: "Authorization") == "Bearer account-token")
    }
}

@Suite("APIClient: trips, plans and how long an answer may take")
struct APIClientRequestTests {
    private let transport = FakeTransport()
    private let api: APIClient
    private let time = WallClock(string: "2026-12-23T12:40")!

    init() {
        api = APIClient(
            baseURL: URL(string: "https://api.example.test")!, transport: transport, now: { Date(timeIntervalSince1970: 0) },
            accountStore: InMemoryAccountTokenStore()
        )
        transport.enqueueSession()
    }

    private func error(of body: () async throws -> some Sendable) async -> APIError? {
        do {
            _ = try await body()
            return nil
        } catch {
            return error as? APIError
        }
    }

    private func body(_ index: Int) throws -> [String: Any] {
        try #require(JSONSerialization.jsonObject(with: transport.requests[index].httpBody ?? Data()) as? [String: Any])
    }

    private var plan: PlanRequest {
        PlanRequest(
            origin: PlanOrigin(lat: 40.7233, lng: -74, label: "SoHo · New York"), localTime: "2026-12-23T12:40", mode: .walk, timeFormat: .h12,
            stops: [Fixtures.art, Fixtures.market].map { PlanRequestStop(venue: $0, at: time) }
        )
    }

    // MARK: Whether an invite still leads anywhere

    @Test func anInviteThatIsOpenIsAskedAboutWithAGet() async throws {
        transport.enqueue(200, #"{"open":true}"#)
        #expect(try await api.tripIsOpen(code: "K7M2PQ4T"))
        #expect(transport.paths.last == "/v1/trips/K7M2PQ4T/open")
        #expect(transport.requests.last?.httpMethod == "GET")
    }

    @Test(arguments: [(404, "trip_not_found"), (410, "trip_ended")])
    func noIsNotAnError(status: Int, code: String) async throws {
        transport.enqueue(status, #"{"error":{"code":"\#(code)","message":"x"}}"#)
        #expect(try await api.tripIsOpen(code: "K7M2PQ4T") == false)
    }

    @Test func notKnowingIs() async {
        transport.enqueue(error: URLError(.notConnectedToInternet))
        #expect(await error { try await api.tripIsOpen(code: "K7M2PQ4T") } == .offline)
    }

    @Test func aCodeOutOfALinkCannotLeadSomewhereElse() async throws {
        transport.enqueue(404, #"{"error":{"code":"trip_not_found","message":"x"}}"#)
        _ = try await api.tripIsOpen(code: "../me?x=1")
        let url = try #require(transport.requests.last?.url)
        #expect(url.query == nil)
        // Still one part of the path, between "trips" and "open".
        #expect(url.pathComponents.count == 5)
        #expect(url.pathComponents.last == "open")
        #expect(!url.absoluteString.contains(".."))
    }

    // MARK: The last day of a trip

    private let answeredTrip = #"{"code":"K7M2PQ4T","name":"x","shareUrl":"u","expiresAt":"2027-01-28T05:00:00Z","lastDay":"2026-12-28","timeZone":"America/New_York","endsAt":"2026-12-29T05:00:00Z","over":false,"now":"2026-12-23T17:40:00Z","youAreHost":true,"members":[]}"#

    @Test func aTripIsStartedWithItsLastDayAndTheClockOfThePlace() async throws {
        transport.enqueue(201, #"{"trip":\#(answeredTrip),"tripToken":"pass-1"}"#)
        let trip = try await api.createTrip(name: "SoHo", lastDay: "2026-12-28", timeZone: "America/New_York").trip
        #expect(try body(1) as? [String: String] == ["name": "SoHo", "lastDay": "2026-12-28", "timeZone": "America/New_York"])
        #expect(trip.endsAt == Fixtures.moment("2026-12-29T05:00:00Z") && trip.now == Fixtures.now && trip.over == false)
    }

    @Test func movingTheLastDayCanComeWithANewPass() async throws {
        transport.enqueue(200, #"{"trip":\#(answeredTrip),"tripToken":"pass-2"}"#)
        let answer = try await api.changeLastDay(code: "K7M2PQ4T", pass: "pass-1", lastDay: "2026-12-28", timeZone: "America/New_York")
        #expect(answer.tripToken == "pass-2" && answer.trip.lastDay == "2026-12-28")
        #expect(transport.requests[1].httpMethod == "PATCH")
        #expect(transport.paths.last == "/v1/trips/K7M2PQ4T")
        #expect(transport.requests[1].value(forHTTPHeaderField: "X-Trip-Token") == "pass-1")
        #expect(try body(1) as? [String: String] == ["lastDay": "2026-12-28", "timeZone": "America/New_York"])
    }

    // MARK: Positions and routes

    @Test func aPositionTravelsInTheBodyAndItsAccuracyOnlyWhenKnown() async throws {
        let answer = #"{"trip":{"code":"K7M2PQ4T","name":"x","shareUrl":"u","expiresAt":"2027-01-22T17:40:00Z","youAreHost":true,"members":[]}}"#
        transport.enqueue(200, answer)
        transport.enqueue(200, answer)
        _ = try await api.putPosition(code: "K7M2PQ4T", pass: "pass-1", lat: 40.7241, lng: -74.0012, accuracyM: 12)
        _ = try await api.putPosition(code: "K7M2PQ4T", pass: "pass-1", lat: 40.7241, lng: -74.0012, accuracyM: nil)
        #expect(transport.requests[1].httpMethod == "PUT")
        #expect(transport.requests[1].url?.absoluteString == "https://api.example.test/v1/trips/K7M2PQ4T/me/position")
        #expect(try body(1)["accuracyM"] as? Int == 12)
        #expect(Set(try body(2).keys) == ["lat", "lng"])
    }

    // MARK: Plans

    @Test func aPlanIsAskedForWithItsStopsAndTheirHours() async throws {
        transport.enqueue(200, String(decoding: try JSONEncoder().encode(Fixtures.answer(plan)), as: UTF8.self))
        #expect(try await api.plan(plan) == Fixtures.answer(plan))
        #expect(transport.paths.last == "/v1/plans")
        let sent = try body(1)
        // `keepOrder` only when it is wanted.
        #expect(Set(sent.keys) == ["origin", "localTime", "mode", "timeFormat", "stops"])
        let stop = try #require((sent["stops"] as? [[String: Any]])?.first)
        #expect(Set(stop.keys) == ["id", "name", "kind", "lat", "lng", "hours", "address", "knownFor", "tryThis"])
        let hours = try #require(stop["hours"] as? [String: Any])
        #expect(Set(hours.keys) == ["status", "alwaysOpen", "today"])
    }

    @Test func aPdfComesThroughTheSameSessionAndTheSameRetry() async throws {
        transport.enqueue(401, #"{"error":{"code":"token_expired","message":"x"}}"#)
        transport.enqueueSession(token: "new")
        transport.enqueue(200, "%PDF-1.7 fake")
        let day = Fixtures.answer(plan)
        let file = try await api.planPdf(PlanPdfRequest(units: .imperial, timeFormat: .h12, locationLabel: "SoHo", plan: day))
        #expect(String(decoding: file, as: UTF8.self) == "%PDF-1.7 fake")
        #expect(transport.paths == ["/v1/session", "/v1/plans/pdf", "/v1/session", "/v1/plans/pdf"])
        #expect(transport.requests[3].value(forHTTPHeaderField: "Accept")?.contains("application/pdf") == true)
        // The plan goes back exactly as received.
        let sent = try JSONDecoder().decode(PlanPdfRequest.self, from: transport.requests[3].httpBody ?? Data())
        #expect(sent.plan == day)
    }

    @Test func aPdfThatFailsSaysWhyInJson() async {
        transport.enqueue(422, #"{"error":{"code":"validation_failed","message":"Bad plan.","details":{"plan.stops":["Too many."]}}}"#)
        let day = Fixtures.answer(plan)
        #expect(await error { try await api.planPdf(PlanPdfRequest(units: .metric, locationLabel: "x", plan: day)) }?.userMessage == "Too many.")
    }

    // The one thing a link must never carry is where its maker was standing.
    @Test func aLinkIsMadeFromTheTitleAndTheStops() async throws {
        transport.enqueue(201, #"{"sharedPlan":{"id":"K7M2PQ4TXH","shareUrl":"https://odyssey.example/p/K7M2PQ4TXH","expiresAt":"2027-01-22T17:40:00Z"}}"#)
        let made = try await api.createPlanLink(title: "SoHo, Dec 23", plan: TripPlan(Fixtures.answer(plan), timeZone: Fixtures.newYorkZone))
        #expect(made.shareUrl == "https://odyssey.example/p/K7M2PQ4TXH")
        #expect(transport.paths.last == "/v1/plans/shared")
        let sent = try #require(try body(1)["plan"] as? [String: Any])
        #expect(try body(1)["title"] as? String == "SoHo, Dec 23")
        #expect(Set(sent.keys) == ["date", "mode", "timeZone", "startTime", "stops"])
        let stop = try #require((sent["stops"] as? [[String: Any]])?.first)
        #expect(Set(stop.keys) == ["name", "kind", "lat", "lng", "arrive", "depart"])
    }

    @Test func anExpiredLinkIsNotFound() async {
        transport.enqueue(404, #"{"error":{"code":"shared_plan_not_found","message":"That plan link has expired or is not valid."}}"#)
        #expect(await error { try await api.planLink(id: "K7M2PQ4TXH") }?.code == "shared_plan_not_found")
        #expect(transport.paths.last == "/v1/plans/shared/K7M2PQ4TXH")
    }

    @Test func routedTimesAreAskedForInTheBody() async throws {
        transport.enqueue(200, #"{"mode":"drive","source":"google","results":[{"id":"ChIJ…","minutes":7,"distanceMeters":2890,"estimated":false}]}"#)
        let answer = try await api.travelTimes(TravelTimesRequest(
            origin: Coordinate(lat: 38.7118, lng: -9.13), mode: .drive, destinations: [TravelDestination(id: "ChIJ…", lat: 38.7139, lng: -9.1334)]
        ))
        #expect(answer.results == [TravelTime(id: "ChIJ…", minutes: 7, distanceMeters: 2890, estimated: false)])
        #expect(transport.requests[1].url?.query == nil)
        #expect(Set(try body(1).keys) == ["origin", "mode", "destinations"])
        #expect(try body(1)["mode"] as? String == "drive")
    }

    // MARK: How long

    @Test func anAnswerThatTakesTooLongSaysSo() async {
        transport.enqueue(error: URLError(.timedOut))
        let slow = await error { try await api.searchLocations(query: "x") }
        #expect(slow == .tooSlow)
        #expect(slow?.userMessage == "It took too long.")
        #expect(slow?.canRetry == true)
    }

    @Test func aSearchMayTakeLongerItAsksALanguageModelFirst() async {
        for _ in 0..<2 { transport.enqueue(error: URLError(.timedOut)) }
        _ = await error { try await api.context(location: Coordinate(lat: 1, lng: 2), localTime: "2026-12-23T12:40") }
        _ = await error {
            try await api.searchVenues(VenueSearchRequest(
                location: SearchLocation(lat: 1, lng: 2), localTime: "2026-12-23T12:40", radius: Reach.default.radius, query: "museums"
            ))
        }
        #expect(transport.requests.map(\.timeoutInterval) == [30, 15, 35])
    }

    @Test func wakingTheApiEarlyIsTheSessionEverythingElseUses() async throws {
        await api.warmUp()
        transport.enqueue(200, #"{"results":[]}"#)
        _ = try await api.searchLocations(query: "x")
        #expect(transport.paths == ["/v1/session", "/v1/locations/search"])
    }

    @Test func andCostsNothingWhenItDoesNotAnswer() async {
        let asleep = FakeTransport()
        asleep.enqueue(error: URLError(.cannotConnectToHost))
        await APIClient(baseURL: URL(string: "https://api.example.test")!, transport: asleep, accountStore: InMemoryAccountTokenStore()).warmUp()
        #expect(asleep.paths == ["/v1/session"])
    }
}

@Suite("What an error tells the person")
struct APIErrorTests {
    private func says(_ code: String, _ status: Int = 409, _ message: String = "x") -> String {
        APIError(code: code, status: status, message: message).userMessage
    }

    @Test func tryingAgainIsForTroubleThatPassesByItself() {
        for passing in [APIError.offline, .tooSlow, .says("rate_limited", 429), .says("upstream_failed", 502), .says("server_error", 500)] {
            #expect(passing.canRetry, "\(passing.code)")
        }
        for lasting in [("validation_failed", 422), ("trip_ended", 410), ("not_a_member", 401), ("sign_in_unavailable", 503)] {
            #expect(!APIError.says(lasting.0, lasting.1).canRetry, "\(lasting.0)")
        }
    }

    // Every group-trip code used to end in "Please try again.", which says nothing and suggests a
    // retry that cannot work.
    @Test func namesTheGroupTripFailures() {
        #expect(says("trip_not_found") == "This invite doesn't work any more.")
        #expect(says("trip_ended") == "This trip has ended.")
        #expect(says("token_expired") == "Your sign-in has run out. Sign in again, then try once more.")
        #expect(says("not_a_member").contains("invite link"))
        #expect(says("not_the_host").contains("started this trip"))
        #expect(says("trip_full") == "This trip is full. Ask your friend to make room.")
    }

    @Test func passesOnTheApisOwnWordsRatherThanShrugging() {
        #expect(says("some_new_code", 409, "You host as many trips as an account can hold.") == "You host as many trips as an account can hold.")
        #expect(says("some_new_code", 409, "   ") == "Something went wrong. Please try again.")
    }

    // A 5xx can carry a driver error or a stack frame. Whatever the server said, it is not shown,
    // but it still says whose problem it is.
    @Test func neverRepeatsAServerSideFailure() {
        let said = says("unknown_5xx", 503, "SQLSTATE[HY000] connection refused")
        #expect(!said.contains("SQLSTATE"))
        #expect(said.contains("on our side"))
    }

    @Test func aFaultOfOurOwnIsNotDressedAsAPassingOne() {
        struct Bug: Error {}
        #expect(APIError.describe(Bug()).contains("Closing it and opening it again"))
        #expect(APIError.describe(APIError.offline) == "You seem to be offline.")
    }
}
