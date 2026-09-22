import Foundation
import Testing
@testable import OdysseyKit

@Suite("Travel times: models, client, formatting")
struct TravelTimesTests {
    @Test func decodesTheContractResponse() throws {
        let response = try APIClient.decode(TravelTimesResponse.self, from: Data("""
        {"mode":"drive","source":"google","results":[{"id":"ChIJ…","minutes":7,"distanceMeters":2890,"estimated":false}]}
        """.utf8))
        #expect(response.mode == .drive)
        #expect(response.source == "google")
        #expect(response.results == [TravelTime(id: "ChIJ…", minutes: 7, distanceMeters: 2890, estimated: false)])
    }

    @Test func encodesTheContractRequest() throws {
        let request = TravelTimesRequest(
            origin: Coordinate(lat: 38.7118, lng: -9.13), mode: .drive,
            destinations: [TravelDestination(id: "ChIJ…", lat: 38.7139, lng: -9.1334)]
        )
        let object = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(request)) as? [String: Any])
        let destination = try #require((object["destinations"] as? [[String: Any]])?.first)

        #expect(Set(object.keys) == ["origin", "mode", "destinations"])
        #expect((object["origin"] as? [String: Double]) == ["lat": 38.7118, "lng": -9.13])
        #expect(object["mode"] as? String == "drive")
        #expect(destination["id"] as? String == "ChIJ…")
        #expect(destination["lat"] as? Double == 38.7139)
        #expect(destination["lng"] as? Double == -9.1334)
    }

    @Test func modeVocabulary() {
        #expect(TravelMode.allCases.map(\.rawValue) == ["walk", "drive"])
        #expect(TravelMode.allCases.map(\.symbolName) == ["figure.walk", "car.fill"])
        #expect(TravelMode.allCases.map(\.caption) == ["on foot", "by car"])
        #expect(TravelMode.allCases.map(\.googleMapsValue) == ["walking", "driving"])
        #expect(TravelMode.allCases.map(\.label) == ["WALK", "DRIVE"])
    }

    @Test func clientPostsWithTheBearerTokenAndRetriesOnce401() async throws {
        let transport = FakeTransport()
        transport.enqueueSession(token: "old")
        transport.enqueue(401, #"{"error":{"code":"token_expired","message":"expired"}}"#)
        transport.enqueueSession(token: "new")
        transport.enqueue(200, #"{"mode":"walk","source":"estimate","results":[{"id":"a","minutes":6,"distanceMeters":450,"estimated":true}]}"#)
        let api = APIClient(baseURL: URL(string: "https://api.example.test")!, transport: transport, now: { Date(timeIntervalSince1970: 0) })

        let response = try await api.travelTimes(TravelTimesRequest(
            origin: Coordinate(lat: 1, lng: 2), mode: .walk, destinations: [TravelDestination(id: "a", lat: 3, lng: 4)]
        ))

        #expect(response.results.first?.estimated == true)
        #expect(response.source == "estimate")
        #expect(transport.paths == ["/v1/session", "/v1/travel-times", "/v1/session", "/v1/travel-times"])
        #expect(transport.requests[1].httpMethod == "POST")
        #expect(transport.requests[1].url?.query == nil) // coordinates stay in the body
        #expect(transport.requests[1].value(forHTTPHeaderField: "Authorization") == "Bearer old")
        #expect(transport.requests[3].value(forHTTPHeaderField: "Authorization") == "Bearer new")
        #expect(transport.requests[1].httpBody == transport.requests[3].httpBody)
    }

    @Test func travelText() {
        #expect(Format.travel(minutes: 7, estimated: false) == "7 min")
        #expect(Format.travel(minutes: 7, estimated: true) == "≈7 min")
        #expect(Format.travel(minutes: 75, estimated: true) == "≈1 h 15 min")
    }

    @Test func directionsLink() throws {
        let origin = Coordinate(lat: 38.7118, lng: -9.13)
        let real = try #require(Format.directionsURL(origin: origin, venue: Fixtures.venue("ChIJabc"), mode: .walk))
        let items = Dictionary(uniqueKeysWithValues: (URLComponents(url: real, resolvingAgainstBaseURL: false)?.queryItems ?? []).map { ($0.name, $0.value ?? "") })

        #expect(real.absoluteString.hasPrefix("https://www.google.com/maps/dir/?api=1&"))
        #expect(items == [
            "api": "1", "origin": "38.7118,-9.13", "destination": "38.7139,-9.1334",
            "destination_place_id": "ChIJabc", "travelmode": "walking",
        ])

        // Mock venues have no Place id to hand over.
        let mock = try #require(Format.directionsURL(origin: origin, venue: Fixtures.venue("mock-3"), mode: .drive))
        #expect(!mock.absoluteString.contains("destination_place_id"))
        #expect(mock.absoluteString.hasSuffix("travelmode=driving"))
    }
}

@MainActor
@Suite("PlannerModel: WALK / DRIVE")
struct PlannerTravelTests {
    private func makeModel(api: FakeAPI, preferences: MemoryPreferences = MemoryPreferences()) -> PlannerModel {
        PlannerModel(api: api, locator: FakeLocator(), preferences: preferences, now: Fixtures.afternoon, defaultUnits: .metric, defaultTimeFormat: .h24, defaultTemperature: .celsius, radiusDebounce: .zero)
    }

    private func eventually(_ condition: () async -> Bool) async {
        for _ in 0..<2000 {
            if await condition() { return }
            await Task.yield()
        }
    }

    @Test func defaultsToWalkAndRestoresTheSavedMode() {
        #expect(makeModel(api: FakeAPI()).travelMode == .walk)
        #expect(makeModel(api: FakeAPI(), preferences: MemoryPreferences(mode: .drive)).travelMode == .drive)
    }

    @Test func fetchesRoutedTimesAfterASearchFromTheUsersPosition() async {
        let api = FakeAPI()
        let model = makeModel(api: api)
        await model.useDeviceLocation()
        await model.runQuick("museums")

        let request = api.travelRequests.first
        #expect(api.travelRequests.count == 1)
        #expect(request?.origin == Coordinate(lat: 38.7118, lng: -9.13))
        #expect(request?.mode == .walk)
        #expect(request?.destinations.map(\.id) == ["a", "b"])
        #expect(request?.destinations.first?.lat == 38.7139)

        #expect(model.venues[0].travelText == "7 min")
        #expect(model.venues[0].travelMode == .walk)
        #expect(model.venues[0].distanceText == "520 m")
    }

    @Test func showsTheFallbackUntilTheAnswerArrives() async {
        let api = FakeAPI()
        let gate = Gate()
        api.travelGates[.walk] = gate
        let model = makeModel(api: api)
        await model.useDeviceLocation()

        let search = Task { await model.runQuick("museums") }
        await eventually { await gate.waitingCount == 1 }

        // Results are already on screen with the straight-line estimate.
        #expect(model.phase == .results)
        #expect(model.venues[0].travelText == "≈6 min")
        #expect(model.venues[0].distanceText == "450 m")

        await gate.open()
        await search.value
        #expect(model.venues[0].travelText == "7 min")
    }

    @Test func togglingTheModeRefetchesWithoutReRunningTheSearch() async {
        let api = FakeAPI()
        let preferences = MemoryPreferences()
        let gate = Gate()
        api.travelGates[.drive] = gate
        let model = makeModel(api: api, preferences: preferences)
        await model.useDeviceLocation()
        await model.runQuick("museums")
        model.toggleSelection("a")

        let toggle = Task { await model.setTravelMode(.drive) }
        await eventually { await gate.waitingCount == 1 }

        #expect(model.travelMode == .drive)
        #expect(preferences.savedMode == .drive)
        #expect(model.venues[0].travelText == "…") // no straight-line guess for driving
        #expect(model.venues[0].distanceText == "450 m")

        await gate.open()
        await toggle.value

        #expect(model.venues[0].travelText == "3 min")
        #expect(model.venues[0].distanceText == "1.4 km")
        #expect(api.travelRequests.map(\.mode) == [.walk, .drive])
        #expect(api.searchRequests.count == 1)
        #expect(model.selectedVenueID == "a")

        await model.setTravelMode(.drive) // unchanged: nothing to do
        #expect(api.travelRequests.count == 2)
    }

    @Test func estimatedTimesCarryTheApproxSign() async {
        let api = FakeAPI()
        api.travelResult = .success(TravelTimesResponse(mode: .walk, source: "estimate", results: [
            TravelTime(id: "a", minutes: 9, distanceMeters: 700, estimated: true),
        ]))
        let model = makeModel(api: api)
        await model.useDeviceLocation()
        await model.runQuick("museums")

        #expect(model.venues[0].travelText == "≈9 min")
        // A venue missing from the answer keeps its fallback.
        #expect(model.venues[1].travelText == "≈6 min")
    }

    @Test func aStaleAnswerForTheOldModeIsIgnored() async {
        let api = FakeAPI()
        let model = makeModel(api: api)
        await model.useDeviceLocation()
        await model.runQuick("museums")

        let slowDrive = Gate()
        api.travelGates[.drive] = slowDrive
        let toDrive = Task { await model.setTravelMode(.drive) }
        await eventually { await slowDrive.waitingCount == 1 }

        // The user flips back before driving times arrive.
        await model.setTravelMode(.walk)
        #expect(model.venues[0].travelText == "7 min")

        await slowDrive.open()
        await toDrive.value
        #expect(model.travelMode == .walk)
        #expect(model.venues[0].travelText == "7 min")
        #expect(model.venues[0].distanceText == "520 m")
    }

    @Test func errorsKeepTheFallbackSilently() async {
        let api = FakeAPI()
        api.travelResult = .failure(APIError.upstream(message: "routes down"))
        let model = makeModel(api: api)
        await model.useDeviceLocation()
        await model.runQuick("museums")

        #expect(model.phase == .results)
        #expect(model.searchError == nil)
        #expect(model.venues[0].travelText == "≈6 min")

        await model.setTravelMode(.drive)
        #expect(model.venues[0].travelText == "…")
        #expect(model.searchError == nil)
    }

    @Test func aNewResultSetOrPositionDropsTheOldTimes() async {
        let api = FakeAPI()
        let model = makeModel(api: api)
        await model.useDeviceLocation()
        await model.runQuick("museums")
        #expect(!model.travelTimes.isEmpty)

        // Radius change → new result set → re-timed.
        model.previewRadius(Radius(value: 4, unit: .km))
        await model.commitRadius()
        #expect(api.travelRequests.count == 2)

        model.newRequest()
        #expect(model.travelTimes.isEmpty)

        await model.runQuick("museums")

        // A new position drops the old times; the next search times from there.
        model.beginChangeLocation()
        await model.pickLocation("Porto")
        #expect(model.travelTimes.isEmpty)
        await model.runQuick("museums")
        #expect(api.travelRequests.last?.origin == Fixtures.lisbon.coordinate)
        #expect(api.travelRequests.count == 4)
    }

    @Test func noRequestWithoutVenues() async {
        let api = FakeAPI()
        api.searchResult = .success(Fixtures.response([]))
        let model = makeModel(api: api)
        await model.useDeviceLocation()
        await model.runQuick("museums")
        await model.setTravelMode(.drive)
        #expect(api.travelRequests.isEmpty)
    }

    @Test func directionsUseTheUsersPositionAndTheMode() async throws {
        let api = FakeAPI()
        let model = makeModel(api: api)
        let venue = Fixtures.venue("ChIJabc")
        // Before a location is known, fall back to the venue's own Maps link.
        #expect(model.directionsURL(for: venue)?.absoluteString == venue.googleMapsUrl)

        await model.useDeviceLocation()
        await model.setTravelMode(.drive)
        let url = try #require(model.directionsURL(for: venue))
        #expect(url.absoluteString.contains("origin=38.7118,-9.13"))
        #expect(url.absoluteString.contains("travelmode=driving"))
    }

    @Test func travelModePreferenceRoundTrip() throws {
        let suite = "odyssey.tests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let preferences = UserDefaultsPreferences(defaults: defaults)

        #expect(preferences.loadTravelMode() == nil)
        preferences.saveTravelMode(.drive)
        #expect(preferences.loadTravelMode() == .drive)
        defaults.set("teleport", forKey: "odyssey.travel.mode")
        #expect(preferences.loadTravelMode() == nil)
    }
}
