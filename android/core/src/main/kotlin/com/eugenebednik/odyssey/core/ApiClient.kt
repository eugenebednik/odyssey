package com.eugenebednik.odyssey.core

import java.io.IOException
import java.time.Instant
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.ceil
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

sealed class ApiError(message: String) : Exception(message) {
    data class Unauthenticated(override val message: String) : ApiError(message)
    data class TokenExpired(override val message: String) : ApiError(message)
    data class Validation(override val message: String, val details: Map<String, List<String>>) : ApiError(message)
    data class NotFound(val code: String, override val message: String) : ApiError(message)

    /** The trip is gone and you were in it: the host ended it early. */
    data class TripEnded(override val message: String) : ApiError(message)

    /** [retryAfter] is in seconds, from the `Retry-After` header. */
    data class RateLimited(val retryAfter: Double?, override val message: String) : ApiError(message)
    data class Upstream(override val message: String) : ApiError(message)
    data class Server(val status: Int, val code: String, override val message: String) : ApiError(message)
    data class Transport(override val message: String) : ApiError(message)
    data class Decoding(override val message: String) : ApiError(message)

    /** Short copy that is safe to show in the UI. */
    val userMessage: String
        get() = when (this) {
            is Unauthenticated, is TokenExpired -> "Your session expired. Please try again."
            is Validation -> details.values.firstOrNull()?.firstOrNull() ?: message
            is NotFound ->
                if (code == "location_not_found") "I couldn’t find that place. Try a city or neighbourhood." else message
            is TripEnded -> message
            is RateLimited ->
                if (retryAfter != null && retryAfter > 0) "Too many requests — try again in ${ceil(retryAfter).toInt()}s."
                else "Too many requests — try again in a moment."
            is Upstream -> "The venue service is unavailable right now. Try again shortly."
            is Server -> "Something went wrong on our side. Try again."
            is Transport -> "Can’t reach Odyssey. Check your connection."
            is Decoding -> "Odyssey sent something I couldn’t read."
        }
}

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
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .callTimeout(30, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}

// endregion

// region API surface

/** What the planner needs from the backend; [ApiClient] in production, fakes in tests. */
interface OdysseyApi {
    suspend fun searchLocations(query: String): List<LocationResult>
    suspend fun reverseGeocode(coordinate: Coordinate): LocationResult
    suspend fun context(location: Coordinate, localTime: String): ContextResponse
    suspend fun searchVenues(request: VenueSearchRequest): VenueSearchResponse
    suspend fun travelTimes(request: TravelTimesRequest): TravelTimesResponse
    suspend fun plan(request: PlanRequest): PlanResult

    /** Keeps the plan for 30 days under a link anyone can open. Pressing Share is the request. */
    suspend fun createPlanLink(title: String, plan: PlanLinkPlan): CreatedPlanLink

    /** Public endpoint: no session, no token. */
    suspend fun legal(ifNoneMatch: String?): LegalFetch
}

// endregion

// region Client

class ApiClient(
    baseUrl: String = DEFAULT_BASE_URL,
    private val transport: HttpTransport = OkHttpTransport(),
    private val now: () -> Instant = { Instant.now() },
    private val accountStore: AccountTokenStoring = InMemoryAccountTokenStore(),
    private val client: ClientKind = ClientKind.Android,
) : OdysseyApi {
    private val baseUrl = baseUrl.trimEnd('/')

    // The anonymous session token lives in memory only, never on disk.
    @Volatile private var session: Session? = null
    private val sessionLock = Mutex()

    /** Set while signed in, and kept by [accountStore] so an account survives a relaunch. */
    @Volatile private var accountToken: String? = accountStore.read()

    /**
     * Which sign-in providers this deployment can use, learned from the session response. Empty
     * until the first session: the honest answer, and better than offering a button that can
     * only fail.
     */
    @Volatile private var providers: List<String> = emptyList()

    /** Whether a session response has been read yet: only that says which providers exist. */
    @Volatile private var providersKnown = false

    val isSignedIn: Boolean get() = accountToken != null

    val signInProviders: List<String> get() = providers

    /**
     * The same list, asked for when no session response has been read yet. A launch that starts
     * signed in sends its account token with every call and never asks for a session, so the
     * list would still be empty at the one moment it is needed: right after signing out, when
     * the trip screen would then say that signing in is not set up.
     */
    suspend fun loadSignInProviders(): List<String> {
        if (providersKnown) return providers
        return freshSession(force = true).signInProviders
    }

    // region Accounts

    /**
     * Exchanges an identity token from Google (or Apple) for an Odyssey session that carries the
     * account. The API verifies the token's signature against the provider's published keys
     * before believing any of it.
     */
    suspend fun signIn(provider: String, idToken: String, name: String?): Account {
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

    fun signOut() {
        accountToken = null
        accountStore.write(null)
    }

    suspend fun me(): Account = decode(AccountWrapper.serializer(), send("v1/me", null, method = "GET")).account

    /** Erasure: the account, its trips, everyone's position inside them, and its saved plans. */
    suspend fun deleteAccount() {
        send("v1/me", null, method = "DELETE")
        signOut()
    }

    // endregion

    // region Group trips

    suspend fun createTrip(name: String): TripResponse =
        decode(TripResponse.serializer(), send("v1/trips", encode(buildJsonObject { put("name", name) })))

    suspend fun myTrips(): List<Trip> = decode(TripsWrapper.serializer(), send("v1/trips", null, method = "GET")).trips

    suspend fun joinTrip(code: String, displayName: String): TripResponse = decode(
        TripResponse.serializer(),
        send("v1/trips/${Url.pathSegment(code)}/join", encode(buildJsonObject { put("displayName", displayName) })),
    )

    suspend fun trip(code: String, pass: String): Trip =
        decode(TripWrapper.serializer(), send("v1/trips/${Url.pathSegment(code)}", null, method = "GET", headers = pass(pass))).trip

    /** Overwrites the one position held for you. There is no second row to write. */
    suspend fun putPosition(code: String, pass: String, lat: Double, lng: Double, accuracyM: Int?): Trip {
        val body = encode(PositionBody.serializer(), PositionBody(lat, lng, accuracyM))
        return decode(
            TripWrapper.serializer(),
            send("v1/trips/${Url.pathSegment(code)}/me/position", body, method = "PUT", headers = pass(pass)),
        ).trip
    }

    /** Withdrawing: the coordinates are erased on the server, not merely no longer sent. */
    suspend fun stopSharing(code: String, pass: String): Trip = decode(
        TripWrapper.serializer(),
        send("v1/trips/${Url.pathSegment(code)}/me/position", null, method = "DELETE", headers = pass(pass)),
    ).trip

    suspend fun leaveTrip(code: String, pass: String) {
        send("v1/trips/${Url.pathSegment(code)}/me", null, method = "DELETE", headers = pass(pass))
    }

    suspend fun endTrip(code: String, pass: String) {
        send("v1/trips/${Url.pathSegment(code)}", null, method = "DELETE", headers = pass(pass))
    }

    /**
     * Puts the day plan on the trip, where everyone in it sees the same one. A trip holds one, so
     * this replaces whatever was there.
     */
    suspend fun sharePlan(code: String, pass: String, title: String, stops: List<SharedPlanStop>): Trip {
        val body = encode(SharePlanBody.serializer(), SharePlanBody(title, SharedPlanPayload(stops)))
        return decode(
            TripWrapper.serializer(),
            send("v1/trips/${Url.pathSegment(code)}/plan", body, method = "PUT", headers = pass(pass)),
        ).trip
    }

    /**
     * Your own way to where the group is going. Without [stopIndex] the server reads the plan's
     * timetable, so three clients cannot disagree about where the group is.
     */
    suspend fun memberRoute(
        code: String,
        pass: String,
        origin: Coordinate,
        mode: TravelMode,
        localTime: String,
        stopIndex: Int? = null,
    ): MemberRoute {
        val body = encode(MemberRouteBody.serializer(), MemberRouteBody(origin, mode.wire, localTime, stopIndex))
        return decode(
            MemberRoute.serializer(),
            send("v1/trips/${Url.pathSegment(code)}/me/route", body, headers = pass(pass)),
        )
    }

    suspend fun unsharePlan(code: String, pass: String): Trip = decode(
        TripWrapper.serializer(),
        send("v1/trips/${Url.pathSegment(code)}/plan", null, method = "DELETE", headers = pass(pass)),
    ).trip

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
        post("v1/venues/search", VenueSearchRequest.serializer(), request, VenueSearchResponse.serializer())

    override suspend fun travelTimes(request: TravelTimesRequest): TravelTimesResponse =
        post("v1/travel-times", TravelTimesRequest.serializer(), request, TravelTimesResponse.serializer())

    override suspend fun plan(request: PlanRequest): PlanResult {
        val response = send("v1/plans", encode(PlanRequest.serializer(), request))
        return PlanResult(decode(DayPlan.serializer(), response), response.text)
    }

    override suspend fun createPlanLink(title: String, plan: PlanLinkPlan): CreatedPlanLink {
        val body = encode(PlanLinkBody.serializer(), PlanLinkBody(title.take(80), plan))
        return decode(PlanLinkCreatedWrapper.serializer(), send("v1/plans/shared", body)).sharedPlan
    }

    /** Opens /p/{id}. An expired link and a wrong one both come back as [ApiError.NotFound]. */
    suspend fun planLink(id: String): PlanLink =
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

    private suspend fun <B, R> post(path: String, bodySerializer: KSerializer<B>, body: B, responseSerializer: KSerializer<R>): R =
        decode(responseSerializer, send(path, encode(bodySerializer, body)))

    /**
     * The one authenticated request path: every endpoint shares the Bearer token, the single 401
     * refresh-and-retry and the error mapping.
     */
    private suspend fun send(
        path: String,
        payload: ByteArray?,
        method: String = "POST",
        headers: Map<String, String> = emptyMap(),
        accept: String = "application/json",
    ): HttpResponse {
        var token = validToken()
        var response = perform(makeRequest(path, payload, token, accept, method, headers))

        // A rejected token is replaced once; a second 401 is surfaced to the caller.
        if (response.status == 401) {
            // A dead account token cannot be refreshed (the person has to sign in again), so it
            // is dropped and the retry goes out on a fresh anonymous session.
            if (accountToken != null) signOut()
            session = null
            token = validToken()
            response = perform(makeRequest(path, payload, token, accept, method, headers))
        }

        if (response.status !in 200..299) throw error(response)
        return response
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
        val response = perform(makeRequest("v1/session", encode(SessionRequest.serializer(), SessionRequest(client)), null))
        if (response.status !in 200..299) throw error(response)
        return decode(Session.serializer(), response)
    }

    private fun url(path: String) = "$baseUrl/$path"

    private fun makeRequest(
        path: String,
        payload: ByteArray?,
        token: String?,
        accept: String = "application/json",
        method: String = "POST",
        headers: Map<String, String> = emptyMap(),
    ): HttpRequest {
        val all = linkedMapOf("Content-Type" to "application/json", "Accept" to accept)
        if (token != null) all["Authorization"] = "Bearer $token"
        all.putAll(headers)
        return HttpRequest(method, url(path), all, payload)
    }

    private suspend fun perform(request: HttpRequest): HttpResponse = try {
        transport.send(request)
    } catch (error: ApiError) {
        throw error
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        throw ApiError.Transport(error.message ?: error.toString())
    }

    // endregion

    // region Bodies and wrappers

    @Serializable private data class AccountWrapper(val account: Account)
    @Serializable private data class TripsWrapper(val trips: List<Trip>)
    @Serializable private data class TripWrapper(val trip: Trip)
    @Serializable private data class Health(val status: String)
    @Serializable private data class PositionBody(val lat: Double, val lng: Double, val accuracyM: Int? = null)
    @Serializable private data class SharePlanBody(val title: String, val plan: SharedPlanPayload)
    @Serializable private data class PlanLinkBody(val title: String, val plan: PlanLinkPlan)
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

        private fun encode(body: JsonObject): ByteArray = OdysseyJson.encodeToString(JsonObject.serializer(), body).encodeToByteArray()

        private fun <T> encode(serializer: KSerializer<T>, value: T): ByteArray =
            OdysseyJson.encodeToString(serializer, value).encodeToByteArray()

        internal fun <T> decode(serializer: KSerializer<T>, response: HttpResponse): T = decode(serializer, response.text)

        internal fun <T> decode(serializer: KSerializer<T>, text: String): T = try {
            OdysseyJson.decodeFromString(serializer, text)
        } catch (error: SerializationException) {
            throw ApiError.Decoding(error.message ?: error.toString())
        } catch (error: IllegalArgumentException) {
            throw ApiError.Decoding(error.message ?: error.toString())
        }

        /** What Apple's `HTTPURLResponse.localizedString(forStatusCode:)` says, so both apps word it alike. */
        private fun reason(status: Int): String = when (status) {
            400 -> "bad request"
            401 -> "unauthorized"
            403 -> "forbidden"
            404 -> "not found"
            409 -> "conflict"
            410 -> "no longer exists"
            422 -> "unprocessable entity"
            429 -> "too many requests"
            500 -> "internal server error"
            502 -> "bad gateway"
            503 -> "service unavailable"
            504 -> "gateway timed out"
            else -> if (status >= 500) "server error" else "client error"
        }

        internal fun error(response: HttpResponse): ApiError {
            val status = response.status
            val envelope = try {
                OdysseyJson.decodeFromString(ErrorEnvelope.serializer(), response.text)
            } catch (_: Exception) {
                null
            }
            val code = envelope?.error?.code ?: ""
            val message = envelope?.error?.message ?: reason(status)

            return when (status) {
                401 -> if (code == "token_expired") ApiError.TokenExpired(message) else ApiError.Unauthenticated(message)
                404 -> ApiError.NotFound(code.ifEmpty { "not_found" }, message)
                410 -> ApiError.TripEnded(message)
                422 -> ApiError.Validation(message, envelope?.error?.details ?: emptyMap())
                429 -> ApiError.RateLimited(response.header("Retry-After")?.trim()?.toDoubleOrNull(), message)
                502, 503, 504 -> ApiError.Upstream(message)
                else -> ApiError.Server(status, code.ifEmpty { "server_error" }, message)
            }
        }
    }
}

// endregion
