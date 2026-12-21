package com.eugenebednik.odyssey.core

/**
 * The radar IS the search area: centred on the user, its edge is the search radius. Both maps
 * report how many points the radius currently spans, so the sweep, rings and edge label scale
 * with zoom and animate live while the radius slider moves.
 */
class RadarGeometry(metersPerPoint: Double) {
    val metersPerPoint: Double = if (metersPerPoint.isFinite() && metersPerPoint > 0) metersPerPoint else 1.0

    fun points(meters: Double): Double = meters / metersPerPoint
    fun meters(points: Double): Double = points * metersPerPoint

    /** On-screen diameter of the radar for a search radius. */
    fun diameter(radiusMeters: Double): Double = points(radiusMeters) * 2

    /** The mono radius label sits on the ring's east edge. */
    fun edgeAnchor(center: MapPoint, radiusMeters: Double): MapPoint = MapPoint(center.x + points(radiusMeters), center.y)

    fun drawsSweep(radiusMeters: Double): Boolean {
        val points = points(radiusMeters)
        return points >= 8 && points <= MAX_DRAWN_RADIUS_POINTS
    }

    fun showsLabel(radiusMeters: Double): Boolean = points(radiusMeters) >= MIN_LABELLED_RADIUS_POINTS

    override fun equals(other: Any?): Boolean = other is RadarGeometry && metersPerPoint == other.metersPerPoint
    override fun hashCode(): Int = metersPerPoint.hashCode()
    override fun toString(): String = "RadarGeometry(metersPerPoint=$metersPerPoint)"

    companion object {
        /**
         * Beyond this the sweep / rings are skipped: zoomed that far in, the edge is off-screen
         * and the layers would only cost fill-rate.
         */
        const val MAX_DRAWN_RADIUS_POINTS = 1_400.0

        /** Below this the radar is a speck; the edge label is hidden rather than overlapping the pin. */
        const val MIN_LABELLED_RADIUS_POINTS = 28.0

        /** From what the map reports: the radius in metres and its on-screen length. */
        fun of(radiusMeters: Double, radiusPoints: Double) =
            RadarGeometry(if (radiusPoints > 0) radiusMeters / radiusPoints else 1.0)
    }
}
