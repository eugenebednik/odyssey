package com.eugenebednik.odyssey.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.core.PermissionState
import com.eugenebednik.odyssey.core.Screen
import com.eugenebednik.odyssey.core.Sheet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The three steps: the words of the design, and one thing that glows on each. */
@RunWith(RobolectricTestRunner::class)
class PlannerScreensTest {
    @get:Rule
    val compose = createComposeRule()

    private val nothingFound =
        """{"intent":{"key":"museums","label":"Museums"},"summary":"","venues":[],"meta":{"radiusMeters":1850,"candidatesChecked":0,"providers":{"llm":"heuristic","places":"mock"}}}"""

    // region Say it

    @Test
    fun theFirstScreenAsksOneQuestion() = with(Screens(compose)) {
        show(PermissionState.Prompt)
        shows("What do you feel like doing?", "Or tap one:", "Museums", "Food", "A bike ride", "Just explore", "No account needed. Your searches aren't kept.")
        assertEquals(listOf("Search"), glowing())
        // Nothing is asked of the phone or the places before somebody has asked for something.
        assertFalse(server.asked.any { "venues" in it || "reverse" in it })
        assertFalse(has("Sign in", substring = true))
    }

    @Test
    fun oneTapOnAnIdeaSearches() = with(Screens(compose)) {
        show()
        press("Museums")
        assertEquals(Screen.Pick, planner.screen)
        shows("4 places near SoHo", "Add 2 or more places to plan your day.")
    }

    @Test
    fun wordsAreTypedAndSearched() = with(Screens(compose)) {
        show()
        compose.onNode(hasSetTextAction()).performTextInput("quiet museums")
        press("Search")
        assertTrue("quiet museums" in server.bodies.getValue("POST /v1/venues/search"))
        assertEquals(Screen.Pick, planner.screen)
    }

    // endregion

    // region Where

    @Test
    fun withoutALocationAPlaceIsTheWayOn() = with(Screens(compose)) {
        location.at = null
        show(PermissionState.Denied)
        search("museums")
        shows("Type a place to look around", "City, area or address", "I'd rather share my location")
        shows("Your phone isn't sharing your location. That's fine: a place works just as well. I'll look for \"museums\" there.")
        assertEquals(listOf("Look here"), glowing())
        compose.onNode(hasSetTextAction()).assertIsFocused()

        press("I'd rather share my location")
        press("Open Settings")
        assertEquals("settings", phone.asked.single())
    }

    @Test
    fun severalPlacesOfThatNameAreAsked() = with(Screens(compose)) {
        location.at = null
        show(PermissionState.Denied)
        search("museums")
        compose.onNode(hasSetTextAction()).performTextInput("Springfield")
        press("Look here")
        shows("Which \"Springfield\"?", "There is more than one.", "Springfield, Illinois", "Springfield, Missouri", "Springfield, Massachusetts")
        press("Springfield, Missouri")
        // The search goes on by itself, with the words from before.
        assertEquals(Screen.Pick, planner.screen)
        assertTrue("museums" in server.bodies.getValue("POST /v1/venues/search"))
    }

    // endregion

    // region Pick places

    @Test
    fun aRowOpensWhereItStands() = with(Screens(compose)) {
        show()
        search("museums")
        assertEquals(emptyList(), glowing())
        press("Maritime Museum")
        shows("Ship models and the age-of-discovery galleries. Closes early.", "4.5 from 3,104 reviews · medium prices".let { "★ $it" })
        assertEquals(1, glowing().size)
        button("Directions to Maritime Museum").performClick()
        settle()
        assertTrue(phone.asked.single().startsWith("maps https://www.google.com/maps/"))
        app.back()
        settle()
        assertNull(planner.openVenueId)
        assertEquals(Screen.Pick, planner.screen)
    }

    @Test
    fun theBarCountsUntilThereIsADayToPlan() = with(Screens(compose)) {
        show()
        search("museums")
        press("Add: Maritime Museum")
        shows("1 place added. Add 1 more to plan your day.")
        press("Add: City Museum of Art")
        shows("Plan my day · 2 places")
        assertEquals(listOf("Plan my day · 2 places"), glowing())
        press("Added: City Museum of Art")
        shows("1 place added. Add 1 more to plan your day.")
    }

    @Test
    fun whatWasPickedInAnotherListIsOneLine() = with(Screens(compose)) {
        show()
        search("museums")
        press("Add: Maritime Museum")
        search("lunch")
        shows("Maritime Museum is in your day")
        press("Show")
        shows("Hide")
        assertTrue(planner.earlierRows.single().venue.name == "Maritime Museum")
    }

    @Test
    fun whatFailedSaysWhyAndHasOneWayOn() = with(Screens(compose)) {
        show()
        server.offline = true
        search("museums")
        shows("I couldn't look for that", "You seem to be offline. Your words are still here.")
        assertEquals(listOf("Try again"), glowing())
        server.offline = false
        press("Try again")
        shows("4 places near you")
    }

    @Test
    fun nothingFoundOffersTheNextDistance() = with(Screens(compose)) {
        show()
        server.answer("POST /v1/venues/search", 200, nothingFound)
        search("museums")
        shows("Nothing for \"museums\" within a 30 min walk", "It may be further away.")
        assertEquals(listOf("Look within a 45 min walk"), glowing())
        server.again("POST /v1/venues/search")
        press("Look within a 45 min walk")
        shows("4 places near SoHo", "45 min walk")
    }

    // endregion

    // region Your day

    @Test
    fun theDayIsOneLineFromLeavingToBeingBack() = with(Screens(compose)) {
        show()
        planDay()
        shows("Your day", "Leave SoHo at 12:40 PM", "14 min walk, 0.7 mi", "Maritime Museum", "12:54 – 2:24 PM")
        assertTrue(has("Wed, Dec 23, 12:40 – 4:55 PM"))
        assertEquals(1, glowing().size)
        assertTrue(glowing().single().startsWith("Directions to stop 1"))
        scrollTo("Back in SoHo at 4:55 PM")
        shows("Back in SoHo at 4:55 PM", "Add another place", "Kept on this phone until Dec 24.", "Clear my day")
    }

    @Test
    fun aStopIsChangedWhereItStands() = with(Screens(compose)) {
        show()
        planDay()
        planner.openStop(planner.day!!.response.stops[0].id)
        settle()
        shows("Done", "Stay 1 h 30 min", "Go earlier", "Go later", "Remove")
        button("Go earlier").assertIsNotEnabled()
        press("Remove")
        assertEquals(2, planner.picks.size)
        shows("Undo")
        press("Undo")
        assertEquals(3, planner.picks.size)
    }

    @Test
    fun theWayToTheNextStopGoesToTheMapsOfThePhone() = with(Screens(compose)) {
        show()
        planDay()
        press("Directions to stop 1")
        assertTrue(phone.asked.single().startsWith("maps https://www.google.com/maps/dir/"))
    }

    @Test
    fun theDayCanBeClearedAndBroughtBack() = with(Screens(compose)) {
        show()
        planDay()
        scrollTo("Clear my day")
        press("Clear my day")
        assertEquals(Screen.Say, planner.screen)
        shows("Your day is cleared.")
        press("Undo")
        assertEquals(3, planner.picks.size)
    }

    // endregion

    // region Back, and what is pressed

    @Test
    fun backGoesThroughWhatWasOnScreenAndThenLeaves() = with(Screens(compose)) {
        show()
        search("museums")
        press("Add: Maritime Museum")
        press("Add: City Museum of Art")
        press("Plan my day · 2 places")
        planner.openSheet(Sheet.Share)
        settle()
        val seen = mutableListOf<String>()
        while (app.canGoBack && seen.size < 9) {
            app.back()
            settle()
            seen += planner.screen.name + (planner.sheet?.let { " $it" } ?: "")
        }
        assertEquals(listOf("Day", "Pick", "Say"), seen)
    }

    @Test
    fun whatIsPressedIsLargeEnoughForAFinger() = with(Screens(compose)) {
        show()
        for (text in listOf("Search", "Museums", "Menu")) button(text).assertHeightIsAtLeast(44.dp)
        search("museums")
        button("Add: Maritime Museum").assertHeightIsAtLeast(44.dp)
        val _ = button("Menu").assertHeightIsAtLeast(44.dp)
    }

    // endregion
}
