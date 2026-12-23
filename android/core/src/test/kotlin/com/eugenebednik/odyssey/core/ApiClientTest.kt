package com.eugenebednik.odyssey.core

import java.io.IOException
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** Runs [block] and returns the [ApiError] it threw, or null when it threw nothing. */
internal suspend fun errorOf(block: suspend () -> Unit): ApiError? = try {
    block()
    null
} catch (error: ApiError) {
    error
}

// Twin of APIClientTests.swift: sessions, auth retry, error mapping.
class ApiClientTest {
    private val base = "https://api.example.test"
    private val locationsBody = """{"results":[{"label":"Alfama · Lisbon","lat":38.7118,"lng":-9.13}]}"""

    private fun client(transport: HttpTransport, now: () -> Instant = { Instant.EPOCH }) =
        ApiClient(base, transport, now)

    // region Happy path

    @Test
    fun `fetches a session then sends the bearer token`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession(token = "abc")
        transport.enqueue(200, locationsBody)

        val results = client(transport).searchLocations("Lisbon Alfama")

        assertEquals(listOf(Fixtures.lisbon), results)
        assertEquals(listOf("/v1/session", "/v1/locations/search"), transport.paths)

        val session = transport.requests[0]
        assertEquals("POST", session.method)
        assertNull(session.header("Authorization"))
        assertEquals("application/json", session.header("Content-Type"))
        assertEquals("application/json", session.header("Accept"))
        assertEquals("""{"client":"android"}""", session.bodyText)

        val search = transport.requests[1]
        assertEquals("https://api.example.test/v1/locations/search", search.url)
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
        transport.enqueue(200, locationsBody)
        transport.enqueue(200, locationsBody)

        val api = client(transport)
        api.searchLocations("one")
        api.searchLocations("two")

        assertEquals(listOf("/v1/session", "/v1/locations/search", "/v1/locations/search"), transport.paths)
    }

    @Test
    fun `coordinates travel in the body never the url`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, """{"location":{"label":"Alfama · Lisbon","lat":38.7118,"lng":-9.13}}""")

        val location = client(transport).reverseGeocode(Coordinate(38.7118, -9.13))

        assertEquals(Fixtures.lisbon, location)
        val request = transport.requests[1]
        assertNull(java.net.URI(request.url).rawQuery)
        assertEquals("POST", request.method)
        val body = OdysseyJson.parseToJsonElement(request.bodyText!!).jsonObject
        assertEquals(setOf("lat", "lng"), body.keys)
        assertEquals(38.7118, body["lat"]!!.jsonPrimitive.double)
        assertEquals(-9.13, body["lng"]!!.jsonPrimitive.double)
    }

    @Test
    fun `context and venue search endpoints`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(
            200,
            """{"weather":null,"daylight":{"sunrise":"07:21","sunset":"19:48","remainingMinutes":328},"timeZone":null}""",
        )
        transport.enqueue(200, Fixtures.contractSearchJson)
        val api = client(transport)

        val context = api.context(Coordinate(1.0, 2.0), "2026-09-20T14:20")
        assertEquals("19:48", context.daylight?.sunset)
        assertNull(context.weather)

        val response = api.searchVenues(
            VenueSearchRequest(
                location = SearchLocation(1.0, 2.0), localTime = "2026-09-20T14:20",
                radius = Radius(2.0, DistanceUnit.Km), query = "museums",
            ),
        )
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
            transport.enqueue(401, """{"error":{"code":"$code","message":"nope"}}""")
            transport.enqueueSession(token = "new")
            transport.enqueue(200, locationsBody)

            val results = client(transport).searchLocations("Lisbon")

            assertEquals(1, results.size, code)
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
        transport.enqueue(401, """{"error":{"code":"token_expired","message":"expired"}}""")
        transport.enqueueSession(token = "new")
        transport.enqueue(401, """{"error":{"code":"token_expired","message":"still expired"}}""")

        val api = client(transport)
        val thrown = errorOf { api.searchLocations("Lisbon") }

        assertEquals(ApiError.TokenExpired("still expired"), thrown)
        assertEquals(4, transport.requests.size)
    }

    @Test
    fun `refreshes proactively inside the expiry leeway`() = runTest {
        val transport = FakeTransport()
        // Expires at t=100; the clock reads t=80, inside the 30 s leeway.
        transport.enqueueSession(token = "short", expiresAt = "1970-01-01T00:01:40Z")
        transport.enqueue(200, locationsBody)
        transport.enqueueSession(token = "fresh")
        transport.enqueue(200, locationsBody)

        val api = client(transport, now = { Instant.ofEpochSecond(80) })
        api.searchLocations("one")
        api.searchLocations("two")

        assertEquals(listOf("/v1/session", "/v1/locations/search", "/v1/session", "/v1/locations/search"), transport.paths)
        assertEquals("Bearer fresh", transport.requests[3].header("Authorization"))
    }

    @Test
    fun `failed session request surfaces its error`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(429, """{"error":{"code":"rate_limited","message":"Slow down"}}""", mapOf("Retry-After" to "42"))

        val api = client(transport)
        val thrown = errorOf { api.searchLocations("Lisbon") }

        assertEquals(ApiError.RateLimited(42.0, "Slow down"), thrown)
        assertEquals(listOf("/v1/session"), transport.paths)
    }

    // endregion

    // region Error mapping

    @Test
    fun `validation error carries field details`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(
            422,
            """{"error":{"code":"validation_failed","message":"The given data was invalid.","details":{"radius.value":["The radius is too large."]}}}""",
        )

        val api = client(transport)
        val thrown = errorOf { api.searchLocations("x") }

        assertEquals(
            ApiError.Validation("The given data was invalid.", mapOf("radius.value" to listOf("The radius is too large."))),
            thrown,
        )
        assertEquals("The radius is too large.", thrown?.userMessage)
    }

    @Test
    fun `rate limit surfaces retry after`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(429, """{"error":{"code":"rate_limited","message":"Too many requests."}}""", mapOf("Retry-After" to "17"))

        val api = client(transport)
        val thrown = errorOf { api.searchLocations("x") }

        assertEquals(ApiError.RateLimited(17.0, "Too many requests."), thrown)
        assertEquals("Too many requests — try again in 17s.", thrown?.userMessage)
        // 429 is not retried automatically.
        assertEquals(2, transport.requests.size)
    }

    @Test
    fun `rate limit without header`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(429, """{"error":{"code":"rate_limited","message":"Too many requests."}}""")

        val api = client(transport)
        assertEquals(ApiError.RateLimited(null, "Too many requests."), errorOf { api.searchLocations("x") })
    }

    @Test
    fun `location not found`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(404, """{"error":{"code":"location_not_found","message":"No match."}}""")

        val api = client(transport)
        val thrown = errorOf { api.searchLocations("zzzz") }

        assertEquals(ApiError.NotFound("location_not_found", "No match."), thrown)
        assertTrue(thrown!!.userMessage.contains("couldn’t find that place"))
    }

    @Test
    fun `upstream failures`() = runTest {
        for (status in listOf(502, 503, 504)) {
            val transport = FakeTransport()
            transport.enqueueSession()
            transport.enqueue(status, """{"error":{"code":"upstream_failed","message":"Places is down."}}""")

            val api = client(transport)
            assertEquals(ApiError.Upstream("Places is down."), errorOf { api.searchLocations("x") }, "status $status")
        }
    }

    @Test
    fun `server error with an envelope`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(500, """{"error":{"code":"server_error","message":"Something went wrong."}}""")

        val api = client(transport)
        assertEquals(ApiError.Server(500, "server_error", "Something went wrong."), errorOf { api.searchLocations("x") })
    }

    @Test
    fun `non json error body still maps`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(413, "<html>too big</html>")

        val api = client(transport)
        val thrown = assertIs<ApiError.Server>(errorOf { api.searchLocations("x") })
        assertEquals(413, thrown.status)
        assertEquals("server_error", thrown.code)
    }

    @Test
    fun `undecodable success body is a decoding error`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        transport.enqueue(200, """{"unexpected":true}""")

        val api = client(transport)
        assertIs<ApiError.Decoding>(errorOf { api.searchLocations("x") })
    }

    @Test
    fun `transport failures are wrapped`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(IOException("The Internet connection appears to be offline."))

        val api = client(transport)
        val thrown = assertIs<ApiError.Transport>(errorOf { api.searchLocations("x") })
        assertEquals("Can’t reach Odyssey. Check your connection.", thrown.userMessage)
    }

    @Test
    fun `cancellation is not reported as an api error`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(CancellationException("cancelled"))

        val api = client(transport)
        assertFailsWith<CancellationException> { api.searchLocations("x") }
    }

    @Test
    fun `concurrent calls share one session request`() = runTest {
        val fake = FakeTransport()
        fake.enqueueSession()
        repeat(5) { fake.enqueue(200, locationsBody) }
        // Every request gives the others a turn first, so the five calls really overlap.
        val transport = HttpTransport { request ->
            yield()
            fake.send(request)
        }

        val api = client(transport)
        (0 until 5).map { index -> async { api.searchLocations("q$index") } }.awaitAll()

        assertEquals(1, fake.paths.count { it == "/v1/session" })
        assertEquals(6, fake.paths.size)
    }

    // endregion

    // region Which sign-in providers the deployment has

    private val sessionWithGoogle =
        """{"token":"anonymous","tokenType":"Bearer","expiresAt":"2099-01-01T00:00:00Z","signInProviders":["google"]}"""

    /** A client whose launch starts signed in: the token of an earlier launch is in the store. */
    private fun signedIn(transport: FakeTransport) =
        ApiClient(base, transport, { Instant.EPOCH }, InMemoryAccountTokenStore("account-token"))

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
        transport.enqueue(200, locationsBody)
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

        val first = api.loadSignInProviders()
        val second = api.loadSignInProviders()

        assertTrue(first.isEmpty())
        assertTrue(second.isEmpty())
        assertEquals(listOf("/v1/session"), transport.paths)
    }

    // endregion
}
