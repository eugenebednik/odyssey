package com.eugenebednik.odyssey.ui

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import com.eugenebednik.odyssey.RecordedServer
import com.eugenebednik.odyssey.core.PermissionState
import com.eugenebednik.odyssey.core.Screen
import com.eugenebednik.odyssey.core.Sheet
import com.eugenebednik.odyssey.core.TravelMode
import com.eugenebednik.odyssey.core.WallClock
import com.eugenebednik.odyssey.core.When
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlin.test.Test
import kotlinx.coroutines.launch
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A picture of every screen, to look at: upright, on its side, and with words twice as large. Only
 * with `-PscreenPictures=<folder>`; without it there is nothing to do here.
 */
@OptIn(ExperimentalRoborazziApi::class)
@RunWith(ParameterizedRobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class PicturesTest(private val size: String, private val qualifiers: String, private val fontScale: Float) {
    private val folder: String? = System.getProperty("screenPictures")
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(object : ExternalResource() {
        override fun before() {
            assumeTrue("No folder for pictures", folder != null)
            RuntimeEnvironment.setQualifiers(qualifiers)
            RuntimeEnvironment.setFontScale(fontScale)
        }
    }).around(compose)

    private fun picture(name: String) {
        compose.waitForIdle()
        captureScreenRoboImage("$folder/$size/$name.png")
    }

    @Test
    fun theDay() = with(Screens(compose)) {
        show(PermissionState.Prompt)
        picture("01-say")
        app.permissionChanged(PermissionState.Granted)
        search("museums")
        picture("02-pick")
        press("Maritime Museum")
        picture("03-pick-open")
        app.back()
        planner.togglePick(planner.current!!.venues[0])
        settle(300)
        picture("04-pick-one")
        planner.togglePick(planner.current!!.venues[1])
        search("lunch")
        planner.togglePick(planner.current!!.venues[0])
        settle()
        picture("05-pick-three")
        for ((name, sheet) in listOf("where" to Sheet.Where, "when" to Sheet.When, "reach" to Sheet.Reach, "menu" to Sheet.Menu)) {
            planner.openSheet(sheet)
            settle()
            picture("06-sheet-$name")
            if (sheet == Sheet.When) {
                press("Another day or time")
                picture("06-sheet-when-other")
            }
            planner.closeSheet()
            settle()
        }
        planner.openDay()
        settle()
        picture("07-day")
        planner.openStop(planner.day!!.response.stops[1].id)
        settle()
        picture("08-day-edit")
        app.back()
        settle()
        scrollTo("Clear my day")
        picture("09-day-end")
        planner.openSheet(Sheet.Share)
        settle()
        picture("10-share")
        planner.openSheet(Sheet.SignIn)
        settle()
        picture("11-sign-in")
        planner.closeSheet()
        settle()
        planner.openSheet(Sheet.Mode)
        settle()
        picture("12-mode")
    }

    /** What the review of the redesign added. */
    @Test
    fun afterTheReview() = with(Screens(compose)) {
        show()
        search("museums")
        planner.togglePick(planner.current!!.venues[0])
        planner.togglePick(planner.current!!.venues[1])
        planner.goTo(Screen.Say)
        settle()
        picture("70-say-two")
        planner.showEarlier(true)
        settle()
        picture("71-say-two-shown")
        planner.goTo(Screen.Pick)
        planner.setWhen(When.At(WallClock.parse("2026-12-23T23:30")!!))
        settle()
        picture("72-pick-closed")
        planner.togglePick(planner.current!!.venues[0])
        planner.togglePick(planner.current!!.venues[1])
        settle()
        planner.dismissMessage()
        settle()
        picture("73-pick-everything-closed")
        planner.setWhen(When.Now)
        planDay()
        planner.goTo(Screen.Pick)
        planner.openSheet(Sheet.Where)
        settle()
        planner.typePlace("Lisbon")
        settle()
        picture("74-new-day")
    }

    @Test
    fun yesterday() {
        val before = Screens(compose)
        before.app.permissionChanged(PermissionState.Granted)
        before.app.cameOnScreen()
        before.settle()
        before.planDay()
        before.close()
        with(Screens(compose, dayStore = before.dayStore, now = NOW.plusSeconds(20 * 3600))) {
            show()
            picture("75-yesterday")
            planner.goTo(Screen.Say)
            planner.openSheet(Sheet.Where)
            settle()
            picture("76-where-again")
        }
    }

    /** Two stops are over, and then the way to get around changes. */
    @Test
    fun underWay() {
        val before = Screens(compose)
        before.app.permissionChanged(PermissionState.Granted)
        before.app.cameOnScreen()
        before.settle()
        before.planDay()
        before.planner.setOff()
        before.settle()
        before.close()
        with(Screens(compose, dayStore = before.dayStore, now = NOW.plusSeconds(105 * 60))) {
            show()
            picture("82-day-one-done")
            planner.setDayMode(TravelMode.Drive)
            settle(300)
            picture("83-day-left-out")
        }
    }

    @Test
    fun aTripAgain() {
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
            picture("77-day-in-a-trip")
            planner.openSheet(Sheet.Share)
            settle()
            picture("78-share-in-a-trip")
            planner.openSheet(Sheet.Menu)
            settle()
            picture("79-menu-in-a-trip")
            planner.closeSheet()
            scope.launch { app.trips.open(RecordedServer.TRIP) }
            settle()
            picture("80-trip-again")
            planner.openSheet(Sheet.DeleteAccount)
            settle()
            picture("81-delete-account")
        }
    }

    @Test
    fun withoutALocation() = with(Screens(compose)) {
        location.at = null
        show(PermissionState.Denied)
        search("museums")
        picture("20-where-blocked")
        compose.onNode(hasSetTextAction()).performTextInput("Springfield")
        press("Look here")
        picture("21-where-which")
    }

    @Test
    fun whatGoesWrong() = with(Screens(compose)) {
        show()
        server.offline = true
        search("museums")
        picture("22-search-failed")
        server.offline = false
        server.answer("POST /v1/venues/search", 200, """{"intent":{"key":"museums","label":"Museums"},"summary":"Nothing found.","venues":[],"meta":{"radiusMeters":1600,"candidatesChecked":0,"providers":{"llm":"heuristic","places":"mock"}}}""")
        search("museums")
        picture("23-search-empty")
    }

    @Test
    fun aGroupTrip() = with(Screens(compose, signedIn = true)) {
        show()
        planDay()
        planner.openSheet(Sheet.TripName)
        settle()
        picture("30-trip-name")
        press("Agree and start the trip")
        picture("31-trip")
        app.trips.startSharing()
        settle()
        picture("32-trip-on")
        scrollTo("End the trip for everyone")
        picture("33-trip-end")
        planner.openSheet(Sheet.EndTrip)
        settle()
        picture("34-end-trip")
        planner.openSheet(Sheet.Menu)
        settle()
        picture("35-menu-signed-in")
    }

    @Test
    fun somebodyWhoShouldNotBeThere() = with(Screens(compose, signedIn = true)) {
        val reported = RecordedServer.recorded("trip").replace("\"displayName\": \"Cleo\",", "\"displayName\": \"Cleo\", \"reports\": [\"offensive\", \"other\"],")
            .replace("\"setBy\": \"Ana\",", "\"setBy\": \"Ana\", \"reports\": [\"unkind\"],")
        server.answer("GET /v1/trips/${RecordedServer.TRIP}", 200, reported)
        server.answer("POST /v1/trips", 201, reported.trimEnd().removeSuffix("}") + ""","tripToken":"pass-of-ana"}""")
        show()
        scope.launch { app.trips.create("SoHo, Dec 23") }
        settle()
        scope.launch { app.trips.open(RecordedServer.TRIP) }
        settle()
        picture("36-reported")
        scrollTo("Keep it")
        picture("37-reported-day")
        app.openPerson(app.trips.members.last().id)
        settle()
        picture("38-person")
        planner.openSheet(Sheet.RemovePerson)
        settle()
        picture("39-remove-person")
        planner.openSheet(Sheet.Report)
        settle()
        picture("42-report")
        server.answer("GET /v1/trips/${RecordedServer.TRIP}", 404, """{"error":{"code":"not_a_member","message":"You are not part of this trip."}}""")
        settle(6_000)
        picture("43-removed")
    }

    @Test
    fun anInvite() = with(Screens(compose)) {
        show()
        scope.launch { app.trips.open(RecordedServer.TRIP) }
        settle()
        picture("40-invite")
        app.trips.leaveView()
        scope.launch { app.trips.open("K0000000") }
        settle()
        picture("41-invite-dead")
    }

    @Test
    fun aDaySomebodySent() = with(Screens(compose)) {
        show()
        scope.launch { app.links.open(RecordedServer.LINK) }
        settle()
        picture("50-link")
        scope.launch { app.links.open("AAAAAAAAAA") }
        settle()
        picture("51-link-gone")
    }

    @Test
    fun theTexts() = with(Screens(compose)) {
        show()
        for (next in LegalPage.entries) {
            page = next
            settle()
            picture("60-${next.name.lowercase()}")
        }
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}")
        fun sizes() = listOf(
            arrayOf<Any>("upright", "w390dp-h844dp-port-xhdpi", 1f),
            arrayOf<Any>("sideways", "w844dp-h390dp-land-xhdpi", 1f),
            arrayOf<Any>("large", "w390dp-h844dp-port-xhdpi", 2f),
            arrayOf<Any>("tablet", "w1280dp-h800dp-land-mdpi", 1f),
        )
    }
}
