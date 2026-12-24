package com.eugenebednik.odyssey.core

import java.time.Instant
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest

// The place, searching, the time and picking. Twin of web/tests/unit/planner.test.ts and
// OdysseyKit's PlannerModelTests: the same cases under the same names. The day is in
// PlannerDayTest, the way back in PlannerTrailTest, and what is kept in DayStoreTest.
class PlannerModelTest {
    private fun tooMany(retryAfter: Int) = ApiError("rate_limited", 429, "Too many requests.", retryAfter = retryAfter)

    // region The place

    @Test
    fun aFirstRequestWaitsForThePlace() = runTest {
        val t = Phone(this)
        assertTrue(t.planner.say("  museums "))
        assertEquals(Screen.Where, t.planner.screen)
        assertEquals("museums", t.planner.pendingWords)
        assertTrue(t.api.search.asked.isEmpty())

        t.planner.setPlace(SOHO)
        t.settle()
        assertEquals(
            listOf(
                VenueSearchRequest(
                    SearchLocation(SOHO.lat, SOHO.lng, "SoHo · New York"), "${DATE}T12:40", Radius(1.85, DistanceUnit.Km), "museums",
                    timeFormat = TimeFormat.H12,
                ),
            ),
            t.api.search.asked,
        )
        assertEquals(Screen.Pick, t.planner.screen)
        assertNull(t.planner.pendingWords)
    }

    @Test
    fun `nothing said is nothing to do`() = runTest {
        val t = Phone(this)
        assertFalse(t.planner.say("   "))
        assertEquals(Screen.Say, t.planner.screen)
        assertEquals(listOf("say"), t.steps)
    }

    @Test
    fun permissionAlreadyGivenSkipsWhere() = runTest {
        val t = Phone(this, PermissionState.Granted)
        t.planner.say("museums")
        // On the way already, with "Stop" to press, before anybody knows where that is.
        assertEquals(Screen.Pick, t.planner.screen)
        assertTrue(t.planner.searching)
        assertEquals(Locating.Finding, t.planner.locating)
        assertEquals("museums", t.planner.wordsOnScreen)
        assertEquals("near you", t.planner.nearText)
        assertEquals(Bar(BarKind.Stop, "Stop", glows = true), t.planner.bar)
        t.settle()
        assertEquals(1, t.location.fix.asked.size)
        assertEquals(1, t.api.search.asked.size)
        assertEquals(3, t.planner.shown?.venues?.size)
    }

    @Test
    fun `a phone that cannot find itself on the way asks where`() = runTest {
        val t = Phone(this, PermissionState.Granted)
        t.location.fix.failsOnce(LocationError.Unavailable)
        t.planner.say("museums")
        t.settle()
        assertEquals(Screen.Where, t.planner.screen)
        assertEquals("I couldn't find where you are. Type a place, or try again.", t.planner.placeErrorText)
        assertEquals(listOf("say", "where"), t.steps)
        assertTrue(t.planner.back())
        assertEquals(Screen.Say, t.planner.screen)
        assertNull(t.planner.pendingWords)
    }

    @Test
    fun theQuestionHasNoDeadline() = runTest {
        val t = Phone(this, PermissionState.Prompt)
        t.location.fix.neverOnce()
        t.planner.say("museums")
        t.planner.useDevice()
        t.advance(60_000)
        assertEquals(Locating.Asking, t.planner.locating)
        assertNull(t.planner.placeError)

        t.planner.permissionChanged(PermissionState.Granted)
        assertEquals(Locating.Finding, t.planner.locating)
        t.advance(PlannerModel.FIX_DEADLINE_MS - 1)
        assertEquals(Locating.Finding, t.planner.locating)
        t.advance(1)
        assertEquals(Locating.No, t.planner.locating)
        assertEquals(PlaceError(PlaceError.Kind.NoFix), t.planner.placeError)
        // "Try again" asks the phone again, and the words are still waiting.
        t.planner.retry()
        t.settle()
        assertEquals("museums", t.planner.wordsOnScreen)
        assertNotNull(t.planner.shown)
    }

    @Test
    fun aBlockedLocationLeavesOneAction() = runTest {
        val t = Phone(this, PermissionState.Prompt)
        t.location.fix.failsOnce(LocationError.Denied)
        t.planner.say("museums")
        t.planner.useDevice()
        t.settle()
        assertTrue(t.planner.locationBlocked)
        assertEquals(Locating.No, t.planner.locating)
        // Typing is the one thing left; it is not an error, and the words are kept.
        assertNull(t.planner.placeError)
        assertEquals("museums", t.planner.pendingWords)

        // Allowed in the phone's settings after all: it carries on by itself.
        t.planner.permissionChanged(PermissionState.Granted)
        assertFalse(t.planner.locationBlocked)
        t.settle()
        assertEquals(Screen.Pick, t.planner.screen)
        assertEquals(1, t.api.search.asked.size)
    }

    @Test
    fun `a location blocked from the start is not asked for`() = runTest {
        val t = Phone(this, PermissionState.Denied)
        t.planner.say("museums")
        assertEquals(Screen.Where, t.planner.screen)
        assertTrue(t.planner.locationBlocked)
        assertTrue(t.location.fix.asked.isEmpty())
    }

    @Test
    fun `typing instead stops waiting and a later fix is ignored`() = runTest {
        val t = Phone(this)
        val fix = t.location.fix.later()
        t.planner.say("museums")
        t.planner.useDevice()
        t.settle()
        t.planner.stopFinding()
        fix.complete(HERE)
        t.settle()
        assertNull(t.planner.place)
        assertEquals(Screen.Where, t.planner.screen)
    }

    @Test
    fun aLateNameChangesOnlyTheLabel() = runTest {
        val t = Phone(this, PermissionState.Granted)
        val name = t.api.reverse.later()
        t.planner.say("museums")
        t.settle()
        // The search did not wait, and coordinates are not a name to send to a language model.
        assertEquals(SearchLocation(SOHO.lat, SOHO.lng), t.api.search.asked[0].location)
        assertEquals("Near you", t.planner.whereText)
        t.pick(ART, DESIGN)
        t.planner.openDay()
        t.settle()
        val venues = t.planner.shown!!.venues
        val picks = t.planner.picks
        val day = t.planner.day
        assertEquals("Leave at 12:40${S}PM", t.planner.dayTexts!!.leave)

        name.complete(SOHO)
        t.settle()
        assertEquals("SoHo", t.planner.whereText)
        assertEquals("Leave SoHo at 12:40${S}PM", t.planner.dayTexts!!.leave)
        assertSame(venues, t.planner.shown!!.venues)
        assertSame(picks, t.planner.picks)
        assertSame(day, t.planner.day)
        assertFalse(t.planner.dayChanged)
        assertEquals(1, t.api.search.asked.size)
        assertEquals(HERE, t.planner.place?.coordinate)
    }

    @Test
    fun severalPlacesAreAsked() = runTest {
        val t = Phone(this)
        t.planner.say("museums")
        t.planner.typePlace(" Springfield ")
        t.settle()
        assertEquals(
            listOf("Illinois, United States", "Missouri, United States", "Massachusetts, United States"),
            t.planner.choices?.map { it.detail },
        )
        assertEquals("Springfield", t.planner.typed)
        assertTrue(t.api.search.asked.isEmpty())

        // Choosing one searches by itself.
        t.planner.setPlace(t.planner.choices!![1])
        t.settle()
        assertNull(t.planner.choices)
        assertEquals("museums", t.api.search.asked[0].query)
        assertEquals(37.209, t.api.search.asked[0].location.lat)
    }

    @Test
    fun onePlaceIsNot() = runTest {
        val t = Phone(this)
        t.planner.say("museums")
        t.planner.typePlace("SoHo")
        t.settle()
        assertNull(t.planner.choices)
        assertEquals(PlaceSource.Typed, t.planner.placeSource)
        assertEquals(1, t.api.search.asked.size)
    }

    @Test
    fun `not there nothing typed and no connection are three things`() = runTest {
        val t = Phone(this)
        t.planner.say("museums")
        t.planner.typePlace("Atlantis")
        t.settle()
        assertEquals("I can't find \"Atlantis\". Check the spelling, or add the country.", t.planner.placeErrorText)
        t.planner.typePlace("  ")
        assertEquals("Type a city, an area or an address first.", t.planner.placeErrorText)
        t.api.searchLocations.failsOnce(offline())
        t.planner.typePlace("SoHo")
        t.settle()
        assertEquals("I couldn't look for \"SoHo\". You seem to be offline.", t.planner.placeErrorText)
        t.planner.retry()
        t.settle()
        assertNull(t.planner.placeErrorText)
        assertEquals(Screen.Pick, t.planner.screen)
    }

    @Test
    fun `allowed already the twelve seconds begin at once`() = runTest {
        val t = Phone(this, PermissionState.Granted)
        t.location.fix.neverOnce()
        t.planner.say("museums")
        t.advance(PlannerModel.FIX_DEADLINE_MS)
        assertEquals(Screen.Where, t.planner.screen)
        assertEquals(PlaceError.Kind.NoFix, t.planner.placeError?.kind)
    }

    @Test
    fun `blocked means no waiting and no second question`() = runTest {
        val t = Phone(this, PermissionState.Prompt)
        t.location.fix.neverOnce()
        t.planner.say("museums")
        t.planner.useDevice()
        t.planner.useDevice()
        assertEquals(1, t.location.fix.asked.size)
        t.planner.permissionChanged(PermissionState.Denied)
        assertEquals(Locating.No to true, t.planner.locating to t.planner.locationBlocked)
        t.planner.useDevice()
        assertEquals(1, t.location.fix.asked.size)
        assertEquals(Locating.No, t.planner.locating)
    }

    @Test
    fun `stop while finding and a refusal after it change nothing more`() = runTest {
        val t = Phone(this)
        val fix = t.location.fix.later()
        t.planner.say("museums")
        t.planner.useDevice()
        t.settle()
        t.planner.stop()
        assertEquals(Locating.No, t.planner.locating)
        fix.completeExceptionally(LocationError.Denied)
        t.settle()
        assertFalse(t.planner.locationBlocked)
        assertEquals(Screen.Where, t.planner.screen)
    }

    @Test
    fun `only the last place typed counts`() = runTest {
        val t = Phone(this)
        t.planner.say("museums")
        for (found in listOf(true, false)) {
            val slow = t.api.searchLocations.later()
            t.planner.typePlace("Paris")
            t.settle()
            assertTrue(t.planner.placeBusy)
            t.planner.typePlace("Springfield")
            t.settle()
            if (found) slow.complete(listOf(LISBON)) else slow.completeExceptionally(offline())
            t.settle()
            assertNull(t.planner.place)
            assertNull(t.planner.placeErrorText)
            assertEquals(3, t.planner.choices?.size)
        }
        t.planner.typeAnother()
        assertNull(t.planner.choices)
    }

    @Test
    fun `what went wrong in the form is gone when it is opened again`() = runTest {
        val t = Phone(this).withList()
        t.planner.openSheet(Sheet.Where)
        t.planner.typePlace("Atlantis")
        t.settle()
        assertNotNull(t.planner.placeErrorText)
        t.planner.closeSheet()
        t.planner.openSheet(Sheet.Where)
        assertNull(t.planner.placeErrorText)
    }

    @Test
    fun `knows a name from coordinates, and writes it short and long`() {
        val unnamed = LocationResult("40.7233, -74.0000", lat = 40.7233, lng = -74.0)
        assertTrue(unnamed.isUnnamed)
        assertFalse(SOHO.isUnnamed)
        assertEquals("SoHo" to "SoHo, New York", SOHO.shortName to SOHO.longName)
        assertEquals(null to null, unnamed.shortName to unnamed.longName)
        assertEquals("New York", unnamed.copy(city = "New York").shortName)
    }

    // endregion

    // region Searching

    @Test
    fun aSecondSearchKeepsPicksAndDay() = runTest {
        val t = Phone(this).withDay()
        val day = t.planner.day
        val first = t.planner.shown
        t.planner.goTo(Screen.Pick)
        val answer = t.api.search.later()
        t.planner.search("lunch")
        // The old list stays until the new one is there.
        assertTrue(t.planner.searching)
        assertSame(first, t.planner.shown)
        assertEquals("lunch", t.planner.wordsOnScreen)

        answer.complete(makeResponse(LUNCH))
        t.settle()
        assertEquals(LUNCH, t.planner.shown!!.venues)
        assertEquals(listOf(ART.name, DESIGN.name, MARKET.name), t.pickNames)
        assertSame(day, t.planner.day)
        assertEquals(listOf(ART, DESIGN), t.planner.earlierPicks)
        assertEquals(listOf("say", "pick1", "day", "pick1", "pick2"), t.steps)
    }

    @Test
    fun aFailedSearchKeepsTheOldList() = runTest {
        val t = Phone(this).withList()
        t.pick(ART, DESIGN, MARKET)
        t.api.search.failsOnce(broken())
        t.planner.search("lunch")
        t.settle()
        assertEquals(Search.State.Failed, t.planner.current?.state)
        assertEquals("museums", t.planner.shown?.words)
        assertEquals(
            Problem(
                "I couldn't look for \"lunch\"",
                "Something went wrong on our side. The places below are from \"museums\", and your 3 places are safe.", boxed = true,
            ),
            t.planner.problem,
        )
        // The bar still works; only one thing glows.
        assertEquals(Bar(BarKind.Plan, "Plan my day · 3 places", glows = false), t.planner.bar)

        t.planner.retry()
        t.settle()
        assertNull(t.planner.problem)
        assertEquals("lunch", t.planner.shown?.words)
        assertTrue(t.planner.bar.glows)
        assertEquals(3, t.pickNames.size)
    }

    @Test
    fun `a first search that fails keeps the words and has one button`() = runTest {
        val t = Phone(this)
        t.api.search.failsOnce(offline())
        t.planner.setPlace(SOHO)
        t.planner.say("museums")
        t.settle()
        assertEquals(Problem("I couldn't look for that", "You seem to be offline. Your words are still here.", boxed = false), t.planner.problem)
        assertEquals(Bar(BarKind.Retry, "Try again", glows = true), t.planner.bar)
        t.planner.retry()
        t.settle()
        assertEquals("museums", t.planner.shown?.words)
        assertEquals(listOf("say", "pick2"), t.steps)
    }

    @Test
    fun `taking too long is said as that`() = runTest {
        val t = Phone(this).withList()
        t.api.search.failsOnce(ApiError(ApiError.TIMEOUT))
        t.planner.search("lunch")
        t.settle()
        assertEquals("It took too long. The places below are from \"museums\".", t.planner.problem!!.text)
    }

    @Test
    fun `too many searches says how long and does not ask before`() = runTest {
        val t = Phone(this).withList()
        t.api.search.failsOnce(tooMany(2))
        t.planner.search("lunch")
        t.settle()
        assertEquals(2, t.planner.retryIn)
        assertTrue("That was a lot of searches in a minute. You can try again in 2 seconds." in t.planner.problem!!.text)
        t.planner.retry()
        assertEquals(2, t.api.search.asked.size)
        t.pass(0.02)
        assertEquals(1, t.planner.retryIn)
        t.pass(0.02)
        assertEquals(0, t.planner.retryIn)
        t.planner.retry()
        t.settle()
        assertEquals("lunch", t.planner.shown?.words)
    }

    @Test
    fun aStoppedSearchLeavesNoTrace() = runTest {
        val t = Phone(this).withList()
        val searches = t.planner.searches
        val shown = t.planner.shown
        val reach = t.planner.reach
        var stopped = false
        t.api.search.once {
            try {
                awaitCancellation()
            } finally {
                stopped = true
            }
        }
        t.planner.openSheet(Sheet.Reach)
        t.planner.setReach(Reach(TravelMode.Drive, 20))
        t.settle()
        assertTrue(t.planner.searching)
        t.planner.stop()
        t.settle()
        assertTrue(stopped)
        assertFalse(t.planner.searching)
        assertEquals(searches, t.planner.searches)
        assertEquals(shown, t.planner.shown)
        assertEquals(reach, t.planner.reach)
        assertEquals(reach, t.prefs.saved.reach)
        assertNull(t.planner.message)
        assertEquals(listOf("say", "pick1"), t.steps)
    }

    @Test
    fun `stopping the first search goes back to the question`() = runTest {
        val t = Phone(this)
        t.planner.setPlace(SOHO)
        t.api.search.neverOnce()
        t.planner.say("museums")
        t.settle()
        t.planner.stop()
        assertEquals(Screen.Say, t.planner.screen)
        assertTrue(t.planner.searches.isEmpty())
        assertEquals("museums", t.planner.fieldWords)
        assertFalse(t.planner.back())
    }

    @Test
    fun sameWordsAskNothing() = runTest {
        val t = Phone(this).withList()
        t.planner.search(" Museums ")
        t.settle()
        assertEquals(1, t.api.search.asked.size)
        assertEquals("These are the places for those words.", t.planner.message?.text)
        // With another distance it is another question, asked once.
        t.planner.setReach(Reach(TravelMode.Walk, 45))
        t.settle()
        assertEquals(2, t.api.search.asked.size)
        assertEquals("museums" to Radius(2.8, DistanceUnit.Km), t.api.search.asked.last().let { it.query to it.radius })
    }

    @Test
    fun `the same words from 'Say it' show the list that is there`() = runTest {
        val t = Phone(this).withList()
        t.planner.goTo(Screen.Say)
        t.planner.say("museums")
        assertEquals(Screen.Pick, t.planner.screen)
        assertEquals(1, t.api.search.asked.size)
        assertEquals(listOf("say", "pick1", "say", "pick1"), t.steps)
    }

    @Test
    fun `the same distance or the same way again asks nothing`() = runTest {
        val t = Phone(this).withDay()
        t.planner.openSheet(Sheet.Mode)
        t.planner.setDayMode(TravelMode.Walk)
        t.settle()
        t.planner.goTo(Screen.Pick)
        t.planner.openSheet(Sheet.Reach)
        t.planner.setReach(Reach(TravelMode.Walk, 30))
        t.settle()
        assertNull(t.planner.sheet)
        assertEquals(1 to 1, t.api.search.asked.size to t.api.plan.asked.size)
    }

    @Test
    fun `the same words under a failed search bring the list back without asking`() = runTest {
        val t = Phone(this).withList()
        t.api.search.failsOnce(broken())
        t.planner.search("lunch")
        t.settle()
        t.planner.search("museums")
        assertEquals(2, t.api.search.asked.size)
        assertNull(t.planner.problem)
        assertSame(t.planner.current, t.planner.shown)
    }

    @Test
    fun wideningAsksOnceAndReplaces() = runTest {
        val t = Phone(this).withList("nothing")
        assertEquals(Search.State.Empty, t.planner.current?.state)
        assertNull(t.planner.problem)
        assertEquals(Bar(BarKind.Widen, "Look within a 45 min walk", glows = true), t.planner.bar)
        val asked = mutableListOf<String>()
        while (t.planner.bar.kind == BarKind.Widen) {
            val calls = t.api.search.asked.size
            t.planner.widen()
            asked += t.planner.howFarText
            t.settle()
            assertEquals(calls + 1, t.api.search.asked.size)
            assertEquals("nothing", t.planner.current?.words)
        }
        assertEquals(listOf("45 min walk", "60 min walk", "20 min drive", "40 min drive", "60 min drive"), asked)
        assertEquals(Bar(BarKind.None, "Try other words above, or another place.", glows = false), t.planner.bar)
        // One step back, whatever was tried.
        assertEquals(2, t.steps.size)
        assertEquals(1, t.planner.searches.size)
    }

    @Test
    fun `says so when it takes long`() = runTest {
        val t = Phone(this).withList()
        t.api.search.neverOnce()
        t.planner.search("lunch")
        t.advance(PlannerModel.SLOW_MS - 1)
        assertFalse(t.planner.slow)
        t.advance(1)
        assertTrue(t.planner.slow)
        t.planner.stop()
        assertFalse(t.planner.slow)
        // An answer ends it too, a list as well as a day.
        t.planner.search("lunch")
        t.settle()
        t.pick(ART, DESIGN)
        t.planner.openDay()
        t.settle()
        t.advance(2 * PlannerModel.SLOW_MS)
        assertFalse(t.planner.slow)
    }

    @Test
    fun `a list with something on it is not widened`() = runTest {
        val t = Phone(this).withList()
        t.planner.widen()
        t.settle()
        assertEquals(1, t.api.search.asked.size)
        assertEquals("30 min walk", t.planner.howFarText)
    }

    @Test
    fun `counts each search from its own beginning`() = runTest {
        val t = Phone(this).withList()
        val first = t.api.search.later()
        t.planner.search("parks")
        t.advance(PlannerModel.SLOW_MS - 1000)
        t.api.search.neverOnce()
        t.planner.search("lunch")
        t.advance(2000)
        assertFalse(t.planner.slow)
        // The first one ends; the second still takes long.
        first.complete(makeResponse(listOf(PARK)))
        t.advance(PlannerModel.SLOW_MS)
        assertTrue(t.planner.slow)
    }

    @Test
    fun `shows reckoned times at once and routed ones when they come`() = runTest {
        val t = Phone(this)
        val times = t.api.travel.later()
        t.planner.setPlace(SOHO)
        t.planner.say("museums")
        t.settle()
        fun art() = t.planner.rows.first { it.venue.id == ART.id }
        assertEquals("11 min walk", art().way)
        times.complete(TravelTimesResponse(TravelMode.Walk, "google", listOf(TravelTime(ART.id, 9, 700.0, estimated = false))))
        t.settle()
        assertEquals("9 min walk" to "0.4 mi", art().way to art().distance)
    }

    // endregion

    // region Time

    /** Shut on Christmas Eve; an ordinary Monday it is open. */
    private val museum = ART.copy(id = "shut", name = "Shut on the 24th", hours = makeHours().onDates("2026-12-24" to emptyList()))

    @Test
    fun aNewTimeSearchesNothing() = runTest {
        val t = Phone(this)
        t.api.lists["museums"] = listOf(museum, KITCHEN, PARK, DESIGN)
        t.withList()
        assertEquals(listOf(museum.name, DESIGN.name, KITCHEN.name, PARK.name), t.planner.rows.map { it.venue.name })
        t.pick(museum)
        fun calls() = t.api.search.asked.size + t.api.context.asked.size + t.api.travel.asked.size
        val before = calls()

        assertTrue(t.planner.setWhen(atTime("2026-12-24T18:30")))
        t.settle()
        assertEquals(before, calls())
        assertEquals(
            listOf(
                KITCHEN.name to "Open until 12${S}AM", DESIGN.name to "Closes soon, at 8${S}PM", PARK.name to "Hours unknown",
                museum.name to "Closed on Thursday",
            ),
            t.planner.rows.map { it.venue.name to it.statusText },
        )
        // Picked before and shut then: it stays picked, and can be taken out but not added.
        assertEquals(true to false, t.planner.rows.last().let { it.picked to it.canAdd })
        assertEquals("Hours are for tomorrow, 6:30${S}PM.", t.planner.pickNote?.text)
        assertEquals(WhenCell("Tomorrow, 6:30${S}PM", planned = true), t.planner.whenCell)

        // Further away than the dated week: an ordinary Monday.
        t.planner.setWhen(atTime("2027-01-04T12:00"))
        assertEquals("Open until 6${S}PM", t.planner.rows.first { it.venue.id == "shut" }.statusText)
    }

    @Test
    fun `a time that is over is not taken`() = runTest {
        val t = Phone(this).withList()
        assertFalse(t.planner.setWhen(atTime("${DATE}T12:39")))
        assertEquals(When.Now, t.planner.`when`)
        assertTrue(t.planner.setWhen(atTime("${DATE}T12:40")))
    }

    @Test
    fun `a chosen day that is over is now again when something is asked for`() = runTest {
        val t = Phone(this).withList()
        t.planner.setWhen(atTime("2026-12-24T10:00"))
        t.setNow(Instant.parse("2026-12-25T15:00:00Z"))
        t.planner.search("lunch")
        t.settle()
        assertEquals(When.Now, t.planner.`when`)
        assertEquals("2026-12-25T10:00", t.api.search.asked.last().localTime)
    }

    @Test
    fun thePlacesClockDecides() = runTest {
        val t = Phone(this).withList(place = LISBON)
        // The search waited to learn what time it is there.
        assertEquals("${DATE}T17:40", t.api.search.asked[0].localTime)
        assertEquals("Now, 5:40${S}PM", t.planner.whenCell.text)
        assertEquals(PickNote("It's 5:40${S}PM there now. Planning ahead?", "Choose a day"), t.planner.pickNote)
        assertEquals(
            listOf("Closes soon, at 6${S}PM", "Open until 8${S}PM", "Closed since 5${S}PM"),
            t.planner.rows.map { it.statusText },
        )
        t.pass(30)
        assertEquals("Now, 6:10${S}PM", t.planner.whenCell.text)
    }

    @Test
    fun `the list does not shuffle as the clock moves on`() = runTest {
        val t = Phone(this).withList()
        assertEquals(MARITIME.id, t.planner.rows[0].venue.id)
        t.pass(5 * 60)
        assertEquals(MARITIME.id to "Closed since 5${S}PM", t.planner.rows[0].let { it.venue.id to it.statusText })
        t.planner.goTo(Screen.Say)
        t.planner.goTo(Screen.Pick)
        assertEquals(ART.id, t.planner.rows[0].venue.id)
    }

    @Test
    fun `a zone that takes too long is not waited for`() = runTest {
        val t = Phone(this)
        val zone = t.api.context.later()
        t.planner.setPlace(LISBON)
        t.planner.say("museums")
        t.advance(PlannerModel.ZONE_WAIT_MS - 1)
        assertTrue(t.api.search.asked.isEmpty())
        t.advance(1)
        assertEquals("${DATE}T12:40", t.api.search.asked[0].localTime)
        t.pick(ART, DESIGN)
        val venues = t.planner.shown!!.venues
        zone.complete(makeContext(LISBON_ZONE))
        t.settle()
        assertEquals("${DATE}T17:40", t.planner.localNow.localTimeString)
        assertSame(venues, t.planner.shown!!.venues)
        // In order for that time: the maritime museum is shut by then.
        assertEquals(listOf(ART.id, DESIGN.id, MARITIME.id), t.planner.rows.map { it.venue.id })
        assertEquals(2, t.planner.picks.size)
        assertEquals(1, t.api.search.asked.size)
    }

    @Test
    fun aChosenTimeIsNotJudgedByTheWrongClock() = runTest {
        // It is 5:40 PM on this phone, and 12:40 PM where they are looking. The next place is 70 km from there.
        val upstate = LocationResult(lat = 41.35, lng = -74.0, label = "Highlands · New York", city = "Highlands")
        for (answer in listOf("known", "failed", "never")) {
            val t = Phone(this, zone = LISBON_ZONE).withList()
            assertTrue(t.planner.setWhen(atTime("${DATE}T15:00")))
            val zone = t.api.context.later()
            t.planner.setPlace(upstate)
            t.settle()
            // Nor is it refused when it is chosen now.
            assertTrue(t.planner.setWhen(atTime("${DATE}T14:00")), answer)
            assertTrue(t.planner.setWhen(atTime("${DATE}T15:00")), answer)
            t.planner.say("lunch")
            t.advance(400)
            if (answer == "known") zone.complete(makeContext(NEW_YORK))
            if (answer == "failed") zone.completeExceptionally(offline())
            t.advance(PlannerModel.ZONE_WAIT_MS)
            assertEquals(atTime("${DATE}T15:00") to null, t.planner.`when` to t.planner.message, answer)
            assertEquals("${DATE}T15:00", t.api.search.asked.last().localTime, answer)
            // The same for the day.
            t.pick(ART, DESIGN)
            t.planner.openDay()
            t.advance(PlannerModel.ZONE_WAIT_MS)
            assertEquals("${DATE}T15:00" to null, t.lastPlan.localTime to t.planner.message, answer)
        }
        // By the right clock it is over, also when that is not known at first.
        val late = Phone(this, zone = LISBON_ZONE).withList(place = LISBON)
        late.planner.setWhen(atTime("${DATE}T18:00"))
        late.pass(60) // 6:40 PM in Lisbon
        val zone = late.api.context.later()
        late.planner.setPlace(LISBON.copy(lat = 38.0))
        late.planner.say("lunch")
        late.settle()
        zone.complete(makeContext(LISBON_ZONE))
        late.settle()
        assertEquals(When.Now to "6${S}PM has passed, so this is for now.", late.planner.`when` to late.planner.message?.text)
    }

    @Test
    fun `where the phone is needs no zone`() = runTest {
        val device = Phone(this, PermissionState.Granted)
        device.api.context.neverOnce()
        device.planner.say("museums")
        device.settle()
        assertEquals("${DATE}T12:40", device.api.search.asked[0].localTime)
    }

    @Test
    fun `a zone that could not be fetched is asked for again by the next search`() = runTest {
        val t = Phone(this)
        t.api.context.failsOnce(offline())
        t.planner.setPlace(LISBON)
        t.settle()
        assertNull(t.planner.zone)
        t.planner.say("museums")
        t.settle()
        assertEquals(2, t.api.context.asked.size)
        assertEquals("${DATE}T17:40", t.api.search.asked[0].localTime)
    }

    /** The weather can be known where the clock is not. */
    @Test
    fun anEmptyAnswerAboutTheClockIsAskedAgain() = runTest {
        val t = Phone(this)
        t.api.context.once { makeContext(null) }
        t.planner.setPlace(LISBON)
        t.settle()
        assertEquals(null to "46°F and clear.", t.planner.zone to t.planner.weatherLine?.substringBefore(" Dark"))
        t.planner.say("museums")
        t.settle()
        assertEquals(2 to LISBON_ZONE, t.api.context.asked.size to t.planner.zone)
        assertEquals("${DATE}T17:40", t.api.search.asked[0].localTime)

        // Nor does one take the place of a clock that is known: that of a day kept since an earlier launch.
        val before = Phone(this).withDay()
        val again = Phone(this, store = before.store) { context.answer = { makeContext(null) } }
        again.settle()
        assertEquals(1 to NEW_YORK, again.api.context.asked.size to again.planner.zone)
        assertEquals(NEW_YORK, again.planner.dayZone)
    }

    @Test
    fun `without a zone this phone knows its own clock stands in`() = runTest {
        for (zone in listOf(null, "Mars/Olympus_Mons")) {
            val t = Phone(this)
            t.api.context.once { makeContext(zone) }
            t.planner.setPlace(LISBON)
            t.settle()
            assertEquals("${DATE}T12:40", t.planner.localNow.localTimeString)
            assertFalse(t.planner.zoneDiffers)
        }
    }

    @Test
    fun `a day made on the wrong clock is out of date once the zone is known`() = runTest {
        for ((zone, changed) in listOf(LISBON_ZONE to true, "America/Toronto" to false)) {
            val t = Phone(this)
            val answer = t.api.context.later()
            t.planner.setPlace(SOHO)
            t.planner.say("museums")
            t.advance(PlannerModel.ZONE_WAIT_MS)
            t.pick(ART, DESIGN)
            t.planner.openDay()
            t.advance(PlannerModel.ZONE_WAIT_MS)
            assertNotNull(t.planner.day)
            answer.complete(makeContext(zone))
            t.settle()
            assertEquals(changed, t.planner.dayChanged, zone)
            assertEquals(1, t.api.plan.asked.size)
        }
    }

    @Test
    fun `asks for the weather and the clock of a place once`() = runTest {
        val t = Phone(this).withList()
        t.planner.search("lunch")
        t.settle()
        t.planner.back()
        t.planner.goTo(Screen.Say)
        t.settle()
        assertEquals(1, t.api.context.asked.size)
        // Not even by going back and forth between two places.
        t.planner.setPlace(LISBON)
        t.settle()
        t.planner.setPlace(SOHO)
        t.settle()
        assertEquals(NEW_YORK, t.planner.zone)
        assertEquals(2, t.api.context.asked.size)
        assertEquals("46°F and clear. Dark from 4:32${S}PM.", t.planner.weatherLine)
        // It is about today.
        t.planner.setWhen(atTime("2026-12-24T10:00"))
        assertNull(t.planner.weatherLine)
    }

    // endregion

    // region Another place

    /** Straight north of the nearest pick. */
    private fun north(meters: Double): LocationResult {
        val perDegree = Ground.meters(Coordinate(0.0, 0.0), Coordinate(1.0, 0.0))
        return LocationResult(lat = ART.location.lat + meters / perDegree, lng = ART.location.lng, label = "North")
    }

    @Test
    fun aFarPlaceAsksFirst() = runTest {
        val t = Phone(this).withDay()
        t.planner.goTo(Screen.Pick)
        t.planner.openSheet(Sheet.Where)
        fun state() = listOf(t.planner.picks, t.planner.day, t.planner.place, t.planner.searches)
        val before = state()
        t.planner.setPlace(LISBON)
        t.settle()
        assertEquals(Sheet.NewDay, t.planner.sheet)
        assertEquals(LISBON, t.planner.pendingPlace)
        assertEquals(before, state())

        // No: nothing has changed.
        t.planner.keepDay()
        assertNull(t.planner.sheet)
        assertNull(t.planner.pendingPlace)
        assertEquals(before, state())
        assertEquals(1, t.api.search.asked.size)

        // Yes: a new day there, for the same words.
        t.planner.setPlace(LISBON)
        t.planner.startNewDay()
        t.settle()
        assertTrue(t.planner.picks.isEmpty())
        assertNull(t.planner.day)
        assertEquals(LISBON, t.planner.place)
        assertNull(t.planner.sheet)
        assertEquals(listOf("museums" to LISBON), t.planner.searches.map { it.words to it.place })
    }

    @Test
    fun `one hundred kilometres is near and more is far`() = runTest {
        for ((meters, asks) in listOf(99_990.0 to false, 101_000.0 to true)) {
            val t = Phone(this).withList()
            t.pick(ART)
            t.planner.setPlace(north(meters))
            assertEquals(asks, t.planner.pendingPlace != null)
            assertEquals(listOf(ART.name), t.pickNames)
        }
    }

    @Test
    fun `whoever has travelled on and keeps their day stays with its area`() = runTest {
        val t = Phone(this, PermissionState.Granted)
        t.planner.say("museums")
        t.settle()
        t.pick(ART)
        t.location.moveTo(LISBON.coordinate)
        t.planner.search("lunch")
        assertEquals(LISBON.coordinate, t.planner.pendingPlace?.coordinate)
        t.planner.keepDay()
        assertEquals(PlaceSource.Typed, t.planner.placeSource)
        assertTrue(t.location.watches.isEmpty())
        // Asked once: from here on the search is about that area.
        t.planner.search("lunch")
        t.settle()
        assertNull(t.planner.pendingPlace)
        assertEquals("lunch", t.planner.shown?.words)
    }

    @Test
    fun `without picks there is no question`() = runTest {
        val t = Phone(this).withList()
        t.planner.setPlace(LISBON)
        // The list of the other city is no stand-in while this one is looked for.
        assertNull(t.planner.shown)
        t.settle()
        assertNull(t.planner.pendingPlace)
        assertEquals("museums" to LISBON.label, t.api.search.asked.last().let { it.query to it.location.label })
    }

    @Test
    fun `a place nearby keeps the picks and searches the same words there`() = runTest {
        val t = Phone(this).withDay()
        t.planner.goTo(Screen.Pick)
        t.planner.openSheet(Sheet.Where)
        t.planner.setPlace(north(2_000.0))
        t.settle()
        assertEquals(3, t.planner.picks.size)
        assertEquals("museums", t.api.search.asked.last().query)
        assertEquals(BarKind.Update to "Update my day · 3 places", t.planner.bar.let { it.kind to it.text })
    }

    // endregion

    // region Picking

    @Test
    fun picksFromTwoSearchesArePlannedTogether() = runTest {
        val t = Phone(this).withList()
        t.pick(ART)
        t.planner.search("lunch")
        t.settle()
        t.pick(MARKET)
        assertEquals(listOf(ART), t.planner.earlierRows.map { it.venue })
        t.planner.openDay()
        t.settle()
        fun stop(venue: Venue, window: HoursWindow) = PlanRequestStop(
            venue.id, venue.name, venue.kind, venue.location.lat, venue.location.lng, PlanStopHours(HoursStatus.Open, alwaysOpen = false, listOf(window)),
            address = venue.address, knownFor = venue.knownFor, tryThis = venue.tryThis,
        )
        assertEquals(
            PlanRequest(
                PlanOrigin(SOHO.lat, SOHO.lng, "SoHo · New York"), "${DATE}T12:40", TravelMode.Walk, timeFormat = TimeFormat.H12,
                stops = listOf(stop(ART, window("10:00", "18:00")), stop(MARKET, window("08:00", "20:00"))),
            ),
            t.lastPlan,
        )
    }

    @Test
    fun `a day for another date is asked for with the hours of that date`() = runTest {
        val t = Phone(this).withList()
        val eve = ART.copy(id = "eve", hours = makeHours().onDates("2026-12-24" to listOf(window("10:00", "14:00"))))
        t.pick(eve, PARK)
        t.planner.setWhen(atTime("2026-12-24T09:00"))
        t.planner.openDay()
        t.settle()
        assertEquals(
            listOf(
                PlanStopHours(HoursStatus.Closed, alwaysOpen = false, listOf(window("10:00", "14:00"))),
                PlanStopHours(HoursStatus.Unknown, alwaysOpen = false, emptyList()),
            ),
            t.lastPlan.stops.map { it.hours },
        )
    }

    @Test
    fun aNinthPickIsRefusedWithWords() = runTest {
        val t = Phone(this).withList()
        val many = (0..PlannerModel.MAX_STOPS).map { ART.copy(id = "v$it", name = "Place $it") }
        many.dropLast(1).forEach { t.pick(it) }
        assertNull(t.planner.message)
        t.pick(many.last())
        assertEquals(PlannerModel.MAX_STOPS, t.planner.picks.size)
        assertEquals("A day holds 8 places. Take one out first.", t.planner.message?.text)
        // They are not in the list on screen, so there is a way to them.
        assertEquals("Show my places", t.planner.message?.action?.label)
        t.planner.message!!.action!!.run()
        assertTrue(t.planner.earlierOpen)
        assertNull(t.planner.message)
        // Taking one out needs no question.
        t.pick(many[0])
        assertEquals(PlannerModel.MAX_STOPS - 1, t.planner.picks.size)
    }

    @Test
    fun `a place that is shut then cannot be added`() = runTest {
        val t = Phone(this).withList()
        t.pick(ART.copy(id = "shut", hours = makeHours(emptyList())))
        assertTrue(t.planner.picks.isEmpty())
        // Too few for a day: there is nothing to open yet.
        t.pick(ART)
        t.planner.openDay()
        assertEquals(Screen.Pick, t.planner.screen)
    }

    @Test
    fun `the bar says what is missing, then what comes next`() = runTest {
        val t = Phone(this).withList()
        assertEquals(Bar(BarKind.None, "Add 2 or more places to plan your day.", glows = false), t.planner.bar)
        assertEquals(CanOpen(pick = true, day = false), t.planner.canOpen)
        t.pick(ART)
        assertEquals("1 place added. Add 1 more to plan your day.", t.planner.bar.text)
        assertEquals("City Museum of Art added. 1 place in your day.", t.planner.announcement)
        t.pick(DESIGN)
        assertEquals(Bar(BarKind.Plan, "Plan my day · 2 places", glows = true), t.planner.bar)
        // "Add" of an open row glows instead.
        t.planner.openRow(MARITIME.id)
        assertFalse(t.planner.bar.glows)
        t.planner.openRow(ART.id)
        assertTrue(t.planner.bar.glows)
    }

    @Test
    fun changedPicksMakeUpdate() = runTest {
        val t = Phone(this).withDay(ART, DESIGN)
        t.planner.goTo(Screen.Pick)
        assertEquals(BarKind.Back, t.planner.bar.kind)
        t.pick(MARITIME)
        assertEquals(Bar(BarKind.Update, "Update my day · 3 places", glows = true), t.planner.bar)
        // Out again: it is the day for these places again, whatever the order they were tapped in.
        t.pick(MARITIME)
        assertEquals(Bar(BarKind.Back, "Back to my day", glows = true), t.planner.bar)
        t.pick(ART)
        assertEquals("Update my day · 1 place", t.planner.bar.text)
        t.pick(ART)
        assertEquals(BarKind.Back, t.planner.bar.kind)
    }

    // endregion

    // region The person's own pin

    private fun meters(at: Coordinate, north: Double): Coordinate {
        val perDegree = Ground.meters(Coordinate(0.0, 0.0), Coordinate(1.0, 0.0))
        return Coordinate(at.lat + north / perDegree, at.lng)
    }

    @Test
    fun `follows them without searching again, and ignores jitter`() = runTest {
        val t = Phone(this, PermissionState.Granted)
        t.planner.say("museums")
        t.settle()
        t.location.moveTo(meters(HERE, 10.0))
        assertEquals(HERE, t.planner.here)
        val there = meters(HERE, 200.0)
        t.location.moveTo(there)
        assertEquals(there, t.planner.here)
        // The place is where the search was made, and the day starts there.
        assertEquals(HERE, t.planner.place?.coordinate)
        assertEquals(1, t.api.search.asked.size)
    }

    @Test
    fun `the next search starts from where they are by then`() = runTest {
        val t = Phone(this, PermissionState.Granted)
        t.planner.say("museums")
        t.settle()
        val there = meters(HERE, 900.0)
        t.location.moveTo(there)
        t.planner.search("lunch")
        t.settle()
        assertEquals("lunch" to there, t.api.search.asked.last().let { it.query to Coordinate(it.location.lat, it.location.lng) })
        // Back shows the first list, with the place it was made for.
        t.planner.back()
        assertEquals(HERE, t.planner.place?.coordinate)
    }

    @Test
    fun `is not asked for where the location is blocked, and gives up when it is`() = runTest {
        val blocked = Phone(this, PermissionState.Denied)
        blocked.planner.follow()
        assertTrue(blocked.location.watches.isEmpty())
        val t = Phone(this, PermissionState.Granted)
        t.planner.follow()
        t.location.lose(LocationError.Unavailable)
        assertEquals(1, t.location.watches.size)
        t.location.lose(LocationError.Denied)
        assertTrue(t.location.watches.isEmpty())
    }

    @Test
    fun `a typed place is nobody's position`() = runTest {
        val t = Phone(this, PermissionState.Granted)
        t.planner.useDevice()
        t.settle()
        assertEquals(1, t.location.watches.size)
        t.planner.setPlace(LISBON)
        assertTrue(t.location.watches.isEmpty())
    }

    // endregion

    // region Settings

    @Test
    fun `start with what the region uses and keep what the person chose`() = runTest {
        assertEquals(UnitSystem.Imperial, Phone(this, locale = Locale.US).planner.units)
        val lisbon = Phone(this, locale = Locale.forLanguageTag("pt-PT")).planner
        assertEquals(
            listOf(UnitSystem.Metric, TimeFormat.H24, TemperatureUnit.Celsius),
            listOf(lisbon.units, lisbon.timeFormat, lisbon.temperatureUnit),
        )
        assertEquals("30 min walk", lisbon.howFarText)

        val chosen = Prefs(UnitSystem.Metric, TimeFormat.H24, TemperatureUnit.Fahrenheit, Reach(TravelMode.Drive, 40))
        val saved = Phone(this, prefs = chosen)
        assertEquals("40 min drive", saved.planner.howFarText)
        saved.planner.setTimeFormat(TimeFormat.H12)
        assertEquals(chosen.copy(timeFormat = TimeFormat.H12), saved.prefs.saved)
    }

    @Test
    fun `units, clock and temperature only change how things read`() = runTest {
        val t = Phone(this).withDay()
        val day = t.planner.day
        t.planner.setUnits(UnitSystem.Metric)
        t.planner.setTimeFormat(TimeFormat.H24)
        t.planner.setTemperatureUnit(TemperatureUnit.Celsius)
        t.settle()
        assertEquals("3 stops, 40 min walking. 8°C, dark from 16:32.", t.planner.dayTexts!!.summary)
        assertEquals("12:50 – 13:50" to "10 min walk, 800 m", t.planner.stopRows[0].let { it.time to it.leg?.text })
        assertSame(day, t.planner.day)
        assertEquals(1 to 1, t.api.plan.asked.size to t.api.search.asked.size)
    }

    @Test
    fun `messages go by themselves, except those with something to do`() = runTest {
        val t = Phone(this).withList()
        t.planner.search("museums")
        assertNotNull(t.planner.message)
        t.advance(6_000)
        assertNull(t.planner.message)
        t.pick(ART, DESIGN)
        t.planner.clearDay()
        t.advance(60_000)
        assertNotNull(t.planner.message?.undo)
    }

    // endregion

    // region Taking out, and "Say it"

    @Test
    fun anEarlierPlaceCanBePutBack() = runTest {
        val t = Phone(this).withList()
        t.pick(ART, DESIGN)
        // In the list on screen "Add" is still there, so there is nothing to say.
        t.pick(DESIGN)
        assertNull(t.planner.message)
        t.pick(DESIGN)
        t.planner.say("lunch")
        t.settle()
        t.pick(ART)
        assertEquals(listOf(DESIGN.name), t.pickNames)
        assertEquals("City Museum of Art taken out." to null, t.planner.message?.let { it.text to it.seconds })
        t.planner.undo()
        // At its old place, too.
        assertEquals(listOf(ART.name, DESIGN.name), t.pickNames)
        assertNull(t.planner.message)
    }

    /** Another city is typed: nothing is picked at this moment, so nobody is asked about it. */
    private fun Phone.goToLisbon() {
        planner.openSheet(Sheet.Where)
        planner.typePlace("lisbon")
        settle()
        assertEquals(LISBON to null, planner.place to planner.sheet)
        // Later, the first place is not looked up any more.
        pass(40)
    }

    @Test
    fun undoBringsThePlaceBackToo() = runTest {
        fun phone() = Phone(this, zone = LISBON_ZONE)
        val cleared = phone().withDay()
        cleared.planner.clearDay()
        val takenOut = phone().withList()
        takenOut.pick(ART)
        takenOut.planner.goTo(Screen.Say)
        takenOut.pick(ART)
        // Opened again there is no list to go back to, so an empty day ends on "Say it".
        val emptied = Phone(this, zone = LISBON_ZONE, store = phone().withDay(ART, DESIGN).also { it.settle() }.store, run = 2)
        emptied.planner.removeStop(ART.id)
        emptied.planner.removeStop(DESIGN.id)
        for ((t, picks) in listOf(cleared to 3, takenOut to 1, emptied to 2)) {
            t.settle()
            assertEquals(Screen.Say, t.planner.screen)
            t.goToLisbon()
            // The answer about the clock takes its time.
            t.api.context.neverOnce()
            t.planner.undo()
            t.settle()
            assertEquals(listOf(SOHO, PlaceSource.Typed, NEW_YORK), listOf(t.planner.place, t.planner.placeSource, t.planner.zone))
            assertEquals(picks to false, t.planner.picks.size to t.planner.dayChanged)
            assertEquals(SOHO to picks, t.saved().let { it.place to it.picks.size })
        }
    }

    @Test
    fun `brought back, 'where I am' is not taken for where the phone is now`() = runTest {
        val t = reopened()
        t.planner.clearDay()
        t.goToLisbon()
        t.planner.undo()
        t.settle()
        assertEquals(listOf(HERE, PlaceSource.Device, null), listOf(t.planner.place?.coordinate, t.planner.placeSource, t.planner.here))
        assertTrue(t.location.watches.isEmpty())
        // The next search from there asks the phone first, as after opening it again.
        t.planner.say("lunch")
        t.settle()
        assertEquals(1, t.location.fix.asked.size)
    }

    @Test
    fun `the last place taken out leaves a new start nearby alone`() = runTest {
        val t = Phone(this).withList()
        t.pick(ART)
        t.planner.goTo(Screen.Say)
        t.pick(ART)
        t.planner.setPlace(MIDTOWN)
        t.settle()
        t.planner.undo()
        assertEquals(MIDTOWN to listOf(ART), t.planner.place to t.planner.picks)
    }

    @Test
    fun undoBringsTheTimeAndTheWayToGetAroundBackToo() = runTest {
        val far = Reach(TravelMode.Drive, 20)
        val cleared = Phone(this).withDay()
        cleared.planner.clearDay()
        cleared.planner.setWhen(atTime("2026-12-24T10:00"))
        cleared.planner.setReach(far)
        cleared.planner.undo()
        // How far they want to look is a setting of theirs.
        assertEquals(listOf(When.Now, TravelMode.Walk, far, false), cleared.planner.run { listOf(`when`, mode, reach, dayChanged) })

        val emptied = Phone(this).withDay(ART, DESIGN)
        emptied.planner.removeStop(ART.id)
        emptied.planner.removeStop(DESIGN.id)
        assertEquals(Screen.Pick, emptied.planner.screen)
        emptied.planner.setWhen(atTime("2026-12-24T10:00"))
        emptied.planner.undo()
        assertEquals(listOf(Screen.Day, When.Now, false), emptied.planner.run { listOf(screen, `when`, dayChanged) })
    }

    @Test
    fun theLastPlaceTakesTheOldDayWithIt() = runTest {
        val t = Phone(this).withDay(ART, DESIGN)
        val day = t.planner.day
        t.planner.goTo(Screen.Say)
        t.pick(ART, DESIGN)
        t.settle()
        assertEquals(Triple(0, null, null), Triple(t.planner.picks.size, t.planner.day, t.store.text))
        assertEquals("Museum of Design taken out. Your day is empty.", t.planner.message?.text)
        t.planner.undo()
        assertEquals(listOf(DESIGN.name) to day, t.pickNames to t.planner.day)

        // A new place somewhere else is the first of a new day.
        t.pick(DESIGN)
        t.goToLisbon()
        t.planner.say("museums")
        t.settle()
        t.pick(ART)
        assertNull(t.planner.day)
        assertFalse(t.planner.mainAction is MainAction.Update)
    }

    /** The file of the day before is there until the first list of the new one is. */
    @Test
    fun clearingWorksDuringASearch() = runTest {
        val t = Phone(this).withDay()
        t.settle()
        t.planner.goTo(Screen.Pick)
        t.planner.openSheet(Sheet.Where)
        t.planner.typePlace("lisbon")
        t.settle()
        val list = t.api.search.later()
        t.planner.startNewDay()
        t.settle()
        assertEquals(true to "Dec 24", t.planner.searching to t.planner.keptUntil)
        t.planner.openSheet(Sheet.Menu)
        t.planner.clearDay()
        assertEquals(listOf<Any?>(null, null, null, "Your day is cleared."), listOf(t.store.text, t.planner.keptUntil, t.planner.sheet, t.planner.message?.text))
        // The search goes on.
        list.complete(makeResponse())
        t.settle()
        assertEquals(Triple(false, 3, null), Triple(t.planner.searching, t.planner.rows.size, t.store.text))
    }

    /** Signed out while the clock of the place was still being asked for: where they were is not known any more. */
    @Test
    fun `nothing of a place comes back after signing out`() = runTest {
        val t = Phone(this)
        val slow = t.api.context.later()
        t.planner.setPlace(SOHO)
        t.settle()
        t.planner.forgetDay()
        slow.complete(makeContext())
        t.settle()
        t.planner.setPlace(SOHO)
        t.settle()
        assertEquals(2, t.api.context.asked.size)
    }

    /** That other time never came about. */
    @Test
    fun clearedWhileItIsWorkedOutTheOldDayComesBack() = runTest {
        val t = Phone(this).withDay()
        t.api.plan.neverOnce()
        t.planner.setWhen(atTime("2026-12-24T10:00"))
        t.settle()
        t.planner.clearDay()
        t.planner.undo()
        assertEquals(When.Now to false, t.planner.`when` to t.planner.dayChanged)
    }

    @Test
    fun theFirstStepCanPlanWhatIsPicked() = runTest {
        val t = Phone(this).withList()
        t.pick(ART)
        t.planner.goTo(Screen.Say)
        assertEquals(Bar(BarKind.None, "", glows = false), t.planner.bar)
        t.planner.goTo(Screen.Pick)
        t.pick(DESIGN)
        t.planner.goTo(Screen.Say)
        assertEquals(Bar(BarKind.Plan, "Plan my day · 2 places", glows = true), t.planner.bar)
        // Typing goes on to "Search".
        t.planner.typeWords("lunch")
        assertEquals(BarKind.Plan to false, t.planner.bar.let { it.kind to it.glows })
        assertEquals(listOf(ART.name to true, DESIGN.name to true), t.planner.pickedRows.map { it.venue.name to it.picked })
        t.planner.typeWords("")
        t.planner.openDay()
        t.settle()
        assertEquals(Screen.Day, t.planner.screen)
        t.planner.goTo(Screen.Say)
        assertEquals(Bar(BarKind.Back, "Back to my day", glows = true), t.planner.bar)
        t.pick(ART)
        assertEquals("City Museum of Art taken out.", t.planner.message?.text)
        assertEquals(Bar(BarKind.Update, "Update my day · 1 place", glows = true), t.planner.bar)
    }

    @Test
    fun `what was typed stays and what was emptied stays empty`() = runTest {
        val t = Phone(this).withList()
        t.planner.goTo(Screen.Say)
        assertEquals("museums", t.planner.fieldWords)
        t.planner.typeWords("a quiet caf")
        t.planner.goTo(Screen.Pick)
        t.planner.goTo(Screen.Say)
        assertEquals("a quiet caf", t.planner.fieldWords)
        t.planner.typeWords("")
        assertEquals("", t.planner.fieldWords)
        t.planner.say("lunch")
        t.settle()
        t.planner.goTo(Screen.Say)
        assertEquals("lunch", t.planner.fieldWords)
    }

    @Test
    fun aMessageAboutTheDayStaysOnTheSteps() = runTest {
        val t = Phone(this).withDay()
        t.planner.removeStop(ART.id)
        assertEquals(true, t.planner.message?.own)
        // What the trip says is no part of the day.
        t.planner.tell(Message("You are signed out.", seconds = 6))
        assertEquals(false, t.planner.message?.own)
    }

    // endregion

    // region A new area, and where the person is after a new launch

    @Test
    fun aNewDayElsewhereCanBeUndone() = runTest {
        val t = Phone(this).withDay()
        t.planner.goTo(Screen.Pick)
        val before = listOf(t.planner.day, t.planner.picks, t.planner.place, t.planner.searches)
        t.planner.openSheet(Sheet.Where)
        t.planner.typePlace("lisbon")
        t.settle()
        assertEquals(Sheet.NewDay, t.planner.sheet)
        t.planner.startNewDay()
        t.settle()
        assertEquals("New day in Alfama." to null, t.planner.message?.let { it.text to it.seconds })
        assertEquals(listOf("Alfama", 0, null, 3), listOf(t.planner.whereText, t.planner.picks.size, t.planner.day, t.planner.rows.size))
        t.planner.undo()
        t.settle()
        assertEquals(before, listOf(t.planner.day, t.planner.picks, t.planner.place, t.planner.searches))
        assertEquals(listOf(Screen.Pick, "museums", false), listOf(t.planner.screen, t.planner.wordsOnScreen, t.planner.dayChanged))
        assertEquals("${DATE}T12:40", t.planner.localNow.localTimeString)
        assertEquals(3, t.saved().picks.size)
        t.planner.back()
        t.settle()
        assertEquals(before[0], t.planner.day)
    }

    @Test
    fun aTimeThatHasPassedIsSaidWithANewDayElsewhereToo() = runTest {
        val t = Phone(this).withList()
        t.pick(ART)
        t.planner.setWhen(atTime("${DATE}T13:00"))
        t.pass(45)
        t.planner.openSheet(Sheet.Where)
        t.planner.typePlace("lisbon")
        t.settle()
        t.planner.startNewDay()
        t.settle()
        assertEquals("New day in Alfama. 1${S}PM has passed, so this is for now.", t.planner.message?.text)
        assertEquals(When.Now, t.planner.`when`)
        t.planner.undo()
        assertEquals(atTime("${DATE}T13:00") to 1, t.planner.`when` to t.planner.picks.size)
    }

    @Test
    fun aPassedTimeIsNotSaidAboutTheGroup() = runTest {
        val t = reopened(at = aFewSteps)
        t.planner.setWhen(atTime("${DATE}T13:00"))
        t.pass(45)
        val fix = t.location.fix.later()
        t.planner.say("lunch")
        t.planner.tell(Message("Ben joined the trip.", seconds = 6))
        fix.complete(aFewSteps)
        t.settle()
        // It is about their own day, and stays on the three steps.
        assertEquals("1${S}PM has passed, so this is for now." to true, t.planner.message?.let { it.text to it.own })
    }

    /** Two places picked near the phone, and Odyssey opened again. */
    private fun TestScope.reopened(permission: PermissionState = PermissionState.Granted, at: Coordinate = HERE): Phone {
        val t = Phone(this, PermissionState.Granted)
        t.planner.say("museums")
        t.settle()
        t.pick(ART, DESIGN)
        t.settle()
        val again = Phone(this, permission, store = t.store, run = 2)
        again.settle()
        again.location.fix.answer = { at }
        return again
    }

    private val aWalkAway = Coordinate(SOHO.lat + 0.0081, SOHO.lng)
    private val aFewSteps = Coordinate(HERE.lat + 0.0027, HERE.lng)

    @Test
    fun theFirstSearchAfterAReloadLooksWhereThePersonIs() = runTest {
        val t = reopened(at = aWalkAway)
        assertTrue(t.location.fix.asked.isEmpty())
        t.planner.say("lunch")
        t.settle()
        assertEquals(1, t.location.fix.asked.size)
        assertEquals(aWalkAway, t.api.search.asked.last().location.let { Coordinate(it.lat, it.lng) })
        assertEquals(Search.State.Ok to aWalkAway, t.planner.current!!.let { it.state to it.place.coordinate })
        assertEquals(2, t.planner.picks.size)
        // From then on it is known.
        t.planner.say("museums")
        t.settle()
        assertEquals(1, t.location.fix.asked.size)
    }

    @Test
    fun `a few steps are no new place, and a phone that does not answer holds nobody up`() = runTest {
        val near = reopened(at = aFewSteps)
        near.planner.say("lunch")
        near.settle()
        assertEquals(HERE, near.api.search.asked.last().location.let { Coordinate(it.lat, it.lng) })
        val silent = reopened()
        silent.location.fix.neverOnce()
        silent.planner.say("lunch")
        silent.advance(PlannerModel.FRESH_FIX_MS - 1)
        assertTrue(silent.api.search.asked.isEmpty())
        silent.advance(1)
        assertEquals(1, silent.api.search.asked.size)
    }

    @Test
    fun `another city is asked about, and no list is lost for it`() = runTest {
        val t = reopened(at = LISBON.coordinate)
        t.planner.say("lunch")
        t.settle()
        assertEquals(Sheet.NewDay, t.planner.sheet)
        assertTrue(t.api.search.asked.isEmpty())
        assertEquals("say:newDay", t.steps.last())
        t.planner.keepDay()
        t.settle()
        assertEquals(listOf(Screen.Say, 2, false), listOf(t.planner.screen, t.planner.picks.size, t.planner.searching))
        t.planner.say("lunch")
        t.settle()
        assertEquals(1, t.api.search.asked.size)
    }

    @Test
    fun `without permission nobody is asked`() = runTest {
        val t = reopened(PermissionState.Prompt)
        t.planner.say("lunch")
        t.settle()
        assertTrue(t.location.fix.asked.isEmpty())
        assertEquals(1, t.api.search.asked.size)
        val typed = Phone(this, PermissionState.Granted, store = Phone(this).withDay().store, run = 2)
        typed.planner.say("lunch")
        typed.settle()
        assertTrue(typed.location.fix.asked.isEmpty())
    }

    @Test
    fun afterAReloadTheLocationCanBeUsedAgain() = runTest {
        val t = reopened(at = aWalkAway)
        assertEquals(PlaceSource.Device to null, t.planner.placeSource to t.planner.here)
        t.planner.openSheet(Sheet.Where)
        t.planner.useDevice()
        t.settle()
        assertEquals(aWalkAway to aWalkAway, t.planner.here to t.planner.place?.coordinate)
        assertNull(t.planner.sheet)
    }

    @Test
    fun `a location that is refused at once is asked for again once it is allowed`() = runTest {
        val t = Phone(this, PermissionState.Granted)
        t.location.refusal = LocationError.Denied
        t.planner.useDevice()
        t.settle()
        assertTrue(t.location.watches.isEmpty())
        t.location.refusal = null
        t.planner.permissionChanged(PermissionState.Granted)
        t.planner.follow()
        assertEquals(1, t.location.watches.size)
    }

    // endregion
}
