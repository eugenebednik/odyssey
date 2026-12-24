package com.eugenebednik.odyssey.ui

import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performTextInput
import com.eugenebednik.odyssey.RecordedServer
import com.eugenebednik.odyssey.RecordedServer.Companion.LINK
import com.eugenebednik.odyssey.RecordedServer.Companion.TRIP
import com.eugenebednik.odyssey.core.PermissionState
import com.eugenebednik.odyssey.core.Screen
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.core.SwitchState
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

/** What comes from a link: an invite, a group trip, a day somebody sent. */
@RunWith(RobolectricTestRunner::class)
class TripScreensTest {
    @get:Rule
    val compose = createComposeRule()

    private fun Screens.tap(url: String) {
        assertTrue(app.open(url))
        settle()
    }

    private fun Screens.join() {
        tap("https://odyssey.eugenebednik.com/t/$TRIP")
        compose.onNode(hasSetTextAction()).performTextInput("Ben")
        press("Join the trip")
    }

    /** The trip as its other member sees it: the recording is Ana's. */
    private fun Screens.asBen() {
        val seen = RecordedServer.recorded("trip").replace("\"youAreHost\": true", "\"youAreHost\": false")
            .replace("\"isYou\": true", "\"isYou\": me").replaceFirst("\"isYou\": false", "\"isYou\": true").replace("\"isYou\": me", "\"isYou\": false")
        for (what in listOf("GET /v1/trips/$TRIP", "PUT /v1/trips/$TRIP/me/position", "DELETE /v1/trips/$TRIP/me/position")) server.answer(what, 200, seen)
        server.answer("POST /v1/trips/$TRIP/join", 201, seen.trimEnd().removeSuffix("}") + ""","tripToken":"pass-of-ben"}""")
    }

    // region Invite

    @Test
    fun anInviteAsksForANameAndNothingElse() = with(Screens(compose)) {
        show()
        asBen()
        tap("https://odyssey.eugenebednik.com/t/$TRIP")
        shows("A friend invited you to a group trip", "You'll see the plan for the day and where to meet the others. No account needed.", "Your name, so the others know who joined")
        shows("Nobody sees where you are unless you turn that on inside.")
        assertFalse(has("Sign in", substring = true))
        assertEquals(listOf("Join the trip"), glowing())

        press("Join the trip")
        shows("Type a name first. A nickname is fine.")

        compose.onNode(hasSetTextAction()).performTextInput("Ben")
        settle()
        assertFalse(has("Type a name first. A nickname is fine."))
        press("Join the trip")
        shows("Next stop for everyone", "3 people")
        assertFalse(app.trips.isSignedIn)
    }

    @Test
    fun aDeadInviteLeadsToADayOfOnesOwn() = with(Screens(compose)) {
        show()
        tap("https://odyssey.eugenebednik.com/t/K0000000")
        shows("This invite doesn't work any more", "The trip has ended, or part of the link is missing. Ask your friend to send it again.")
        assertEquals(listOf("Plan a day of my own"), glowing())
        press("Plan a day of my own")
        shows("What do you feel like doing?")
    }

    @Test
    fun anInviteThatCouldNotBeOpenedCanBeTriedAgain() = with(Screens(compose)) {
        show()
        server.offline = true
        tap("https://odyssey.eugenebednik.com/t/$TRIP")
        shows("I couldn't open this trip")
        assertEquals(listOf("Try again"), glowing())
        server.offline = false
        press("Try again")
        shows("A friend invited you to a group trip")
    }

    // endregion

    // region The trip

    @Test
    fun theTripSaysWhereTheGroupIsNext() = with(Screens(compose, signedIn = true)) {
        show()
        planDay()
        planner.openSheet(Sheet.TripName)
        settle()
        press("Start the trip")
        shows("Next stop for everyone", "Maritime Museum", "The group is there 12:54 – 2:24 PM.", "14 min walk for you.", "Go by car", "3 people")
        shows("Ana, started the trip (you)", "Ben", "Cleo", "On the map", "Not on the map", "Show everyone")
        assertEquals(1, glowing().size)
        assertTrue(glowing().single().startsWith("Directions to the group"))
        press("Directions to the group")
        assertTrue(phone.asked.single().startsWith("maps "))
        // The way back to their own day, and the trip goes on.
        press("My day")
        assertEquals(Screen.Day, planner.screen)
        val _ = assertNotNull(app.trips.trip)
    }

    @Test
    fun aHostWhoIsAloneSendsTheInvite() = with(Screens(compose, signedIn = true)) {
        show()
        server.answer("PUT /v1/trips/$TRIP/plan", 200, RecordedServer.recorded("trip-made").replace(Regex(""",\s*"tripToken": "[^"]*""""), ""))
        planDay()
        planner.openSheet(Sheet.TripName)
        settle()
        press("Start the trip")
        shows("Your trip is ready", "Send the link to the people coming with you. They only type a name.", "1 person")
        assertFalse(has("Invite more people"))
        assertEquals(listOf("Send the invite"), glowing())
        press("Send the invite")
        assertEquals("send Join \"SoHo, Dec 23\" on Odyssey: https://odyssey.example/t/$TRIP", phone.asked.single())
    }

    @Test
    fun theSwitchSaysWhatTheOthersSee() = with(Screens(compose)) {
        show()
        asBen()
        val seen = RecordedServer.recorded("trip").replace("\"youAreHost\": true", "\"youAreHost\": false")
        server.answer("POST /v1/trips/$TRIP/join", 201, off(seen).trimEnd().removeSuffix("}") + ""","tripToken":"pass-of-ben"}""")
        server.answer("GET /v1/trips/$TRIP", 200, off(seen))
        server.answer("DELETE /v1/trips/$TRIP/me/position", 200, off(seen))
        server.answer("PUT /v1/trips/$TRIP/me/position", 200, seen)
        join()
        assertEquals(SwitchState.Off, app.trips.switchState)
        shows("Show me on the map", "Off. The others see only your name.")
        assertFalse(server.asked.any { "position" in it })
        press("Show me on the map")
        assertEquals(SwitchState.On, app.trips.switchState)
        shows("You're on the map", "The others see you while Odyssey is open.")
        press("You're on the map")
        assertEquals("DELETE /v1/trips/$TRIP/me/position", server.asked.last { "position" in it })
        shows("Show me on the map")
    }

    /** Nobody is on the map. */
    private fun off(trip: String) = trip.replace("\"sharing\": true", "\"sharing\": false").replace(Regex("\"position\": \\{[^}]*\\}"), "\"position\": null")

    @Test
    fun aBlockedLocationIsSaidWithTheWayToAllowIt() = with(Screens(compose)) {
        show()
        asBen()
        val seen = off(RecordedServer.recorded("trip").replace("\"youAreHost\": true", "\"youAreHost\": false"))
        server.answer("POST /v1/trips/$TRIP/join", 201, seen.trimEnd().removeSuffix("}") + ""","tripToken":"pass-of-ben"}""")
        server.answer("GET /v1/trips/$TRIP", 200, seen)
        server.answer("DELETE /v1/trips/$TRIP/me/position", 200, seen)
        join()
        location.at = null
        app.permissionChanged(PermissionState.Denied)
        press("Show me on the map")
        shows("Off. Your phone is blocking your location. Allow it in Settings, then switch this on again.")
        press("Open Settings")
        assertEquals("settings", phone.asked.single())
    }

    @Test
    fun everyStateOfTheSwitchHasItsWords() {
        assertEquals(SwitchState.entries.size, SwitchState.entries.map { switchWords(it, "phone").line }.toSet().size)
        assertEquals(setOf(SwitchState.On, SwitchState.Paused, SwitchState.Stuck), SwitchState.entries.filter { switchWords(it, "phone").on }.toSet())
        assertEquals(
            "Show me on the map" to "Off since Odyssey was closed. The others see your last place until 4:26 PM.",
            switchWords(SwitchState.Old, "phone", "4:26 PM").let { it.title to it.line },
        )
        assertEquals("Finding you. Nobody sees you yet.", switchWords(SwitchState.Waiting, "phone").line)
        assertEquals("Paused: no signal. The others don't see you right now.", switchWords(SwitchState.Paused, "phone").line)
        assertEquals("You're still on the map", switchWords(SwitchState.Stuck, "phone").title)
        assertEquals("I couldn't take you off. Trying again.", switchWords(SwitchState.Stuck, "phone").line)
    }

    @Test
    fun aStopThatIsTappedIsTheOneInTheCard() = with(Screens(compose)) {
        show()
        asBen()
        join()
        scrollTo("Market Hall")
        press("Market Hall")
        shows("Stop 3", "The group is there 4:12 – 4:52 PM.")
        assertTrue(glowing().single().startsWith("Directions to stop 3"))
    }

    @Test
    fun leavingAsksOnceAndCanBeUndone() = with(Screens(compose)) {
        show()
        asBen()
        join()
        // Taking the day off is for the host and whoever put it there.
        assertFalse(has("Take this day off the trip"))
        press("Leave the trip")
        shows("Leave this trip?", "Your name and place on the map are deleted. You can join again with the same link.", "Stay")
        assertEquals(emptyList(), glowing())
        press("Leave the trip")
        assertTrue("DELETE /v1/trips/$TRIP/me" in server.asked)
        assertNull(app.trips.trip)
        shows("What do you feel like doing?", "You left the trip. The same link lets you back in.", "Join again")
    }

    @Test
    fun endingThatDidNotWorkSaysSoInItsSheet() = with(Screens(compose, signedIn = true)) {
        show()
        planDay()
        planner.openSheet(Sheet.TripName)
        settle()
        press("Start the trip")
        press("End the trip for everyone")
        shows("End the trip for everyone?", "The link stops working, and everyone's place on the map is deleted. This can't be undone.", "Keep the trip")
        server.offline = true
        press("End it for everyone")
        assertTrue(has("That didn't work.", substring = true))
        assertEquals(Sheet.EndTrip, planner.sheet)
        press("Keep the trip")
        assertNull(app.trips.error)
        val _ = assertNotNull(app.trips.trip)
    }

    @Test
    fun aRunningTripHasAWayBackFromTheSteps() = with(Screens(compose)) {
        show()
        asBen()
        join()
        app.back()
        settle()
        shows("What do you feel like doing?", "You're in a group trip: SoHo, Dec 23")
        press("Open it")
        shows("Next stop for everyone")
    }

    // endregion

    // region A day somebody sent

    @Test
    fun aSentDayIsOnlyLookedAt() = with(Screens(compose)) {
        show()
        tap("https://odyssey.eugenebednik.com/p/$LINK")
        shows("Museums and lunch in SoHo", "Wed, Dec 23, 12:54 – 4:52 PM", "Maritime Museum", "City Museum of Art", "Market Hall", "3 stops, on foot.", "Start a group trip with this day")
        assertFalse(has("Change"))
        assertFalse(has("Leave", substring = true))
        assertTrue(glowing().single().startsWith("Directions to stop 1"))
        press("Plan a day of my own")
        shows("What do you feel like doing?")
    }

    @Test
    fun aLinkThatIsGoneSaysWhy() = with(Screens(compose)) {
        show()
        tap("odyssey://p/AAAAAAAAAA")
        shows("This link doesn't work any more", "Shared days are deleted after 30 days. Ask your friend to send it again.")
        assertEquals(listOf("Plan a day of my own"), glowing())
    }

    @Test
    fun aGroupTripCanBeStartedWithASentDay() = with(Screens(compose, signedIn = true)) {
        show()
        tap("https://odyssey.eugenebednik.com/p/$LINK")
        press("Start a group trip with this day")
        shows("What should we call the trip?", "Museums and lunch in SoHo")
        press("Start the trip")
        assertTrue("Maritime Museum" in server.bodies.getValue("PUT /v1/trips/$TRIP/plan"))
        assertNull(app.links.openId)
        assertTrue(app.trips.viewing)
        shows("Next stop for everyone")
    }

    // endregion

    // region After Odyssey was closed, and in other time zones

    @Test
    fun aTripIsFoundAgainAfterAReload() {
        val before = Screens(compose, signedIn = true)
        before.app.permissionChanged(PermissionState.Granted)
        before.app.cameOnScreen()
        before.settle()
        before.planDay()
        before.scope.launch { before.app.trips.create("SoHo, Dec 23") }
        before.settle()
        before.close()
        with(Screens(compose, signedIn = true, dayStore = before.dayStore, trips = before.trips)) {
            show()
            shows("Your day", "You're in a group trip: SoHo, Dec 23")
            press("Menu")
            shows("Your group trips", "SoHo, Dec 23")
            press("Close")
            // Whoever started one goes together already.
            press("Share")
            assertFalse(has("Go together as a group"))
            press("Open your group trip")
            assertNull(planner.sheet)
            shows("Next stop for everyone")
            // The recording has this person on the map, and nothing was sent from here since.
            shows("Show me on the map")
            assertTrue(has("Off since Odyssey was closed. The others see your last place until", substring = true))
        }
    }

    @Test
    fun aTripFromASentDayKeepsTheClockOfThePlace() = with(Screens(compose, signedIn = true)) {
        show()
        tap("https://odyssey.eugenebednik.com/p/$LINK")
        press("Start a group trip with this day")
        press("Start the trip")
        assertTrue("\"timeZone\":\"America/New_York\"" in server.bodies.getValue("PUT /v1/trips/$TRIP/plan"))
    }

    @Test
    fun aMessageAboutTheDayStaysOnTheSteps() = with(Screens(compose)) {
        show()
        planDay()
        planner.removeStop(planner.day!!.response.stops[0].id)
        settle(200)
        shows("Undo")
        tap("https://odyssey.eugenebednik.com/p/$LINK")
        assertFalse(has("Undo"))
        assertFalse(has("taken out", substring = true))
        app.links.close()
        settle(200)
        shows("Undo")
    }

    // endregion
}
