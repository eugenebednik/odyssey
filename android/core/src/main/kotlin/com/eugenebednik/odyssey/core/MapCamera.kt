package com.eugenebednik.odyssey.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

// Camera behaviour shared by both map implementations (Google Maps and the keyless placeholder).
// The map is always freely pannable / zoomable; the camera is only moved programmatically at
// well-defined moments, kept here so the rules are unit-tested.

private const val METERS_PER_DEGREE_LATITUDE = 111_320.0

private fun metersPerDegreeLongitude(latitude: Double): Double =
    // Clamped so the projection stays finite near the poles.
    METERS_PER_DEGREE_LATITUDE * max(0.01, cos(latitude * PI / 180))

/** A size on screen, in density-independent points. */
data class MapSize(val width: Double, val height: Double)

/** A point on screen, in density-independent points. */
data class MapPoint(val x: Double, val y: Double)

/** A latitude / longitude box. Does not handle the antimeridian: a day lies within an hour's drive. */
class GeoBounds(south: Double, west: Double, north: Double, east: Double) {
    val south: Double = min(south, north)
    val north: Double = max(south, north)
    val west: Double = min(west, east)
    val east: Double = max(west, east)

    val center: Coordinate get() = Coordinate((south + north) / 2, (west + east) / 2)
    val southWest: Coordinate get() = Coordinate(south, west)
    val northEast: Coordinate get() = Coordinate(north, east)
    val heightMeters: Double get() = (north - south) * METERS_PER_DEGREE_LATITUDE
    val widthMeters: Double get() = (east - west) * metersPerDegreeLongitude(center.lat)

    fun including(coordinate: Coordinate) = GeoBounds(
        south = min(south, coordinate.lat), west = min(west, coordinate.lng),
        north = max(north, coordinate.lat), east = max(east, coordinate.lng),
    )

    fun contains(coordinate: Coordinate): Boolean =
        coordinate.lat in south..north && coordinate.lng in west..east

    /** Shrunk towards the centre by a fraction of each dimension (0.1 = 10 % off every edge). */
    fun insetBy(fraction: Double): GeoBounds {
        val dLat = (north - south) * fraction
        val dLng = (east - west) * fraction
        return GeoBounds(south + dLat, west + dLng, north - dLat, east - dLng)
    }

    override fun equals(other: Any?): Boolean = other is GeoBounds &&
        south == other.south && west == other.west && north == other.north && east == other.east

    override fun hashCode(): Int = listOf(south, west, north, east).hashCode()

    override fun toString(): String = "GeoBounds(south=$south, west=$west, north=$north, east=$east)"

    companion object {
        /** Smallest box containing every coordinate; null when there are none. */
        fun of(coordinates: List<Coordinate>): GeoBounds? {
            val first = coordinates.firstOrNull() ?: return null
            var bounds = GeoBounds(first.lat, first.lng, first.lat, first.lng)
            for (coordinate in coordinates.drop(1)) bounds = bounds.including(coordinate)
            return bounds
        }

        /** The box around a search circle. */
        fun around(center: Coordinate, radiusMeters: Double): GeoBounds {
            val dLat = radiusMeters / METERS_PER_DEGREE_LATITUDE
            val dLng = radiusMeters / metersPerDegreeLongitude(center.lat)
            return GeoBounds(center.lat - dLat, center.lng - dLng, center.lat + dLat, center.lng + dLng)
        }
    }
}

/** A rectangle on screen, in density-independent points. */
data class MapRect(val left: Double, val top: Double, val right: Double, val bottom: Double) {
    val area: Double get() = max(0.0, right - left) * max(0.0, bottom - top)

    fun touches(other: MapRect): Boolean = left < other.right && right > other.left && top < other.bottom && bottom > other.top
}

/** Screen area covered by what lies over the map, from each edge. Pins are framed inside what is left. */
data class MapPadding(val top: Double = 0.0, val bottom: Double = 0.0, val leading: Double = 0.0, val trailing: Double = 0.0) {
    /** The free area as a rectangle of the map, for the names on the pins. */
    fun freeRect(size: MapSize) = MapRect(leading, top, size.width - trailing, size.height - bottom)

    /**
     * The padding to fit points with: more than the free area itself, so that the pins, which stand
     * 42 dp above their place, are in it whole. Where that leaves next to nothing, as with very large
     * text, it fits as if there were a little: some of the points lie behind the sheet then, but a day in
     * one town does not show a whole continent.
     */
    fun forFitting(size: MapSize): MapPadding {
        val width = size.width - leading - trailing
        val height = size.height - top - bottom
        val side = min(70.0, max(28.0, width * 0.08))
        val above = top + max(20.0, min(72.0, 42 + height * 0.05))
        val below = bottom + min(48.0, max(20.0, height * 0.08))
        fun missing(above: Double, below: Double) = max(0.0, LEAST_ROOM - (size.height - above - below))
        val lower = max(0.0, below - missing(above, below))
        return MapPadding(top = max(0.0, above - missing(above, lower)), bottom = lower, leading = leading + side, trailing = trailing + side)
    }

    fun hasRoom(size: MapSize): Boolean = size.height - top - bottom >= LEAST_ROOM

    companion object {
        /** With less of its height than this there is no map to speak of. */
        private const val LEAST_ROOM = 96.0

        /**
         * What is left of the map beside the things that lie over it (the sheet or the column, the
         * step bar), from their real rectangles: they are as high and as wide as their content and
         * the text size make them. Every one of them stands at an edge, so each is cut off on the
         * side that leaves the most.
         */
        fun beside(covers: List<MapRect>, map: MapRect, margin: Double = 28.0): MapPadding {
            var free = map
            for (cover in covers.sortedByDescending { it.area }) {
                if (!cover.touches(free)) continue
                free = listOf(
                    free.copy(left = cover.right), free.copy(right = cover.left), free.copy(top = cover.bottom), free.copy(bottom = cover.top),
                ).maxBy { it.area }
            }
            // All of it is covered: then the middle of the map is as good as any other place.
            if (free.area == 0.0) return MapPadding()
            return MapPadding(
                top = free.top - map.top + margin, bottom = map.bottom - free.bottom + margin,
                leading = free.left - map.left + margin, trailing = map.right - free.right + margin,
            )
        }
    }
}

/**
 * When the camera moves by itself: for a new step of the person's own, and when a row, a stop or a
 * person is opened. Never because of anything else, and closing something leaves a map alone that
 * the person has moved.
 */
class MapCameraModel {
    /** The person has moved the map away from what the app framed: "Show all" appears. */
    var hasPannedAway: Boolean by mutableStateOf(false)
        private set

    /** What to fit inside the free part of the map. The map acts on it when [moveId] changes. */
    var target: GeoBounds? by mutableStateOf(null)
        private set
    var moveId: Int by mutableIntStateOf(0)
        private set

    private var scene: MapScene? = null
    private var hadRoom = true

    /** Call whenever the scene changes; null = there is no map now. */
    fun show(next: MapScene?) {
        val before = scene
        scene = next
        when {
            next == null -> {
                target = null
                hasPannedAway = false
            }
            next.step != before?.step || (next.focus != null && next.focus != before.focus) -> showAll()
            // Somebody came onto the map or left it, or a row was closed.
            !hasPannedAway && (next.focus != before.focus || next.people.map { it.id } != before.people.map { it.id }) -> showAll()
        }
    }

    /**
     * The free part of the map has another size: the sheet was pulled, the phone was turned. Once there is
     * room after there was none, everything is shown whatever happened to the map meanwhile.
     */
    fun freeAreaChanged(hasRoom: Boolean = true) {
        val isBack = hasRoom && !hadRoom
        hadRoom = hasRoom
        if (isBack || !hasPannedAway) showAll()
    }

    /** A gesture (not the app's own animation) moved the camera. */
    fun userDidMoveMap() {
        if (scene != null) hasPannedAway = true
    }

    /** "Show all" */
    fun showAll() {
        val all = GeoBounds.of(scene?.fit ?: return) ?: return
        // Two places next door to each other are not looked at from ten metres up.
        val least = GeoBounds.around(all.center, FlatMapCamera.MIN_FIT_SPAN_METERS / 2)
        target = all.including(least.southWest).including(least.northEast)
        moveId += 1
        hasPannedAway = false
    }
}

/**
 * A tiny equirectangular camera for the keyless placeholder map: a centre, a scale, and the
 * same pan / zoom / fit behaviour Google Maps provides, so both maps feel the same.
 */
class FlatMapCamera(val center: Coordinate, metersPerPoint: Double) {
    val metersPerPoint: Double = clamp(metersPerPoint)

    /** On-screen length of a distance in metres (radius circle, ranging rings). */
    fun points(meters: Double): Double = meters / metersPerPoint

    fun point(coordinate: Coordinate, size: MapSize, padding: MapPadding): MapPoint {
        val focus = focus(size, padding)
        val east = (coordinate.lng - center.lng) * metersPerDegreeLongitude(center.lat)
        val north = (coordinate.lat - center.lat) * METERS_PER_DEGREE_LATITUDE
        return MapPoint(focus.x + east / metersPerPoint, focus.y - north / metersPerPoint)
    }

    fun coordinate(point: MapPoint, size: MapSize, padding: MapPadding): Coordinate {
        val focus = focus(size, padding)
        val east = (point.x - focus.x) * metersPerPoint
        val north = (focus.y - point.y) * metersPerPoint
        return Coordinate(
            lat = min(85.0, max(-85.0, center.lat + north / METERS_PER_DEGREE_LATITUDE)),
            lng = center.lng + east / metersPerDegreeLongitude(center.lat),
        )
    }

    /** Dragging the map by (dx, dy) points moves the content with the finger. */
    fun panned(dx: Double, dy: Double): FlatMapCamera = FlatMapCamera(
        Coordinate(
            lat = min(85.0, max(-85.0, center.lat + dy * metersPerPoint / METERS_PER_DEGREE_LATITUDE)),
            lng = center.lng - dx * metersPerPoint / metersPerDegreeLongitude(center.lat),
        ),
        metersPerPoint,
    )

    /** Pinch: [scale] > 1 zooms in. */
    fun zoomed(scale: Double): FlatMapCamera {
        if (!scale.isFinite() || scale <= 0) return this
        return FlatMapCamera(center, metersPerPoint / scale)
    }

    override fun equals(other: Any?): Boolean =
        other is FlatMapCamera && center == other.center && metersPerPoint == other.metersPerPoint

    override fun hashCode(): Int = 31 * center.hashCode() + metersPerPoint.hashCode()

    override fun toString(): String = "FlatMapCamera(center=$center, metersPerPoint=$metersPerPoint)"

    companion object {
        const val MIN_METERS_PER_POINT = 0.25

        /** Far enough out for a group spread over a continent. */
        const val MAX_METERS_PER_POINT = 4_000.0

        /** Fitting never zooms in tighter than this, however close the pins are. */
        const val MIN_FIT_SPAN_METERS = 300.0

        internal fun clamp(metersPerPoint: Double): Double {
            if (!metersPerPoint.isFinite()) return MAX_METERS_PER_POINT
            return min(MAX_METERS_PER_POINT, max(MIN_METERS_PER_POINT, metersPerPoint))
        }

        /**
         * The point `center` maps to: the middle of the unobscured part of the viewport.
         */
        fun focus(size: MapSize, padding: MapPadding): MapPoint {
            val top = min(padding.top, size.height)
            val bottom = max(top, size.height - padding.bottom)
            val leading = min(padding.leading, size.width)
            val trailing = max(leading, size.width - padding.trailing)
            return MapPoint((leading + trailing) / 2, (top + bottom) / 2)
        }

        /** Camera that shows all of [bounds] inside the free area. */
        fun fitting(bounds: GeoBounds, size: MapSize, padding: MapPadding): FlatMapCamera {
            val width = max(40.0, size.width - padding.leading - padding.trailing)
            val height = max(40.0, size.height - padding.top - padding.bottom)
            val spanX = max(MIN_FIT_SPAN_METERS, bounds.widthMeters)
            val spanY = max(MIN_FIT_SPAN_METERS, bounds.heightMeters)
            return FlatMapCamera(bounds.center, max(spanX / width, spanY / height))
        }
    }
}
