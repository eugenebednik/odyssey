package com.eugenebednik.odyssey.core

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Distances on the ground, between two coordinates. */
object Ground {
    private const val EARTH_RADIUS = 6_371_008.8

    private fun rad(degrees: Double) = degrees * PI / 180

    fun meters(a: Coordinate, b: Coordinate): Double {
        val dLat = rad(b.lat - a.lat)
        val dLng = rad(b.lng - a.lng)
        val h = sin(dLat / 2).pow(2) + cos(rad(a.lat)) * cos(rad(b.lat)) * sin(dLng / 2).pow(2)
        return 2 * EARTH_RADIUS * asin(min(1.0, sqrt(h)))
    }
}

/**
 * The radar IS the search area: centred on the place, its edge is how far to look. Both maps
 * report how many points that distance spans on screen, so what is drawn scales with the zoom.
 */
class RadarGeometry(metersPerPoint: Double) {
    val metersPerPoint: Double = if (metersPerPoint.isFinite() && metersPerPoint > 0) metersPerPoint else 1.0

    fun points(meters: Double): Double = meters / metersPerPoint
    fun meters(points: Double): Double = points * metersPerPoint

    /** On-screen diameter of the radar for a search radius. */
    fun diameter(radiusMeters: Double): Double = points(radiusMeters) * 2

    fun drawsSweep(radiusMeters: Double): Boolean {
        val points = points(radiusMeters)
        return points >= 8 && points <= MAX_DRAWN_RADIUS_POINTS
    }

    override fun equals(other: Any?): Boolean = other is RadarGeometry && metersPerPoint == other.metersPerPoint
    override fun hashCode(): Int = metersPerPoint.hashCode()
    override fun toString(): String = "RadarGeometry(metersPerPoint=$metersPerPoint)"

    companion object {
        /**
         * Beyond this the sweep / rings are skipped: zoomed that far in, the edge is off-screen
         * and the layers would only cost fill-rate.
         */
        const val MAX_DRAWN_RADIUS_POINTS = 1_400.0

        /** From what the map reports: the radius in metres and its on-screen length. */
        fun of(radiusMeters: Double, radiusPoints: Double) =
            RadarGeometry(if (radiusPoints > 0) radiusMeters / radiusPoints else 1.0)

        /**
         * Whether the radar turns. Only while something is being looked for and somebody can see
         * it: otherwise no animation frame may be asked for at all.
         */
        fun turns(searching: Boolean, onScreen: Boolean, reducedMotion: Boolean): Boolean =
            searching && onScreen && !reducedMotion
    }
}
