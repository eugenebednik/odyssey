package com.eugenebednik.odyssey.ui

import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performFirstLinkClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import com.eugenebednik.odyssey.RecordedServer
import com.eugenebednik.odyssey.RecordedServer.Companion.LINK
import com.eugenebednik.odyssey.RecordedServer.Companion.TRIP
import com.eugenebednik.odyssey.RecordedServer.Companion.withoutDay
import com.eugenebednik.odyssey.core.PermissionState
import com.eugenebednik.odyssey.core.Screen
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.core.SwitchState
import java.time.Instant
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

private const val OTHER = "AAAA2222"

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
        press("Agree and join")
    }

    /** The trip as its other member sees it: the recording is Ana's. */
    private fun seenByBen() = RecordedServer.recorded("trip").replace("\"youAreHost\": true", "\"youAreHost\": false")
        .replace("\"isYou\": true", "\"isYou\": me").replaceFirst("\"isYou\": false", "\"isYou\": true").replace("\"isYou\": me", "\"isYou\": false")

    private fun Screens.asBen() {
        val seen = seenByBen()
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
        assertEquals(listOf("Agree and join"), glowing())

        press("Agree and join")
        shows("Type a name first. A nickname is fine.")

        compose.onNode(hasSetTextAction()).performTextInput("Ben")
        settle()
        assertFalse(has("Type a name first. A nickname is fine."))
        press("Agree and join")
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

    private fun String.asPorto() = replace(TRIP, OTHER).replace("SoHo, Dec 23", "Porto")

    /** What was asked for comes first, and never the trip this person is in. */
    @Test
    fun anInviteShowsAlsoInAnotherTrip() = with(Screens(compose)) {
        val url = "https://odyssey.eugenebednik.com/t/$OTHER"
        fun assertInvited() {
            shows("A friend invited you to a group trip")
            assertFalse(has("Next stop for everyone") || has("Show me on the map"))
            assertEquals(listOf("Agree and join"), glowing())
        }
        fun assertInFirst() {
            shows("Next stop for everyone", "Show me on the map")
            assertFalse(has("A friend invited you to a group trip"))
        }
        show()
        server.answer("GET /v1/trips/$OTHER/open", 200, """{"open":true}""")
        join()
        assertInFirst()

        // Over its screen: going back leads there.
        tap(url)
        assertInvited()
        app.back()
        settle()
        assertInFirst()

        // Without a connection it is said of the invite, and it can be tried again.
        server.offline = true
        tap(url)
        shows("I couldn't open this trip")
        assertFalse(has("Next stop for everyone"))
        assertEquals(listOf("Try again"), glowing())
        app.back()
        settle()
        assertInFirst()
        tap(url)
        server.offline = false
        press("Try again")
        assertInvited()
        app.back()
        settle()
        assertInFirst()

        // One that does not work any more is no reason to be thrown out of the other.
        tap("https://odyssey.eugenebednik.com/t/K0000000")
        shows("This invite doesn't work any more")
        app.back()
        settle()
        assertInFirst()

        // From the steps, back to the steps.
        app.back()
        settle()
        shows("What do you feel like doing?")
        tap(url)
        assertInvited()
        app.back()
        settle()
        shows("What do you feel like doing?", "You're in a group trip: SoHo, Dec 23")

        // And joined it is the one that is open.
        tap(url)
        server.answer("POST /v1/trips/$OTHER/join", 201, RecordedServer.recorded("trip").asPorto().trimEnd().removeSuffix("}") + ""","tripToken":"pass-of-porto"}""")
        server.answer("POST /v1/trips/$OTHER/me/route", 200, RecordedServer.recorded("trip-route"))
        compose.onNode(hasSetTextAction()).performTextInput("Ben")
        press("Agree and join")
        shows("Porto", "Next stop for everyone")
        assertEquals(OTHER, app.trips.trip?.code)
    }

    /** The Menu leads to the other one as well, for guests as for hosts. */
    @Test
    fun aTripThatIsOverDoesNotHideOneThatGoesOn() = with(Screens(compose)) {
        show()
        join()
        val over = yesterday().asPorto()
        server.answer("GET /v1/trips/$OTHER/open", 200, """{"open":true}""")
        server.answer("GET /v1/trips/$OTHER", 200, over)
        server.answer("POST /v1/trips/$OTHER/join", 201, over.trimEnd().removeSuffix("}") + ""","tripToken":"pass-of-porto"}""")
        tap("https://odyssey.eugenebednik.com/t/$OTHER")
        compose.onNode(hasSetTextAction()).performTextInput("Ben")
        press("Agree and join")
        shows("Porto", "The trip is over.")
        app.back()
        settle()
        shows("What do you feel like doing?", "You're in a group trip: SoHo, Dec 23")
        press("Menu")
        shows("Your group trips", "Porto", "Over", "SoHo, Dec 23", "You're in this trip.")
        press("SoHo, Dec 23")
        shows("Next stop for everyone")
        press("Menu")
        // The one that is over is not in the list of any account, so nothing leads to it any more.
        assertFalse(has("Porto"))
    }

    // endregion

    // region The trip

    @Test
    fun theTripSaysWhereTheGroupIsNext() = with(Screens(compose, signedIn = true)) {
        show()
        planDay()
        planner.openSheet(Sheet.TripName)
        settle()
        press("Agree and start the trip")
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
        server.answer("PUT /v1/trips/$TRIP/plan", 200, RecordedServer.tripOfOne())
        planDay()
        planner.openSheet(Sheet.TripName)
        settle()
        press("Agree and start the trip")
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
        shows("You're on the map", "The others see you while Odyssey is open, until the trip is over.")
        // And on every step.
        app.back()
        settle()
        shows("What do you feel like doing?", "You're on the group's map: SoHo, Dec 23")
        press("Open it")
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
        press("Agree and start the trip")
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

    /** The answer to everything that is asked about the trip from now on. */
    private fun Screens.tripIs(trip: String) {
        for (what in listOf("GET /v1/trips/$TRIP", "PUT /v1/trips/$TRIP/plan", "PATCH /v1/trips/$TRIP")) server.answer(what, 200, trip)
        server.answer("POST /v1/trips/$TRIP/join", 201, trip.trimEnd().removeSuffix("}") + ""","tripToken":"pass-of-ben"}""")
    }

    /** The recorded trip, had it been for the day before. */
    private fun yesterday() = RecordedServer.tripThatIsOver().replace("\"lastDay\": \"2026-12-23\"", "\"lastDay\": \"2026-12-22\"")
        .replace("\"endsAt\": \"2026-12-24T05:00:00Z\"", "\"endsAt\": \"2026-12-23T05:00:00Z\"").replace("\"now\": \"2026-12-24T14:00:00Z\"", "\"now\": \"2026-12-23T17:40:00Z\"")

    private fun String.asGuest() = replace("\"youAreHost\": true", "\"youAreHost\": false")

    @Test
    fun aTripThatIsOverSaysSo() = with(Screens(compose, now = Instant.parse("2026-12-24T14:00:00Z"))) {
        show()
        tripIs(RecordedServer.tripThatIsOver())
        join()
        shows("The trip is over.", "Nobody is on the map any more.", "3 people")
        for (gone in listOf("Show me on the map", "Next stop for everyone", "The day is done", "More about Cleo")) assertFalse(has(gone), gone)
        assertEquals(listOf("Plan a day of my own"), glowing())
        scrollTo("Last day: Wed, Dec 23")
        shows("Last day: Wed, Dec 23", "Change the last day")
        assertFalse(has("Invite more people"))
        scrollTo("End the trip for everyone")
        shows("End the trip for everyone")
        press("Plan a day of my own")
        shows("What do you feel like doing?")
        assertFalse(has("group trip", substring = true))
        // It can be looked at until it is deleted.
        press("Menu")
        shows("Your group trips", "SoHo, Dec 23", "Over")
        press("SoHo, Dec 23")
        shows("The trip is over.")
        // Deleted, it was not the host who ended it.
        server.answer("GET /v1/trips/$TRIP", 410, """{"error":{"code":"trip_ended","message":"This trip has ended."}}""")
        app.back()
        settle()
        press("Menu")
        press("SoHo, Dec 23")
        shows("This trip has ended")
    }

    @Test
    fun aTripThatIsOverAsksAGuestForNothing() = with(Screens(compose)) {
        show()
        tripIs(RecordedServer.tripThatIsOver().asGuest())
        join()
        shows("The trip is over.")
        scrollTo("Last day: Wed, Dec 23")
        shows("Last day: Wed, Dec 23")
        assertFalse(has("Change the last day"))
        scrollTo("Leave the trip")
        shows("Leave the trip")
        // The one that glows is enough.
        assertEquals(listOf("Plan a day of my own"), glowing())
    }

    @Test
    fun betweenTwoDaysTheHostPlansTheNextOne() {
        val until = RecordedServer.tripUntil("2026-12-28", "2026-12-29T05:00:00Z")
        // Half past five in the afternoon: the last stop is over since 4:52.
        with(Screens(compose, now = NOW.plusSeconds(5 * 3600))) {
            show()
            tripIs(until)
            join()
            shows("This day is over.", "The next one shows here once it is added.")
            assertEquals(listOf("Plan the next day"), glowing())
            scrollTo("Last day: Mon, Dec 28")
            shows("Last day: Mon, Dec 28", "Invite more people")
            press("Plan the next day")
            shows("What do you feel like doing?", "You're in a group trip: SoHo, Dec 23")
            search("museums")
            shows("When", "Tomorrow, 10 AM")
            // For the others there is nothing to do but wait.
            server.answer("GET /v1/trips/$TRIP", 200, until.asGuest())
            press("Open it")
            shows("This day is over.")
            assertEquals(emptyList(), glowing())
            // Nor on the last day: there is no next one.
            tripIs(RecordedServer.recorded("trip"))
            app.back()
            settle()
            press("Open it")
            shows("The day is done")
            assertEquals(emptyList(), glowing())
        }
    }

    /** Whether the day is over is for the clock to say: neither the sentence nor what glows changes. */
    @Test
    fun lookingAtAStopDoesNotUndoTheEndOfTheDay() = with(Screens(compose, now = NOW.plusSeconds(5 * 3600))) {
        fun look(stop: String, number: Int, says: String, glows: List<String>) {
            app.back()
            settle()
            press("Open it")
            shows(says)
            assertEquals(glows, glowing())
            scrollTo(stop)
            press(stop)
            scrollTo(says)
            shows(says, "Stop $number", "Directions")
            assertEquals(glows, glowing())
        }
        val until = RecordedServer.tripUntil("2026-12-28", "2026-12-29T05:00:00Z")
        show()
        tripIs(until)
        join()
        assertFalse(has("Directions"))
        look("Market Hall", 3, "This day is over.", listOf("Plan the next day"))
        shows("The group was there 4:12 – 4:52 PM.")
        press("Directions")
        assertTrue(phone.asked.single().startsWith("maps "))
        // Nobody has come yet; and on the last day.
        tripIs(RecordedServer.tripOfOne())
        look("City Museum of Art", 2, "Your trip is ready", listOf("Send the invite"))
        tripIs(RecordedServer.recorded("trip"))
        look("Maritime Museum", 1, "The day is done", emptyList())
    }

    @Test
    fun aTripWithoutADayAsksTheHostForOne() = with(Screens(compose)) {
        show()
        val empty = RecordedServer.tripUntil("2026-12-28", "2026-12-29T05:00:00Z").withoutDay()
        tripIs(empty)
        join()
        shows("No plan yet", "Plan a day and send it to the group.")
        assertEquals(listOf("Plan a day"), glowing())
        press("Plan a day")
        shows("What do you feel like doing?", "You're in a group trip: SoHo, Dec 23")
        // A guest has nothing to do but wait.
        server.answer("GET /v1/trips/$TRIP", 200, empty.asGuest())
        press("Open it")
        shows("No plan yet", "It shows here by itself when someone adds one.")
        assertEquals(emptyList(), glowing())
    }

    @Test
    fun aTripThatIsOverCanGoOn() {
        val yesterday = yesterday()
        with(Screens(compose, signedIn = true)) {
            show()
            planDay()
            tripIs(yesterday)
            join()
            shows("The trip is over.", "Going on?")
            assertEquals(listOf("Plan a day of my own"), glowing())
            press("Change the last day.")
            shows("When does the trip end?")
            press("Close")
            app.back()
            settle()

            // The same from the day that would make it go on.
            press("Share")
            shows("Send it to SoHo, Dec 23", "The trip goes on with the same people.", "Go together as a group", "Starts a new trip with a new link.")
            assertTrue(top("Send it to SoHo, Dec 23") < top("Go together as a group"))
            assertEquals(listOf("Send a link"), glowing())
            server.offline = true
            press("Send it to SoHo, Dec 23")
            assertEquals(Sheet.Share, planner.sheet)
            shows("That didn't work. You seem to be offline.")
            server.offline = false
            // Closed while the day was on its way: it is said all the same.
            server.waits = true
            press("Send it to SoHo, Dec 23")
            shows("Sending the new day.")
            press("Close")
            settle(20_000)
            shows("It took too long.")
            server.waits = false
            press("Share")
            tripIs(RecordedServer.recorded("trip"))
            press("Send it to SoHo, Dec 23")
            assertNull(planner.sheet)
            shows("The group sees this day now. The last day is now Wed, Dec 23.", "You're in a group trip: SoHo, Dec 23")
            // It goes on: nothing is said of a second trip any more.
            press("Share")
            shows("Open your group trip")
            press("Close")

            // A guest is asked for nothing.
            tripIs(yesterday.asGuest())
            press("Open it")
            settle(6_000)
            shows("The trip is over.")
            assertFalse(has("Going on?"))
            app.back()
            settle()
            press("Share")
            assertFalse(has("Send it to SoHo, Dec 23"))
            shows("Go together as a group")
        }
    }

    @Test
    fun theTimesThereAreExplained() = with(Screens(compose)) {
        show()
        tripIs(RecordedServer.recorded("trip").replace("America/New_York", "Europe/Lisbon"))
        join()
        shows("These are the times there. It's 5:40 PM there now.")
        // The same clock as here: nothing to explain.
        tripIs(RecordedServer.recorded("trip"))
        settle(6_000)
        assertFalse(has("These are the times there.", substring = true))
    }

    @Test
    fun leavingATripThatIsOverPromisesNothing() = with(Screens(compose)) {
        show()
        tripIs(RecordedServer.tripThatIsOver().asGuest())
        join()
        press("Leave the trip")
        shows("Leave this trip?", "Your name is deleted from the trip.")
        assertFalse(has("join again", substring = true))
        press("Leave the trip")
        shows("You left the trip.")
        assertFalse(has("Join again"))
        press("Menu")
        assertFalse(has("Your group trips"))
    }

    @Test
    fun theHostChangesTheLastDay() = with(Screens(compose)) {
        show()
        join()
        scrollTo("Last day: Wed, Dec 23")
        press("Change the last day")
        shows("When does the trip end?", "Last day, Wed, Dec 23", "Going for several days? Choose the last one. After it, nobody is shown on the map.")
        assertEquals(listOf("Save"), glowing())
        press("Last day, Wed, Dec 23")
        press("Monday, December 28, 2026")
        press("Choose this day")
        shows("Last day, Mon, Dec 28")
        server.offline = true
        press("Save")
        assertTrue(has("That didn't work.", substring = true))
        assertEquals(Sheet.LastDay, planner.sheet)
        server.offline = false
        tripIs(RecordedServer.tripUntil("2026-12-28", "2026-12-29T05:00:00Z"))
        press("Save")
        assertEquals("""{"lastDay":"2026-12-28","timeZone":"America/New_York"}""", server.bodies["PATCH /v1/trips/$TRIP"])
        assertNull(planner.sheet)
        shows("The last day is now Mon, Dec 28.")
        scrollTo("Last day: Mon, Dec 28")
        shows("Last day: Mon, Dec 28")
    }

    @Test
    fun aTripWithoutALastDay() = with(Screens(compose)) {
        show()
        val old = RecordedServer.recorded("trip").replace("\"lastDay\": \"2026-12-23\"", "\"lastDay\": null")
        tripIs(old)
        join()
        scrollTo("Last day: not set")
        shows("Last day: not set", "Change the last day")
        // Only the host can do something about it.
        server.answer("GET /v1/trips/$TRIP", 200, old.asGuest())
        app.back()
        settle()
        press("Open it")
        // The list from its top to its end.
        for (part in listOf("3 people", "Invite more people", "Leave the trip")) {
            scrollTo(part)
            assertFalse(has("Last day", substring = true), part)
        }
    }

    @Test
    fun somebodyFarAwayReadsHowFar() = with(Screens(compose)) {
        show()
        server.answer(
            "POST /v1/trips/$TRIP/me/route", 200,
            RecordedServer.recorded("trip-route").replace("\"minutes\": 14", "\"minutes\": 66000").replace("\"distanceMeters\": 1144", "\"distanceMeters\": 5570400").replace("\"estimated\": false", "\"estimated\": true"),
        )
        join()
        shows("You're about 3,460 mi away.", "Go by car")
        press("Directions to the group")
        assertFalse("travelmode" in phone.asked.single())
        press("Go by car")
        shows("You're about 3,460 mi away.")
        // It is no nearer on foot.
        assertFalse(has("Go on foot"))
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
        press("Agree and start the trip")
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
            shows("Your group trips", "SoHo, Dec 23", "3 people, until Dec 23")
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

    /** A trip in January has nothing to do with a day in December. */
    @Test
    fun aDayLongBeforeTheTripStartsOneOfItsOwn() {
        val before = Screens(compose, signedIn = true)
        before.app.permissionChanged(PermissionState.Granted)
        before.app.cameOnScreen()
        before.settle()
        before.planDay()
        before.scope.launch { before.app.trips.create("SoHo, Dec 23") }
        before.settle()
        before.close()
        with(Screens(compose, signedIn = true, dayStore = before.dayStore, trips = before.trips)) {
            tripIs(RecordedServer.tripUntil("2027-01-04", "2027-01-05T05:00:00Z").replace("\"date\": \"2026-12-23\"", "\"date\": \"2027-01-02\""))
            show()
            press("Share")
            shows("Go together as a group")
            assertFalse(has("Open your group trip"))
        }
    }

    @Test
    fun aTripFromASentDayKeepsTheClockOfThePlace() = with(Screens(compose, signedIn = true)) {
        show()
        tap("https://odyssey.eugenebednik.com/p/$LINK")
        press("Start a group trip with this day")
        press("Agree and start the trip")
        assertTrue("\"timeZone\":\"America/New_York\"" in server.bodies.getValue("PUT /v1/trips/$TRIP/plan"))
        assertTrue("\"lastDay\":\"2026-12-23\",\"timeZone\":\"America/New_York\"" in server.bodies.getValue("POST /v1/trips"))
    }

    /** The clock there could not be told before: it is asked for again, and the button says that it works. */
    @Test
    fun startingATripWaitsForTheClockThere() = with(Screens(compose, signedIn = true)) {
        show()
        server.answer("POST /v1/context", 502, """{"error":{"code":"upstream_failed","message":"x"}}""")
        tap("https://odyssey.eugenebednik.com/p/$LINK")
        press("Start a group trip with this day")
        server.waits = true
        press("Agree and start the trip")
        shows("Starting the trip")
        assertFalse("POST /v1/trips" in server.asked)
        server.waits = false
        // Not for ever.
        settle(3_000)
        assertTrue("POST /v1/trips" in server.asked)
        assertTrue(app.trips.viewing)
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

    // region When somebody should not be there

    private val cleo = "/v1/trips/$TRIP/members/01a2a47f-3c46-72d4-9a61-d48eef401da9"

    /** The same trip, and [more] about Cleo: the recording is from before anybody could be reported. */
    private fun String.aboutCleo(more: String) = replace("\"displayName\": \"Cleo\",", "\"displayName\": \"Cleo\", $more,").also { check(it != this) }
    private fun String.aboutTheDay(more: String) = replace("\"setBy\": \"Ana\",", "\"setBy\": \"Ana\", $more,").also { check(it != this) }
    private fun String.withoutCleo() = (take(Regex(""",\s*\{\s*"id": "[^"]*",\s*"displayName": "Cleo"""").find(this)!!.range.first) + "]}}")
        .replace("\"youAreHost\"", "\"inviteOpen\": false, \"youAreHost\"")

    /** What stands above what. */
    private fun Screens.assertInOrder(vararg words: String) = assertEquals(words.toList(), words.sortedBy { top(it) })

    /** Ben's app, in the trip that Ana started. [change] is what his answers say from the beginning. */
    private fun Screens.showAsBen(change: String.() -> String = { this }): String {
        show()
        asBen()
        val seen = seenByBen().change()
        tripIs(seen)
        join()
        return seen
    }

    /** Ana's app: she started it. */
    private fun Screens.showAsAna(trip: String) {
        tripIs(trip)
        show()
        tap("https://odyssey.eugenebednik.com/t/$TRIP")
        compose.onNode(hasSetTextAction()).performTextInput("Ana")
        press("Agree and join")
    }

    @Test
    fun aPersonIsReportedWithTwoTaps() = with(Screens(compose)) {
        val seen = showAsBen()
        // Not about oneself.
        assertFalse(has("More about Ben"))
        val _ = button("More about Cleo").assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        press("More about Cleo")
        shows("Cleo", "Report Cleo", "Ana started the trip and reads it. Cleo isn't told.", "Block Cleo", "You don't see each other on the map any more. Cleo isn't told.")
        for (hers in listOf("Remove Cleo from the trip", "Keep Cleo in the trip", "Something wrong with Cleo?")) assertFalse(has(hers), hers)
        assertEquals(emptyList(), glowing())
        press("Report Cleo")
        shows("What is wrong with Cleo?", "Ana sees this, but not who sent it.", "Is it serious? Write to us as well.")
        assertInOrder("Unkind or threatening", "Offensive name or words", "Nobody knows this person", "Something else")
        assertEquals(emptyList(), glowing())

        // It did not get there: the sheet stays, and says so.
        server.offline = true
        press("Offensive name or words")
        shows("What is wrong with Cleo?", "That didn't work. You seem to be offline.")
        server.offline = false
        server.answer("POST $cleo/reports", 200, seen)
        press("Offensive name or words")
        assertEquals("""{"reason":"offensive"}""", server.bodies["POST $cleo/reports"])
        assertNull(planner.sheet)
        shows("Ana sees this now.")
        val blocked = seen.aboutCleo("\"blocked\": true")
        server.answer("PUT $cleo/block", 200, blocked)
        tripIs(blocked)
        press("Block Cleo")
        shows("You and Cleo don't see each other on the map any more.", "Blocked")
    }

    @Test
    fun blockedPeopleDoNotSeeEachOther() = with(Screens(compose)) {
        val seen = showAsBen { aboutCleo("\"blocked\": true") }
        shows("Blocked")
        press("More about Cleo")
        shows("Unblock Cleo", "You see each other on the map again.")
        assertFalse(has("Block Cleo"))
        val again = seen.replace("\"blocked\": true", "\"blocked\": false")
        server.answer("DELETE $cleo/block", 200, again)
        tripIs(again)
        press("Unblock Cleo")
        assertNull(planner.sheet)
        shows("You and Cleo see each other on the map again.")
        assertFalse(has("Blocked"))
    }

    @Test
    fun theOrganizerIsNotReportedToThemselves() = with(Screens(compose)) {
        val _ = showAsBen()
        press("More about Ana")
        assertFalse(has("Report Ana"))
        shows("Block Ana", "Ana started the trip and would read a report. Write to us instead.")
        press("Something wrong with Ana?")
        assertTrue(Regex("page https://.+#contact").matches(phone.asked.single()), phone.asked.single())
    }

    @Test
    fun theOrganizerIsToldWhatAndNotByWhom() = with(Screens(compose)) {
        val clean = RecordedServer.recorded("trip")
        showAsAna(clean.aboutCleo("\"reports\": [\"offensive\", \"spam\"]"))
        shows("Somebody reported Cleo.")
        scrollTo("Reported: offensive name or words, something else")
        shows("Reported: offensive name or words, something else")
        // Anywhere, and it leads back here.
        app.back()
        settle()
        shows("What do you feel like doing?", "Somebody reported Cleo.")
        press("Look")
        shows("Cleo", "Reported: offensive name or words, something else.", "Cleo is out at once, and the link lets nobody new in.", "Everything is fine. The report is deleted.")
        assertInOrder("Remove Cleo from the trip", "Keep Cleo in the trip", "Block Cleo")
        assertFalse(has("Report Cleo"))
        assertEquals(emptyList(), glowing())
        server.answer("DELETE $cleo/reports", 200, clean)
        tripIs(clean)
        press("Keep Cleo in the trip")
        assertNull(planner.sheet)
        assertFalse(has("Look") || has("Reported", substring = true))
    }

    @Test
    fun removingClosesTheInvite() = with(Screens(compose)) {
        val trip = RecordedServer.recorded("trip")
        showAsAna(trip)
        press("More about Cleo")
        press("Remove Cleo from the trip")
        shows("Remove Cleo from the trip?", "Cleo's name and place on the map are deleted. The link lets nobody new in until you open it again.", "Keep Cleo")
        assertEquals(emptyList(), glowing())
        server.offline = true
        press("Remove Cleo")
        shows("Remove Cleo from the trip?", "That didn't work. You seem to be offline.")
        server.offline = false
        server.answer("DELETE $cleo", 200, trip.withoutCleo())
        tripIs(trip.withoutCleo())
        press("Remove Cleo")
        assertNull(planner.sheet)
        shows("Cleo is out of the trip.", "2 people")
        scrollTo("Let people join again")
        shows("The link lets nobody new in.")
        assertFalse(has("Invite more people"))
    }

    @Test
    fun theInviteOpensAgain() = with(Screens(compose)) {
        val closed = RecordedServer.recorded("trip").withoutCleo()
        showAsAna(closed)
        val open = closed.replace("\"inviteOpen\": false", "\"inviteOpen\": true")
        tripIs(open)
        press("Let people join again")
        assertEquals("""{"inviteOpen":true}""", server.bodies["PATCH /v1/trips/$TRIP"])
        shows("The link lets people in again.", "Invite more people")
        assertFalse(has("The link lets nobody new in."))
    }

    /** They cannot open it, so nothing tells them that it is closed. */
    @Test
    fun aClosedInviteIsNotOfferedToTheOthers() = with(Screens(compose)) {
        val _ = showAsBen { withoutCleo() }
        shows("2 people")
        for (gone in listOf("Invite more people", "The link lets nobody new in.", "Let people join again")) assertFalse(has(gone), gone)
    }

    /** With nobody else in it, sending the invite is not the next thing to do as long as it lets nobody in. */
    @Test
    fun aHostWhoIsAloneBehindAClosedInviteOpensItFirst() = with(Screens(compose)) {
        showAsAna(RecordedServer.tripOfOne().replace("\"youAreHost\"", "\"inviteOpen\": false, \"youAreHost\""))
        shows("1 person", "The link lets nobody new in.", "Let people join again")
        assertFalse(has("Send the invite"))
    }

    @Test
    fun whoWasRemovedIsToldSo() = with(Screens(compose)) {
        val _ = showAsBen()
        press("More about Cleo")
        server.answer("GET /v1/trips/$TRIP", 404, """{"error":{"code":"not_a_member","message":"You are not part of this trip."}}""")
        settle(6_000)
        assertNull(planner.sheet)
        shows("You're not in this trip any more", "Your name and your place on the map are deleted.")
        assertEquals(listOf("Plan a day of my own"), glowing())
        press("Plan a day of my own")
        shows("What do you feel like doing?")
    }

    @Test
    fun aReportedDayIsTakenOffOrKept() {
        with(Screens(compose)) {
            val clean = RecordedServer.recorded("trip")
            showAsAna(clean.aboutTheDay("\"reports\": [\"unkind\"]"))
            shows("Somebody reported the day.")
            scrollTo("Keep it")
            shows("This day was reported: unkind or threatening.", "Take this day off the trip")
            server.answer("DELETE /v1/trips/$TRIP/plan/reports", 200, clean)
            tripIs(clean)
            press("Keep it")
            assertFalse(has("This day was reported", substring = true) || has("Look"))
            assertNotNull(app.trips.plan)
        }
    }

    @Test
    fun theDayOfSomebodyElseCanBeReported() = with(Screens(compose)) {
        val seen = showAsBen()
        scrollTo("Leave the trip")
        assertInOrder("Report this day", "Leave the trip")
        press("Report this day")
        shows("What is wrong with this day?", "Ana sees this, but not who sent it.")
        assertFalse(has("Nobody knows this person"))
        assertEquals(emptyList(), glowing())
        server.answer("POST /v1/trips/$TRIP/plan/reports", 200, seen)
        press("Something else")
        assertEquals("""{"reason":"other"}""", server.bodies["POST /v1/trips/$TRIP/plan/reports"])
        assertNull(planner.sheet)
        shows("Ana sees this now.")
        assertFalse(has("Block", substring = true))
    }

    /** The Terms are in the app, and what was typed is still there after reading them. */
    @Test
    fun theTermsAreAgreedToBeforeAName() = with(Screens(compose, signedIn = true)) {
        fun readsTheTerms(line: String, name: String) {
            shows(line)
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.onNode(hasSetTextAction()).performTextInput(name)
            compose.onNodeWithText(line).performFirstLinkClick()
            settle()
            assertEquals(LegalPage.Terms, page)
            press("Back to Odyssey")
            shows(line, name)
        }
        show()
        server.answer("GET /v1/trips", 200, """{"trips":[]}""")
        tap("https://odyssey.eugenebednik.com/t/$TRIP")
        assertEquals(listOf("Agree and join"), glowing())
        readsTheTerms("By joining you agree to the Terms: be kind, and use a name the others know.", "Ben")
        app.back()
        settle()
        planDay()
        planner.openSheet(Sheet.TripName)
        settle()
        assertEquals(listOf("Agree and start the trip"), glowing())
        readsTheTerms("By starting it you agree to the Terms: be kind, and use a name the others know.", "Not this one")
        // Closed is closed: next time it begins as new.
        press("Close")
        planner.openSheet(Sheet.TripName)
        settle()
        assertFalse(has("Not this one"))
        readsTheTerms("By starting it you agree to the Terms: be kind, and use a name the others know.", "Museums with Ben")
        press("Agree and start the trip")
        assertTrue("\"name\":\"Museums with Ben\"" in server.bodies.getValue("POST /v1/trips"))
    }

    // endregion
}
