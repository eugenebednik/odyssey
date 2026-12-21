package com.eugenebednik.odyssey.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

// The Kotlin twin of the "PlannerModel drives the camera" suite in MapCameraTests.swift. The
// camera's own suites (GeoBounds, MapCameraModel, radar, flat camera, padding) are ported with
// the camera itself.

private val lisbon = Coordinate(38.7118, -9.13)
private val farAway = Coordinate(38.80, -9.30)

/** PlannerModel drives the camera. */
class PlannerCameraTest {
    @Test
    fun `full flow`() = runTest {
        val api = FakeApi()
        val near = Fixtures.venue("a")
        val far = Fixtures.venue("b", name = "Far Museum").copy(location = farAway)
        api.searchResult = Result.success(Fixtures.response(listOf(near, far)))
        val model = testPlanner(api)

        // Location set → centre on the user.
        model.useDeviceLocation()
        assertEquals(MapCameraCommand.Frame(lisbon, 2000.0), model.camera.command)

        // The user explores beyond the screen edge.
        model.camera.userDidMoveMap()
        assertTrue(model.camera.hasPannedAway)

        // Search → fit results + user.
        model.runQuick("museums")
        val fit = assertNotNull(GeoBounds.of(listOf(near.location, farAway, lisbon)))
        assertEquals(MapCameraCommand.Fit(fit), model.camera.command)
        assertFalse(model.camera.hasPannedAway)

        // Selecting → reveal request; deselecting → nothing new.
        model.toggleSelection("b")
        val reveal = assertNotNull(GeoBounds.of(listOf(lisbon, farAway)))
        assertEquals(MapCameraCommand.Reveal(farAway, reveal), model.camera.command)
        val id = model.camera.commandId
        model.toggleSelection("b")
        assertEquals(id, model.camera.commandId)

        // Re-centre button.
        model.camera.userDidMoveMap()
        model.recenterMap()
        assertEquals(MapCameraCommand.MoveTo(lisbon), model.camera.command)
        assertFalse(model.camera.hasPannedAway)

        // New request → back to the radius framing; change location → reset.
        model.newRequest()
        assertEquals(MapCameraCommand.Frame(lisbon, 2000.0), model.camera.command)
    }

    @Test
    fun `map padding tracks the sheet`() = runTest {
        val model = testPlanner()
        model.camera.topInset = 176.0
        assertEquals(MapPadding(top = 176.0, bottom = 0.0), model.mapPadding)

        model.useDeviceLocation()
        assertEquals(MapPadding(top = 176.0, bottom = 210.0), model.mapPadding)

        model.runQuick("museums")
        assertEquals(MapPadding(top = 176.0, bottom = 320.0), model.mapPadding)

        model.toggleSelection("a")
        assertEquals(MapPadding(top = 176.0, bottom = 440.0), model.mapPadding)

        model.toggleSheet()
        assertEquals(640.0, model.sheetHeight)
        assertEquals(MapPadding(top = 176.0, bottom = 440.0), model.mapPadding)
    }

    @Test
    fun `radius change reframes the idle map`() = runTest {
        val model = testPlanner()
        model.useDeviceLocation()

        model.setRadius(Radius(5.0, DistanceUnit.Km))
        assertEquals(MapCameraCommand.Frame(lisbon, 5000.0), model.camera.command)

        // A unit switch resizes the radar to the converted radius but leaves the camera alone.
        val id = model.camera.commandId
        model.setUnit(DistanceUnit.Mi)
        assertEquals(id, model.camera.commandId)
        assertEquals(Radius(3.1, DistanceUnit.Mi).meters, model.camera.radiusMeters)
    }
}
