package com.eugenebednik.odyssey.core

import java.net.URI
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

// The day: making it, changing it by hand, and what is next. Twin of planner.test.ts.
class PlannerDayTest {
    /** The query of a link, by name. */
    private fun query(url: String) = URI(url).rawQuery.split("&").associate { it.substringBefore("=") to java.net.URLDecoder.decode(it.substringAfter("="), "UTF-8") }

    private fun url(action: MainAction?) = (action as MainAction.Directions).url

    // region Making it

    @Test
    fun openingAChangedDayPlansFirst() = runTest {
        val t = Phone(this).withDay(ART, DESIGN)
        t.planner.goTo(Screen.Pick)
        t.planner.openDay()
        // Nothing changed: nothing asked. Tapped again on the day itself, no second step either.
        t.planner.goTo(Screen.Day)
        assertEquals(listOf("say", "pick1", "day", "pick1", "day"), t.steps)
        assertEquals(1, t.api.plan.asked.size)
        t.planner.goTo(Screen.Pick)
        // The line is the day's, not the list's.
        assertNull(t.planner.path)
        t.pick(MARITIME)
        val answer = t.api.plan.later()
        t.planner.openDay()
        t.settle()
        assertEquals(Screen.Day, t.planner.screen)
        assertEquals(DayWork.Making, t.planner.dayWork)
        assertEquals(MainAction.Stop("Stop"), t.planner.mainAction)
        answer.complete(answerPlan(t.lastPlan))
        t.settle()
        assertEquals(3, t.order.size)
        assertFalse(t.planner.dayChanged)
    }

    @Test
    fun `gone back to after a change, the old day says that it is one`() = runTest {
        val t = Phone(this).withDay(ART, DESIGN)
        t.planner.goTo(Screen.Pick)
        t.pick(MARITIME)
        t.planner.back()
        assertEquals(Screen.Day, t.planner.screen)
        assertEquals(MainAction.Update("Update my day · 3 places"), t.planner.mainAction)
        // Nor can it be changed by hand, for that would be sent as if it were this one.
        assertFalse(t.planner.canEdit)
        t.planner.changeStay(ART.id, 15)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        assertEquals(1, t.api.plan.asked.size)
        t.planner.goTo(Screen.Day)
        t.settle()
        assertEquals(3, t.order.size)
    }

    @Test
    fun `reads as the design says`() = runTest {
        val t = Phone(this).withDay()
        assertEquals("Your day is ready. 3 stops, back at 4:20${S}PM.", t.planner.announcement)
        assertEquals(
            DayTexts(
                whenText = "Wed, Dec 23, 12:40 – 4:20${S}PM", summary = "3 stops, 40 min walking. 46°F, dark from 4:32${S}PM.",
                leave = "Leave SoHo at 12:40${S}PM", leaveNote = null, back = "Back in SoHo at 4:20${S}PM",
                backLeg = StopRow.LegText(10, 800.0, "10 min walk, 0.5 mi"), late = null, title = "SoHo, Dec 23",
            ),
            t.planner.dayTexts,
        )
        val row = t.planner.stopRows[1]
        assertEquals(listOf(2, "2 – 3${S}PM", 60, "1 h here, open until 8${S}PM"), listOf(row.number, row.time, row.stay, row.stayText))
        assertEquals(StopRow.LegText(10, 800.0, "10 min walk, 0.5 mi"), row.leg)
        assertEquals(listOf(false, null), listOf(row.dim, row.warning))
        assertTrue(row.canGoEarlier && row.canGoLater && row.canStayLonger && row.canStayShorter)
        assertEquals(5, t.planner.path?.size)
        assertEquals(4, t.planner.mapPoints.size)
    }

    @Test
    fun `follows the roads where the server knows them`() = runTest {
        val t = Phone(this).withList()
        // Three points of Google's own example for its encoding.
        t.api.plan.once { answerPlan(it).copy(encodedPolyline = "_p~iF~ps|U_ulLnnqC_mqNvxq`@") }
        t.pick(ART, PARK)
        t.planner.openDay()
        t.settle()
        assertEquals(3, t.planner.path?.size)
        // Changed by hand, nobody knows the roads yet.
        t.planner.goFirst(PARK.id)
        assertEquals(4, t.planner.path?.size)
        assertEquals(listOf("1 h here, hours unknown", "1 h here, open until 6${S}PM"), t.planner.stopRows.map { it.stayText })
    }

    @Test
    fun `leaving later than asked is explained`() = runTest {
        val t = Phone(this).withList()
        t.pick(DESIGN, ART)
        t.planner.setWhen(atTime("2026-12-24T09:00"))
        t.planner.openDay()
        t.settle()
        val texts = t.planner.dayTexts!!
        assertEquals("Leave SoHo at 10:50${S}AM", texts.leave)
        assertEquals("No need to go sooner: it opens at 11${S}AM.", texts.leaveNote)
        assertEquals("2 stops, 30 min walking.", texts.summary)
        // The person asked for 9 AM and it is still that day: nothing is out of date.
        assertFalse(t.planner.dayChanged)
    }

    @Test
    fun aFailedPlanKeepsTheOldDay() = runTest {
        val t = Phone(this).withDay()
        val day = t.planner.day
        t.api.plan.failsOnce(offline())
        t.planner.setWhen(atTime("2026-12-24T10:00"))
        t.settle()
        assertSame(day, t.planner.day)
        assertEquals(Problem("I couldn't plan your day.", "You seem to be offline.", boxed = true), t.planner.problem)
        assertEquals(MainAction.Retry("Try again"), t.planner.mainAction)
        t.planner.retry()
        t.settle()
        assertNull(t.planner.problem)
        assertEquals("2026-12-24", t.planner.day!!.response.date)
    }

    @Test
    fun `'Start from now' that failed can be tried again`() = runTest {
        val t = Phone(this).withDay()
        t.pass(60)
        t.api.plan.failsOnce(offline())
        t.planner.startFromNow()
        t.settle()
        assertIs<MainAction.Retry>(t.planner.mainAction)
        t.planner.retry()
        t.settle()
        assertEquals("${DATE}T13:40", t.planner.day!!.asked.localTimeString)
    }

    @Test
    fun `a first day that fails goes back to the list and says so there`() = runTest {
        val t = Phone(this).withList()
        t.pick(ART, DESIGN)
        t.api.plan.failsOnce(broken())
        t.planner.openDay()
        t.settle()
        assertEquals(Screen.Pick, t.planner.screen)
        assertEquals("I couldn't plan your day.", t.planner.problem?.title)
        assertEquals(2, t.planner.picks.size)
        assertEquals(listOf("say", "pick1"), t.steps)
        t.planner.retry()
        t.settle()
        assertEquals(Screen.Day, t.planner.screen)
        assertNotNull(t.planner.day)
    }

    @Test
    fun aStoppedReplanPutsTheSettingBack() = runTest {
        val t = Phone(this).withDay()
        val day = t.planner.day
        t.api.plan.neverOnce()
        t.planner.openSheet(Sheet.When)
        t.planner.setWhen(atTime("2026-12-24T10:00"))
        t.settle()
        t.planner.stop()
        assertEquals(When.Now, t.planner.`when`)
        assertEquals("Nothing changed.", t.planner.message?.text)
        t.api.plan.neverOnce()
        t.planner.setDayMode(TravelMode.Drive)
        t.settle()
        assertEquals(TravelMode.Drive, t.planner.mode)
        t.planner.stop()
        assertEquals(TravelMode.Walk, t.planner.mode)
        assertSame(day, t.planner.day)
        assertFalse(t.planner.dayChanged)
        assertEquals(listOf("say", "pick1", "day"), t.steps)
    }

    @Test
    fun `stopping an update from the list goes back to it, with what was changed`() = runTest {
        val t = Phone(this).withDay(ART, DESIGN)
        t.planner.goTo(Screen.Pick)
        t.pick(MARITIME)
        t.planner.setWhen(atTime("2026-12-24T10:00"))
        t.api.plan.neverOnce()
        t.planner.openDay()
        t.settle()
        t.planner.stop()
        assertEquals(Screen.Pick, t.planner.screen)
        assertEquals(3, t.planner.picks.size)
        assertEquals(atTime("2026-12-24T10:00"), t.planner.`when`)
        assertEquals(BarKind.Update, t.planner.bar.kind)
    }

    // endregion

    // region Changing it by hand

    @Test
    fun threeQuickTapsSendOnePlan() = runTest {
        val t = Phone(this).withDay()
        t.planner.changeStay(ART.id, 15)
        t.advance(PlannerModel.EDIT_WAIT_MS - 1)
        t.planner.changeStay(ART.id, 15)
        t.planner.changeStay(ART.id, 15)
        assertEquals(105 to true, t.planner.stopRows[0].let { it.stay to it.dim })
        assertEquals("1 h 45 min at City Museum of Art.", t.planner.message?.text)
        t.advance(PlannerModel.EDIT_WAIT_MS - 1)
        assertEquals(1, t.api.plan.asked.size)
        assertEquals(DayWork.Measuring, t.planner.dayWork)
        t.advance(1)
        assertEquals(2, t.api.plan.asked.size)
        // Every stay goes along, and no model is asked; the start is the one that was asked for.
        assertEquals(true to "${DATE}T12:40", t.lastPlan.keepOrder to t.lastPlan.localTime)
        assertEquals(listOf(ART.id to 105, DESIGN.id to 60, MARKET.id to 60), t.lastPlan.stops.map { it.id to it.dwellMinutes })
        assertEquals("1 h 45 min at City Museum of Art. Back at 5:05${S}PM.", t.planner.message?.text)
        assertTrue(t.planner.stopRows.none { it.dim })
    }

    @Test
    fun `a tap while the last one is being worked out takes its place`() = runTest {
        val t = Phone(this).withDay()
        val slow = t.api.plan.later()
        t.planner.changeStay(ART.id, 15)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        t.planner.changeStay(ART.id, 15)
        slow.complete(answerPlan(t.lastPlan))
        t.advance(PlannerModel.EDIT_WAIT_MS)
        assertEquals(90, t.planner.stopRows[0].stay)
        // Undo goes back to before the first of them: that is the last day anybody confirmed.
        t.planner.undo()
        assertEquals(60, t.planner.stopRows[0].stay)
    }

    @Test
    fun aHandMadeOrderIsKept() = runTest {
        val t = Phone(this).withDay()
        t.planner.goFirst(MARKET.id)
        assertEquals("Market Hall is now stop 1.", t.planner.message?.text)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        t.planner.changeStay(DESIGN.id, -15)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        val mine = listOf(MARKET.name, ART.name, DESIGN.name)
        assertEquals(mine, t.order)
        // The notes were not sent again, and are still there.
        assertEquals("About Market Hall.", t.planner.stopRows[0].stop.note)

        t.planner.setDayMode(TravelMode.Drive)
        t.settle()
        assertEquals(true to TravelMode.Drive, t.lastPlan.keepOrder to t.lastPlan.mode)
        t.planner.setWhen(atTime("2026-12-24T10:00"))
        t.settle()
        assertEquals(true to "2026-12-24T10:00", t.lastPlan.keepOrder to t.lastPlan.localTime)
        assertEquals(mine, t.order)
        assertEquals(45, t.lastPlan.stops[2].dwellMinutes)

        // Another place: the server finds the order again, and the stays that were set stay.
        t.planner.goTo(Screen.Pick)
        t.pick(MARITIME)
        t.planner.openDay()
        t.settle()
        assertNull(t.lastPlan.keepOrder)
        assertEquals(
            listOf(ART.id to null, DESIGN.id to 45, MARKET.id to null, MARITIME.id to null),
            t.lastPlan.stops.map { it.id to it.dwellMinutes },
        )
        assertFalse(t.planner.day!!.own)
    }

    @Test
    fun `a stay that was cut is sent as it was meant, and a longer one is not offered`() = runTest {
        val t = Phone(this).withList()
        val early = ART.copy(id = "early", name = "Early", hours = makeHours(listOf(window("10:00", "13:20"))))
        t.pick(early, DESIGN)
        t.planner.openDay()
        t.settle()
        val row = t.planner.stopRows[0]
        assertEquals(listOf(30, false, "30 min here, open until 1:20${S}PM"), listOf(row.stay, row.canStayLonger, row.stayText))
        t.planner.changeStay("early", 15)
        assertEquals(DayWork.None, t.planner.dayWork)
        t.planner.moveStop("early", 1)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        assertEquals(60, t.lastPlan.stops.first { it.id == "early" }.dwellMinutes)
    }

    @Test
    fun `stays go from 15 minutes to 8 hours`() = runTest {
        val t = Phone(this).withDay()
        repeat(40) { t.planner.changeStay(ART.id, -15) }
        assertEquals(15 to false, t.planner.stopRows[0].let { it.stay to it.canStayShorter })
        repeat(40) { t.planner.changeStay(ART.id, 15) }
        assertEquals(480 to false, t.planner.stopRows[0].let { it.stay to it.canStayLonger })
        t.advance(PlannerModel.EDIT_WAIT_MS)
        t.planner.dismissMessage()
        t.planner.changeStay(ART.id, 15)
        assertEquals(DayWork.None, t.planner.dayWork)
        assertNull(t.planner.message)
    }

    @Test
    fun `what cannot be is not sent`() = runTest {
        val t = Phone(this).withDay()
        t.planner.moveStop(ART.id, -1)
        t.planner.moveStop(MARKET.id, 1)
        t.planner.goFirst(ART.id)
        t.planner.removeStop("nobody")
        assertEquals(DayWork.None, t.planner.dayWork)
        assertNull(t.planner.message)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        assertEquals(1, t.api.plan.asked.size)
    }

    @Test
    fun `an open stop that is taken out closes with it`() = runTest {
        val t = Phone(this).withDay()
        t.planner.openStop(DESIGN.id)
        assertTrue(t.planner.stopRows[1].open)
        t.planner.removeStop(DESIGN.id)
        assertNull(t.planner.editStopId)
        assertEquals(listOf("say", "pick1", "day"), t.steps)
        assertEquals(listOf(ART.name, MARKET.name), t.order)
    }

    @Test
    fun undoAsksNothing() = runTest {
        val t = Phone(this).withDay()
        val day = t.planner.day
        val picks = t.planner.picks
        t.planner.removeStop(DESIGN.id)
        assertEquals("Museum of Design removed.", t.planner.message?.text)
        // The two others were never next to each other: nobody knows the way yet. The way to the first is known.
        assertEquals(listOf(10, null), t.planner.stopRows.map { it.leg?.minutes })
        t.advance(PlannerModel.EDIT_WAIT_MS)
        assertEquals("Museum of Design removed. Back at 3:10${S}PM.", t.planner.message?.text)
        assertEquals(listOf(ART.name, MARKET.name), t.pickNames)
        t.planner.undo()
        t.advance(PlannerModel.EDIT_WAIT_MS)
        assertEquals(2, t.api.plan.asked.size)
        assertSame(day, t.planner.day)
        assertSame(picks, t.planner.picks)
        // Undone before it was sent: nothing is being worked out any more.
        t.planner.removeStop(DESIGN.id)
        t.planner.undo()
        assertEquals(DayWork.None, t.planner.dayWork)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        assertEquals(2, t.api.plan.asked.size)
        t.planner.goTo(Screen.Pick)
        assertTrue(t.planner.rows.first { it.venue.id == DESIGN.id }.picked)
        assertEquals(BarKind.Back, t.planner.bar.kind)
    }

    @Test
    fun aFailedChangeGoesBack() = runTest {
        val t = Phone(this).withDay()
        val day = t.planner.day
        val picks = t.planner.picks
        t.api.plan.failsOnce(offline())
        t.planner.removeStop(DESIGN.id)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        assertEquals("That change didn't work. Your day is as it was." to null, t.planner.message?.let { it.text to it.seconds })
        assertSame(day, t.planner.day)
        assertSame(picks, t.planner.picks)
        t.planner.message!!.retry!!()
        t.settle()
        assertEquals(listOf(ART.name, MARKET.name), t.order)
        assertEquals("Museum of Design removed. Back at 3:10${S}PM.", t.planner.message?.text)
    }

    @Test
    fun removingTheLastStopEmptiesTheDay() = runTest {
        val t = Phone(this).withDay(ART, DESIGN)
        t.planner.removeStop(DESIGN.id)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        // One stop is still a day.
        assertEquals(listOf(ART.name), t.order)
        t.planner.openStop(ART.id)
        t.planner.removeStop(ART.id)
        assertEquals(Screen.Pick, t.planner.screen)
        assertNull(t.planner.day)
        assertTrue(t.planner.picks.isEmpty())
        assertEquals("City Museum of Art removed. Your day is empty." to null, t.planner.message?.let { it.text to it.seconds })
        t.planner.undo()
        assertEquals(Screen.Day, t.planner.screen)
        assertEquals(listOf(ART.name), t.order)
        assertEquals(listOf(ART.name), t.pickNames)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        assertEquals(2, t.api.plan.asked.size)
    }

    // endregion

    // region What is next

    @Test
    fun theDayNeverChangesByItself() = runTest {
        val t = Phone(this).withDay()
        val response = t.planner.day!!.response
        t.pass(20)
        assertFalse(t.planner.startLate)
        t.pass(1)
        assertTrue(t.planner.startLate)
        assertEquals("This day was to start at 12:40${S}PM.", t.planner.dayTexts!!.late)
        t.pass(159)
        t.settle()
        assertSame(response, t.planner.day!!.response)
        assertFalse(t.planner.dayChanged)
        assertEquals(1, t.api.plan.asked.size)

        t.planner.startFromNow()
        t.settle()
        assertEquals("${DATE}T15:40", t.lastPlan.localTime)
        assertFalse(t.planner.startLate)
    }

    @Test
    fun `a day that is under way is not late`() = runTest {
        val t = Phone(this).withDay()
        t.planner.setOff()
        t.pass(60)
        assertFalse(t.planner.startLate)
    }

    @Test
    fun theNextStopFollowsTheClock() = runTest {
        // 12:50 to 1:50 PM, 2 to 3 PM, 3:10 to 4:10 PM.
        val t = Phone(this).withDay()
        assertEquals(1, t.planner.nextStop)
        val action = assertIs<MainAction.Directions>(t.planner.mainAction)
        assertEquals(listOf("Directions to stop 1", ART.name, 1), listOf(action.text, action.name, action.number))
        t.pass(60) // 1:40 PM: still there
        assertEquals(1, t.planner.nextStop)
        t.pass(15) // 1:55 PM: between the two
        assertEquals(2, t.planner.nextStop)
        t.pass(120) // 3:55 PM
        assertEquals(3, t.planner.nextStop)
        t.pass(20) // 4:15 PM: all over
        assertNull(t.planner.nextStop)
        assertEquals("Directions back to SoHo", assertIs<MainAction.DirectionsBack>(t.planner.mainAction).text)
        // The next morning nobody is on the way back any more.
        t.pass(14 * 60)
        assertEquals(MainAction.Share("Share this day"), t.planner.mainAction)
    }

    @Test
    fun `the next stop past midnight`() = runTest {
        // 22:40 in New York; the stops are 22:50 to 23:50 and 00:00 to 01:00.
        val t = Phone(this, now = Instant.parse("2026-12-24T03:40:00Z")).withDay(
            ART.copy(id = "bar", name = "Bar", hours = makeHours(listOf(window("18:00", "03:00")))),
            ART.copy(id = "club", name = "Club", hours = makeHours(listOf(window("20:00", "05:00")))),
        )
        assertEquals(listOf("22:50", "00:00"), t.planner.day!!.response.stops.map { it.arrive })
        assertEquals(1, t.planner.nextStop)
        t.pass(75) // 23:55
        assertEquals(2, t.planner.nextStop)
        t.pass(60) // 00:55 on the 24th
        assertEquals(2, t.planner.nextStop)
        t.pass(10)
        assertNull(t.planner.nextStop)
    }

    @Test
    fun `before the day, the next thing is to share it`() = runTest {
        val t = Phone(this).withDay()
        t.planner.setWhen(atTime("${DATE}T15:00"))
        t.settle()
        assertIs<MainAction.Share>(t.planner.mainAction)
        t.pass(20) // 1 PM, two hours before
        assertIs<MainAction.Directions>(t.planner.mainAction)
    }

    @Test
    fun `directions start from the typed place before setting off, and from the phone on the way`() = runTest {
        val t = Phone(this).withDay()
        val first = query(url(t.planner.mainAction))
        assertEquals("${SOHO.lat},${SOHO.lng}" to "walking", first["origin"] to first["travelmode"])
        t.pass(75)
        assertFalse("origin" in query(url(t.planner.mainAction)))
        assertEquals("${ART.location.lat},${ART.location.lng}", query(t.planner.stopRows[1].directions)["origin"])
    }

    @Test
    fun `a warning comes with the one thing that puts it right`() = runTest {
        val t = Phone(this).withList()
        t.pick(ART, ART.copy(id = "noon", name = "Shuts at 1:30", hours = makeHours(listOf(window("10:00", "13:30")))))
        t.planner.openDay()
        t.settle()
        val row = t.planner.stopRows[1]
        assertEquals(
            listOf("Likely closed when you get there.", StopRow.Fix.GoFirst, "1 h here"),
            listOf(row.warning, row.warningFix, row.stayText),
        )
        t.planner.goFirst("noon")
        // Old times, old warnings: neither is shown as if it still held.
        assertEquals(listOf(null, null), t.planner.stopRows.map { it.warning })
        t.advance(PlannerModel.EDIT_WAIT_MS)
        assertTrue(t.planner.stopRows.all { it.warning == null })
    }

    @Test
    fun `is sent to the group when it is not what the group sees`() = runTest {
        val t = Phone(this).withDay()
        t.planner.groupPlan = GroupPlan(null)
        assertEquals(MainAction.SendToGroup("Send the new day to the group"), t.planner.mainAction)
        t.planner.groupPlan = GroupPlan(DayPlanning.sharedDay(t.planner.day!!.response, NEW_YORK))
        assertIs<MainAction.Directions>(t.planner.mainAction)
        t.planner.changeStay(ART.id, 15)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        assertIs<MainAction.SendToGroup>(t.planner.mainAction)
    }

    // endregion

    // region Sharing it

    @Test
    fun `a link holds the stops and times, never where the day starts, and is made once`() = runTest {
        val t = Phone(this).withDay()
        t.planner.makeLink()
        t.settle()
        val made = assertIs<HandOver.Link>(t.planner.handOver).link
        assertEquals(DayLink("https://odyssey.example/p/K7M2PQ4TXH", "Jan 22"), made)
        t.planner.handedOver(sent = true)
        assertEquals("Anyone with the link can see it until Jan 22.", t.planner.message?.text)
        assertNull(t.planner.handOver)

        val (title, plan) = t.api.link.asked[0]
        assertEquals("SoHo, Dec 23", title)
        assertEquals(listOf(DATE, TravelMode.Walk, NEW_YORK), listOf(plan.date, plan.mode, plan.timeZone))
        assertFalse(SOHO.lat.toString() in OdysseyJson.encodeToString(TripPlan.serializer(), plan))
        t.planner.makeLink()
        t.settle()
        assertEquals(1, t.api.link.asked.size)
        assertEquals(made, (t.planner.handOver as HandOver.Link).link)
        // Another day is another link.
        t.planner.changeStay(ART.id, 15)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        t.planner.makeLink()
        t.settle()
        assertEquals(2, t.api.link.asked.size)
    }

    @Test
    fun `two quick taps ask once`() = runTest {
        val t = Phone(this).withDay()
        repeat(2) { t.planner.makeLink() }
        repeat(2) { t.planner.savePdf() }
        t.settle()
        assertEquals(1 to 1, t.api.link.asked.size to t.api.pdf.asked.size)
    }

    @Test
    fun `a link or a PDF that did not work says so, and can be tried again`() = runTest {
        val t = Phone(this).withDay()
        t.api.link.failsOnce(offline())
        t.planner.makeLink()
        t.settle()
        assertNull(t.planner.handOver)
        assertEquals("I couldn't make the link. You seem to be offline." to null, t.planner.message?.let { it.text to it.seconds })
        t.api.pdf.failsOnce(broken())
        t.planner.savePdf()
        t.settle()
        assertEquals("I couldn't make the PDF. Something went wrong on our side.", t.planner.message?.text)
        t.planner.message!!.retry!!()
        t.settle()
        val pdf = assertIs<HandOver.Pdf>(t.planner.handOver)
        assertContentEquals("%PDF".encodeToByteArray(), pdf.bytes)
        assertEquals("odyssey-day-2026-12-23.pdf", pdf.filename)
        assertEquals(PlanPdfRequest(UnitSystem.Imperial, TimeFormat.H12, "SoHo, New York", t.planner.day!!.response), t.api.pdf.asked.last())
        assertNull(t.planner.message)
    }

    // endregion
}
