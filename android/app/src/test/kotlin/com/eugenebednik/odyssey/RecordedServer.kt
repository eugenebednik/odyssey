package com.eugenebednik.odyssey

import com.eugenebednik.odyssey.core.HttpRequest
import com.eugenebednik.odyssey.core.HttpResponse
import com.eugenebednik.odyssey.core.HttpTransport
import java.io.IOException
import java.net.UnknownHostException
import kotlinx.coroutines.awaitCancellation

/**
 * Answers with what the server really sent: recorded from the API with its mock providers, for
 * Wednesday, 23 December 2026, 12:40 in New York (`src/test/resources/server`). Only what differs in
 * every recording has been replaced: the codes, the passes, and the moment it was made. The last day of
 * a trip came later, and was written into the recordings by hand, as `docs/api-contract.md` has it.
 */
class RecordedServer : HttpTransport {
    /** What was asked, in order: "POST /v1/plans". */
    val asked = mutableListOf<String>()
    val bodies = mutableMapOf<String, String>()

    /** No network at all. */
    var offline = false

    /** No answer comes as long as this is set, nor afterwards to what was asked meanwhile. */
    var waits = false
    private val instead = mutableMapOf<String, Pair<Int, String>>()

    /** Another answer than the usual one, from now on. */
    fun answer(what: String, status: Int, body: String) {
        instead[what] = status to body
    }

    fun again(what: String) {
        instead -= what
    }

    override suspend fun send(request: HttpRequest): HttpResponse {
        val what = "${request.method} ${request.path}"
        asked += what
        bodies[what] = request.bodyText.orEmpty()
        if (offline) throw UnknownHostException("No network")
        if (waits) awaitCancellation()
        val (status, body) = instead[what] ?: usual(what, request.bodyText.orEmpty())
        return HttpResponse(status, body.encodeToByteArray(), emptyMap())
    }

    private fun usual(what: String, body: String): Pair<Int, String> = when (what) {
        "POST /v1/session" -> 201 to """{"token":"session","tokenType":"Bearer","expiresAt":"2026-12-24T17:40:00Z","signInProviders":["apple","google"]}"""
        "POST /v1/locations/reverse" -> 200 to recorded("reverse")
        "POST /v1/locations/search" -> 200 to recorded(if ("Springfield" in body) "locations-springfield" else "locations-lisbon")
        "POST /v1/context" -> 200 to recorded("context")
        "POST /v1/venues/search" -> 200 to recorded(if ("unch" in body) "search-lunch" else "search-museums")
        "POST /v1/travel-times" -> 200 to recorded("travel-times")
        "POST /v1/plans" -> 200 to recorded("plan")
        "POST /v1/plans/shared" -> 201 to recorded("link-made")
        "GET /v1/plans/shared/$LINK" -> 200 to recorded("link")
        "POST /v1/auth/sign-in" -> 201 to """{"token":"account-session","tokenType":"Bearer","expiresAt":"2027-01-22T17:40:00Z",""" + recorded("me").trim().removePrefix("{")
        "GET /v1/me" -> 200 to recorded("me")
        "GET /v1/trips" -> 200 to """{"trips":[]}"""
        "POST /v1/trips" -> 201 to recorded("trip-made")
        "GET /v1/trips/$TRIP", "PATCH /v1/trips/$TRIP", "PUT /v1/trips/$TRIP/plan", "PUT /v1/trips/$TRIP/me/position", "DELETE /v1/trips/$TRIP/me/position" -> 200 to recorded("trip")
        "GET /v1/trips/$TRIP/open" -> 200 to """{"open":true}"""
        "POST /v1/trips/$TRIP/join" -> 201 to recorded("trip").trimEnd().removeSuffix("}") + ""","tripToken":"pass-of-ben"}"""
        "POST /v1/trips/$TRIP/me/route" -> 200 to recorded("trip-route")
        "DELETE /v1/trips/$TRIP", "DELETE /v1/trips/$TRIP/me", "DELETE /v1/me" -> 200 to """{"ok":true}"""
        else -> when {
            what.startsWith("GET /v1/plans/shared/") -> 404 to recorded("link-gone")
            what.startsWith("GET /v1/trips/") -> 404 to recorded("trip-gone")
            else -> throw IOException("Not recorded: $what")
        }
    }

    companion object {
        const val TRIP = "K7M2PQ4T"
        const val LINK = "CKGJZ4NKRW"

        fun recorded(name: String): String =
            checkNotNull(RecordedServer::class.java.getResource("/server/$name.json")) { "server/$name.json" }.readText()

        /** The recorded trip, until another day. */
        fun tripUntil(lastDay: String, endsAt: String): String =
            recorded("trip").replace("\"lastDay\": \"2026-12-23\"", "\"lastDay\": \"$lastDay\"").replace("\"endsAt\": \"2026-12-24T05:00:00Z\"", "\"endsAt\": \"$endsAt\"")

        /** The recorded trip before anybody else has joined. */
        fun tripOfOne(): String = recorded("trip").let { it.take(Regex(""",\s*\{\s*"id": "[^"]*",\s*"displayName": "Ben"""").find(it)!!.range.first) + "]}}" }

        /** The recorded trip after its day was taken off. */
        fun String.withoutDay(): String = replace(Regex(""""sharedPlan": \{.*?\n  \}""", RegexOption.DOT_MATCHES_ALL), "\"sharedPlan\": null")

        /** The recorded trip on the next morning: nobody is on the map any more. */
        fun tripThatIsOver(): String =
            recorded("trip").replace("\"over\": false", "\"over\": true").replace("\"now\": \"2026-12-23T17:40:00Z\"", "\"now\": \"2026-12-24T14:00:00Z\"")
                .replace("\"sharing\": true", "\"sharing\": false").replace(Regex("\"position\": \\{[^}]*\\}"), "\"position\": null")
    }
}
