package com.eugenebednik.odyssey.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Twin of web/tests/unit/radar.test.ts; how many metres a dp is, the map itself reports here.
class RadarTest {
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
        val camera = FlatMapCamera(LISBON.coordinate, 12.5)
        val radar = RadarGeometry.of(2000.0, camera.points(2000.0))
        assertEquals(12.5, radar.metersPerPoint)
        assertEquals(320.0, radar.diameter(2000.0))
    }

    @Test
    fun `skips layers that would be invisible`() {
        val radar = RadarGeometry(1.0)
        assertTrue(radar.drawsSweep(500.0))
        assertFalse(radar.drawsSweep(5000.0)) // edge far off-screen
        assertFalse(radar.drawsSweep(4.0)) // a speck
    }

    @Test
    fun `turns only while something is looked for and somebody can see it`() {
        assertTrue(RadarGeometry.turns(searching = true, onScreen = true, reducedMotion = false))
        assertFalse(RadarGeometry.turns(searching = false, onScreen = true, reducedMotion = false))
        assertFalse(RadarGeometry.turns(searching = true, onScreen = false, reducedMotion = false))
        assertFalse(RadarGeometry.turns(searching = true, onScreen = true, reducedMotion = true))
    }

    @Test
    fun `distances on the ground`() {
        val at = LISBON.coordinate
        val degree = 111_195.0
        assertEquals(0.0, Ground.meters(at, at))
        assertEquals(1000.0, Ground.meters(at, at.copy(lat = at.lat + 1000 / degree)), 1.0)
        // Both ways, and over the date line.
        assertEquals(Ground.meters(at, SOHO.coordinate), Ground.meters(SOHO.coordinate, at))
        assertEquals(degree * 0.002, Ground.meters(Coordinate(0.0, 179.999), Coordinate(0.0, -179.999)), 1.0)
    }
}
