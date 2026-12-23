package com.eugenebednik.odyssey.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Twin of web/tests/unit/pinLabels.test.ts.
class PinLabelsTest {
    private val free = MapRect(0.0, 0.0, 1000.0, 800.0)

    private fun pin(id: String, x: Double, y: Double, rank: PinRank = PinRank.Other, nameWidth: Double = 100.0) = PinToPlace(id, MapPoint(x, y), rank, nameWidth)

    private fun place(vararg pins: PinToPlace, names: Boolean = true, free: MapRect = this.free, you: MapPoint? = null) =
        PinLabels.place(pins.toList(), free, names, you)

    @Test
    fun `shows names where there is room`() {
        val open = PlacedPin(dot = false, nameShift = 0.0)
        assertEquals(mapOf("a" to open, "b" to open), place(pin("a", 300.0, 300.0), pin("b", 600.0, 300.0)))
    }

    @Test
    fun `and none on a small screen`() {
        assertEquals(mapOf("a" to PlacedPin(dot = false, nameShift = null)), place(pin("a", 300.0, 300.0), names = false))
    }

    @Test
    fun `moves one aside before leaving it out, and never over another pin`() {
        val placed = place(pin("a", 300.0, 300.0), pin("b", 360.0, 300.0))
        // "a" goes left, away from "b"; "b" then has the right to itself.
        assertTrue(placed["a"]!!.nameShift!! < 0)
        assertTrue(placed["b"]!!.nameShift!! > 0)
        assertNull(place(pin("left", 245.0, 300.0), pin("middle", 300.0, 300.0), pin("right", 355.0, 300.0))["middle"]!!.nameShift)
    }

    @Test
    fun `the important one gets its name first`() {
        assertEquals(0.0, place(pin("plain", 300.0, 300.0), pin("open", 330.0, 345.0, PinRank.Open))["open"]!!.nameShift)
    }

    @Test
    fun `stays inside the part of the map that is free`() {
        assertTrue(assertNotNull(place(pin("a", 40.0, 300.0))["a"]!!.nameShift) > 0)
        assertNull(place(pin("a", 40.0, 300.0), free = free.copy(right = 150.0))["a"]!!.nameShift)
    }

    @Test
    fun `a long name takes no more room than it is drawn in`() {
        assertEquals(place(pin("a", 200.0, 300.0, nameWidth = PinLabels.NAME_MAX_WIDTH)), place(pin("a", 200.0, 300.0, nameWidth = 900.0)))
    }

    @Test
    fun `one that would hide a more important one shrinks, and those that are open or picked never do`() {
        fun dots(vararg pins: PinToPlace) = place(*pins, names = false).mapValues { it.value.dot }
        assertEquals(mapOf("a" to false, "b" to true), dots(pin("a", 300.0, 300.0), pin("b", 305.0, 303.0)))
        assertEquals(mapOf("shut" to true, "b" to false), dots(pin("shut", 300.0, 300.0, PinRank.Closed), pin("b", 305.0, 303.0)))
        assertEquals(mapOf("a" to false, "b" to false), dots(pin("a", 300.0, 300.0, PinRank.Picked), pin("b", 305.0, 303.0, PinRank.Picked)))
    }

    @Test
    fun `the person's own mark stays in sight`() {
        assertTrue(place(pin("a", 300.0, 325.0), names = false, you = MapPoint(300.0, 300.0))["a"]!!.dot)
        assertEquals(false, place(pin("a", 300.0, 325.0), names = false)["a"]!!.dot)
    }
}
