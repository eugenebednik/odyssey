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
import kotlinx.coroutines.test.TestScope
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
                backLeg = StopRow.LegText(10, 800.0, "10 min walk, 0.5 mi"), late = null, title = "A day out, Dec 23",
            ),
            t.planner.dayTexts,
        )
        val row = t.planner.stopRows[1]
        assertEquals(listOf(2, "2 – 3${S}PM", 60, "1 h here, open until 8${S}PM"), listOf(row.number, row.time, row.stay, row.stayText))
        assertEquals(StopRow.LegText(10, 800.0, "10 min walk, 0.5 mi"), row.leg)
        assertEquals(listOf(false, false, null), listOf(row.dim, row.done, row.warning))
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
        t.planner.goTo(Screen.Pick)
        t.pick(MARITIME)
        t.planner.setWhen(atTime("2026-12-24T10:00"))
        t.api.plan.failsOnce(offline())
        t.planner.openDay()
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
    fun tryAgainMeansTheNewTimeAlsoWhenThePlacesHadChanged() = runTest {
        for (change in listOf<(PlannerModel) -> Unit>({ it.setWhen(atTime("2026-12-24T10:00")) }, { it.setDayMode(TravelMode.Drive) })) {
            val t = Phone(this).withDay(ART, DESIGN)
            t.planner.goTo(Screen.Pick)
            t.pick(MARITIME)
            t.planner.back()
            t.api.plan.failsOnce(offline())
            change(t.planner)
            t.settle()
            assertEquals("I couldn't plan your day.", t.planner.problem?.title)
            val asked = t.lastPlan
            t.planner.retry()
            t.settle()
            // The same question once more, not the one for the old time.
            assertEquals(asked, t.lastPlan)
            assertEquals(asked.localTime.take(10) to asked.mode, t.planner.day!!.response.let { it.date to it.mode })
            assertEquals(3, t.order.size)
            assertFalse(t.planner.dayChanged)
        }
    }

    @Test
    fun `that a time has passed is said when it works, also at the second try`() = runTest {
        val t = Phone(this).withList()
        t.pick(ART, DESIGN)
        t.planner.setWhen(atTime("${DATE}T13:00"))
        t.pass(45)
        t.api.plan.failsOnce(offline())
        t.planner.openDay()
        t.settle()
        t.planner.retry()
        t.settle()
        assertEquals("1${S}PM has passed, so this is for now.", t.planner.message?.text)
        assertEquals("${DATE}T13:25", t.lastPlan.localTime)
    }

    @Test
    fun `'Start from now' that failed can be tried again`() = runTest {
        val t = Phone(this).withDay()
        t.pass(60)
        t.api.plan.failsOnce(offline())
        t.planner.startFromNow()
        t.settle()
        assertEquals("This day was to start at 12:40${S}PM.", t.planner.dayTexts?.late)
        t.planner.message!!.retry!!()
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
    fun `stays go from fifteen minutes to eight hours`() = runTest {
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
        assertEquals(MainAction.NewDay("Plan a new day"), t.planner.mainAction)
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
    fun aDayThatSetsOffBeforeMidnightIsReadRight() = runTest {
        // 23:55 in New York; the stops are 00:05 to 01:05 and 01:15 to 02:15.
        val t = Phone(this, now = Instant.parse("2026-12-24T04:55:00Z")).withDay(
            ART.copy(id = "bar", name = "Bar", hours = makeHours(listOf(window("18:00", "03:00")))),
            ART.copy(id = "club", name = "Club", hours = makeHours(listOf(window("20:00", "05:00")))),
        )
        val day = t.planner.day!!.response
        assertEquals(listOf("23:55", "00:05", "01:15"), listOf(day.startTime) + day.stops.map { it.arrive })
        assertEquals("Directions to stop 1", assertIs<MainAction.Directions>(t.planner.mainAction).text)
        assertEquals(listOf(false, false), t.planner.stopRows.map { it.done })
        // The first one is on the next morning, and open then.
        assertFalse("closed" in t.planner.announcement)
        t.pass(15) // 00:10
        assertEquals(1 to false, t.planner.nextStop to t.planner.dayOver)
        t.pass(60)
        assertEquals(2 to false, t.planner.nextStop to t.planner.dayOver)
        t.pass(110) // 03:00
        assertEquals(null to true, t.planner.nextStop to t.planner.dayOver)
    }

    @Test
    fun `a stop that goes on past midnight does not say 24 hours`() = runTest {
        val always = makeHours(listOf(window("00:00", "24:00")))
        val t = Phone(this).withDay(
            ART.copy(id = "kiosk", name = "Kiosk", hours = always.onDates("2026-12-25" to emptyList())), ART.copy(id = "diner", name = "Diner", hours = always),
        )
        assertEquals(listOf("1 h here, open past midnight", "1 h here, open 24 hours"), t.planner.stopRows.map { it.stayText })
    }

    @Test
    fun `long before the day the next thing is to share it`() = runTest {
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

    /** A trip in summer, started in spring: until then there are days that have nothing to do with it. */
    @Test
    fun `a day long before the trip is planned as if there were none`() = runTest {
        val t = Phone(this).withDay()
        val theirs = DayPlanning.sharedDay(t.planner.day!!.response, NEW_YORK)
        t.planner.groupPlan = GroupPlan(theirs.copy(date = "2026-12-31"))
        assertIs<MainAction.Directions>(t.planner.mainAction)
        t.planner.groupPlan = GroupPlan(theirs.copy(date = "2026-12-30"))
        assertIs<MainAction.SendToGroup>(t.planner.mainAction)
    }

    /** One tap would have kept everybody in the trip, and its map, until then. */
    @Test
    fun aDayLongAfterTheTripIsPlannedAlone() = runTest {
        val t = Phone(this).withDay()
        val theirs = DayPlanning.sharedDay(t.planner.day!!.response, NEW_YORK).copy(date = "2026-12-14")
        t.planner.groupPlan = GroupPlan(theirs, lastDay = "2026-12-15")
        assertIs<MainAction.Directions>(t.planner.mainAction)
        // A week after the last day it is still theirs, however old the day is that they see.
        t.planner.groupPlan = GroupPlan(theirs, lastDay = "2026-12-16")
        assertIs<MainAction.SendToGroup>(t.planner.mainAction)
        t.planner.groupPlan = GroupPlan(null, lastDay = "2026-12-15")
        assertIs<MainAction.Directions>(t.planner.mainAction)
    }

    // endregion

    // region Sharing it

    @Test
    fun `a link or a PDF of a day that is gone is not handed over`() = runTest {
        val t = Phone(this).withDay()
        val link = t.api.link.later()
        val pdf = t.api.pdf.later()
        t.planner.makeLink()
        t.planner.savePdf()
        t.settle()
        t.planner.clearDay()
        t.pick(MARITIME, DESIGN)
        t.planner.openDay()
        t.settle()
        assertEquals(2, t.order.size)
        link.complete(CreatedPlanLink("K7M2PQ4TXH", "https://odyssey.example/p/K7M2PQ4TXH", "2027-01-22T17:40:00Z"))
        pdf.complete("%PDF".encodeToByteArray())
        t.settle()
        assertNull(t.planner.handOver)
        assertEquals(false to false, t.planner.linking to t.planner.exporting)
    }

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
        assertEquals("A day out, Dec 23", title)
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

    // region When it is closed

    /** All of a list is closed from 6 PM; on the 24th one opens again, on the 26th two. */
    private val evening = Instant.parse("2026-12-24T01:00:00Z") // 8 PM in New York
    private val gallery = ART.copy(id = "gallery", name = "Gallery", hours = makeHours().onDates("2026-12-24" to emptyList()))
    private val library = ART.copy(id = "library", name = "Library", hours = makeHours().onDates("2026-12-24" to emptyList(), "2026-12-25" to emptyList()))
    private val archive = library.copy(id = "archive", name = "Archive")
    private val never = ART.copy(id = "never", name = "Never", hours = makeHours(emptyList()))
    private fun bar(id: String) = ART.copy(id = id, name = id, hours = makeHours(listOf(window("18:00", "24:00"))))

    private fun TestScope.withShut(vararg venues: Venue, now: Instant = evening, zone: String = NEW_YORK): Phone {
        val t = Phone(this, zone = zone, now = now)
        t.api.lists["closed"] = venues.toList()
        return t.withList("closed")
    }

    @Test
    fun whenEverythingIsClosedTheBarGoesToAnotherDay() = runTest {
        val t = withShut(gallery, library, archive)
        assertEquals(PickNote("These places are closed now.", "Choose a day"), t.planner.pickNote)
        // One is open on the 25th, two on the 26th: a day needs two.
        assertEquals(Bar(BarKind.AnotherDay, "See what's open Sat, Dec 26, 10${S}AM", glows = true), t.planner.bar)
        t.planner.setWhen(When.At(t.planner.openAgain!!))
        assertEquals("2026-12-26T10:00", t.planner.chosen.localTimeString)
        assertTrue(t.planner.rows.all { it.canAdd })
        assertEquals(PickNote("Hours are for Sat, Dec 26, 10${S}AM.", null), t.planner.pickNote)
        assertEquals("Hours are now for Sat, Dec 26, 10${S}AM.", t.planner.announcement)
        assertEquals(BarKind.None, t.planner.bar.kind)
        assertEquals(1, t.api.search.asked.size)
    }

    @Test
    fun `from a chosen evening it looks at the days after that, and one place is better than none`() = runTest {
        val t = withShut(gallery, never, now = NOW)
        t.planner.setWhen(atTime("2026-12-24T20:00"))
        assertEquals(PickNote("Hours are for tomorrow, 8${S}PM. These places are closed then.", "Choose a day"), t.planner.pickNote)
        assertEquals("2026-12-25T10:00", t.planner.openAgain?.localTimeString)
    }

    @Test
    fun `a place that never opens leads to other words`() = runTest {
        assertEquals(Bar(BarKind.None, "Choose another day, or try other words.", glows = false), withShut(never).planner.bar)
    }

    @Test
    fun `with a day to go back to, that is what the bar does`() = runTest {
        val t = Phone(this).withDay()
        t.api.lists["closed"] = listOf(never)
        t.planner.say("closed")
        t.settle()
        assertEquals(BarKind.Back, t.planner.bar.kind)
    }

    @Test
    fun whenMostIsClosedAnotherDayIsOffered() = runTest {
        val note = PickNote("Most of these are closed now. Planning ahead?", "Choose a day")
        assertEquals(note, withShut(gallery, library, MARKET, bar("bar")).planner.pickNote)
        // Here as well as far away, where the clock is another.
        val far = withShut(gallery, library, bar("bar"), zone = LISBON_ZONE)
        assertTrue(far.planner.zoneDiffers)
        assertEquals(note, far.planner.pickNote)
        assertNull(withShut(gallery, bar("b1"), bar("b2")).planner.pickNote)
    }

    @Test
    fun closedPicksAreSaidBeforePlanning() = runTest {
        val t = Phone(this).withList()
        t.pick(ART, DESIGN, MARKET)
        assertNull(t.planner.closedPicks)
        t.planner.setWhen(atTime("2026-12-24T19:00"))
        assertEquals("City Museum of Art is closed then.", t.planner.closedPicks)
        t.planner.setWhen(atTime("2026-12-24T21:00"))
        assertEquals("Your 3 places are closed then.", t.planner.closedPicks)
        val late = Phone(this).withList()
        late.pick(ART, MARITIME, MARKET)
        late.pass(6 * 60)
        assertEquals("2 of your 3 places are closed now.", late.planner.closedPicks)
    }

    @Test
    fun aDayOfClosedPlacesOffersAnotherTime() = runTest {
        val t = Phone(this).withList()
        t.pick(ART, DESIGN)
        t.planner.setWhen(atTime("2026-12-24T21:00"))
        t.planner.openDay()
        t.settle()
        assertEquals(listOf<StopRow.Fix?>(StopRow.Fix.AnotherTime, StopRow.Fix.AnotherTime), t.planner.stopRows.map { it.warningFix })
        assertEquals("Your 2 places are closed then. You can choose another time.", t.planner.announcement)
        // One of them can be visited: then it is about that one.
        t.planner.setWhen(atTime("2026-12-24T18:30"))
        t.settle()
        assertEquals(listOf(StopRow.Fix.Remove, null), t.planner.stopRows.map { it.warningFix })
    }

    @Test
    fun `not opened yet when one gets there is closed, too`() = runTest {
        val t = Phone(this).withList()
        t.pick(ART.copy(id = "shut", hours = makeHours().onDates("2026-12-24" to emptyList())), KITCHEN)
        // The kitchen opens at five. The server says so rather than have somebody wait all day.
        val shut = "Likely closed when you get there."
        t.api.plan.once { asked ->
            answerPlan(asked).let { plan -> plan.copy(stops = plan.stops.zip(listOf("09:10", "10:20")) { stop, at -> stop.copy(arrive = at, depart = at, warning = shut) }) }
        }
        t.planner.setWhen(atTime("2026-12-24T09:00"))
        t.planner.openDay()
        t.settle()
        assertEquals(listOf<StopRow.Fix?>(StopRow.Fix.AnotherTime, StopRow.Fix.AnotherTime), t.planner.stopRows.map { it.warningFix })
        assertEquals("Your 2 places are closed then. You can choose another time.", t.planner.announcement)
    }

    @Test
    fun aShortenedVisitOffersNoFix() = runTest {
        val t = Phone(this).withList()
        val short = "Closes at 2:00 PM, only 20 min after you get there."
        t.api.plan.once { asked -> answerPlan(asked).let { plan -> plan.copy(stops = plan.stops.mapIndexed { i, stop -> if (i == 1) stop.copy(dwellMinutes = 20, warning = short) else stop }) } }
        t.pick(ART, DESIGN)
        t.planner.openDay()
        t.settle()
        assertEquals(short to null, t.planner.stopRows[1].let { it.warning to it.warningFix })
    }

    @Test
    fun `what is open at the time asked for is not said to open later`() = runTest {
        // Lunch from noon to 2, dinner from 6. The server waits for the evening, though it is open now.
        val t = Phone(this).withList()
        t.pick(ART.copy(id = "twice", hours = makeHours(listOf(window("12:00", "14:00"), window("18:00", "23:00")))), MARKET)
        t.api.plan.once { asked -> answerPlan(asked).let { plan -> plan.copy(startTime = "17:50", stops = plan.stops.mapIndexed { i, stop -> if (i == 0) stop.copy(arrive = "18:00", depart = "19:00") else stop }) } }
        t.planner.openDay()
        t.settle()
        assertNull(t.planner.dayTexts?.leaveNote)
    }

    // endregion

    // region A day under way

    @Test
    fun aDayUnderWayGoesOnFromHere() = runTest {
        // 12:50 to 1:50 PM, 2 to 3 PM, 3:10 to 4:10 PM.
        val t = Phone(this).withDay()
        t.planner.setOff()
        t.pass(75) // 1:55 PM
        assertEquals(
            listOf(true to "12:50 – 1:50${S}PM, done", false to "2 – 3${S}PM", false to "3:10 – 4:10${S}PM"),
            t.planner.stopRows.map { it.done to it.time },
        )
        t.planner.setDayMode(TravelMode.Drive)
        t.settle()
        assertEquals(listOf(DESIGN.id, MARKET.id), t.lastPlan.stops.map { it.id })
        assertEquals("City Museum of Art is done, so I left it out." to "Put it back", t.planner.message?.let { it.text to it.action?.label })
        assertEquals(listOf(DESIGN.name, MARKET.name), t.pickNames)
        assertFalse(t.planner.dayChanged)
        // It is under way still, whatever the clock says.
        assertTrue(t.planner.day!!.started)

        // The same for a place that is added: another stop is over by then.
        t.pass(75)
        t.planner.goTo(Screen.Pick)
        t.pick(MARITIME)
        t.planner.openDay()
        t.settle()
        assertEquals(listOf(MARKET.name, MARITIME.name), t.order)
        assertEquals("Museum of Design is done, so I left it out.", t.planner.message?.text)
    }

    @Test
    fun aStopThatWasLeftOutCanBePutBack() = runTest {
        val t = Phone(this).withDay()
        t.planner.setOff()
        t.pass(145) // 3:05 PM: two are over
        t.planner.setDayMode(TravelMode.Drive)
        t.settle()
        assertEquals("2 stops are done, so I left them out." to "Put them back", t.planner.message?.let { it.text to it.action?.label })
        // By now the one that is left is over, too.
        val putBack = t.planner.message!!.action!!
        t.pass(75)
        t.api.plan.failsOnce(offline())
        putBack.run()
        t.settle()
        assertEquals("That change didn't work. You seem to be offline. Your day is as it was." to 1, t.planner.message?.text to t.planner.picks.size)
        // They are asked for again, also the second time.
        t.planner.message!!.retry!!()
        t.settle()
        assertEquals(3, t.order.size)
        assertEquals(TravelMode.Drive, t.planner.day!!.response.mode)
        assertNull(t.planner.message)
    }

    /** The stop comes along, and is gone again when that does not work. */
    @Test
    fun anotherTimeWhileAStopIsPutBackKeepsTheDayAsItWas() = runTest {
        val t = Phone(this).withDay()
        t.planner.setOff()
        t.pass(75) // 1:55 PM: the art museum is over
        t.planner.setDayMode(TravelMode.Drive)
        t.settle()
        val day = t.planner.day
        t.api.plan.neverOnce()
        t.planner.message!!.action!!.run()
        t.settle()
        t.api.plan.failsOnce(offline())
        t.planner.setWhen(atTime("2026-12-24T10:00"))
        t.settle()
        assertEquals(listOf(ART.id, DESIGN.id, MARKET.id), t.lastPlan.stops.map { it.id })
        assertEquals(day to listOf(DESIGN.name, MARKET.name), t.planner.day to t.pickNames)
        assertEquals(false to "That change didn't work. You seem to be offline. Your day is as it was.", t.planner.dayChanged to t.planner.message?.text)
    }

    @Test
    fun aStopPutBackComesWithTheOrderAndTheStaysMadeByHand() = runTest {
        val t = Phone(this).withDay()
        t.planner.goFirst(MARKET.id)
        t.planner.changeStay(MARKET.id, 1)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        t.planner.setOff()
        t.pass(90) // 2:10 PM: the market is over since 2:05
        t.planner.setDayMode(TravelMode.Drive)
        t.settle()
        assertEquals("Market Hall is done, so I left it out." to listOf(ART.name, DESIGN.name), t.planner.message?.text to t.order)

        // Stopped, nothing has changed, and it can still be put back.
        t.api.plan.neverOnce()
        t.planner.message!!.action!!.run()
        t.settle()
        t.planner.stop()
        assertEquals(listOf(ART.name, DESIGN.name), t.pickNames)
        assertFalse(t.planner.dayChanged)
        assertEquals("Nothing changed. Market Hall is done, so I left it out." to "Put it back", t.planner.message?.let { it.text to it.action?.label })

        t.planner.message!!.action!!.run()
        t.settle()
        assertEquals(listOf(MARKET.name, ART.name, DESIGN.name), t.order)
        assertEquals(true to listOf<Int?>(75, 60, 60), t.lastPlan.let { it.keepOrder to it.stops.map { stop -> stop.dwellMinutes } })
        assertEquals(true to mapOf(MARKET.id to 75), t.planner.day!!.let { it.own to it.dwell })
        // The server had nothing new to say about it: what it said the first time is known.
        assertEquals("About Market Hall.", t.planner.stopRows[0].stop.note)
        assertEquals(3, t.planner.picks.size)
        assertNull(t.planner.message)
    }

    @Test
    fun putBackFromAnotherPlaceAndTriedAgainItIsStillThere() = runTest {
        val t = Phone(this).withDay()
        t.planner.setOff()
        t.pass(75)
        t.planner.setDayMode(TravelMode.Drive)
        t.settle()
        t.planner.setPlace(MIDTOWN)
        t.settle()
        t.api.plan.failsOnce(offline())
        t.planner.message!!.action!!.run()
        t.settle()
        // Another place makes it another day either way.
        assertEquals("I couldn't plan your day.", t.planner.problem?.title)
        t.planner.retry()
        t.settle()
        assertEquals(MIDTOWN.lat to 3, t.lastPlan.let { it.origin.lat to it.stops.size })
        assertEquals(3, t.order.size)
    }

    @Test
    fun `nothing is left out of a day nobody set off for that begins anew or that is all over`() = runTest {
        val idle = Phone(this).withDay()
        idle.pass(75)
        assertFalse(idle.planner.stopRows.any { it.done })
        idle.planner.setDayMode(TravelMode.Drive)
        idle.settle()
        assertEquals(3, idle.order.size)

        val anew = Phone(this).withDay()
        anew.planner.setOff()
        anew.pass(75)
        anew.planner.startFromNow()
        anew.settle()
        assertEquals(3, anew.order.size)
        assertFalse(anew.planner.day!!.started)

        val over = Phone(this).withDay()
        over.planner.setOff()
        over.pass(4 * 60)
        over.planner.setDayMode(TravelMode.Drive)
        over.settle()
        assertEquals(3, over.order.size)
    }

    @Test
    fun `an order made by hand stays for what is left of it`() = runTest {
        val t = Phone(this).withDay()
        t.planner.goFirst(MARKET.id)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        t.planner.setOff()
        t.pass(75)
        t.planner.setDayMode(TravelMode.Drive)
        t.settle()
        assertEquals(true to listOf(ART.id, DESIGN.id), t.lastPlan.let { it.keepOrder to it.stops.map { stop -> stop.id } })
    }

    @Test
    fun aTimeThatHasPassedBecomesNow() = runTest {
        val t = Phone(this).withList()
        t.planner.setWhen(atTime("${DATE}T13:00"))
        t.pick(ART, DESIGN)
        t.pass(40) // 1:20 PM: a little late is still that time
        t.planner.openDay()
        t.settle()
        assertEquals("${DATE}T13:00", t.planner.day!!.asked.localTimeString)
        t.pass(1)
        t.planner.setDayMode(TravelMode.Drive)
        t.settle()
        assertEquals("${DATE}T13:21", t.planner.day!!.asked.localTimeString)
        assertEquals("1${S}PM has passed, so this is for now.", t.planner.message?.text)
        // The same for a search.
        val list = Phone(this).withList()
        list.planner.setWhen(atTime("${DATE}T13:00"))
        list.pass(45)
        list.planner.say("lunch")
        list.settle()
        assertEquals("${DATE}T13:25", list.api.search.asked.last().localTime)
        assertEquals("1${S}PM has passed, so this is for now.", list.planner.message?.text)
    }

    @Test
    fun aStoppedPlanSaysSo() = runTest {
        val t = Phone(this).withList()
        t.pick(ART, DESIGN)
        t.api.plan.neverOnce()
        t.planner.openDay()
        t.settle()
        t.planner.stop()
        t.settle()
        assertEquals(Screen.Pick, t.planner.screen)
        assertEquals("Stopped. Your 2 places are still here.", t.planner.message?.text)
    }

    @Test
    fun aFailedNewTimePutsTheSettingBack() = runTest {
        val t = Phone(this).withDay()
        val day = t.planner.day
        for (change in listOf<() -> Unit>({ t.planner.setWhen(atTime("2026-12-24T10:00")) }, { t.planner.setDayMode(TravelMode.Drive) })) {
            t.api.plan.failsOnce(offline())
            change()
            t.settle()
            assertSame(day, t.planner.day)
            assertFalse(t.planner.dayChanged)
            assertEquals(When.Now to TravelMode.Walk, t.planner.`when` to t.planner.mode)
            // Its buttons are all there: it can be shared and changed as before.
            assertTrue(t.planner.canEdit)
            assertNull(t.planner.problem)
            assertIs<MainAction.Directions>(t.planner.mainAction)
            assertEquals("That change didn't work. You seem to be offline. Your day is as it was.", t.planner.message?.text)
        }
        // The same change once more.
        t.planner.message!!.retry!!()
        t.settle()
        assertEquals(TravelMode.Drive, t.planner.day!!.response.mode)
        assertNull(t.planner.message)
    }

    // endregion

    // region When the day is

    @Test
    fun theDayCellSaysWhenTheDayStarts() = runTest {
        val t = Phone(this).withDay()
        t.pass(5)
        assertEquals(WhenCell("Today, 12:40${S}PM", planned = false), t.planner.dayCell)
        // On the list "Now" is now.
        assertEquals("Now, 12:45${S}PM", t.planner.whenCell.text)
        // Chosen, and not worked out yet.
        val answer = t.api.plan.later()
        t.planner.setWhen(atTime("2026-12-26T09:00"))
        assertEquals(WhenCell("Sat, 9${S}AM", planned = true), t.planner.dayCell)
        t.settle()
        answer.complete(answerPlan(t.lastPlan))
        t.settle()
        // The day itself: it leaves later than asked, as the first place opens at ten.
        assertEquals(WhenCell("Sat, Dec 26, 9:50${S}AM", planned = true), t.planner.dayCell)
        t.pass(2 * 24 * 60)
        assertEquals("Tomorrow, 9:50${S}AM", t.planner.dayCell.text)
        t.pass(2 * 24 * 60)
        assertEquals("Yesterday, 9:50${S}AM", t.planner.dayCell.text)
    }

    @Test
    fun yesterdaysDayOffersANewOne() = runTest {
        val t = Phone(this).withDay()
        t.pass(11 * 60) // 11:40 PM: still the same date
        assertFalse(t.planner.dayOver)
        t.pass(60)
        assertEquals("This day was yesterday.", t.planner.dayTexts?.late)
        assertEquals(MainAction.NewDay("Plan a new day"), t.planner.mainAction)
        t.planner.clearDay()
        assertEquals(Screen.Say, t.planner.screen)
        assertEquals("Your day is cleared.", t.planner.message?.text)
        t.planner.undo()
        t.planner.startFromNow()
        t.settle()
        assertEquals("2026-12-24", t.planner.day!!.response.date)
        assertNull(t.planner.dayTexts?.late)
    }

    @Test
    fun `a night out is not over at midnight`() = runTest {
        val late = arrayOf(
            ART.copy(id = "bar", hours = makeHours(listOf(window("18:00", "03:00")))), ART.copy(id = "club", hours = makeHours(listOf(window("20:00", "05:00")))),
        )
        // 22:40 in New York; the last stop is over at 1 AM, and they are back at 1:10.
        val t = Phone(this, now = Instant.parse("2026-12-24T03:40:00Z")).withDay(*late)
        t.pass(145) // 1:05 AM
        assertFalse(t.planner.dayOver)
        t.pass(5)
        assertTrue(t.planner.dayOver)
    }

    @Test
    fun aDayThatIsOverGoesWhenSomebodyComesBack() = runTest {
        val t = Phone(this).withDay()
        t.settle()
        t.setNow(Instant.parse("2026-12-25T04:59:00Z"))
        t.planner.backOnScreen()
        assertNotNull(t.planner.day)
        t.setNow(Instant.parse("2026-12-25T05:00:00Z"))
        t.planner.backOnScreen()
        t.settle()
        assertEquals(listOf(null, emptyList<Venue>(), Screen.Say, null), listOf(t.planner.day, t.planner.picks, t.planner.screen, t.store.text))
        // It is over: nobody has to be told, and nothing to undo.
        assertNull(t.planner.message)
        assertNull(t.planner.keptUntil)
    }

    @Test
    fun theTitleDoesNotSayWhereTheDayStarts() = runTest {
        val t = Phone(this).withDay()
        assertEquals("SoHo", t.planner.placeName)
        assertFalse("SoHo" in t.planner.dayTexts!!.title)
        // The person's own page does say it.
        assertTrue("SoHo" in t.planner.dayTexts!!.leave)
    }

    @Test
    fun directionsKeepTheDevicesPositionOut() = runTest {
        val t = Phone(this, PermissionState.Granted)
        t.planner.say("museums")
        t.settle()
        t.pick(ART, DESIGN)
        t.planner.openDay()
        t.settle()
        val (first, second) = t.planner.stopRows.map { query(it.directions) }
        assertFalse("origin" in first)
        assertEquals("${ART.location.lat},${ART.location.lng}", second["origin"])
        assertFalse(HERE.lat.toString() in url(t.planner.mainAction))
        // From a place somebody typed, the way there is what they want to see.
        val typed = Phone(this).withDay()
        assertEquals("${SOHO.lat},${SOHO.lng}", query(typed.planner.stopRows[0].directions)["origin"])
        // Also on the day they have changed the place from.
        typed.planner.goTo(Screen.Pick)
        typed.planner.setPlace(MIDTOWN)
        typed.settle()
        assertEquals("${SOHO.lat},${SOHO.lng}", query(typed.planner.stopRows[0].directions)["origin"])
    }

    // endregion

    @Test
    fun whatWasCutOffWhileOdysseyWasAwayIsAskedAgain() = runTest {
        val t = Phone(this).withList()
        t.planner.togglePick(ART)
        t.planner.togglePick(DESIGN)
        val first = t.api.plan.later()
        t.planner.openDay()
        t.settle()
        t.planner.offScreen()
        first.completeExceptionally(lost())
        t.settle()
        assertEquals(DayWork.Making, t.planner.dayWork)
        assertEquals(1, t.api.plan.asked.size)
        t.planner.backOnScreen()
        t.settle()
        assertEquals(2, t.api.plan.asked.size)
        assertNotNull(t.planner.day)

        // Told only after it was back: the same.
        val cut = t.api.search.later()
        t.planner.say("lunch")
        t.settle()
        t.planner.offScreen()
        t.planner.backOnScreen()
        cut.completeExceptionally(lost())
        t.settle()
        assertEquals(Search.State.Ok, t.planner.current?.state)

        // On screen all the time, it is said.
        t.api.search.failsOnce(lost())
        t.planner.say("museums")
        t.settle()
        assertTrue(t.planner.problem!!.text.startsWith("The connection was lost."))
    }

    @Test
    fun whatIsStoppedWhileOdysseyIsAwayIsNotAskedAgain() = runTest {
        val t = Phone(this).withList()
        val cut = t.api.search.later()
        val asked = t.api.search.asked.size
        t.planner.say("lunch")
        t.settle()
        t.planner.offScreen()
        cut.completeExceptionally(lost())
        t.settle()
        t.planner.stop()
        t.planner.backOnScreen()
        t.settle()
        assertEquals(asked + 1, t.api.search.asked.size)
        assertFalse(t.planner.searching)
    }
}
