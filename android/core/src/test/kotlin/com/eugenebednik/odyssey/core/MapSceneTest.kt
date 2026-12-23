package com.eugenebednik.odyssey.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/** What the map shows on each screen: twin of OdysseyKit's MapScene and of the website's map. */
class MapSceneTest {
    private fun Phone.scene(compact: Boolean = false) = assertNotNull(MapScene.of(planner, compact))
    private val MapScene.names get() = pins.map { it.label to it.name }

    /** All of the search area, corner to corner. */
    private fun area(planner: PlannerModel) = GeoBounds.around(SOHO.coordinate, planner.reach.meters).let { listOf(it.southWest, it.northEast) }

    @Test
    fun `there is no map before a place is known, and none while it is being asked for`() = runTest {
        val t = Phone(this)
        assertNull(MapScene.of(t.planner, compact = false))
        t.planner.say("museums")
        assertEquals(Screen.Where, t.planner.screen)
        assertNull(MapScene.of(t.planner, compact = false))
    }

    @Test
    fun `looking for something shows how far, with the radar turning, and no pins of the list before`() = runTest {
        val t = Phone(this)
        t.planner.setPlace(SOHO)
        t.settle()
        assertEquals(emptyList(), t.scene().pins)
        assertEquals(SceneRing(SOHO.coordinate, 1850.0), t.scene().ring)
        assertFalse(t.scene().searching)
        t.planner.say("museums")
        assertTrue(t.scene().searching)
        assertEquals(area(t.planner), t.scene().fit)
        t.settle()
        assertFalse(t.scene().searching)
    }

    @Test
    fun `a list has the numbers of its rows, and what is closed never decides what is in view`() = runTest {
        val t = Phone(this)
        t.api.lists["museums"] = listOf(ART, DESIGN.copy(hours = makeHours(emptyList())), PARK)
        t.withList()
        val scene = t.scene()
        assertEquals(listOf("1" to ART.name, "2" to PARK.name, "3" to DESIGN.name), scene.names)
        assertEquals(listOf(PinRank.Other, PinRank.Other, PinRank.Closed), scene.pins.map { it.rank })
        assertEquals("Open until 6${S}PM", scene.pins[0].status)
        assertEquals(listOf(SOHO.coordinate, ART.location, PARK.location), scene.fit)
        // A typed place is where it starts, not where the person is.
        assertEquals(listOf(SceneMark("Start", SOHO.coordinate)), scene.marks)
        assertNull(scene.path)
    }

    @Test
    fun `an open row is framed with the start, with a line that is not the way`() = runTest {
        val t = Phone(this).withList()
        val before = t.scene()
        t.pick(DESIGN)
        t.planner.openRow(ART.id)
        val scene = t.scene()
        assertEquals(before.step, scene.step)
        assertEquals(ART.id, scene.focus)
        assertEquals(listOf(SOHO.coordinate, ART.location), scene.fit)
        assertEquals(listOf(SOHO.coordinate, ART.location) to true, scene.path to scene.sketch)
        assertEquals(mapOf(ART.id to PinRank.Open, DESIGN.id to PinRank.Picked, MARITIME.id to PinRank.Other), scene.pins.associate { it.id to it.rank })
    }

    @Test
    fun `what was picked earlier stays, with a tick instead of a number of another list`() = runTest {
        val t = Phone(this).withList()
        t.pick(ART)
        t.planner.goTo(Screen.Say)
        // "Say it" keeps the map clear, but for what is picked already.
        assertEquals(listOf("✓" to ART.name), t.scene().names)
        t.planner.search("lunch")
        t.settle()
        assertEquals(setOf("1" to MARKET.name, "2" to KITCHEN.name, "✓" to ART.name), t.scene().names.toSet())
        t.planner.search("nothing")
        t.settle()
        assertEquals(listOf("✓" to ART.name), t.scene().names)
    }

    @Test
    fun `every search is a new step, and so is another place or another reach`() = runTest {
        val t = Phone(this).withList()
        val steps = mutableListOf(t.scene().step)
        t.planner.search("lunch")
        steps += t.scene().step
        t.settle()
        steps += t.scene().step
        t.planner.setReach(Reach(TravelMode.Walk, 45))
        t.settle()
        steps += t.scene().step
        assertEquals(steps.size, steps.toSet().size)
        // Time going by is none, though a place may close meanwhile.
        t.pass(6 * 60)
        assertEquals(steps.last(), t.scene().step)
    }

    @Test
    fun `where the person is once they have walked away from where the day starts`() = runTest {
        val t = Phone(this, PermissionState.Granted)
        t.planner.say("museums")
        t.settle()
        assertEquals(listOf(SceneMark("You", HERE)), t.scene().marks)
        val near = HERE.copy(lat = HERE.lat + 0.0002) // 22 m
        t.location.moveTo(near)
        assertEquals(1, t.scene().marks.size)
        val away = HERE.copy(lat = HERE.lat + 0.001) // 111 m
        t.location.moveTo(away)
        assertEquals(listOf(SceneMark("Start", HERE), SceneMark("You", away)), t.scene().marks)
    }

    @Test
    fun `the day has its stops in order and its way, and only a day that is ready has a firm line`() = runTest {
        val t = Phone(this).withDay()
        val scene = t.scene()
        assertEquals(t.planner.stopRows.map { it.number.toString() to it.stop.name }, scene.names)
        assertEquals("Stop 1", scene.pins[0].status)
        assertTrue(scene.pins.all { it.rank == PinRank.Picked })
        assertEquals(t.planner.path, scene.path)
        assertFalse(scene.sketch)
        assertNull(scene.ring)
        assertEquals(listOf(SOHO.coordinate) + t.planner.stopRows.map { it.stop.location }, scene.fit)

        t.planner.goFirst(MARKET.id)
        assertTrue(t.scene().sketch)
        assertNotEquals(scene.step, t.scene().step)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        assertFalse(t.scene().sketch)
    }

    @Test
    fun `where there is little room, a stop being changed is shown with its neighbours only`() = runTest {
        val t = Phone(this).withDay()
        val at = t.planner.stopRows.map { it.stop.location }
        t.planner.openStop(t.planner.stopRows[0].stop.id)
        assertEquals(listOf(SOHO.coordinate, at[0], at[1]), t.scene(compact = true).fit)
        assertEquals(listOf(SOHO.coordinate) + at, t.scene(compact = false).fit)
        assertEquals(t.planner.stopRows[0].stop.id, t.scene().focus)
        assertEquals(PinRank.Open, t.scene().pins[0].rank)
    }

    @Test
    fun `a day somebody sent is its stops and straight lines, and where it starts is not in it`() {
        val stops = listOf(TripStop("A", null, 40.7, -74.0, "10:00", "11:00"), TripStop("B", null, 40.71, -74.01, "11:20", "12:00"))
        val link = PlanLink("ID", "SoHo", "https://x/p/ID", null, "2027-01-22T17:00:00Z", TripPlan(DATE, TravelMode.Walk, stops = stops))
        val scene = assertNotNull(MapScene.of(link, nextIndex = 1))
        assertEquals(listOf("1" to "A", "2" to "B"), scene.names)
        assertEquals(listOf(PinRank.Picked, PinRank.Open), scene.pins.map { it.rank })
        assertEquals(stops.map { it.coordinate }, scene.path)
        assertEquals(true to emptyList(), scene.sketch to scene.marks)
        assertNull(MapScene.of(link.copy(plan = link.plan.copy(stops = emptyList())), null))
    }
}
