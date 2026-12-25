package com.eugenebednik.odyssey.core

import androidx.compose.runtime.snapshots.Snapshot
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

private const val CODE = "K7M2PQ4T"
private const val PLAN_ID = "K7M2PQ4TXH"

// The planner, the trips and a day from a link as the app has them: one phone, one server, and what
// the wiring alone decides. Twin of web/tests/unit/stores.test.ts.
@OptIn(ExperimentalCoroutinesApi::class)
class AppModelTest {
    private class Bench(
        private val test: TestScope, permission: PermissionState = PermissionState.Granted, val store: MemoryDayStore = MemoryDayStore(),
        val api: FakeServer = FakeServer(), passes: MemoryPasses = MemoryPasses(),
    ) {
        private fun now(): Instant = NOW.plusMillis(test.testScheduler.currentTime)

        val location = FakeLocation()
        val app = AppModel(
            api, location, location, MemoryPreferences(), store, passes, MemoryLeftTrip(), test.backgroundScope, Locale.US, now = ::now,
            deviceZone = { ZoneId.of(NEW_YORK) },
        )
        val planner get() = app.planner
        val links get() = app.links
        val trips get() = app.trips
        val watching: Int get() = location.watches.size

        init {
            app.permissionChanged(permission)
        }

        /** Lets every answer that is ready arrive, and whoever watches the state see it, as Compose does. */
        fun settle() = repeat(3) {
            Snapshot.sendApplyNotifications()
            test.runCurrent()
        }

        fun advance(ms: Long) {
            test.advanceTimeBy(ms)
            settle()
        }

        fun show() {
            app.cameOnScreen()
            settle()
        }

        fun planDay() {
            planner.setPlace(SOHO)
            settle()
            planner.say("museums")
            settle()
            planner.togglePick(ART)
            planner.togglePick(DESIGN)
            planner.openDay()
            settle()
            assertNotNull(planner.day)
        }

        fun open(url: String): Boolean = app.open(url).also { settle() }
    }

    /** The app of somebody who is in a trip already, with the trip on screen. */
    private fun TestScope.inTrip(permission: PermissionState = PermissionState.Granted, trip: Trip = makeTrip(), prepare: FakeTripApi.() -> Unit = {}) =
        Bench(this, permission, api = FakeServer(trips = FakeTripApi(trip).apply(prepare)), passes = MemoryPasses().apply { all[CODE] = "pass-1" }).also {
            it.show()
            it.open("https://odyssey.example/t/$CODE")
            assertEquals(CODE, it.trips.trip?.code)
        }

    // region Opening the app

    @Test
    fun `does nothing before it is on screen`() = runTest {
        val t = Bench(this)
        t.settle()
        assertFalse(t.planner.ready)
        assertTrue(t.api.trips.isUntouched)
        assertEquals(0, t.watching)
    }

    @Test
    fun `asks who is signed in but not for the location and opens no trip`() = runTest {
        val t = Bench(this, api = FakeServer(trips = FakeTripApi(isSignedIn = true)))
        repeat(3) {
            t.show()
            t.app.cameOnScreen()
            t.app.leftScreen()
            t.app.leftScreen()
        }
        t.show()
        assertTrue(t.planner.ready)
        assertEquals(listOf("apple", "google"), t.trips.providers)
        assertEquals(ANA, t.trips.account)
        assertEquals(1 to 1, t.api.trips.me.asked.size to t.api.trips.loadProviders.asked.size)
        assertTrue(t.location.fix.asked.isEmpty())
        assertEquals(0, t.watching)
    }

    @Test
    fun theAccountIsLoadedWhenOdysseyComesBack() = runTest {
        fun offlineAtFirst() = Bench(this, api = FakeServer(trips = FakeTripApi(isSignedIn = true, mine = listOf(makeTrip())))).also {
            it.api.trips.me.failsOnce(offline())
            it.show()
            assertNull(it.trips.account)
            // There is something to sign out of all the same.
            assertTrue(it.trips.isSignedIn)
        }
        val back = offlineAtFirst()
        back.app.leftScreen()
        back.show()
        val menu = offlineAtFirst()
        menu.planner.openSheet(Sheet.Menu)
        menu.settle()
        for (t in listOf(back, menu)) {
            assertEquals(ANA to 1, t.trips.account to t.trips.trips.size)
            assertEquals(2, t.api.trips.me.asked.size)
        }
    }

    @Test
    fun `shows the day this phone kept, without asking for one`() = runTest {
        val before = Bench(this)
        before.show()
        before.planDay()
        val again = Bench(this, store = before.store)
        again.show()
        assertEquals(Screen.Day, again.planner.screen)
        assertEquals(before.planner.day, again.planner.day)
        assertEquals(0, again.api.planning.run { search.asked.size + plan.asked.size + travel.asked.size + searchLocations.asked.size + reverse.asked.size })
    }

    @Test
    fun `the clock goes on while it is seen`() = runTest {
        val t = Bench(this)
        t.show()
        t.advance(30_000)
        assertEquals("12:40", t.planner.localNow.clockText)
        t.advance(30_000)
        assertEquals("12:41", t.planner.localNow.clockText)
        t.app.leftScreen()
        t.advance(5 * 60_000)
        assertEquals("12:41", t.planner.localNow.clockText)
        // Back: right at once.
        t.app.cameOnScreen()
        assertEquals("12:46", t.planner.localNow.clockText)
    }

    // endregion

    // region The pin and the screen

    @Test
    fun `the pin follows the person while it is seen and not a moment longer`() = runTest {
        val t = Bench(this)
        t.show()
        t.planner.useDevice()
        t.settle()
        assertEquals(1, t.watching)
        t.app.leftScreen()
        assertEquals(0, t.watching)
        t.show()
        assertEquals(1, t.watching)
        // A typed place is no reason to follow anybody.
        t.planner.setPlace(SOHO)
        t.settle()
        assertEquals(0, t.watching)
        t.app.leftScreen()
        t.show()
        assertEquals(0, t.watching)
    }

    @Test
    fun `in a trip the pin follows too but only where the location is allowed already`() = runTest {
        val t = inTrip(PermissionState.Prompt)
        assertEquals(0, t.watching)
        t.app.permissionChanged(PermissionState.Granted)
        t.settle()
        assertEquals(1, t.watching)
        // Seeing where you are is not showing it.
        t.location.moveTo(HERE)
        t.advance(TripModel.PING_INTERVAL_MS)
        assertTrue(t.api.trips.putPosition.asked.isEmpty())
    }

    @Test
    fun `the way to the group is asked for as soon as the phone says where it is`() = runTest {
        val stop = TripStop("Market Hall", "Food hall", 40.726276, -73.999308, "13:00", "14:00")
        val t = inTrip(trip = makeTrip().copy(sharedPlan = SharedPlan("SoHo, Dec 23", "Ana", "2026-12-23T16:20:00Z", TripPlan(DATE, TravelMode.Walk, NEW_YORK, stops = listOf(stop)))))
        assertNull(t.trips.card?.way)
        t.location.moveTo(HERE)
        t.settle()
        assertEquals("14 min walk for you.", t.trips.card?.way)
        assertEquals(1, t.api.trips.memberRoute.asked.size)
        assertEquals(HERE, t.api.trips.memberRoute.asked[0][2])
    }

    @Test
    fun `the end is read out, for whoever does not see the switch go`() = runTest {
        val clock = { NOW.plusMillis(testScheduler.currentTime) }
        val trips = FakeTripApi(makeTrip().copy(endsAt = "2026-12-23T18:00:00Z"), now = clock)
        val t = Bench(this, api = FakeServer(trips = trips), passes = MemoryPasses().apply { all[CODE] = "pass-1" })
        t.show()
        t.open("https://odyssey.example/t/$CODE")
        t.advance(20 * 60_000L)
        assertEquals("The trip is over. Nobody is on the map any more.", t.planner.announcement)
    }

    /** "Plan the next day", and "Plan a day of my own" when the trip is over. */
    @Test
    fun `another day is planned on the steps, without the old one when that is done`() = runTest {
        val t = inTrip()
        t.trips.leaveView()
        t.planDay()
        t.open("https://odyssey.example/t/$CODE")
        t.app.planAnotherDay()
        assertFalse(t.trips.viewing)
        assertNotNull(t.planner.day)
        t.open("https://odyssey.example/t/$CODE")
        t.advance(3 * 3_600_000L)
        assertNull(t.planner.nextStop)
        t.app.planAnotherDay()
        assertEquals(listOf(false, null, Screen.Say), listOf(t.trips.viewing, t.planner.day, t.planner.screen))
        assertEquals("Your day is cleared.", t.app.message?.text)
    }

    private fun groupDay(date: String, zone: String? = NEW_YORK) = SharedPlan(
        "A day out", "Ana", "2026-12-23T16:20:00Z",
        TripPlan(date, TravelMode.Walk, zone, stops = listOf(TripStop("Market Hall", "Food hall", 40.726276, -73.999308, "10:00", "11:00"))),
    )

    @Test
    fun theNextDayIsPlannedForTheNextDay() = runTest {
        // 12:40 on the 23rd, and the day of the group was over at 11.
        val long = makeTrip().endingOn("2026-12-28", NEW_YORK)
        val t = inTrip(trip = long.copy(sharedPlan = groupDay(DATE)))
        assertTrue(t.trips.awaitsNextDay)
        t.app.planAnotherDay()
        assertEquals(atTime("2026-12-24T10:00") to Screen.Say, t.planner.`when` to t.planner.screen)
        assertEquals(WhenCell("Tomorrow, 10${S}AM", planned = true), t.planner.whenCell)
        // It is searched for and planned for then, and it can be changed.
        t.planDay()
        assertEquals("2026-12-24T10:00", t.api.planning.search.asked.single().localTime)
        assertEquals("2026-12-24T10:00", t.api.planning.plan.asked.single().localTime)
        assertIs<MainAction.SendToGroup>(t.planner.mainAction)
        // A day of one's own that is still to come stays as it is.
        t.open("https://odyssey.example/t/$CODE")
        t.planner.setWhen(atTime("2026-12-25T11:00"))
        t.settle()
        t.app.planAnotherDay()
        assertEquals(atTime("2026-12-25T11:00"), t.planner.`when`)

        // Yesterday's: the next one is today, and 10 AM has passed.
        val today = inTrip(trip = long.copy(sharedPlan = groupDay("2026-12-22")))
        today.planner.setWhen(atTime("2026-12-26T10:00"))
        today.app.planAnotherDay()
        assertEquals(When.Now, today.planner.`when`)
        // For a day of one's own, and for the first one of the group, nothing is chosen for them.
        val first = inTrip(trip = long)
        first.planner.setWhen(atTime("2026-12-26T10:00"))
        first.app.planAnotherDay()
        assertEquals(atTime("2026-12-26T10:00"), first.planner.`when`)
    }

    // endregion

    // region The clock of a trip

    /** Everything is filled in, so "Agree and start the trip" can be pressed long before anybody knows what time it is there. */
    @Test
    fun startingATripWaitsForTheClockThere() = runTest {
        fun signedIn() = Bench(this, api = FakeServer(trips = FakeTripApi(isSignedIn = true)))
        fun Bench.start(): () -> Boolean? {
            var started: Boolean? = null
            backgroundScope.launch { started = app.startTrip("Lisbon", DATE) }
            settle()
            return { started }
        }
        fun Bench.zones() = api.trips.createTrip.asked.map { it[2] } + api.trips.sharePlan.asked.map { (it[3] as TripPlan).timeZone }

        // Their own day, planned while nobody could say what time it is there.
        for (answered in listOf(true, false)) {
            val t = signedIn()
            t.show()
            val zone = t.api.planning.context.later()
            t.planner.setPlace(LISBON)
            t.planner.say("museums")
            t.advance(PlannerModel.ZONE_WAIT_MS)
            t.planner.togglePick(ART)
            t.planner.togglePick(DESIGN)
            t.planner.openDay()
            t.advance(PlannerModel.ZONE_WAIT_MS)
            assertNotNull(t.planner.day)
            val started = t.start()
            assertEquals(Triple(true, null, emptyList()), Triple(t.app.sendingDay, started(), t.zones()))
            if (answered) zone.complete(makeContext(LISBON_ZONE)) else t.advance(PlannerModel.ZONE_WAIT_MS)
            t.settle()
            // Nobody says: then this phone's clock is the best there is.
            val expected = if (answered) LISBON_ZONE else NEW_YORK
            assertEquals(Triple(false, true, listOf<Any?>(expected, expected)), Triple(t.app.sendingDay, started(), t.zones()))
        }

        // A day that somebody sent. The first question about its clock has failed.
        val link = signedIn()
        link.api.planning.openLink.answer = { PlanLink(PLAN_ID, "Lisbon", "https://odyssey.example/p/$PLAN_ID", "2026-12-23T17:00:00Z", "2027-01-22T17:00:00Z", groupDay(DATE, null).plan) }
        link.show()
        link.api.planning.context.failsOnce(offline())
        link.open("https://odyssey.example/p/$PLAN_ID")
        assertNull(link.links.zone)
        val zone = link.api.planning.context.later()
        val started = link.start()
        assertEquals(true to emptyList(), link.app.sendingDay to link.zones())
        zone.complete(makeContext(LISBON_ZONE))
        link.settle()
        assertEquals(true to listOf<Any?>(LISBON_ZONE, LISBON_ZONE), started() to link.zones())
    }

    @Test
    fun `sending the next day waits for the clock there too`() = runTest {
        val t = inTrip(trip = makeTrip().endingOn("2026-12-28", LISBON_ZONE))
        t.app.planAnotherDay()
        val zone = t.api.planning.context.later()
        t.planner.setPlace(SOHO)
        t.planner.say("museums")
        t.advance(PlannerModel.ZONE_WAIT_MS)
        t.planner.togglePick(ART)
        t.planner.togglePick(DESIGN)
        t.planner.openDay()
        t.advance(PlannerModel.ZONE_WAIT_MS)
        assertIs<MainAction.SendToGroup>(t.planner.mainAction)
        fun send() = backgroundScope.launch { t.app.sendDay(CODE) }.also { t.settle() }
        send()
        // Pressed twice is sent once.
        send()
        assertTrue(t.app.sendingDay && t.api.trips.sharePlan.asked.isEmpty())
        zone.complete(makeContext(NEW_YORK))
        t.settle()
        assertEquals(listOf<String?>(NEW_YORK), t.api.trips.sharePlan.asked.map { (it[3] as TripPlan).timeZone })
        assertFalse(t.app.sendingDay)
    }

    /** "Try again" is about the day and the trip it was said of, whatever is open by then. */
    @Test
    fun tryingAgainSendsTheSameDayToTheSameTrip() = runTest {
        val porto = makeTrip().copy(code = "AAAA2222", name = "Porto")
        fun planned(): Bench {
            val passes = MemoryPasses().apply { all += mapOf(CODE to "pass-1", "AAAA2222" to "pass-porto") }
            val t = Bench(this, api = FakeServer(trips = FakeTripApi(makeTrip()).apply { more["AAAA2222"] = porto }), passes = passes)
            t.show()
            t.open("https://odyssey.example/t/$CODE")
            t.trips.leaveView()
            t.planDay()
            assertIs<MainAction.SendToGroup>(t.planner.mainAction)
            return t
        }
        fun Bench.press() {
            backgroundScope.launch { app.tellGroup() }
            settle()
        }
        fun Bench.sent() = api.trips.sharePlan.asked.map { (it[0] to it[1]) to it[3] }

        val t = planned()
        t.api.trips.sharePlan.failsOnce(offline())
        t.press()
        val day = t.sent().single()
        assertEquals((CODE to "pass-1"), day.first)
        val failed = t.app.message!!
        assertEquals(Triple("You seem to be offline.", null, null), Triple(failed.text, failed.seconds, t.trips.error))
        // A day that somebody sent is on screen by now, and the message is about the own one.
        t.api.planning.openLink.answer = { PlanLink(PLAN_ID, "Lisbon", "https://odyssey.example/p/$PLAN_ID", "2026-12-23T17:00:00Z", "2027-01-22T17:00:00Z", groupDay(DATE).plan) }
        t.open("https://odyssey.example/p/$PLAN_ID")
        assertNull(t.app.message)
        failed.retry!!()
        t.settle()
        assertEquals(listOf(day, day), t.sent())
        t.app.back()
        assertEquals("The group sees this day now.", t.app.message?.text)

        // Another trip is open, or that day is gone: so is the message.
        val leaves: Map<String, Bench.() -> Unit> = mapOf(
            "another trip" to {
                open("https://odyssey.example/t/AAAA2222")
                trips.leaveView()
            },
            "another day" to { planner.clearDay() },
        )
        for ((what, leave) in leaves) {
            val left = planned()
            left.api.trips.sharePlan.failsOnce(offline())
            left.press()
            val message = left.app.message!!
            assertNotNull(message.retry, what)
            left.leave()
            left.settle()
            assertFalse(left.app.message === message, what)
        }

        // The same on the trip's own screen: with another one open there is nothing to try again.
        val own = planned()
        own.open("https://odyssey.example/t/$CODE")
        own.api.trips.sharePlan.failsOnce(offline())
        backgroundScope.launch { own.trips.sharePlan("x", groupDay(DATE).plan, CODE) }
        own.settle()
        assertTrue(own.trips.canRetry)
        own.open("https://odyssey.example/t/AAAA2222")
        assertNull(own.trips.error)

        // Pressed, and another trip opened while the clock at the place is still being asked for.
        val slow = planned()
        slow.planner.clearDay()
        val zone = slow.api.planning.context.later()
        slow.planner.setPlace(LISBON)
        slow.planner.say("museums")
        slow.advance(PlannerModel.ZONE_WAIT_MS)
        slow.planner.togglePick(ART)
        slow.planner.togglePick(DESIGN)
        slow.planner.openDay()
        slow.advance(PlannerModel.ZONE_WAIT_MS)
        slow.press()
        assertEquals(true to emptyList(), slow.app.sendingDay to slow.sent())
        slow.open("https://odyssey.example/t/AAAA2222")
        zone.complete(makeContext(LISBON_ZONE))
        slow.settle()
        assertEquals(listOf<Any?>(CODE to "pass-1"), slow.sent().map { it.first })
        // And that one stays on screen.
        assertEquals("AAAA2222" to true, slow.trips.trip?.code to slow.trips.isOnScreen)
    }

    // endregion

    // region What is shown is never old

    /** The number of people and the last day are those from when the list was loaded: usually from when the trip was started. */
    @Test
    fun theMenuShowsTheTripAsItIs() = runTest {
        val old = makeTrip().endingOn(DATE, NEW_YORK)
        val passes = MemoryPasses().apply { all[CODE] = "pass-host" }
        val t = Bench(this, api = FakeServer(trips = FakeTripApi(old, isSignedIn = true, mine = listOf(old))), passes = passes)
        t.show()
        t.open("https://odyssey.example/t/$CODE")
        t.api.trips.server = old.copy(members = old.members + BEN_MEMBER)
        t.trips.changeLastDay("2026-12-28")
        t.trips.leaveView()
        assertEquals("2026-12-28" to 2, t.trips.trips.single().let { it.lastDay to it.members.size })

        // The others are asked for each time the Menu opens, and also when it was left open.
        val porto = makeTrip().copy(code = "AAAA2222", name = "Porto")
        val asked = t.api.trips.myTrips.asked.size
        t.api.trips.mine = listOf(old, porto)
        t.planner.openSheet(Sheet.Menu)
        t.settle()
        assertEquals(listOf(CODE to "2026-12-28", "AAAA2222" to null), t.trips.trips.map { it.code to it.lastDay })
        t.app.leftScreen()
        t.api.trips.mine = listOf(old, porto.copy(lastDay = "2026-12-30"))
        t.show()
        assertEquals(asked + 2 to "2026-12-30", t.api.trips.myTrips.asked.size to t.trips.trips.last().lastDay)
        // Without a signal the list there was is better than none.
        t.planner.closeSheet()
        t.settle()
        t.api.trips.myTrips.failsOnce(offline())
        t.planner.openSheet(Sheet.Menu)
        t.settle()
        assertEquals(2, t.trips.trips.size)

        // Opened again later, and looked at once. The host has made it longer since: the list is asked for now, so it is newer.
        val next = Bench(this, api = FakeServer(trips = FakeTripApi(old, isSignedIn = true, mine = listOf(old))), passes = passes)
        next.show()
        assertEquals(DATE to CODE, next.trips.trips.single().lastDay to next.trips.running?.code)
        next.api.trips.mine = listOf(old.endingOn("2026-12-28", NEW_YORK))
        next.planner.openSheet(Sheet.Menu)
        next.settle()
        assertEquals("2026-12-28" to "2026-12-28", next.trips.trips.single().lastDay to next.trips.hosted?.lastDay)
        assertEquals(old.endingOn("2026-12-28", NEW_YORK).endsAt, next.trips.opened?.endsAt)
    }

    @Test
    fun theLocationIsNotWatchedForNothing() = runTest {
        val clock = { NOW.plusMillis(testScheduler.currentTime) }
        fun looking(prepare: Bench.() -> Unit) = Bench(
            this, api = FakeServer(trips = FakeTripApi(makeTrip().copy(endsAt = NOW.plusMillis(testScheduler.currentTime + 60_000).toString()), now = clock)),
            passes = MemoryPasses().apply { all[CODE] = "pass-1" },
        ).also {
            it.show()
            it.prepare()
            it.settle()
            it.open("https://odyssey.example/t/$CODE")
            assertEquals(1, it.watching)
        }
        // A typed place needs no location, and neither does a trip whose screen is closed, or that is over.
        val closed = looking { planner.setPlace(SOHO) }
        closed.trips.leaveView()
        closed.settle()
        assertEquals(0, closed.watching)
        val over = looking { planner.setPlace(SOHO) }
        over.advance(60_000)
        assertEquals(true to 0, over.trips.over to over.watching)
        val nowhere = looking { }
        nowhere.trips.leaveView()
        nowhere.settle()
        assertEquals(0, nowhere.watching)
        // A day that starts where they are does.
        val here = looking { planner.useDevice() }
        here.advance(60_000)
        here.trips.leaveView()
        here.settle()
        assertEquals(true to 1, here.trips.over to here.watching)
    }

    // endregion

    // region Sharing and the screen

    @Test
    fun `sharing stops off screen and goes on when it is back if it was turned on here`() = runTest {
        val t = inTrip()
        t.trips.startSharing()
        t.location.moveTo(HERE)
        t.settle()
        assertEquals(SwitchState.On, t.trips.switchState)
        assertEquals(1, t.api.trips.putPosition.asked.size)

        t.app.leftScreen()
        assertFalse(t.trips.sharing)
        assertEquals(0, t.watching)
        t.advance(60_000)
        assertEquals(1, t.api.trips.putPosition.asked.size)

        t.show()
        t.location.moveTo(HERE)
        t.settle()
        assertEquals(SwitchState.On, t.trips.switchState)
        assertEquals(2, t.api.trips.putPosition.asked.size)
    }

    @Test
    fun `the question about the location is not leaving the app`() = runTest {
        val t = inTrip(PermissionState.Prompt)
        t.trips.startSharing()
        t.settle()
        // On screen again, never having been away.
        t.show()
        t.advance(40_000)
        assertEquals(SwitchState.Waiting, t.trips.switchState)
        assertEquals(1, t.watching)
        t.app.permissionChanged(PermissionState.Granted)
        t.location.moveTo(HERE)
        t.settle()
        assertEquals(SwitchState.On, t.trips.switchState)
    }

    @Test
    fun `sharing never starts by itself and what the others see is looked at at once`() = runTest {
        // From before the app was closed.
        val t = inTrip { place(HERE) }
        assertEquals(SwitchState.Old, t.trips.switchState)
        t.app.leftScreen()
        // Too old to be shown by now.
        t.api.trips.goQuiet()
        t.show()
        assertTrue(t.api.trips.putPosition.asked.isEmpty())
        assertEquals(SwitchState.Off, t.trips.switchState)
    }

    @Test
    fun `the host is asked to send a day the group does not have yet, a guest is not`() = runTest {
        val t = inTrip()
        assertEquals(GroupPlan(null), t.planner.groupPlan)
        t.api.trips.server = t.api.trips.server.copy(youAreHost = false)
        t.trips.refresh()
        t.settle()
        assertNull(t.planner.groupPlan)
    }

    @Test
    fun `what a trip has to say is said on the one message strip`() = runTest {
        val t = inTrip()
        t.api.trips.server = t.api.trips.server.copy(members = t.api.trips.server.members + BEN_MEMBER)
        t.advance(TripModel.REFRESH_INTERVAL_MS)
        assertEquals("Ben joined the trip.", t.planner.message?.text)
    }

    // endregion

    // region Signing out

    /** "Somebody reported Ben." is said anywhere; "Look" leads to what can be done about it. */
    @Test
    fun theOrganizerLooksIntoAReport() = runTest {
        fun reported(trip: Trip = makeTrip().copy(members = listOf(ANA_MEMBER, BEN_MEMBER.copy(reports = listOf("offensive"))))) =
            Bench(this, api = FakeServer(trips = FakeTripApi(trip)), passes = MemoryPasses().apply { all[CODE] = "pass-1"; known = listOf(KnownTrip(CODE, "SoHo, Dec 23")) }).also { it.show() }

        val t = reported()
        assertFalse(t.trips.viewing)
        val message = t.app.message!!
        assertEquals("Somebody reported Ben." to "Look", message.text to message.action?.label)
        message.action!!.run()
        t.settle()
        assertEquals(Triple(true, Sheet.Person, "Ben"), Triple(t.trips.isOnScreen, t.planner.sheet, t.app.person?.displayName))
        assertNull(t.app.message)
        // They leave while it is open: then it is about nobody, and there is no sheet for that.
        t.api.trips.server = makeTrip()
        t.advance(5_000)
        assertNull(t.app.person)
        t.planner.closeSheet()
        t.app.openPerson(BEN_MEMBER.id)
        assertNull(t.planner.sheet)

        val day = reported(makeTrip().copy(sharedPlan = groupDay(DATE).copy(reports = listOf("other"))))
        assertEquals("Somebody reported the day.", day.app.message?.text)
        day.app.message!!.action!!.run()
        day.settle()
        assertEquals(true to null, day.trips.isOnScreen to day.planner.sheet)
    }

    @Test
    fun `signing out clears the day on this phone`() = runTest {
        val t = Bench(this, api = FakeServer(trips = FakeTripApi(isSignedIn = true)))
        t.show()
        t.planDay()
        assertTrue(t.trips.isSignedIn)
        assertNotNull(t.store.text)
        t.trips.signOut()
        t.settle()
        assertNull(t.store.text)
        assertEquals(listOf(null, null, 0, Screen.Say), t.planner.run { listOf(day, place, picks.size, screen) })
        assertFalse(t.api.trips.isSignedIn)
    }

    // endregion

    // region Links, back, and the map

    @Test
    fun `a link opens what it is for and the map shows that`() = runTest {
        val t = inTrip()
        assertTrue(t.trips.viewing)
        assertTrue(t.open("odyssey://p/$PLAN_ID"))
        assertEquals(PLAN_ID, t.app.links.openId)
        assertFalse(t.trips.viewing)
        // The trip itself goes on.
        assertEquals(CODE, t.trips.trip?.code)
        assertTrue(t.open("https://odyssey.example/t/$CODE"))
        assertNull(t.app.links.openId)
        assertTrue(t.trips.viewing)
        assertFalse(t.open("https://odyssey.example/privacy"))
        assertTrue(t.trips.viewing)
    }

    @Test
    fun `back takes what lies on top first and a trip goes on`() = runTest {
        val t = inTrip()
        t.trips.leaveView()
        t.planDay()
        t.open("https://odyssey.example/t/$CODE")
        t.planner.openSheet(Sheet.Menu)
        assertTrue(t.app.canGoBack)
        assertTrue(t.app.back())
        assertNull(t.planner.sheet)
        assertTrue(t.trips.viewing)
        assertTrue(t.app.back())
        assertFalse(t.trips.viewing)
        assertEquals(CODE, t.trips.trip?.code)
        assertEquals(Screen.Day, t.planner.screen)
        t.open("https://odyssey.example/p/$PLAN_ID")
        assertTrue(t.app.back())
        assertNull(t.app.links.openId)
        assertTrue(t.app.back())
        assertEquals(Screen.Pick, t.planner.screen)
        assertTrue(t.app.back())
        assertEquals(Screen.Say, t.planner.screen)
        assertFalse(t.app.canGoBack)
        assertFalse(t.app.back())
    }

    @Test
    fun `the map is that of the screen on top`() = runTest {
        val t = inTrip()
        t.location.moveTo(HERE)
        assertEquals(listOf(SceneMark("You", HERE)), t.app.mapScene(compact = true)?.marks)
        // Nothing planned yet, and no place known: no map.
        t.app.back()
        assertNull(t.app.mapScene(compact = true))
        t.planDay()
        assertEquals(2, t.app.mapScene(compact = true)?.pins?.size)
        // A link that leads nowhere shows nothing, not the day behind it.
        t.open("https://odyssey.example/p/$PLAN_ID")
        assertEquals(PlanLinkModel.State.Gone, t.app.links.state)
        assertNull(t.app.mapScene(compact = true))
    }

    @Test
    fun `everyone in a trip is on its map, and the stops`() = runTest {
        val at = Coordinate(40.7301, -73.9923)
        val ben = BEN_MEMBER.copy(sharing = true, position = TripPosition(at.lat, at.lng, 8, "2026-12-23T17:39:00Z"))
        val plan = TripPlan(DATE, TravelMode.Walk, NEW_YORK, stops = listOf(TripStop("Art", null, 40.727838, -73.995807, "10:00", "11:00"), TripStop("Market", null, 40.726276, -73.999308, "13:00", "14:00")))
        val t = inTrip(trip = makeTrip().copy(members = listOf(ANA_MEMBER, ben), sharedPlan = SharedPlan("SoHo, Dec 23", "Ana", "2026-12-23T16:20:00Z", plan)))
        t.location.moveTo(HERE)
        t.settle()
        val scene = assertNotNull(t.app.mapScene(compact = true))
        assertEquals(listOf(ScenePerson("member-ben", "Ben", at)), scene.people)
        // The first is over, the second is where the group is going.
        assertEquals(listOf(PinRank.Other, PinRank.Open), scene.pins.map { it.rank })
        assertEquals(listOf(HERE, plan.stops[1].coordinate), scene.path)
        assertNull(scene.focus)
        t.trips.showStop(0)
        assertEquals("stop-0", t.app.mapScene(compact = true)?.focus)
    }

    // endregion

    // region Off screen, and coming back

    @Test
    fun anAnswerThatComesOffScreenStartsNothing() = runTest {
        val trips = FakeTripApi(isSignedIn = true)
        val t = Bench(this, api = FakeServer(trips = trips), passes = MemoryPasses().apply { all[CODE] = "pass-1" })
        val account = trips.me.later()
        val fix = t.location.fix.later()
        val trip = trips.trip.later()
        t.show()
        t.planner.useDevice()
        t.open("https://odyssey.example/t/$CODE")
        t.app.leftScreen()
        account.complete(ANA)
        fix.complete(HERE)
        trip.complete(trips.server)
        t.settle()
        assertEquals(PlaceSource.Device, t.planner.placeSource)
        assertEquals(CODE, t.trips.trip?.code)
        assertEquals(0, t.watching)
        val asked = trips.trip.asked.size
        t.advance(60_000)
        assertEquals(asked, trips.trip.asked.size)

        // Back again, all of it goes on.
        t.show()
        t.advance(TripModel.PING_INTERVAL_MS)
        assertTrue(t.watching > 0)
        assertTrue(trips.trip.asked.size > asked)
    }

    @Test
    fun `a day that is over is gone when somebody comes back to an app that was never closed`() = runTest {
        val t = Bench(this)
        t.show()
        t.planDay()
        t.app.leftScreen()
        t.advance(2 * 24 * 3_600_000L)
        t.show()
        assertNull(t.planner.day)
        assertNull(t.store.text)
        assertEquals(Screen.Say, t.planner.screen)
    }

    @Test
    fun `a host's day still belongs to their trip afterwards`() = runTest {
        val passes = MemoryPasses()
        val first = Bench(this, passes = passes)
        first.show()
        first.planDay()
        first.trips.create("SoHo, Dec 23")
        first.settle()
        val again = Bench(this, store = first.store, api = first.api, passes = passes)
        again.show()
        assertEquals(KnownTrip(CODE, "SoHo, Dec 23"), again.trips.running)
        assertEquals(MainAction.SendToGroup("Send the new day to the group"), again.planner.mainAction)
    }

    @Test
    fun aMessageAboutTheDayStaysOnTheSteps() = runTest {
        val t = inTrip()
        t.planner.tell(Message("Your day is cleared.", own = true))
        assertNull(t.app.message)
        t.trips.leaveView()
        assertEquals("Your day is cleared.", t.app.message?.text)
        // What the trip says is no part of the day.
        t.planner.tell(Message("You are signed out."))
        t.open("https://odyssey.example/t/$CODE")
        assertEquals("You are signed out.", t.app.message?.text)
    }

    // endregion
}
