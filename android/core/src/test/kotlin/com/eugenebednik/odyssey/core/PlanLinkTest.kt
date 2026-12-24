package com.eugenebednik.odyssey.core

import java.net.URI
import java.time.Instant
import java.time.ZoneId
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest

private const val ID = "K7M2PQ4TXH"

/** What GET /v1/plans/shared/{id} answers: no starting point, no zone, and no route. */
private val SENT = PlanLink(
    ID, "SoHo, Dec 23", "https://odyssey.example/p/$ID", "2026-12-23T17:00:00Z", "2027-01-22T17:00:00Z",
    TripPlan(
        DATE, TravelMode.Walk, stops = listOf(
            TripStop("City Museum of Art", "Art museum", 40.727838, -73.995807, "12:51", "13:36"),
            TripStop("Museum of Design", "Design & architecture", 40.72483, -74.011453, "13:59", "15:29"),
            TripStop("Market Hall", null, 40.726276, -73.999308, "15:46", "17:20"),
        ),
    ),
)

// Twin of OdysseyKit's PlanLinkTests. Making a link belongs to the planner, and is tested there.

/** Links into the app. */
class AppLinkTest {
    @Test
    fun `reads both kinds of link`() {
        val cases = listOf(
            "https://odyssey.eugenebednik.com/t/K7M2PQ4T" to AppLink.Trip("K7M2PQ4T"),
            "https://odyssey.eugenebednik.com/p/K7M2PQ4TXH" to AppLink.Plan("K7M2PQ4TXH"),
            "odyssey://t/K7M2PQ4T" to AppLink.Trip("K7M2PQ4T"),
            "odyssey://p/K7M2PQ4TXH" to AppLink.Plan("K7M2PQ4TXH"),
        )
        for ((text, expected) in cases) assertEquals(expected, AppLink.parse(text), text)
    }

    @Test
    fun `ignores what a mail program has taken into the link after the id`() {
        for (tail in listOf(".", ",", ")", ").", "\u201d", "%E2%80%9D", "/", "?utm_source=mail", "!")) {
            assertEquals(AppLink.Plan(ID), AppLink.parse("https://odyssey.eugenebednik.com/p/$ID$tail"), tail)
        }
    }

    @Test
    fun `ignores everything else`() {
        val cases = listOf(
            "https://odyssey.eugenebednik.com/",
            "https://odyssey.eugenebednik.com/privacy",
            "https://odyssey.eugenebednik.com/p/",
            "https://odyssey.eugenebednik.com/p/A/B",
            "https://odyssey.eugenebednik.com/x/K7M2PQ4T",
            "mailto:someone@example.com",
            "not a link",
        )
        for (text in cases) assertNull(AppLink.parse(text), text)
    }
}

/** How a day that was sent reads. */
class PlanLinkTextTest {
    @Test
    fun `says when it is, and how much`() {
        assertEquals("Wed, Dec 23, 12:51 – 5:20${S}PM", SENT.whenText(TimeFormat.H12))
        assertEquals("Wed, Dec 23, 12:51 – 17:20", SENT.whenText(TimeFormat.H24))
        assertEquals("3 stops, on foot.", SENT.summary)
    }

    @Test
    fun `and leaves out what was not sent with it`() {
        val untimed = SENT.copy(plan = SENT.plan.copy(mode = null, stops = SENT.plan.stops.take(1).map { it.copy(arrive = null, depart = null) }))
        assertEquals("Wed, Dec 23", untimed.whenText(TimeFormat.H12))
        assertEquals("1 stop.", untimed.summary)
        assertNull(SENT.copy(plan = SENT.plan.copy(date = null)).whenText(TimeFormat.H12))
    }

    @Test
    fun `a new link says until which day it works, by the clock of the phone`() {
        val link = CreatedPlanLink(ID, SENT.shareUrl, "2027-01-22T03:00:00Z")
        assertEquals("Jan 22", link.lastDay(ZoneId.of(LISBON_ZONE)))
        assertEquals("Jan 21", link.lastDay(ZoneId.of(NEW_YORK)))
        assertNull(link.copy(expiresAt = "soon").lastDay())
    }
}

/** Opening a day someone sent. */
@OptIn(ExperimentalCoroutinesApi::class)
class PlanLinkModelTest {
    /** A phone in Lisbon, so that a test notices whose clock is read. */
    private class Bench(private val test: TestScope, sent: PlanLink = SENT, var now: Instant = Instant.parse("2026-12-23T19:00:00Z")) {
        val api = FakeApi().apply { openLink.answer = { sent } }
        val links = PlanLinkModel(api, now = { now }, deviceZone = { ZoneId.of(LISBON_ZONE) })

        fun ask(work: suspend () -> Unit) = test.launch(start = CoroutineStart.UNDISPATCHED) { work() }
    }

    @Test
    fun `shows the day, and where it is in it by the clock at the place`() = runTest {
        // 14:00 in New York, 19:00 on the phone.
        val t = Bench(this)
        val opening = t.ask { t.links.open(ID) }
        assertEquals(ID to PlanLinkModel.State.Loading, t.links.openId to t.links.state)
        opening.join()
        assertEquals(SENT, t.links.link)
        assertEquals(1, t.links.nextIndex)
        // For whoever makes a trip of it: a group in other time zones reads the same clock.
        assertEquals(NEW_YORK, t.links.zone)
        val rows = t.links.rows(TimeFormat.H12)
        assertEquals(
            listOf(
                Triple(1, "12:51 – 1:36${S}PM", SharedStopRow.State.Done), Triple(2, "1:59 – 3:29${S}PM", SharedStopRow.State.Next),
                Triple(3, "3:46 – 5:20${S}PM", SharedStopRow.State.Later),
            ),
            rows.map { Triple(it.number, it.time, it.state) },
        )
        // The first one from where the phone is, the others from the stop before.
        assertFalse("origin=" in rows[0].directions)
        assertContains(URI(rows[1].directions).query, "origin=40.727838,-73.995807")
        // The zone is asked of the first stop, in a POST body, and only its own clock is said.
        assertEquals(listOf(SENT.plan.stops[0].coordinate to "${DATE}T19:00"), t.api.context.asked)
    }

    @Test
    fun `on the day itself the way to the next stop is what to do`() = runTest {
        val t = Bench(this)
        assertEquals(PlanLinkModel.MainAction.PlanOwn("Plan a day of my own"), t.links.mainAction)
        t.links.open(ID)
        val action = assertIs<PlanLinkModel.MainAction.Directions>(t.links.mainAction)
        assertEquals("Directions to stop 2" to "Museum of Design", action.text to action.name)
        assertContains(URI(action.url).query, "destination=40.72483,-74.011453")

        // The clock goes on: the last stop, and then it is over.
        t.now = Instant.parse("2026-12-23T21:00:00Z")
        t.links.tick()
        assertEquals("Directions to stop 3", t.links.mainAction.text)
        t.now = Instant.parse("2026-12-23T22:20:00Z")
        t.links.tick()
        assertNull(t.links.nextIndex)
        assertIs<PlanLinkModel.MainAction.PlanOwn>(t.links.mainAction)

        // The day before, nobody has to go anywhere yet.
        t.now = Instant.parse("2026-12-22T19:00:00Z")
        t.links.tick()
        assertEquals(0, t.links.nextIndex)
        assertIs<PlanLinkModel.MainAction.PlanOwn>(t.links.mainAction)

        // Sent without saying for which day.
        val undated = Bench(this, sent = SENT.copy(plan = SENT.plan.copy(date = null)))
        undated.links.open(ID)
        assertIs<PlanLinkModel.MainAction.PlanOwn>(undated.links.mainAction)
    }

    @Test
    fun `a night out goes on after midnight`() = runTest {
        val stops = SENT.plan.stops.zip(listOf("21:00" to "22:30", "22:45" to "23:50", "00:10" to "02:00")) { stop, (arrive, depart) -> stop.copy(arrive = arrive, depart = depart) }
        val t = Bench(this, sent = SENT.copy(plan = SENT.plan.copy(stops = stops)), now = Instant.parse("2026-12-24T05:30:00Z")) // 12:30 AM in New York
        t.links.open(ID)
        assertEquals("Directions to stop 3", t.links.mainAction.text)
        t.now = Instant.parse("2026-12-24T07:05:00Z")
        t.links.tick()
        assertIs<PlanLinkModel.MainAction.PlanOwn>(t.links.mainAction)
    }

    @Test
    fun `without the zone the phone's own clock stands in, and nobody is told`() = runTest {
        val t = Bench(this)
        t.api.context.answer = { throw offline() }
        t.links.open(ID)
        // 19:00 in Lisbon: over.
        assertEquals(SENT to null, t.links.link to t.links.nextIndex)
        assertIs<PlanLinkModel.State.Ready>(t.links.state)
    }

    /** For a trip that is started around it. */
    @Test
    fun anEmptyAnswerAboutTheClockIsAskedAgain() = runTest {
        for (failure in listOf<suspend (Any?) -> ContextResponse>({ makeContext(null) }, { throw offline() })) {
            val t = Bench(this)
            t.api.context.once(failure)
            t.links.open(ID)
            assertNull(t.links.zone)
            t.links.zoneReady()
            t.links.zoneReady()
            assertEquals(NEW_YORK to 2, t.links.zone to t.api.context.asked.size)
        }
        // Still being asked for: it is waited for, and not asked for twice; but not for ever.
        val slow = Bench(this)
        val answer = slow.api.context.later()
        val opening = slow.ask { slow.links.open(ID) }
        testScheduler.runCurrent()
        val before = testScheduler.currentTime
        slow.links.zoneReady()
        assertEquals(PlannerModel.ZONE_WAIT_MS, testScheduler.currentTime - before)
        val waiting = slow.ask { slow.links.zoneReady() }
        answer.complete(makeContext())
        listOf(opening, waiting).joinAll()
        assertEquals(NEW_YORK to 1, slow.links.zone to slow.api.context.asked.size)
    }

    @Test
    fun `an expired link says so rather than blaming the connection`() = runTest {
        val t = Bench(this)
        t.api.openLink.answer = { throw ApiError("shared_plan_not_found", 404, "This link does not work any more.") }
        t.links.open(ID)
        assertEquals(PlanLinkModel.State.Gone, t.links.state)
        assertTrue(t.links.rows(TimeFormat.H12).isEmpty())
        assertTrue(t.api.context.asked.isEmpty())
        // Whatever the answer is called: there is nothing at that address.
        t.api.openLink.answer = { throw ApiError("http_404", 404, "Not found.") }
        t.links.retry()
        assertEquals(PlanLinkModel.State.Gone, t.links.state)
    }

    @Test
    fun `no connection can be retried`() = runTest {
        val t = Bench(this)
        t.api.openLink.failsOnce(offline())
        t.links.open(ID)
        assertEquals(PlanLinkModel.State.Failed("You seem to be offline."), t.links.state)
        t.links.retry()
        assertEquals(SENT, t.links.link)
        t.links.close()
        assertNull(t.links.openId)
        assertNull(t.links.link)
        // Nothing is open, so there is nothing to ask again.
        t.links.retry()
        assertEquals(2, t.api.openLink.asked.size)
    }

    @Test
    fun `a link opened after it wins over a late answer, and so does closing`() = runTest {
        val t = Bench(this)
        val slow = t.api.openLink.later()
        val first = t.ask { t.links.open("FIRST22222") }
        t.api.openLink.once { SENT.copy(id = "SECOND2222") }
        t.links.open("SECOND2222")
        slow.complete(SENT.copy(id = "FIRST22222"))
        first.join()
        assertEquals("SECOND2222", t.links.link?.id)

        val late = t.api.openLink.later()
        val opening = t.ask { t.links.open(ID) }
        t.links.close()
        late.complete(SENT)
        opening.join()
        assertNull(t.links.link)
    }
}
