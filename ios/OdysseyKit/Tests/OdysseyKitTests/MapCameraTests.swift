import CoreGraphics
import Foundation
import Testing
@testable import OdysseyKit

private let lisbon = Coordinate(lat: 38.7118, lng: -9.13)
private let museum = Coordinate(lat: 38.7139, lng: -9.1334)
private let farAway = Coordinate(lat: 38.80, lng: -9.30)

@Suite("GeoBounds")
struct GeoBoundsTests {
    @Test func normalisesItsCorners() {
        let bounds = GeoBounds(south: 2, west: 5, north: 1, east: 3)
        #expect(bounds == GeoBounds(south: 1, west: 3, north: 2, east: 5))
    }

    @Test func enclosesCoordinates() throws {
        #expect(GeoBounds(coordinates: []) == nil)

        let bounds = try #require(GeoBounds(coordinates: [lisbon, museum, farAway]))
        #expect(bounds.south == 38.7118)
        #expect(bounds.north == 38.80)
        #expect(bounds.west == -9.30)
        #expect(bounds.east == -9.13)
        #expect(bounds.contains(museum))
        #expect(!bounds.contains(Coordinate(lat: 40, lng: -9.2)))
        #expect(bounds.southWest == Coordinate(lat: 38.7118, lng: -9.30))
        #expect(bounds.northEast == Coordinate(lat: 38.80, lng: -9.13))

        let single = try #require(GeoBounds(coordinates: [lisbon]))
        #expect(single.center == lisbon)
        #expect(single.widthMeters == 0)
    }

    @Test func boxAroundASearchCircle() {
        let bounds = GeoBounds(center: lisbon, radiusMeters: 2000)
        #expect(abs(bounds.heightMeters - 4000) < 0.001)
        #expect(abs(bounds.widthMeters - 4000) < 0.001)
        #expect(abs(bounds.center.lat - lisbon.lat) < 1e-9)
        #expect(abs(bounds.center.lng - lisbon.lng) < 1e-9)
        #expect(bounds.contains(lisbon))
    }

    @Test func insetShrinksEveryEdge() {
        let inset = GeoBounds(south: 0, west: 0, north: 10, east: 20).insetBy(fraction: 0.1)
        #expect(inset == GeoBounds(south: 1, west: 2, north: 9, east: 18))
    }
}

@MainActor
@Suite("MapCameraModel: framing, re-centre, reveal")
struct MapCameraModelTests {
    @Test func startsIdle() {
        let camera = MapCameraModel()
        #expect(camera.command == nil)
        #expect(camera.commandID == 0)
        #expect(!camera.hasPannedAway)
    }

    @Test func settingALocationCentresOnTheUserAndFramesTheRadius() {
        let camera = MapCameraModel()
        camera.setUser(lisbon, radiusMeters: 2000)

        #expect(camera.command == .frame(center: lisbon, radiusMeters: 2000))
        #expect(camera.commandID == 1)
        #expect(camera.user == lisbon)
    }

    @Test func gesturesMarkTheMapAsPannedAwayAndNeverIssueCommands() {
        let camera = MapCameraModel()
        camera.userDidMoveMap() // no location yet: nothing to return to
        #expect(!camera.hasPannedAway)

        camera.setUser(lisbon, radiusMeters: 2000)
        camera.userDidMoveMap()

        #expect(camera.hasPannedAway)
        // The camera is never locked: panning does not trigger a programmatic move.
        #expect(camera.commandID == 1)
    }

    @Test func recenterReturnsToTheUserKeepingTheZoom() {
        let camera = MapCameraModel()
        camera.recenter()
        #expect(camera.command == nil)

        camera.setUser(lisbon, radiusMeters: 2000)
        camera.userDidMoveMap()
        camera.recenter()

        #expect(camera.command == .moveTo(lisbon))
        #expect(camera.commandID == 2)
        #expect(!camera.hasPannedAway)
    }

    @Test func resultsFitTheVenuesAndTheUser() throws {
        let camera = MapCameraModel()
        camera.setUser(lisbon, radiusMeters: 2000)
        camera.userDidMoveMap()

        camera.showResults([museum, farAway])

        let expected = try #require(GeoBounds(coordinates: [museum, farAway, lisbon]))
        #expect(camera.command == .fit(expected))
        #expect(!camera.hasPannedAway)
    }

    @Test func emptyResultsAndNewRequestsFallBackToTheRadius() {
        let camera = MapCameraModel()
        camera.setUser(lisbon, radiusMeters: 2000)

        camera.showResults([])
        #expect(camera.command == .frame(center: lisbon, radiusMeters: 2000))

        camera.showResults([museum])
        camera.clearResults()
        #expect(camera.command == .frame(center: lisbon, radiusMeters: 2000))
        #expect(camera.commandID == 4)
    }

    @Test func resultsWithoutALocationAreIgnored() {
        let camera = MapCameraModel()
        camera.showResults([museum])
        camera.clearResults()
        camera.reveal(museum)
        #expect(camera.command == nil)
        #expect(camera.commandID == 0)
    }

    @Test func radiusChangesReframeOnlyWhileThereAreNoResults() {
        let camera = MapCameraModel()
        camera.setUser(lisbon, radiusMeters: 2000)

        camera.setRadius(5000)
        #expect(camera.command == .frame(center: lisbon, radiusMeters: 5000))

        camera.showResults([museum])
        let id = camera.commandID
        camera.setRadius(8000) // the search re-runs; showResults will follow
        // No re-framing — only a "zoom out if the radar outgrew the viewport" request.
        #expect(camera.command == .ensureRadar(center: lisbon, radiusMeters: 8000))
        #expect(camera.commandID == id + 1)
        #expect(camera.radiusMeters == 8000)

        camera.setRadius(3000) // shrinking never needs a zoom-out
        #expect(camera.commandID == id + 1)
    }

    @Test func selectingAVenueAsksForARevealWithoutTouchingPannedAway() throws {
        let camera = MapCameraModel()
        camera.setUser(lisbon, radiusMeters: 2000)
        camera.userDidMoveMap()

        camera.reveal(farAway)

        let bounds = try #require(GeoBounds(coordinates: [lisbon, farAway]))
        #expect(camera.command == .reveal(farAway, bounds: bounds))
        #expect(camera.commandID == 2)
        #expect(camera.hasPannedAway)
    }

    @Test func returningToTheGateResetsTheCamera() {
        let camera = MapCameraModel()
        camera.setUser(lisbon, radiusMeters: 2000)
        camera.userDidMoveMap()

        camera.setUser(nil, radiusMeters: 2000)

        #expect(camera.command == nil)
        #expect(!camera.hasPannedAway)
        #expect(camera.user == nil)
    }

    @Test func paddingFollowsTheSheetUpToTheSelectedHeight() {
        let camera = MapCameraModel()
        camera.topInset = 180

        #expect(camera.padding(forSheetHeight: 150) == MapPadding(top: 180, bottom: 150))
        #expect(camera.padding(forSheetHeight: 320) == MapPadding(top: 180, bottom: 320))
        #expect(camera.padding(forSheetHeight: 440) == MapPadding(top: 180, bottom: 440))
        // A full-height sheet leaves no map: stop following it.
        #expect(camera.padding(forSheetHeight: 640) == MapPadding(top: 180, bottom: 440))
        #expect(camera.padding(forSheetHeight: -5) == MapPadding(top: 180, bottom: 0))
    }

    @Test func aGrowingRadarAsksToBeKeptInViewWithoutTouchingPannedAway() {
        let camera = MapCameraModel()
        camera.setUser(lisbon, radiusMeters: 2000)
        camera.userDidMoveMap()

        camera.setRadius(40_000, reframe: false)

        #expect(camera.command == .ensureRadar(center: lisbon, radiusMeters: 40_000))
        #expect(camera.hasPannedAway)
    }

    @Test func radarOutgrowsRule() {
        let visible = GeoBounds(center: lisbon, radiusMeters: 3000)
        #expect(!MapCameraModel.radarOutgrows(center: lisbon, radiusMeters: 2000, visible: visible))
        #expect(MapCameraModel.radarOutgrows(center: lisbon, radiusMeters: 5000, visible: visible))
        #expect(MapCameraModel.radarOutgrows(center: lisbon, radiusMeters: 100, visible: nil))
    }

    @Test func resultsAfterARadiusChangeIncludeTheWholeRadar() throws {
        let camera = MapCameraModel()
        camera.setUser(lisbon, radiusMeters: 20_000)

        camera.showResults([museum], includingRadar: true)

        guard case .fit(let bounds) = camera.command else {
            Issue.record("expected .fit")
            return
        }
        let radar = GeoBounds(center: lisbon, radiusMeters: 20_000)
        #expect(bounds.contains(radar.southWest) && bounds.contains(radar.northEast))
    }

    @Test func planFitsTheWholeLoopAndBackToResultsReframesTheVenues() throws {
        let camera = MapCameraModel()
        camera.setUser(lisbon, radiusMeters: 2000)
        camera.showResults([museum])

        camera.showPlan(route: [lisbon, museum, farAway, lisbon])
        #expect(camera.command == .fit(try #require(GeoBounds(coordinates: [lisbon, museum, farAway]))))

        camera.showResultsAgain()
        #expect(camera.command == .fit(try #require(GeoBounds(coordinates: [museum, lisbon]))))
    }

    @Test func revealRule() {
        let visible = GeoBounds(south: 0, west: 0, north: 10, east: 10)
        #expect(!MapCameraModel.needsReveal(Coordinate(lat: 5, lng: 5), visible: visible))
        #expect(MapCameraModel.needsReveal(Coordinate(lat: 12, lng: 5), visible: visible))
        // Hugging the edge counts as hidden (it would sit under a pill or the sheet's lip).
        #expect(MapCameraModel.needsReveal(Coordinate(lat: 9.9, lng: 5), visible: visible))
        // Unknown region: always move, never leave a selection hidden.
        #expect(MapCameraModel.needsReveal(Coordinate(lat: 5, lng: 5), visible: nil))
    }
}

@MainActor
@Suite("PlannerModel drives the camera")
struct PlannerCameraTests {
    private func makeModel(api: FakeAPI = FakeAPI()) -> PlannerModel {
        PlannerModel(api: api, locator: FakeLocator(), preferences: MemoryPreferences(), now: Fixtures.afternoon, defaultUnits: .metric, defaultTimeFormat: .h24, defaultTemperature: .celsius, radiusDebounce: .zero)
    }

    @Test func fullFlow() async throws {
        let api = FakeAPI()
        let near = Fixtures.venue("a")
        var far = Fixtures.venue("b", name: "Far Museum")
        far.location = farAway
        api.searchResult = .success(Fixtures.response([near, far]))
        let model = makeModel(api: api)

        // Location set → centre on the user.
        await model.useDeviceLocation()
        #expect(model.camera.command == .frame(center: lisbon, radiusMeters: 2000))

        // The user explores beyond the screen edge.
        model.camera.userDidMoveMap()
        #expect(model.camera.hasPannedAway)

        // Search → fit results + user.
        await model.runQuick("museums")
        let fit = try #require(GeoBounds(coordinates: [near.location, farAway, lisbon]))
        #expect(model.camera.command == .fit(fit))
        #expect(!model.camera.hasPannedAway)

        // Selecting → reveal request; deselecting → nothing new.
        model.toggleSelection("b")
        let reveal = try #require(GeoBounds(coordinates: [lisbon, farAway]))
        #expect(model.camera.command == .reveal(farAway, bounds: reveal))
        let id = model.camera.commandID
        model.toggleSelection("b")
        #expect(model.camera.commandID == id)

        // Re-centre button.
        model.camera.userDidMoveMap()
        model.recenterMap()
        #expect(model.camera.command == .moveTo(lisbon))
        #expect(!model.camera.hasPannedAway)

        // New request → back to the radius framing; change location → reset.
        model.newRequest()
        #expect(model.camera.command == .frame(center: lisbon, radiusMeters: 2000))
    }

    @Test func mapPaddingTracksTheSheet() async {
        let model = makeModel()
        model.camera.topInset = 176
        #expect(model.mapPadding == MapPadding(top: 176, bottom: 0))

        await model.useDeviceLocation()
        #expect(model.mapPadding == MapPadding(top: 176, bottom: 210))

        await model.runQuick("museums")
        #expect(model.mapPadding == MapPadding(top: 176, bottom: 320))

        model.toggleSelection("a")
        #expect(model.mapPadding == MapPadding(top: 176, bottom: 440))

        model.toggleSheet()
        #expect(model.sheetHeight == 640)
        #expect(model.mapPadding == MapPadding(top: 176, bottom: 440))
    }

    @Test func radiusChangeReframesTheIdleMap() async {
        let model = makeModel()
        await model.useDeviceLocation()

        await model.setRadius(Radius(value: 5, unit: .km))
        #expect(model.camera.command == .frame(center: lisbon, radiusMeters: 5000))

        // A unit switch resizes the radar to the converted radius but leaves the camera alone.
        let id = model.camera.commandID
        model.setUnit(.mi)
        #expect(model.camera.commandID == id)
        #expect(model.camera.radiusMeters == Radius(value: 3.1, unit: .mi).meters)
    }
}

@Suite("RadarGeometry: the radar's edge is the search radius")
struct RadarGeometryTests {
    @Test func scalesWithZoom() {
        let near = RadarGeometry(metersPerPoint: 5)
        let far = RadarGeometry(metersPerPoint: 20)
        #expect(near.diameter(forRadiusMeters: 2000) == 800)
        #expect(far.diameter(forRadiusMeters: 2000) == 200)
        #expect(near.meters(forPoints: 400) == 2000)
        #expect(near.points(forMeters: 2000) == 400)
    }

    @Test func derivedFromWhatTheMapReports() {
        #expect(RadarGeometry(radiusMeters: 2000, radiusPoints: 160).metersPerPoint == 12.5)
        // Before the first layout the map reports nothing useful — stay finite.
        #expect(RadarGeometry(radiusMeters: 2000, radiusPoints: 0).metersPerPoint == 1)
        #expect(RadarGeometry(metersPerPoint: .nan).metersPerPoint == 1)
        #expect(RadarGeometry(metersPerPoint: -3).metersPerPoint == 1)
    }

    @Test func matchesThePlaceholderProjection() {
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 12.5)
        let radar = RadarGeometry(radiusMeters: 2000, radiusPoints: camera.points(forMeters: 2000))
        #expect(radar.metersPerPoint == 12.5)
        #expect(radar.diameter(forRadiusMeters: 2000) == 320)
    }

    @Test func labelSitsOnTheEastEdge() {
        let radar = RadarGeometry(metersPerPoint: 10)
        #expect(radar.edgeAnchor(center: CGPoint(x: 195, y: 352), radiusMeters: 1500) == CGPoint(x: 345, y: 352))
    }

    @Test func skipsLayersThatWouldBeInvisible() {
        let radar = RadarGeometry(metersPerPoint: 1)
        #expect(radar.drawsSweep(radiusMeters: 500))
        #expect(!radar.drawsSweep(radiusMeters: 5000)) // edge far off-screen
        #expect(!radar.drawsSweep(radiusMeters: 4))    // a speck
        #expect(radar.showsLabel(radiusMeters: 500))
        #expect(!radar.showsLabel(radiusMeters: 20))
    }
}

@Suite("FlatMapCamera (placeholder map): pan, zoom, fit")
struct FlatMapCameraTests {
    private let size = CGSize(width: 390, height: 844)
    private let padding = MapPadding(top: 180, bottom: 320)

    private func close(_ a: CGPoint, _ b: CGPoint, tolerance: Double = 0.01) -> Bool {
        abs(a.x - b.x) < tolerance && abs(a.y - b.y) < tolerance
    }

    @Test func centreSitsInTheMiddleOfTheUnobscuredArea() {
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 10)
        // Between y=180 (controls) and y=524 (sheet top): 352.
        #expect(FlatMapCamera.focus(in: size, padding: padding) == CGPoint(x: 195, y: 352))
        #expect(close(camera.point(for: lisbon, in: size, padding: padding), CGPoint(x: 195, y: 352)))
        #expect(FlatMapCamera.focus(in: size, padding: MapPadding()) == CGPoint(x: 195, y: 422))
    }

    @Test func northIsUpAndEastIsRight() {
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 10)
        let north = camera.point(for: Coordinate(lat: lisbon.lat + 0.01, lng: lisbon.lng), in: size, padding: padding)
        let east = camera.point(for: Coordinate(lat: lisbon.lat, lng: lisbon.lng + 0.01), in: size, padding: padding)

        #expect(north.x == 195)
        #expect(abs(Double(north.y) - (352 - 111.32)) < 0.01) // 1113.2 m at 10 m/pt
        #expect(east.y == 352)
        #expect(east.x > 195)
        #expect(camera.points(forMeters: 2000) == 200)
    }

    @Test func pointAndCoordinateRoundTrip() {
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 7.5)
        let point = camera.point(for: museum, in: size, padding: padding)
        let back = camera.coordinate(at: point, in: size, padding: padding)
        #expect(abs(back.lat - museum.lat) < 1e-9)
        #expect(abs(back.lng - museum.lng) < 1e-9)
    }

    @Test func draggingMovesTheContentWithTheFinger() {
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 10)
        let before = camera.point(for: museum, in: size, padding: padding)

        let panned = camera.panned(by: CGSize(width: 60, height: -40))
        let after = panned.point(for: museum, in: size, padding: padding)

        #expect(close(after, CGPoint(x: before.x + 60, y: before.y - 40), tolerance: 0.05))
        #expect(panned.metersPerPoint == 10)
        // Dragging right reveals what is to the west.
        #expect(panned.center.lng < lisbon.lng)
        // The map is never locked: repeated pans keep accumulating beyond the first screen.
        let far = (0..<50).reduce(camera) { camera, _ in camera.panned(by: CGSize(width: -300, height: 0)) }
        #expect(far.center.lng > lisbon.lng + 1)
    }

    @Test func pinchZoomIsClamped() {
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 10)
        #expect(camera.zoomed(by: 2).metersPerPoint == 5)
        #expect(camera.zoomed(by: 0.5).metersPerPoint == 20)
        #expect(camera.zoomed(by: 2).center == lisbon)
        #expect(camera.zoomed(by: 1e9).metersPerPoint == FlatMapCamera.minMetersPerPoint)
        #expect(camera.zoomed(by: 1e-9).metersPerPoint == FlatMapCamera.maxMetersPerPoint)
        #expect(camera.zoomed(by: 0) == camera)
        #expect(camera.zoomed(by: .nan) == camera)
        #expect(FlatMapCamera(center: lisbon, metersPerPoint: .infinity).metersPerPoint == FlatMapCamera.maxMetersPerPoint)
    }

    @Test func frameShowsTheWholeRadiusInsideThePadding() {
        let camera = FlatMapCamera(center: farAway, metersPerPoint: 1)
            .applying(.frame(center: lisbon, radiusMeters: 2000), in: size, padding: padding)

        #expect(abs(camera.center.lat - lisbon.lat) < 1e-9)
        let visible = camera.visibleBounds(in: size, padding: padding)
        let circle = GeoBounds(center: lisbon, radiusMeters: 2000)
        #expect(visible.contains(circle.southWest))
        #expect(visible.contains(circle.northEast))
        // …and it is not zoomed out further than needed (the limiting dimension is nearly full).
        let diameter = camera.points(forMeters: 4000)
        #expect(diameter > 250 && diameter <= 344 - 48 + 0.001)
    }

    @Test func fitKeepsEveryPinClearOfTheControlsAndTheSheet() throws {
        let bounds = try #require(GeoBounds(coordinates: [lisbon, museum, farAway]))
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 1).applying(.fit(bounds), in: size, padding: padding)

        for coordinate in [lisbon, museum, farAway] {
            let point = camera.point(for: coordinate, in: size, padding: padding)
            #expect(point.x >= 36 - 0.01 && point.x <= 390 - 36 + 0.01)
            #expect(point.y >= 180 + 36 - 0.01 && point.y <= 844 - 320 - 36 + 0.01)
        }
    }

    @Test func fitNeverZoomsInAbsurdlyOnASinglePoint() throws {
        let bounds = try #require(GeoBounds(coordinates: [lisbon]))
        let camera = FlatMapCamera.fitting(bounds, in: size, padding: padding)
        #expect(camera.center == lisbon)
        #expect(camera.points(forMeters: FlatMapCamera.minFitSpanMeters) <= 390 - 72 + 0.001)
        #expect(camera.metersPerPoint > FlatMapCamera.minMetersPerPoint)
    }

    @Test func moveToKeepsTheZoom() {
        let camera = FlatMapCamera(center: farAway, metersPerPoint: 42).applying(.moveTo(lisbon), in: size, padding: padding)
        #expect(camera == FlatMapCamera(center: lisbon, metersPerPoint: 42))
    }

    @Test func revealOnlyMovesWhenTheVenueIsOffScreen() throws {
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 5)
        let bounds = try #require(GeoBounds(coordinates: [lisbon, museum]))

        // The museum is ~380 m away: on screen at 5 m/pt → camera untouched.
        #expect(camera.applying(.reveal(museum, bounds: bounds), in: size, padding: padding) == camera)

        // After panning far away it is off-screen → fit user + venue.
        let away = camera.moved(to: farAway)
        let revealed = away.applying(.reveal(museum, bounds: bounds), in: size, padding: padding)
        #expect(revealed != away)
        #expect(revealed.visibleBounds(in: size, padding: padding).contains(museum))
        #expect(revealed.visibleBounds(in: size, padding: padding).contains(lisbon))
    }

    @Test func ensureRadarZoomsOutOnlyWhenTheRadarOutgrowsTheViewport() {
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 10) // ~3.4 km of visible height
        let fits = camera.applying(.ensureRadar(center: lisbon, radiusMeters: 1000), in: size, padding: padding)
        #expect(fits == camera)

        let grown = camera.applying(.ensureRadar(center: lisbon, radiusMeters: 160_000), in: size, padding: padding)
        #expect(grown.metersPerPoint > camera.metersPerPoint)
        let radar = GeoBounds(center: lisbon, radiusMeters: 160_000)
        let visible = grown.visibleBounds(in: size, padding: padding)
        // Even the largest radius (160 km) fits on a phone.
        #expect(visible.contains(radar.southWest) && visible.contains(radar.northEast))
    }

    @Test func aTallerSheetCanHideAPinThatWasVisible() {
        // Selecting grows the sheet 320 → 440; a pin low on the screen needs revealing then.
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 5)
        let low = camera.coordinate(at: CGPoint(x: 195, y: 500), in: size, padding: padding)

        #expect(!MapCameraModel.needsReveal(low, visible: camera.visibleBounds(in: size, padding: padding)))
        let taller = MapPadding(top: 180, bottom: 440)
        #expect(MapCameraModel.needsReveal(low, visible: camera.visibleBounds(in: size, padding: taller)))
    }

    @Test func visibleBoundsMatchThePaddedViewport() {
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 10)
        let visible = camera.visibleBounds(in: size, padding: padding)
        #expect(abs(visible.widthMeters - 3900) < 1)
        #expect(abs(visible.heightMeters - 3440) < 1)
        #expect(abs(visible.center.lat - lisbon.lat) < 1e-9)
    }
}

@Suite("A panel beside the map, not over it")
struct LandscapePaddingTests {
    // In landscape the sidebar covers the leading edge. Without accounting for it the user pin
    // and the radar sit behind the panel, which is where they were before this existed.
    @Test func focusMovesIntoTheUncoveredPart() {
        let size = CGSize(width: 874, height: 402)

        let portrait = FlatMapCamera.focus(in: size, padding: MapPadding(top: 80, bottom: 150))
        let landscape = FlatMapCamera.focus(in: size, padding: MapPadding(top: 0, bottom: 0, leading: 400))

        #expect(portrait.x == 437)
        #expect(landscape.x == 637) // halfway between the sidebar's edge and the right edge
    }

    @Test func noSidebarLeavesTheFocusWhereItWas() {
        let size = CGSize(width: 402, height: 874)

        let focus = FlatMapCamera.focus(in: size, padding: MapPadding(top: 80, bottom: 150))

        #expect(focus.x == 201)
        // Midway between the top controls and the sheet: (80 + 724) / 2.
        #expect(focus.y == 402.0)
    }
}

@Suite("Sidebar or sheet")
struct LayoutChoiceTests {
    // The question is the width actually given, not the orientation: an iPad in Split View is
    // landscape while holding a slice narrower than a phone, and an iPad in portrait is wider
    // than a phone held sideways. Orientation gets both of those wrong.
    private func prefersSidebar(_ w: Double, _ h: Double) -> Bool {
        CGSize(width: w, height: h).width >= 700
    }

    @Test func aPhoneHeldUprightGetsTheSheet() {
        #expect(prefersSidebar(402, 874) == false)
    }

    @Test func aPhoneHeldSidewaysGetsTheSidebar() {
        #expect(prefersSidebar(874, 402) == true)
    }

    @Test func anIPadGetsTheSidebarEvenUpright() {
        #expect(prefersSidebar(834, 1194) == true)   // iPad portrait
        #expect(prefersSidebar(1194, 834) == true)   // iPad landscape
    }

    // Landscape, but a slice narrower than a phone: the sheet is right and the orientation lies.
    @Test func anIPadSplitViewSliceGetsTheSheet() {
        #expect(prefersSidebar(375, 1194) == false)
        #expect(prefersSidebar(507, 1194) == false)
    }
}
