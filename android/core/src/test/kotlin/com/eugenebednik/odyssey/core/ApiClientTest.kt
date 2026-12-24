package com.eugenebednik.odyssey.core

import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketException
import java.net.UnknownHostException
import java.net.URI
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Runs [block] and returns the [ApiError] it threw, or null when it threw nothing. */
internal suspend fun errorOf(block: suspend () -> Unit): ApiError? = try {
    block()
    null
} catch (error: ApiError) {
    error
}

private const val BASE = "https://api.example.test"
private const val LOCATIONS = """{"results":[{"label":"Alfama · Lisbon","city":"Lisbon","lat":38.7118,"lng":-9.13}]}"""

private fun client(transport: HttpTransport, now: () -> Instant = { Instant.EPOCH }, account: String? = null) =
    ApiClient(BASE, transport, now, InMemoryAccountTokenStore(account))

private fun refusal(code: String, message: String = "x", details: String = "") = """{"error":{"code":"$code","message":"$message"$details}}"""

private fun HttpRequest.json(): JsonObject = OdysseyJson.parseToJsonElement(bodyText!!).jsonObject

// Twin of web/tests/unit/apiClient.test.ts and of APIClientTests.swift: sessions, the one retry
// after a 401, and what an error says.
@OptIn(ExperimentalCoroutinesApi::class)
class ApiClientTest {
    // region Happy path

    @Test
    fun `fetches a session then sends the bearer token`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession(token = "abc")
        transport.enqueue(200, LOCATIONS)

        assertEquals(listOf(LISBON), client(transport).searchLocations("Lisbon Alfama"))
        assertEquals(listOf("/v1/session", "/v1/locations/search"), transport.paths)

        val session = transport.requests[0]
        assertEquals("POST", session.method)
        assertNull(session.header("Authorization"))
        assertEquals("application/json", session.header("Content-Type"))
        assertEquals("application/json", session.header("Accept"))
        assertEquals("""{"client":"android"}""", session.bodyText)

        val search = transport.requests[1]
        assertEquals("$BASE/v1/locations/search", search.url)
        assertEquals("POST", search.method)
        assertEquals("Bearer abc", search.header("Authorization"))
        assertEquals("""{"query":"Lisbon Alfama"}""", search.bodyText)
    }

    // The iPhone's default is the Mac's localhost; the Android emulator reaches it at 10.0.2.2.
    @Test
    fun `default base url is the local api`() {
        assertEquals("http://10.0.2.2:8080", ApiClient.DEFAULT_BASE_URL)
    }

    @Test
    fun `reuses the token across calls`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, LOCATIONS)
        transport.enqueue(200, LOCATIONS)
        val api = client(transport)
        api.searchLocations("one")
        api.searchLocations("two")
        assertEquals(listOf("/v1/session", "/v1/locations/search", "/v1/locations/search"), transport.paths)
    }

    @Test
    fun `coordinates travel in the body never the url`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, """{"location":{"label":"Alfama · Lisbon","city":"Lisbon","lat":38.7118,"lng":-9.13}}""")

        assertEquals(LISBON, client(transport).reverseGeocode(LISBON.coordinate))
        val request = transport.requests[1]
        assertNull(URI(request.url).rawQuery)
        assertEquals("POST", request.method)
        val body = request.json()
        assertEquals(setOf("lat", "lng"), body.keys)
        assertEquals(38.7118, body["lat"]!!.jsonPrimitive.double)
        assertEquals(-9.13, body["lng"]!!.jsonPrimitive.double)
    }

    @Test
    fun `context and venue search endpoints`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, """{"weather":null,"daylight":{"sunrise":"07:21","sunset":"19:48","remainingMinutes":328},"timeZone":null}""")
        transport.enqueue(200, SEARCH_EXAMPLE)
        val api = client(transport)

        val context = api.context(Coordinate(1.0, 2.0), "2026-09-20T14:20")
        assertEquals("19:48", context.daylight?.sunset)
        assertNull(context.weather)
        val response = api.searchVenues(VenueSearchRequest(SearchLocation(1.0, 2.0), "2026-09-20T14:20", Radius(1.85, DistanceUnit.Km), "museums"))
        assertEquals(1, response.venues.size)
        assertEquals(listOf("/v1/session", "/v1/context", "/v1/venues/search"), transport.paths)
    }

    @Test
    fun `health needs no session`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(200, """{"status":"ok"}""")
        assertTrue(client(transport).health())
        assertEquals(listOf("/healthz"), transport.paths)
        assertNull(transport.requests[0].header("Authorization"))
    }

    // endregion

    // region Token lifecycle

    @Test
    fun `refreshes and retries once on 401`() = runTest {
        for (code in listOf("token_expired", "unauthenticated")) {
            val transport = FakeTransport()
            transport.enqueueSession(token = "old")
            transport.enqueue(401, refusal(code))
            transport.enqueueSession(token = "new")
            transport.enqueue(200, LOCATIONS)

            assertEquals(1, client(transport).searchLocations("Lisbon").size, code)
            assertEquals(listOf("/v1/session", "/v1/locations/search", "/v1/session", "/v1/locations/search"), transport.paths, code)
            assertEquals("Bearer old", transport.requests[1].header("Authorization"), code)
            assertEquals("Bearer new", transport.requests[3].header("Authorization"), code)
            // The retry re-sends the same payload.
            assertContentEquals(transport.requests[1].body, transport.requests[3].body, code)
        }
    }

    @Test
    fun `a second 401 is surfaced not looped`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession(token = "old")
        transport.enqueue(401, refusal("token_expired"))
        transport.enqueueSession(token = "new")
        transport.enqueue(401, refusal("unauthenticated", "still no"))
        val api = client(transport)
        val thrown = assertNotNull(errorOf { api.searchLocations("Lisbon") })
        assertEquals("unauthenticated" to 401, thrown.code to thrown.status)
        assertEquals(4, transport.requests.size)
    }

    @Test
    fun `refreshes proactively inside the expiry leeway`() = runTest {
        val transport = FakeTransport()
        // Expires at t=100; the clock reads t=80, inside the 30 s leeway.
        transport.enqueueSession(token = "short", expiresAt = "1970-01-01T00:01:40Z")
        transport.enqueue(200, LOCATIONS)
        transport.enqueueSession(token = "fresh")
        transport.enqueue(200, LOCATIONS)
        val api = client(transport, now = { Instant.ofEpochSecond(80) })
        api.searchLocations("one")
        api.searchLocations("two")
        assertEquals(listOf("/v1/session", "/v1/locations/search", "/v1/session", "/v1/locations/search"), transport.paths)
        assertEquals("Bearer fresh", transport.requests[3].header("Authorization"))
    }

    @Test
    fun `failed session request surfaces its error`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(429, refusal("rate_limited", "Slow down"), mapOf("Retry-After" to "42"))
        val api = client(transport)
        val thrown = assertNotNull(errorOf { api.searchLocations("Lisbon") })
        assertEquals("rate_limited" to 42, thrown.code to thrown.retryAfter)
        assertEquals(listOf("/v1/session"), transport.paths)
    }

    @Test
    fun `concurrent calls share one session request`() = runTest {
        val fake = FakeTransport()
        fake.enqueueSession()
        repeat(5) { fake.enqueue(200, LOCATIONS) }
        // Every request gives the others a turn first, so the five calls really overlap.
        val api = client({ request ->
            yield()
            fake.send(request)
        })
        (0 until 5).map { index -> async { api.searchLocations("q$index") } }.awaitAll()
        assertEquals(1, fake.paths.count { it == "/v1/session" })
        assertEquals(6, fake.paths.size)
    }

    @Test
    fun `and costs nothing when it does not answer`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(IOException("Failed to connect"))
        client(transport).warmUp()
        // And when it does, the first real question has its session.
        transport.enqueueSession()
        transport.enqueue(200, LOCATIONS)
        val api = client(transport)
        api.warmUp()
        api.searchLocations("Lisbon")
        assertEquals(1, transport.paths.drop(1).count { it == "/v1/session" })
    }

    // endregion

    // region Errors

    private suspend fun failing(status: Int, body: String, headers: Map<String, String> = emptyMap()): Pair<ApiError, FakeTransport> {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(status, body, headers)
        val api = client(transport)
        return assertNotNull(errorOf { api.searchLocations("x") }) to transport
    }

    @Test
    fun `maps the error envelope, including validation details and Retry-After`() = runTest {
        val (invalid) = failing(422, refusal("validation_failed", "The given data was invalid.", ""","details":{"radius.value":["Too large."]}"""))
        assertEquals("validation_failed" to 422, invalid.code to invalid.status)
        assertEquals(mapOf("radius.value" to listOf("Too large.")), invalid.details)
        assertEquals("Too large.", invalid.userMessage)

        val (busy, asked) = failing(429, refusal("rate_limited", "Slow down"), mapOf("Retry-After" to "17"))
        assertEquals("rate_limited" to 17, busy.code to busy.retryAfter)
        // It is not tried again by itself.
        assertEquals(2, asked.requests.size)
        assertNull(failing(429, refusal("rate_limited")).first.retryAfter)
    }

    @Test
    fun `does not retry non-auth errors`() = runTest {
        for (status in listOf(502, 503, 504)) {
            val (error, asked) = failing(status, refusal("upstream_failed", "Places is down."))
            assertEquals("upstream_failed" to status, error.code to error.status)
            assertEquals(2, asked.requests.size)
        }
    }

    @Test
    fun `survives non-JSON error bodies and network failures`() = runTest {
        assertEquals("server_error" to 413, failing(413, "<html>too big</html>").first.let { it.code to it.status })

        val transport = FakeTransport()
        transport.enqueue(UnknownHostException("Unable to resolve host \"api.example.test\""))
        val api = client(transport)
        val thrown = assertNotNull(errorOf { api.searchLocations("x") })
        assertEquals("network_error" to 0, thrown.code to thrown.status)
        // Neither the address nor what the library said goes any further.
        assertFalse("example.test" in thrown.message + thrown.cause)
        assertEquals("You seem to be offline.", thrown.userMessage)
    }

    /** Cut off on the way is not "offline": who reads that looks at their Wi-Fi, and it is on. */
    @Test
    fun aConnectionThatWasLostIsNotCalledOffline() = runTest {
        for (error in listOf(SocketException("Software caused connection abort"), ConnectException("Failed to connect to api.example.test"), IOException("unexpected end of stream"))) {
            val transport = FakeTransport()
            transport.enqueue(error)
            val api = client(transport)
            val thrown = assertNotNull(errorOf { api.searchLocations("x") })
            assertEquals(ApiError.LOST to "The connection was lost.", thrown.code to thrown.userMessage)
            assertTrue(thrown.canRetry)
            assertFalse("example.test" in thrown.message + thrown.cause)
        }
    }

    @Test
    fun `an answer that is not what the contract says is a fault of ours`() = runTest {
        val (error) = failing(200, """{"unexpected":true}""")
        assertEquals(ApiError.UNREADABLE, error.code)
        assertEquals("Something went wrong on our side. Try again in a moment.", error.userMessage)
    }

    @Test
    fun `cancellation is not reported as an api error`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(CancellationException("cancelled"))
        val api = client(transport)
        assertFailsWith<CancellationException> { api.searchLocations("x") }
    }

    // endregion

    // region Answers that take too long

    /** Gets a session, and then nothing. */
    private fun silent(session: Boolean = true) = HttpTransport { request ->
        if (session && request.path == "/v1/session") {
            HttpResponse(201, """{"token":"t","tokenType":"Bearer","expiresAt":"2099-01-01T00:00:00Z"}""".encodeToByteArray())
        } else {
            awaitCancellation()
        }
    }

    private suspend fun TestScope.secondsUntilTimeout(ask: suspend () -> Unit): Long {
        val before = currentTime
        assertEquals(ApiError.TIMEOUT to "It took too long.", errorOf(ask)?.let { it.code to it.userMessage })
        return (currentTime - before) / 1000
    }

    @Test
    fun `end by themselves, a search and a plan later than the rest`() = runTest {
        val api = client(silent())
        val search = VenueSearchRequest(SearchLocation(1.0, 2.0), "${DATE}T12:40", Radius(1.85, DistanceUnit.Km), "museums")
        val plan = PlanRequest(PlanOrigin(1.0, 2.0), "${DATE}T12:40", TravelMode.Walk, stops = emptyList())
        assertEquals(15, secondsUntilTimeout { api.context(Coordinate(1.0, 2.0), "${DATE}T12:40") })
        // They ask a language model first.
        assertEquals(35, secondsUntilTimeout { api.searchVenues(search) })
        assertEquals(35, secondsUntilTimeout { api.plan(plan) })
        // The very first answer can find the API asleep.
        assertEquals(30.seconds.inWholeSeconds, secondsUntilTimeout { client(silent(session = false)).searchLocations("x") })
    }

    @Test
    fun `the limit of the library reads the same`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(InterruptedIOException("timeout"))
        val api = client(transport)
        assertEquals(ApiError.TIMEOUT, errorOf { api.searchLocations("x") }?.code)
    }

    // endregion

    // region Which sign-in providers the deployment has

    private val sessionWithGoogle =
        """{"token":"anonymous","tokenType":"Bearer","expiresAt":"2099-01-01T00:00:00Z","signInProviders":["google"]}"""

    /** A client whose launch starts signed in: the token of an earlier launch is in the store. */
    private fun signedIn(transport: FakeTransport) = client(transport, account = "account-token")

    // The bug this guards: signed in, every call carries the account token and no session is ever
    // asked for, so the list stayed empty and signing out said that signing in is not set up.
    @Test
    fun `a launch that starts signed in never learns them from its own calls`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(200, """{"trips":[]}""")
        val api = signedIn(transport)
        api.myTrips()
        assertEquals(listOf("/v1/trips"), transport.paths)
        assertEquals("Bearer account-token", transport.requests[0].header("Authorization"))
        assertTrue(api.signInProviders.isEmpty())
    }

    @Test
    fun `asks for them when the launch starts signed in and stays signed in`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(201, sessionWithGoogle)
        transport.enqueue(200, """{"trips":[]}""")
        val api = signedIn(transport)
        assertEquals(listOf("google"), api.loadSignInProviders())
        assertTrue(api.isSignedIn)

        // The session request carries no token, and later calls still carry the account's.
        api.myTrips()
        assertEquals(listOf("/v1/session", "/v1/trips"), transport.paths)
        assertNull(transport.requests[0].header("Authorization"))
        assertEquals("Bearer account-token", transport.requests[1].header("Authorization"))
    }

    @Test
    fun `asks once and signing out afterwards reuses that session`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(201, sessionWithGoogle)
        transport.enqueue(200, LOCATIONS)
        val api = signedIn(transport)
        api.loadSignInProviders()
        api.loadSignInProviders()
        api.signOut()
        api.searchLocations("Lisbon")
        assertEquals(listOf("google"), api.signInProviders)
        assertEquals(listOf("/v1/session", "/v1/locations/search"), transport.paths)
        assertEquals("Bearer anonymous", transport.requests[1].header("Authorization"))
    }

    @Test
    fun `a deployment with no sign in is asked once too`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession(token = "anonymous")
        val api = signedIn(transport)
        assertEquals(emptyList(), api.loadSignInProviders())
        assertEquals(emptyList(), api.loadSignInProviders())
        assertEquals(listOf("/v1/session"), transport.paths)
    }

    // endregion

    // region Whose fault a 401 is

    @Test
    fun `a trip pass that is no longer good does not sign anybody out`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(401, refusal("not_a_member", "That trip pass is not valid any more."))
        val api = signedIn(transport)
        assertEquals("not_a_member", errorOf { api.trip("K7M2PQ4T", "old-pass") }?.code)
        assertTrue(api.isSignedIn)
        assertEquals(listOf("/v1/trips/K7M2PQ4T"), transport.paths)
        assertEquals("old-pass", transport.requests[0].header("X-Trip-Token"))
    }

    @Test
    fun `an account that is gone does`() = runTest {
        val store = InMemoryAccountTokenStore("account-token")
        val transport = FakeTransport()
        transport.enqueue(401, refusal("sign_in_required", "That account no longer exists."))
        transport.enqueue(201, sessionWithGoogle)
        transport.enqueue(401, refusal("sign_in_required", "That account no longer exists."))
        val api = ApiClient(BASE, transport, { Instant.EPOCH }, store)
        assertEquals("sign_in_required", errorOf { api.me() }?.code)
        assertFalse(api.isSignedIn)
        assertNull(store.read())
    }

    @Test
    fun `a guest who has to sign in is told so at once`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(401, refusal("sign_in_required", "Sign in first."))
        val api = client(transport)
        assertEquals("sign_in_required", errorOf { api.myTrips() }?.code)
        assertEquals(listOf("/v1/session", "/v1/trips"), transport.paths)
    }

    @Test
    fun `signing in keeps the account's token, and signing out forgets it`() = runTest {
        val store = InMemoryAccountTokenStore()
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, """{"token":"account-1","expiresAt":"2027-01-22T17:40:00Z","account":{"id":"account-ana","displayName":"Ana","email":"ana@example.com","provider":"google"}}""")
        val api = ApiClient(BASE, transport, { Instant.EPOCH }, store)
        assertEquals("Ana", api.signIn("google", "id-token", null).displayName)
        assertEquals("""{"provider":"google","idToken":"id-token"}""", transport.requests[1].bodyText)
        assertEquals("account-1" to true, store.read() to api.isSignedIn)
        api.signOut()
        assertEquals(null to false, store.read() to api.isSignedIn)
    }

    // endregion

    // region Trips

    private val tripBody = """
        {"trip":{"code":"K7M2PQ4T","name":"SoHo, Dec 23","shareUrl":"https://odyssey.example/t/K7M2PQ4T","expiresAt":"2027-01-22T17:40:00Z","youAreHost":true,
         "sharedPlan":{"title":"SoHo, Dec 23","setBy":"Ana","setAt":"2026-12-23T17:41:00Z","plan":{"date":"2026-12-23","mode":"walk","timeZone":"America/New_York",
          "stops":[{"name":"Market Hall","kind":"Food hall","lat":40.726276,"lng":-73.999308,"arrive":"12:45","depart":"13:45"}]}},
         "members":[{"id":"member-ana","displayName":"Ana","isHost":true,"isYou":true,"sharing":true,
          "position":{"lat":40.7233,"lng":-74.0,"accuracyM":12,"at":"2026-12-23T17:40:58Z"}},
          {"id":"member-ben","displayName":"Ben","isHost":false,"isYou":false,"sharing":false,"position":null}]}}
    """

    @Test
    fun `a position goes in the body, with the pass beside it`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, tripBody)
        val (trip, newPass) = client(transport).putPosition("K7M2PQ4T", "pass-1", 40.7233, -74.0, 12)
        assertNull(newPass)
        assertEquals(Coordinate(40.7233, -74.0), trip.you?.position?.coordinate)
        assertEquals(1, trip.pins.size)
        assertEquals("Market Hall", trip.sharedPlan?.plan?.stops?.single()?.name)
        val request = transport.requests[1]
        assertEquals("PUT" to "$BASE/v1/trips/K7M2PQ4T/me/position", request.method to request.url)
        assertEquals("pass-1", request.header("X-Trip-Token"))
        assertEquals("""{"lat":40.7233,"lng":-74.0,"accuracyM":12}""", request.bodyText)
    }

    @Test
    fun `a trip is started with its last day, and only the host moves it`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(201, tripBody.trimEnd().dropLast(1) + ""","tripToken":"pass-1"}""")
        transport.enqueue(200, tripBody.trimEnd().dropLast(1) + ""","tripToken":"pass-2"}""")
        transport.enqueue(403, refusal("not_the_host"))
        val api = client(transport)
        assertEquals("pass-1", api.createTrip("Lisbon with friends", "2026-12-28", LISBON_ZONE).tripToken)
        assertEquals("""{"name":"Lisbon with friends","lastDay":"2026-12-28","timeZone":"Europe/Lisbon"}""", transport.requests[1].bodyText)
        // The trip lives longer now, and so does the new pass.
        assertEquals("pass-2", api.changeLastDay("K7M2PQ4T", "pass-1", "2026-12-30", LISBON_ZONE).tripToken)
        val request = transport.requests[2]
        assertEquals("PATCH" to "$BASE/v1/trips/K7M2PQ4T", request.method to request.url)
        assertEquals("pass-1", request.header("X-Trip-Token"))
        assertEquals("""{"lastDay":"2026-12-30","timeZone":"Europe/Lisbon"}""", request.bodyText)
        assertEquals("not_the_host", errorOf { api.changeLastDay("K7M2PQ4T", "pass-1", "2026-12-30", LISBON_ZONE) }?.code)
    }

    @Test
    fun `reports, blocks and removals go to the person, and those of the day to the day`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        repeat(8) { transport.enqueue(200, tripBody) }
        transport.enqueue(409, refusal("organizer_reported", "The organizer cannot be reported to themselves. Block them, leave the trip, or write to us."))
        val api = client(transport)
        api.report("K7M2PQ4T", "pass-1", "01a2-7f63/..", ReportReason.Offensive)
        api.report("K7M2PQ4T", "pass-1", null, ReportReason.Unkind)
        api.dismissReports("K7M2PQ4T", "pass-1", "m2")
        api.dismissReports("K7M2PQ4T", "pass-1", null)
        api.setBlocked("K7M2PQ4T", "pass-1", "m2", true)
        api.setBlocked("K7M2PQ4T", "pass-1", "m2", false)
        api.removeMember("K7M2PQ4T", "pass-1", "m2")
        api.openInvite("K7M2PQ4T", "pass-1")
        val trip = "$BASE/v1/trips/K7M2PQ4T"
        val sent = transport.requests.drop(1)
        assertEquals(
            listOf(
                "POST $trip/members/01a2-7f63%2F%2E%2E/reports", "POST $trip/plan/reports", "DELETE $trip/members/m2/reports", "DELETE $trip/plan/reports",
                "PUT $trip/members/m2/block", "DELETE $trip/members/m2/block", "DELETE $trip/members/m2", "PATCH $trip",
            ),
            sent.map { "${it.method} ${it.url}" },
        )
        assertTrue(sent.all { it.header("X-Trip-Token") == "pass-1" })
        assertEquals(listOf("""{"reason":"offensive"}""", """{"reason":"unkind"}""", null, null, null, null, null, """{"inviteOpen":true}"""), sent.map { it.body?.decodeToString() })
        assertEquals(
            "The organizer cannot be reported to themselves. Block them, leave the trip, or write to us.",
            errorOf { api.report("K7M2PQ4T", "pass-1", "m1", ReportReason.Other) }?.userMessage,
        )
    }

    /** One request, with the passes of the trips in its body and nowhere else. */
    @Test
    fun `deleting the account sends the passes along, and never asks twice`() = runTest {
        val gone = FakeTransport()
        gone.enqueue(204, "")
        val api = signedIn(gone)
        api.deleteAccount(listOf("pass-1", "pass-2"))
        assertEquals("DELETE" to "$BASE/v1/me", gone.requests.single().let { it.method to it.url })
        assertEquals("""{"tripTokens":["pass-1","pass-2"]}""", gone.requests[0].bodyText)
        assertEquals("Bearer account-token", gone.requests[0].header("Authorization"))
        assertFalse(api.isSignedIn)

        // An earlier try got through. Asked again without the sign-in, the answer would say nothing.
        val lost = FakeTransport()
        lost.enqueue(401, refusal("sign_in_required", "That account no longer exists."))
        assertEquals("sign_in_required", errorOf { signedIn(lost).deleteAccount(emptyList()) }?.code)
        assertEquals(1, lost.requests.size)

        // The sign-in has run out: the account is still there, and signing in again is the way to it.
        val old = FakeTransport()
        old.enqueue(401, refusal("token_expired"))
        val expired = signedIn(old)
        assertEquals("token_expired", errorOf { expired.deleteAccount(emptyList()) }?.code)
        assertEquals(1 to false, old.requests.size to expired.isSignedIn)
        assertEquals("token_expired", errorOf { expired.deleteAccount(emptyList()) }?.code)
        assertEquals(1, old.requests.size)

        // Whatever passes by itself leaves everything as it was.
        val offline = FakeTransport()
        offline.enqueue(UnknownHostException("Unable to resolve host"))
        val away = signedIn(offline)
        assertEquals("network_error", errorOf { away.deleteAccount(emptyList()) }?.code)
        assertTrue(away.isSignedIn)

        val many = FakeTransport()
        many.enqueue(204, "")
        signedIn(many).deleteAccount((1..60).map { "pass-$it" })
        assertEquals(50, many.requests[0].json()["tripTokens"]!!.jsonArray.size)
    }

    @Test
    fun `the way to the group names the stop, and the clock at the place`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, """{"stop":{"index":1,"name":"Museum of Design","lat":40.72483,"lng":-74.011453,"arrive":"13:42","depart":"15:12"},"minutes":14,"distanceMeters":1120,"encodedPolyline":null,"estimated":true}""")
        val way = client(transport).memberRoute("K7M2PQ4T", "pass-1", HERE, TravelMode.Walk, "${DATE}T13:30", 1)
        assertEquals(14 to 1, way.minutes to way.stop.index)
        assertEquals("/v1/trips/K7M2PQ4T/me/route", transport.paths.last())
        assertEquals("""{"origin":{"lat":40.7233,"lng":-74.0},"mode":"walk","localTime":"${DATE}T13:30","stopIndex":1}""", transport.requests[1].bodyText)
    }

    @Test
    fun `whether an invite still leads anywhere - no is not an error, not knowing is`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, """{"open":true}""")
        transport.enqueue(404, refusal("trip_not_found"))
        transport.enqueue(410, refusal("trip_ended"))
        transport.enqueue(UnknownHostException("Unable to resolve host"))
        val api = client(transport)
        assertTrue(api.tripIsOpen("K7M2PQ4T"))
        assertEquals("GET" to "$BASE/v1/trips/K7M2PQ4T/open", transport.requests[1].let { it.method to it.url })
        assertFalse(api.tripIsOpen("K7M2PQ4T"))
        assertFalse(api.tripIsOpen("K7M2PQ4T"))
        assertEquals("network_error", errorOf { api.tripIsOpen("K7M2PQ4T") }?.code)
    }

    // endregion

    // region Your day

    private val request = PlanRequest(
        PlanOrigin(SOHO.lat, SOHO.lng, SOHO.label), "${DATE}T12:40", TravelMode.Walk, timeFormat = TimeFormat.H12,
        stops = listOf(ART, MARKET).map { DayPlanning.stopRequest(it, WallClock.parse("${DATE}T12:40")!!) },
    )

    @Test
    fun `a plan through the normal JSON path`() = runTest {
        val plan = answerPlan(request)
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, OdysseyJson.encodeToString(DayPlan.serializer(), plan))
        assertEquals(plan, client(transport).plan(request))
        assertEquals("/v1/plans", transport.paths.last())
        assertEquals(request, OdysseyJson.decodeFromString(PlanRequest.serializer(), transport.requests[1].bodyText!!))
    }

    @Test
    fun `its PDF comes as bytes, and a failure as an error like any other`() = runTest {
        val body = PlanPdfRequest(UnitSystem.Imperial, TimeFormat.H12, "SoHo", answerPlan(request))
        val transport = FakeTransport()
        transport.enqueueSession(token = "old")
        transport.enqueue(401, refusal("token_expired"))
        transport.enqueueSession(token = "new")
        transport.enqueue(200, "%PDF-1.7 fake", mapOf("Content-Type" to "application/pdf"))
        transport.enqueue(422, refusal("validation_failed", "Bad plan."))
        val api = client(transport)
        assertContentEquals("%PDF-1.7 fake".encodeToByteArray(), api.planPdf(body))
        assertEquals(listOf("/v1/session", "/v1/plans/pdf", "/v1/session", "/v1/plans/pdf"), transport.paths)
        assertTrue("application/pdf" in transport.requests[3].header("Accept")!!)
        assertEquals("validation_failed", errorOf { api.planPdf(body) }?.code)
    }

    @Test
    fun `a link is made from the title and the stops`() = runTest {
        val day = TripPlan(DATE, TravelMode.Walk, NEW_YORK, stops = listOf(TripStop("Market Hall", "Food hall", 40.7, -74.0, "12:45", "13:45")))
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(201, """{"sharedPlan":{"id":"K7M2PQ4TXH","shareUrl":"https://odyssey.example/p/K7M2PQ4TXH","expiresAt":"2027-01-22T17:40:00Z"}}""")
        val api = client(transport)
        assertEquals(CreatedPlanLink("K7M2PQ4TXH", "https://odyssey.example/p/K7M2PQ4TXH", "2027-01-22T17:40:00Z"), api.createPlanLink("SoHo, Dec 23", day))
        assertEquals("POST" to "/v1/plans/shared", transport.requests[1].let { it.method to it.path })
        val sent = transport.requests[1].json()
        assertEquals(setOf("title", "plan"), sent.keys)
        assertEquals(day, OdysseyJson.decodeFromJsonElement(TripPlan.serializer(), sent["plan"]!!))

        // Opened by somebody else: a GET, with nothing about them in it.
        transport.enqueue(200, """{"sharedPlan":{"id":"K7M2PQ4TXH","title":"SoHo, Dec 23","shareUrl":"https://odyssey.example/p/K7M2PQ4TXH","sharedAt":"2026-12-23T17:40:00Z","expiresAt":"2027-01-22T17:40:00Z","plan":{"date":"2026-12-23","mode":"walk","stops":[{"name":"Market Hall","kind":null,"lat":40.7,"lng":-74.0}]}}}""")
        assertEquals("SoHo, Dec 23", api.planLink("K7M2PQ4TXH").title)
        assertEquals("GET" to "$BASE/v1/plans/shared/K7M2PQ4TXH", transport.requests[2].let { it.method to it.url })
    }

    // endregion
}

/** What an error tells the person. */
class ApiErrorTest {
    private fun said(code: String, status: Int = 409, message: String = "x", retryAfter: Int? = null) =
        describeError(ApiError(code, status, message, retryAfter = retryAfter))

    @Test
    fun `quiet, non-technical copy`() {
        assertEquals("That was a lot at once. Try again in 9 seconds.", said("rate_limited", 429, retryAfter = 9))
        assertEquals("That was a lot at once. Try again in a moment.", said("rate_limited", 429))
        assertEquals("You seem to be offline.", said("network_error", 0))
        assertEquals("It took too long.", said("timeout", 0))
        assertEquals("I couldn't find that place. Try a city or neighbourhood.", said("location_not_found", 404))
    }

    // Every group-trip code used to land in the default branch, so an expired link and a full trip
    // both read "Please try again.", which suggests a retry that cannot work.
    @Test
    fun `names the group-trip failures`() {
        assertEquals("This invite doesn't work any more.", said("trip_not_found"))
        // Nobody can say who it was: it can have been over.
        assertEquals("This trip has ended.", said("trip_ended"))
        assertTrue("invite link" in said("not_a_member"))
        assertTrue("started this trip" in said("not_the_host"))
        assertEquals("This trip is full. Ask your friend to make room.", said("trip_full"))
    }

    @Test
    fun `passes on the API's own words rather than shrugging`() {
        assertEquals("You host as many trips as an account can hold.", said("some_new_code", message = "You host as many trips as an account can hold."))
        assertEquals("Please try again.", said("some_new_code", message = "   "))
    }

    // A 5xx can carry a driver error or a stack frame. Whatever the server said, it is not shown.
    @Test
    fun `never repeats a server side failure`() {
        val text = said("unknown_5xx", 503, "SQLSTATE[HY000] connection refused")
        assertFalse("SQLSTATE" in text)
        assertTrue("on our side" in text)
    }

    // A fault in our own code is not something a retry fixes.
    @Test
    fun `a fault of our own is not dressed as a passing one`() {
        assertTrue("Closing the app" in describeError(IllegalStateException("boom")))
        assertFalse(canRetry(IllegalStateException("boom")))
    }

    @Test
    fun `trying again is for trouble that passes by itself`() {
        for ((code, status) in listOf("network_error" to 0, "timeout" to 0, "rate_limited" to 429, "upstream_failed" to 502, "server_error" to 500)) {
            assertTrue(canRetry(ApiError(code, status)), code)
        }
        for ((code, status) in listOf("validation_failed" to 422, "trip_ended" to 410, "not_a_member" to 401, "sign_in_unavailable" to 503)) {
            assertFalse(canRetry(ApiError(code, status)), code)
        }
    }
}
