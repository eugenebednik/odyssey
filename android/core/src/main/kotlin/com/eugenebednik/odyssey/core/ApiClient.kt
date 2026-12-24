package com.eugenebednik.odyssey.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.io.IOException
import java.io.InterruptedIOException
import java.net.NoRouteToHostException
import java.net.UnknownHostException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response

// region Errors

/** Anything that went wrong with a request. [code] is the API's own, or one of those below when there was no answer. */
class ApiError(
    val code: String,
    /** The HTTP status; 0 when no answer came. */
    val status: Int = 0,
    override val message: String = "Request failed.",
    val details: Map<String, List<String>> = emptyMap(),
    /** Seconds, from `Retry-After` on 429. */
    val retryAfter: Int? = null,
) : Exception(message) {
    /** Short, human copy. It never echoes server internals. */
    val userMessage: String
        get() = when (code) {
            OFFLINE -> "You seem to be offline."
            LOST -> "The connection was lost."
            TIMEOUT -> "It took too long."
            "rate_limited" ->
                if (retryAfter != null) "That was a lot at once. Try again in $retryAfter seconds." else "That was a lot at once. Try again in a moment."
            "location_not_found" -> "I couldn't find that place. Try a city or neighbourhood."
            "validation_failed" -> details.values.firstOrNull()?.firstOrNull() ?: message
            "upstream_failed" -> "Venue data is unavailable right now. Try again shortly."
            // Group trips and accounts.
            "trip_ended" -> "This trip has ended."
            "trip_not_found" -> "This invite doesn't work any more."
            "not_a_member" -> "Open the invite link again to rejoin this trip."
            "not_the_host" -> "Only the person who started this trip can do that."
            "trip_full" -> "This trip is full. Ask your friend to make room."
            "sign_in_required" -> "Sign in to start a group trip."
            "token_expired" -> "Your sign-in has run out. Sign in again, then try once more."
            "sign_in_unavailable" -> "That way of signing in is not set up yet."
            "identity_rejected" -> "That sign-in could not be verified. Try again."
            // The API writes its 4xx messages for people. A 5xx can carry internals (a driver's
            // SQLSTATE, a stack frame), and those are never shown, whatever the server said.
            else ->
                if (status in 400..499) message.trim().ifEmpty { "Please try again." } else "Something went wrong on our side. Try again in a moment."
        }

    /**
     * Whether doing exactly the same thing again can work: no connection, too many requests, or a
     * server that is having trouble. Everything else needs something to change first.
     */
    val canRetry: Boolean
        // A missing sign-in is a 503, but not a passing one: this deployment has no such sign-in.
        get() = code != "sign_in_unavailable" && (status == 0 || status == 429 || status >= 500)

    override fun toString(): String = "ApiError($code, $status)"

    companion object {
        /** No connection at all. */
        const val OFFLINE = "network_error"

        /** There is one, and nothing came back: "offline" would send people looking for the wrong thing. */
        const val LOST = "connection_lost"
        const val TIMEOUT = "timeout"

        /** It answered, but not with what the contract says. */
        const val UNREADABLE = "unreadable"
    }
}

/** What to tell somebody about any failure at all. One that is not the API's is a fault in our own code, and says so. */
fun describeError(error: Throwable): String =
    (error as? ApiError)?.userMessage ?: "Odyssey hit an unexpected problem. Closing the app and opening it again usually clears it."

fun canRetry(error: Throwable): Boolean = (error as? ApiError)?.canRetry == true

// endregion

// region Transport

class HttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val body: ByteArray? = null,
) {
    val bodyText: String? get() = body?.decodeToString()

    /** The path, for tests: `/v1/session`. */
    val path: String get() = java.net.URI(url).rawPath ?: ""

    fun header(name: String): String? = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

class HttpResponse(val status: Int, val body: ByteArray, headers: Map<String, String> = emptyMap()) {
    private val headers = headers.mapKeys { it.key.lowercase() }

    val text: String get() = body.decodeToString()

    fun header(name: String): String? = headers[name.lowercase()]
}

/** The seam tests use to replace the network. */
fun interface HttpTransport {
    suspend fun send(request: HttpRequest): HttpResponse
}

/**
 * OkHttp with nothing kept: no cookie jar, no disk cache. The app keeps no user data, and the
 * session token travels in a header the caller sets on every request.
 */
class OkHttpTransport(private val client: OkHttpClient = defaultClient()) : HttpTransport {
    override suspend fun send(request: HttpRequest): HttpResponse = suspendCancellableCoroutine { continuation ->
        val builder = Request.Builder().url(request.url)
        request.headers.forEach { (name, value) -> builder.header(name, value) }
        val type = request.header("Content-Type")?.toMediaTypeOrNull()
        val body = request.body?.toRequestBody(type)
            ?: if (request.method in setOf("POST", "PUT", "PATCH")) ByteArray(0).toRequestBody(type) else null
        builder.method(request.method, body)

        val call = client.newCall(builder.build())
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                val result = response.use {
                    HttpResponse(it.code, it.body.bytes(), it.headers.toMap())
                }
                continuation.resume(result)
            }
        })
    }

    companion object {
        /** Its own limits lie above those of [ApiClient], which knows how long each question may take. */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .callTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()
    }
}

// endregion

// region API surface

/**
 * What the planner needs from the backend; [ApiClient] in production, fakes in tests. A request
 * nobody is waiting for any more is stopped by cancelling the coroutine that made it.
 */
interface OdysseyApi {
    suspend fun searchLocations(query: String): List<LocationResult>
    suspend fun reverseGeocode(coordinate: Coordinate): LocationResult
    suspend fun context(location: Coordinate, localTime: String): ContextResponse
    suspend fun searchVenues(request: VenueSearchRequest): VenueSearchResponse
    suspend fun travelTimes(request: TravelTimesRequest): TravelTimesResponse
    suspend fun plan(request: PlanRequest): DayPlan

    /** The bytes of a PDF. */
    suspend fun planPdf(request: PlanPdfRequest): ByteArray

    /** Makes /p/{id}: the stops and their times, for 30 days, for anyone who has the link. */
    suspend fun createPlanLink(title: String, plan: TripPlan): CreatedPlanLink

    /** Opens /p/{id}. An expired link and a wrong one both come back as `shared_plan_not_found`. */
    suspend fun planLink(id: String): PlanLink

    /** Gets the session before anybody needs it, which also wakes the API. Never throws. */
    suspend fun warmUp()
}

/** What the group trip needs from it. */
interface TripApi {
    val isSignedIn: Boolean

    /** Which providers this deployment can use; empty until a session response has been read. */
    val signInProviders: List<String>
    suspend fun loadSignInProviders(): List<String>
    suspend fun signIn(provider: String, idToken: String, name: String?): Account
    fun signOut()
    suspend fun me(): Account

    /**
     * Takes the person out of every trip these passes are for as well, in the same step. When it throws, the
     * account is still there, but for one answer: `sign_in_required` to somebody who [isSignedIn] means
     * that there is no such account any more.
     */
    suspend fun deleteAccount(tripTokens: List<String>)

    /** [timeZone] is the clock [lastDay] is on. */
    suspend fun createTrip(name: String, lastDay: String, timeZone: String): TripResponse
    suspend fun myTrips(): List<Trip>
    suspend fun joinTrip(code: String, displayName: String): TripResponse

    /**
     * Whether an invite still leads anywhere, asked before anybody types a name for it. The answer
     * is yes or no: not what the trip is called, whose it is, or how many are in it.
     */
    suspend fun tripIsOpen(code: String): Boolean
    suspend fun trip(code: String, pass: String): TripAnswer
    suspend fun putPosition(code: String, pass: String, lat: Double, lng: Double, accuracyM: Int?): TripAnswer
    suspend fun stopSharing(code: String, pass: String): TripAnswer
    suspend fun leaveTrip(code: String, pass: String)
    suspend fun endTrip(code: String, pass: String)

    /** The host only. [timeZone] counts for a trip that has none of its own. */
    suspend fun changeLastDay(code: String, pass: String, lastDay: String, timeZone: String): TripAnswer
    suspend fun sharePlan(code: String, pass: String, title: String, plan: TripPlan): TripAnswer
    suspend fun unsharePlan(code: String, pass: String): TripAnswer
    suspend fun memberRoute(code: String, pass: String, origin: Coordinate, mode: TravelMode, localTime: String, stopIndex: Int? = null): MemberRoute

    /** To the person who started the trip. Null [memberId] = the day on it. */
    suspend fun report(code: String, pass: String, memberId: String?, reason: ReportReason): TripAnswer

    /** The host has looked at it, and everything is fine. */
    suspend fun dismissReports(code: String, pass: String, memberId: String?): TripAnswer
    suspend fun setBlocked(code: String, pass: String, memberId: String, blocked: Boolean): TripAnswer

    /** The host only. It closes the invite as well. */
    suspend fun removeMember(code: String, pass: String, memberId: String): TripAnswer

    /** The host only. */
    suspend fun openInvite(code: String, pass: String): TripAnswer
}

// endregion

// region Client

class ApiClient(
    baseUrl: String = DEFAULT_BASE_URL,
    private val transport: HttpTransport = OkHttpTransport(),
    private val now: () -> Instant = { Instant.now() },
    private val accountStore: AccountTokenStoring = InMemoryAccountTokenStore(),
    private val client: ClientKind = ClientKind.Android,
) : OdysseyApi, TripApi, LegalFetching {
    private val baseUrl = baseUrl.trimEnd('/')

    // The anonymous session token lives in memory only, never on disk.
    @Volatile private var session: Session? = null
    private val sessionLock = Mutex()

    /**
     * Set while signed in, and kept by [accountStore] so an account survives a relaunch. Snapshot state: the
     * Menu offers "Sign out" for as long as there is one.
     */
    private var accountToken: String? by mutableStateOf(accountStore.read())

    /**
     * Which sign-in providers this deployment can use, learned from the session response. Empty
     * until the first session: the honest answer, and better than offering a button that can
     * only fail.
     */
    @Volatile private var providers: List<String> = emptyList()

    /** Whether a session response has been read yet: only that says which providers exist. */
    @Volatile private var providersKnown = false

    override val isSignedIn: Boolean get() = accountToken != null

    override val signInProviders: List<String> get() = providers

    /**
     * The same list, asked for when no session response has been read yet. A launch that starts
     * signed in sends its account token with every call and never asks for a session, so the
     * list would still be empty at the one moment it is needed: right after signing out, when
     * the trip screen would then say that signing in is not set up.
     */
    override suspend fun loadSignInProviders(): List<String> {
        if (providersKnown) return providers
        return freshSession(force = true).signInProviders
    }

    // region Accounts

    /**
     * Exchanges an identity token from Google (or Apple) for an Odyssey session that carries the
     * account. The API verifies the token's signature against the provider's published keys
     * before believing any of it.
     */
    override suspend fun signIn(provider: String, idToken: String, name: String?): Account {
        val body = buildJsonObject {
            put("provider", provider)
            put("idToken", idToken)
            if (!name.isNullOrEmpty()) put("name", name)
        }
        val response = perform(makeRequest("v1/auth/sign-in", encode(body), validToken()))
        if (response.status !in 200..299) throw error(response)

        val result = decode(SignInResult.serializer(), response)
        accountToken = result.token
        accountStore.write(result.token)
        return result.account
    }

    override fun signOut() {
        accountToken = null
        accountStore.write(null)
    }

    override suspend fun me(): Account = decode(AccountWrapper.serializer(), send("v1/me", null, method = "GET")).account

    /**
     * Erasure: the account, its trips, and everyone's positions in them. Asked once and with the sign-in
     * only, unlike [send]: an anonymous session would be told `sign_in_required` as well, and that would
     * look like an account that is gone.
     */
    override suspend fun deleteAccount(tripTokens: List<String>) {
        val token = accountToken ?: throw ApiError("token_expired", 401)
        val body = encode(DeletionBody.serializer(), DeletionBody(tripTokens.take(MAX_TRIP_TOKENS)))
        val response = perform(makeRequest("v1/me", body, token, "DELETE"))
        if (response.status in 200..299) return signOut()
        val error = error(response)
        // The sign-in has run out. The account is still there, and signing in again is the way to it.
        if (response.status == 401 && error.code != "sign_in_required") signOut()
        throw error
    }

    // endregion

    // region Group trips

    override suspend fun createTrip(name: String, lastDay: String, timeZone: String): TripResponse {
        val body = buildJsonObject {
            put("name", name)
            put("lastDay", lastDay)
            put("timeZone", timeZone)
        }
        return decode(TripResponse.serializer(), send("v1/trips", encode(body)))
    }

    override suspend fun myTrips(): List<Trip> = decode(TripsWrapper.serializer(), send("v1/trips", null, method = "GET")).trips

    override suspend fun joinTrip(code: String, displayName: String): TripResponse = decode(
        TripResponse.serializer(),
        send("v1/trips/${Url.pathSegment(code)}/join", encode(buildJsonObject { put("displayName", displayName) })),
    )

    override suspend fun tripIsOpen(code: String): Boolean = try {
        send("v1/trips/${Url.pathSegment(code)}/open", null, method = "GET")
        true
    } catch (error: ApiError) {
        if (error.code != "trip_not_found" && error.code != "trip_ended") throw error
        false
    }

    override suspend fun trip(code: String, pass: String): TripAnswer =
        decode(TripAnswer.serializer(), send("v1/trips/${Url.pathSegment(code)}", null, method = "GET", headers = pass(pass)))

    /** Overwrites the one position held for you. There is no second row to write. */
    override suspend fun putPosition(code: String, pass: String, lat: Double, lng: Double, accuracyM: Int?): TripAnswer {
        val body = encode(PositionBody.serializer(), PositionBody(lat, lng, accuracyM))
        return decode(
            TripAnswer.serializer(),
            send("v1/trips/${Url.pathSegment(code)}/me/position", body, method = "PUT", headers = pass(pass)),
        )
    }

    /** Withdrawing: the coordinates are erased on the server, not merely no longer sent. */
    override suspend fun stopSharing(code: String, pass: String): TripAnswer = decode(
        TripAnswer.serializer(),
        send("v1/trips/${Url.pathSegment(code)}/me/position", null, method = "DELETE", headers = pass(pass)),
    )

    override suspend fun leaveTrip(code: String, pass: String) {
        send("v1/trips/${Url.pathSegment(code)}/me", null, method = "DELETE", headers = pass(pass))
    }

    override suspend fun endTrip(code: String, pass: String) {
        send("v1/trips/${Url.pathSegment(code)}", null, method = "DELETE", headers = pass(pass))
    }

    override suspend fun changeLastDay(code: String, pass: String, lastDay: String, timeZone: String): TripAnswer {
        val body = buildJsonObject {
            put("lastDay", lastDay)
            put("timeZone", timeZone)
        }
        return decode(TripAnswer.serializer(), send("v1/trips/${Url.pathSegment(code)}", encode(body), method = "PATCH", headers = pass(pass)))
    }

    /**
     * Puts the day plan on the trip, where everyone in it sees the same one. A trip holds one, so
     * this replaces whatever was there.
     */
    override suspend fun sharePlan(code: String, pass: String, title: String, plan: TripPlan): TripAnswer {
        val body = encode(TitledPlan.serializer(), TitledPlan(title, plan))
        return decode(
            TripAnswer.serializer(),
            send("v1/trips/${Url.pathSegment(code)}/plan", body, method = "PUT", headers = pass(pass)),
        )
    }

    /**
     * Your own way to where the group is going. Without [stopIndex] the server reads the plan's
     * timetable, so three clients cannot disagree about where the group is.
     */
    override suspend fun memberRoute(
        code: String,
        pass: String,
        origin: Coordinate,
        mode: TravelMode,
        localTime: String,
        stopIndex: Int?,
    ): MemberRoute {
        val body = encode(MemberRouteBody.serializer(), MemberRouteBody(origin, mode.wire, localTime, stopIndex))
        return decode(
            MemberRoute.serializer(),
            send("v1/trips/${Url.pathSegment(code)}/me/route", body, headers = pass(pass)),
        )
    }

    override suspend fun unsharePlan(code: String, pass: String): TripAnswer = decode(
        TripAnswer.serializer(),
        send("v1/trips/${Url.pathSegment(code)}/plan", null, method = "DELETE", headers = pass(pass)),
    )

    override suspend fun report(code: String, pass: String, memberId: String?, reason: ReportReason): TripAnswer =
        decode(TripAnswer.serializer(), send(reportsOf(code, memberId), encode(buildJsonObject { put("reason", reason.wire) }), headers = pass(pass)))

    override suspend fun dismissReports(code: String, pass: String, memberId: String?): TripAnswer =
        decode(TripAnswer.serializer(), send(reportsOf(code, memberId), null, method = "DELETE", headers = pass(pass)))

    override suspend fun setBlocked(code: String, pass: String, memberId: String, blocked: Boolean): TripAnswer =
        decode(TripAnswer.serializer(), send("${memberOf(code, memberId)}/block", null, method = if (blocked) "PUT" else "DELETE", headers = pass(pass)))

    override suspend fun removeMember(code: String, pass: String, memberId: String): TripAnswer =
        decode(TripAnswer.serializer(), send(memberOf(code, memberId), null, method = "DELETE", headers = pass(pass)))

    override suspend fun openInvite(code: String, pass: String): TripAnswer = decode(
        TripAnswer.serializer(),
        send("v1/trips/${Url.pathSegment(code)}", encode(buildJsonObject { put("inviteOpen", true) }), method = "PATCH", headers = pass(pass)),
    )

    private fun memberOf(code: String, id: String) = "v1/trips/${Url.pathSegment(code)}/members/${Url.pathSegment(id)}"

    /** Null [id] = those about the day on the trip. */
    private fun reportsOf(code: String, id: String?) = if (id == null) "v1/trips/${Url.pathSegment(code)}/plan/reports" else "${memberOf(code, id)}/reports"

    private fun pass(token: String) = mapOf("X-Trip-Token" to token)

    // endregion

    // region Endpoints

    suspend fun health(): Boolean {
        val response = perform(HttpRequest("GET", url("healthz"), mapOf("Accept" to "application/json")))
        if (response.status !in 200..299) throw error(response)
        return decode(Health.serializer(), response).status == "ok"
    }

    override suspend fun searchLocations(query: String): List<LocationResult> =
        post("v1/locations/search", LocationSearchRequest.serializer(), LocationSearchRequest(query), LocationSearchResponse.serializer())
            .results

    override suspend fun reverseGeocode(coordinate: Coordinate): LocationResult =
        post("v1/locations/reverse", Coordinate.serializer(), coordinate, ReverseGeocodeResponse.serializer()).location

    override suspend fun context(location: Coordinate, localTime: String): ContextResponse =
        post("v1/context", ContextRequest.serializer(), ContextRequest(location, localTime), ContextResponse.serializer())

    override suspend fun searchVenues(request: VenueSearchRequest): VenueSearchResponse =
        post("v1/venues/search", VenueSearchRequest.serializer(), request, VenueSearchResponse.serializer(), SLOW_TIMEOUT)

    override suspend fun travelTimes(request: TravelTimesRequest): TravelTimesResponse =
        post("v1/travel-times", TravelTimesRequest.serializer(), request, TravelTimesResponse.serializer())

    override suspend fun plan(request: PlanRequest): DayPlan =
        post("v1/plans", PlanRequest.serializer(), request, DayPlan.serializer(), SLOW_TIMEOUT)

    override suspend fun planPdf(request: PlanPdfRequest): ByteArray =
        send("v1/plans/pdf", encode(PlanPdfRequest.serializer(), request), timeout = SLOW_TIMEOUT, accept = "application/pdf, application/json").body

    override suspend fun createPlanLink(title: String, plan: TripPlan): CreatedPlanLink {
        val body = encode(TitledPlan.serializer(), TitledPlan(title.take(80), plan))
        return decode(PlanLinkCreatedWrapper.serializer(), send("v1/plans/shared", body)).sharedPlan
    }

    override suspend fun planLink(id: String): PlanLink =
        decode(PlanLinkWrapper.serializer(), send("v1/plans/shared/${Url.pathSegment(id)}", null, method = "GET")).sharedPlan

    /**
     * The About / Legal text. Cacheable and unauthenticated: this request deliberately carries
     * no Authorization header, and revalidates with `If-None-Match`.
     */
    override suspend fun legal(ifNoneMatch: String?): LegalFetch {
        val headers = buildMap {
            put("Accept", "application/json")
            if (!ifNoneMatch.isNullOrEmpty()) put("If-None-Match", ifNoneMatch)
        }
        val response = perform(HttpRequest("GET", url("v1/legal"), headers))
        if (response.status == 304) return LegalFetch.NotModified
        if (response.status !in 200..299) throw error(response)
        return LegalFetch.Modified(decode(LegalContent.Serializer, response), response.header("ETag"))
    }

    // endregion

    // region Plumbing

    override suspend fun warmUp() {
        try {
            validToken()
        } catch (_: ApiError) {
            // The first real question asks again.
        }
    }

    private suspend fun <B, R> post(
        path: String,
        bodySerializer: KSerializer<B>,
        body: B,
        responseSerializer: KSerializer<R>,
        timeout: Duration = TIMEOUT,
    ): R = decode(responseSerializer, send(path, encode(bodySerializer, body), timeout = timeout))

    /**
     * The one authenticated request path: every endpoint shares the Bearer token, the single 401
     * refresh-and-retry and the error mapping.
     */
    private suspend fun send(
        path: String,
        payload: ByteArray?,
        method: String = "POST",
        headers: Map<String, String> = emptyMap(),
        timeout: Duration = TIMEOUT,
        accept: String = "application/json",
    ): HttpResponse {
        var token = validToken()
        var response = perform(makeRequest(path, payload, token, method, headers, accept), timeout)

        // A rejected token is replaced once; a second 401 is surfaced to the caller.
        if (response.status == 401 && sessionIsDead(error(response))) {
            // A dead account token cannot be refreshed (the person has to sign in again), so it
            // is dropped and the retry goes out on a fresh anonymous session.
            if (accountToken != null) signOut()
            session = null
            token = validToken()
            response = perform(makeRequest(path, payload, token, method, headers, accept), timeout)
        }

        if (response.status !in 200..299) throw error(response)
        return response
    }

    /**
     * 401 is also the answer to a trip pass that is no longer good, and to a guest asking for
     * something that needs an account. Neither says anything about the token that was sent: taking
     * them for a dead session signed people out because of an old trip.
     */
    private fun sessionIsDead(error: ApiError): Boolean = when (error.code) {
        "not_a_member" -> false
        "sign_in_required" -> accountToken != null
        else -> true
    }

    private suspend fun validToken(): String {
        // Signed in: that token stands in for the session and lasts far longer.
        accountToken?.let { return it }
        currentSession()?.let { return it.token }
        return freshSession(force = false).token
    }

    private fun currentSession(): Session? = session?.takeIf {
        it.expiresAt.epochSecond - now().epochSecond > EXPIRY_LEEWAY_SECONDS
    }

    /**
     * Asks for an anonymous session and keeps it. Concurrent callers share one request: the
     * second waits for the first and then finds the session it fetched.
     */
    private suspend fun freshSession(force: Boolean): Session = sessionLock.withLock {
        if (!force) currentSession()?.let { return@withLock it }
        val fresh = requestSession()
        session = fresh
        providers = fresh.signInProviders
        providersKnown = true
        fresh
    }

    private suspend fun requestSession(): Session {
        val response = perform(makeRequest("v1/session", encode(SessionRequest.serializer(), SessionRequest(client)), null), SESSION_TIMEOUT)
        if (response.status !in 200..299) throw error(response)
        return decode(Session.serializer(), response)
    }

    private fun url(path: String) = "$baseUrl/$path"

    private fun makeRequest(
        path: String,
        payload: ByteArray?,
        token: String?,
        method: String = "POST",
        headers: Map<String, String> = emptyMap(),
        accept: String = "application/json",
    ): HttpRequest {
        val all = linkedMapOf("Content-Type" to "application/json", "Accept" to accept)
        if (token != null) all["Authorization"] = "Bearer $token"
        all.putAll(headers)
        return HttpRequest(method, url(path), all, payload)
    }

    private suspend fun perform(request: HttpRequest, timeout: Duration = TIMEOUT): HttpResponse = try {
        withTimeoutOrNull(timeout) { transport.send(request) } ?: throw ApiError(ApiError.TIMEOUT, message = "The request took too long.")
    } catch (error: ApiError) {
        throw error
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: InterruptedIOException) {
        throw ApiError(ApiError.TIMEOUT, message = "The request took too long.")
    } catch (error: Exception) {
        // Its message can hold the address, so it goes no further. A phone without a connection cannot
        // even look the server up.
        if (error is UnknownHostException || error is NoRouteToHostException) throw ApiError(ApiError.OFFLINE, message = "Network request failed.")
        throw ApiError(ApiError.LOST, message = "The connection was lost.")
    }

    // endregion

    // region Bodies and wrappers

    @Serializable private data class AccountWrapper(val account: Account)
    @Serializable private data class TripsWrapper(val trips: List<Trip>)
    @Serializable private data class DeletionBody(val tripTokens: List<String>)
    @Serializable private data class Health(val status: String)
    @Serializable private data class PositionBody(val lat: Double, val lng: Double, val accuracyM: Int? = null)
    @Serializable private data class TitledPlan(val title: String, val plan: TripPlan)
    @Serializable private data class PlanLinkCreatedWrapper(val sharedPlan: CreatedPlanLink)
    @Serializable private data class PlanLinkWrapper(val sharedPlan: PlanLink)

    @Serializable
    private data class MemberRouteBody(
        val origin: Coordinate,
        val mode: String,
        val localTime: String,
        val stopIndex: Int? = null,
    )

    // endregion

    companion object {
        const val DEFAULT_BASE_URL = "http://10.0.2.2:8080"

        /** Refresh this long before `expiresAt` so a request never leaves with a dying token. */
        internal const val EXPIRY_LEEWAY_SECONDS = 30L

        /** How long an answer may take. A search and a plan ask a language model and Google first. */
        internal val TIMEOUT = 15.seconds
        internal val SLOW_TIMEOUT = 35.seconds

        /** So many trip passes the deletion of an account takes along. */
        private const val MAX_TRIP_TOKENS = 50

        /** The first request of a visit can find the API asleep. */
        internal val SESSION_TIMEOUT = 30.seconds

        private fun encode(body: JsonObject): ByteArray = OdysseyJson.encodeToString(JsonObject.serializer(), body).encodeToByteArray()

        private fun <T> encode(serializer: KSerializer<T>, value: T): ByteArray =
            OdysseyJson.encodeToString(serializer, value).encodeToByteArray()

        internal fun <T> decode(serializer: KSerializer<T>, response: HttpResponse): T = decode(serializer, response.text)

        internal fun <T> decode(serializer: KSerializer<T>, text: String): T = try {
            OdysseyJson.decodeFromString(serializer, text)
        } catch (_: SerializationException) {
            throw unreadable()
        } catch (_: IllegalArgumentException) {
            throw unreadable()
        }

        private fun unreadable() = ApiError(ApiError.UNREADABLE, status = 200, message = "The answer could not be read.")

        internal fun error(response: HttpResponse): ApiError {
            val answer = try {
                OdysseyJson.decodeFromString(ErrorEnvelope.serializer(), response.text).error
            } catch (_: Exception) {
                null
            }
            return ApiError(
                code = answer?.code ?: "server_error",
                status = response.status,
                message = answer?.message ?: "Request failed.",
                details = answer?.details ?: emptyMap(),
                retryAfter = response.header("Retry-After")?.trim()?.toDoubleOrNull()?.takeIf { it > 0 }?.let { ceil(it).toInt() },
            )
        }
    }
}

// endregion
