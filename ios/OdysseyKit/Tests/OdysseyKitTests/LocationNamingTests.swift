import Foundation
import Testing
@testable import OdysseyKit

private let detroit = Coordinate(lat: 42.2076, lng: -83.3608)

@Suite("Location naming: pill vs sheet")
struct LocationNamingTests {
    @Test func namedDeviceFix() {
        let location = PlannerLocation(label: "Alfama · Lisbon", city: "Lisbon", coordinate: Fixtures.lisbon.coordinate, source: .device)
        #expect(!location.isCoordinateOnly)
        #expect(location.pillText == "Alfama · Lisbon")
        #expect(location.placeName == "Lisbon") // the sheet shows the nearest town / city
    }

    @Test func namedDeviceFixWithoutACityFallsBackToTheLabel() {
        let location = PlannerLocation(label: "Alfama · Lisbon", coordinate: Fixtures.lisbon.coordinate, source: .device)
        #expect(location.placeName == "Alfama · Lisbon")
    }

    @Test func unnamedDeviceFix() {
        let location = PlannerLocation(label: "42.2076, -83.3608", coordinate: detroit, source: .device)
        #expect(location.isCoordinateOnly)
        #expect(location.pillText == "LAT 42.2076 · LNG -83.3608")
        // Never the raw coordinates a second time.
        #expect(location.placeName == "Current location")
    }

    @Test func unnamedDeviceFixThatStillKnowsItsCity() {
        let location = PlannerLocation(label: "42.2076, -83.3608", city: "Romulus", coordinate: detroit, source: .device)
        #expect(location.pillText == "LAT 42.2076 · LNG -83.3608")
        #expect(location.placeName == "Romulus")
    }

    @Test func manualLocationPrefersWhatTheUserPicked() {
        let picked = PlannerLocation(label: "Ribeira · Porto", city: "Porto", typedText: "porto ribeira", coordinate: detroit, source: .manual)
        #expect(picked.pillText == "Ribeira · Porto")
        #expect(picked.placeName == "Ribeira · Porto")

        let cityOnly = PlannerLocation(label: "41.1400, -8.6100", city: "Porto", typedText: "porto", coordinate: detroit, source: .manual)
        #expect(cityOnly.placeName == "Porto")

        let typedOnly = PlannerLocation(label: "41.1400, -8.6100", typedText: "my hotel", coordinate: detroit, source: .manual)
        #expect(typedOnly.placeName == "my hotel")
        #expect(typedOnly.pillText == "LAT 42.2076 · LNG -83.3608")

        // Even typed coordinates are not echoed back in the sheet.
        let typedNumbers = PlannerLocation(label: "41.1400, -8.6100", typedText: "41.14, -8.61", coordinate: detroit, source: .manual)
        #expect(typedNumbers.placeName == "Current location")
    }

    @Test(arguments: [
        ("38.7118, -9.1300", true), ("42.2076,-83.3608", true), (" -12.5 , 130 ", true),
        ("Alfama · Lisbon", false), ("Springfield, IL", false), ("10 Downing St, London", false), ("1, 2, 3", false), ("", false),
    ])
    func recognisesCoordinateLabels(label: String, expected: Bool) {
        #expect(Format.isCoordinateLabel(label) == expected)
    }

    @Test func pillCoordinatesFormatting() {
        #expect(Format.pillCoordinates(detroit) == "LAT 42.2076 · LNG -83.3608")
        #expect(Format.pillCoordinates(Coordinate(lat: -33.86882, lng: 151.2)) == "LAT -33.8688 · LNG 151.2000")
    }
}

@MainActor
@Suite("PlannerModel keeps the city with the location")
struct PlannerLocationNamingTests {
    private func makeModel(api: FakeAPI) -> PlannerModel {
        PlannerModel(api: api, locator: FakeLocator(result: .success(detroit)), preferences: MemoryPreferences(), now: Fixtures.afternoon, defaultUnits: .metric, defaultTimeFormat: .h24, defaultTemperature: .celsius, radiusDebounce: .zero)
    }

    private func eventually(_ condition: () async -> Bool) async {
        for _ in 0..<2000 {
            if await condition() { return }
            await Task.yield()
        }
    }

    @Test func namedDeviceFix() async {
        let api = FakeAPI()
        api.reverseResult = .success(LocationResult(label: "Downtown · Romulus", city: "Romulus", lat: 42.2076, lng: -83.3608))
        let model = makeModel(api: api)

        await model.useDeviceLocation()

        #expect(model.location?.city == "Romulus")
        #expect(model.location?.pillText == "Downtown · Romulus")
        #expect(model.location?.placeName == "Romulus")
    }

    @Test func unnamedDeviceFix() async {
        let api = FakeAPI()
        api.reverseResult = .success(LocationResult(label: "42.2076, -83.3608", city: nil, lat: 42.2076, lng: -83.3608))
        let gate = Gate()
        api.searchGate = gate
        let model = makeModel(api: api)

        await model.useDeviceLocation()
        #expect(model.location?.pillText == "LAT 42.2076 · LNG -83.3608")
        #expect(model.location?.placeName == "Current location")

        // The thinking step and the request follow the same rule.
        let search = Task { await model.runQuick("museums") }
        for _ in 0..<2000 {
            if await gate.waitingCount == 1 { break }
            await Task.yield()
        }
        #expect(model.steps[1].text == "Locating you · Current location")
        #expect(api.searchRequests.first?.location.label == nil)
        await gate.open()
        await search.value
    }

    @Test func reverseGeocodingFailureIsAnUnnamedFix() async {
        let api = FakeAPI()
        api.reverseResult = .failure(APIError.upstream(message: "down"))
        let model = makeModel(api: api)

        await model.useDeviceLocation()

        #expect(model.location?.isCoordinateOnly == true)
        #expect(model.location?.isNaming == false)
        #expect(model.location?.placeName == "Current location")
    }

    // The search box needs a position, not a name: on a slow connection the name takes a second.
    @Test func thePlaceIsUsableBeforeItsNameAndWeatherArrive() async {
        let api = FakeAPI()
        api.reverseResult = .success(LocationResult(label: "Downtown · Romulus", city: "Romulus", lat: 42.2076, lng: -83.3608))
        let naming = Gate(), weather = Gate()
        api.reverseGate = naming
        api.contextGate = weather
        let model = makeModel(api: api)

        let locating = Task { await model.useDeviceLocation() }
        await eventually { await naming.waitingCount == 1 }
        await eventually { await weather.waitingCount == 1 }

        #expect(model.phase == .idle)
        #expect(!model.isLocating)
        #expect(model.location?.coordinate == detroit)
        // Words while the name is on its way, not a flash of coordinates.
        #expect(model.location?.isNaming == true)
        #expect(model.location?.pillText == "Current location")
        #expect(model.location?.placeName == "Current location")

        await model.runQuick("museums")
        #expect(api.searchRequests.count == 1)
        #expect(api.searchRequests.first?.location.label == nil)
        model.toggleDaySelection("a")
        model.toggleSelection("b")
        let result = model.result
        let camera = model.camera.commandID

        await naming.open()
        await eventually { model.location?.isNaming == false }
        // Only the words change: results, picks and the map stay as they are.
        #expect(model.location?.pillText == "Downtown · Romulus")
        #expect(model.location?.placeName == "Romulus")
        #expect(model.location?.source == .device)
        #expect(model.context == nil) // the weather is slower still, and holds nothing up

        await weather.open()
        await locating.value
        #expect(model.temperatureText == "22°")
        #expect(model.phase == .results)
        #expect(model.result == result)
        #expect(model.daySelection == ["a"])
        #expect(model.selectedVenueID == "b")
        #expect(model.camera.commandID == camera)
        #expect(api.searchRequests.count == 1)
    }

    @Test func aNameThatArrivesAfterAnotherPlaceWasChosenIsDropped() async {
        let api = FakeAPI()
        api.reverseResult = .success(LocationResult(label: "Downtown · Romulus", city: "Romulus", lat: 42.2076, lng: -83.3608))
        api.locationResults = .success([LocationResult(label: "Ribeira · Porto", city: "Porto", lat: 41.14, lng: -8.61)])
        let naming = Gate()
        api.reverseGate = naming
        let model = makeModel(api: api)
        let locating = Task { await model.useDeviceLocation() }
        await eventually { await naming.waitingCount == 1 }

        await model.pickLocation("Porto")
        await naming.open()
        await locating.value

        #expect(model.location?.label == "Ribeira · Porto")
        #expect(model.location?.city == "Porto")
    }

    @Test func manualLocation() async {
        let api = FakeAPI()
        api.locationResults = .success([LocationResult(label: "Ribeira · Porto", city: "Porto", lat: 41.14, lng: -8.61)])
        let model = makeModel(api: api)
        model.locationText = " porto ribeira "

        await model.submitLocationText()

        #expect(model.location?.source == .manual)
        #expect(model.location?.city == "Porto")
        #expect(model.location?.typedText == "porto ribeira")
        #expect(model.location?.placeName == "Ribeira · Porto")
        #expect(model.location?.pillText == "Ribeira · Porto")
    }
}
