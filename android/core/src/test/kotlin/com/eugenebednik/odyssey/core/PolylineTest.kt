package com.eugenebednik.odyssey.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

// Twin of web/tests/unit/polyline.test.ts.
class PolylineTest {
    @Test
    fun `decodes Google's reference example`() {
        assertEquals(
            listOf(Coordinate(38.5, -120.2), Coordinate(40.7, -120.95), Coordinate(43.252, -126.453)),
            Polyline.decode("_p~iF~ps|U_ulLnnqC_mqNvxq`@"),
        )
    }

    @Test
    fun `handles a single point, other precisions and tiny deltas`() {
        assertEquals(listOf(Coordinate(38.5, -120.2)), Polyline.decode("_p~iF~ps|U"))
        assertEquals(listOf(Coordinate(3.85, -12.02)), Polyline.decode("_p~iF~ps|U", precision = 6))
        assertEquals(listOf(Coordinate(0.0, 0.0)), Polyline.decode("??"))
        assertEquals(listOf(Coordinate(0.0, 0.00001)), Polyline.decode("?A"))
        assertEquals(listOf(Coordinate(0.0, -0.00001)), Polyline.decode("?@"))
    }

    @Test
    fun `damaged input never crashes and never yields impossible places`() {
        assertEquals(emptyList(), Polyline.decode(""))
        // Half a pair at the end is dropped.
        assertEquals(listOf(Coordinate(38.5, -120.2)), Polyline.decode("_p~iF~ps|U_ulL"))
        assertEquals(emptyList(), Polyline.decode("_p~iF\u0001"))
        // And what comes out is never a place that cannot be.
        for (junk in listOf("\u0001\u0002", "~".repeat(26), "_p~iF", "日本語")) {
            assertTrue(Polyline.decode(junk).all { abs(it.lat) <= 90 && abs(it.lng) <= 180 }, junk)
        }
    }
}
