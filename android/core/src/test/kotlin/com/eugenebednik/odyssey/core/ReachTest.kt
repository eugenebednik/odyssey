package com.eugenebednik.odyssey.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Twin of web/tests/unit/reach.test.ts.
class ReachTest {
    private fun walk(minutes: Int) = Reach(TravelMode.Walk, minutes)
    private fun drive(minutes: Int) = Reach(TravelMode.Drive, minutes)

    @Test
    fun `eight answers, each with its straight-line radius`() {
        assertEquals(
            listOf(
                walk(15) to 900.0, walk(30) to 1850.0, walk(45) to 2800.0, walk(60) to 3700.0,
                drive(10) to 6400.0, drive(20) to 12_800.0, drive(40) to 25_600.0, drive(60) to 38_500.0,
            ),
            Reach.all.map { it to it.meters },
        )
        assertEquals(walk(30), Reach.Default)
        assertEquals(Radius(1.85, DistanceUnit.Km), Reach.Default.radius)
    }

    @Test
    fun `the next one out changes to the car after an hour on foot, and ends after an hour by car`() {
        assertEquals(listOf(walk(30), walk(45), walk(60), drive(20)), listOf(walk(15), walk(30), walk(45), walk(60)).map { it.next })
        assertEquals(listOf(drive(20), drive(40), drive(60), null), listOf(drive(10), drive(20), drive(40), drive(60)).map { it.next })
    }

    @Test
    fun `takes only the eight out of storage`() {
        assertTrue(drive(20).isKnown)
        assertFalse(walk(20).isKnown)
    }

    @Test
    fun `an old radius becomes the nearest answer, and a driver stays a driver`() {
        assertEquals(
            listOf(walk(30), walk(15), drive(20), drive(60)),
            listOf(2000.0, 500.0, 10_000.0, 160_000.0).map { Reach.nearest(it) },
        )
        assertEquals(drive(10), Reach.nearest(2000.0, TravelMode.Drive))
    }

    @Test
    fun `minutes to a place, until the routed ones are known`() {
        assertEquals(listOf(11, 1, 8), listOf(walk(30).estimatedMinutes(616.0), walk(30).estimatedMinutes(10.0), drive(20).estimatedMinutes(5000.0)))
    }

    @Test
    fun `nothing inside thirty minutes says thirty one`() {
        for (reach in Reach.all) {
            assertTrue(reach.estimatedMinutes(reach.meters) <= reach.minutes, reach.text)
            assertTrue(reach.estimatedMinutes(reach.meters * 1.2) > reach.minutes, reach.text)
        }
    }
}
