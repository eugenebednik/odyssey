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
    ) {
        private var extra = 0L

        /** 13:30 in New York when the test starts. */
        private fun now(): Instant = Instant.parse("2026-12-23T18:30:00Z").plusMillis(extra + test.testScheduler.currentTime)

        val api = FakeTripApi(trip, signedIn, mine, ::now)
        val location = FakeLocation()
        val passes = MemoryPasses()
        val leftTrip = MemoryLeftTrip()
        val told = mutableListOf<Message>()
        val texts: List<String> get() = told.map { it.text }
        var daysForgotten = 0
        val trip = TripModel(
            api, location, passes, leftTrip, test.backgroundScope, permission = { permission }, here = { here }, travelMode = { TravelMode.Walk },
            timeFormat = { TimeFormat.H12 }, tell = { told += it }, forgetDay = { daysForgotten += 1 }, now = ::now, deviceZone = { ZoneId.of(zone) },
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

    /** Ben, who came by the link, in a trip that has a day. */
    private suspend fun TestScope.guest(trip: Trip = AS_GUEST, here: Coordinate? = HERE, zone: String = LISBON_ZONE) = Bench(this, trip, here = here, zone = zone).also {
        it.trip.join(CODE, "Ben")
        it.settle()
    }

    private suspend fun TestScope.onTheMap(signedIn: Boolean = false, permission: PermissionState? = null) =
        hosting(signedIn = signedIn, permission = permission).also {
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
        t.trip.stopWatching()
        t.trip.resumeSharing()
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
        t.trip.resumeSharing()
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
        val t = guest()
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
        val t = guest()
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
        val t = guest()
        t.trip.showStop(2)
        assertEquals(Triple(3, false, "14 min walk for you."), t.trip.card!!.let { Triple(it.number, it.isNext, it.way) })
        assertEquals(1, t.trip.nextIndex)
        t.trip.showStop(1)
        assertEquals(2 to true, t.trip.card!!.let { it.number to it.isNext })
        t.tick(105 * 60_000)
        assertEquals(2, t.trip.cardIndex)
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
        val t = guest()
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
        val t = guest()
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
        val t = guest(here = null)
        assertTrue(t.api.memberRoute.asked.isEmpty())
        assertNull(t.trip.card!!.way)
        t.here = HERE
        t.trip.keepRoute()
        t.settle()
        assertEquals("14 min walk for you.", t.trip.card?.way)

        val none = guest(AS_GUEST.copy(sharedPlan = null))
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
        val byRefresh = guest()
        byRefresh.api.server = byRefresh.api.server.copy(sharedPlan = null)
        byRefresh.tick()
        // Somebody who is sharing hears it from the answer to their own position.
        val byPosition = guest()
        byPosition.trip.startSharing()
        byPosition.api.server = byPosition.api.server.copy(sharedPlan = null)
        byPosition.fix()
        // The one who took it off.
        val byHand = guest(AS_GUEST.copy(sharedPlan = BY_BEN))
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
        val t = guest()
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
    fun `sending one - the first is no news, a later one is`() = runTest {
        val t = hosting()
        t.trip.sharePlan("SoHo, Dec 23", GROUP_DAY)
        assertEquals(listOf(listOf<Any?>(CODE, "pass-host", "SoHo, Dec 23", GROUP_DAY)), t.api.sharePlan.asked)
        assertEquals(GROUP_DAY, t.trip.plan)
        assertEquals(emptyList(), t.texts)
        t.pass(60_000)
        t.trip.sharePlan("SoHo, Dec 23", GROUP_DAY.copy(mode = TravelMode.Drive))
        assertEquals(listOf("The group sees this day now."), t.texts)
    }

    // endregion

    // region Starting a trip

    @Test
    fun `started around a day in one step`() = runTest {
        val t = Bench(this, signedIn = true)
        assertTrue(t.trip.createAround("Museums with Ben", "SoHo, Dec 23", GROUP_DAY))
        assertEquals(listOf("Museums with Ben"), t.api.createTrip.asked)
        assertEquals(GROUP_DAY, t.trip.plan)
        assertTrue(t.trip.viewing)
    }

    @Test
    fun `without a connection nothing happened and it can be tried again`() = runTest {
        val t = Bench(this, signedIn = true)
        t.api.createTrip.failsOnce(offline())
        assertFalse(t.trip.createAround("Museums with Ben", "SoHo, Dec 23", GROUP_DAY))
        assertNull(t.trip.trip)
        assertFalse(t.trip.viewing)
        t.trip.retry()
        assertEquals("Museums with Ben", t.api.createTrip.asked.last())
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
        assertEquals(KnownTrip(CODE, "SoHo, Dec 23"), t.leftTrip.trip)
        val message = t.told.last()
        assertEquals("You left the trip. The same link lets you back in." to null, message.text to message.seconds)
        assertEquals("Join again", message.action?.label)

        message.action!!.run()
        t.settle()
        assertEquals(listOf<Any?>(CODE, "Ben"), t.api.joinTrip.asked.last())
        assertEquals(CODE, t.trip.trip?.code)
        assertTrue(t.trip.viewing)
        assertEquals(null to null, t.trip.left to t.leftTrip.trip)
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
        assertEquals(listOf(listOf<Any?>(CODE, "pass-host")), t.api.stopSharing.asked)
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
    private suspend fun TestScope.again(before: Bench, trip: Trip = before.api.server, prepare: FakeTripApi.() -> Unit = {}) = Bench(this, trip).also {
        it.passes.all += before.passes.all
        it.passes.last = before.passes.last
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
        assertEquals(KnownTrip(CODE, "SoHo, Dec 23"), offline.trip.running)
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
    fun aTripWhoseDayHasPassedIsNotRunning() = runTest {
        val t = guest()
        assertEquals(CODE, t.trip.running?.code)
        t.pass(11 * 3_600_000L) // half past midnight at the place
        t.trip.refresh()
        assertNull(t.trip.running)
        // Nor is it one when Odyssey is opened again, before anything has been heard of it.
        assertNull(t.passes.last)
        // It is still in the list of trips, for somebody who wants to look.
        assertEquals(listOf(CODE), t.trip.trips.map { it.code })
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
        t.passes.last = KnownTrip(OTHER, "Over")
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

    @Test
    fun deletingTheAccountLeavesEveryTrip() = runTest {
        val t = signedInHost()
        // Joined by a link before signing in, so the server does not know whose pass that is.
        t.passes.all[OTHER] = "pass-other"
        t.api.leaveTrip.failsOnce(gone())
        t.trip.deleteAccount()
        t.settle()
        assertEquals(setOf(listOf<Any?>(CODE, "pass-host"), listOf<Any?>(OTHER, "pass-other")), t.api.leaveTrip.asked.toSet())
        assertTrue(t.passes.all.isEmpty())
        assertNull(t.passes.last)
        assertNull(t.trip.running)
        assertNull(t.trip.error)

        // Signing out leaves nothing: they may want to come back.
        val out = signedInHost()
        out.trip.signOut()
        out.settle()
        assertTrue(out.api.leaveTrip.asked.isEmpty())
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
