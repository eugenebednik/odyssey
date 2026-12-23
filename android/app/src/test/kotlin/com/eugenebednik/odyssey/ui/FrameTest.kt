package com.eugenebednik.odyssey.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.LocationResult
import com.eugenebednik.odyssey.theme.TextBreaks
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How the parts stand: upright, on its side, on a tablet, and with large words. */
@RunWith(RobolectricTestRunner::class)
class FrameTest {
    @get:Rule
    val compose = createComposeRule()

    private fun at(width: Int, height: Int, fontScale: Float = 1f) = FrameLayout.of(width.dp, height.dp, TextBreaks.of(fontScale))

    @Test
    fun theSizeOfTheWindowDecides() {
        assertFalse(at(390, 844).wide)
        assertFalse(at(699, 900).wide)
        assertTrue(at(844, 390).run { wide && sideways && columnWidth == 432.dp && middleWidth == 640.dp })
        assertTrue(at(1000, 800).run { wide && !sideways && columnWidth == 384.dp && pinNames })
        assertEquals(410.dp, at(1280, 800).columnWidth)
        // Half of it would be nothing: a small phone on its side, and words twice as large.
        assertTrue(at(640, 360).fullPanel)
        assertTrue(at(390, 844, 2f).fullPanel)
        assertFalse(at(390, 844, 1.6f).fullPanel)
    }

    @Test
    fun largeTextChangesTheOrderStepByStep() {
        // Android rounds its scales: 130 % comes as 1.29999995.
        assertTrue(TextBreaks.of(1.2999999f).stacked)
        assertFalse(TextBreaks.of(1.15f).stacked)
        assertEquals(TextBreaks(stacked = true, large = true, huge = false), TextBreaks.of(1.6f))
        assertTrue(TextBreaks.of(2f).huge)
    }

    @Test
    fun theHandleTakesThePanelToItsFullHeightAndBack() = with(Screens(compose)) {
        show()
        search("museums")
        fun top() = compose.onNode(hasContentDescription("Panel")).fetchSemanticsNode().boundsInRoot.top
        val half = top()
        compose.onNode(hasContentDescription("Panel")).performClick()
        settle()
        assertTrue(top() < half / 2)
        compose.onNode(hasContentDescription("Panel")).performClick()
        settle()
        assertEquals(half, top())
    }

    @Test
    @Config(qualifiers = "w844dp-h390dp-land-xhdpi")
    fun onItsSideTheBarStaysOnScreen() = with(Screens(compose)) {
        show()
        planDay()
        button("Directions to stop 1").assertIsDisplayed()
        press("Menu")
        val _ = button("Close").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-port-xhdpi", fontScale = 2f)
    fun withWordsTwiceAsLargeNothingIsOutOfReach() = with(Screens(compose)) {
        show()
        shows("1 of 3: Say it")
        press("Just explore")
        shows("2 of 3: Pick places")
        press("Add: Maritime Museum")
        press("Add: City Museum of Art")
        press("Plan my day · 2 places")
        shows("3 of 3: Your day")
        press("Clear my day")
        shows("Your day is cleared.")
    }

    @Test
    fun aPlaceIsNamedSoThatItCanBeToldFromAnother() {
        assertEquals("Springfield, Illinois" to "United States", nameOf(LocationResult("Springfield", "Springfield", "Illinois, United States", 39.8, -89.7)))
    }
}
