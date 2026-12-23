package com.eugenebednik.odyssey.ui

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import com.eugenebednik.odyssey.core.HandOver
import com.eugenebednik.odyssey.core.Screen
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.core.TimeFormat
import com.eugenebednik.odyssey.core.UnitSystem
import com.eugenebednik.odyssey.core.When
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** The choices behind the cells, the Menu, and what becomes of a day. */
@RunWith(RobolectricTestRunner::class)
class SheetsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun Screens.open(sheet: Sheet) {
        planner.openSheet(sheet)
        settle()
    }

    @Test
    fun whenHasThreeAnswersOfOneTap() = with(Screens(compose)) {
        show()
        search("museums")
        val searches = server.asked.count { "venues" in it }
        open(Sheet.When)
        shows("When do you want to go?", "Now", "This evening", "6 PM", "Tomorrow morning", "10 AM", "Another day or time", "Choose from the calendar")
        assertEquals(emptyList(), glowing())
        press("Tomorrow morning")
        assertNull(planner.sheet)
        assertEquals("2026-12-24T10:00", (planner.`when` as When.At).local.localTimeString)
        shows("Hours are for tomorrow, 10 AM.")
        // The hours are known already: nothing is asked again.
        assertEquals(searches, server.asked.count { "venues" in it })
    }

    @Test
    fun anyOtherTimeHasOneButton() = with(Screens(compose)) {
        show()
        search("museums")
        open(Sheet.When)
        press("Another day or time")
        shows("Day", "Thu, Dec 24", "Time", "11 AM")
        assertEquals(listOf("Use this time"), glowing())
        press("Use this time")
        assertEquals("2026-12-24T11:00", (planner.`when` as When.At).local.localTimeString)
    }

    @Test
    fun howFarIsSaidInMinutes() = with(Screens(compose)) {
        show()
        search("museums")
        open(Sheet.Reach)
        shows("How far can it be?", "On foot", "By car", "15 min", "30 min", "45 min", "60 min", "10 min", "20 min", "40 min")
        press("45 min")
        assertNull(planner.sheet)
        shows("45 min walk")
        assertEquals(2, server.asked.count { "venues" in it })
    }

    @Test
    fun gettingAroundGivesNewTimes() = with(Screens(compose)) {
        show()
        planDay()
        open(Sheet.Mode)
        shows("How do you get around?", "On foot", "By car")
        press("By car")
        assertNull(planner.sheet)
        assertTrue("\"drive\"" in server.bodies.getValue("POST /v1/plans"))
    }

    @Test
    fun everySheetHasAnXAndGoesWithBack() = with(Screens(compose)) {
        show()
        search("museums")
        for (sheet in listOf(Sheet.Where, Sheet.When, Sheet.Reach, Sheet.Menu)) {
            open(sheet)
            press("Close")
            assertNull(planner.sheet, "$sheet")
            open(sheet)
            app.back()
            settle()
            assertNull(planner.sheet, "$sheet")
            assertEquals(Screen.Pick, planner.screen)
        }
    }

    // region Menu and account

    @Test
    fun theMenuHasBothWaysToSignInAppleFirst() = with(Screens(compose)) {
        show()
        press("Menu")
        shows("Sign in", "Only needed to start a group trip.", "Sign in with Apple", "Sign in with Google", "Units and clock", "Distance", "Temperature", "Clock", "About Odyssey")
        assertEquals(emptyList(), glowing())
        val apple = button("Sign in with Apple").fetchSemanticsNode().boundsInRoot
        val google = button("Sign in with Google").fetchSemanticsNode().boundsInRoot
        assertTrue(apple.bottom < google.top)
        assertEquals(apple.size, google.size)
        press("Sign in with Apple")
        press("Sign in with Google")
        assertEquals(listOf("sign in apple", "sign in google"), phone.asked)
    }

    @Test
    fun whySigningInDidNotWorkIsSaidUnderTheButtons() = with(Screens(compose)) {
        show()
        press("Menu")
        phone.signInProblem = "Could not sign in with Apple. Try again."
        settle()
        shows("Could not sign in with Apple. Try again.")
    }

    @Test
    fun unitsAndClockChangeAtOnce() = with(Screens(compose)) {
        show()
        press("Menu")
        press("Km")
        press("13:30")
        assertEquals(UnitSystem.Metric, planner.units)
        assertEquals(TimeFormat.H24, planner.timeFormat)
        assertEquals(Sheet.Menu, planner.sheet)
    }

    @Test
    fun signingOutClearsTheKeptDayAndSaysSoFirst() = with(Screens(compose, signedIn = true)) {
        show()
        planDay()
        press("Menu")
        shows("Your account", "Ana, signed in with Apple", "This also clears the day kept on this phone.", "Kept on this phone until Dec 24.")
        press("Sign out")
        shows("You are signed out.")
        assertNull(dayStore.load())
        assertFalse(app.trips.isSignedIn)
    }

    @Test
    fun theAccountIsDeletedAfterOneQuestion() = with(Screens(compose, signedIn = true)) {
        show()
        press("Menu")
        press("Delete my account")
        shows("Delete your account?", "Your account and the trips you started are deleted at once. This can't be undone.", "Keep my account")
        assertEquals(emptyList(), glowing())
        assertFalse("DELETE /v1/me" in server.asked)
        server.offline = true
        press("Delete it")
        assertTrue(has("Your account is still there.", substring = true))
        server.offline = false
        press("Delete it")
        assertTrue("DELETE /v1/me" in server.asked)
        shows("Your account is deleted.")
    }

    // endregion

    // region Sharing

    @Test
    fun aLinkGoesToTheMenuOfThePhone() = with(Screens(compose)) {
        show()
        planDay()
        press("Share")
        shows("Share this day", "A link shows the stops and times for 30 days. It never shows where you start.", "Go together as a group", "Save as PDF")
        shows("Everyone sees this day and, if they want, each other on the map. You sign in, they don't.", "To print, or to read without a signal.")
        assertEquals(listOf("Send a link"), glowing())
        press("Send a link")
        assertTrue(planner.handOver is HandOver.Link)
        // What is sent says where the stops are, and not where the day starts.
        assertFalse("-74" in server.bodies.getValue("POST /v1/plans/shared").replace("-73.9", ""))
    }

    @Test
    fun aLinkThatCouldNotBeMadeIsSaidInTheSheet() = with(Screens(compose)) {
        show()
        planDay()
        press("Share")
        server.offline = true
        press("Send a link")
        assertEquals(Sheet.Share, planner.sheet)
        assertNull(planner.message)
        assertTrue(has("offline", substring = true))
        assertEquals(listOf("Send a link"), glowing())
    }

    @Test
    fun aGroupTripAsksForAnAccountAndThenForAName() = with(Screens(compose)) {
        show()
        planDay()
        press("Share")
        press("Go together as a group")
        shows("Sign in to start the trip", "Only the person who starts a trip signs in. Your day stays right here.", "I keep your name and email for the account.")
        press("Sign in with Apple")
        scope.launch { app.trips.signIn("apple", "mock:ana") }
        settle()
        // The next question comes by itself.
        shows("What should we call the trip?", "Your friends see this name.", "SoHo, Dec 23")
        assertEquals(listOf("Start the trip"), glowing())
        compose.onNode(hasSetTextAction() and hasText("SoHo, Dec 23")).performTextClearance()
        press("Start the trip")
        // An emptied field means the name that was there.
        assertTrue("SoHo, Dec 23" in server.bodies.getValue("POST /v1/trips"))
        assertNull(planner.sheet)
        assertNotNull(app.trips.trip)
        assertTrue(app.trips.viewing)
    }

    @Test
    fun aTripThatCouldNotStartSaysWhy() = with(Screens(compose, signedIn = true)) {
        show()
        planDay()
        press("Share")
        press("Go together as a group")
        server.offline = true
        press("Start the trip")
        assertTrue(has("I couldn't start the trip.", substring = true))
        assertEquals(Sheet.TripName, planner.sheet)
        button("Close").performClick()
        settle()
        assertNull(app.trips.error)
    }

    // endregion
}
