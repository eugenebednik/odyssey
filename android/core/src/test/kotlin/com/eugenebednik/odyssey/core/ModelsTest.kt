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
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/** The answer to POST /v1/venues/search in docs/api-contract.md. */
internal val SEARCH_EXAMPLE = """
{
  "intent": { "key": "museums", "label": "Museums · today" },
  "summary": "Four museums within a 20-minute walk. The Museum of Design stays open late tonight.",
  "venues": [
    {
      "id": "ChIJ…", "name": "City Museum of Art", "kind": "Art museum",
      "blurb": "Free entry after 16:00 today. Allow 90 minutes.", "knownFor": "Impressionist collection and rooftop view",
      "tryThis": [ { "name": "Water Lilies room", "source": "reviews" } ],
      "location": { "lat": 38.7139, "lng": -9.1334 }, "address": "R. Example 1, Lisboa", "distanceMeters": 450, "walkMinutes": 6,
      "rating": 4.6, "ratingCount": 1832, "priceLevel": 2,
      "hours": {
        "status": "open", "statusText": "Open until 18:00", "alwaysOpen": false, "today": [ { "open": "10:00", "close": "18:00" } ],
        "week": [ { "date": "2026-09-20", "windows": [ { "open": "10:00", "close": "18:00" } ] }, { "date": "2026-09-21", "windows": [] } ],
        "usual": [ { "weekday": 1, "windows": [] }, { "weekday": 2, "windows": [ { "open": "10:00", "close": "18:00" } ] } ]
      },
      "googleMapsUrl": "https://maps.google.com/?cid=…", "websiteUrl": null
    }
  ],
  "meta": { "radiusMeters": 2000, "candidatesChecked": 38, "providers": { "llm": "claude", "places": "google" } }
}
"""

/** The answer to POST /v1/plans there. */
private const val PLAN_EXAMPLE = """
{
  "headline": "Museums first while they are quiet, lunch in the middle, the waterfront to finish.",
  "mode": "walk", "date": "2026-09-20", "startTime": "10:00", "endTime": "15:35", "endsNextDay": false,
  "totalMinutes": 335, "travelMinutes": 65, "visitMinutes": 270, "waitMinutes": 0, "distanceMeters": 5200,
  "stops": [ { "id": "ChIJ…", "order": 1, "name": "City Museum of Art", "kind": "Art museum",
               "location": { "lat": 38.709, "lng": -9.128 }, "travelMinutes": 12, "distanceMeters": 950,
               "arrive": "10:12", "depart": "11:42", "waitMinutes": 0, "dwellMinutes": 62, "intendedMinutes": 90,
               "note": "Start here while it is quiet.", "warning": null } ],
  "returnLeg": { "travelMinutes": 14, "distanceMeters": 1100, "arrive": "15:35" },
  "encodedPolyline": "_p~iF~ps|U_ulLnnqC_mqNvxq`@",
  "meta": { "providers": { "llm": "claude", "routing": "google", "orderedBy": "llm" } },
  "somethingNew": { "ignored": true }
}
"""

// Twin of ModelsTests.swift: wire models match docs/api-contract.md.
class ModelsTest {
    private fun <T> json(serializer: KSerializer<T>, value: T): JsonObject =
        OdysseyJson.encodeToJsonElement(serializer, value).jsonObject

    private fun <T> decode(serializer: KSerializer<T>, text: String): T = ApiClient.decode(serializer, text)

    @Test
    fun `decodes the contract venue search example`() {
        val response = decode(VenueSearchResponse.serializer(), SEARCH_EXAMPLE)

        assertEquals(SearchIntent("museums", "Museums · today"), response.intent)
        assertTrue(response.summary.startsWith("Four museums"))
        assertEquals(2000.0, response.meta.radiusMeters)
        assertEquals(38, response.meta.candidatesChecked)
        assertEquals(SearchProviders("claude", "google"), response.meta.providers)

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
        assertEquals(DatedWindows("2026-09-21", emptyList()), venue.hours.week?.last())
        assertEquals(WeekdayWindows(2, listOf(HoursWindow("10:00", "18:00"))), venue.hours.usual?.last())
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
        // An older server sends neither.
        assertNull(venue.hours.week)
        assertNull(venue.hours.usual)
    }

    @Test
    fun aPlaceWithoutAPageAtGoogleIsAPlaceLikeAnyOther() {
        val link = """"googleMapsUrl": "https://maps.google.com/?cid=…", """
        for (without in listOf(""""googleMapsUrl": null, """, "")) {
            val venue = decode(VenueSearchResponse.serializer(), SEARCH_EXAMPLE.replace(link, without)).venues.single()
            assertEquals("City Museum of Art", venue.name)
            assertNull(venue.googleMapsUrl)
        }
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
        val thrown = assertFailsWith<ApiError> {
            decode(Session.serializer(), """{"token":"t","tokenType":"Bearer","expiresAt":"tomorrow"}""")
        }
        assertEquals(ApiError.UNREADABLE, thrown.code)
    }

    @Test
    fun `location responses`() {
        val search = decode(
            LocationSearchResponse.serializer(),
            """{"results":[{"label":"Alfama · Lisbon","lat":38.7118,"lng":-9.13}]}""",
        )
        assertEquals(listOf(LocationResult("Alfama · Lisbon", lat = 38.7118, lng = -9.13)), search.results)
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

        // Several places of one name are told apart by their detail.
        val springfield = decode(LocationResult.serializer(), """{"label":"Springfield","detail":"Illinois, United States","city":"Springfield","lat":39.7817,"lng":-89.6501}""")
        assertEquals(SPRINGFIELDS[0], springfield)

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

    // region Your day

    @Test
    fun `decodes the contract plan example`() {
        val plan = decode(DayPlan.serializer(), PLAN_EXAMPLE)
        assertEquals(TravelMode.Walk to "2026-09-20", plan.mode to plan.date)
        assertEquals("10:00" to "15:35", plan.startTime to plan.endTime)
        assertEquals(listOf(335, 65, 270, 0), listOf(plan.totalMinutes, plan.travelMinutes, plan.visitMinutes, plan.waitMinutes))
        val stop = plan.stops.single()
        assertEquals(Coordinate(38.709, -9.128), stop.location)
        assertEquals("10:12" to "11:42", stop.arrive to stop.depart)
        assertEquals(62 to 90, stop.dwellMinutes to stop.intendedMinutes)
        assertNull(stop.warning)
        assertNull(stop.address)
        assertTrue(stop.tryThis.isEmpty())
        assertEquals(PlanReturnLeg(14, 1100.0, "15:35"), plan.returnLeg)
        assertEquals("llm", plan.meta?.providers?.orderedBy)
        assertEquals(3, Polyline.decode(plan.encodedPolyline!!).size)
    }

    @Test
    fun `a plan without what is new, or may be null, still decodes`() {
        val plan = decode(
            DayPlan.serializer(),
            PLAN_EXAMPLE.replace("\"_p~iF~ps|U_ulLnnqC_mqNvxq`@\"", "null").replace(""", "intendedMinutes": 90""", "")
                .replace("\"Museums first while they are quiet, lunch in the middle, the waterfront to finish.\"", "null")
                .replace(""""meta": { "providers": { "llm": "claude", "routing": "google", "orderedBy": "llm" } },""", ""),
        )
        assertNull(plan.encodedPolyline)
        assertNull(plan.headline)
        assertNull(plan.meta)
        assertEquals(62, plan.stops[0].intendedMinutes)
    }

    @Test
    fun `a plan request sends what the contract asks for, and nothing that is not known`() {
        val at = WallClock.parse("${DATE}T12:40")!!
        val stops = listOf(DayPlanning.stopRequest(ART, at, 45), DayPlanning.stopRequest(PARK, at))
        val whole = json(PlanRequest.serializer(), PlanRequest(PlanOrigin(SOHO.lat, SOHO.lng, SOHO.label), "${DATE}T12:40", TravelMode.Drive, true, TimeFormat.H12, stops))
        assertEquals(setOf("origin", "localTime", "mode", "keepOrder", "timeFormat", "stops"), whole.keys)
        assertEquals("""["drive","12h"]""", listOf(whole["mode"], whole["timeFormat"]).joinToString(",", "[", "]"))
        val first = whole["stops"]!!.jsonArray[0].jsonObject
        assertEquals(setOf("id", "name", "kind", "lat", "lng", "hours", "dwellMinutes", "address", "knownFor", "tryThis"), first.keys)
        // Only the windows of that day: eight stops with a week each come near the size limit.
        assertEquals("""{"status":"open","alwaysOpen":false,"today":[{"open":"10:00","close":"18:00"}]}""", first["hours"].toString())
        val second = whole["stops"]!!.jsonArray[1].jsonObject
        assertTrue("dwellMinutes" !in second && "address" !in second)

        val plain = json(PlanRequest.serializer(), PlanRequest(PlanOrigin(1.0, 2.0), "${DATE}T12:40", TravelMode.Walk, stops = stops))
        assertEquals(setOf("origin", "localTime", "mode", "stops"), plain.keys)
        assertEquals(setOf("lat", "lng"), plain["origin"]!!.jsonObject.keys)
    }

    @Test
    fun `the plan goes back for its PDF as it was received`() {
        val plan = answerPlan(
            PlanRequest(PlanOrigin(SOHO.lat, SOHO.lng), "${DATE}T12:40", TravelMode.Walk, stops = listOf(DayPlanning.stopRequest(ART, WallClock.parse("${DATE}T12:40")!!))),
        )
        val body = json(PlanPdfRequest.serializer(), PlanPdfRequest(UnitSystem.Imperial, TimeFormat.H12, "SoHo", plan))
        assertEquals(setOf("units", "timeFormat", "locationLabel", "plan"), body.keys)
        assertEquals("imperial", body["units"]!!.jsonPrimitive.content)
        assertEquals(plan, OdysseyJson.decodeFromJsonElement(DayPlan.serializer(), body["plan"]!!))
    }

    // endregion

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

    // region Trips

    @Test
    fun `a trip with a day and two people`() {
        val response = decode(
            TripResponse.serializer(),
            """
            {"trip":{"code":"K7M2PQ4T","name":"SoHo, Dec 23","shareUrl":"https://odyssey.example/t/K7M2PQ4T","expiresAt":"2027-01-22T17:40:00Z","youAreHost":false,
             "sharedPlan":{"title":"SoHo, Dec 23","setBy":"Ana","setAt":"2026-12-23T16:20:00Z","plan":{"date":"2026-12-23","mode":"walk","timeZone":"America/New_York",
               "stops":[{"name":"Market Hall","kind":"Food hall","lat":40.726276,"lng":-73.999308,"arrive":"15:29","depart":"16:09"}]}},
             "members":[{"id":"m1","displayName":"Ana","isHost":true,"isYou":false,"sharing":true,"position":{"lat":40.7,"lng":-74,"accuracyM":12,"at":"2026-12-23T17:40:00Z"}},
                        {"id":"m2","displayName":"Ben","isHost":false,"isYou":true,"sharing":false,"position":null}]},"tripToken":"pass-2"}
            """,
        )
        val trip = response.trip
        assertEquals("pass-2", response.tripToken)
        assertEquals("America/New_York" to "16:09", trip.sharedPlan?.plan?.timeZone to trip.sharedPlan?.plan?.stops?.first()?.depart)
        assertEquals(listOf("Ana"), trip.pins.map { it.displayName })
        assertEquals("Ben", trip.you?.displayName)
        assertEquals(listOf("Ana, started the trip", "Ben (you)"), trip.members.map { it.title })
        assertEquals(listOf("On the map", "Not on the map"), trip.members.map { it.status })
    }

    @Test
    fun `the last day of a trip, and the moment it is over`() {
        val told = """
            {"trip":{"code":"K7M2PQ4T","name":"Lisbon","shareUrl":"https://odyssey.example/t/K7M2PQ4T","expiresAt":"2027-01-28T00:00:00Z",
             "lastDay":"2026-12-28","timeZone":"Europe/Lisbon","endsAt":"2026-12-29T00:00:00Z","over":true,"now":"2026-12-29T08:00:00Z",
             "youAreHost":true,"sharedPlan":null,"members":[]},"tripToken":"pass-3"}
        """
        val (trip, pass) = decode(TripAnswer.serializer(), told)
        assertEquals("pass-3", pass)
        assertEquals(
            listOf<Any?>("2026-12-28", "Europe/Lisbon", "2026-12-29T00:00:00Z", true, "2026-12-29T08:00:00Z"), trip.run { listOf(lastDay, timeZone, endsAt, over, now) },
        )
        // Most answers have no new pass, and an older trip no last day.
        val (old, none) = decode(TripAnswer.serializer(), told.replace("\"2026-12-28\"", "null").replace(",\"tripToken\":\"pass-3\"", ""))
        assertEquals(null to null, old.lastDay to none)
    }

    @Test
    fun `who is blocked, what was reported, and whether the invite is open`() {
        fun read(invite: String, person: String, day: String) = decode(
            TripAnswer.serializer(),
            """
            {"trip":{"code":"K7M2PQ4T","name":"SoHo","shareUrl":"https://odyssey.example/t/K7M2PQ4T","expiresAt":"2027-01-22T17:40:00Z","youAreHost":true$invite,
             "sharedPlan":{"title":"SoHo","setBy":"Ben","setAt":"2026-12-23T16:20:00Z","plan":{"stops":[]}$day},
             "members":[{"id":"m2","displayName":"Ben","isHost":false,"isYou":false,"sharing":false,"position":null$person}]}}
            """,
        ).trip
        val now = read(""","inviteOpen":false""", ""","blocked":true,"reports":["offensive","spam"]""", ""","reports":["unkind"]""")
        assertEquals(Triple(false, "Blocked", listOf("unkind")), Triple(now.inviteOpen, now.members[0].status, now.sharedPlan?.reports))
        // One that this version does not know yet breaks nothing.
        assertEquals("offensive name or words, something else", reported(now.members[0].reports))
        // An older server says nothing about any of it.
        val old = read("", "", "")
        assertEquals(Triple(true, "Not on the map", emptyList<String>()), Triple(old.inviteOpen, old.members[0].status, old.sharedPlan?.reports))
        assertNull(reported(old.members[0].reports))
    }

    @Test
    fun `the reasons of a report, in the words of the buttons`() {
        assertEquals(listOf("Unkind or threatening", "Offensive name or words", "Nobody knows this person", "Something else"), reasonsFor(day = false).map { it.label })
        assertEquals(listOf("unkind", "offensive", "other"), reasonsFor(day = true).map { it.wire })
        // Two that nobody knows yet are one thing to read.
        assertEquals("something else, nobody knows this person", reported(listOf("spam", "other", "stranger", "scam")))
    }

    // Sent by an app from before a plan had a date, a way of getting there or times.
    @Test
    fun `an older plan still reads`() {
        val plan = decode(TripPlan.serializer(), """{"stops":[{"name":"Market Hall","lat":40.7,"lng":-74}]}""")
        assertEquals(TripPlan(stops = listOf(TripStop(name = "Market Hall", lat = 40.7, lng = -74.0))), plan)
    }

    @Test
    fun `a route to the group`() {
        val route = decode(
            MemberRoute.serializer(),
            """
            {"stop":{"index":1,"name":"Museum of Design","lat":40.72483,"lng":-74.011453,"arrive":"13:42","depart":"15:12"},
             "minutes":12,"distanceMeters":950,"encodedPolyline":null,"estimated":true}
            """,
        )
        assertEquals(1 to 12, route.stop.index to route.minutes)
        assertEquals(true to null, route.estimated to route.encodedPolyline)
    }

    // endregion
}
