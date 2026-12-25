package com.eugenebednik.odyssey.core

import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest

private const val CODE = "K7M2PQ4T"
private const val OTHER = "AAAA2222"
private val FIX = Coordinate(40.7241, -74.0012)
private val DESIGN_STOP = Coordinate(40.72483, -74.011453)

/** The design museum is open and next at 13:30. */
private val GROUP_DAY = TripPlan(
    DATE, TravelMode.Walk, NEW_YORK,
    stops = listOf(
        TripStop("City Museum of Art", "Art museum", 40.727838, -73.995807, "11:50", "13:20"),
        TripStop("Museum of Design", "Design & architecture", 40.72483, -74.011453, "13:42", "15:12"),
        TripStop("Market Hall", "Food hall", 40.726276, -73.999308, "15:29", "16:09"),
    ),
)
private val PLAN = SharedPlan("SoHo, Dec 23", "Ana", "2026-12-23T16:20:00Z", GROUP_DAY)
private val BY_BEN = PLAN.copy(setBy = "Ben")
private val CLEO = BEN_MEMBER.copy(id = "member-cleo", displayName = "Cleo")

private val HOSTED = makeTrip().copy(members = listOf(ANA_MEMBER, BEN_MEMBER))
private val AS_GUEST = makeTrip().copy(youAreHost = false, sharedPlan = PLAN, members = listOf(ANA_MEMBER.copy(isYou = false), BEN_MEMBER.copy(isYou = true)))

/** The next day of the same group. */
private val NEXT_DAY = GROUP_DAY.copy(date = "2026-12-24")

/** Until the end of the 28th in New York: 5 AM on the 29th in London. */
private val LONG_TRIP = HOSTED.endingOn("2026-12-28", NEW_YORK)
private val LONG_AS_GUEST = AS_GUEST.endingOn("2026-12-28", NEW_YORK)

/** For today only. */
private val ONE_DAY = HOSTED.endingOn(DATE, NEW_YORK)

/** From the start of a test, at 13:30 in New York, to midnight there. */
private const val TO_MIDNIGHT = 630 * 60_000L
private const val A_DAY = 24 * 3_600_000L
private const val OFF_THE_MAP = "The trip is over, so you're off the map."
private const val OFF_THE_FIRST = "You're off the map of SoHo, Dec 23."

private fun ended() = ApiError("trip_ended", 410, "This trip has ended.")
private fun gone() = ApiError("trip_not_found", 404, "That trip link is not valid any more.")

// Twin of web/tests/unit/groupTrip.test.ts, except for what only a browser has: other tabs, a page
// with an address of its own, and a location that gives up by itself after a time.
@OptIn(ExperimentalCoroutinesApi::class)
class TripModelTest {
    private class Bench(
        private val test: TestScope, trip: Trip = makeTrip(), signedIn: Boolean = false, mine: List<Trip> = emptyList(),
        private var permission: PermissionState? = null, var here: Coordinate? = HERE,
        /** Not the clock of the place, so that a test notices which of the two is read. */
        zone: String = LISBON_ZONE,
        /** So wrong is the clock of this phone. */
        private val phoneAhead: Long = 0,
        /** 13:30 in New York. */
        since: Instant = Instant.parse("2026-12-23T18:30:00Z"),
    ) {
        private var extra = -test.testScheduler.currentTime
        private val start = since

        fun now(): Instant = start.plusMillis(extra + test.testScheduler.currentTime)

        val api = FakeTripApi(trip, signedIn, mine, ::now)
        val location = FakeLocation()
        val passes = MemoryPasses()
        val leftTrip = MemoryLeftTrip()
        val told = mutableListOf<Message>()
        val texts: List<String> get() = told.map { it.text }
        var daysForgotten = 0

        /** What "Look" was pressed for: the trip, and the person or null for the day. */
        val looked = mutableListOf<Pair<String, String?>>()
        val trip = TripModel(
            api, location, passes, leftTrip, test.backgroundScope, permission = { permission }, here = { here }, travelMode = { TravelMode.Walk },
            timeFormat = { TimeFormat.H12 }, units = { UnitSystem.Metric }, tell = { told += it }, forgetDay = { daysForgotten += 1 },
            lookInto = { code, id -> looked += code to id }, now = { now().plusMillis(phoneAhead) }, deviceZone = { ZoneId.of(zone) },
        )
        val watching: Int get() = location.watches.size

        fun settle() = test.runCurrent()

        fun fix(at: Coordinate = FIX, accuracy: Int = 12) {
            location.moveTo(at, accuracy)
            settle()
        }

        fun lose(error: Throwable) {
            location.lose(error)
            settle()
        }

        fun advance(ms: Long) {
            test.advanceTimeBy(ms)
            test.runCurrent()
        }

        /** So much later: one more look at the trip, and a position if there is one. */
        fun tick(ms: Long = 5_000) {
            pass(ms - 5_000)
            advance(5_000)
        }

        fun pass(ms: Long) {
            extra += ms
        }

        /** The 20 seconds for a first position are over. */
        fun expire() = advance(TripModel.FIRST_FIX_DEADLINE_MS)

        fun allow(state: PermissionState) {
            permission = state
            trip.permissionChanged(state)
        }

        /** Asked, and not waited for. */
        fun ask(work: suspend () -> Unit) = test.launch(start = CoroutineStart.UNDISPATCHED) { work() }

        /** Nothing asks the server by itself any more. */
        fun isQuiet(): Boolean {
            val before = api.trip.asked.size to api.putPosition.asked.size
            tick()
            return before == api.trip.asked.size to api.putPosition.asked.size
        }
    }

    /** A trip of Ana's own, with Ben in it. */
    private suspend fun TestScope.hosting(trip: Trip = HOSTED, signedIn: Boolean = false, permission: PermissionState? = null) =
        Bench(this, trip, signedIn, permission = permission).also {
            it.trip.create("SoHo, Dec 23")
            it.settle()
        }

    /** Ben, who came by the link, in a trip that has a day. Its screen is not up: he is planning something. */
    private suspend fun TestScope.guest(trip: Trip = AS_GUEST, here: Coordinate? = HERE, zone: String = LISBON_ZONE) = Bench(this, trip, here = here, zone = zone).also {
        it.trip.join(CODE, "Ben")
        it.settle()
    }

    /** Ben, looking at the trip: only then is the way to the group asked for. */
    private suspend fun TestScope.looking(trip: Trip = AS_GUEST, here: Coordinate? = HERE, zone: String = LISBON_ZONE) = guest(trip, here, zone).also {
        it.trip.open(CODE)
        it.settle()
    }

    private suspend fun TestScope.onTheMap(trip: Trip = HOSTED, signedIn: Boolean = false, permission: PermissionState? = null) =
        hosting(trip, signedIn, permission).also {
            it.trip.startSharing()
            it.fix()
            assertEquals(SwitchState.On, it.trip.switchState)
        }

    // region Opening an invite

    @Test
    fun `asks for a name only when the link leads somewhere`() = runTest {
        val t = Bench(this)
        val open = t.api.tripIsOpen.later()
        val opening = t.ask { t.trip.open(CODE) }
        t.settle()
        // Neither the form nor "doesn't work" may flash up before it is known.
        assertEquals(Triple(true, null, false), Triple(t.trip.opening, t.trip.joining, t.trip.dead))
        open.complete(true)
        opening.join()
        assertEquals(Triple(false, CODE, false), Triple(t.trip.opening, t.trip.joining, t.trip.dead))
        assertTrue(t.api.trip.asked.isEmpty())
        assertEquals("", t.trip.inviteName)
    }

    @Test
    fun aDeadInviteSaysSo() = runTest {
        val t = Bench(this)
        t.api.tripIsOpen.answer = { false }
        t.trip.open(CODE)
        assertTrue(t.trip.dead)
        assertNull(t.trip.joining)
        assertNull(t.trip.error)

        // Somebody whose old pass opens nothing any more is told the same, and the pass goes.
        val old = Bench(this)
        old.passes.all[CODE] = "pass-old"
        old.api.trip.answer = { throw gone() }
        old.api.tripIsOpen.answer = { false }
        old.trip.open(CODE)
        assertTrue(old.trip.dead)
        assertTrue(old.passes.all.isEmpty())

        // It ended while they were typing their name.
        val slow = Bench(this)
        slow.trip.open(CODE)
        slow.api.joinTrip.answer = { throw gone() }
        slow.trip.join(CODE, "Ben")
        assertEquals(Triple(true, null, null), Triple(slow.trip.dead, slow.trip.joining, slow.trip.error))
    }

    @Test
    fun aMemberGoesStraightIn() = runTest {
        // A guest who opens the app again must not become a second pin, which is why the pass is kept.
        val again = Bench(this, AS_GUEST)
        again.passes.all[CODE] = "pass-guest"
        again.trip.open(CODE)
        assertEquals(listOf<Any?>(CODE, "pass-guest"), again.api.trip.asked.first())
        assertEquals(CODE, again.trip.trip?.code)
        assertNull(again.trip.joining)

        // The host on another device has no pass there, but is not invited to their own trip.
        val host = Bench(this, signedIn = true, mine = listOf(makeTrip()))
        val me = host.api.me.later()
        val opening = host.ask { host.trip.open(CODE) }
        host.settle()
        assertEquals(null to true, host.trip.joining to host.trip.opening)
        me.complete(ANA)
        opening.join()
        assertEquals(listOf(listOf<Any?>(CODE, "Ana")), host.api.joinTrip.asked)
        assertEquals(true, host.trip.trip?.youAreHost)
        for (t in listOf(again, host)) assertTrue(t.api.tripIsOpen.asked.isEmpty())
    }

    @Test
    fun `fills in the name of somebody who is signed in and lets them read first`() = runTest {
        val t = Bench(this, signedIn = true)
        t.trip.open(CODE)
        assertEquals(CODE to "Ana", t.trip.joining to t.trip.inviteName)
        assertTrue(t.api.joinTrip.asked.isEmpty())
    }

    @Test
    fun `invites again when the pass is no longer good but the trip is`() = runTest {
        val t = Bench(this)
        t.passes.all[CODE] = "stale"
        t.api.trip.answer = { throw ApiError("not_a_member", 401, "x") }
        t.trip.open(CODE)
        assertEquals(CODE, t.trip.joining)
        assertTrue(t.passes.all.isEmpty())
        // The form is the answer to that. "Open the invite link again", above it, is not.
        assertNull(t.trip.error)
    }

    @Test
    fun `invites somebody whose sign-in has run out`() = runTest {
        val t = Bench(this, signedIn = true)
        // What the client does with a token the server no longer takes.
        t.api.me.once {
            t.api.isSignedIn = false
            throw ApiError("sign_in_required", 401, "x")
        }
        t.trip.open(CODE)
        assertEquals(Triple(CODE, null, ""), Triple(t.trip.joining, t.trip.error, t.trip.inviteName))
    }

    @Test
    fun `no connection is neither an invitation nor a dead link`() = runTest {
        val t = Bench(this, AS_GUEST)
        t.passes.all[CODE] = "pass-guest"
        t.api.trip.failsOnce(offline())
        t.trip.open(CODE)
        assertEquals(null to false, t.trip.joining to t.trip.dead)
        assertEquals("You seem to be offline.", t.trip.error)
        assertEquals("pass-guest", t.passes.all[CODE])
        t.trip.retry()
        assertEquals(CODE, t.trip.trip?.code)
        assertTrue(t.api.joinTrip.asked.isEmpty())

        val stranger = Bench(this)
        stranger.api.tripIsOpen.failsOnce(offline())
        stranger.trip.open(CODE)
        assertEquals(Triple(null, false, true), Triple(stranger.trip.joining, stranger.trip.dead, stranger.trip.canRetry))
    }

    @Test
    fun `does not keep a guest waiting for the sign in buttons`() = runTest {
        val t = Bench(this)
        t.api.loadProviders.answer = { awaitCancellation() }
        val restoring = t.ask { t.trip.restore() }
        t.trip.open(CODE)
        assertEquals(CODE, t.trip.joining)
        restoring.cancel()
    }

    @Test
    fun `looks the account up once however many parts ask`() = runTest {
        val t = Bench(this, signedIn = true)
        listOf(t.ask { t.trip.restore() }, t.ask { t.trip.restore() }, t.ask { t.trip.open(CODE) }).joinAll()
        t.trip.restore()
        assertEquals(1 to 1, t.api.me.asked.size to t.api.loadProviders.asked.size)
    }

    // endregion

    // region Joining

    @Test
    fun `joining wants a name and sends it without the spaces around it`() = runTest {
        val t = Bench(this)
        t.trip.open(CODE)
        assertFalse(t.trip.join(CODE, "  "))
        assertEquals("Type a name first. A nickname is fine.", t.trip.error)
        assertTrue(t.api.joinTrip.asked.isEmpty())
        assertTrue(t.trip.join(CODE, " Ben "))
        assertEquals(listOf(listOf<Any?>(CODE, "Ben")), t.api.joinTrip.asked)
        assertEquals(null to null, t.trip.error to t.trip.joining)
        assertEquals("pass-guest", t.passes.all[CODE])
    }

    @Test
    fun `a full trip says what to do, and trying again would not help`() = runTest {
        val t = Bench(this)
        t.api.joinTrip.answer = { throw ApiError("trip_full", 409, "x") }
        t.trip.join(CODE, "Ben")
        assertEquals("This trip is full. Ask your friend to make room.", t.trip.error)
        assertFalse(t.trip.canRetry)
    }

    @Test
    fun `shares nothing just by joining`() = runTest {
        val t = guest()
        assertEquals(SwitchState.Off, t.trip.switchState)
        t.tick()
        assertEquals(0, t.watching)
        assertTrue(t.api.putPosition.asked.isEmpty())
    }

    // endregion

    // region The switch "Show me on the map"

    @Test
    fun theSwitchFollowsTheServer() = runTest {
        val t = hosting()
        assertEquals(SwitchState.Off, t.trip.switchState)

        // Asked for, and nobody sees them yet.
        t.trip.startSharing()
        assertEquals(SwitchState.Waiting, t.trip.switchState)
        val sent = t.api.putPosition.later()
        t.fix()
        assertEquals(SwitchState.Waiting, t.trip.switchState)

        // On, from the moment the server's own answer has them on the map.
        t.api.place(FIX)
        sent.complete(t.api.server)
        t.settle()
        assertEquals(SwitchState.On, t.trip.switchState)

        // No signal: the last position stays with the others for five minutes, then it is gone.
        t.lose(LocationError.Unavailable)
        t.tick()
        assertEquals(SwitchState.On, t.trip.switchState)
        t.api.goQuiet()
        t.tick()
        assertEquals(SwitchState.Paused, t.trip.switchState)
        t.fix()
        t.tick()
        assertEquals(SwitchState.On, t.trip.switchState)

        // Off, but it did not reach the server: the others still see them, and it says so.
        t.api.stopSharing.failsOnce(offline())
        t.trip.stopSharing()
        assertEquals(SwitchState.Stuck, t.trip.switchState)
        assertEquals(0, t.watching)
        // It tries again by itself.
        t.tick()
        assertEquals(SwitchState.Off, t.trip.switchState)
        assertNull(t.api.yours)

        // The phone does not let it.
        t.trip.startSharing()
        t.lose(LocationError.Denied)
        assertEquals(SwitchState.Blocked, t.trip.switchState)
        assertNull(t.trip.error) // the switch itself says so
        // Allowed in the phone's settings: it can be switched on again.
        t.allow(PermissionState.Granted)
        assertEquals(SwitchState.Off, t.trip.switchState)
    }

    @Test
    fun `two quick taps do it once`() = runTest {
        val t = hosting()
        t.trip.startSharing()
        t.trip.startSharing()
        assertEquals(1, t.watching)
        t.fix()
        t.tick()
        // The first one, and one after five seconds.
        assertEquals(2 to 1, t.api.putPosition.asked.size to t.api.trip.asked.size)
        listOf(t.ask { t.trip.stopSharing() }, t.ask { t.trip.stopSharing() }).joinAll()
        assertEquals(1, t.api.stopSharing.asked.size)
    }

    @Test
    fun `lost by the others while it is on - the next position goes out at once`() = runTest {
        val t = onTheMap()
        t.api.goQuiet()
        t.trip.refresh()
        assertEquals(SwitchState.Paused, t.trip.switchState)
        t.fix()
        assertEquals(2, t.api.putPosition.asked.size)
        assertEquals(SwitchState.On, t.trip.switchState)
    }

    @Test
    fun `'still on the map' is over once the position has gone in another way`() = runTest {
        val t = onTheMap()
        t.api.stopSharing.failsOnce(offline())
        t.trip.stopSharing()
        assertEquals(SwitchState.Stuck, t.trip.switchState)
        t.api.goQuiet()
        t.trip.sharePlan("SoHo, Dec 23", GROUP_DAY)
        assertEquals(SwitchState.Off, t.trip.switchState)
    }

    @Test
    fun `without a position in time what the others still see goes too`() = runTest {
        val t = Bench(this, permission = PermissionState.Granted)
        t.api.place(FIX)
        t.passes.all[CODE] = "pass-host"
        t.trip.open(CODE)
        t.trip.startSharing()
        t.expire()
        assertContains(t.trip.error!!, "so nobody sees you")
        assertNull(t.api.yours)
        assertEquals(SwitchState.Off, t.trip.switchState)
    }

    @Test
    fun `counts the twenty seconds once`() = runTest {
        val t = hosting(permission = PermissionState.Granted)
        t.trip.startSharing()
        t.advance(10_000)
        t.allow(PermissionState.Granted)
        t.advance(10_000)
        assertEquals(SwitchState.Off, t.trip.switchState)
        t.trip.retry()
        t.advance(19_000)
        assertEquals(SwitchState.Waiting, t.trip.switchState)
    }

    @Test
    fun `paused too when the connection has been gone for five minutes`() = runTest {
        val t = onTheMap()
        t.api.trip.answer = { throw offline() }
        t.api.putPosition.answer = { throw offline() }
        t.tick(TripModel.LOST_AFTER_MS - 1)
        assertEquals(SwitchState.On, t.trip.switchState)
        t.tick(1)
        assertEquals(SwitchState.Paused, t.trip.switchState)
    }

    /** An old pin sends the group to the wrong place. */
    @Test
    fun nobodyStaysOnTheMapWithoutASignal() = runTest {
        val t = onTheMap(withBen)
        t.trip.open(CODE)
        t.tick()
        val before = t.trip.members
        fun people() = t.trip.mapScene!!.people.map { it.name }
        assertEquals(listOf("Ana", "Ben") to listOf("Ben"), t.trip.pins.map { it.displayName } to people())
        t.api.trip.answer = { throw offline() }
        t.api.putPosition.answer = { throw offline() }
        t.tick(TripModel.LOST_AFTER_MS - 1)
        assertEquals(2 to listOf("Ben"), t.trip.pins.size to people())
        t.pass(1)
        t.trip.tick()
        assertEquals(emptyList<TripMember>() to emptyList(), t.trip.pins to people())
        // Still in the trip, and their switch is as it was.
        assertEquals(before.map { it.copy(position = null) }, t.trip.members)
        assertEquals(SwitchState.Paused, t.trip.switchState)
        // With the next answer they are back.
        t.api.trip.answer = { t.api.current() }
        t.tick()
        assertEquals(listOf("Ben"), people())
    }

    @Test
    fun `sends the first position at once then the latest every five seconds`() = runTest {
        val t = hosting()
        t.trip.startSharing()
        t.tick()
        assertTrue(t.api.putPosition.asked.isEmpty())
        t.fix()
        assertEquals(1, t.api.putPosition.asked.size)
        t.fix(Coordinate(40.725, -74.002), 9)
        t.fix(Coordinate(40.726, -74.003), 8)
        t.tick()
        assertEquals(2, t.api.putPosition.asked.size)
        assertEquals(listOf<Any?>(CODE, "pass-host", Coordinate(40.726, -74.003), 8), t.api.putPosition.asked.last())
    }

    @Test
    fun `off erases the position on the server, not just the next ones`() = runTest {
        val t = onTheMap()
        t.trip.stopSharing()
        assertEquals(listOf(listOf<Any?>(CODE, "pass-host")), t.api.stopSharing.asked)
        assertEquals(0, t.watching)
        assertEquals(SwitchState.Off, t.trip.switchState)
        assertTrue(t.trip.pins.isEmpty())
    }

    @Test
    fun `a position on its way is erased too`() = runTest {
        val t = onTheMap()
        val slow = CompletableDeferred<Unit>()
        t.api.putPosition.once {
            slow.await()
            t.api.place(it[2] as Coordinate)
            t.api.server
        }
        t.fix()
        t.tick()
        val stopping = t.ask { t.trip.stopSharing() }
        t.settle()
        assertTrue(t.api.stopSharing.asked.isEmpty()) // it would be overtaken by the position
        slow.complete(Unit)
        stopping.join()
        assertNull(t.api.yours)
        assertEquals(SwitchState.Off, t.trip.switchState)
    }

    /** On, off, on and off again, on a slow connection: the first "off" is still on its way at the second. */
    /** The answer to this phone's own switch-off is about what was pressed before. */
    @Test
    fun offAndOnAgainStaysOn() = runTest {
        // Asleep right after it, the server says off as well. And when the answers come only after that.
        for (asleep in listOf(false, true)) {
            val t = hosting()
            t.trip.startSharing()
            val position = t.api.putPosition.later()
            t.fix()
            val erased = t.api.stopSharing.later()
            val off = t.ask { t.trip.stopSharing() }
            t.trip.startSharing()
            t.fix()
            // The position is still on its way, and would come after the erasing.
            assertEquals(1 to 0, t.api.putPosition.asked.size to t.api.stopSharing.asked.size)
            t.api.place(FIX)
            position.complete(t.api.current())
            t.settle()
            assertEquals(1, t.api.stopSharing.asked.size)
            t.api.place(null)
            erased.complete(t.api.current())
            off.join()
            t.settle()
            assertEquals(1, t.watching)
            if (asleep) {
                t.trip.offScreen()
                t.trip.backOnScreen()
                t.settle()
                t.fix()
            }
            repeat(2) { t.tick() }
            assertEquals(Triple(SwitchState.On, 1, 1), Triple(t.trip.switchState, t.watching, t.api.stopSharing.asked.size), "asleep $asleep")
            assertNotNull(t.api.yours)
        }

        // Without a signal, and the switch-off does not get through either.
        val t = onTheMap()
        for (question in listOf(t.api.trip, t.api.putPosition, t.api.stopSharing)) question.answer = { throw offline() }
        t.tick(TripModel.LOST_AFTER_MS + 5_000)
        assertEquals(SwitchState.Paused, t.trip.switchState)
        val lost = t.api.stopSharing.later()
        val off = t.ask { t.trip.stopSharing() }
        t.trip.startSharing()
        lost.completeExceptionally(offline())
        off.join()
        t.settle()
        assertEquals(1, t.watching)
        t.api.trip.answer = { t.api.current() }
        t.api.putPosition.answer = {
            t.api.place(FIX)
            t.api.current()
        }
        t.fix()
        t.tick()
        assertEquals(SwitchState.On to 1, t.trip.switchState to t.watching)
    }

    @Test
    fun offAtTheEndIsOffOnTheServer() = runTest {
        val t = onTheMap()
        val slow = t.api.stopSharing.later()
        val first = t.ask { t.trip.stopSharing() }
        t.settle()
        t.trip.startSharing()
        val late = CompletableDeferred<Unit>()
        t.api.putPosition.once {
            late.await()
            t.api.place(it[2] as Coordinate)
            t.api.server
        }
        t.fix()
        val second = t.ask { t.trip.stopSharing() }
        t.settle()
        t.api.place(null)
        slow.complete(t.api.server)
        t.settle()
        late.complete(Unit)
        listOf(first, second).joinAll()
        t.settle()
        assertNull(t.api.yours)
        assertEquals(Triple(SwitchState.Off, 0, 2), Triple(t.trip.switchState, t.watching, t.api.stopSharing.asked.size))

        // The server knows nothing of this person any more: nobody sees them, and nothing is tried again.
        for (error in listOf(gone(), ApiError("not_a_member", 401, "x"))) {
            val out = onTheMap()
            out.trip.leaveView()
            out.api.stopSharing.failsOnce(offline())
            out.trip.stopSharing()
            assertEquals(SwitchState.Stuck, out.trip.switchState)
            out.api.stopSharing.answer = { throw error }
            out.api.trip.answer = { throw error }
            out.tick()
            assertEquals(null to listOf("Your group trip is over."), out.trip.trip to out.texts, error.code)
            val asked = out.api.stopSharing.asked.size
            out.tick(60_000)
            assertEquals(asked, out.api.stopSharing.asked.size)
        }
    }

    @Test
    fun `a refresh asked before switching off cannot put anybody back`() = runTest {
        val t = onTheMap()
        val slow = t.api.trip.later()
        val before = t.api.server
        val refreshing = t.ask { t.trip.refresh() }
        t.trip.stopSharing()
        slow.complete(before)
        refreshing.join()
        assertEquals(SwitchState.Off, t.trip.switchState)
    }

    @Test
    fun `waits as long as the question is on screen and twenty seconds after it is allowed`() = runTest {
        val t = hosting(permission = PermissionState.Prompt)
        t.trip.startSharing()
        t.advance(10 * 60_000)
        assertEquals(SwitchState.Waiting, t.trip.switchState)
        t.allow(PermissionState.Granted)
        t.expire()
        assertEquals(SwitchState.Off, t.trip.switchState)
        assertEquals("I couldn't find where you are, so nobody sees you. Check that location is switched on for this device, then try again.", t.trip.error)
        assertEquals(0, t.watching)
        t.trip.retry()
        assertEquals(SwitchState.Waiting, t.trip.switchState)
    }

    @Test
    fun `no signal later on only means that nobody has moved`() = runTest {
        val t = hosting()
        t.trip.startSharing()
        t.lose(LocationError.Unavailable)
        assertEquals(SwitchState.Waiting to 1, t.trip.switchState to t.watching)
        t.fix()
        assertEquals(SwitchState.On, t.trip.switchState)
        t.expire()
        assertEquals(SwitchState.On to null, t.trip.switchState to t.trip.error)
        // The last fix is no longer one to send as though it were current.
        val sent = t.api.putPosition.asked.size
        t.lose(LocationError.Unavailable)
        t.tick()
        assertEquals(sent, t.api.putPosition.asked.size)
        assertNull(t.trip.error)
    }

    @Test
    fun `blocked the switch works the second time as well`() = runTest {
        val t = hosting()
        t.location.refusal = IllegalStateException("No location on this device")
        repeat(2) {
            t.trip.startSharing()
            t.settle()
        }
        assertEquals(2, t.location.watchesAsked)
        assertEquals("This device cannot give Odyssey a position, so nobody sees you.", t.trip.error)
        t.expire()
        assertEquals("This device cannot give Odyssey a position, so nobody sees you.", t.trip.error)
        assertEquals(SwitchState.Off, t.trip.switchState)
    }

    @Test
    fun `does not blame the phone when it is the connection that is slow`() = runTest {
        val t = hosting(permission = PermissionState.Granted)
        t.api.putPosition.answer = { throw offline() }
        t.trip.startSharing()
        t.fix()
        t.expire()
        assertEquals("You seem to be offline.", t.trip.error)
        assertEquals(SwitchState.Waiting, t.trip.switchState)
    }

    @Test
    fun `stops off screen and goes on when it is back because it was turned on here`() = runTest {
        val t = onTheMap()
        t.trip.offScreen()
        assertEquals(0, t.watching)
        assertTrue(t.isQuiet())
        assertTrue(t.api.stopSharing.asked.isEmpty())
        t.trip.backOnScreen()
        assertEquals(1, t.watching)
        // It asks at once what the others see by now, and then every five seconds as before.
        assertEquals(1, t.api.trip.asked.size)
        t.tick()
        assertEquals(2, t.api.trip.asked.size)
        t.fix(Coordinate(40.73, -74.01), 5)
        assertEquals(listOf<Any?>(CODE, "pass-host", Coordinate(40.73, -74.01), 5), t.api.putPosition.asked.last())
        assertEquals(SwitchState.On, t.trip.switchState)

        t.trip.stopSharing()
        t.trip.offScreen()
        t.trip.backOnScreen()
        assertEquals(0, t.watching)
    }

    @Test
    fun `back without a position in time it goes on looking`() = runTest {
        val t = onTheMap(permission = PermissionState.Granted)
        t.trip.offScreen()
        t.trip.backOnScreen()
        t.expire()
        assertEquals(1, t.watching)
        t.api.goQuiet()
        t.tick()
        assertEquals(SwitchState.Paused, t.trip.switchState)
    }

    @Test
    fun `opened again nothing starts by itself and what the others still see can be erased`() = runTest {
        val t = Bench(this)
        t.api.place(FIX)
        t.passes.all[CODE] = "pass-host"
        t.trip.open(CODE)
        assertEquals(SwitchState.Old, t.trip.switchState)
        t.trip.offScreen()
        t.trip.backOnScreen()
        t.tick()
        assertEquals(0, t.watching)
        assertTrue(t.api.putPosition.asked.isEmpty())

        t.trip.stopSharing()
        assertNull(t.api.yours)
        assertEquals(SwitchState.Off, t.trip.switchState)
    }

    @Test
    fun `opened again with a position too old to be shown it is off not paused`() = runTest {
        val t = Bench(this)
        t.api.place(FIX)
        t.passes.all[CODE] = "pass-host"
        t.trip.open(CODE)
        t.api.goQuiet()
        t.tick()
        assertEquals(SwitchState.Off, t.trip.switchState)
    }

    @Test
    fun `does not carry over to another trip`() = runTest {
        val t = onTheMap()
        t.api.server = makeTrip().copy(code = OTHER, name = "Porto")
        t.passes.all[OTHER] = "pass-9"
        t.api.putPosition.asked.clear()
        t.trip.open(OTHER)
        t.trip.offScreen()
        t.trip.backOnScreen()
        t.tick()
        assertEquals("Porto", t.trip.trip?.name)
        assertEquals(SwitchState.Off, t.trip.switchState)
        assertEquals(0, t.watching)
        assertTrue(t.api.putPosition.asked.isEmpty())
    }

    // The position was already on its way when the phone said no.
    @Test
    fun `stays blocked when a position lands just after`() = runTest {
        val t = onTheMap()
        val slow = CompletableDeferred<Unit>()
        t.api.putPosition.once {
            slow.await()
            t.api.server
        }
        t.fix()
        t.tick()
        t.lose(LocationError.Denied)
        slow.complete(Unit)
        t.settle()
        assertEquals(SwitchState.Blocked, t.trip.switchState)
        assertNull(t.api.yours)
    }

    // endregion

    // region The day of the group

    @Test
    fun `the next stop is the one the clock at the place says, with the way there`() = runTest {
        val t = looking()
        assertEquals(listOf(listOf<Any?>(CODE, "pass-guest", HERE, TravelMode.Walk, "${DATE}T13:30", 1)), t.api.memberRoute.asked)
        val card = assertNotNull(t.trip.card)
        assertEquals("Museum of Design", card.stop.name)
        assertEquals(2 to true, card.number to card.isNext)
        assertEquals("The group is there 1:42 – 3:12${S}PM." to "14 min walk for you.", card.time to card.way)
        assertContains(URI(card.directions).query, "destination=40.72483,-74.011453")
        assertEquals(
            listOf(
                Triple("11:50${S}AM", SharedStopRow.State.Done, false), Triple("1:42${S}PM", SharedStopRow.State.Next, true),
                Triple("3:29${S}PM", SharedStopRow.State.Later, false),
            ),
            t.trip.stopRows.map { Triple(it.time, it.state, it.shown) },
        )
        // Without roads, a straight line from them to the stop.
        assertEquals(listOf(HERE, DESIGN_STOP), t.trip.routePath)
    }

    @Test
    fun `goes on to the next stop when the group does, and is done after the last`() = runTest {
        val t = looking()
        t.tick(105 * 60_000) // 15:15
        assertEquals("Market Hall", t.trip.card?.stop?.name)
        assertEquals(2, t.api.memberRoute.asked.last()[5])
        t.tick(60 * 60_000)
        assertTrue(t.trip.dayDone)
        assertNull(t.trip.card)
        assertNull(t.trip.routePath)
        assertTrue(t.trip.stopRows.all { it.state == SharedStopRow.State.Done })
    }

    @Test
    fun `a tapped stop is the one in the card and the next one follows the clock again`() = runTest {
        val t = looking()
        t.trip.showStop(2)
        assertEquals(Triple(3, false, "14 min walk for you."), t.trip.card!!.let { Triple(it.number, it.isNext, it.way) })
        assertEquals(1, t.trip.nextIndex)
        t.trip.showStop(1)
        assertEquals(2 to true, t.trip.card!!.let { it.number to it.isNext })
        t.tick(105 * 60_000)
        assertEquals(2, t.trip.cardIndex)
    }

    @Test
    fun lookingAtAStopDoesNotUndoTheEndOfTheDay() = runTest {
        val t = hosting(LONG_TRIP.copy(sharedPlan = PLAN))
        t.trip.open(CODE)
        t.tick(3 * 3_600_000L) // 16:30, and the last stop was until 16:09
        fun state() = listOf(t.trip.dayDone, t.trip.awaitsNextDay, t.trip.asksForDay, t.trip.nextDayStart)
        val done = state()
        assertEquals(listOf<Any?>(true, true, true, WallClock.at("2026-12-24", 600)), done)
        assertNull(t.trip.card)
        t.trip.showStop(1)
        assertEquals(1 to false, t.trip.card?.let { it.index to it.isNext })
        assertEquals(done, state())
    }

    @Test
    fun `'Go by car' changes this person's way and nobody's plan`() = runTest {
        val t = guest()
        t.trip.setMode(TravelMode.Drive)
        assertEquals(TravelMode.Drive, t.api.memberRoute.asked.last()[3])
        assertEquals("14 min drive for you.", t.trip.card?.way)
        assertTrue(t.api.sharePlan.asked.isEmpty())
    }

    @Test
    fun `only the last stop tapped counts`() = runTest {
        val t = guest()
        val slow = t.api.memberRoute.later()
        val first = t.ask { t.trip.showStop(0) }
        t.trip.showStop(2)
        slow.complete(t.api.routeTo(0))
        first.join()
        assertEquals(2, t.trip.route?.stop?.index)
    }

    @Test
    fun `a stop that is not there, or the way they go already, asks nothing`() = runTest {
        val t = guest()
        t.api.memberRoute.asked.clear()
        t.trip.showStop(9)
        t.trip.setMode(TravelMode.Walk)
        assertEquals(1, t.trip.cardIndex)
        assertTrue(t.api.memberRoute.asked.isEmpty())
    }

    @Test
    fun `does not ask while an answer is on its way`() = runTest {
        val t = looking()
        t.api.memberRoute.asked.clear()
        val slow = t.api.memberRoute.later()
        t.ask { t.trip.showStop(2) }
        t.trip.keepRoute()
        t.trip.keepRoute()
        assertEquals(1, t.api.memberRoute.asked.size)
        t.trip.showStop(0)
        slow.completeExceptionally(offline())
        t.settle()
        assertNull(t.trip.error)
        assertNotNull(t.trip.card?.way)
    }

    @Test
    fun `asks for the way again after a hundred metres not at every step`() = runTest {
        val t = looking()
        t.here = HERE.copy(lat = HERE.lat + 0.0005) // 56 m
        t.trip.keepRoute()
        assertEquals(1, t.api.memberRoute.asked.size)
        t.here = HERE.copy(lat = HERE.lat + 0.001) // 111 m
        t.trip.keepRoute()
        t.settle()
        assertEquals(2, t.api.memberRoute.asked.size)
    }

    @Test
    fun `asks nothing without a plan or a position and makes up for it once there is one`() = runTest {
        val t = looking(here = null)
        assertTrue(t.api.memberRoute.asked.isEmpty())
        assertNull(t.trip.card!!.way)
        t.here = HERE
        t.trip.keepRoute()
        t.settle()
        assertEquals("14 min walk for you.", t.trip.card?.way)

        val none = looking(AS_GUEST.copy(sharedPlan = null))
        none.trip.keepRoute()
        assertTrue(none.api.memberRoute.asked.isEmpty())
        assertEquals(Triple(null, null, false), Triple(none.trip.plan, none.trip.card, none.trip.dayDone))
    }

    @Test
    fun `a plan from an older app has no date it is todays`() = runTest {
        val t = guest(AS_GUEST.copy(sharedPlan = PLAN.copy(plan = TripPlan(stops = GROUP_DAY.stops))), zone = NEW_YORK)
        assertEquals("Museum of Design", t.trip.card?.stop?.name)
        assertFalse(t.trip.dayDone)
    }

    @Test
    fun `a way that could not be found does not cost the trip, and can be tried again`() = runTest {
        val t = Bench(this, AS_GUEST)
        t.api.memberRoute.failsOnce(broken())
        t.trip.open(CODE)
        t.trip.join(CODE, "Ben")
        t.settle()
        assertEquals(2 to null, t.trip.card!!.let { it.number to it.way })
        assertTrue(t.trip.canRetry)
        t.trip.retry()
        assertEquals("14 min walk for you.", t.trip.card?.way)
        assertNull(t.trip.error)
    }

    // endregion

    // region The day changes

    // The way to a museum was still on screen eleven seconds after the plan had been taken off.
    @Test
    fun aRemovedPlanRemovesTheRoute() = runTest {
        val byRefresh = looking()
        assertNotNull(byRefresh.trip.route)
        byRefresh.api.server = byRefresh.api.server.copy(sharedPlan = null)
        byRefresh.tick()
        // Somebody who is sharing hears it from the answer to their own position.
        val byPosition = looking()
        byPosition.trip.startSharing()
        byPosition.api.server = byPosition.api.server.copy(sharedPlan = null)
        byPosition.fix()
        // The one who took it off.
        val byHand = looking(AS_GUEST.copy(sharedPlan = BY_BEN))
        byHand.trip.unsharePlan()

        for (t in listOf(byRefresh, byPosition, byHand)) {
            assertNull(t.trip.route)
            assertNull(t.trip.routePath)
            assertNull(t.trip.card)
            assertFalse(t.trip.routing)
            assertEquals(listOf("The day was taken off the trip."), t.texts)
        }
    }

    @Test
    fun `a way still being worked out is dropped with it`() = runTest {
        val t = guest()
        val slow = t.api.memberRoute.later()
        val way = t.api.routeTo(0)
        val asked = t.ask { t.trip.showStop(0) }
        t.api.server = t.api.server.copy(sharedPlan = null)
        t.trip.refresh()
        slow.complete(way)
        asked.join()
        assertNull(t.trip.route)
    }

    @Test
    fun `a tap that comes just too late is not an error`() = runTest {
        val t = guest()
        t.api.server = t.api.server.copy(sharedPlan = null)
        t.api.memberRoute.failsOnce(ApiError("no_shared_plan", 409, "This trip has no plan to go to yet."))
        t.trip.showStop(0)
        t.settle()
        assertNull(t.trip.error)
        assertNull(t.trip.plan)
    }

    @Test
    fun `another day is told by name, and the way to it asked at once`() = runTest {
        val t = looking()
        t.trip.showStop(2)
        t.api.server = t.api.server.copy(sharedPlan = PLAN.copy(setAt = "2026-12-23T18:31:00Z", plan = GROUP_DAY.copy(stops = GROUP_DAY.stops.drop(1))))
        t.tick()
        assertEquals(listOf("Ana changed the day."), t.texts)
        // The tapped stop was one of the old day.
        assertEquals(Triple(1, true, "14 min walk for you."), t.trip.card!!.let { Triple(it.number, it.isNext, it.way) })
    }

    @Test
    fun `somebody new is told by name, yourself is not`() = runTest {
        val t = hosting()
        t.api.server = t.api.server.copy(members = t.api.server.members + CLEO)
        t.tick()
        t.tick()
        assertEquals(listOf("Cleo joined the trip."), t.texts)
    }

    @Test
    fun `may be taken off by the host and by whoever added it, and by nobody else`() = runTest {
        assertFalse(guest().trip.canTakeOff)
        assertTrue(guest(AS_GUEST.copy(sharedPlan = BY_BEN)).trip.canTakeOff)
        assertTrue(hosting(HOSTED.copy(sharedPlan = BY_BEN)).trip.canTakeOff)
        assertFalse(hosting().trip.canTakeOff)
    }

    @Test
    fun `sending one is said, and it always goes with a clock`() = runTest {
        val t = hosting()
        t.trip.sharePlan("SoHo, Dec 23", GROUP_DAY)
        assertEquals(listOf(listOf<Any?>(CODE, "pass-host", "SoHo, Dec 23", GROUP_DAY)), t.api.sharePlan.asked)
        assertEquals(GROUP_DAY, t.trip.plan)
        assertEquals(listOf("The group sees this day now."), t.texts)
        // The one at the place is not known: then that of this phone.
        t.trip.sharePlan("SoHo, Dec 23", GROUP_DAY.copy(timeZone = null))
        assertEquals(GROUP_DAY.copy(timeZone = LISBON_ZONE), t.api.sharePlan.asked.last()[3])
    }

    /** The group sees one day at a time, and nobody else has the one that goes. */
    @Test
    fun replacingADayThatGoesOnCanBeUndone() = runTest {
        val now = "The group sees Thu, Dec 24 now, instead of Wed, Dec 23."
        val again = "The group sees Wed, Dec 23 again."
        val moved = "The last day is now Wed, Dec 23."
        suspend fun replaced(trip: Trip) = hosting(trip.copy(sharedPlan = PLAN)).also { it.trip.sharePlan("A day out, Dec 24", NEXT_DAY) }
        fun Bench.undo() {
            told.last().undo!!()
            settle()
        }

        // It had moved the last day, and that goes back too, once the day is back: said in one message.
        val t = replaced(ONE_DAY)
        assertEquals(listOf("$now The last day is now Thu, Dec 24.") to 12, t.texts to t.told.last().seconds)
        assertEquals(NEXT_DAY, t.trip.plan)
        t.api.sharePlan.asked.clear()
        t.undo()
        assertEquals(listOf(listOf<Any?>(CODE, "pass-host", PLAN.title, GROUP_DAY)), t.api.sharePlan.asked)
        assertEquals(listOf(listOf<Any?>(CODE, "pass-host", DATE, NEW_YORK)), t.api.changeLastDay.asked)
        assertEquals(GROUP_DAY to DATE, t.trip.plan to t.trip.trip?.lastDay)
        assertEquals("$again $moved" to null, t.told.last().text to t.told.last().undo)
        assertEquals(2, t.told.size)

        // It had not.
        val long = replaced(LONG_TRIP)
        assertEquals(listOf(now), long.texts)
        long.undo()
        assertEquals(listOf(now, again) to emptyList<Any?>(), long.texts to long.api.changeLastDay.asked)
        // Moved by hand since: that one stays.
        val byHand = replaced(ONE_DAY)
        byHand.api.server = byHand.api.server.endingOn("2026-12-28", NEW_YORK)
        byHand.trip.refresh()
        byHand.told.removeLast()
        byHand.undo()
        assertEquals(GROUP_DAY to "2026-12-28", byHand.trip.plan to byHand.trip.trip?.lastDay)
        // A guest cannot move it.
        val ben = guest(AS_GUEST.endingOn(DATE, NEW_YORK))
        ben.trip.sharePlan("A day out, Dec 24", NEXT_DAY)
        ben.undo()
        assertEquals(again to emptyList<Any?>(), ben.texts.last() to ben.api.changeLastDay.asked)

        // The day does not get through: then the last day waits for it. Then that does not: it alone is tried again.
        val offline = replaced(ONE_DAY)
        offline.api.sharePlan.failsOnce(offline())
        offline.undo()
        assertEquals("You seem to be offline." to 0, offline.texts.last() to offline.api.changeLastDay.asked.size)
        assertNull(offline.trip.error)
        offline.api.changeLastDay.failsOnce(offline())
        offline.told.last().retry!!()
        offline.settle()
        assertEquals(Triple(GROUP_DAY, "2026-12-24", "You seem to be offline."), Triple(offline.trip.plan, offline.trip.trip?.lastDay, offline.texts.last()))
        offline.told.last().retry!!()
        offline.settle()
        assertEquals(Triple(DATE, "$again $moved", 3), Triple(offline.trip.trip?.lastDay, offline.texts.last(), offline.api.sharePlan.asked.size))

        // With another trip open it is not said any more.
        val gone = replaced(LONG_TRIP)
        val message = gone.told.last()
        assertTrue(message.holds())
        gone.alsoIn(porto, "pass-porto")
        gone.trip.open(OTHER)
        assertFalse(message.holds())

        // The same date again, or one in place of a day that is over: nothing is lost.
        val same = hosting(LONG_TRIP.copy(sharedPlan = PLAN))
        same.trip.sharePlan("SoHo, Dec 23", GROUP_DAY)
        same.tick(3 * 3_600_000L)
        same.trip.sharePlan("A day out, Dec 24", NEXT_DAY)
        assertEquals(List(2) { "The group sees this day now." to null }, same.told.map { it.text to it.undo })
    }

    // endregion

    // region Starting a trip

    @Test
    fun `started around a day in one step`() = runTest {
        val t = Bench(this, signedIn = true)
        assertTrue(t.trip.createAround("Museums with Ben", "SoHo, Dec 23", GROUP_DAY))
        assertEquals(listOf(listOf<Any?>("Museums with Ben", DATE, NEW_YORK)), t.api.createTrip.asked)
        assertEquals(GROUP_DAY, t.trip.plan)
        assertTrue(t.trip.viewing)
        // Its screen shows it.
        assertEquals(emptyList(), t.texts)
    }

    @Test
    fun `without a connection nothing happened and it can be tried again`() = runTest {
        val t = Bench(this, signedIn = true)
        t.api.createTrip.failsOnce(offline())
        assertFalse(t.trip.createAround("Museums with Ben", "SoHo, Dec 23", GROUP_DAY))
        assertNull(t.trip.trip)
        assertFalse(t.trip.viewing)
        t.trip.retry()
        assertEquals(listOf<Any?>("Museums with Ben", DATE, NEW_YORK), t.api.createTrip.asked.last())
        assertEquals(GROUP_DAY, t.trip.plan)
    }

    @Test
    fun `draws only those with something to draw`() = runTest {
        val ana = ANA_MEMBER.copy(sharing = true, position = TripPosition(HERE.lat, HERE.lng, 10, "2026-12-23T18:29:00Z"))
        val t = hosting(makeTrip().copy(members = listOf(ana, BEN_MEMBER, CLEO.copy(sharing = true))))
        // Cleo has it on but has gone quiet: in the list, not on the map.
        assertEquals(3, t.trip.members.size)
        assertEquals(listOf("Ana"), t.trip.pins.map { it.displayName })
    }

    // endregion

    // region Two trips on one phone

    private val porto = makeTrip().copy(code = OTHER, name = "Porto").endingOn("2026-12-28", LISBON_ZONE)

    /** On the map in the first trip, and in a second one as well. */
    private suspend fun TestScope.inTwoTrips() = onTheMap().also {
        it.api.more[OTHER] = porto
        it.passes.all[OTHER] = "pass-porto"
    }

    private val offFirst = listOf<Any?>(CODE, "pass-host")

    private fun Bench.alsoIn(trip: Trip, pass: String) {
        api.more[trip.code] = trip
        passes.all[trip.code] = pass
    }

    @Test
    fun anotherTripTakesMeOffTheFirstMap() = runTest {
        val ways: Map<String, suspend Bench.() -> Unit> = mapOf(
            "opened" to { trip.open(OTHER) },
            "joined" to {
                api.joinTrip.once { TripResponse(porto, "pass-porto") }
                trip.join(OTHER, "Ana")
            },
            "started" to {
                api.createTrip.once { TripResponse(porto, "pass-porto") }
                trip.create("Porto")
            },
        )
        for ((how, goOn) in ways) {
            val t = inTwoTrips()
            t.goOn()
            t.settle()
            assertEquals(OTHER, t.trip.trip?.code, how)
            assertEquals(listOf(offFirst), t.api.stopSharing.asked, how)
            assertNull(t.api.yours, how)
            assertEquals(SwitchState.Off to 0, t.trip.switchState to t.watching, how)
            t.tick()
            assertEquals(1, t.api.stopSharing.asked.size, how)
        }

        // A position still on its way would put them back, so it is waited for.
        val slow = inTwoTrips()
        val position = slow.api.putPosition.later()
        slow.tick()
        slow.trip.open(OTHER)
        slow.settle()
        assertTrue(slow.api.stopSharing.asked.isEmpty())
        position.complete(slow.api.current())
        slow.settle()
        assertEquals(listOf(offFirst), slow.api.stopSharing.asked)

        // Odyssey was closed in between, and the first trip not opened again: the others still see them there.
        val again = again(onTheMap()) { more[OTHER] = porto }
        again.passes.all[OTHER] = "pass-porto"
        again.trip.open(OTHER)
        again.settle()
        assertEquals(listOf(offFirst), again.api.stopSharing.asked)

        // Whoever was not on the map there has nothing to be taken off.
        val off = hosting()
        off.api.more[OTHER] = porto
        off.passes.all[OTHER] = "pass-porto"
        off.trip.open(OTHER)
        off.settle()
        assertTrue(off.api.stopSharing.asked.isEmpty())
    }

    @Test
    fun aFailedSwitchOffIsTriedAgainFromAnotherTrip() = runTest {
        val t = inTwoTrips()
        t.api.stopSharing.failsOnce(offline())
        t.trip.stopSharing()
        assertEquals(SwitchState.Stuck, t.trip.switchState)
        t.api.stopSharing.failsOnce(ApiError("server_error", 503, "x"))
        t.trip.open(OTHER)
        t.settle()
        // The switch here is that of this trip.
        assertEquals(SwitchState.Off to false, t.trip.switchState to t.trip.isOnMap)
        assertNotNull(t.api.yours)
        // Not while nobody looks, and again as soon as somebody does.
        t.trip.offScreen()
        t.advance(60_000)
        assertEquals(2, t.api.stopSharing.asked.size)
        t.api.stopSharing.failsOnce(offline())
        t.trip.backOnScreen()
        t.settle()
        assertNotNull(t.api.yours)
        t.tick()
        assertNull(t.api.yours)
        t.tick()
        assertEquals(List(4) { offFirst }, t.api.stopSharing.asked)

        // Still being taken off there, they turn it on and off here: that is one of its own.
        val both = inTwoTrips()
        val slow = both.api.stopSharing.later()
        val off = both.ask { both.trip.stopSharing() }
        both.trip.open(OTHER)
        both.trip.startSharing()
        both.fix()
        assertEquals(SwitchState.On, both.trip.switchState)
        both.trip.stopSharing()
        assertEquals(listOf(CODE, OTHER), both.api.stopSharing.asked.map { it[0] })
        assertEquals(null to SwitchState.Off, both.api.more[OTHER]?.you?.position to both.trip.switchState)
        slow.complete(HOSTED)
        off.join()

        // Back in the first one its switch says that they are still on it, and turning it on is not undone.
        val back = inTwoTrips()
        back.api.stopSharing.answer = { throw offline() }
        back.trip.open(OTHER)
        back.settle()
        back.trip.open(CODE)
        assertEquals(SwitchState.Stuck, back.trip.switchState)
        back.trip.startSharing()
        back.fix()
        val asked = back.api.stopSharing.asked.size
        back.tick()
        assertEquals(SwitchState.On to asked, back.trip.switchState to back.api.stopSharing.asked.size)

        // The first one is gone by now, and every position with it.
        val gone = inTwoTrips()
        gone.api.stopSharing.answer = { throw ended() }
        gone.trip.open(OTHER)
        gone.settle()
        gone.tick()
        assertEquals(listOf(offFirst) to setOf(OTHER), gone.api.stopSharing.asked to gone.passes.all.keys.toSet())
        assertEquals(listOf(OFF_THE_FIRST), gone.texts)
    }

    @Test
    fun goingToAnotherTripIsSaid() = runTest {
        val t = inTwoTrips()
        t.trip.open(OTHER)
        t.settle()
        t.tick()
        assertEquals(listOf(OFF_THE_FIRST), t.texts)

        // Only once it is true.
        val slow = inTwoTrips()
        slow.api.stopSharing.failsOnce(offline())
        slow.trip.open(OTHER)
        slow.settle()
        assertNotNull(slow.api.yours)
        assertEquals(emptyList(), slow.texts)
        slow.tick()
        assertEquals(null to listOf(OFF_THE_FIRST), slow.api.yours to slow.texts)

        // Back in it before that: its own switch says how it is.
        val back = inTwoTrips()
        back.api.stopSharing.failsOnce(offline())
        back.trip.open(OTHER)
        back.settle()
        back.trip.open(CODE)
        back.tick()
        assertEquals(Triple(null, SwitchState.Off, emptyList()), Triple(back.api.yours, back.trip.switchState, back.texts))

        // Whoever was not on the map, and whoever signs out, reads nothing.
        val off = hosting()
        off.alsoIn(porto, "pass-porto")
        off.trip.open(OTHER)
        off.settle()
        assertEquals(emptyList(), off.texts)
        val out = inTwoTrips()
        out.api.stopSharing.failsOnce(offline())
        out.trip.open(OTHER)
        out.settle()
        out.trip.signOut()
        out.settle()
        out.tick()
        assertEquals(null to emptyList(), out.api.yours to out.texts)
    }

    @Test
    fun aTripThatIsOverDoesNotHideOneThatGoesOn() = runTest {
        val over = porto.endingOn("2026-12-22", LISBON_ZONE)
        val rome = porto.copy(code = "BBBB3333", name = "Rome")
        fun Bench.codes() = trip.running?.code to passes.known.map { it.code }
        val t = hosting(LONG_TRIP)
        t.alsoIn(over, "pass-porto")
        t.trip.open(OTHER)
        t.settle()
        assertTrue(t.trip.over)
        assertEquals(CODE to listOf(OTHER, CODE), t.codes())
        // The day that is planned now is still one for the trip that goes on.
        assertEquals(CODE, t.trip.hosted?.code)
        assertEquals(KnownTrip(CODE, "SoHo, Dec 23", LONG_TRIP.endsAt), t.trip.opened)
        assertEquals(listOf(OTHER) to listOf(CODE), t.trip.trips.map { it.code } to t.trip.alsoIn.map { it.code })

        // Every one that goes on is remembered, and the strip is about the newest: also with one open that is over.
        t.alsoIn(rome, "pass-rome")
        t.trip.open(rome.code)
        assertEquals(rome.code to listOf(rome.code, CODE), t.codes())
        t.trip.open(OTHER)
        assertEquals(rome.code to listOf(OTHER, rome.code, CODE), t.codes())

        // Also after Odyssey was closed: the one that is over is gone from it, and the newest is asked for.
        val next = again(t) { more += t.api.more }
        assertEquals(rome.code to listOf(rome.code, CODE), next.codes())
        assertEquals(listOf<Any?>(rome.code), next.api.trip.asked.map { it[0] })
        assertEquals(listOf(CODE), next.trip.alsoIn.map { it.code })
        // Without a signal there are the names.
        val offline = again(t) { trip.answer = { throw offline() } }
        assertEquals("Rome" to listOf(rome.code, CODE), offline.trip.running?.name to offline.trip.alsoIn.map { it.code })

        // Left, ended, or over: forgotten.
        next.trip.open(rome.code)
        next.trip.leave()
        assertEquals(CODE to listOf(CODE), next.codes())
        next.alsoIn(rome, "pass-rome")
        next.trip.open(rome.code)
        next.api.trip.answer = { throw ended() }
        next.tick()
        assertEquals(CODE to listOf(CODE), next.codes())
        t.trip.open(CODE)
        t.tick(6 * A_DAY)
        assertEquals(null to listOf(CODE), t.codes())
        t.trip.signOut()
        assertEquals(null to emptyList(), t.codes())
    }

    @Test
    fun signingOutStopsEveryTrip() = runTest {
        val t = inTwoTrips()
        t.api.stopSharing.failsOnce(offline())
        t.trip.open(OTHER)
        t.settle()
        t.api.stopSharing.asked.clear()
        t.trip.signOut()
        t.settle()
        assertEquals(setOf(offFirst, listOf<Any?>(OTHER, "pass-porto")), t.api.stopSharing.asked.toSet())
        assertEquals(2 to null, t.api.stopSharing.asked.size to t.api.yours)
        assertTrue(t.passes.all.isEmpty())
        // Nothing of it goes on for whoever has the phone next.
        t.tick()
        assertEquals(2, t.api.stopSharing.asked.size)

        // The switch says off, because the answer to the first position was lost.
        val lost = hosting()
        lost.trip.startSharing()
        lost.api.putPosition.once {
            lost.api.place(FIX)
            throw lost()
        }
        lost.fix()
        lost.api.stopSharing.failsOnce(offline())
        lost.trip.stopSharing()
        lost.trip.signOut()
        lost.settle()
        assertEquals(List(2) { offFirst }, lost.api.stopSharing.asked)
        assertNull(lost.api.yours)
    }

    @Test
    fun whatWentWrongInAnotherTripIsNotSaidInThisOne() = runTest {
        for (wrong in listOf(offline(), ended(), gone(), ApiError("not_a_member", 404, "You are not part of this trip."))) {
            val t = hosting()
            t.alsoIn(porto, "pass-porto")
            val answer = t.api.sharePlan.later()
            val sent = t.ask { t.trip.sharePlan("SoHo", GROUP_DAY) }
            t.settle()
            t.trip.open(OTHER)
            answer.completeExceptionally(wrong)
            sent.join()
            assertEquals(Triple("Porto", null, false), Triple(t.trip.trip?.name, t.trip.error, t.trip.dead), wrong.code)
            assertEquals(emptyList(), t.texts, wrong.code)
        }
    }

    // endregion

    // region When the trip is over

    /** So close to the end that only the clock can say it: nothing is asked in between. */
    private fun Bench.toLastSeconds() {
        tick(TO_MIDNIGHT - 3_000)
        advance(2_999)
    }

    @Test
    fun sharingStopsTheMomentTheTripIsOver() = runTest {
        for (signal in listOf(true, false)) for (viewing in listOf(true, false)) {
            val case = "signal $signal, viewing $viewing"
            val t = onTheMap(ONE_DAY)
            if (viewing) t.trip.open(CODE)
            t.toLastSeconds()
            t.fix()
            assertEquals(Triple(SwitchState.On, CODE, false), Triple(t.trip.switchState, t.trip.running?.code, t.trip.over), case)
            assertEquals(emptyList(), t.texts, case)
            if (!signal) {
                t.api.trip.answer = { throw offline() }
                t.api.putPosition.answer = { throw offline() }
                t.api.stopSharing.answer = { throw offline() }
            }
            val sent = t.api.putPosition.asked.size
            t.advance(1)
            fun assertOver() {
                assertEquals(Triple(SwitchState.Off, null, true), Triple(t.trip.switchState, t.trip.running, t.trip.over), case)
                assertEquals(0 to sent, t.watching to t.api.putPosition.asked.size, case)
                assertTrue(t.trip.pins.isEmpty() && t.trip.members.none { it.sharing }, case)
                // In the trip its screen says it, everywhere else a message does, and only once.
                assertEquals(if (viewing) emptyList() else listOf(OFF_THE_MAP), t.texts, case)
                assertNull(t.trip.error, case)
            }
            assertOver()
            t.advance(60_000)
            t.trip.startSharing()
            assertOver()
            // It can still be opened, until it is deleted.
            assertEquals(CODE to listOf(CODE), t.trip.opened?.code to t.trip.trips.map { it.code }, case)
        }
        // Whoever was not on the map has nothing to be told.
        val off = hosting(ONE_DAY)
        off.toLastSeconds()
        off.advance(1)
        assertEquals(true to emptyList(), off.trip.over to off.texts)
    }

    @Test
    fun theServerSaysThatItIsOverFirst() = runTest {
        // Made shorter a moment ago, and the first to hear of it is a position.
        val t = onTheMap(LONG_TRIP)
        t.pass(TO_MIDNIGHT)
        t.api.server = t.api.server.endingOn(DATE, NEW_YORK)
        t.api.trip.answer = { throw offline() }
        t.tick()
        assertEquals(Triple(SwitchState.Off, 0, true), Triple(t.trip.switchState, t.watching, t.trip.over))
        // News, and no error.
        assertEquals(listOf(OFF_THE_MAP) to null, t.texts to t.trip.error)
    }

    @Test
    fun notOnePositionAfterTheEndWhenComingBack() = runTest {
        // Over by the clock; and over because the host made it shorter, which only the server knows.
        for ((trip, ends) in listOf(ONE_DAY to DATE, LONG_TRIP to DATE)) {
            val t = onTheMap(trip)
            t.trip.offScreen()
            t.api.server = t.api.server.endingOn(ends, NEW_YORK)
            t.pass(TO_MIDNIGHT + 3_600_000)
            val sent = t.api.putPosition.asked.size
            val asked = t.api.trip.asked.size
            val picture = t.api.trip.later()
            val back = t.ask { t.trip.backOnScreen() }
            t.settle()
            t.fix()
            assertEquals(asked + 1, t.api.trip.asked.size)
            assertEquals(sent, t.api.putPosition.asked.size)
            picture.complete(t.api.current())
            back.join()
            t.fix()
            t.tick()
            assertEquals(Triple(sent, 0, SwitchState.Off), Triple(t.api.putPosition.asked.size, t.watching, t.trip.switchState))
            assertContains(t.texts, OFF_THE_MAP)
            assertTrue(t.trip.over)
        }
        // It was over, and the host had it go on after that: the switch is off, and that is said.
        val longer = onTheMap(ONE_DAY)
        longer.trip.offScreen()
        longer.pass(TO_MIDNIGHT + 60_000)
        val _ = longer.api.changeLastDay.answer(listOf(CODE, "pass-host", "2026-12-25", NEW_YORK))
        val sent = longer.api.putPosition.asked.size
        longer.trip.backOnScreen()
        longer.settle()
        longer.fix()
        longer.tick()
        assertEquals(Triple(false, SwitchState.Off, null), Triple(longer.trip.over, longer.trip.switchState, longer.api.yours))
        assertEquals(sent to CODE, longer.api.putPosition.asked.size to longer.trip.running?.code)
        assertEquals(listOf("The trip was over, so you're off the map. The last day is now Fri, Dec 25."), longer.texts)
    }

    /** The day for tomorrow was sent in the evening, while this phone was in a pocket: nobody was off the map for a moment. */
    @Test
    fun aTripMadeLongerWhileAsleepGoesOn() = runTest {
        fun Bench.makeLonger() {
            api.server = api.server.endingOn("2026-12-28", NEW_YORK)
        }
        val t = onTheMap(ONE_DAY.copy(sharedPlan = PLAN))
        t.trip.open(CODE)
        t.trip.offScreen()
        t.makeLonger()
        t.api.goQuiet()
        t.pass(TO_MIDNIGHT + 9 * 3_600_000)
        val sent = t.api.putPosition.asked.size
        val ways = t.api.memberRoute.asked.size
        val answer = t.api.trip.later()
        val back = t.ask { t.trip.backOnScreen() }
        t.here = Coordinate(40.70, -74.0)
        t.trip.tick()
        t.trip.keepRoute()
        t.settle()
        // Until it has answered nothing is known: not that it is over, and nobody is told where this phone is.
        assertEquals(Triple(false, emptyList(), 0), Triple(t.trip.over, t.texts, t.watching))
        assertEquals(sent to ways, t.api.putPosition.asked.size to t.api.memberRoute.asked.size)
        answer.complete(t.api.current())
        back.join()
        t.fix()
        assertEquals(Triple(SwitchState.On, 1, sent + 1), Triple(t.trip.switchState, t.watching, t.api.putPosition.asked.size))
        assertEquals(listOf("The last day is now Mon, Dec 28."), t.texts)

        // Nobody answers: past the end as it was known nobody is shown and nothing is sent, but nothing is said either.
        val offline = onTheMap(ONE_DAY)
        offline.trip.offScreen()
        offline.makeLonger()
        offline.pass(TO_MIDNIGHT + 60_000)
        offline.api.trip.answer = { throw offline() }
        offline.trip.backOnScreen()
        offline.settle()
        offline.fix()
        offline.tick()
        assertEquals(Triple(true, emptyList(), 1), Triple(offline.trip.over, offline.texts, offline.api.putPosition.asked.size))
        // With the first answer it goes on, and so do they.
        offline.api.trip.answer = { offline.api.current() }
        offline.tick()
        offline.fix()
        assertEquals(Triple(false, CODE, SwitchState.On), Triple(offline.trip.over, offline.trip.running?.code, offline.trip.switchState))
        assertEquals(0 to 2, offline.api.stopSharing.asked.size to offline.api.putPosition.asked.size)

        // The end is still to come: without an answer nothing is sent all the same, and with one it goes on.
        val early = onTheMap(ONE_DAY)
        early.trip.offScreen()
        early.api.trip.answer = { throw offline() }
        early.trip.backOnScreen()
        early.tick()
        early.fix()
        assertEquals(Triple(false, 0, 1), Triple(early.trip.over, early.watching, early.api.putPosition.asked.size))
        early.api.trip.answer = { early.api.current() }
        early.tick()
        early.fix()
        assertEquals(Triple(SwitchState.On, 1, 2), Triple(early.trip.switchState, early.watching, early.api.putPosition.asked.size))
        assertEquals(emptyList(), early.texts)
    }

    /** Only an answer says whether it is over: the host may have made it longer. */
    @Test
    fun oneFailedRequestAfterWakingDecidesNothing() = runTest {
        for (viewing in listOf(true, false)) for (longer in listOf(true, false)) for (asleep in listOf(true, false)) {
            val case = "viewing $viewing, longer $longer, asleep $asleep"
            val t = onTheMap(withBen)
            if (viewing) t.trip.open(CODE)
            if (asleep) {
                t.trip.offScreen()
                t.api.trip.answer = { throw offline() }
                t.pass(TO_MIDNIGHT + 60_000)
                t.trip.backOnScreen()
                t.settle()
            } else {
                // On screen all the time, and nothing heard since six minutes before the end.
                t.tick(TO_MIDNIGHT - 360_000)
                t.api.trip.answer = { throw offline() }
                t.api.putPosition.answer = { throw offline() }
                t.tick(355_000)
                t.tick(10_000)
            }
            val sent = t.api.putPosition.asked.size
            val asked = t.api.trip.asked.size
            repeat(3) {
                t.fix()
                t.tick()
            }
            // Nobody is shown and nothing is sent. It is not said either, and nothing is taken off yet.
            assertEquals(Triple(sent, 0, emptyList()), Triple(t.api.putPosition.asked.size, t.watching, t.trip.pins), case)
            assertEquals(Triple(0, emptyList(), null), Triple(t.api.stopSharing.asked.size, t.texts, t.trip.error), case)
            assertEquals(asked + 3, t.api.trip.asked.size, case)

            // The first answer decides.
            if (longer) t.api.server = t.api.server.endingOn("2026-12-28", NEW_YORK)
            t.api.trip.answer = { t.api.current() }
            t.api.putPosition.answer = {
                t.api.place(FIX)
                t.api.current()
            }
            t.tick()
            t.fix()
            if (longer) {
                assertEquals(Triple(SwitchState.On, 1, sent + 1), Triple(t.trip.switchState, t.watching, t.api.putPosition.asked.size), case)
                assertEquals(false to listOf("The last day is now Mon, Dec 28."), t.trip.over to t.texts, case)
            } else {
                assertEquals(Triple(SwitchState.Off, 0, sent), Triple(t.trip.switchState, t.watching, t.api.putPosition.asked.size), case)
                assertEquals(true to if (viewing) emptyList() else listOf(OFF_THE_MAP), t.trip.over to t.texts, case)
            }
            assertEquals(0, t.api.stopSharing.asked.size, case)
        }
    }

    /** With somebody else on the map, so that there is a pin to come back. */
    private val withBen = ONE_DAY.copy(
        members = listOf(ANA_MEMBER, BEN_MEMBER.copy(sharing = true, position = TripPosition(HERE.lat, HERE.lng, 10, "2026-12-23T18:29:00Z"))),
    )

    @Test
    fun aSlowAnswerFromBeforeTheEndChangesNothing() = runTest {
        val t = onTheMap(withBen)
        t.toLastSeconds()
        val slow = t.api.trip.later()
        val asking = t.ask { t.trip.refresh() }
        t.settle()
        val before = t.api.current()
        t.advance(1)
        t.advance(10_000)
        slow.complete(before)
        asking.join()
        t.settle()
        assertEquals(Triple(true, null, SwitchState.Off), Triple(t.trip.over, t.trip.running, t.trip.switchState))
        assertEquals(emptyList(), t.trip.pins)

        // On its way when Odyssey went to sleep, and there when it is back, hours after the end and without a signal.
        val night = onTheMap(ONE_DAY)
        val late = night.api.putPosition.later()
        night.tick()
        val then = night.api.current()
        val sent = night.api.putPosition.asked.size
        night.trip.offScreen()
        night.pass(TO_MIDNIGHT + 3_600_000)
        night.api.trip.answer = { throw offline() }
        val back = night.ask { night.trip.backOnScreen() }
        late.complete(then)
        back.join()
        night.settle()
        night.fix()
        night.tick()
        assertEquals(Triple(true, 0, sent), Triple(night.trip.over, night.watching, night.api.putPosition.asked.size))

        // The same for the answer to what they did themselves: turned off, and changed, right before that.
        for (what in listOf("off", "change")) {
            val own = hosting(ONE_DAY)
            own.trip.startSharing()
            own.fix()
            val question = if (what == "off") own.api.stopSharing else own.api.sharePlan
            val answer = question.later()
            val doing = own.ask { if (what == "off") own.trip.stopSharing() else own.trip.sharePlan("A day out, Dec 23", GROUP_DAY) }
            own.settle()
            val old = own.api.current()
            own.trip.offScreen()
            own.pass(TO_MIDNIGHT + 3_600_000)
            own.api.trip.answer = { throw offline() }
            own.trip.backOnScreen()
            assertTrue(own.trip.over, what)
            answer.complete(old)
            doing.join()
            own.tick()
            assertEquals(Triple(true, null, emptyList()), Triple(own.trip.over, own.trip.running, own.trip.pins), what)
        }
    }

    @Test
    fun theEndIsSaidOnce() = runTest {
        val t = onTheMap(withBen)
        t.toLastSeconds()
        // Three answers are under way: how the trip was, whether the position came through, and how it is now.
        val picture = t.api.trip.later()
        val position = t.api.putPosition.later()
        val asking = t.ask { t.trip.refresh() }
        t.fix()
        val before = t.api.current()
        val after = t.api.trip.later()
        t.advance(2_000)
        assertEquals(listOf(OFF_THE_MAP), t.texts)
        position.completeExceptionally(ApiError("trip_over", 409, "x"))
        t.settle()
        picture.complete(before)
        asking.join()
        after.complete(t.api.current())
        t.settle()
        repeat(3) { t.tick() }
        assertEquals(listOf(OFF_THE_MAP) to true, t.texts to t.trip.over)
    }

    @Test
    fun aTripWithoutADayAsksTheHostForOne() = runTest {
        val t = hosting(LONG_TRIP)
        assertEquals(true to false, t.trip.asksForDay to t.trip.awaitsNextDay)
        t.trip.sharePlan("A day out, Dec 23", GROUP_DAY)
        assertFalse(t.trip.asksForDay)
        t.tick(180 * 60_000) // the last stop is over
        assertEquals(true to true, t.trip.asksForDay to t.trip.awaitsNextDay)
        t.trip.unsharePlan()
        t.tick(TO_MIDNIGHT + 6 * A_DAY)
        assertEquals(true to false, t.trip.over to t.trip.asksForDay)
        // A guest cannot send one.
        assertFalse(guest(LONG_AS_GUEST.copy(sharedPlan = null)).trip.asksForDay)
    }

    @Test
    fun aTripThatIsOverCanGoOn() = runTest {
        val t = hosting(ONE_DAY.copy(sharedPlan = PLAN))
        assertNull(t.trip.goesOnWith("2026-12-24"))
        t.tick(TO_MIDNIGHT)
        assertTrue(t.trip.over)
        assertEquals("SoHo, Dec 23", t.trip.goesOnWith("2026-12-24")?.name)
        // The last day itself makes it no longer, and one that is long after it has nothing to do with it.
        val days = listOf(DATE, "2026-12-30", "2026-12-31")
        assertEquals(listOf(null, CODE, null), days.map { t.trip.goesOnWith(it)?.code })
        // Also when Odyssey was closed in between, and then the day goes to it.
        val again = again(t)
        assertNotNull(again.trip.goesOnWith("2026-12-24"))
        again.trip.sharePlan("A day out, Dec 24", NEXT_DAY)
        assertEquals(Triple(false, CODE, null), Triple(again.trip.over, again.trip.running?.code, again.trip.goesOnWith("2026-12-24")))
        // Not a week later, and not for a guest.
        t.tick(7 * A_DAY + 60_000)
        assertNull(t.trip.goesOnWith("2026-12-30"))
        val ben = guest(AS_GUEST.endingOn(DATE, NEW_YORK))
        ben.tick(TO_MIDNIGHT)
        assertEquals(true to null, ben.trip.over to ben.trip.goesOnWith("2026-12-24"))
    }

    @Test
    fun theTimesThereAreExplained() = runTest {
        val t = guest(LONG_AS_GUEST, zone = "Asia/Tokyo")
        assertEquals("These are the times there. It's 1:30${S}PM there now.", t.trip.timesThere)
        // The day has no clock of its own: then it is the trip's.
        val old = guest(LONG_AS_GUEST.copy(sharedPlan = PLAN.copy(plan = GROUP_DAY.copy(timeZone = null))), zone = "Asia/Tokyo")
        assertEquals("These are the times there. It's 1:30${S}PM there now.", old.trip.timesThere)
        assertEquals("Museum of Design", old.trip.card?.stop?.name)
        // Whoever is there needs no word about it, and without times there is nothing to explain.
        assertNull(guest(LONG_AS_GUEST, zone = NEW_YORK).trip.timesThere)
        assertNull(guest(LONG_AS_GUEST.copy(sharedPlan = null), zone = "Asia/Tokyo").trip.timesThere)
        t.tick(TO_MIDNIGHT + 6 * A_DAY)
        assertEquals(true to null, t.trip.over to t.trip.timesThere)
    }

    /** The clock at the place could not be told, and this phone is far away from there. */
    @Test
    fun aDayWithoutAClockKeepsTheTripsClock() = runTest {
        val t = Bench(this, HOSTED.endingOn("2026-12-28", LISBON_ZONE), zone = "Asia/Tokyo")
        t.trip.create("Lisbon")
        t.trip.sharePlan("A day out, Dec 23", GROUP_DAY.copy(timeZone = null))
        t.trip.sharePlan("A day out, Dec 23", GROUP_DAY)
        // Only when the trip has none is there nothing but the phone's.
        t.api.server = t.api.server.copy(timeZone = null)
        t.trip.refresh()
        t.trip.sharePlan("A day out, Dec 23", GROUP_DAY.copy(timeZone = null))
        assertEquals(listOf(LISBON_ZONE, NEW_YORK, "Asia/Tokyo"), t.api.sharePlan.asked.map { (it[3] as TripPlan).timeZone })
    }

    @Test
    fun aTripGoesOnBetweenTwoDays() = runTest {
        val t = onTheMap(LONG_TRIP.copy(sharedPlan = PLAN))
        t.tick(180 * 60_000) // 16:30: the last stop is over
        assertEquals(Triple(true, true, CODE), Triple(t.trip.dayDone, t.trip.awaitsNextDay, t.trip.running?.code))
        t.tick(TO_MIDNIGHT) // three in the morning
        assertEquals(Triple(true, CODE, false), Triple(t.trip.awaitsNextDay, t.trip.running?.code, t.trip.over))
        assertEquals(SwitchState.On to 1, t.trip.switchState to t.watching)
        assertFalse(t.isQuiet())
        // Also for somebody nobody sees, and after Odyssey was closed.
        t.trip.stopSharing()
        assertEquals(CODE, t.trip.running?.code)
        assertEquals(CODE, again(t).trip.running?.code)
        // The next day is there, and it is what everyone reads.
        t.trip.sharePlan("A day out, Dec 24", NEXT_DAY)
        assertEquals(false to "City Museum of Art", t.trip.awaitsNextDay to t.trip.card?.stop?.name)
    }

    @Test
    fun aLaterDayMovesTheLastDay() = runTest {
        val t = hosting(ONE_DAY.copy(sharedPlan = PLAN))
        t.trip.sharePlan("A day out, Dec 24", NEXT_DAY)
        assertEquals("2026-12-24", t.trip.trip?.lastDay)
        assertEquals(listOf("The group sees Thu, Dec 24 now, instead of Wed, Dec 23. The last day is now Thu, Dec 24."), t.texts)
        t.tick(TO_MIDNIGHT)
        assertEquals(false, t.trip.over)

        // For the others both are one message, too.
        val ben = guest(AS_GUEST.endingOn(DATE, NEW_YORK))
        ben.api.server = ben.api.server.endingOn("2026-12-24", NEW_YORK).copy(sharedPlan = PLAN.copy(setAt = "2026-12-23T18:31:00Z", plan = NEXT_DAY))
        ben.tick()
        assertEquals(listOf("Ana added a new day. The last day is now Thu, Dec 24."), ben.texts)

        // The host says it by hand.
        t.told.clear()
        t.trip.changeLastDay("2026-12-28")
        t.trip.changeLastDay("2026-12-28")
        assertEquals(listOf(listOf<Any?>(CODE, "pass-host", "2026-12-28", NEW_YORK)), t.api.changeLastDay.asked)
        assertEquals("2026-12-28" to listOf("The last day is now Mon, Dec 28."), t.trip.trip?.lastDay to t.texts)
        // Only the host can, and it is said who can.
        ben.api.changeLastDay.failsOnce(ApiError("not_the_host", 403, "x"))
        ben.trip.changeLastDay("2026-12-28")
        assertEquals("Only the person who started this trip can do that.", ben.trip.error)
    }

    @Test
    fun nobodyIsPutBackOnTheMap() = runTest {
        val t = onTheMap(ONE_DAY)
        t.trip.open(CODE)
        t.toLastSeconds()
        t.advance(1)
        assertTrue(t.trip.over)
        val sent = t.api.putPosition.asked.size
        t.trip.changeLastDay("2026-12-24")
        assertEquals(false to CODE, t.trip.over to t.trip.running?.code)
        fun assertOff() = assertEquals(Triple(SwitchState.Off, 0, sent), Triple(t.trip.switchState, t.watching, t.api.putPosition.asked.size))
        assertOff()
        t.tick()
        t.trip.offScreen()
        t.trip.backOnScreen()
        t.tick()
        assertOff()
        // Turned on by hand it is on again, until the new end.
        t.trip.startSharing()
        t.fix()
        assertEquals(SwitchState.On, t.trip.switchState)
        t.tick(A_DAY)
        assertEquals(true to SwitchState.Off, t.trip.over to t.trip.switchState)
    }

    /** The phone is in Tokyo, where the 24th began nine hours ago; the trip is in Lisbon. */
    @Test
    fun thePhonesOwnClockZoneDoesNotMatter() = runTest {
        val t = Bench(this, HOSTED.endingOn(DATE, LISBON_ZONE), zone = "Asia/Tokyo")
        t.trip.create("Lisbon")
        t.trip.startSharing()
        t.fix()
        assertEquals(false to DATE, t.trip.over to t.trip.trip?.lastDay)
        // Which days there are to choose from is asked on the clock of the trip as well.
        assertEquals(DATE, t.trip.lastDays(null, LISBON_ZONE).start)
        assertEquals("2026-12-24", t.trip.lastDays(null, null).start)
        t.tick(330 * 60_000L - 1_000) // the last second of the 23rd in Lisbon
        assertEquals(false to SwitchState.On, t.trip.over to t.trip.switchState)
        t.advance(1_000)
        assertEquals(true to SwitchState.Off, t.trip.over to t.trip.switchState)
    }

    @Test
    fun aWrongPhoneClockChangesNothing() = runTest {
        for (wrong in listOf(-2 * 3_600_000L, 2 * 3_600_000L)) {
            val t = Bench(this, ONE_DAY, phoneAhead = wrong)
            t.trip.create("SoHo, Dec 23")
            t.trip.startSharing()
            t.fix()
            t.toLastSeconds()
            assertEquals(false to SwitchState.On, t.trip.over to t.trip.switchState, "$wrong")
            t.advance(1)
            assertEquals(true to SwitchState.Off, t.trip.over to t.trip.switchState, "$wrong")
        }
    }

    @Test
    fun aNightOutOnTheLastDayCounts() = runTest {
        val bar = TripStop("Bar", null, 40.72, -74.0, "23:30", "01:10")
        val t = onTheMap(ONE_DAY.copy(sharedPlan = PLAN.copy(plan = GROUP_DAY.copy(stops = GROUP_DAY.stops + bar)), endsAt = "2026-12-24T06:10:00Z"))
        t.tick(TO_MIDNIGHT + 30 * 60_000) // half past midnight
        assertEquals(Triple(false, SwitchState.On, "Bar"), Triple(t.trip.over, t.trip.switchState, t.trip.card?.stop?.name))
        t.tick(40 * 60_000)
        assertEquals(true to SwitchState.Off, t.trip.over to t.trip.switchState)
    }

    @Test
    fun theLastDayAsksForNoNextDay() = runTest {
        val t = hosting(ONE_DAY.copy(sharedPlan = PLAN))
        t.tick(180 * 60_000)
        assertEquals(Triple(true, false, false), Triple(t.trip.dayDone, t.trip.awaitsNextDay, t.trip.over))
    }

    /** Started before there was one, or by an older app. Its strip goes with its day, but not while the others see this phone. */
    @Test
    fun aTripWithoutALastDay() = runTest {
        val t = onTheMap(HOSTED.copy(sharedPlan = PLAN))
        t.tick(TO_MIDNIGHT + 3_600_000)
        assertEquals(Triple(null, false, false), Triple(t.trip.trip?.lastDay, t.trip.over, t.trip.awaitsNextDay))
        assertEquals(SwitchState.On to CODE, t.trip.switchState to t.trip.running?.code)
        // Away for the night, and back: it still goes on, and it is said that it does.
        t.trip.offScreen()
        t.pass(9 * 3_600_000)
        t.trip.backOnScreen()
        t.fix()
        assertEquals(true to CODE, t.trip.isOnMap to t.trip.running?.code)
        t.trip.stopSharing()
        assertEquals(SwitchState.Off to null, t.trip.switchState to t.trip.running)
        // The host can give it one.
        t.trip.changeLastDay("2026-12-28")
        assertEquals("2026-12-28" to CODE, t.trip.trip?.lastDay to t.trip.running?.code)
        // Without one it is over when it is deleted.
        val old = hosting()
        old.tick(31 * A_DAY)
        assertTrue(old.trip.over)
    }

    @Test
    fun aNewPassIsKeptWhenTheTripLivesLonger() = runTest {
        val t = onTheMap(ONE_DAY)
        t.api.newPass = "pass-2"
        t.trip.refresh()
        assertEquals("pass-2", t.passes.all[CODE])
        t.trip.refresh()
        assertEquals("pass-2", t.api.trip.asked.last()[1])
        // Also with an answer that is too old to be shown.
        val slow = t.api.trip.later()
        val refreshing = t.ask { t.trip.refresh() }
        t.trip.stopSharing()
        t.api.newPass = "pass-3"
        slow.complete(t.api.current())
        refreshing.join()
        assertEquals("pass-3", t.passes.all[CODE])
        // And when it comes with the first look after Odyssey was closed.
        val again = again(t) { newPass = "pass-4" }
        assertEquals("pass-4", again.passes.all[CODE])
        again.trip.open(CODE)
        assertEquals("pass-4", again.api.trip.asked.last()[1])
    }

    @Test
    fun theStripSaysWhoSeesMe() = runTest {
        val t = hosting()
        assertFalse(t.trip.isOnMap)
        t.trip.startSharing()
        assertFalse(t.trip.isOnMap) // nobody sees them yet
        t.fix()
        t.trip.leaveView()
        assertTrue(t.trip.isOnMap)
        t.api.stopSharing.failsOnce(offline())
        t.trip.stopSharing()
        assertTrue(t.trip.isOnMap)
        t.tick()
        assertEquals(false to CODE, t.trip.isOnMap to t.trip.running?.code)

        // Without a signal the others go on seeing them, or will again.
        t.trip.startSharing()
        t.fix()
        t.lose(LocationError.Unavailable)
        t.api.goQuiet()
        t.tick()
        assertEquals(SwitchState.Paused to true, t.trip.switchState to t.trip.isOnMap)
        // An older position that this app does not renew: it sends nothing, and the trip's own screen says the rest.
        t.fix()
        t.tick()
        val later = again(t)
        later.trip.open(CODE)
        assertEquals(SwitchState.Old to false, later.trip.switchState to later.trip.isOnMap)
    }

    /** It can only be the host who ended a trip that was still going on. */
    @Test
    fun `a trip that was over is not said to have been ended by the host`() = runTest {
        val t = onTheMap(ONE_DAY)
        t.toLastSeconds()
        t.advance(1)
        t.told.clear()
        t.api.trip.answer = { throw ended() }
        t.trip.refresh()
        assertEquals(listOf("This trip has ended.") to false, t.texts to t.trip.endedByHost)
        assertTrue(t.trip.ended)
        assertEquals(null to emptyMap<String, String>(), t.trip.opened to t.passes.all.toMap())
    }

    // endregion

    // region Somebody far away

    @Test
    fun farAwayAWayInMinutesSaysNothing() = runTest {
        val t = looking()
        fun isAnswered(minutes: Int, meters: Double, estimated: Boolean) {
            t.api.memberRoute.answer = { t.api.routeTo(it[5] as Int).copy(minutes = minutes, distanceMeters = meters, estimated = estimated) }
        }
        fun way() = t.trip.card!!.let { it.way to ("travelmode" in it.directions) }
        isAnswered(181, 215_000.0, estimated = false)
        t.trip.setMode(TravelMode.Drive)
        assertEquals("You're about 220 km away." to false, way())
        // No way at all: across an ocean there is only a straight line.
        isAnswered(66_000, 5_570_400.0, estimated = true)
        t.trip.setMode(TravelMode.Walk)
        assertEquals("You're about 5,570 km away." to false, way())
        isAnswered(180, 200_000.0, estimated = false)
        t.trip.setMode(TravelMode.Drive)
        assertEquals("3 h drive for you." to true, way())
    }

    @Test
    fun `the map opens on the day of the group, not on half the world`() = runTest {
        val t = looking(
            AS_GUEST.copy(members = AS_GUEST.members + CLEO.copy(sharing = true, position = TripPosition(40.73, -73.99, 9, "2026-12-23T18:29:00Z"))),
            here = LISBON.coordinate,
        )
        val scene = assertNotNull(t.trip.mapScene)
        assertEquals(GROUP_DAY.stops.map { it.coordinate } + Coordinate(40.73, -73.99), scene.fit)
        // There all the same, for "Show everyone".
        assertEquals(listOf(LISBON.coordinate), scene.marks.map { it.at })
        // Without a day there is nothing else to open on.
        val none = looking(AS_GUEST.copy(sharedPlan = null), here = LISBON.coordinate)
        assertEquals(listOf(LISBON.coordinate), none.trip.mapScene?.fit)
    }

    /** Each request says where this person is, and is paid for. */
    @Test
    fun theWayIsAskedForOnTheTripScreenOnly() = runTest {
        val t = guest()
        fun walk() {
            t.here = t.here!!.let { it.copy(lat = it.lat + 0.002) } // 222 m
            t.trip.keepRoute()
            t.settle()
        }
        repeat(3) { walk() }
        t.trip.startSharing()
        t.fix()
        t.tick()
        assertTrue(t.api.memberRoute.asked.isEmpty())
        t.trip.stopSharing()
        t.trip.open(CODE)
        t.settle()
        assertEquals(1, t.api.memberRoute.asked.size)
        walk()
        assertEquals(2, t.api.memberRoute.asked.size)
        t.trip.leaveView()
        repeat(3) { walk() }
        assertEquals(2, t.api.memberRoute.asked.size)
    }

    // endregion

    // region Leaving, and the end

    @Test
    fun leavingTheViewKeepsTheTrip() = runTest {
        val t = Bench(this)
        t.passes.all[CODE] = "pass-host"
        t.trip.open(CODE)
        t.trip.startSharing()
        t.fix()
        t.trip.leaveView()
        assertFalse(t.trip.viewing)
        assertEquals(CODE, t.trip.trip?.code)
        assertEquals(listOf(CODE), t.trip.trips.map { it.code })
        t.tick()
        assertEquals(SwitchState.On, t.trip.switchState)
        assertEquals(1, t.watching)
        assertEquals("pass-host", t.passes.all[CODE])
        // Back in it, with no question asked and a fresh picture.
        val calls = t.api.trip.asked.size
        t.trip.open(CODE)
        assertEquals(calls + 1, t.api.trip.asked.size)
        assertTrue(t.trip.viewing)
    }

    @Test
    fun anEndedTripIsForgotten() = runTest {
        val t = Bench(this, signedIn = true, mine = listOf(makeTrip()))
        t.trip.restore()
        t.trip.open(CODE)
        t.trip.leaveView()
        t.api.trip.answer = { throw ended() }
        t.tick()
        assertNull(t.trip.trip)
        assertEquals(emptyList(), t.trip.trips)
        assertTrue(t.passes.all.isEmpty())
        assertTrue(t.isQuiet())
        // News, not an error, and it stays until it is read.
        assertEquals(listOf("The host ended this trip." to null), t.told.map { it.text to it.seconds })
        assertNull(t.trip.error)

        // On its own screen, the screen says it, and opening the link again does not invite.
        val onScreen = guest()
        onScreen.trip.open(CODE)
        onScreen.api.trip.answer = { throw ended() }
        onScreen.tick()
        assertEquals(null to true, onScreen.trip.trip to onScreen.trip.dead)
        onScreen.api.tripIsOpen.answer = { false }
        onScreen.trip.open(CODE)
        assertEquals(null to true, onScreen.trip.joining to onScreen.trip.dead)
    }

    @Test
    fun `an ended trip is noticed whatever was asked`() = runTest {
        for (asked in listOf("putPosition", "sharePlan", "memberRoute")) {
            val t = guest()
            when (asked) {
                "putPosition" -> t.api.putPosition.answer = { throw ended() }
                "sharePlan" -> t.api.sharePlan.answer = { throw ended() }
                else -> t.api.memberRoute.answer = { throw ended() }
            }
            t.trip.startSharing()
            t.fix()
            if (asked == "sharePlan") t.trip.sharePlan("x", GROUP_DAY)
            if (asked == "memberRoute") t.trip.showStop(0)
            t.settle()
            assertNull(t.trip.trip, asked)
            assertContains(t.texts, "The host ended this trip.", asked)
            assertEquals(0, t.watching, asked)
        }
    }

    // One failed request out of one every five seconds used to throw people out of a live trip.
    @Test
    fun `rides out a hiccup`() = runTest {
        val t = hosting()
        t.api.trip.answer = { throw ApiError("server_error", 503, "x") }
        t.tick()
        assertNotNull(t.trip.trip)
        assertNull(t.trip.error)
        assertEquals("pass-host", t.passes.all[CODE])
    }

    @Test
    fun `leaving is remembered by name, and 'Join again' goes back under the same name`() = runTest {
        val t = guest()
        t.trip.leave()
        assertNull(t.trip.trip)
        assertTrue(t.passes.all.isEmpty())
        assertEquals(KnownTrip(CODE, "SoHo, Dec 23", AS_GUEST.expiresAt), t.leftTrip.trip)
        val message = t.told.last()
        assertEquals("You left the trip. The same link lets you back in." to null, message.text to message.seconds)
        assertEquals("Join again", message.action?.label)
        assertTrue(message.holds())

        message.action!!.run()
        t.settle()
        assertFalse(message.holds())
        assertEquals(listOf<Any?>(CODE, "Ben"), t.api.joinTrip.asked.last())
        assertEquals(CODE, t.trip.trip?.code)
        assertTrue(t.trip.viewing)
        assertEquals(null to null, t.trip.left to t.leftTrip.trip)
    }

    /** Nobody can join it any more. */
    @Test
    fun leavingATripThatIsOverPromisesNothing() = runTest {
        val t = guest(AS_GUEST.endingOn(DATE, NEW_YORK))
        t.tick(TO_MIDNIGHT)
        assertTrue(t.trip.over)
        t.trip.leave()
        assertEquals("You left the trip." to null, t.told.last().text to t.told.last().action)
        assertEquals(null to null, t.trip.left to t.leftTrip.trip)
        assertEquals(Triple(null, null, 0), Triple(t.trip.trip, t.trip.opened, t.passes.all.size))
    }

    @Test
    fun aTripThatWasLeftIsForgottenAtItsEnd() = runTest {
        suspend fun left() = guest(LONG_AS_GUEST).also { it.trip.leave() }
        val looks: Map<String, suspend Bench.() -> Unit> = mapOf(
            "at a return" to {
                trip.offScreen()
                trip.backOnScreen()
                trip.restore()
            },
            "in the Menu" to { trip.menuOpened() },
        )
        for ((where, look) in looks) {
            val t = left()
            assertEquals(LONG_TRIP.endsAt, t.leftTrip.trip?.endsAt)
            t.look()
            assertEquals(CODE, t.trip.left?.code, where)
            t.pass(6 * A_DAY)
            t.look()
            assertEquals(null to null, t.trip.left to t.leftTrip.trip, where)
        }
        // And when Odyssey was closed in between.
        val before = left()
        for (days in listOf(1, 6)) {
            val next = Bench(this, since = before.now().plusMillis(days * A_DAY))
            next.leftTrip.trip = before.leftTrip.trip
            next.trip.begin()
            next.trip.restore()
            assertEquals(days == 1, next.trip.left != null)
        }
    }

    @Test
    fun `'Join again' without a connection keeps the offer`() = runTest {
        val t = guest()
        t.trip.leave()
        t.api.joinTrip.failsOnce(offline())
        t.trip.rejoin("Ben")
        assertEquals("You seem to be offline.", t.trip.error)
        assertNotNull(t.leftTrip.trip)
        assertFalse(t.trip.viewing)
    }

    @Test
    fun `'Join again' for a trip that is over says so, and the offer goes`() = runTest {
        val t = guest()
        t.trip.leave()
        t.api.joinTrip.failsOnce(gone())
        t.trip.rejoin("Ben")
        assertEquals("Your group trip is over.", t.texts.last())
        assertEquals(Triple(null, null, false), Triple(t.trip.left, t.leftTrip.trip, t.trip.dead))
        assertFalse(t.trip.viewing)

        // By its link, its screen says it.
        val byLink = guest()
        byLink.trip.leave()
        byLink.api.tripIsOpen.answer = { false }
        byLink.trip.open(CODE)
        assertEquals(true to null, byLink.trip.dead to byLink.leftTrip.trip)
        assertFalse("Your group trip is over." in byLink.texts)
    }

    @Test
    fun `a trip nobody can say anything about any more is over as well`() = runTest {
        val t = guest()
        t.api.trip.answer = { throw gone() }
        t.tick()
        assertNull(t.trip.trip)
        assertEquals(listOf("Your group trip is over."), t.texts)
        assertTrue(t.passes.all.isEmpty())
    }

    @Test
    fun `ended just as the switch was turned off`() = runTest {
        val t = onTheMap()
        t.api.stopSharing.answer = { throw ended() }
        t.trip.stopSharing()
        assertNull(t.trip.trip)
        assertEquals(listOf("The host ended this trip."), t.texts)
        assertEquals(SwitchState.Off, t.trip.switchState)
    }

    @Test
    fun `back to a trip that is open already shows it as it is`() = runTest {
        val t = onTheMap()
        t.trip.leaveView()
        val opening = t.ask { t.trip.open(CODE) }
        assertFalse(t.trip.opening)
        opening.join()
        assertTrue(t.trip.viewing)
        assertEquals(1, t.watching)
    }

    @Test
    fun `with no trip open there is nothing to ask`() = runTest {
        val t = Bench(this)
        t.trip.leave()
        t.trip.end()
        t.trip.rejoin("Ben")
        t.trip.sharePlan("x", GROUP_DAY)
        t.trip.unsharePlan()
        t.trip.changeLastDay(DATE)
        t.trip.showStop(0)
        t.trip.startSharing()
        t.trip.stopSharing()
        t.trip.refresh()
        t.trip.keepRoute()
        t.trip.offScreen()
        t.trip.backOnScreen()
        t.tick()
        assertTrue(t.api.isUntouched)
        assertEquals(listOf(emptyList<String>(), null, 0), listOf(t.texts, t.trip.error, t.watching))
    }

    @Test
    fun `coming back by the link takes the offer away too`() = runTest {
        val t = guest()
        t.trip.leave()
        t.trip.join(CODE, "Ben")
        assertNull(t.leftTrip.trip)
    }

    @Test
    fun `ending it is said, and leaves nothing to join again`() = runTest {
        val t = hosting()
        t.trip.end()
        assertEquals(listOf("The trip has ended for everyone."), t.texts)
        assertEquals(Triple(null, null, 0), Triple(t.trip.trip, t.leftTrip.trip, t.passes.all.size))
    }

    // Without a connection the person is still in it, and needs the pass to leave it with.
    @Test
    fun `keeps the trip until it has really happened`() = runTest {
        for (leaves in listOf(true, false)) {
            val t = hosting()
            t.api.leaveTrip.failsOnce(offline())
            t.api.endTrip.failsOnce(offline())
            if (leaves) t.trip.leave() else t.trip.end()
            assertNotNull(t.trip.trip)
            assertEquals("pass-host", t.passes.all[CODE])
            assertNull(t.trip.left)
            t.trip.retry()
            assertNull(t.trip.trip)
        }
    }

    @Test
    fun `out of it already is as good as leaving`() = runTest {
        val t = guest()
        t.api.leaveTrip.answer = { throw ApiError("not_a_member", 401, "x") }
        t.trip.leave()
        assertNull(t.trip.trip)
        assertNull(t.trip.error)
    }

    // endregion

    // region When somebody should not be there

    private fun reportedFor(vararg reasons: String) = HOSTED.copy(members = listOf(ANA_MEMBER, BEN_MEMBER.copy(reports = reasons.toList())))
    private val Bench.reports: List<Message> get() = told.filter { "reported" in it.text }

    @Test
    fun theOrganizerIsNotReportedToThemselves() = runTest {
        val guest = guest(AS_GUEST.copy(members = AS_GUEST.members + CLEO)).trip
        assertEquals(listOf(false, false, true), guest.members.map(guest::canReport))
        assertTrue(guest.canReportDay)
        val host = hosting(HOSTED.copy(sharedPlan = BY_BEN)).trip
        assertEquals(listOf(false, false), host.members.map(host::canReport))
        assertFalse(host.canReportDay)
        // Their own day is taken off, not reported.
        val own = guest(AS_GUEST.copy(sharedPlan = BY_BEN)).trip
        assertTrue(own.canTakeOff && !own.canReportDay)
    }

    @Test
    fun theOrganizerIsToldWhatAndNotByWhom() = runTest {
        val t = hosting()
        t.api.server = reportedFor("offensive")
        t.tick()
        t.tick()
        val first = t.reports.single()
        assertEquals("Somebody reported Ben." to null, first.text to first.seconds)
        first.action!!.run()
        assertEquals("Look" to (CODE to BEN_MEMBER.id), first.action.label to t.looked.single())
        // A new reason is news again, one that is not known yet as well.
        t.api.server = reportedFor("offensive", "spam")
        t.tick()
        assertEquals(2, t.reports.size)
        assertEquals("offensive name or words, something else", reported(t.trip.members[1].reports))
        // Looked at from the list: then there is nothing to look into any more.
        assertTrue(t.reports.last().holds())
        assertTrue(t.trip.dismissReports(t.trip.members[1]))
        assertEquals(listOf<Any?>(CODE, "pass-host", BEN_MEMBER.id), t.api.dismissReports.asked.single())
        assertFalse(t.reports.last().holds())
        // That says nothing: the row and the sheet do.
        assertEquals("Somebody reported Ben.", t.texts.last())
    }

    @Test
    fun `the organizer is told by the first answer after a new launch, and once`() = runTest {
        val t = again(hosting(), reportedFor("unkind"))
        assertNull(t.trip.trip)
        assertEquals(listOf("Somebody reported Ben."), t.texts)
        assertTrue(t.told.single().holds())
        t.trip.open(CODE)
        t.tick()
        assertEquals(1, t.reports.size)
        // Also when they have gone on to another trip.
        t.alsoIn(porto, "pass-porto")
        t.trip.open(OTHER)
        assertTrue(t.told.first().holds())
    }

    @Test
    fun `nobody else is told of a report, whatever an answer says`() = runTest {
        val t = guest()
        t.api.server = t.api.server.copy(members = t.api.server.members.map { it.copy(reports = listOf("unkind")) }, sharedPlan = PLAN.copy(reports = listOf("other")))
        t.tick()
        assertEquals(listOf("unkind"), t.trip.host!!.reports)
        assertTrue(t.reports.isEmpty())
    }

    @Test
    fun aPersonIsReportedWithTwoTaps() = runTest {
        val t = guest(AS_GUEST.copy(members = AS_GUEST.members + CLEO))
        assertTrue(t.trip.report(CLEO, ReportReason.Offensive))
        assertEquals(listOf<Any?>(CODE, "pass-guest", CLEO.id, ReportReason.Offensive), t.api.report.asked.single())
        val said = t.told.last()
        assertEquals(Triple("Ana sees this now.", "Block Cleo", 12), Triple(said.text, said.action?.label, said.seconds))
        said.action!!.run()
        t.settle()
        assertEquals(listOf<Any?>(CODE, "pass-guest", CLEO.id, true), t.api.setBlocked.asked.single())
        assertEquals("You and Cleo don't see each other on the map any more.", t.texts.last())
        // Whoever is blocked already needs no button for it, and a day cannot be.
        t.trip.report(t.trip.members[2], ReportReason.Stranger)
        assertNull(t.told.last().action)
        t.trip.report(null, ReportReason.Unkind)
        assertEquals("Ana sees this now." to null, t.told.last().let { it.text to it.action })
        assertEquals(listOf<Any?>(CODE, "pass-guest", null, ReportReason.Unkind), t.api.report.asked.last())
    }

    @Test
    fun `a report that did not get there can be sent again`() = runTest {
        val t = guest()
        t.api.report.failsOnce(offline())
        assertFalse(t.trip.report(t.trip.host, ReportReason.Unkind))
        assertEquals("You seem to be offline." to true, t.trip.error to t.trip.canRetry)
        assertTrue(t.texts.isEmpty())
        t.trip.retry()
        assertEquals(List(2) { listOf<Any?>(CODE, "pass-guest", ANA_MEMBER.id, ReportReason.Unkind) }, t.api.report.asked.toList())
        assertNull(t.trip.error)
        // They have left meanwhile: once more would change nothing.
        t.api.report.failsOnce(ApiError("not_in_trip", 404, "That person is not in this trip any more."))
        assertFalse(t.trip.report(t.trip.host, ReportReason.Unkind))
        assertEquals("That person is not in this trip any more." to false, t.trip.error to t.trip.canRetry)
        assertNotNull(t.trip.trip)
    }

    @Test
    fun blockedPeopleDoNotSeeEachOther() = runTest {
        val seen = ANA_MEMBER.copy(isYou = false, sharing = true, position = TripPosition(FIX.lat, FIX.lng, 12, "2026-12-23T18:30:00Z"))
        val t = guest(AS_GUEST.copy(members = listOf(seen, BEN_MEMBER.copy(isYou = true))))
        assertEquals("On the map" to 1, t.trip.host!!.status to t.trip.pins.size)
        assertTrue(t.trip.setBlocked(t.trip.host!!, true))
        assertEquals("Blocked" to 0, t.trip.host!!.status to t.trip.pins.size)
        assertTrue(t.trip.setBlocked(t.trip.host!!, false))
        assertEquals("Not on the map" to "You and Ana see each other on the map again.", t.trip.host!!.status to t.texts.last())
        assertEquals(listOf<Any?>(CODE, "pass-guest", ANA_MEMBER.id, false), t.api.setBlocked.asked.last())
    }

    @Test
    fun `removingClosesTheInvite, theInviteOpensAgain`() = runTest {
        val t = hosting()
        // An older server says nothing about it.
        assertTrue(t.trip.inviteOpen)
        assertTrue(t.trip.removeMember(BEN_MEMBER))
        assertEquals(listOf<Any?>(CODE, "pass-host", BEN_MEMBER.id), t.api.removeMember.asked.single())
        assertEquals(listOf("Ana"), t.trip.members.map { it.displayName })
        assertEquals("Ben is out of the trip." to false, t.texts.last() to t.trip.inviteOpen)
        assertTrue(t.trip.openInvite())
        assertEquals("The link lets people in again." to true, t.texts.last() to t.trip.inviteOpen)
    }

    @Test
    fun aReportedDayIsTakenOffOrKept() = runTest {
        for (kept in listOf(true, false)) {
            val t = hosting(HOSTED.copy(sharedPlan = PLAN.copy(reports = listOf("unkind"))))
            val told = t.told.single()
            assertEquals("Somebody reported the day.", told.text)
            told.action!!.run()
            assertEquals(CODE to null, t.looked.single())
            if (kept) assertTrue(t.trip.dismissReports(null)) else t.trip.unsharePlan()
            assertEquals(kept, t.trip.plan != null)
            assertTrue(t.trip.trip!!.sharedPlan?.reports.isNullOrEmpty())
            assertFalse(told.holds())
        }
    }

    @Test
    fun whoWasRemovedIsToldSo() = runTest {
        fun out() = ApiError("not_a_member", 404, "You are not part of this trip.")
        val t = onTheMap()
        t.api.trip.answer = { throw out() }
        t.api.putPosition.answer = { throw out() }
        t.tick()
        assertEquals(Triple(null, 0, 0), Triple(t.trip.trip, t.watching, t.passes.all.size))
        assertEquals("You're not in the group trip any more." to null, t.told.last().let { it.text to it.seconds })
        assertTrue(t.trip.removed)
        assertTrue(t.isQuiet())

        // On its own screen, the screen says it; and a link that is opened next is another matter.
        val onScreen = looking()
        onScreen.api.trip.answer = { throw out() }
        onScreen.tick()
        assertEquals(Triple(true, true, true), onScreen.trip.run { Triple(dead, ended, removed) })
        assertTrue(onScreen.texts.isEmpty())
        onScreen.api.tripIsOpen.answer = { false }
        onScreen.trip.open(CODE)
        assertEquals(true to false, onScreen.trip.dead to onScreen.trip.removed)

        // A pass that is bad says nothing about the trip.
        val old = guest()
        old.api.trip.answer = { throw ApiError("not_a_member", 401, "That trip pass is not valid any more.") }
        old.tick()
        assertEquals(listOf("Your group trip is over.") to false, old.texts to old.trip.removed)
    }

    // endregion

    // region A message stays until it has been dealt with

    @Test
    fun `through the refreshes that follow, and through what works about something else`() = runTest {
        val t = guest(AS_GUEST.copy(sharedPlan = BY_BEN))
        t.api.unsharePlan.failsOnce(offline())
        t.trip.unsharePlan()
        t.tick()
        t.trip.showStop(0)
        assertEquals("You seem to be offline.", t.trip.error)
        t.trip.dismissError()
        assertNull(t.trip.error)
    }

    @Test
    fun `trouble in the background does not talk over it`() = runTest {
        val t = onTheMap()
        t.api.sharePlan.failsOnce(ApiError("server_error", 500, "x"))
        t.trip.sharePlan("x", GROUP_DAY)
        val said = assertNotNull(t.trip.error)
        t.api.putPosition.answer = { throw offline() }
        t.fix()
        t.tick()
        assertEquals(said, t.trip.error)
    }

    @Test
    fun `trouble sending a position is over once one gets through`() = runTest {
        val t = hosting()
        t.trip.startSharing()
        t.api.putPosition.failsOnce(offline())
        t.fix()
        assertEquals("You seem to be offline.", t.trip.error)
        t.tick()
        assertNull(t.trip.error)
        assertEquals(SwitchState.On, t.trip.switchState)
    }

    // endregion

    // region The account

    @Test
    fun `is picked up from the last visit with its trips`() = runTest {
        val t = Bench(this, signedIn = true, mine = listOf(makeTrip()))
        t.trip.restore()
        assertEquals(ANA to true, t.trip.account to t.trip.isSignedIn)
        assertEquals(1, t.trip.trips.size)
        // Known, not opened: nobody is watched, and nobody is told anything.
        assertNull(t.trip.trip)
    }

    @Test
    fun `signing in loads the trips of that account`() = runTest {
        val t = Bench(this, mine = listOf(makeTrip()))
        t.api.signIn.failsOnce(offline())
        t.trip.signIn("google", "token-1", null)
        assertEquals(null to "You seem to be offline.", t.trip.account to t.trip.error)
        t.trip.retry()
        assertEquals(listOf<Any?>("google", "token-1", null), t.api.signIn.asked.last())
        assertEquals(ANA to 1, t.trip.account to t.trip.myTrips.size)
    }

    @Test
    fun `a sign in the server refuses is nobody not reaching it is asked again`() = runTest {
        val refused = Bench(this, signedIn = true)
        refused.api.me.answer = { throw ApiError("sign_in_required", 401, "x") }
        refused.trip.restore()
        assertNull(refused.trip.account)

        val away = Bench(this, signedIn = true)
        away.api.me.failsOnce(offline())
        away.trip.restore()
        assertNull(away.trip.account)
        away.trip.restore()
        assertEquals(ANA, away.trip.account)
    }

    @Test
    fun `a sign-in that has run out is noticed when something is asked for`() = runTest {
        val t = Bench(this, signedIn = true)
        t.trip.restore()
        assertTrue(t.trip.isSignedIn)
        t.api.createTrip.once {
            t.api.isSignedIn = false // the client lets go of it by itself
            throw ApiError("sign_in_required", 401, "Sign in to do that.")
        }
        t.trip.create("Porto")
        assertFalse(t.trip.isSignedIn)
        assertNotNull(t.trip.error)
    }

    @Test
    fun `offers only the ways of signing in there are`() = runTest {
        for (has in listOf(listOf("google"), listOf("apple", "google"), emptyList())) {
            val t = Bench(this)
            t.api.signInProviders = has
            t.trip.restore()
            assertEquals(has, t.trip.providers)
        }
    }

    // The client learns them from an anonymous session, and a launch that starts signed in never asks for one.
    @Test
    fun `still offers them after signing out, also when they were not known before`() = runTest {
        val t = Bench(this, signedIn = true)
        t.api.signInProviders = emptyList()
        t.api.loadProviders.answer = { throw offline() }
        t.trip.restore()
        assertEquals(emptyList(), t.trip.providers)
        t.api.signInProviders = listOf("google")
        t.trip.signOut()
        assertEquals(listOf("google"), t.trip.providers)
    }

    // endregion

    // region Signing out leaves nothing behind for the next person

    // After "Sign out" the trip was still open, with everyone on it, and the signed-out phone could
    // end it for all of them.
    private suspend fun TestScope.signedInHost() = Bench(this, signedIn = true, mine = listOf(makeTrip())).also {
        it.trip.restore()
        it.trip.create("SoHo, Dec 23")
        it.passes.all[OTHER] = "pass-of-another-trip"
    }

    @Test
    fun signOutForgetsPassesAndClosesTheTrip() = runTest {
        val t = signedInHost()
        t.trip.startSharing()
        t.fix()
        t.trip.signOut()
        assertNull(t.trip.account)
        assertNull(t.trip.trip)
        assertEquals(emptyList(), t.trip.trips)
        assertTrue(t.passes.all.isEmpty())
        assertEquals(0, t.watching)
        // The day that was being put together was theirs too.
        assertEquals(1, t.daysForgotten)
        // Off the map while the pass is still in hand; its answer does not open the trip again.
        t.settle()
        assertEquals(listOf(listOf<Any?>(CODE, "pass-host"), listOf<Any?>(OTHER, "pass-of-another-trip")), t.api.stopSharing.asked)
        assertNull(t.api.yours)
        assertNull(t.trip.trip)
        assertTrue(t.isQuiet())

        // The same link again: a stranger to this trip.
        t.api.trip.asked.clear()
        t.trip.open(CODE)
        assertTrue(t.api.trip.asked.isEmpty())
        assertEquals(CODE to "", t.trip.joining to t.trip.inviteName)
    }

    @Test
    fun `forgets the trip it offered to go back to`() = runTest {
        val t = signedInHost()
        t.trip.leave()
        t.trip.signOut()
        assertEquals(null to null, t.trip.left to t.leftTrip.trip)
    }

    @Test
    fun `answers still on their way bring nothing back`() = runTest {
        val t = signedInHost()
        val picture = t.api.trip.later()
        val refreshing = t.ask { t.trip.refresh() }
        val list = t.api.myTrips.later()
        val creating = t.ask { t.trip.create("Porto") }
        t.settle()
        t.trip.signOut()
        picture.complete(makeTrip())
        list.complete(listOf(makeTrip()))
        listOf(refreshing, creating).joinAll()
        assertNull(t.trip.trip)
        assertEquals(emptyList(), t.trip.myTrips)
    }

    @Test
    fun `failures still on their way are nobody's any more`() = runTest {
        val t = onTheMap(signedIn = true)
        val slow = CompletableDeferred<Unit>()
        val late: suspend (List<Any?>) -> Trip = {
            slow.await()
            throw ended()
        }
        t.api.trip.answer = late
        t.api.putPosition.answer = late
        t.api.sharePlan.answer = late
        t.fix()
        t.tick()
        val sharing = t.ask { t.trip.sharePlan("x", GROUP_DAY) }
        t.trip.signOut()
        slow.complete(Unit)
        sharing.join()
        t.settle()
        assertEquals(listOf(null, false, emptyList<String>()), listOf(t.trip.error, t.trip.dead, t.texts))
    }

    @Test
    fun `so does deleting the account, once it has really happened`() = runTest {
        val t = signedInHost()
        t.api.deleteAccount.failsOnce(offline())
        t.trip.deleteAccount()
        assertEquals(ANA, t.trip.account)
        assertEquals(0, t.daysForgotten)
        t.trip.retry()
        assertEquals(Triple(null, null, 0), Triple(t.trip.account, t.trip.trip, t.passes.all.size))
        assertTrue(t.isQuiet())
        assertEquals(1, t.daysForgotten)
    }

    // endregion

    // region After Odyssey was closed

    /** A pass as the server makes them, for a trip that is over at that time. */
    private fun passUntil(expiry: String): String {
        fun part(json: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(json.encodeToByteArray())
        return "${part("{\"alg\":\"HS256\"}")}.${part("{\"typ\":\"trip\",\"exp\":${Instant.parse(expiry).epochSecond}}")}.signature"
    }

    /** The same phone, and Odyssey opened again. */
    private suspend fun TestScope.again(before: Bench, trip: Trip = before.api.server, signedIn: Boolean = false, prepare: FakeTripApi.() -> Unit = {}) =
        Bench(this, trip, signedIn, since = before.now()).also {
            it.passes.all += before.passes.all
            it.passes.known = before.passes.known
            it.api.prepare()
            it.trip.begin()
            it.trip.restore()
            it.settle()
        }

    @Test
    fun aTripIsFoundAgainAfterAReload() = runTest {
        for (first in listOf(hosting(), guest())) {
            val t = again(first)
            assertEquals(KnownTrip(CODE, "SoHo, Dec 23"), t.trip.running)
            assertEquals(listOf(CODE), t.trip.trips.map { it.code })
            // Looked at once, and not opened: no screen, and nothing that goes on asking.
            assertNull(t.trip.trip)
            assertEquals(1, t.api.trip.asked.size)
            assertTrue(t.isQuiet())
            t.trip.open(CODE)
            assertEquals(CODE, t.trip.trip?.code)
            assertNull(t.trip.joining)
        }
        // Whose trip it is says whose day it is.
        assertEquals(CODE, again(hosting()).trip.hosted?.code)

        assertNull(again(guest()).trip.hosted)
        // Nobody can be reached: its name is known all the same.
        val offline = again(hosting()) { trip.answer = { throw offline() } }
        assertEquals(CODE to "SoHo, Dec 23", offline.trip.running?.let { it.code to it.name })
        assertNull(offline.trip.error)
        // Left, or over meanwhile: not found again.
        val left = hosting()
        left.trip.leave()
        assertNull(again(left).trip.running)
        val over = again(hosting()) { trip.answer = { throw ended() } }
        assertNull(over.trip.running)
        assertNull(over.passes.last)
        assertTrue(over.passes.all.isEmpty())
        assertTrue(over.texts.isEmpty())
    }

    @Test
    fun aRememberedTripIsAskedForAtEveryReturn() = runTest {
        val first = guest(AS_GUEST.endingOn(DATE, NEW_YORK))
        val t = again(first)
        assertEquals(1, t.api.trip.asked.size)
        // In the evening the host makes it longer, and an old question still hangs.
        t.trip.offScreen()
        t.api.server = t.api.server.endingOn("2026-12-28", NEW_YORK)
        t.pass(TO_MIDNIGHT + 9 * 3_600_000)
        t.trip.backOnScreen()
        t.trip.restore()
        assertEquals(CODE to "2026-12-28", t.trip.running?.code to t.trip.trips.single().lastDay)
        assertEquals(2, t.api.trip.asked.size)
        t.trip.restore()
        assertEquals(2, t.api.trip.asked.size)
        val hanging = t.api.trip.later()
        for (n in 1..2) {
            t.trip.offScreen()
            t.trip.backOnScreen()
            t.ask { t.trip.restore() }
            t.settle()
        }
        assertEquals(4, t.api.trip.asked.size)
        hanging.complete(first.api.server)
        t.settle()
        assertEquals("2026-12-28", t.trip.trips.single().lastDay)

        // Without a signal its end is known all the same: the strip goes, and stays away.
        val offline = again(first) { trip.answer = { throw offline() } }
        assertEquals(CODE, offline.trip.running?.code)
        offline.tick(TO_MIDNIGHT)
        offline.trip.tick()
        assertEquals(null to CODE, offline.trip.running to offline.trip.opened?.code)
    }

    @Test
    fun aTripWhoseDayHasPassedIsNotRunning() = runTest {
        val t = guest()
        assertEquals(CODE, t.trip.running?.code)
        t.pass(11 * 3_600_000L) // half past midnight at the place
        t.trip.refresh()
        assertNull(t.trip.running)
        // It is still in the list of trips, for somebody who wants to look.
        assertEquals(listOf(CODE), t.trip.trips.map { it.code })
        // The same when Odyssey is opened again, also before anything has been heard of it.
        val offline = again(t) { trip.answer = { throw offline() } }
        assertNull(offline.trip.running)
        assertEquals(CODE, offline.trip.opened?.code)
        // A trip without a day has none that could pass.
        val open = hosting()
        open.pass(48 * 3_600_000L)
        open.trip.tick()
        assertEquals(CODE, open.trip.running?.code)
    }

    @Test
    fun aTripThatIsOverIsNotAskedForEveryFiveSeconds() = runTest {
        val t = guest()
        assertFalse(t.isQuiet())
        t.pass(11 * 3_600_000L)
        assertTrue(t.isQuiet())
        // Back in Odyssey it is looked at once: the host can have put another day on it.
        t.trip.offScreen()
        val before = t.api.trip.asked.size
        t.trip.backOnScreen()
        assertEquals(before + 1, t.api.trip.asked.size)
        assertTrue(t.isQuiet())
        // Its own screen follows what the others do.
        t.trip.open(CODE)
        assertFalse(t.isQuiet())
        t.trip.leaveView()
        assertTrue(t.isQuiet())
        // The same for one that is opened when it is over already.
        val late = Bench(this, AS_GUEST)
        late.pass(11 * 3_600_000L)
        late.trip.join(CODE, "Ben")
        assertTrue(late.isQuiet())
    }

    @Test
    fun aPositionStillOnTheMapOfATripThatIsOverIsTakenOffAllTheSame() = runTest {
        val t = guest()
        t.trip.startSharing()
        t.fix()
        t.api.stopSharing.failsOnce(offline())
        t.trip.stopSharing()
        assertEquals(SwitchState.Stuck, t.trip.switchState)
        t.tick(11 * 3_600_000L)
        assertNull(t.trip.running)
        assertEquals(2, t.api.stopSharing.asked.size)
        assertNull(t.api.yours)
    }

    @Test
    fun `the day of the host still goes to the group after a new launch`() = runTest {
        val t = again(hosting())
        t.trip.sharePlan("A day out, Dec 23", GROUP_DAY)
        assertEquals(CODE, t.trip.trip?.code)
        assertEquals(1, t.api.sharePlan.asked.size)
        // Without a connection it says so, and can be tried again.
        val offline = again(hosting())
        offline.api.trip.failsOnce(offline())
        offline.trip.sharePlan("A day out, Dec 23", GROUP_DAY)
        assertTrue(offline.api.sharePlan.asked.isEmpty())
        offline.trip.retry()
        assertEquals(1, offline.api.sharePlan.asked.size)
    }

    @Test
    fun anOldPositionIsNotOn() = runTest {
        val before = onTheMap()
        val t = again(before)
        t.trip.open(CODE)
        assertEquals(SwitchState.Old, t.trip.switchState)
        // The last one was at 6:30 PM by the clock of this phone, and is seen for five minutes.
        assertEquals("6:35${S}PM", t.trip.seenUntil)
        // Unless the trip is over before that.
        val short = again(before, before.api.server.copy(endsAt = "2026-12-23T18:32:00Z"))
        short.trip.open(CODE)
        assertEquals("6:32${S}PM", short.trip.seenUntil)
        assertEquals(0, t.watching)
        assertTrue(t.api.putPosition.asked.isEmpty())
        // Turned on, it is a new position again.
        t.trip.startSharing()
        assertEquals(SwitchState.On, t.trip.switchState)
        t.fix()
        assertEquals(SwitchState.On to 1, t.trip.switchState to t.api.putPosition.asked.size)
        // Left alone it is nobody's any more.
        val idle = again(before)
        idle.trip.open(CODE)
        idle.api.goQuiet()
        idle.tick(6 * 60_000)
        assertEquals(SwitchState.Off, idle.trip.switchState)
        assertNull(idle.trip.seenUntil)
    }

    @Test
    fun passesOfTripsThatAreOverGo() = runTest {
        val t = Bench(this)
        val good = passUntil("2026-12-23T19:00:00Z")
        t.passes.all += mapOf(OTHER to passUntil("2026-12-23T18:29:00Z"), CODE to good, "ODD" to "not.a.pass", "OLD" to "pass-host")
        t.passes.known = listOf(KnownTrip(OTHER, "Over"))
        t.trip.begin()
        // What cannot be read is for the server to say.
        assertEquals(mapOf(CODE to good, "ODD" to "not.a.pass", "OLD" to "pass-host"), t.passes.all.toMap())
        assertNull(t.passes.last)
        assertNull(t.trip.running)
    }

    @Test
    fun onlyTheTripOpenedLastCounts() = runTest {
        val t = Bench(this)
        t.passes.all += mapOf(OTHER to "pass-other", CODE to "pass-host")
        val slow = t.api.trip.later()
        val first = t.ask { t.trip.open(OTHER) }
        t.settle()
        t.trip.open(CODE)
        slow.complete(makeTrip().copy(code = OTHER, name = "Lisbon"))
        first.join()
        t.settle()
        assertEquals(listOf(CODE, false, false), listOf(t.trip.trip?.code, t.trip.opening, t.trip.busy))
        assertEquals(CODE, t.passes.last?.code)

        // Nor does one count that somebody has gone back from.
        val left = Bench(this)
        left.passes.all[CODE] = "pass-host"
        val late = left.api.trip.later()
        val opening = left.ask { left.trip.open(CODE) }
        left.settle()
        left.trip.leaveView()
        late.complete(makeTrip())
        opening.join()
        assertEquals(listOf(null, false, false), listOf(left.trip.trip, left.trip.opening, left.trip.busy))
    }

    @Test
    fun `joined all the same after they had gone on to another the pass is kept`() = runTest {
        val t = Bench(this)
        t.passes.all[OTHER] = "pass-other"
        t.trip.open(CODE)
        val slow = t.api.joinTrip.later()
        val joining = t.ask { t.trip.join(CODE, "Ben") }
        t.settle()
        t.api.trip.once { makeTrip().copy(code = OTHER, name = "Lisbon") }
        t.trip.open(OTHER)
        slow.complete(TripResponse(AS_GUEST, "pass-guest"))
        joining.join()
        assertEquals(OTHER, t.trip.trip?.code)
        // Without it they would be a second pin the next time.
        assertEquals("pass-guest", t.passes.all[CODE])
    }

    /** The server takes the person out of all of them in the same step: one of them can be one it knows no account for. */
    @Test
    fun deletingTheAccountLeavesEveryTrip() = runTest {
        val t = signedInHost()
        t.passes.all[OTHER] = "pass-other"
        t.trip.deleteAccount()
        t.settle()
        assertEquals(listOf(setOf("pass-host", "pass-other")), t.api.deleteAccount.asked.map { it.toSet() })
        assertTrue(t.api.leaveTrip.asked.isEmpty())
        assertGone(t)

        // Signing out leaves nothing: they may want to come back.
        val out = signedInHost()
        out.trip.signOut()
        out.settle()
        assertTrue(out.api.leaveTrip.asked.isEmpty())
    }

    private fun assertGone(t: Bench) {
        assertEquals(listOf(null, null, null, null), t.trip.run { listOf(account, trip, running, error) })
        assertEquals(false to emptyList(), t.trip.isSignedIn to t.trip.trips)
        assertEquals(emptyMap<String, String>() to null, t.passes.all.toMap() to t.passes.last)
        assertEquals(1, t.daysForgotten)
    }

    @Test
    fun aLostAnswerToTheDeletionIsADeletion() = runTest {
        val t = signedInHost()
        t.api.deleteAccount.failsOnce(ApiError(ApiError.LOST, message = "The connection was lost."))
        t.trip.deleteAccount()
        assertNotNull(t.trip.error)
        // It had got through: there is nobody of that name any more.
        t.api.deleteAccount.failsOnce(ApiError("sign_in_required", 401, "That account no longer exists."))
        t.trip.deleteAccount()
        t.settle()
        assertGone(t)
    }

    @Test
    fun aFailedDeletionKeepsEverything() = runTest {
        val outOfDate = ApiError("token_expired", 401, "x")
        for (error in listOf(offline(), broken(), outOfDate)) {
            val t = signedInHost()
            t.api.deleteAccount.once {
                // What the client does with a sign-in that has run out.
                if (error === outOfDate) t.api.isSignedIn = false
                throw error
            }
            t.trip.deleteAccount()
            t.settle()
            assertNotNull(t.trip.error, error.code)
            assertEquals(CODE, t.trip.trip?.code, error.code)
            assertEquals(mapOf(CODE to "pass-host", OTHER to "pass-of-another-trip"), t.passes.all.toMap())
            assertEquals(0, t.daysForgotten)
            // The sign-in has to be a new one; whose account it is has not changed.
            assertEquals(error !== outOfDate, t.trip.isSignedIn)
        }
        assertEquals("Your sign-in has run out. Sign in again, then try once more.", outOfDate.userMessage)
    }

    /** Odyssey was closed and opened again, and the trip was not. */
    @Test
    fun signingOutTakesTheLastPositionOffTheMap() = runTest {
        val before = onTheMap(signedIn = true)
        val t = again(before, signedIn = true)
        assertNull(t.trip.trip)
        assertNotNull(t.trip.resting?.you?.position)
        t.trip.signOut()
        t.settle()
        assertEquals(listOf(listOf<Any?>(CODE, "pass-host")), t.api.stopSharing.asked)
        assertNull(t.api.yours)
        assertEquals(emptyMap<String, String>() to null, t.passes.all.toMap() to t.trip.trip)

        // Nobody could be asked whether the others still see them: then they are taken off all the same.
        val offline = again(before, signedIn = true) { trip.answer = { throw offline() } }
        offline.trip.signOut()
        offline.settle()
        assertEquals(1, offline.api.stopSharing.asked.size)

        // Not on the map as far as this phone knows. That can be old, so it is made sure of all the same.
        val off = again(hosting(signedIn = true), signedIn = true)
        off.trip.signOut()
        off.settle()
        assertEquals(1, off.api.stopSharing.asked.size)
    }

    @Test
    fun `the times of a stop say which day they are for, and what is over`() = runTest {
        val today = guest(AS_GUEST, zone = LISBON_ZONE)
        assertEquals("The group is there 1:42 – 3:12${S}PM.", today.trip.card?.time)
        today.trip.showStop(0)
        assertEquals("The group was there 11:50${S}AM – 1:20${S}PM.", today.trip.card?.time)
        val tomorrow = guest(AS_GUEST.copy(sharedPlan = PLAN.copy(plan = GROUP_DAY.copy(date = "2026-12-24"))))
        assertEquals("The group is there Thu, Dec 24, 11:50${S}AM – 1:20${S}PM.", tomorrow.trip.card?.time)
    }

    // endregion
}
