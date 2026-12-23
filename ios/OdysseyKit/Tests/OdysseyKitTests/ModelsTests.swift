import Foundation
import Testing
@testable import OdysseyKit

extension Fixtures {
    /// The venue-search example from docs/api-contract.md, verbatim.
    static let contractSearchJSON = """
    {
      "intent": { "key": "museums", "label": "Museums · today" },
      "summary": "Four museums within a 20-minute walk. The Museum of Design stays open late tonight.",
      "venues": [
        {
          "id": "ChIJ…",
          "name": "City Museum of Art",
          "kind": "Art museum",
          "blurb": "Free entry after 16:00 today. Allow 90 minutes.",
          "knownFor": "Impressionist collection and rooftop view",
          "tryThis": [ { "name": "Water Lilies room", "source": "reviews" } ],
          "location": { "lat": 38.7139, "lng": -9.1334 },
          "address": "R. Example 1, Lisboa",
          "distanceMeters": 450,
          "walkMinutes": 6,
          "rating": 4.6,
          "ratingCount": 1832,
          "priceLevel": 2,
          "hours": {
            "status": "open",
            "statusText": "Open until 18:00",
            "alwaysOpen": false,
            "today": [ { "open": "10:00", "close": "18:00" } ]
          },
          "googleMapsUrl": "https://maps.google.com/?cid=…",
          "websiteUrl": null
        }
      ],
      "meta": { "radiusMeters": 2000, "candidatesChecked": 38, "providers": { "llm": "gemini", "places": "google" } }
    }
    """
}

@Suite("Wire models match docs/api-contract.md")
struct ModelsTests {
    private func json(_ value: some Encodable) throws -> [String: Any] {
        let data = try JSONEncoder().encode(value)
        return try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
    }

    @Test func decodesTheContractVenueSearchExample() throws {
        let response = try APIClient.decode(VenueSearchResponse.self, from: Data(Fixtures.contractSearchJSON.utf8))

        #expect(response.intent == Intent(key: "museums", label: "Museums · today"))
        #expect(response.summary.hasPrefix("Four museums"))
        #expect(response.meta.radiusMeters == 2000)
        #expect(response.meta.candidatesChecked == 38)
        #expect(response.meta.providers == SearchProviders(llm: "gemini", places: "google"))

        let venue = try #require(response.venues.first)
        #expect(venue.id == "ChIJ…")
        #expect(venue.kind == "Art museum")
        #expect(venue.location == Coordinate(lat: 38.7139, lng: -9.1334))
        #expect(venue.distanceMeters == 450)
        #expect(venue.walkMinutes == 6)
        #expect(venue.rating == 4.6)
        #expect(venue.ratingCount == 1832)
        #expect(venue.priceLevel == 2)
        #expect(venue.websiteUrl == nil)
        #expect(venue.address == "R. Example 1, Lisboa")
        #expect(venue.knownFor == "Impressionist collection and rooftop view")
        #expect(venue.tryThis == [TryThis(name: "Water Lilies room", source: .reviews)])
        #expect(venue.hours.status == .open)
        #expect(venue.hours.statusText == "Open until 18:00")
        #expect(venue.hours.alwaysOpen == false)
        #expect(venue.hours.today == [HoursWindow(open: "10:00", close: "18:00")])
    }

    @Test func nullableVenueFieldsMayBeAbsentOrNull() throws {
        let body = """
        {"id":"x","name":"N","kind":"K","blurb":"B","location":{"lat":1,"lng":2},"address":null,
         "distanceMeters":120.5,"walkMinutes":2,"rating":null,"ratingCount":null,"priceLevel":null,
         "hours":{"status":"unknown","statusText":"","alwaysOpen":false,"today":[]},
         "googleMapsUrl":"https://maps.google.com"}
        """
        let venue = try APIClient.decode(Venue.self, from: Data(body.utf8))
        #expect(venue.address == nil)
        // Neither key is present: nil and [], not a decoding failure.
        #expect(venue.knownFor == nil)
        #expect(venue.tryThis.isEmpty)
        #expect(venue.rating == nil)
        #expect(venue.ratingCount == nil)
        #expect(venue.priceLevel == nil)
        #expect(venue.websiteUrl == nil)
        #expect(venue.distanceMeters == 120.5)
        #expect(venue.hours.status == .unknown)
    }

    @Test func knownForAndTryThisEdgeCases() throws {
        let explicitNulls = """
        {"id":"x","name":"N","kind":"K","blurb":"B","knownFor":null,"tryThis":[],
         "location":{"lat":1,"lng":2},"distanceMeters":10,"walkMinutes":1,
         "hours":{"status":"open","statusText":"","alwaysOpen":true,"today":[]},"googleMapsUrl":"u"}
        """
        let empty = try APIClient.decode(Venue.self, from: Data(explicitNulls.utf8))
        #expect(empty.knownFor == nil)
        #expect(empty.tryThis.isEmpty)

        let both = """
        {"id":"x","name":"N","kind":"K","blurb":"B","knownFor":"Pastéis de nata",
         "tryThis":[{"name":"Custard tart","source":"well_known"},{"name":"Ginjinha","source":"reviews"}],
         "location":{"lat":1,"lng":2},"distanceMeters":10,"walkMinutes":1,
         "hours":{"status":"open","statusText":"","alwaysOpen":true,"today":[]},"googleMapsUrl":"u"}
        """
        let filled = try APIClient.decode(Venue.self, from: Data(both.utf8))
        #expect(filled.knownFor == "Pastéis de nata")
        #expect(filled.tryThis.map(\.name) == ["Custard tart", "Ginjinha"])
        #expect(filled.tryThis.map(\.source) == [.wellKnown, .reviews])

        // An unfamiliar source is the conservative one, not a failure.
        let future = try JSONDecoder().decode([TryThis].self, from: Data(#"[{"name":"X","source":"tiktok"}]"#.utf8))
        #expect(future[0].source == .wellKnown)
        let encoded = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode([TryThis(name: "X", source: .wellKnown)])) as? [[String: String]])
        #expect(encoded == [["name": "X", "source": "well_known"]])
    }

    @Test(arguments: [
        ("open", HoursStatus.open), ("closing_soon", .closingSoon), ("closed", .closed),
        ("unknown", .unknown), ("some_future_status", .unknown),
    ])
    func hoursStatusDecoding(raw: String, expected: HoursStatus) throws {
        let status = try JSONDecoder().decode([HoursStatus].self, from: Data(#"["\#(raw)"]"#.utf8))
        #expect(status == [expected])
    }

    @Test func hoursStatusEncodesSnakeCase() throws {
        let data = try JSONEncoder().encode([HoursStatus.closingSoon])
        #expect(String(decoding: data, as: UTF8.self) == #"["closing_soon"]"#)
    }

    @Test func venueSearchRequestEncodesTheContractShape() throws {
        let request = VenueSearchRequest(
            location: SearchLocation(lat: 38.7118, lng: -9.13, label: "Alfama · Lisbon"),
            localTime: "2026-09-20T14:20",
            radius: Radius(value: 2, unit: .km),
            query: "Show me museums",
            limit: 8,
            timeFormat: .h12
        )
        let object = try json(request)
        let location = try #require(object["location"] as? [String: Any])
        let radius = try #require(object["radius"] as? [String: Any])

        #expect(Set(object.keys) == ["location", "localTime", "radius", "query", "limit", "timeFormat"])
        #expect(location["lat"] as? Double == 38.7118)
        #expect(location["lng"] as? Double == -9.13)
        #expect(location["label"] as? String == "Alfama · Lisbon")
        #expect(object["localTime"] as? String == "2026-09-20T14:20")
        #expect(radius["value"] as? Double == 2)
        #expect(radius["unit"] as? String == "km")
        #expect(object["query"] as? String == "Show me museums")
        #expect(object["limit"] as? Int == 8)
        #expect(object["timeFormat"] as? String == "12h")
    }

    @Test func optionalRequestFieldsAreOmitted() throws {
        let request = VenueSearchRequest(
            location: SearchLocation(lat: 1, lng: 2), localTime: "2026-01-01T00:00",
            radius: Radius(value: 1, unit: .mi), query: "q"
        )
        let object = try json(request)
        #expect(object["limit"] == nil)
        #expect(object["timeFormat"] == nil)
        #expect((object["location"] as? [String: Any])?["label"] == nil)
        #expect((object["radius"] as? [String: Any])?["unit"] as? String == "mi")
    }

    @Test func sessionRequestAndResponse() throws {
        #expect(try json(SessionRequest())["client"] as? String == "ios")

        let plain = try APIClient.decode(Session.self, from: Data(#"{"token":"eyJ","tokenType":"Bearer","expiresAt":"2026-09-20T15:20:00Z"}"#.utf8))
        #expect(plain.token == "eyJ")
        #expect(plain.tokenType == "Bearer")
        #expect(plain.expiresAt == Date(timeIntervalSince1970: 1_789_917_600))

        let fractional = try APIClient.decode(Session.self, from: Data(#"{"token":"t","tokenType":"Bearer","expiresAt":"2026-09-20T15:20:00.000000Z"}"#.utf8))
        #expect(fractional.expiresAt == plain.expiresAt)
    }

    @Test func malformedDateIsADecodingError() {
        #expect(throws: APIError.self) {
            try APIClient.decode(Session.self, from: Data(#"{"token":"t","tokenType":"Bearer","expiresAt":"tomorrow"}"#.utf8))
        }
    }

    @Test func locationResponses() throws {
        let search = try APIClient.decode(LocationSearchResponse.self, from: Data(#"{"results":[{"label":"Alfama · Lisbon","lat":38.7118,"lng":-9.13}]}"#.utf8))
        #expect(search.results == [LocationResult(label: "Alfama · Lisbon", lat: 38.7118, lng: -9.13)])
        #expect(search.results[0].coordinate == Coordinate(lat: 38.7118, lng: -9.13))

        let reverse = try APIClient.decode(ReverseGeocodeResponse.self, from: Data(#"{"location":{"label":"38.7118, -9.1300","lat":38.7118,"lng":-9.13}}"#.utf8))
        #expect(reverse.location.label == "38.7118, -9.1300")
    }

    @Test func locationsCarryANullableCity() throws {
        let search = try APIClient.decode(LocationSearchResponse.self, from: Data(#"{"results":[{"label":"Alfama · Lisbon","city":"Lisbon","lat":38.7118,"lng":-9.13}]}"#.utf8))
        #expect(search.results.first?.city == "Lisbon")

        let unnamed = try APIClient.decode(ReverseGeocodeResponse.self, from: Data(#"{"location":{"label":"42.2076, -83.3608","city":null,"lat":42.2076,"lng":-83.3608}}"#.utf8))
        #expect(unnamed.location.city == nil)

        // Older payloads without the key still decode.
        let legacy = try APIClient.decode(LocationResult.self, from: Data(#"{"label":"Porto","lat":41.15,"lng":-8.61}"#.utf8))
        #expect(legacy.city == nil)
    }

    @Test func contextResponseWithAndWithoutValues() throws {
        let full = try APIClient.decode(ContextResponse.self, from: Data("""
        {"weather":{"temperatureC":22.0,"temperatureF":71.6,"condition":"Clear"},
         "daylight":{"sunrise":"07:21","sunset":"19:48","remainingMinutes":328},"timeZone":"Europe/Lisbon"}
        """.utf8))
        #expect(full.weather == Weather(temperatureC: 22, temperatureF: 71.6, condition: "Clear"))
        #expect(full.daylight == Daylight(sunrise: "07:21", sunset: "19:48", remainingMinutes: 328))
        #expect(full.timeZone == "Europe/Lisbon")

        let empty = try APIClient.decode(ContextResponse.self, from: Data(#"{"weather":null,"daylight":null,"timeZone":null}"#.utf8))
        #expect(empty == ContextResponse())
    }

    @Test func contextRequestShape() throws {
        let object = try json(ContextRequest(location: Coordinate(lat: 1.5, lng: -2.5), localTime: "2026-09-20T14:20"))
        #expect((object["location"] as? [String: Any])?["lat"] as? Double == 1.5)
        #expect((object["location"] as? [String: Any])?["lng"] as? Double == -2.5)
        #expect(object["localTime"] as? String == "2026-09-20T14:20")
    }

    @Test func errorEnvelope() throws {
        let envelope = try JSONDecoder().decode(ErrorEnvelope.self, from: Data("""
        {"error":{"code":"validation_failed","message":"The given data was invalid.","details":{"radius.value":["Too big"]}}}
        """.utf8))
        #expect(envelope.error.code == "validation_failed")
        #expect(envelope.error.details == ["radius.value": ["Too big"]])

        let bare = try JSONDecoder().decode(ErrorEnvelope.self, from: Data(#"{"error":{"code":"not_found","message":"Nope"}}"#.utf8))
        #expect(bare.error.details == nil)
    }
}

@Suite("Sign-in providers in the session")
struct SessionProvidersTests {
    @Test func aSessionCarriesTheProvidersTheDeploymentCanUse() throws {
        let json = #"{"token":"t","tokenType":"Bearer","expiresAt":"2026-09-20T15:20:00Z","signInProviders":["google"]}"#
        let session = try APIClient.decode(Session.self, from: Data(json.utf8))

        #expect(session.signInProviders == ["google"])
    }

    // An installed app can meet an API deployed before this field existed. That is "we were not
    // told", not a broken response — and it must not stop the app getting a session at all.
    @Test func anOlderResponseWithoutTheFieldStillDecodes() throws {
        let json = #"{"token":"t","tokenType":"Bearer","expiresAt":"2026-09-20T15:20:00Z"}"#
        let session = try APIClient.decode(Session.self, from: Data(json.utf8))

        #expect(session.signInProviders.isEmpty)
        #expect(session.token == "t")
    }
}
