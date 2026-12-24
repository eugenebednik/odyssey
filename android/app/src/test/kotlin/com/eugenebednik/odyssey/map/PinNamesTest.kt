package com.eugenebednik.odyssey.map

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.eugenebednik.odyssey.core.Coordinate
import com.eugenebednik.odyssey.core.MapPadding
import com.eugenebednik.odyssey.core.MapPoint
import com.eugenebednik.odyssey.core.MapScene
import com.eugenebednik.odyssey.core.MapSize
import com.eugenebednik.odyssey.core.PinRank
import com.eugenebednik.odyssey.core.PlacedPin
import com.eugenebednik.odyssey.core.ScenePin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The names on the pins of a tablet's map. */
@RunWith(RobolectricTestRunner::class)
class PinNamesTest {
    @get:Rule
    val compose = createComposeRule()

    private fun scene(id: String) = MapScene(
        step = "day", pins = listOf(ScenePin(id, Coordinate(40.7141, -73.9871), "1", "Maritime Museum", "Stop 1", PinRank.Open, picked = true, closed = false)),
    )

    @Test
    fun aNameAtTheEdgeStandsToOneSideInTheDayAndInTheTrip() {
        var id by mutableStateOf("mock-maritime-museum")
        var placed = emptyMap<String, PlacedPin>()
        compose.setContent { placed = placePins(scene(id), MapSize(1280.0, 800.0), MapPadding(leading = 438.0), names = true) { MapPoint(1212.0, 750.0) } }
        compose.waitForIdle()
        val inTheDay = assertNotNull(placed.getValue(id).nameShift)
        assertTrue(inTheDay < 0)
        // The same place, as a stop of the group trip.
        id = "stop-0"
        compose.waitForIdle()
        assertEquals(inTheDay, placed.getValue(id).nameShift)
    }
}
