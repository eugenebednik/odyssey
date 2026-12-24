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
        #expect(GeoBounds(south: 2, west: 5, north: 1, east: 3) == GeoBounds(south: 1, west: 3, north: 2, east: 5))
    }

    @Test func enclosesCoordinates() throws {
        #expect(GeoBounds(coordinates: []) == nil)
        let bounds = try #require(GeoBounds(coordinates: [lisbon, museum, farAway]))
        #expect(bounds == GeoBounds(south: 38.7118, west: -9.30, north: 38.80, east: -9.13))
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
        #expect(bounds.contains(lisbon))
    }
}

@Suite("The part of the map nothing lies over")
struct FreeAreaTests {
    private func rect(_ left: Double, _ top: Double, _ right: Double, _ bottom: Double) -> CGRect {
        CGRect(x: left, y: top, width: right - left, height: bottom - top)
    }
    private let map = CGRect(x: 0, y: 0, width: 1200, height: 800)

    @Test func besideAColumnHoweverWideTheTextMakesIt() {
        #expect(MapPadding.freeArea(of: map, covers: [rect(0, 0, 440, 800)]) == MapPadding(top: 28, bottom: 28, leading: 468, trailing: 28))
        #expect(MapPadding.freeArea(of: map, covers: [rect(0, 0, 560, 800)], margin: 10).leading == 570)
    }

    @Test func betweenTheBarAtTheTopAndTheSheetAtTheBottom() {
        let phone = rect(0, 0, 390, 844), bar = rect(12, 12, 378, 60), sheet = rect(0, 460, 390, 844)
        let free = MapPadding.freeArea(of: phone, covers: [bar, sheet], margin: 20)
        #expect(free == MapPadding(top: 80, bottom: 404, leading: 20, trailing: 20))
        // The order they are given in makes no difference.
        #expect(MapPadding.freeArea(of: phone, covers: [sheet, bar], margin: 20) == free)
    }

    @Test func onAMapThatDoesNotBeginAtTheCornerOfTheScreen() {
        let map = rect(100, 50, 1100, 750)
        #expect(MapPadding.freeArea(of: map, covers: [rect(0, 0, 400, 900)], margin: 0) == MapPadding(leading: 300))
    }

    @Test func isTheWholeMapWhenNothingCoversItAndWhenEverythingDoes() {
        #expect(MapPadding.freeArea(of: map, covers: [], margin: 0) == MapPadding())
        #expect(MapPadding.freeArea(of: map, covers: [rect(0, -50, 1200, 0)], margin: 0) == MapPadding())
        #expect(MapPadding.freeArea(of: map, covers: [rect(-10, -10, 1300, 900)]) == MapPadding())
    }

    @Test func andAsARectangleForTheNamesOnThePins() {
        let padding = MapPadding(top: 80, bottom: 40, leading: 480, trailing: 40)
        #expect(padding.freeRect(in: map.size) == rect(480, 80, 1160, 760))
    }

    @Test func fittingLeavesRoomForThePinsWhichStandAboveTheirPlace() {
        let free = MapPadding(top: 80, bottom: 404, leading: 20, trailing: 20)
        let fitted = free.forFitting(in: CGSize(width: 390, height: 844))
        #expect(fitted.top >= free.top + 42)
        #expect(fitted.bottom > free.bottom)
        #expect(fitted.leading == 48)
        #expect(fitted.trailing == 48)
    }

    /// With very large text the sheet leaves next to nothing, and a day in one town was shown on half the
    /// world.
    @Test func fitsAsIfThereWereALittleRoomWhenThereIsNextToNone() {
        let size = CGSize(width: 390, height: 844)
        for free in [150.0, 96, 40, 0] {
            let padding = MapPadding(top: 130, bottom: 844 - 130 - free)
            let room = padding.forFitting(in: size)
            #expect(abs(844 - room.top - room.bottom - 96) < 0.001, "\(free)")
            #expect(room.top >= 0 && room.bottom >= 0)
            #expect(padding.hasRoom(in: size) == (free >= 96))
        }
        // Above as well as below.
        let top = MapPadding(top: 820).forFitting(in: size)
        #expect(top.top == 748 && top.bottom == 0)
        // With room enough nothing is any different.
        let usual = MapPadding(top: 80, bottom: 404).forFitting(in: size)
        #expect(usual.top == 140 && abs(usual.bottom - 432.8) < 0.001)
    }

    /// Google's map adds what a fit keeps clear to what the panels cover, and that cannot be less than
    /// nothing.
    @Test func whatThePanelsCoverIsNeverMoreThanAFitKeepsClear() {
        let size = CGSize(width: 390, height: 844)
        let covered = MapPadding(top: 130, bottom: 700, leading: 20, trailing: 0), room = covered.forFitting(in: size)
        let shown = covered.within(room)
        #expect(shown.top <= room.top && shown.bottom <= room.bottom)
        #expect(shown.leading == 20 && shown.trailing == 0)
    }
}

@Suite("Column or sheet")
struct PanelLayoutTests {
    private func hasColumn(_ width: Double, _ height: Double) -> Bool { PanelLayout.hasColumn(CGSize(width: width, height: height)) }

    @Test func aPhoneHeldUprightGetsTheSheetAndHeldSidewaysTheColumn() {
        #expect(!hasColumn(402, 874))
        #expect(hasColumn(874, 402))
        #expect(PanelLayout.isSideways(CGSize(width: 874, height: 402)))
        #expect(PanelLayout.columnWidth(CGSize(width: 874, height: 402)) == 432)
    }

    @Test func anIPadGetsTheColumnEvenUpright() {
        #expect(hasColumn(834, 1194))
        #expect(hasColumn(1194, 834))
        #expect(!PanelLayout.isSideways(CGSize(width: 1194, height: 834)))
        #expect(PanelLayout.columnWidth(CGSize(width: 1194, height: 834)) == 410)
    }

    // Landscape, but a slice narrower than a phone: the sheet is right and the orientation lies.
    @Test func anIPadSplitViewSliceGetsTheSheet() {
        #expect(!hasColumn(375, 1194))
        #expect(!hasColumn(507, 1194))
    }
}

@Suite("When the map moves by itself")
@MainActor
struct MapCameraModelTests {
    private func scene(_ step: String, fit: [Coordinate] = [lisbon, farAway], focus: String? = nil, people: [String] = []) -> MapScene {
        var scene = MapScene(step: step)
        scene.fit = fit
        scene.focus = focus
        scene.people = people.map { ScenePerson(id: $0, at: museum, name: $0) }
        return scene
    }

    @Test func withNoMapNothingMoves() {
        let camera = MapCameraModel()
        camera.userDidMoveMap()
        camera.showAll()
        #expect(camera.target == nil)
        #expect(camera.moveID == 0)
        #expect(!camera.hasPannedAway)
    }

    @Test func aNewStepIsFittedEvenAfterAPan() throws {
        let camera = MapCameraModel()
        camera.show(scene("list 1"))
        #expect(camera.moveID == 1)
        let target = try #require(camera.target)
        #expect(target.contains(lisbon) && target.contains(farAway))
        camera.userDidMoveMap()
        #expect(camera.hasPannedAway)
        camera.show(scene("list 2"))
        #expect(camera.moveID == 2)
        #expect(!camera.hasPannedAway)
    }

    @Test func theSameStepMovesNothing() {
        let camera = MapCameraModel()
        camera.show(scene("list 1"))
        camera.show(scene("list 1", fit: [museum]))
        #expect(camera.moveID == 1)
    }

    @Test func openingARowMovesItAlsoAfterAPanClosingItOnlyWithoutOne() {
        let camera = MapCameraModel()
        camera.show(scene("list 1"))
        camera.userDidMoveMap()
        camera.show(scene("list 1", focus: "a"))
        #expect(camera.moveID == 2)
        camera.show(scene("list 1"))
        #expect(camera.moveID == 3)
        camera.show(scene("list 1", focus: "a"))
        camera.userDidMoveMap()
        camera.show(scene("list 1"))
        #expect(camera.moveID == 4)
        #expect(camera.hasPannedAway)
    }

    @Test func somebodyComingOntoTheMapIsShownUnlessThePersonHasMovedIt() {
        let camera = MapCameraModel()
        camera.show(scene("trip"))
        camera.show(scene("trip", people: ["ben"]))
        #expect(camera.moveID == 2)
        camera.userDidMoveMap()
        camera.show(scene("trip", people: ["ben", "cleo"]))
        #expect(camera.moveID == 2)
    }

    @Test func anotherFreeAreaFitsAgainAndShowAllAlwaysDoes() {
        let camera = MapCameraModel()
        camera.show(scene("list 1"))
        camera.freeAreaChanged()
        #expect(camera.moveID == 2)
        camera.userDidMoveMap()
        camera.freeAreaChanged()
        #expect(camera.moveID == 2)
        camera.showAll()
        #expect(camera.moveID == 3)
        #expect(!camera.hasPannedAway)
    }

    @Test func onceThereIsRoomAgainEverythingIsShownWhateverHappenedToTheMapMeanwhile() {
        let camera = MapCameraModel()
        camera.show(scene("list 1"))
        camera.freeAreaChanged(hasRoom: false)
        camera.userDidMoveMap()
        camera.freeAreaChanged()
        #expect(camera.moveID == 3)
        #expect(!camera.hasPannedAway)
        // Between two sizes that both have room, the map stays where the person moved it.
        camera.userDidMoveMap()
        camera.freeAreaChanged()
        #expect(camera.moveID == 3)
        #expect(camera.hasPannedAway)
    }

    @Test func neverComesCloserThanAFewStreets() throws {
        let camera = MapCameraModel()
        camera.show(scene("one", fit: [lisbon]))
        let target = try #require(camera.target)
        #expect(abs(target.heightMeters - MapCameraModel.closestMeters) < 0.01)
        #expect(abs(target.widthMeters - MapCameraModel.closestMeters) < 0.01)
    }

    @Test func withoutAPlaceThereIsNoMapAndTheNextOneStartsAfresh() {
        let camera = MapCameraModel()
        camera.show(scene("list 1"))
        camera.userDidMoveMap()
        camera.show(nil)
        #expect(camera.target == nil)
        #expect(!camera.hasPannedAway)
        camera.show(scene("list 1"))
        #expect(camera.moveID == 2)
    }
}

@Suite("What the map shows of a plan")
@MainActor
struct PlannerSceneTests {
    @Test func nothingUntilThereIsAPlace() async {
        let rig = Rig()
        #expect(rig.planner.mapScene() == nil)
        rig.planner.setPlace(Fixtures.soho)
        await settle()
        let scene = rig.planner.mapScene()
        #expect(scene?.pins.isEmpty == true)
        #expect(scene?.marks == [MapScene.Mark(label: "Start", at: Fixtures.soho.coordinate)])
        #expect(scene?.ring?.meters == 1850)
        #expect(scene?.searching == false)
    }

    @Test func aListHasItsNumbersAndTheRadarTurnsOnlyWhileItLooks() async throws {
        let rig = await Rig.withList(), planner = rig.planner
        let first = try #require(planner.mapScene())
        #expect(first.pins.map(\.label) == ["1", "2", "3"])
        #expect(first.pins.map(\.name) == planner.rows.map(\.venue.name))
        #expect(first.path == nil)
        planner.togglePick(Fixtures.art)
        rig.api.searches.wait()
        planner.say("lunch")
        await settle()
        #expect(planner.mapScene()?.searching == true)
        #expect(planner.mapScene()?.step != first.step)
    }

    @Test func aPlacePickedFromAnEarlierListKeepsItsPinWithATick() async throws {
        let rig = await Rig.withList(), planner = rig.planner
        planner.togglePick(Fixtures.art)
        planner.say("lunch")
        await settle()
        let scene = try #require(planner.mapScene())
        let art = try #require(scene.pins.first { $0.id == Fixtures.art.id })
        #expect(art.label == "✓")
        #expect(art.rank == .picked)
        #expect(scene.pins.count == 3)
    }

    @Test func anOpenRowIsJoinedToTheStartByAStraightLine() async throws {
        let rig = await Rig.withList(), planner = rig.planner
        planner.openRow(Fixtures.design.id)
        let scene = try #require(planner.mapScene())
        #expect(scene.focus == Fixtures.design.id)
        #expect(scene.path == [Fixtures.soho.coordinate, Fixtures.design.location])
        #expect(scene.fit == scene.path)
        #expect(scene.sketch)
    }

    @Test func aDayGoesRoundAndIsASketchOnlyWhileItIsMeasured() async throws {
        let rig = await Rig.withDay(), planner = rig.planner
        let scene = try #require(planner.mapScene())
        #expect(scene.pins.map(\.label) == ["1", "2", "3"])
        #expect(scene.pins.map(\.status) == ["Stop 1", "Stop 2", "Stop 3"])
        #expect(scene.path?.count == 5)
        #expect(scene.path?.first == scene.path?.last)
        #expect(!scene.sketch)
        #expect(scene.ring == nil)
        planner.openStop(Fixtures.art.id)
        planner.changeStay(Fixtures.art.id, by: 15)
        #expect(planner.mapScene()?.sketch == true)
    }

    @Test func withLittleRoomOnlyTheStopBeingChangedAndItsNeighbours() async throws {
        let rig = await Rig.withDay(), planner = rig.planner
        let first = try #require(planner.stopRows.first)
        planner.openStop(first.id)
        let small = try #require(planner.mapScene(compact: true)), large = try #require(planner.mapScene())
        #expect(small.fit == [Fixtures.soho.coordinate, first.stop.location, planner.stopRows[1].stop.location])
        #expect(large.fit.count == 4)
    }
}

@Suite("The radar's edge is the search radius")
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
        // Before the first layout the map reports nothing useful: stay finite.
        #expect(RadarGeometry(radiusMeters: 2000, radiusPoints: 0).metersPerPoint == 1)
        #expect(RadarGeometry(metersPerPoint: .nan).metersPerPoint == 1)
        #expect(RadarGeometry(metersPerPoint: -3).metersPerPoint == 1)
    }

    @Test func skipsLayersThatWouldBeInvisible() {
        let radar = RadarGeometry(metersPerPoint: 1)
        #expect(radar.drawsSweep(radiusMeters: 500))
        #expect(!radar.drawsSweep(radiusMeters: 5000)) // edge far off-screen
        #expect(!radar.drawsSweep(radiusMeters: 4)) // a speck
    }

    @Test func turnsOnlyWhileSomethingIsLookedForAndSomebodyCanSeeIt() {
        #expect(RadarGeometry.turns(searching: true, onScreen: true, reducedMotion: false))
        #expect(!RadarGeometry.turns(searching: false, onScreen: true, reducedMotion: false))
        #expect(!RadarGeometry.turns(searching: true, onScreen: false, reducedMotion: false))
        #expect(!RadarGeometry.turns(searching: true, onScreen: true, reducedMotion: true))
    }

    @Test func distanceAlongTheGround() {
        #expect(abs(lisbon.distance(to: lisbon.offset(east: 1000)) - 1000) < 5)
        #expect(abs(lisbon.distance(to: lisbon.offset(north: -2000)) - 2000) < 5)
        #expect(lisbon.distance(to: lisbon) == 0)
    }
}

@Suite("FlatMapCamera (placeholder map): pan, zoom, fit")
struct FlatMapCameraTests {
    private let size = CGSize(width: 390, height: 844)
    private let padding = MapPadding(top: 180, bottom: 320)

    private func close(_ a: CGPoint, _ b: CGPoint, tolerance: Double = 0.01) -> Bool {
        abs(a.x - b.x) < tolerance && abs(a.y - b.y) < tolerance
    }

    @Test func centreSitsInTheMiddleOfTheUncoveredArea() {
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 10)
        // Between y=180 (the bar) and y=524 (the sheet's top): 352.
        #expect(FlatMapCamera.focus(in: size, padding: padding) == CGPoint(x: 195, y: 352))
        #expect(close(camera.point(for: lisbon, in: size, padding: padding), CGPoint(x: 195, y: 352)))
        #expect(FlatMapCamera.focus(in: size, padding: MapPadding()) == CGPoint(x: 195, y: 422))
        // Beside a column: halfway between its edge and the right edge.
        #expect(FlatMapCamera.focus(in: CGSize(width: 874, height: 402), padding: MapPadding(leading: 400)).x == 637)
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
        let back = camera.coordinate(at: camera.point(for: museum, in: size, padding: padding), in: size, padding: padding)
        #expect(abs(back.lat - museum.lat) < 1e-9)
        #expect(abs(back.lng - museum.lng) < 1e-9)
    }

    @Test func draggingMovesTheContentWithTheFinger() {
        let camera = FlatMapCamera(center: lisbon, metersPerPoint: 10)
        let before = camera.point(for: museum, in: size, padding: padding)
        let panned = camera.panned(by: CGSize(width: 60, height: -40))
        #expect(close(panned.point(for: museum, in: size, padding: padding), CGPoint(x: before.x + 60, y: before.y - 40), tolerance: 0.05))
        #expect(panned.metersPerPoint == 10)
        // Dragging right shows what is to the west.
        #expect(panned.center.lng < lisbon.lng)
        // The map is never locked: repeated pans go on beyond the first screen.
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

    // The widest search there is, and three places near and far.
    @Test(arguments: [GeoBounds(center: lisbon, radiusMeters: 38_500), GeoBounds(coordinates: [lisbon, museum, farAway])!])
    func fitsEverythingInsideTheFreePartAndNoWiderThanNeeded(bounds: GeoBounds) {
        let camera = FlatMapCamera.fitting(bounds, in: size, padding: padding)
        for corner in [bounds.southWest, bounds.northEast] {
            let point = camera.point(for: corner, in: size, padding: padding)
            #expect(point.x >= 8 - 0.01 && point.x <= 390 - 8 + 0.01)
            #expect(point.y >= 180 + 8 - 0.01 && point.y <= 844 - 320 - 8 + 0.01)
        }
        // The tighter of the two sides is full.
        let full = max(camera.points(forMeters: bounds.widthMeters) / 374, camera.points(forMeters: bounds.heightMeters) / 328)
        #expect(abs(full - 1) < 0.01)
    }
}

@Suite("The line of a route")
struct PolylineTests {
    @Test func decodesGooglesReferenceExample() {
        #expect(Polyline.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@") == [
            Coordinate(lat: 38.5, lng: -120.2), Coordinate(lat: 40.7, lng: -120.95), Coordinate(lat: 43.252, lng: -126.453),
        ])
    }

    @Test func aSinglePointAndOtherPrecisions() {
        #expect(Polyline.decode("_p~iF~ps|U") == [Coordinate(lat: 38.5, lng: -120.2)])
        #expect(Polyline.decode("_p~iF~ps|U", precision: 6) == [Coordinate(lat: 3.85, lng: -12.02)])
        #expect(Polyline.decode("??") == [Coordinate(lat: 0, lng: 0)])
    }

    @Test func damagedInputNeverCrashesAndNeverYieldsImpossiblePlaces() {
        #expect(Polyline.decode("").isEmpty)
        // Half a pair at the end is dropped.
        #expect(Polyline.decode("_p~iF~ps|U_ulLnn").count == 1)
        for junk in ["\u{1}\u{2}", "~~~~~~~~~~~~~~~~~~~~~~~~~~", "_p~iF", "日本語"] {
            #expect(Polyline.decode(junk).allSatisfy { abs($0.lat) <= 90 && abs($0.lng) <= 180 })
        }
    }
}
