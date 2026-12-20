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
// well-defined moments, expressed here as commands so the rules are unit-tested.

private const val METERS_PER_DEGREE_LATITUDE = 111_320.0

private fun metersPerDegreeLongitude(latitude: Double): Double =
    // Clamped so the projection stays finite near the poles.
    METERS_PER_DEGREE_LATITUDE * max(0.01, cos(latitude * PI / 180))

/** A size on screen, in density-independent points. */
data class MapSize(val width: Double, val height: Double)

/** A point on screen, in density-independent points. */
data class MapPoint(val x: Double, val y: Double)

/** A latitude / longitude box. Does not handle the antimeridian: search radii top out at 160 km. */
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

/**
 * Screen space covered by chrome: the top controls and the bottom sheet. Pins are framed inside
 * what is left.
 */
data class MapPadding(
    val top: Double = 0.0,
    val bottom: Double = 0.0,
    /** Covered along the leading edge: the landscape sidebar. Zero in portrait. */
    val leading: Double = 0.0,
)

sealed interface MapCameraCommand {
    /** Centre on the user and frame the search radius. */
    data class Frame(val center: Coordinate, val radiusMeters: Double) : MapCameraCommand

    /** Fit these bounds inside the padded viewport (results + user). */
    data class Fit(val bounds: GeoBounds) : MapCameraCommand

    /** Pan to a coordinate, keeping the zoom (re-centre). */
    data class MoveTo(val coordinate: Coordinate) : MapCameraCommand

    /** Zoom out to the radar only if it has outgrown the visible area (live radius slider). */
    data class EnsureRadar(val center: Coordinate, val radiusMeters: Double) : MapCameraCommand

    /**
     * Bring a coordinate into view: only acted on if it is currently off-screen, in which case
     * the map fits [bounds] (user + venue, so the route is visible end to end).
     */
    data class Reveal(val coordinate: Coordinate, val bounds: GeoBounds) : MapCameraCommand
}

class MapCameraModel {
    /**
     * True once the user has dragged / zoomed the map away from a programmatic framing: drives
     * the re-centre button.
     */
    var hasPannedAway: Boolean by mutableStateOf(false)
        private set

    /** Latest programmatic camera move. Views act on it when [commandId] changes. */
    var command: MapCameraCommand? by mutableStateOf(null)
        private set
    var commandId: Int by mutableIntStateOf(0)
        private set

    /** Height of the top controls incl. the status bar: measured and set by the view. */
    var topInset: Double by mutableDoubleStateOf(0.0)

    var user: Coordinate? = null
        private set
    var radiusMeters: Double = Radius.Default.meters
        private set
    private var results: List<Coordinate> = emptyList()

    // region Reported by the map view

    /** A gesture (not a programmatic animation) moved the camera. */
    fun userDidMoveMap() {
        if (user == null) return
        hasPannedAway = true
    }

    // endregion

    // region Driven by the planner

    /** A location was set (device fix or manual): centre on it. Null returns to the gate. */
    fun setUser(user: Coordinate?, radiusMeters: Double) {
        this.user = user
        this.radiusMeters = radiusMeters
        results = emptyList()
        if (user == null) {
            command = null
            hasPannedAway = false
            return
        }
        issue(MapCameraCommand.Frame(user, radiusMeters))
    }

    /**
     * The radius changed. Without results the circle is re-framed; with results the search
     * re-runs and [showResults] follows.
     */
    fun setRadius(meters: Double, reframe: Boolean = true) {
        val grew = meters > radiusMeters
        radiusMeters = meters
        val user = user ?: return
        if (!reframe || results.isNotEmpty()) {
            // Live slider previews and unit switches leave the camera alone, unless the radar
            // has outgrown the viewport, which only the view can tell.
            if (grew) {
                command = MapCameraCommand.EnsureRadar(user, meters)
                commandId += 1
            }
            return
        }
        issue(MapCameraCommand.Frame(user, meters))
    }

    /** After a search: fit results + user. No results → back to the radius framing. */
    fun showResults(venues: List<Coordinate>, includingRadar: Boolean = false) {
        val user = user ?: return
        results = venues
        var bounds = GeoBounds.of(venues + user)
        if (bounds == null || venues.isEmpty()) {
            issue(MapCameraCommand.Frame(user, radiusMeters))
            return
        }
        if (includingRadar) {
            // After a radius change the whole (new) search area should be on screen too.
            val radar = GeoBounds.around(user, radiusMeters)
            bounds = bounds.including(radar.southWest).including(radar.northEast)
        }
        issue(MapCameraCommand.Fit(bounds))
    }

    /** A day plan: fit the whole loop (route geometry, stops and the user). */
    fun showPlan(route: List<Coordinate>) {
        val user = user ?: return
        val bounds = GeoBounds.of(route + user) ?: return
        issue(MapCameraCommand.Fit(bounds))
    }

    /** "Back to results": frame the venues again. */
    fun showResultsAgain() = showResults(results)

    /** "New request": back to the radius framing around the user. */
    fun clearResults() {
        results = emptyList()
        val user = user ?: return
        issue(MapCameraCommand.Frame(user, radiusMeters))
    }

    /**
     * A venue was selected: bring it into view if needed. Never resets [hasPannedAway]: the view
     * decides whether any movement happens at all.
     */
    fun reveal(venue: Coordinate) {
        val user = user ?: return
        val bounds = GeoBounds.of(listOf(user, venue)) ?: return
        command = MapCameraCommand.Reveal(venue, bounds)
        commandId += 1
    }

    /** The re-centre button: back to the user's position, keeping the zoom. */
    fun recenter() {
        val user = user ?: return
        issue(MapCameraCommand.MoveTo(user))
    }

    private fun issue(new: MapCameraCommand) {
        command = new
        commandId += 1
        hasPannedAway = false
    }

    // endregion

    /**
     * Padding for a given sheet height: the map frames content between the top controls and
     * the sheet, but stops following the sheet past its "selected" height.
     */
    fun padding(sheetHeight: Double): MapPadding =
        MapPadding(top = max(0.0, topInset), bottom = min(max(0.0, sheetHeight), MAX_BOTTOM_PADDING))

    companion object {
        /** Pins this close to the edge of the visible region count as off-screen. */
        const val REVEAL_EDGE_FRACTION = 0.06

        /** The full-height sheet (640) would leave no map to frame; padding stops growing here. */
        const val MAX_BOTTOM_PADDING = 440.0

        /** Whether the radar no longer fits inside the visible region. Unknown region → true. */
        fun radarOutgrows(center: Coordinate, radiusMeters: Double, visible: GeoBounds?): Boolean {
            visible ?: return true
            val box = GeoBounds.around(center, radiusMeters)
            return !(visible.contains(box.southWest) && visible.contains(box.northEast))
        }

        /**
         * Whether a reveal should move the camera, given the region visible inside the padding.
         * Unknown region → move, so a selection is never left hidden.
         */
        fun needsReveal(coordinate: Coordinate, visible: GeoBounds?): Boolean {
            visible ?: return true
            return !visible.insetBy(REVEAL_EDGE_FRACTION).contains(coordinate)
        }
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

    fun moved(coordinate: Coordinate) = FlatMapCamera(coordinate, metersPerPoint)

    /** Region visible between the top controls and the sheet. */
    fun visibleBounds(size: MapSize, padding: MapPadding): GeoBounds {
        val top = min(padding.top, size.height)
        val bottom = max(top, size.height - padding.bottom)
        val northWest = coordinate(MapPoint(padding.leading, top), size, padding)
        val southEast = coordinate(MapPoint(size.width, bottom), size, padding)
        return GeoBounds(southEast.lat, northWest.lng, northWest.lat, southEast.lng)
    }

    /** Applies a programmatic command. A reveal only moves when the target is off-screen. */
    fun applying(command: MapCameraCommand, size: MapSize, padding: MapPadding): FlatMapCamera = when (command) {
        is MapCameraCommand.Frame -> fitting(GeoBounds.around(command.center, command.radiusMeters), size, padding, margin = 24.0)
        is MapCameraCommand.Fit -> fitting(command.bounds, size, padding)
        is MapCameraCommand.MoveTo -> moved(command.coordinate)
        is MapCameraCommand.EnsureRadar ->
            if (!MapCameraModel.radarOutgrows(command.center, command.radiusMeters, visibleBounds(size, padding))) this
            else fitting(GeoBounds.around(command.center, command.radiusMeters), size, padding, margin = 24.0)
        is MapCameraCommand.Reveal ->
            if (!MapCameraModel.needsReveal(command.coordinate, visibleBounds(size, padding))) this
            else fitting(command.bounds, size, padding)
    }

    override fun equals(other: Any?): Boolean =
        other is FlatMapCamera && center == other.center && metersPerPoint == other.metersPerPoint

    override fun hashCode(): Int = 31 * center.hashCode() + metersPerPoint.hashCode()

    override fun toString(): String = "FlatMapCamera(center=$center, metersPerPoint=$metersPerPoint)"

    companion object {
        const val MIN_METERS_PER_POINT = 0.25

        /** Far enough out for a 160 km radar on a phone. */
        const val MAX_METERS_PER_POINT = 4_000.0

        /** Fitting never zooms in tighter than this, however close the pins are. */
        const val MIN_FIT_SPAN_METERS = 300.0

        internal fun clamp(metersPerPoint: Double): Double {
            if (!metersPerPoint.isFinite()) return MAX_METERS_PER_POINT
            return min(MAX_METERS_PER_POINT, max(MIN_METERS_PER_POINT, metersPerPoint))
        }

        /**
         * The point `center` maps to: the middle of the unobscured part of the viewport.
         * Horizontal matters in landscape, where the sidebar covers the leading edge.
         */
        fun focus(size: MapSize, padding: MapPadding): MapPoint {
            val top = min(padding.top, size.height)
            val bottom = max(top, size.height - padding.bottom)
            val leading = min(padding.leading, size.width)
            return MapPoint((leading + size.width) / 2, (top + bottom) / 2)
        }

        /** Camera that shows all of [bounds] inside the padded viewport with [margin] points to spare. */
        fun fitting(bounds: GeoBounds, size: MapSize, padding: MapPadding, margin: Double = 36.0): FlatMapCamera {
            val width = max(40.0, size.width - padding.leading - margin * 2)
            val height = max(40.0, size.height - padding.top - padding.bottom - margin * 2)
            val spanX = max(MIN_FIT_SPAN_METERS, bounds.widthMeters)
            val spanY = max(MIN_FIT_SPAN_METERS, bounds.heightMeters)
            return FlatMapCamera(bounds.center, max(spanX / width, spanY / height))
        }
    }
}
