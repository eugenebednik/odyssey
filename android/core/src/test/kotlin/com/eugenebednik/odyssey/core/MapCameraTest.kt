package com.eugenebednik.odyssey.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val lisbon = Coordinate(38.7118, -9.13)
private val museum = Coordinate(38.7139, -9.1334)
private val farAway = Coordinate(38.80, -9.30)

// Twin of MapCameraTests.swift. The "PlannerModel drives the camera" suite lives with the
// planner's tests, since it needs a PlannerModel.

class GeoBoundsTest {
    @Test
    fun `normalises its corners`() {
        assertEquals(GeoBounds(1.0, 3.0, 2.0, 5.0), GeoBounds(south = 2.0, west = 5.0, north = 1.0, east = 3.0))
    }

    @Test
    fun `encloses coordinates`() {
        assertNull(GeoBounds.of(emptyList()))

        val bounds = assertNotNull(GeoBounds.of(listOf(lisbon, museum, farAway)))
        assertEquals(38.7118, bounds.south)
        assertEquals(38.80, bounds.north)
        assertEquals(-9.30, bounds.west)
        assertEquals(-9.13, bounds.east)
        assertTrue(bounds.contains(museum))
        assertFalse(bounds.contains(Coordinate(40.0, -9.2)))
        assertEquals(Coordinate(38.7118, -9.30), bounds.southWest)
        assertEquals(Coordinate(38.80, -9.13), bounds.northEast)

        val single = assertNotNull(GeoBounds.of(listOf(lisbon)))
        assertEquals(lisbon, single.center)
        assertEquals(0.0, single.widthMeters)
    }

    @Test
    fun `box around a search circle`() {
        val bounds = GeoBounds.around(lisbon, 2000.0)
        assertTrue(abs(bounds.heightMeters - 4000) < 0.001)
        assertTrue(abs(bounds.widthMeters - 4000) < 0.001)
        assertTrue(abs(bounds.center.lat - lisbon.lat) < 1e-9)
        assertTrue(abs(bounds.center.lng - lisbon.lng) < 1e-9)
        assertTrue(bounds.contains(lisbon))
    }

    @Test
    fun `inset shrinks every edge`() {
        assertEquals(GeoBounds(1.0, 2.0, 9.0, 18.0), GeoBounds(0.0, 0.0, 10.0, 20.0).insetBy(0.1))
    }
}

class MapCameraModelTest {
    @Test
    fun `starts idle`() {
        val camera = MapCameraModel()
        assertNull(camera.command)
        assertEquals(0, camera.commandId)
        assertFalse(camera.hasPannedAway)
    }

    @Test
    fun `setting a location centres on the user and frames the radius`() {
        val camera = MapCameraModel()
        camera.setUser(lisbon, 2000.0)

        assertEquals(MapCameraCommand.Frame(lisbon, 2000.0), camera.command)
        assertEquals(1, camera.commandId)
        assertEquals(lisbon, camera.user)
    }

    @Test
    fun `gestures mark the map as panned away and never issue commands`() {
        val camera = MapCameraModel()
        camera.userDidMoveMap() // no location yet: nothing to return to
        assertFalse(camera.hasPannedAway)

        camera.setUser(lisbon, 2000.0)
        camera.userDidMoveMap()

        assertTrue(camera.hasPannedAway)
        // The camera is never locked: panning does not trigger a programmatic move.
        assertEquals(1, camera.commandId)
    }

    @Test
    fun `recenter returns to the user keeping the zoom`() {
        val camera = MapCameraModel()
        camera.recenter()
        assertNull(camera.command)

        camera.setUser(lisbon, 2000.0)
        camera.userDidMoveMap()
        camera.recenter()

        assertEquals(MapCameraCommand.MoveTo(lisbon), camera.command)
        assertEquals(2, camera.commandId)
        assertFalse(camera.hasPannedAway)
    }

    @Test
    fun `results fit the venues and the user`() {
        val camera = MapCameraModel()
        camera.setUser(lisbon, 2000.0)
        camera.userDidMoveMap()

        camera.showResults(listOf(museum, farAway))

        assertEquals(MapCameraCommand.Fit(GeoBounds.of(listOf(museum, farAway, lisbon))!!), camera.command)
        assertFalse(camera.hasPannedAway)
    }

    @Test
    fun `empty results and new requests fall back to the radius`() {
        val camera = MapCameraModel()
        camera.setUser(lisbon, 2000.0)

        camera.showResults(emptyList())
        assertEquals(MapCameraCommand.Frame(lisbon, 2000.0), camera.command)

        camera.showResults(listOf(museum))
        camera.clearResults()
        assertEquals(MapCameraCommand.Frame(lisbon, 2000.0), camera.command)
        assertEquals(4, camera.commandId)
    }

    @Test
    fun `results without a location are ignored`() {
        val camera = MapCameraModel()
        camera.showResults(listOf(museum))
        camera.clearResults()
        camera.reveal(museum)
        assertNull(camera.command)
        assertEquals(0, camera.commandId)
    }

    @Test
    fun `radius changes reframe only while there are no results`() {
        val camera = MapCameraModel()
        camera.setUser(lisbon, 2000.0)

        camera.setRadius(5000.0)
        assertEquals(MapCameraCommand.Frame(lisbon, 5000.0), camera.command)

        camera.showResults(listOf(museum))
        val id = camera.commandId
        camera.setRadius(8000.0) // the search re-runs; showResults will follow
        // No re-framing: only a "zoom out if the radar outgrew the viewport" request.
        assertEquals(MapCameraCommand.EnsureRadar(lisbon, 8000.0), camera.command)
        assertEquals(id + 1, camera.commandId)
        assertEquals(8000.0, camera.radiusMeters)

        camera.setRadius(3000.0) // shrinking never needs a zoom-out
        assertEquals(id + 1, camera.commandId)
    }

    @Test
    fun `selecting a venue asks for a reveal without touching panned away`() {
        val camera = MapCameraModel()
        camera.setUser(lisbon, 2000.0)
        camera.userDidMoveMap()

        camera.reveal(farAway)

        assertEquals(MapCameraCommand.Reveal(farAway, GeoBounds.of(listOf(lisbon, farAway))!!), camera.command)
        assertEquals(2, camera.commandId)
        assertTrue(camera.hasPannedAway)
    }

    @Test
    fun `returning to the gate resets the camera`() {
        val camera = MapCameraModel()
        camera.setUser(lisbon, 2000.0)
        camera.userDidMoveMap()

        camera.setUser(null, 2000.0)

        assertNull(camera.command)
        assertFalse(camera.hasPannedAway)
        assertNull(camera.user)
    }

    @Test
    fun `padding follows the sheet up to the selected height`() {
        val camera = MapCameraModel()
        camera.topInset = 180.0

        assertEquals(MapPadding(top = 180.0, bottom = 150.0), camera.padding(150.0))
        assertEquals(MapPadding(top = 180.0, bottom = 320.0), camera.padding(320.0))
        assertEquals(MapPadding(top = 180.0, bottom = 440.0), camera.padding(440.0))
        // A full-height sheet leaves no map: stop following it.
        assertEquals(MapPadding(top = 180.0, bottom = 440.0), camera.padding(640.0))
        assertEquals(MapPadding(top = 180.0, bottom = 0.0), camera.padding(-5.0))
    }

    @Test
    fun `a growing radar asks to be kept in view without touching panned away`() {
        val camera = MapCameraModel()
        camera.setUser(lisbon, 2000.0)
        camera.userDidMoveMap()

        camera.setRadius(40_000.0, reframe = false)

        assertEquals(MapCameraCommand.EnsureRadar(lisbon, 40_000.0), camera.command)
        assertTrue(camera.hasPannedAway)
    }

    @Test
    fun `radar outgrows rule`() {
        val visible = GeoBounds.around(lisbon, 3000.0)
        assertFalse(MapCameraModel.radarOutgrows(lisbon, 2000.0, visible))
        assertTrue(MapCameraModel.radarOutgrows(lisbon, 5000.0, visible))
        assertTrue(MapCameraModel.radarOutgrows(lisbon, 100.0, null))
    }

    @Test
    fun `results after a radius change include the whole radar`() {
        val camera = MapCameraModel()
        camera.setUser(lisbon, 20_000.0)

        camera.showResults(listOf(museum), includingRadar = true)

        val bounds = assertIs<MapCameraCommand.Fit>(camera.command).bounds
        val radar = GeoBounds.around(lisbon, 20_000.0)
        assertTrue(bounds.contains(radar.southWest) && bounds.contains(radar.northEast))
    }

    @Test
    fun `plan fits the whole loop and back to results reframes the venues`() {
        val camera = MapCameraModel()
        camera.setUser(lisbon, 2000.0)
        camera.showResults(listOf(museum))

        camera.showPlan(listOf(lisbon, museum, farAway, lisbon))
        assertEquals(MapCameraCommand.Fit(GeoBounds.of(listOf(lisbon, museum, farAway))!!), camera.command)

        camera.showResultsAgain()
        assertEquals(MapCameraCommand.Fit(GeoBounds.of(listOf(museum, lisbon))!!), camera.command)
    }

    @Test
    fun `reveal rule`() {
        val visible = GeoBounds(0.0, 0.0, 10.0, 10.0)
        assertFalse(MapCameraModel.needsReveal(Coordinate(5.0, 5.0), visible))
        assertTrue(MapCameraModel.needsReveal(Coordinate(12.0, 5.0), visible))
        // Hugging the edge counts as hidden (it would sit under a pill or the sheet's lip).
        assertTrue(MapCameraModel.needsReveal(Coordinate(9.9, 5.0), visible))
        // Unknown region: always move, never leave a selection hidden.
        assertTrue(MapCameraModel.needsReveal(Coordinate(5.0, 5.0), null))
    }
}

class RadarGeometryTest {
    @Test
    fun `scales with zoom`() {
        val near = RadarGeometry(5.0)
        val far = RadarGeometry(20.0)
        assertEquals(800.0, near.diameter(2000.0))
        assertEquals(200.0, far.diameter(2000.0))
        assertEquals(2000.0, near.meters(400.0))
        assertEquals(400.0, near.points(2000.0))
    }

    @Test
    fun `derived from what the map reports`() {
        assertEquals(12.5, RadarGeometry.of(2000.0, 160.0).metersPerPoint)
        // Before the first layout the map reports nothing useful: stay finite.
        assertEquals(1.0, RadarGeometry.of(2000.0, 0.0).metersPerPoint)
        assertEquals(1.0, RadarGeometry(Double.NaN).metersPerPoint)
        assertEquals(1.0, RadarGeometry(-3.0).metersPerPoint)
    }

    @Test
    fun `matches the placeholder projection`() {
        val camera = FlatMapCamera(lisbon, 12.5)
        val radar = RadarGeometry.of(2000.0, camera.points(2000.0))
        assertEquals(12.5, radar.metersPerPoint)
        assertEquals(320.0, radar.diameter(2000.0))
    }

    @Test
    fun `label sits on the east edge`() {
        assertEquals(MapPoint(345.0, 352.0), RadarGeometry(10.0).edgeAnchor(MapPoint(195.0, 352.0), 1500.0))
    }

    @Test
    fun `skips layers that would be invisible`() {
        val radar = RadarGeometry(1.0)
        assertTrue(radar.drawsSweep(500.0))
        assertFalse(radar.drawsSweep(5000.0)) // edge far off-screen
        assertFalse(radar.drawsSweep(4.0)) // a speck
        assertTrue(radar.showsLabel(500.0))
        assertFalse(radar.showsLabel(20.0))
    }
}

class FlatMapCameraTest {
    private val size = MapSize(390.0, 844.0)
    private val padding = MapPadding(top = 180.0, bottom = 320.0)

    private fun close(a: MapPoint, b: MapPoint, tolerance: Double = 0.01) =
        abs(a.x - b.x) < tolerance && abs(a.y - b.y) < tolerance

    @Test
    fun `centre sits in the middle of the unobscured area`() {
        val camera = FlatMapCamera(lisbon, 10.0)
        // Between y=180 (controls) and y=524 (sheet top): 352.
        assertEquals(MapPoint(195.0, 352.0), FlatMapCamera.focus(size, padding))
        assertTrue(close(camera.point(lisbon, size, padding), MapPoint(195.0, 352.0)))
        assertEquals(MapPoint(195.0, 422.0), FlatMapCamera.focus(size, MapPadding()))
    }

    @Test
    fun `north is up and east is right`() {
        val camera = FlatMapCamera(lisbon, 10.0)
        val north = camera.point(Coordinate(lisbon.lat + 0.01, lisbon.lng), size, padding)
        val east = camera.point(Coordinate(lisbon.lat, lisbon.lng + 0.01), size, padding)

        assertEquals(195.0, north.x)
        assertTrue(abs(north.y - (352 - 111.32)) < 0.01) // 1113.2 m at 10 m/pt
        assertEquals(352.0, east.y)
        assertTrue(east.x > 195)
        assertEquals(200.0, camera.points(2000.0))
    }

    @Test
    fun `point and coordinate round trip`() {
        val camera = FlatMapCamera(lisbon, 7.5)
        val point = camera.point(museum, size, padding)
        val back = camera.coordinate(point, size, padding)
        assertTrue(abs(back.lat - museum.lat) < 1e-9)
        assertTrue(abs(back.lng - museum.lng) < 1e-9)
    }

    @Test
    fun `dragging moves the content with the finger`() {
        val camera = FlatMapCamera(lisbon, 10.0)
        val before = camera.point(museum, size, padding)

        val panned = camera.panned(60.0, -40.0)
        val after = panned.point(museum, size, padding)

        assertTrue(close(after, MapPoint(before.x + 60, before.y - 40), tolerance = 0.05))
        assertEquals(10.0, panned.metersPerPoint)
        // Dragging right reveals what is to the west.
        assertTrue(panned.center.lng < lisbon.lng)
        // The map is never locked: repeated pans keep accumulating beyond the first screen.
        val far = (0 until 50).fold(camera) { current, _ -> current.panned(-300.0, 0.0) }
        assertTrue(far.center.lng > lisbon.lng + 1)
    }

    @Test
    fun `pinch zoom is clamped`() {
        val camera = FlatMapCamera(lisbon, 10.0)
        assertEquals(5.0, camera.zoomed(2.0).metersPerPoint)
        assertEquals(20.0, camera.zoomed(0.5).metersPerPoint)
        assertEquals(lisbon, camera.zoomed(2.0).center)
        assertEquals(FlatMapCamera.MIN_METERS_PER_POINT, camera.zoomed(1e9).metersPerPoint)
        assertEquals(FlatMapCamera.MAX_METERS_PER_POINT, camera.zoomed(1e-9).metersPerPoint)
        assertEquals(camera, camera.zoomed(0.0))
        assertEquals(camera, camera.zoomed(Double.NaN))
        assertEquals(FlatMapCamera.MAX_METERS_PER_POINT, FlatMapCamera(lisbon, Double.POSITIVE_INFINITY).metersPerPoint)
    }

    @Test
    fun `frame shows the whole radius inside the padding`() {
        val camera = FlatMapCamera(farAway, 1.0).applying(MapCameraCommand.Frame(lisbon, 2000.0), size, padding)

        assertTrue(abs(camera.center.lat - lisbon.lat) < 1e-9)
        val visible = camera.visibleBounds(size, padding)
        val circle = GeoBounds.around(lisbon, 2000.0)
        assertTrue(visible.contains(circle.southWest))
        assertTrue(visible.contains(circle.northEast))
        // …and it is not zoomed out further than needed (the limiting dimension is nearly full).
        val diameter = camera.points(4000.0)
        assertTrue(diameter > 250 && diameter <= 344 - 48 + 0.001, "diameter $diameter")
    }

    @Test
    fun `fit keeps every pin clear of the controls and the sheet`() {
        val bounds = GeoBounds.of(listOf(lisbon, museum, farAway))!!
        val camera = FlatMapCamera(lisbon, 1.0).applying(MapCameraCommand.Fit(bounds), size, padding)

        for (coordinate in listOf(lisbon, museum, farAway)) {
            val point = camera.point(coordinate, size, padding)
            assertTrue(point.x >= 36 - 0.01 && point.x <= 390 - 36 + 0.01, "x of $coordinate")
            assertTrue(point.y >= 180 + 36 - 0.01 && point.y <= 844 - 320 - 36 + 0.01, "y of $coordinate")
        }
    }

    @Test
    fun `fit never zooms in absurdly on a single point`() {
        val camera = FlatMapCamera.fitting(GeoBounds.of(listOf(lisbon))!!, size, padding)
        assertEquals(lisbon, camera.center)
        assertTrue(camera.points(FlatMapCamera.MIN_FIT_SPAN_METERS) <= 390 - 72 + 0.001)
        assertTrue(camera.metersPerPoint > FlatMapCamera.MIN_METERS_PER_POINT)
    }

    @Test
    fun `move to keeps the zoom`() {
        val camera = FlatMapCamera(farAway, 42.0).applying(MapCameraCommand.MoveTo(lisbon), size, padding)
        assertEquals(FlatMapCamera(lisbon, 42.0), camera)
    }

    @Test
    fun `reveal only moves when the venue is off screen`() {
        val camera = FlatMapCamera(lisbon, 5.0)
        val bounds = GeoBounds.of(listOf(lisbon, museum))!!

        // The museum is ~380 m away: on screen at 5 m/pt → camera untouched.
        assertEquals(camera, camera.applying(MapCameraCommand.Reveal(museum, bounds), size, padding))

        // After panning far away it is off-screen → fit user + venue.
        val away = camera.moved(farAway)
        val revealed = away.applying(MapCameraCommand.Reveal(museum, bounds), size, padding)
        assertNotEquals(away, revealed)
        assertTrue(revealed.visibleBounds(size, padding).contains(museum))
        assertTrue(revealed.visibleBounds(size, padding).contains(lisbon))
    }

    @Test
    fun `ensure radar zooms out only when the radar outgrows the viewport`() {
        val camera = FlatMapCamera(lisbon, 10.0) // ~3.4 km of visible height
        assertEquals(camera, camera.applying(MapCameraCommand.EnsureRadar(lisbon, 1000.0), size, padding))

        val grown = camera.applying(MapCameraCommand.EnsureRadar(lisbon, 160_000.0), size, padding)
        assertTrue(grown.metersPerPoint > camera.metersPerPoint)
        val radar = GeoBounds.around(lisbon, 160_000.0)
        val visible = grown.visibleBounds(size, padding)
        // Even the largest radius (160 km) fits on a phone.
        assertTrue(visible.contains(radar.southWest) && visible.contains(radar.northEast))
    }

    @Test
    fun `a taller sheet can hide a pin that was visible`() {
        // Selecting grows the sheet 320 → 440; a pin low on the screen needs revealing then.
        val camera = FlatMapCamera(lisbon, 5.0)
        val low = camera.coordinate(MapPoint(195.0, 500.0), size, padding)

        assertFalse(MapCameraModel.needsReveal(low, camera.visibleBounds(size, padding)))
        val taller = MapPadding(top = 180.0, bottom = 440.0)
        assertTrue(MapCameraModel.needsReveal(low, camera.visibleBounds(size, taller)))
    }

    @Test
    fun `visible bounds match the padded viewport`() {
        val visible = FlatMapCamera(lisbon, 10.0).visibleBounds(size, padding)
        assertTrue(abs(visible.widthMeters - 3900) < 1)
        assertTrue(abs(visible.heightMeters - 3440) < 1)
        assertTrue(abs(visible.center.lat - lisbon.lat) < 1e-9)
    }
}

// In landscape the sidebar covers the leading edge. Without accounting for it the user pin and
// the radar sit behind the panel.
class LandscapePaddingTest {
    @Test
    fun `focus moves into the uncovered part`() {
        val size = MapSize(874.0, 402.0)

        val portrait = FlatMapCamera.focus(size, MapPadding(top = 80.0, bottom = 150.0))
        val landscape = FlatMapCamera.focus(size, MapPadding(top = 0.0, bottom = 0.0, leading = 400.0))

        assertEquals(437.0, portrait.x)
        assertEquals(637.0, landscape.x) // halfway between the sidebar's edge and the right edge
    }

    @Test
    fun `no sidebar leaves the focus where it was`() {
        val focus = FlatMapCamera.focus(MapSize(402.0, 874.0), MapPadding(top = 80.0, bottom = 150.0))

        assertEquals(201.0, focus.x)
        // Midway between the top controls and the sheet: (80 + 724) / 2.
        assertEquals(402.0, focus.y)
    }
}

// Sidebar or sheet: the question is the width actually given, not the orientation. The app
// applies the same 700-point rule; these cases document it, as the Swift suite does.
class LayoutChoiceTest {
    private fun prefersSidebar(width: Double, @Suppress("UNUSED_PARAMETER") height: Double) = width >= 700

    @Test
    fun `a phone held upright gets the sheet`() {
        assertFalse(prefersSidebar(402.0, 874.0))
    }

    @Test
    fun `a phone held sideways gets the sidebar`() {
        assertTrue(prefersSidebar(874.0, 402.0))
    }

    @Test
    fun `a tablet gets the sidebar even upright`() {
        assertTrue(prefersSidebar(834.0, 1194.0)) // tablet portrait
        assertTrue(prefersSidebar(1194.0, 834.0)) // tablet landscape
    }

    // Landscape, but a slice narrower than a phone: the sheet is right and the orientation lies.
    @Test
    fun `a split screen slice gets the sheet`() {
        assertFalse(prefersSidebar(375.0, 1194.0))
        assertFalse(prefersSidebar(507.0, 1194.0))
    }
}
