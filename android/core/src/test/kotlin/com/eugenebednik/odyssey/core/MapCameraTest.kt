package com.eugenebednik.odyssey.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val lisbon = Coordinate(38.7118, -9.13)
private val museum = Coordinate(38.7139, -9.1334)
private val farAway = Coordinate(38.80, -9.30)

// Twin of MapCameraTests.swift, and of web/tests/unit/mapCamera.test.ts for the free part of the map.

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

class MapPaddingTest {
    private val map = MapRect(0.0, 0.0, 1200.0, 800.0)

    @Test
    fun `beside a column, however wide the text makes it`() {
        assertEquals(MapPadding(28.0, 28.0, 468.0, 28.0), MapPadding.beside(listOf(MapRect(0.0, 0.0, 440.0, 800.0)), map))
        assertEquals(570.0, MapPadding.beside(listOf(MapRect(0.0, 0.0, 560.0, 800.0)), map, 10.0).leading)
    }

    @Test
    fun `between the bar at the top and the sheet at the bottom`() {
        val phone = MapRect(0.0, 0.0, 390.0, 844.0)
        val bar = MapRect(12.0, 12.0, 378.0, 60.0)
        val sheet = MapRect(0.0, 460.0, 390.0, 844.0)
        assertEquals(MapPadding(top = 80.0, bottom = 404.0, leading = 20.0, trailing = 20.0), MapPadding.beside(listOf(bar, sheet), phone, 20.0))
        // The order they are given in makes no difference.
        assertEquals(MapPadding.beside(listOf(bar, sheet), phone, 20.0), MapPadding.beside(listOf(sheet, bar), phone, 20.0))
    }

    @Test
    fun `on a map that does not begin at the corner of the screen`() {
        val inset = MapRect(100.0, 50.0, 1100.0, 750.0)
        assertEquals(MapPadding(leading = 300.0), MapPadding.beside(listOf(MapRect(0.0, 0.0, 400.0, 900.0)), inset, 0.0))
    }

    @Test
    fun `is the whole map when nothing covers it, and when everything does`() {
        assertEquals(MapPadding(), MapPadding.beside(emptyList(), map, 0.0))
        assertEquals(MapPadding(), MapPadding.beside(listOf(MapRect(0.0, -50.0, 1200.0, 0.0)), map, 0.0))
        assertEquals(MapPadding(), MapPadding.beside(listOf(MapRect(-10.0, -10.0, 1300.0, 900.0)), map))
    }

    @Test
    fun `and as a rectangle, for the names on the pins`() {
        assertEquals(MapRect(480.0, 80.0, 1160.0, 760.0), MapPadding(top = 80.0, bottom = 40.0, leading = 480.0, trailing = 40.0).freeRect(MapSize(1200.0, 800.0)))
    }

    @Test
    fun `fitting leaves room for the pins which stand above their place`() {
        val phone = MapPadding(top = 80.0, bottom = 404.0, leading = 20.0, trailing = 20.0).forFitting(MapSize(390.0, 844.0))
        assertEquals(MapPadding(top = 140.0, bottom = 432.8, leading = 48.0, trailing = 48.0), phone)
        val wide = MapPadding().forFitting(MapSize(1200.0, 1000.0))
        assertEquals(MapPadding(top = 72.0, bottom = 48.0, leading = 70.0, trailing = 70.0), wide)
    }

    /** With very large text the sheet leaves next to nothing, and a day in one town was shown on half the world. */
    @Test
    fun `fits as if there were a little room when there is next to none`() {
        val size = MapSize(390.0, 844.0)
        val town = GeoBounds.of(listOf(lisbon, museum))!!
        val whole = FlatMapCamera.fitting(town, size, MapPadding().forFitting(size)).metersPerPoint
        for (free in listOf(150.0, 96.0, 40.0, 0.0)) {
            val padding = MapPadding(top = 130.0, bottom = 844.0 - 130 - free)
            val room = padding.forFitting(size)
            assertEquals(96.0, size.height - room.top - room.bottom, 0.001, "$free")
            assertTrue(FlatMapCamera.fitting(town, size, room).metersPerPoint < whole * 10, "$free")
            assertEquals(free >= 96, padding.hasRoom(size))
        }
        // Above as well as below.
        val top = MapPadding(top = 820.0).forFitting(size)
        assertEquals(96.0 to 0.0, size.height - top.top - top.bottom to top.bottom)
    }
}

class MapCameraModelTest {
    private val list = MapScene(step = "list", fit = listOf(lisbon, farAway))

    private fun camera(scene: MapScene = list) = MapCameraModel().also { it.show(scene) }

    @Test
    fun `asks for nothing while there is no map`() {
        val camera = MapCameraModel()
        camera.show(null)
        camera.showAll()
        camera.freeAreaChanged()
        camera.userDidMoveMap()
        assertEquals(0, camera.moveId)
        assertNull(camera.target)
        assertFalse(camera.hasPannedAway)
    }

    @Test
    fun `once there is room again everything is shown, whatever happened to the map meanwhile`() {
        val camera = camera()
        camera.freeAreaChanged(hasRoom = false)
        camera.userDidMoveMap()
        camera.freeAreaChanged()
        assertEquals(3 to false, camera.moveId to camera.hasPannedAway)
        // Between two sizes that both have room, the map stays where the person moved it.
        camera.userDidMoveMap()
        camera.freeAreaChanged()
        assertEquals(3 to true, camera.moveId to camera.hasPannedAway)
    }

    @Test
    fun `a new step is fitted even after a pan`() {
        val camera = camera()
        assertEquals(1, camera.moveId)
        assertEquals(GeoBounds.of(listOf(lisbon, farAway)), camera.target)
        camera.userDidMoveMap()
        camera.show(list.copy(step = "day", fit = listOf(museum, farAway)))
        assertEquals(2, camera.moveId)
        assertEquals(GeoBounds.of(listOf(museum, farAway)), camera.target)
        assertFalse(camera.hasPannedAway)
    }

    @Test
    fun `nothing else moves it`() {
        val camera = camera()
        // A place closed meanwhile, a picked pin, the radar began to turn, the person walked on.
        camera.show(list.copy(fit = listOf(lisbon, museum), searching = true, marks = listOf(SceneMark("You", museum))))
        assertEquals(1, camera.moveId)
        assertEquals(GeoBounds.of(listOf(lisbon, farAway)), camera.target)
    }

    @Test
    fun `opening a row is a reason to move, closing it only on a map nobody has moved`() {
        val open = list.copy(focus = "a", fit = listOf(lisbon, museum))
        val camera = camera()
        camera.userDidMoveMap()
        camera.show(open)
        assertEquals(2, camera.moveId)
        assertFalse(camera.hasPannedAway)
        camera.show(list)
        assertEquals(3, camera.moveId)
        assertEquals(GeoBounds.of(listOf(lisbon, farAway)), camera.target)

        camera.show(open)
        camera.userDidMoveMap()
        camera.show(list)
        assertEquals(4, camera.moveId)
        assertTrue(camera.hasPannedAway)
    }

    @Test
    fun `people who come or leave are framed, people who walk are not`() {
        val ben = ScenePerson("ben", "Ben", farAway)
        val camera = camera(MapScene(step = "trip", fit = listOf(lisbon)))
        camera.show(MapScene(step = "trip", fit = listOf(lisbon, farAway), people = listOf(ben)))
        assertEquals(2, camera.moveId)
        camera.show(MapScene(step = "trip", fit = listOf(lisbon, museum), people = listOf(ben.copy(at = museum))))
        assertEquals(2, camera.moveId)
        camera.userDidMoveMap()
        camera.show(MapScene(step = "trip", fit = listOf(lisbon)))
        assertEquals(2, camera.moveId)
    }

    @Test
    fun `'Show all' takes back a pan, and a sheet that is pulled leaves a moved map alone`() {
        val camera = camera()
        camera.freeAreaChanged()
        assertEquals(2, camera.moveId)
        camera.userDidMoveMap()
        camera.freeAreaChanged()
        assertEquals(2, camera.moveId)
        assertTrue(camera.hasPannedAway)
        camera.showAll()
        assertEquals(3, camera.moveId)
        assertFalse(camera.hasPannedAway)
    }

    @Test
    fun `never looks at one place from ten metres up`() {
        val target = assertNotNull(camera(MapScene(step = "one", fit = listOf(lisbon))).target)
        assertEquals(FlatMapCamera.MIN_FIT_SPAN_METERS, target.heightMeters, 0.01)
        assertEquals(lisbon.lat, target.center.lat, 1e-9)
    }

    @Test
    fun `without a place there is no map and the next one starts afresh`() {
        val camera = camera()
        camera.userDidMoveMap()
        camera.show(null)
        assertNull(camera.target)
        assertFalse(camera.hasPannedAway)
        camera.show(list)
        assertEquals(2, camera.moveId)
    }
}

class FlatMapCameraTest {
    private val size = MapSize(390.0, 844.0)
    private val padding = MapPadding(top = 180.0, bottom = 320.0)

    private fun close(a: MapPoint, b: MapPoint, tolerance: Double = 0.01) =
        abs(a.x - b.x) < tolerance && abs(a.y - b.y) < tolerance

    @Test
    fun `centre sits in the middle of the uncovered area`() {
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
    fun `fits everything inside the free part and no wider than needed`() {
        val camera = FlatMapCamera.fitting(GeoBounds.of(listOf(lisbon, museum, farAway))!!, size, padding)
        val points = listOf(lisbon, museum, farAway).map { camera.point(it, size, padding) }
        for (point in points) {
            assertTrue(point.x >= -0.01 && point.x <= 390.01, "x $point")
            assertTrue(point.y >= 179.99 && point.y <= 524.01, "y $point")
        }
        val width = points.maxOf { it.x } - points.minOf { it.x }
        val height = points.maxOf { it.y } - points.minOf { it.y }
        assertTrue(abs(width - 390) < 0.01 || abs(height - 344) < 0.01, "$width x $height")
    }

    @Test
    fun `fit never zooms in absurdly on a single point`() {
        val camera = FlatMapCamera.fitting(GeoBounds.of(listOf(lisbon))!!, size, padding)
        assertEquals(lisbon, camera.center)
        assertTrue(camera.points(FlatMapCamera.MIN_FIT_SPAN_METERS) <= 344.001)
        assertTrue(camera.metersPerPoint > FlatMapCamera.MIN_METERS_PER_POINT)
    }
}
