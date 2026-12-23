package com.eugenebednik.odyssey.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// The Kotlin twin of ios/OdysseyKit/Tests/OdysseyKitTests/TripModelTests.swift. The model's
// loops run in `backgroundScope`, on the test's virtual clock: nothing in them runs until a test
// says so with runCurrent() or advanceTimeBy(), and they are cancelled when the test ends.

/** A fake watcher: the test decides when a fix arrives, and whether one ever does. */
private class FakeWatcher : LocationWatching {
    private var fix: ((Coordinate, Int?) -> Unit)? = null
    private var fail: ((Throwable) -> Unit)? = null

    @Volatile var didStop = false
        private set

    @Volatile var didStart = false
        private set

    override fun watch(onFix: (Coordinate, Int?) -> Unit, onError: (Throwable) -> Unit): LocationWatch {
        synchronized(this) {
            fix = onFix
            fail = onError
            didStart = true
            didStop = false
        }
        return LocationWatch { didStop = true }
    }

    fun send(coordinate: Coordinate, accuracy: Int? = 10) {
        synchronized(this) { fix }?.invoke(coordinate, accuracy)
    }

    fun refuse() {
        synchronized(this) { fail }?.invoke(LocationError.Denied)
    }
}

private class MemoryPasses(seed: Map<String, String> = emptyMap()) : TripPassStoring {
    private val store = seed.toMutableMap()

    override fun pass(code: String): String? = synchronized(this) { store[code] }

    override fun setPass(pass: String?, code: String) {
        synchronized(this) {
            if (pass == null) store.remove(code) else store[code] = pass
        }
    }
}

private class MemoryLeft : LeftTripStoring {
    @Volatile private var stored: LeftTrip? = null

    override fun left(): LeftTrip? = stored

    override fun remember(trip: LeftTrip?) {
        stored = trip
    }
}

private const val BASE = "https://api.test"

private val somewhere = TripPosition(38.71, -9.13, 10, "2026-09-25T10:00:00Z")

private fun member(
    name: String,
    you: Boolean = false,
    host: Boolean = false,
    sharing: Boolean = false,
    at: TripPosition? = null,
): TripMember {
    val position = if (at == null) "null" else """{"lat":38.71,"lng":-9.13,"accuracyM":10,"at":"2026-09-25T10:00:00Z"}"""
    val json = """
        {"id":"$name","displayName":"$name","isHost":$host,"isYou":$you,"sharing":$sharing,"position":$position}
    """.trimIndent()
    return OdysseyJson.decodeFromString(TripMember.serializer(), json)
}

private fun tripModel(
    transport: HttpTransport,
    scope: CoroutineScope,
    watcher: FakeWatcher = FakeWatcher(),
    passes: MemoryPasses = MemoryPasses(),
    leftTrips: LeftTripStoring = MemoryLeft(),
    token: String? = null,
    refreshInterval: Duration = TripTiming.refresh,
) = TripModel(
    api = ApiClient(BASE, transport, accountStore = InMemoryAccountTokenStore(token)),
    watcher = watcher,
    passes = passes,
    leftTrips = leftTrips,
    scope = scope,
    refreshInterval = refreshInterval,
)

/** TripModel: what a member is, and what the map draws. */
class TripMemberTest {
    @Test
    fun `only the people worth drawing become pins`() {
        val trip = Trip(
            code = "K7M2PQ4T", name = "Lisbon", shareUrl = "https://x/t/K7M2PQ4T",
            expiresAt = "2026-10-25T15:20:00Z", youAreHost = true, sharedPlan = null,
            members = listOf(
                member("Roman", you = true, host = true, sharing = true, at = somewhere),
                member("Eugene"),
                member("Ana", sharing = true),
            ),
        )

        // Ana has sharing on but has gone quiet: in the list, not on the map.
        assertEquals(3, trip.members.size)
        assertEquals(listOf("Roman"), trip.pins.map { it.displayName })
        assertEquals("Roman", trip.you?.displayName)
    }

    @Test
    fun `the status beside a name`() {
        assertEquals("On the map", member("A", sharing = true, at = somewhere).status)
        assertEquals("Gone quiet", member("B", sharing = true).status)
        assertEquals("Not sharing", member("C").status)
    }
}

class TripPassTest {
    // A guest who relaunches must not become a second pin, which is the whole reason the pass is
    // kept apart from the session token.
    @Test
    fun `a pass is kept per trip and cleared on leaving`() {
        val passes = MemoryPasses()

        passes.setPass("pass-1", "K7M2PQ4T")
        passes.setPass("pass-2", "OTHER123")

        assertEquals("pass-1", passes.pass("K7M2PQ4T"))
        assertEquals("pass-2", passes.pass("OTHER123"))

        passes.setPass(null, "K7M2PQ4T")
        assertNull(passes.pass("K7M2PQ4T"))
        assertEquals("pass-2", passes.pass("OTHER123"))
    }
}

class AccountTokenTest {
    @Test
    fun `a stored token comes back`() {
        val store = InMemoryAccountTokenStore()
        assertNull(store.read())

        store.write("token")
        assertEquals("token", store.read())

        // Signing out is an erasure, not a flag.
        store.write(null)
        assertNull(store.read())
    }
}

/** The sharing switch tells the truth. */
class SharingTruthTest {
    // Nothing to share into: startSharing must not begin watching, because there is no trip to
    // send a position to and the switch would be lying about something that cannot happen.
    @Test
    fun `does nothing without a trip`() = runTest {
        val watcher = FakeWatcher()
        val trips = tripModel(FakeTransport(), backgroundScope, watcher = watcher)

        trips.startSharing()

        assertFalse(watcher.didStart)
        assertFalse(trips.sharing)
        assertFalse(trips.awaitingFix)
    }

    @Test
    fun `stopping the watch leaves nothing running`() = runTest {
        val trips = tripModel(FakeTransport(), backgroundScope)

        trips.stopWatching()

        assertFalse(trips.sharing)
        assertFalse(trips.awaitingFix)
    }
}

/** When the host ends the trip. */
class EndedTripTest {
    private fun tripBody(name: String = "Lisbon weekend") = """
        {"trip":{"code":"K7M2PQ4T","name":"$name","shareUrl":"https://x/t/K7M2PQ4T",
          "expiresAt":"2099-01-01T00:00:00Z","youAreHost":false,
          "members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":false,"position":null}]}}
    """.trimIndent()

    private val endedBody = """{"error":{"code":"trip_ended","message":"This trip has ended."}}"""

    private suspend fun TestScope.opened(transport: FakeTransport): TripModel {
        val model = tripModel(transport, backgroundScope, passes = MemoryPasses(mapOf("K7M2PQ4T" to "pass-1")))
        transport.enqueueSession()
        transport.enqueue(200, tripBody())
        model.open("K7M2PQ4T")
        return model
    }

    @Test
    fun `a member is told by name`() = runTest {
        val transport = FakeTransport()
        val model = opened(transport)
        assertNotNull(model.trip)

        transport.enqueue(410, endedBody)
        model.refresh()

        assertTrue(model.notice?.contains("Lisbon weekend") == true, "notice: ${model.notice}")
        assertTrue(model.notice?.contains("ended") == true)
        // Not an error: nothing failed, and dressing it as one sends people hunting a problem.
        assertNull(model.error)
        assertNull(model.trip)
    }

    @Test
    fun `the notice outlives the trip until dismissed`() = runTest {
        val transport = FakeTransport()
        val model = opened(transport)
        transport.enqueue(410, endedBody)
        model.refresh()

        assertNotNull(model.notice)
        model.dismissNotice()
        assertNull(model.notice)
    }

    @Test
    fun `reopening an ended trip explains rather than asks to rejoin`() = runTest {
        val transport = FakeTransport()
        val model = tripModel(transport, backgroundScope, passes = MemoryPasses(mapOf("K7M2PQ4T" to "pass-1")))
        transport.enqueueSession()
        transport.enqueue(410, endedBody)

        model.open("K7M2PQ4T")

        assertTrue(model.notice?.contains("ended") == true)
        assertNull(model.joiningCode)
        assertEquals(listOf("/v1/session", "/v1/trips/K7M2PQ4T"), transport.paths)
    }

    // The bug the web client had first: closing on any failure threw someone out of a live trip
    // for one bad request out of a refresh every five seconds.
    @Test
    fun `a blip does not close a live trip`() = runTest {
        val transport = FakeTransport()
        val model = opened(transport)

        transport.enqueue(503, """{"error":{"code":"upstream_failed","message":"hiccup"}}""")
        model.refresh()

        assertNotNull(model.trip)
        assertNull(model.notice)
    }

    @Test
    fun `a trip that is genuinely gone still closes`() = runTest {
        val transport = FakeTransport()
        val model = opened(transport)

        transport.enqueue(404, """{"error":{"code":"trip_not_found","message":"That trip link is not valid any more."}}""")
        model.refresh()

        assertNull(model.trip)
        assertNull(model.notice)
    }
}

/** What the map is given. */
class TripMapTest {
    private fun trip(members: List<TripMember>) = Trip(
        code = "K7M2PQ4T", name = "Lisbon", shareUrl = "https://x/t/K7M2PQ4T",
        expiresAt = "2026-10-25T15:20:00Z", youAreHost = true, sharedPlan = null, members = members,
    )

    // The map draws a pin for someone sharing *and* recently heard from. Not sharing, or gone
    // quiet, are different reasons for the same nothing.
    @Test
    fun `only members worth drawing reach the map`() {
        val t = trip(
            listOf(
                member("Roman", you = true, host = true, sharing = true, at = somewhere),
                member("Eugene"),
                member("Ana", sharing = true),
            ),
        )

        assertEquals(listOf("Roman"), t.pins.map { it.displayName })
        assertEquals(Coordinate(38.71, -9.13), t.pins.first().position?.coordinate)
    }

    @Test
    fun `no trip means no pins`() {
        assertTrue(trip(emptyList()).pins.isEmpty())
    }
}

/** Handing a plan to the group. */
class TripSharedPlanTest {
    private fun tripBody(sharedPlan: String = "null") = """
        {"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T",
          "expiresAt":"2099-01-01T00:00:00Z","youAreHost":true,"sharedPlan":$sharedPlan,
          "members":[{"id":"m1","displayName":"Roman","isHost":true,"isYou":true,"sharing":false,"position":null}]}}
    """.trimIndent()

    private val plan = """
        {"title":"Museums · Mon 5 Oct","setBy":"Ana","setAt":"2026-10-05T09:20:00Z",
         "plan":{"stops":[{"name":"Montreal Museum of Fine Arts","lat":45.4986,"lng":-73.5795},
                          {"name":"Mount Royal","lat":45.5048,"lng":-73.5878}]}}
    """.trimIndent()

    private suspend fun TestScope.opened(transport: FakeTransport): TripModel {
        val model = tripModel(transport, backgroundScope, passes = MemoryPasses(mapOf("K7M2PQ4T" to "pass-1")))
        transport.enqueueSession()
        transport.enqueue(200, tripBody())
        model.open("K7M2PQ4T")
        return model
    }

    @Test
    fun `a plan the whole trip can see`() = runTest {
        val transport = FakeTransport()
        val model = opened(transport)
        assertNull(model.trip?.sharedPlan)

        transport.enqueue(200, tripBody(sharedPlan = plan))
        model.sharePlan(
            "Museums · Mon 5 Oct",
            listOf(
                SharedPlanStop("Montreal Museum of Fine Arts", 45.4986, -73.5795),
                SharedPlanStop("Mount Royal", 45.5048, -73.5878),
            ),
        )

        assertEquals("Museums · Mon 5 Oct", model.trip?.sharedPlan?.title)
        assertEquals(2, model.trip?.sharedPlan?.plan?.stops?.size)
        // Naming who changed the group's day is what makes a surprise change answerable.
        assertEquals("Ana", model.trip?.sharedPlan?.setBy)
        assertEquals("/v1/trips/K7M2PQ4T/plan", transport.paths.last())
        assertNull(model.error)
    }

    @Test
    fun `taking it back off`() = runTest {
        val transport = FakeTransport()
        val model = opened(transport)
        transport.enqueue(200, tripBody(sharedPlan = plan))
        model.sharePlan("Museums", listOf(SharedPlanStop("A", 1.0, 2.0)))

        transport.enqueue(200, tripBody())
        model.unsharePlan()

        assertNull(model.trip?.sharedPlan)
        assertNotNull(model.trip)
    }

    @Test
    fun `nothing happens without a trip`() = runTest {
        val transport = FakeTransport()
        val model = tripModel(transport, backgroundScope)

        model.sharePlan("Museums", listOf(SharedPlanStop("A", 1.0, 2.0)))

        assertTrue(transport.paths.isEmpty())
    }

    // A trip ended while someone was handing it a plan is still news, not a failed request.
    @Test
    fun `an ended trip is said so here too`() = runTest {
        val transport = FakeTransport()
        val model = opened(transport)

        transport.enqueue(410, """{"error":{"code":"trip_ended","message":"This trip has ended."}}""")
        model.sharePlan("Museums", listOf(SharedPlanStop("A", 1.0, 2.0)))

        assertTrue(model.notice?.contains("ended") == true)
        assertNull(model.trip)
    }

    // What most people do: plan the day, then decide who is coming. One tap, not "start a trip,
    // find it, come back for the plan".
    @Test
    fun `starting a trip around the plan`() = runTest {
        val transport = FakeTransport()
        val model = tripModel(transport, backgroundScope)
        transport.enqueueSession()
        transport.enqueue(
            201,
            """{"trip":{"code":"K7M2PQ4T","name":"Museums · Mon 5 Oct","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":true,"sharedPlan":null,"members":[]},"tripToken":"pass-1"}""",
        )
        transport.enqueue(200, tripBody(sharedPlan = plan))

        model.createAround("Museums · Mon 5 Oct", listOf(SharedPlanStop("Montreal Museum of Fine Arts", 45.4986, -73.5795)))

        // The trip is named after the plan, and already carries it: no second step.
        assertEquals("Museums · Mon 5 Oct", model.trip?.sharedPlan?.title)
        // Created, then given the plan, in that order, before the trip list is refreshed.
        assertEquals(listOf("/v1/session", "/v1/trips", "/v1/trips/K7M2PQ4T/plan"), transport.paths.take(3))
        assertNull(model.error)
    }

    // The one that matters, and the one that was in doubt: the trip ends while you are sitting in
    // it, and the panel has to say so without anybody tapping anything. Driven through the
    // refresh *loop* rather than by calling refresh() directly, because the loop is the part the
    // app actually runs.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a trip ending under you is announced by the refresh loop`() = runTest {
        val transport = FakeTransport()
        val passes = MemoryPasses(mapOf("K7M2PQ4T" to "pass-1"))
        val model = tripModel(transport, backgroundScope, passes = passes, refreshInterval = 20.milliseconds)
        transport.enqueueSession()
        transport.enqueue(200, tripBody())
        model.open("K7M2PQ4T")
        assertNotNull(model.trip)

        // The host ends it. Nothing else happens: no tap, no reopen.
        transport.enqueue(410, """{"error":{"code":"trip_ended","message":"This trip has ended."}}""")

        var waited = 0
        while (model.notice == null && waited < 100) {
            advanceTimeBy(20.milliseconds)
            runCurrent()
            waited += 1
        }

        assertTrue(model.notice?.contains("Lisbon weekend") == true, "notice: ${model.notice}")
        assertTrue(model.notice?.contains("ended") == true)
        assertNull(model.trip)
        assertNull(model.error)
        // The pass goes with the trip: there is nothing left to hold a place in.
        assertNull(passes.pass("K7M2PQ4T"))
    }

    // The API once sent `youAreHost: null` on every join. Trip takes a plain Boolean, so a
    // member's app could not read the trip it had just joined: this is the test that says so.
    @Test
    fun `a joined trip is readable`() = runTest {
        val transport = FakeTransport()
        val model = tripModel(transport, backgroundScope)
        transport.enqueueSession()
        transport.enqueue(
            201,
            """{"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":false,"sharedPlan":null,"members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":false,"position":null}]},"tripToken":"pass-2"}""",
        )

        model.join("K7M2PQ4T", "Ana")

        assertEquals("K7M2PQ4T", model.trip?.code)
        assertTrue(model.isMember)
        assertNull(model.error)
    }

    // Older responses have no sharedPlan at all; decoding must not fall over on them.
    @Test
    fun `a trip without the field still decodes`() {
        val json = """{"code":"K7M2PQ4T","name":"Lisbon","shareUrl":"https://x","expiresAt":"2099-01-01T00:00:00Z","youAreHost":true,"members":[]}"""
        val trip = OdysseyJson.decodeFromString(Trip.serializer(), json)

        assertNull(trip.sharedPlan)
    }
}

/** Being on somebody else's trip. */
class MemberViewTest {
    private val sharedPlan = """
        {"title":"Museums · Mon 5 Oct","setBy":"Roman","setAt":"2026-10-08T09:20:00Z",
         "plan":{"stops":[{"name":"Museum","lat":45.4986,"lng":-73.5795,"arrive":"10:00","depart":"11:30"},
                          {"name":"Mount Royal","lat":45.5048,"lng":-73.5878,"arrive":"12:00","depart":"14:00"}]}}
    """.trimIndent()

    private fun tripBody(host: Boolean, plan: String) = """
        {"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T",
          "expiresAt":"2099-01-01T00:00:00Z","youAreHost":$host,"sharedPlan":$plan,
          "members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":false,"position":null}]}}
    """.trimIndent()

    private val routeBody = """
        {"stop":{"index":1,"name":"Mount Royal","lat":45.5048,"lng":-73.5878,"arrive":"12:00","depart":"14:00"},
         "minutes":14,"distanceMeters":1120,"encodedPolyline":null,"estimated":false}
    """.trimIndent()

    private fun TestScope.model(transport: FakeTransport) =
        tripModel(transport, backgroundScope, passes = MemoryPasses(mapOf("K7M2PQ4T" to "pass-1")))

    @Test
    fun `hosting is not joining`() = runTest {
        val hostTransport = FakeTransport()
        val host = model(hostTransport)
        hostTransport.enqueueSession()
        hostTransport.enqueue(200, tripBody(host = true, plan = "null"))
        host.open("K7M2PQ4T")
        assertFalse(host.isMember)

        val guestTransport = FakeTransport()
        val guest = model(guestTransport)
        guestTransport.enqueueSession()
        guestTransport.enqueue(200, tripBody(host = false, plan = sharedPlan))
        guest.open("K7M2PQ4T")
        assertTrue(guest.isMember)
        assertEquals(2, guest.sharedStops.size)
    }

    @Test
    fun `a member is sent where the group is`() = runTest {
        val transport = FakeTransport()
        val trips = model(transport)
        transport.enqueueSession()
        transport.enqueue(200, tripBody(host = false, plan = sharedPlan))
        trips.open("K7M2PQ4T")

        transport.enqueue(200, routeBody)
        trips.routeToStop(origin = Coordinate(45.52, -73.57), mode = TravelMode.Walk, localTime = "2026-10-08T12:30")

        assertEquals("Mount Royal", trips.route?.stop?.name)
        assertEquals(14, trips.route?.minutes)
        assertEquals("/v1/trips/K7M2PQ4T/me/route", transport.paths.last())
        assertNull(trips.error)
    }

    // Coordinates travel in the body, never the URL, and are never logged.
    @Test
    fun `where people are stays out of the URL`() = runTest {
        val transport = FakeTransport()
        val trips = model(transport)
        transport.enqueueSession()
        transport.enqueue(200, tripBody(host = false, plan = sharedPlan))
        trips.open("K7M2PQ4T")

        transport.enqueue(200, routeBody)
        trips.routeToStop(origin = Coordinate(45.52, -73.57), mode = TravelMode.Walk, localTime = "2026-10-08T12:30")

        val request = transport.requests.last()
        assertFalse(request.url.contains("45.52"), request.url)
        assertTrue(request.bodyText?.contains("45.52") == true, request.bodyText)
    }

    // The host's plan is a loop from the host's doorstep: drawing it for a member would trace a
    // path they are not on, from a place they are not at.
    @Test
    fun `without geometry the line is straight rather than the host's loop`() = runTest {
        val transport = FakeTransport()
        val trips = model(transport)
        transport.enqueueSession()
        transport.enqueue(200, tripBody(host = false, plan = sharedPlan))
        trips.open("K7M2PQ4T")
        transport.enqueue(200, routeBody)

        val me = Coordinate(45.52, -73.57)
        trips.routeToStop(origin = me, mode = TravelMode.Walk, localTime = "2026-10-08T12:30")

        val path = trips.routePath(me)
        assertEquals(2, path.size)
        assertEquals(me, path.first())
        assertEquals(Coordinate(45.5048, -73.5878), path.last())
    }

    @Test
    fun `nothing is asked without a plan or a position`() = runTest {
        val transport = FakeTransport()
        val trips = model(transport)
        transport.enqueueSession()
        transport.enqueue(200, tripBody(host = false, plan = "null"))
        trips.open("K7M2PQ4T")
        val afterOpen = transport.paths.size

        trips.routeToStop(origin = Coordinate(45.52, -73.57), mode = TravelMode.Walk, localTime = "2026-10-08T12:30")
        assertEquals(afterOpen, transport.paths.size)

        assertNull(trips.route)
    }

    private val here = Coordinate(45.52, -73.57)

    /** A member with a plan and their way to it on screen. */
    private suspend fun TestScope.headed(transport: FakeTransport): TripModel {
        val trips = model(transport)
        transport.enqueueSession()
        transport.enqueue(200, tripBody(host = false, plan = sharedPlan))
        trips.open("K7M2PQ4T")
        transport.enqueue(200, routeBody)
        trips.routeToStop(origin = here, mode = TravelMode.Walk, localTime = "2026-10-08T12:30")
        assertEquals("Mount Royal", trips.route?.stop?.name)
        return trips
    }

    // "Head for Mount Royal" stayed on screen after everyone had been told the plan was gone.
    @Test
    fun `a plan taken off the trip takes the way there with it`() = runTest {
        val removed = FakeTransport()
        val remover = headed(removed)
        removed.enqueue(200, tripBody(host = false, plan = "null"))
        remover.unsharePlan()
        assertNull(remover.route)
        assertTrue(remover.routePath(here).isEmpty())

        // Somebody else took it off: this phone hears it from the next refresh.
        val told = FakeTransport()
        val member = headed(told)
        told.enqueue(200, tripBody(host = false, plan = "null"))
        member.refresh()
        assertNull(member.route)

        // And asking again without a plan leaves it cleared.
        member.routeToStop(origin = here, mode = TravelMode.Walk, localTime = "2026-10-08T12:31")
        assertNull(member.route)
        assertNull(member.error)
    }

    @Test
    fun `a refresh that changes nothing keeps the way there`() = runTest {
        val transport = FakeTransport()
        val trips = headed(transport)
        transport.enqueue(200, tripBody(host = false, plan = sharedPlan))
        trips.refresh()
        assertEquals("Mount Royal", trips.route?.stop?.name)
    }

    @Test
    fun `another plan in its place starts over`() = runTest {
        val transport = FakeTransport()
        val trips = headed(transport)
        val other = sharedPlan.replace("2026-10-08T09:20:00Z", "2026-10-08T12:40:00Z").replace("Mount Royal", "Old Port")
        transport.enqueue(200, tripBody(host = false, plan = other))
        trips.refresh()
        assertNull(trips.route)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `an answer that comes after the plan is gone is dropped`() = runTest {
        val gate = Gate()
        val scripted = FakeTransport()
        val slow = HttpTransport { request ->
            val answer = scripted.send(request)
            if (request.path.endsWith("/me/route")) gate.await()
            answer
        }
        val trips = tripModel(slow, backgroundScope, passes = MemoryPasses(mapOf("K7M2PQ4T" to "pass-1")))
        scripted.enqueueSession()
        scripted.enqueue(200, tripBody(host = false, plan = sharedPlan))
        trips.open("K7M2PQ4T")

        scripted.enqueue(200, routeBody)
        val asking = launch { trips.routeToStop(origin = here, mode = TravelMode.Walk, localTime = "2026-10-08T12:30") }
        runCurrent()
        assertTrue(trips.routing)
        scripted.enqueue(200, tripBody(host = false, plan = "null"))
        trips.refresh()
        gate.open()
        asking.join()

        assertNull(trips.route)
        assertFalse(trips.routing)
    }

    @Test
    fun `leaving takes the way there off the map`() = runTest {
        val transport = FakeTransport()
        val trips = headed(transport)
        trips.close()
        assertNull(trips.route)
    }

    // The trip is gone. The way to a stop fails first and says so; then the refresh closes the trip,
    // and the one sentence that explains it must not go with the route.
    @Test
    fun `a trip that is gone says so even after a route failed for it`() = runTest {
        val transport = FakeTransport()
        val trips = headed(transport)
        val gone = """{"error":{"code":"trip_not_found","message":"That trip link is not valid any more."}}"""
        transport.enqueue(404, gone)
        trips.routeToStop(stopIndex = 0, origin = here, mode = TravelMode.Walk, localTime = "2026-10-08T12:31")
        val said = trips.error
        assertNotNull(said)

        transport.enqueue(404, gone)
        trips.refresh()
        assertNull(trips.trip)
        assertEquals(said, trips.error)
        assertFalse(trips.canRetryRoute)
    }

    // Tapping stop 1 and hearing "can't reach Odyssey" must not turn into directions to whatever
    // stop the timetable says when they try again.
    @Test
    fun `trying again asks for the same stop`() = runTest {
        val transport = FakeTransport()
        val trips = headed(transport)
        transport.enqueue(java.io.IOException("offline"))
        trips.routeToStop(stopIndex = 0, origin = here, mode = TravelMode.Drive, localTime = "2026-10-08T12:31")
        assertEquals("Can’t reach Odyssey. Check your connection.", trips.error)
        assertTrue(trips.canRetryRoute)

        transport.enqueue(200, routeBody)
        trips.retryRoute(origin = here, mode = TravelMode.Drive, localTime = "2026-10-08T12:32")

        val sent = OdysseyJson.parseToJsonElement(transport.requests.last().bodyText ?: "{}").jsonObject
        assertEquals("0", sent["stopIndex"]?.jsonPrimitive?.content)
        assertEquals("2026-10-08T12:32", sent["localTime"]?.jsonPrimitive?.content) // the stop is kept, the clock is not
        assertNull(trips.error)
        assertFalse(trips.canRetryRoute)

        // And when the plan goes, so does the complaint about not finding the way to it.
        transport.enqueue(java.io.IOException("offline"))
        trips.routeToStop(origin = here, mode = TravelMode.Walk, localTime = "2026-10-08T12:33")
        assertNotNull(trips.error)
        transport.enqueue(200, tripBody(host = false, plan = "null"))
        trips.refresh()
        assertNull(trips.error)
        assertFalse(trips.canRetryRoute)
    }

    @Test
    fun `the host is never routed`() = runTest {
        val transport = FakeTransport()
        val trips = model(transport)
        transport.enqueueSession()
        transport.enqueue(200, tripBody(host = true, plan = sharedPlan))
        trips.open("K7M2PQ4T")
        val afterOpen = transport.paths.size

        trips.routeToStop(origin = Coordinate(45.52, -73.57), mode = TravelMode.Walk, localTime = "2026-10-08T12:30")

        assertEquals(afterOpen, transport.paths.size)
        assertNull(trips.route)
    }
}

/** Which sign-in buttons to show. */
class SignInProviderTest {
    private val sessionWithGoogle =
        """{"token":"anonymous","tokenType":"Bearer","expiresAt":"2099-01-01T00:00:00Z","signInProviders":["google"]}"""
    private val account = """{"account":{"id":"u1","displayName":"Roman","email":null,"provider":"google"}}"""

    @Test
    fun `a signed-out launch learns them from its session`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(201, sessionWithGoogle)
        val model = tripModel(transport, backgroundScope)

        model.restore()

        assertEquals(listOf("google"), model.providers)
        assertFalse(model.isSignedIn)
        assertEquals(listOf("/v1/session"), transport.paths)
    }

    // A launch that starts signed in never asks for a session by itself, and the provider list
    // comes with one. Signing out then showed "signing in is not set up" where it is.
    @Test
    fun `signing out of a launch that started signed in still offers them`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(201, sessionWithGoogle)
        transport.enqueue(200, account)
        transport.enqueue(200, """{"trips":[]}""")
        val model = tripModel(transport, backgroundScope, token = "account-token")

        model.restore()
        assertTrue(model.isSignedIn)
        assertEquals(listOf("google"), model.providers)
        assertEquals(listOf("/v1/session", "/v1/me", "/v1/trips"), transport.paths)

        model.signOut()

        assertFalse(model.isSignedIn)
        assertEquals(listOf("google"), model.providers)
    }

    @Test
    fun `a deployment with no sign-in offers none`() = runTest {
        val transport = FakeTransport()
        transport.enqueueSession()
        val model = tripModel(transport, backgroundScope)

        model.restore()

        assertTrue(model.providers.isEmpty())
    }
}

/** Leaving a trip, and coming back. */
class LeavingTest {
    private val tripJson =
        """{"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":false,"sharedPlan":null,"members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":false,"position":null}]},"tripToken":"pass-2"}"""

    private suspend fun TestScope.opened(transport: FakeTransport, memory: MemoryLeft, passes: MemoryPasses): TripModel {
        val model = tripModel(transport, backgroundScope, passes = passes, leftTrips = memory)
        transport.enqueueSession()
        transport.enqueue(
            200,
            """{"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":false,"sharedPlan":null,"members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":false,"position":null}]}}""",
        )
        model.open("K7M2PQ4T")
        return model
    }

    // The point of leaving: you get your own app back.
    @Test
    fun `leaving hands the app back`() = runTest {
        val transport = FakeTransport()
        val passes = MemoryPasses(mapOf("K7M2PQ4T" to "pass-1"))
        val model = opened(transport, MemoryLeft(), passes)
        assertTrue(model.isMember)

        transport.enqueue(200, """{"left":true}""")
        model.leave()

        assertNull(model.trip)
        assertFalse(model.isMember)
        assertNull(model.route)
        // The pass goes: the row and the position went with it on the server.
        assertNull(passes.pass("K7M2PQ4T"))
    }

    @Test
    fun `what you left is remembered by name`() = runTest {
        val transport = FakeTransport()
        val memory = MemoryLeft()
        val model = opened(transport, memory, MemoryPasses(mapOf("K7M2PQ4T" to "pass-1")))

        transport.enqueue(200, """{"left":true}""")
        model.leave()

        assertEquals("K7M2PQ4T", model.left?.code)
        assertEquals("Lisbon weekend", model.left?.name)
        // Across launches, not just this one.
        assertEquals("K7M2PQ4T", memory.left()?.code)
    }

    @Test
    fun `rejoining puts you back and clears the offer`() = runTest {
        val transport = FakeTransport()
        val memory = MemoryLeft()
        val model = opened(transport, memory, MemoryPasses(mapOf("K7M2PQ4T" to "pass-1")))
        transport.enqueue(200, """{"left":true}""")
        model.leave()

        transport.enqueue(201, tripJson)
        model.rejoin("Ana")

        assertEquals("K7M2PQ4T", model.trip?.code)
        assertNull(model.left)
        assertNull(memory.left())
    }

    @Test
    fun `forgetting it is also allowed`() = runTest {
        val transport = FakeTransport()
        val memory = MemoryLeft()
        val model = opened(transport, memory, MemoryPasses(mapOf("K7M2PQ4T" to "pass-1")))
        transport.enqueue(200, """{"left":true}""")
        model.leave()

        model.forgetLeftTrip()

        assertNull(model.left)
        assertNull(memory.left())
    }

    // A trip left on a previous launch is still offered: the memory is the point.
    @Test
    fun `the offer survives a launch`() = runTest {
        val memory = MemoryLeft()
        memory.remember(LeftTrip("K7M2PQ4T", "Lisbon weekend"))

        val model = tripModel(FakeTransport(), backgroundScope, leftTrips = memory)

        assertEquals("Lisbon weekend", model.left?.name)
    }
}

/** Getting out of the way. */
class TripExitsTest {
    private val tripJson =
        """{"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":false,"sharedPlan":null,"members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":false,"position":null}]}}"""

    // An invite opened on a phone that has no name for you yet. "Not now" has to be a real way
    // out: nothing was joined, so nothing is sent and nothing is left half-done.
    @Test
    fun `not now on an invite sends nothing`() = runTest {
        val transport = FakeTransport()
        val trips = tripModel(transport, backgroundScope)

        trips.open("K7M2PQ4T")
        assertEquals("K7M2PQ4T", trips.joiningCode)

        trips.cancelJoining()

        assertNull(trips.joiningCode)
        assertNull(trips.trip)
        assertTrue(transport.paths.isEmpty())
    }

    // Turning location off for Odyssey is the usual reason a position never arrives. The switch
    // flicking back to off with no word said reads as a bug, and "Try again" cannot fix it.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a refused location says so and points at Settings`() = runTest {
        val transport = FakeTransport()
        val watcher = FakeWatcher()
        val trips = tripModel(transport, backgroundScope, watcher = watcher, passes = MemoryPasses(mapOf("K7M2PQ4T" to "pass-1")))
        transport.enqueueSession()
        transport.enqueue(200, tripJson)
        trips.open("K7M2PQ4T")
        assertNotNull(trips.trip)

        trips.startSharing()
        assertTrue(trips.sharing)

        transport.enqueue(200, tripJson) // stopSharing erases what the server holds
        watcher.refuse()
        runCurrent()

        assertTrue(trips.sharingBlocked)
        assertFalse(trips.sharing)
        assertTrue(trips.error?.contains("Settings") == true, "error: ${trips.error}")
        assertTrue(watcher.didStop)
        assertEquals("/v1/trips/K7M2PQ4T/me/position", transport.paths.last())
        assertEquals("DELETE", transport.requests.last().method)

        // The trip keeps refreshing, and one that works must not wipe the way out.
        transport.enqueue(200, tripJson)
        trips.refresh()
        assertTrue(trips.error?.contains("Settings") == true, "error: ${trips.error}")

        // Switching it on again starts clean.
        trips.startSharing()
        assertFalse(trips.sharingBlocked)
        assertNull(trips.error)
        trips.stopWatching()
    }

    // Offline at launch is not "this version has no sign-in", and must not say it is.
    @Test
    fun `an unreachable API is not the same as no sign-in`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(java.io.IOException("The Internet connection appears to be offline."))
        val trips = tripModel(transport, backgroundScope)

        trips.restore()

        assertTrue(trips.providersUnavailable)
        assertTrue(trips.providers.isEmpty())

        transport.enqueue(
            201,
            """{"token":"anonymous","tokenType":"Bearer","expiresAt":"2099-01-01T00:00:00Z","signInProviders":["apple","google"]}""",
        )
        trips.reloadProviders()

        assertFalse(trips.providersUnavailable)
        assertEquals(listOf("apple", "google"), trips.providers)
    }

    @Test
    fun `deleting the account says what went and signs out`() = runTest {
        val transport = FakeTransport()
        transport.enqueue(
            201,
            """{"token":"anonymous","tokenType":"Bearer","expiresAt":"2099-01-01T00:00:00Z","signInProviders":["google"]}""",
        )
        transport.enqueue(200, """{"account":{"id":"u1","displayName":"Roman","email":null,"provider":"google"}}""")
        transport.enqueue(200, """{"trips":[]}""")
        val trips = tripModel(transport, backgroundScope, token = "account-token")
        trips.restore()
        assertTrue(trips.isSignedIn)

        transport.enqueue(200, """{"deleted":true}""")
        trips.deleteAccount()

        assertNull(trips.error)
        assertFalse(trips.isSignedIn)
        assertTrue(trips.notice?.contains("account is deleted") == true)
        assertEquals("/v1/me", transport.paths.last())
        assertEquals("DELETE", transport.requests.last().method)
    }
}

/** Sharing your position: the first fix goes at once, and a phone that never finds one says so. */
class SharingPositionTest {
    private val tripJson =
        """{"trip":{"code":"K7M2PQ4T","name":"Lisbon weekend","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":false,"sharedPlan":null,"members":[{"id":"m1","displayName":"Ana","isHost":false,"isYou":true,"sharing":true,"position":{"lat":38.71,"lng":-9.13,"accuracyM":10,"at":"2026-09-25T10:00:00Z"}}]}}"""

    private suspend fun TestScope.opened(
        transport: FakeTransport,
        watcher: FakeWatcher,
        refreshInterval: Duration = TripTiming.refresh,
    ): TripModel {
        val trips = tripModel(
            transport, backgroundScope, watcher = watcher,
            passes = MemoryPasses(mapOf("K7M2PQ4T" to "pass-1")), refreshInterval = refreshInterval,
        )
        transport.enqueueSession()
        transport.enqueue(200, tripJson)
        trips.open("K7M2PQ4T")
        return trips
    }

    // Kotlin-only: the Swift suite leaves the ping and the deadline untested, because they needed
    // real seconds there. On virtual time they cost nothing.
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `the first fix is sent at once, in the body`() = runTest {
        val transport = FakeTransport()
        val watcher = FakeWatcher()
        val trips = opened(transport, watcher)

        trips.startSharing()
        assertTrue(trips.awaitingFix)

        transport.enqueue(200, tripJson)
        watcher.send(Coordinate(38.7118, -9.1264), accuracy = 12)
        runCurrent()

        assertFalse(trips.awaitingFix)
        assertTrue(trips.sharing)
        val request = transport.requests.last()
        assertEquals("PUT", request.method)
        assertEquals("/v1/trips/K7M2PQ4T/me/position", request.path)
        assertFalse(request.url.contains("38.7118"))
        assertTrue(request.bodyText?.contains("38.7118") == true, request.bodyText)
        trips.stopWatching()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a phone that never finds a position stops claiming to share`() = runTest {
        val transport = FakeTransport()
        val watcher = FakeWatcher()
        val trips = opened(transport, watcher, refreshInterval = 7.seconds)

        trips.startSharing()
        // The refresh loop runs alongside and asks where everyone is meanwhile.
        repeat(3) { transport.enqueue(200, tripJson) }
        advanceTimeBy(TripTiming.firstFix)
        runCurrent()

        assertFalse(trips.sharing)
        assertFalse(trips.awaitingFix)
        assertTrue(watcher.didStop)
        assertTrue(trips.error?.contains("Could not get a position") == true, "error: ${trips.error}")

        // The refreshes carry on, and one that works does not wipe the message: it is about
        // something the person turned on, not about a blip in the background.
        repeat(3) { transport.enqueue(200, tripJson) }
        advanceTimeBy(14.seconds)
        runCurrent()
        assertTrue(transport.requests.size >= 5, "the refreshes ran: ${transport.requests.size}")
        assertTrue(trips.error?.contains("Could not get a position") == true, "error: ${trips.error}")
        trips.stopWatching()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `a background call that works clears a failed position send's complaint`() = runTest {
        val transport = FakeTransport()
        val watcher = FakeWatcher()
        val trips = opened(transport, watcher, refreshInterval = 7.seconds)

        trips.startSharing()
        transport.enqueue(503, """{"error":{"code":"upstream_unavailable","message":"Down"}}""")
        watcher.send(Coordinate(38.7118, -9.1264), accuracy = 12)
        runCurrent()
        assertNotNull(trips.error)

        repeat(2) { transport.enqueue(200, tripJson) }
        advanceTimeBy(7.seconds)
        runCurrent()
        assertNull(trips.error)
        trips.stopWatching()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `leaving the screen stops the device without erasing the server's copy`() = runTest {
        val transport = FakeTransport()
        val watcher = FakeWatcher()
        val trips = opened(transport, watcher)
        trips.startSharing()
        transport.enqueue(200, tripJson)
        watcher.send(Coordinate(38.7118, -9.1264))
        runCurrent()
        val sent = transport.paths.size

        trips.stopWatching()

        assertTrue(watcher.didStop)
        assertFalse(trips.sharing)
        // Nothing was sent: closing Odyssey is not withdrawing consent.
        assertEquals(sent, transport.paths.size)
    }

    @Test
    fun `switching off that works the second time takes the complaint down`() = runTest {
        val transport = FakeTransport()
        val trips = opened(transport, FakeWatcher())
        transport.enqueue(java.io.IOException("offline"))
        trips.stopSharing()
        assertEquals("Can’t reach Odyssey. Check your connection.", trips.error)

        transport.enqueue(200, tripJson)
        trips.stopSharing()
        assertNull(trips.error)
    }

    @Test
    fun `opening a trip that works takes an older complaint down`() = runTest {
        val transport = FakeTransport()
        val trips = opened(transport, FakeWatcher())
        transport.enqueue(java.io.IOException("offline"))
        trips.sharePlan("Museums", listOf(SharedPlanStop("A", 1.0, 2.0)))
        assertNotNull(trips.error)

        transport.enqueue(200, tripJson)
        trips.open("K7M2PQ4T")
        assertNull(trips.error)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `switching sharing off erases the position on the server`() = runTest {
        val transport = FakeTransport()
        val watcher = FakeWatcher()
        val trips = opened(transport, watcher)
        trips.startSharing()

        transport.enqueue(200, tripJson)
        trips.stopSharing()

        assertTrue(watcher.didStop)
        assertFalse(trips.sharing)
        assertEquals("DELETE", transport.requests.last().method)
        assertEquals("/v1/trips/K7M2PQ4T/me/position", transport.paths.last())
    }
}

/** Starting a group trip from a plan someone sent. */
class PendingTripPlanTest {
    private val stops = listOf(SharedPlanStop("Museu do Fado", 38.7118, -9.1264))
    private val tripJson =
        """{"trip":{"code":"K7M2PQ4T","name":"Museums","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":true,"sharedPlan":null,"members":[{"id":"m1","displayName":"Roman","isHost":true,"isYou":true,"sharing":false,"position":null}]},"tripToken":"pass-1"}"""
    private val sharedJson =
        """{"trip":{"code":"K7M2PQ4T","name":"Museums","shareUrl":"https://x/t/K7M2PQ4T","expiresAt":"2099-01-01T00:00:00Z","youAreHost":true,"sharedPlan":{"title":"Museums","setBy":"Roman","setAt":"2026-12-20T10:00:00Z","plan":{"stops":[{"name":"Museu do Fado","lat":38.7118,"lng":-9.1264}]}},"members":[{"id":"m1","displayName":"Roman","isHost":true,"isYou":true,"sharing":false,"position":null}]}}"""

    // Signing in is a detour, not the end of the errand: the trip starts as soon as it is done.
    @Test
    fun `signing in first still starts the trip`() = runTest {
        val transport = FakeTransport()
        val trips = tripModel(transport, backgroundScope)

        trips.startTrip("Museums", stops)
        assertEquals("Museums", trips.pendingPlan?.title)
        assertTrue(transport.paths.isEmpty())

        transport.enqueueSession()
        transport.enqueue(
            200,
            """{"token":"acct-1","expiresAt":"2099-01-01T00:00:00Z","account":{"id":"u1","displayName":"Roman","email":null,"provider":"google"}}""",
        )
        transport.enqueue(200, """{"trips":[]}""")
        transport.enqueue(201, tripJson)
        transport.enqueue(200, sharedJson)
        transport.enqueue(200, """{"trips":[]}""")
        trips.signIn("google", "id-token", null)

        assertNull(trips.pendingPlan)
        assertEquals("Museums", trips.trip?.sharedPlan?.title)
        assertTrue(transport.paths.contains("/v1/trips/K7M2PQ4T/plan"))
    }

    // Closing the trip screen without signing in is changing your mind. A trip must not appear
    // out of nowhere the next time this person signs in for some other reason.
    @Test
    fun `closing the trip screen forgets the plan`() = runTest {
        val trips = tripModel(FakeTransport(), backgroundScope)

        trips.startTrip("Museums", stops)
        trips.forgetPendingPlan()

        assertNull(trips.pendingPlan)
    }
}
