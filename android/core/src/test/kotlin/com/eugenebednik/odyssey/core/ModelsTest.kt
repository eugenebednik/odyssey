package com.eugenebednik.odyssey.core

import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Twin of ModelsTests.swift: wire models match docs/api-contract.md.
class ModelsTest {
    private fun <T> json(serializer: KSerializer<T>, value: T): JsonObject =
        OdysseyJson.encodeToJsonElement(serializer, value).jsonObject

    private fun <T> decode(serializer: KSerializer<T>, text: String): T = ApiClient.decode(serializer, text)

    @Test
    fun `decodes the contract venue search example`() {
        val response = decode(VenueSearchResponse.serializer(), Fixtures.contractSearchJson)

        assertEquals(SearchIntent("museums", "Museums · today"), response.intent)
        assertTrue(response.summary.startsWith("Four museums"))
        assertEquals(2000.0, response.meta.radiusMeters)
        assertEquals(38, response.meta.candidatesChecked)
        assertEquals(SearchProviders("gemini", "google"), response.meta.providers)

        val venue = response.venues.first()
        assertEquals("ChIJ…", venue.id)
        assertEquals("Art museum", venue.kind)
        assertEquals(Coordinate(38.7139, -9.1334), venue.location)
        assertEquals(450.0, venue.distanceMeters)
        assertEquals(6, venue.walkMinutes)
        assertEquals(4.6, venue.rating)
        assertEquals(1832, venue.ratingCount)
        assertEquals(2, venue.priceLevel)
        assertNull(venue.websiteUrl)
        assertEquals("R. Example 1, Lisboa", venue.address)
        assertEquals("Impressionist collection and rooftop view", venue.knownFor)
        assertEquals(listOf(TryThis("Water Lilies room", TryThis.Source.Reviews)), venue.tryThis)
        assertEquals(HoursStatus.Open, venue.hours.status)
        assertEquals("Open until 18:00", venue.hours.statusText)
        assertEquals(false, venue.hours.alwaysOpen)
        assertEquals(listOf(HoursWindow("10:00", "18:00")), venue.hours.today)
    }

    @Test
    fun `nullable venue fields may be absent or null`() {
        val body = """
        {"id":"x","name":"N","kind":"K","blurb":"B","location":{"lat":1,"lng":2},"address":null,
         "distanceMeters":120.5,"walkMinutes":2,"rating":null,"ratingCount":null,"priceLevel":null,
         "hours":{"status":"unknown","statusText":"","alwaysOpen":false,"today":[]},
         "googleMapsUrl":"https://maps.google.com"}
        """
        val venue = decode(Venue.serializer(), body)
        assertNull(venue.address)
        // Neither key is present: null and [], not a decoding failure.
        assertNull(venue.knownFor)
        assertTrue(venue.tryThis.isEmpty())
        assertNull(venue.rating)
        assertNull(venue.ratingCount)
        assertNull(venue.priceLevel)
        assertNull(venue.websiteUrl)
        assertEquals(120.5, venue.distanceMeters)
        assertEquals(HoursStatus.Unknown, venue.hours.status)
    }

    @Test
    fun `known for and try this edge cases`() {
        val explicitNulls = """
        {"id":"x","name":"N","kind":"K","blurb":"B","knownFor":null,"tryThis":[],
         "location":{"lat":1,"lng":2},"distanceMeters":10,"walkMinutes":1,
         "hours":{"status":"open","statusText":"","alwaysOpen":true,"today":[]},"googleMapsUrl":"u"}
        """
        val empty = decode(Venue.serializer(), explicitNulls)
        assertNull(empty.knownFor)
        assertTrue(empty.tryThis.isEmpty())
        assertNull(empty.tryThis.provenanceText)

        val both = """
        {"id":"x","name":"N","kind":"K","blurb":"B","knownFor":"Pastéis de nata",
         "tryThis":[{"name":"Custard tart","source":"well_known"},{"name":"Ginjinha","source":"reviews"}],
         "location":{"lat":1,"lng":2},"distanceMeters":10,"walkMinutes":1,
         "hours":{"status":"open","statusText":"","alwaysOpen":true,"today":[]},"googleMapsUrl":"u"}
        """
        val filled = decode(Venue.serializer(), both)
        assertEquals("Pastéis de nata", filled.knownFor)
        assertEquals(listOf("Custard tart", "Ginjinha"), filled.tryThis.map { it.name })
        assertEquals(listOf(TryThis.Source.WellKnown, TryThis.Source.Reviews), filled.tryThis.map { it.source })

        // An unfamiliar source is the conservative one, not a failure.
        val future = OdysseyJson.decodeFromString(ListSerializer(TryThis.serializer()), """[{"name":"X","source":"tiktok"}]""")
        assertEquals(TryThis.Source.WellKnown, future[0].source)
        val encoded = OdysseyJson.encodeToString(ListSerializer(TryThis.serializer()), listOf(TryThis("X", TryThis.Source.WellKnown)))
        assertEquals("""[{"name":"X","source":"well_known"}]""", encoded)
    }

    @Test
    fun `provenance line`() {
        val reviews = TryThis("A", TryThis.Source.Reviews)
        val known = TryThis("B", TryThis.Source.WellKnown)
        assertNull(emptyList<TryThis>().provenanceText)
        assertEquals("Praised in visitor reviews", listOf(reviews).provenanceText)
        assertEquals("Widely known", listOf(known).provenanceText)
        // Mixed: reviews win.
        assertEquals("Praised in visitor reviews", listOf(known, reviews).provenanceText)
        assertEquals("Praised in visitor reviews", listOf(reviews, known).provenanceText)
        assertEquals("Widely known", listOf(known, known).provenanceText)
    }

    @Test
    fun `hours status decoding`() {
        val cases = listOf(
            "open" to HoursStatus.Open, "closing_soon" to HoursStatus.ClosingSoon, "closed" to HoursStatus.Closed,
            "unknown" to HoursStatus.Unknown, "some_future_status" to HoursStatus.Unknown,
        )
        for ((raw, expected) in cases) {
            val status = OdysseyJson.decodeFromString(ListSerializer(HoursStatus.serializer()), """["$raw"]""")
            assertEquals(listOf(expected), status, "raw $raw")
        }
    }

    @Test
    fun `hours status encodes snake case`() {
        assertEquals(
            """["closing_soon"]""",
            OdysseyJson.encodeToString(ListSerializer(HoursStatus.serializer()), listOf(HoursStatus.ClosingSoon)),
        )
    }

    @Test
    fun `venue search request encodes the contract shape`() {
        val request = VenueSearchRequest(
            location = SearchLocation(38.7118, -9.13, "Alfama · Lisbon"),
            localTime = "2026-09-20T14:20",
            radius = Radius(2.0, DistanceUnit.Km),
            query = "Show me museums",
            limit = 8,
            timeFormat = TimeFormat.H12,
        )
        val obj = json(VenueSearchRequest.serializer(), request)
        val location = obj["location"]!!.jsonObject
        val radius = obj["radius"]!!.jsonObject

        assertEquals(setOf("location", "localTime", "radius", "query", "limit", "timeFormat"), obj.keys)
        assertEquals(38.7118, location["lat"]!!.jsonPrimitive.double)
        assertEquals(-9.13, location["lng"]!!.jsonPrimitive.double)
        assertEquals("Alfama · Lisbon", location["label"]!!.jsonPrimitive.content)
        assertEquals("2026-09-20T14:20", obj["localTime"]!!.jsonPrimitive.content)
        assertEquals(2.0, radius["value"]!!.jsonPrimitive.double)
        assertEquals("km", radius["unit"]!!.jsonPrimitive.content)
        assertEquals("Show me museums", obj["query"]!!.jsonPrimitive.content)
        assertEquals(8, obj["limit"]!!.jsonPrimitive.int)
        assertEquals("12h", obj["timeFormat"]!!.jsonPrimitive.content)
    }

    @Test
    fun `optional request fields are omitted`() {
        val request = VenueSearchRequest(
            location = SearchLocation(1.0, 2.0), localTime = "2026-01-01T00:00",
            radius = Radius(1.0, DistanceUnit.Mi), query = "q",
        )
        val obj = json(VenueSearchRequest.serializer(), request)
        assertNull(obj["limit"])
        assertNull(obj["timeFormat"])
        assertNull(obj["location"]!!.jsonObject["label"])
        assertEquals("mi", obj["radius"]!!.jsonObject["unit"]!!.jsonPrimitive.content)
    }

    @Test
    fun `session request and response`() {
        // Android names itself; the iPhone sends "ios".
        assertEquals(JsonPrimitive("android"), json(SessionRequest.serializer(), SessionRequest())["client"])

        val plain = decode(Session.serializer(), """{"token":"eyJ","tokenType":"Bearer","expiresAt":"2026-09-20T15:20:00Z"}""")
        assertEquals("eyJ", plain.token)
        assertEquals("Bearer", plain.tokenType)
        assertEquals(Instant.ofEpochSecond(1_789_917_600), plain.expiresAt)

        val fractional = decode(
            Session.serializer(),
            """{"token":"t","tokenType":"Bearer","expiresAt":"2026-09-20T15:20:00.000000Z"}""",
        )
        assertEquals(plain.expiresAt, fractional.expiresAt)
    }

    @Test
    fun `malformed date is a decoding error`() {
        assertFailsWith<ApiError.Decoding> {
            decode(Session.serializer(), """{"token":"t","tokenType":"Bearer","expiresAt":"tomorrow"}""")
        }
    }

    @Test
    fun `location responses`() {
        val search = decode(
            LocationSearchResponse.serializer(),
            """{"results":[{"label":"Alfama · Lisbon","lat":38.7118,"lng":-9.13}]}""",
        )
        assertEquals(listOf(Fixtures.lisbon), search.results)
        assertEquals(Coordinate(38.7118, -9.13), search.results[0].coordinate)

        val reverse = decode(
            ReverseGeocodeResponse.serializer(),
            """{"location":{"label":"38.7118, -9.1300","lat":38.7118,"lng":-9.13}}""",
        )
        assertEquals("38.7118, -9.1300", reverse.location.label)
    }

    @Test
    fun `locations carry a nullable city`() {
        val search = decode(
            LocationSearchResponse.serializer(),
            """{"results":[{"label":"Alfama · Lisbon","city":"Lisbon","lat":38.7118,"lng":-9.13}]}""",
        )
        assertEquals("Lisbon", search.results.first().city)

        val unnamed = decode(
            ReverseGeocodeResponse.serializer(),
            """{"location":{"label":"42.2076, -83.3608","city":null,"lat":42.2076,"lng":-83.3608}}""",
        )
        assertNull(unnamed.location.city)

        // Older payloads without the key still decode.
        val legacy = decode(LocationResult.serializer(), """{"label":"Porto","lat":41.15,"lng":-8.61}""")
        assertNull(legacy.city)
    }

    @Test
    fun `context response with and without values`() {
        val full = decode(
            ContextResponse.serializer(),
            """
            {"weather":{"temperatureC":22.0,"temperatureF":71.6,"condition":"Clear"},
             "daylight":{"sunrise":"07:21","sunset":"19:48","remainingMinutes":328},"timeZone":"Europe/Lisbon"}
            """,
        )
        assertEquals(Weather(22.0, 71.6, "Clear"), full.weather)
        assertEquals(Daylight("07:21", "19:48", 328), full.daylight)
        assertEquals("Europe/Lisbon", full.timeZone)

        val empty = decode(ContextResponse.serializer(), """{"weather":null,"daylight":null,"timeZone":null}""")
        assertEquals(ContextResponse(), empty)
    }

    @Test
    fun `context request shape`() {
        val obj = json(ContextRequest.serializer(), ContextRequest(Coordinate(1.5, -2.5), "2026-09-20T14:20"))
        assertEquals(1.5, obj["location"]!!.jsonObject["lat"]!!.jsonPrimitive.double)
        assertEquals(-2.5, obj["location"]!!.jsonObject["lng"]!!.jsonPrimitive.double)
        assertEquals("2026-09-20T14:20", obj["localTime"]!!.jsonPrimitive.content)
    }

    @Test
    fun `error envelope`() {
        val envelope = OdysseyJson.decodeFromString(
            ErrorEnvelope.serializer(),
            """{"error":{"code":"validation_failed","message":"The given data was invalid.","details":{"radius.value":["Too big"]}}}""",
        )
        assertEquals("validation_failed", envelope.error.code)
        assertEquals(mapOf("radius.value" to listOf("Too big")), envelope.error.details)

        val bare = OdysseyJson.decodeFromString(ErrorEnvelope.serializer(), """{"error":{"code":"not_found","message":"Nope"}}""")
        assertNull(bare.error.details)
    }

    // region Sign-in providers in the session

    @Test
    fun `a session carries the providers the deployment can use`() {
        val text = """{"token":"t","tokenType":"Bearer","expiresAt":"2026-09-20T15:20:00Z","signInProviders":["google"]}"""
        assertEquals(listOf("google"), decode(Session.serializer(), text).signInProviders)
    }

    // An installed app can meet an API deployed before this field existed. That is "we were not
    // told", not a broken response, and it must not stop the app getting a session at all.
    @Test
    fun `an older response without the field still decodes`() {
        val session = decode(Session.serializer(), """{"token":"t","tokenType":"Bearer","expiresAt":"2026-09-20T15:20:00Z"}""")
        assertTrue(session.signInProviders.isEmpty())
        assertEquals("t", session.token)
    }

    // endregion
}
