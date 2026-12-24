package com.eugenebednik.odyssey.core

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject

// The way back, and answers that come too late. Twin of planner.test.ts and trail.test.ts. A phone
// has no Forward and no address, so what those need is the website's alone.
class PlannerTrailTest {
    // region The way back

    @Test
    fun backShowsTheListBefore() = runTest {
        val t = Phone(this).withList()
        t.planner.setReach(Reach(TravelMode.Drive, 20))
        t.settle()
        t.planner.setPlace(MIDTOWN)
        t.settle()
        t.planner.search("lunch")
        t.settle()
        t.planner.setWhen(atTime("2026-12-24T10:00"))
        val calls = t.api.search.asked.size
        fun state() = listOf(t.planner.wordsOnScreen, t.planner.placeName, t.planner.howFarText)
        assertEquals(listOf("lunch", "Midtown", "20 min drive"), state())
        t.planner.back()
        assertEquals(listOf("museums", "Midtown", "20 min drive"), state())
        t.planner.back()
        assertEquals(listOf("museums", "SoHo", "20 min drive"), state())
        t.planner.back()
        assertEquals(listOf("museums", "SoHo", "30 min walk"), state())
        // The time has nothing to do with the list.
        assertEquals(atTime("2026-12-24T10:00"), t.planner.`when`)
        assertEquals(calls, t.api.search.asked.size)
        assertTrue(t.planner.back())
        assertEquals(Screen.Say, t.planner.screen)
        assertFalse(t.planner.canGoBack)
        assertFalse(t.planner.back())
    }

    @Test
    fun `from a sheet over an open stop to the question no screen comes twice`() = runTest {
        val t = Phone(this).withList()
        t.planner.search("lunch")
        t.settle()
        t.pick(ART, MARKET)
        t.planner.openDay()
        t.settle()
        t.planner.openStop(ART.id)
        val seen = mutableListOf<String>()
        do {
            seen += t.planner.screen.wire + (if (t.planner.screen == Screen.Pick) t.planner.current!!.words else "") + (if (t.planner.editStopId != null) "+" else "")
        } while (t.planner.back())
        assertEquals(listOf("day+", "day", "picklunch", "pickmuseums", "say"), seen)
    }

    @Test
    fun entriesHoldNoWordsAndNoPlace() = runTest {
        val t = Phone(this, PermissionState.Granted).withDay()
        val seen = mutableListOf<Entry>()
        fun look() = seen.addAll(t.planner.trail.entries)
        t.planner.openStop(ART.id)
        look()
        t.planner.goTo(Screen.Pick)
        t.planner.openRow(MARITIME.id)
        look()
        t.planner.openSheet(Sheet.Where)
        t.planner.typePlace("Lisbon")
        t.settle()
        look()
        t.planner.startNewDay()
        t.settle()
        t.planner.openSheet(Sheet.Menu)
        look()
        assertTrue(t.planner.trail.entries.size > 4)
        for (entry in seen) {
            // Written out, it is names and small numbers, and there is nothing else to an entry.
            val json = OdysseyJson.encodeToJsonElement(Entry.serializer(), entry) as JsonObject
            assertTrue(setOf("edit", "n", "open", "run", "screen", "sheet").containsAll(json.keys), json.toString())
            assertTrue(entry.n in 0..99 && entry.run in 0..999_999)
        }
    }

    @Test
    fun entriesOfAnEarlierLoadAreSkipped() = runTest {
        val t = Phone(this).withList()
        // As if they had been put back after the app was closed. The lists they show are gone.
        val run = t.planner.trail.current!!.run
        t.planner.trail.push(Entry(run + 1, Screen.Pick, n = 1))
        t.planner.trail.push(Entry(run + 1, Screen.Day))
        t.planner.search("lunch")
        t.settle()
        assertTrue(t.planner.back())
        assertEquals("museums", t.planner.wordsOnScreen)
        assertEquals(listOf("say", "pick1"), t.steps)

        // A new launch begins with nothing behind it.
        val again = Phone(this, run = 2)
        assertEquals(listOf("say"), again.steps)
        assertFalse(again.planner.back())
    }

    @Test
    fun anOpenRowLeavesOneEntry() = runTest {
        val t = Phone(this).withList()
        t.planner.openRow(ART.id)
        t.planner.openRow(DESIGN.id)
        assertEquals(listOf("say", "pick1", "pick1+"), t.steps)
        t.planner.search("lunch")
        t.settle()
        assertNull(t.planner.openVenueId)
        assertEquals(listOf("say", "pick1", "pick2"), t.steps)
        t.planner.back()
        assertEquals("museums", t.planner.wordsOnScreen)
        assertNull(t.planner.openVenueId)
        t.planner.openRow(ART.id)
        t.planner.back()
        assertNull(t.planner.openVenueId)
        assertEquals(Screen.Pick, t.planner.screen)
    }

    @Test
    fun `tapped again, a row and a stop close`() = runTest {
        val t = Phone(this).withDay()
        t.planner.openStop(ART.id)
        assertEquals(ART.id, t.planner.editStopId)
        t.planner.openStop(ART.id)
        assertNull(t.planner.editStopId)

        t.planner.goTo(Screen.Pick)
        t.planner.openRow(ART.id)
        t.planner.openRow(ART.id)
        assertNull(t.planner.openVenueId)
        t.planner.openRow(ART.id)
        // The step that is on screen already: closes what lies over it.
        t.planner.goTo(Screen.Pick)
        assertNull(t.planner.openVenueId)
        assertEquals(listOf("say", "pick1", "day", "pick1"), t.steps)
    }

    @Test
    fun `the step bar goes to the last list there is, with its own place and distance`() = runTest {
        val t = Phone(this).withList()
        t.planner.goTo(Screen.Say)
        t.planner.setReach(Reach(TravelMode.Drive, 20))
        t.planner.setPlace(MIDTOWN)
        t.settle()
        assertTrue(t.planner.canOpen.pick)
        t.planner.goTo(Screen.Pick)
        assertEquals("SoHo" to "30 min walk", t.planner.placeName to t.planner.howFarText)
        assertEquals(1, t.api.search.asked.size)

        // Without one there is nothing to go to.
        val fresh = Phone(this)
        fresh.planner.goTo(Screen.Pick)
        assertEquals(Screen.Say, fresh.planner.screen)
    }

    @Test
    fun `the plain list of steps the apps use works the same`() = runTest {
        val t = Phone(this).withDay()
        t.planner.openStop(ART.id)
        t.planner.openSheet(Sheet.Share)
        val seen = mutableListOf<String>()
        do seen += listOfNotNull(t.planner.screen.wire, t.planner.sheet?.wire).joinToString(":") while (t.planner.back())
        assertEquals(listOf("day:share", "day", "pick", "say"), seen)
        assertFalse(t.planner.trail.canGoBack)
        assertEquals(3, t.planner.picks.size)
    }

    @Test
    fun `the list itself tells nobody about what it was told, and stops at its first step`() {
        val trail = MemoryTrail()
        val told = mutableListOf<Int>()
        trail.listen { told += it.n }
        assertNull(trail.current)
        assertFalse(trail.back())
        trail.replace(Entry(1, Screen.Say))
        trail.push(Entry(1, Screen.Pick, n = 1))
        trail.push(Entry(1, Screen.Pick, n = 2))
        trail.replace(Entry(1, Screen.Pick, n = 3))
        assertEquals(listOf(0, 1, 3), trail.entries.map { it.n })
        assertTrue(trail.back())
        assertTrue(trail.back())
        assertFalse(trail.back())
        assertEquals(listOf(1, 0), told)
    }

    @Test
    fun `Back while something is under way is Stop`() = runTest {
        val t = Phone(this).withList()
        t.api.search.neverOnce()
        t.planner.search("lunch")
        t.settle()
        t.planner.back()
        assertFalse(t.planner.searching)
        assertEquals("museums", t.planner.wordsOnScreen)
        t.pick(ART, DESIGN)
        t.api.plan.neverOnce()
        t.planner.openDay()
        t.settle()
        t.planner.back()
        assertEquals(Screen.Pick, t.planner.screen)
        assertEquals(DayWork.None, t.planner.dayWork)
        assertEquals(2, t.planner.picks.size)
    }

    @Test
    fun `the question where is never gone back to once a place is known`() = runTest {
        val t = Phone(this)
        t.planner.say("museums")
        t.planner.setPlace(SOHO)
        t.settle()
        assertEquals(listOf("say", "pick1"), t.steps)
    }

    @Test
    fun `a sheet closes each way to the screen under it`() = runTest {
        val t = Phone(this).withList()
        val ways = listOf<() -> Unit>({ t.planner.back() }, { t.planner.closeSheet() }, { t.planner.setWhen(atTime("2026-12-24T10:00")) })
        for (close in ways) {
            t.planner.openSheet(Sheet.When)
            close()
            t.settle()
            assertNull(t.planner.sheet)
            assertEquals(Screen.Pick, t.planner.screen)
            assertEquals(listOf("say", "pick1"), t.steps)
        }
    }

    @Test
    fun `keeps the last five lists, and an older step is passed over`() = runTest {
        val t = Phone(this).withList()
        for (words in listOf("lunch", "parks", "bikes", "books", "music")) {
            t.planner.search(words)
            t.settle()
        }
        assertEquals(listOf("lunch", "parks", "bikes", "books", "music"), t.planner.searches.map { it.words })
        repeat(4) { t.planner.back() }
        assertEquals("lunch", t.planner.wordsOnScreen)
        t.planner.back()
        assertEquals(Screen.Say, t.planner.screen)
    }

    // endregion

    // region lateAnswersAreDropped

    @Test
    fun `late answers are dropped for a search`() = runTest {
        val t = Phone(this).withList()
        val slow = t.api.search.later()
        t.planner.search("parks")
        t.settle()
        t.planner.search("lunch")
        t.settle()
        slow.complete(makeResponse(listOf(PARK)))
        t.settle()
        assertEquals("lunch" to LUNCH, t.planner.shown!!.let { it.words to it.venues })
        assertEquals("2 places found. Pick the places you like.", t.planner.announcement)
    }

    @Test
    fun `what was stopped before it was sent is never sent`() = runTest {
        val t = Phone(this)
        t.api.context.answer = { kotlinx.coroutines.awaitCancellation() }
        t.planner.setPlace(LISBON)
        t.planner.say("museums")
        t.planner.stop()
        t.advance(PlannerModel.ZONE_WAIT_MS)
        assertTrue(t.api.search.asked.isEmpty())

        t.planner.say("museums")
        t.advance(PlannerModel.ZONE_WAIT_MS)
        t.pick(ART, DESIGN)
        t.planner.openDay()
        t.planner.stop()
        t.advance(PlannerModel.ZONE_WAIT_MS)
        assertTrue(t.api.plan.asked.isEmpty())
    }

    @Test
    fun `a wider search left for another step takes its distance with it`() = runTest {
        val t = Phone(this).withList()
        t.api.search.neverOnce()
        t.planner.setReach(Reach(TravelMode.Drive, 20))
        assertEquals("20 min drive", t.planner.howFarText)
        t.planner.goTo(Screen.Say)
        assertEquals("30 min walk", t.planner.howFarText)
    }

    @Test
    fun `late answers are dropped for a plan`() = runTest {
        val t = Phone(this).withDay()
        val slow = t.api.plan.later()
        t.planner.setDayMode(TravelMode.Drive)
        t.settle()
        val late = t.lastPlan
        t.planner.stop()
        val day = t.planner.day
        slow.complete(answerPlan(late))
        t.settle()
        assertSame(day, t.planner.day)
        assertEquals(DayWork.None, t.planner.dayWork)
    }

    @Test
    fun `nobody is told of late failures`() = runTest {
        val t = Phone(this).withDay()
        val plan = t.api.plan.later()
        t.planner.setDayMode(TravelMode.Drive)
        t.settle()
        t.planner.stop()
        val edit = t.api.plan.later()
        t.planner.goFirst(MARKET.id)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        t.planner.undo()
        t.planner.goTo(Screen.Pick)
        val search = t.api.search.later()
        t.planner.search("lunch")
        t.settle()
        t.planner.stop()
        val said = t.planner.announcement
        for (slow in listOf(plan, edit, search)) slow.completeExceptionally(broken())
        t.settle()
        assertEquals(listOf(null, null, null), listOf(t.planner.dayError, t.planner.problem, t.planner.message))
        assertEquals(said, t.planner.announcement)
    }

    @Test
    fun `late answers are dropped for a change by hand`() = runTest {
        val t = Phone(this).withDay()
        val day = t.planner.day
        val slow = t.api.plan.later()
        t.planner.goFirst(MARKET.id)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        t.planner.undo()
        slow.complete(answerPlan(t.lastPlan))
        t.settle()
        assertSame(day, t.planner.day)
        assertNull(t.planner.message)
    }

    @Test
    fun `late answers are dropped for a name and for the weather`() = runTest {
        val t = Phone(this)
        val name = t.api.reverse.later()
        val weather = t.api.context.later()
        t.planner.useDevice()
        t.settle()
        t.planner.setPlace(LISBON)
        t.settle()
        name.complete(SOHO)
        weather.complete(makeContext())
        t.settle()
        assertEquals("Alfama", t.planner.placeName)
        assertEquals(LISBON_ZONE, t.planner.zone)
    }

    // endregion

    // region Something open over what is under way

    private val closers = mapOf<String, (Phone) -> Unit>("cross" to { it.planner.closeSheet() }, "Back" to { it.planner.back() })
    private val sheets = listOf(Sheet.Where, Sheet.When, Sheet.Reach, Sheet.Menu)

    @Test
    fun aSheetOverASearchChangesNothing() = runTest {
        for ((close, how) in closers) for (sheet in sheets) {
            val what = "$sheet closed by $close"
            val t = Phone(this).withList()
            val answer = t.api.search.later()
            t.planner.say("lunch")
            t.settle()
            t.planner.openSheet(sheet)
            how(t)
            t.settle()
            assertNull(t.planner.sheet, what)
            assertEquals(listOf(Screen.Pick, true, "lunch"), listOf(t.planner.screen, t.planner.searching, t.planner.wordsOnScreen), what)
            assertEquals(listOf("say", "pick1", "pick2"), t.steps, what)
            answer.complete(makeResponse(LUNCH))
            t.settle()
            assertEquals(listOf(MARKET.name, KITCHEN.name), t.planner.rows.map { it.venue.name }, what)
            t.planner.back()
            t.settle()
            assertEquals("museums", t.planner.wordsOnScreen, what)
        }
    }

    @Test
    fun `'Stop' and Back do what they always do afterwards`() = runTest {
        for ((_, how) in closers) for (sheet in sheets) for (end in listOf<(Phone) -> Unit>({ it.planner.stop() }, { it.planner.back() })) {
            val t = Phone(this).withList()
            t.api.search.neverOnce()
            t.planner.say("lunch")
            t.settle()
            t.planner.openSheet(sheet)
            how(t)
            t.settle()
            end(t)
            t.settle()
            assertEquals(listOf(Screen.Pick, false, "museums"), listOf(t.planner.screen, t.planner.searching, t.planner.wordsOnScreen))
            assertEquals(listOf("say", "pick1"), t.steps)
        }
    }

    @Test
    fun aSheetOverAPlanChangesNothing() = runTest {
        for ((close, how) in closers) for (sheet in sheets) {
            val what = "$sheet closed by $close"
            val t = Phone(this).withList()
            val answer = t.api.plan.later()
            t.pick(ART, DESIGN)
            t.planner.openDay()
            t.settle()
            t.planner.openSheet(sheet)
            how(t)
            t.settle()
            assertEquals(listOf(null, Screen.Day, DayWork.Making), listOf(t.planner.sheet, t.planner.screen, t.planner.dayWork), what)
            answer.complete(answerPlan(t.lastPlan))
            t.settle()
            assertEquals(2, t.order.size, what)
            assertEquals(listOf("say", "pick1", "day"), t.steps, what)
        }
    }

    @Test
    fun `an open stop that is closed does not stop the new times`() = runTest {
        for (close in listOf<(Phone) -> Unit>({ it.planner.openStop(ART.id) }, { it.planner.back() })) {
            val t = Phone(this).withDay()
            t.api.plan.neverOnce()
            t.planner.openStop(ART.id)
            t.planner.startFromNow()
            t.settle()
            close(t)
            t.settle()
            assertEquals(listOf<Any?>(null, Screen.Day, DayWork.Making), listOf<Any?>(t.planner.editStopId, t.planner.screen, t.planner.dayWork))
        }
    }

    @Test
    fun `a first plan that fails under a sheet goes back to the list, and so does 'Stop'`() = runTest {
        val t = Phone(this).withList()
        t.pick(ART, DESIGN)
        val answer = t.api.plan.later()
        t.planner.openDay()
        t.settle()
        t.planner.openSheet(Sheet.Menu)
        answer.completeExceptionally(broken())
        t.settle()
        assertEquals(listOf(Screen.Pick, null, "I couldn't plan your day."), listOf(t.planner.screen, t.planner.sheet, t.planner.problem?.title))
        t.api.plan.neverOnce()
        t.planner.openDay()
        t.settle()
        t.planner.openSheet(Sheet.Menu)
        t.planner.stop()
        t.settle()
        assertEquals(listOf(Screen.Pick, DayWork.None), listOf(t.planner.screen, t.planner.dayWork))
        assertEquals(listOf("say", "pick1"), t.steps)
    }

    @Test
    fun `while the place is being found, too, and 'Type a place instead' without a place goes on finding`() = runTest {
        val t = Phone(this, PermissionState.Granted)
        repeat(2) { t.location.fix.neverOnce() }
        t.planner.say("museums")
        t.settle()
        fun state() = listOf(t.planner.screen, t.planner.searching, t.planner.locating)
        t.planner.openSheet(Sheet.Where)
        t.planner.closeSheet()
        t.settle()
        assertEquals(listOf(Screen.Pick, true, Locating.Finding), state())
        t.planner.openSheet(Sheet.Where)
        t.planner.stopFinding()
        t.planner.back()
        t.settle()
        assertEquals(listOf(Screen.Pick, true, Locating.Finding), state())
        assertEquals(2, t.location.fix.asked.size)
        t.planner.stop()
        t.settle()
        assertEquals(Screen.Say to false, t.planner.screen to t.planner.searching)
    }

    @Test
    fun `whatever is pressed, in whatever order, there is a way on`() = runTest {
        // A small random walk, the same in every run.
        val dice = Random(20261223)
        repeat(300) { walk ->
            val t = Phone(this, if (walk % 3 == 0) PermissionState.Granted else null).withList()
            val planner = t.planner
            t.api.search.answer = { asked ->
                delay(300)
                if (dice.nextInt(6) == 0) throw offline()
                makeResponse(t.api.lists[asked.query] ?: MUSEUMS)
            }
            t.api.plan.answer = { asked ->
                delay(300)
                if (dice.nextInt(6) == 0) throw broken()
                answerPlan(asked)
            }
            val did = mutableListOf<String>()
            fun bare(run: () -> Unit): () -> Unit = { if (planner.sheet == null) run() }
            val moves = listOf<Pair<String, () -> Unit>>(
                "say" to bare { planner.say(listOf("lunch", "museums", "nothing", "parks")[dice.nextInt(4)]) },
                "add" to bare { if (!planner.searching) planner.rows.randomOrNull(dice)?.let { planner.togglePick(it.venue) } },
                "open" to bare { if (!planner.searching) planner.rows.randomOrNull(dice)?.let { planner.openRow(it.venue.id) } },
                "day" to bare { planner.openDay() },
                "sheet" to { planner.openSheet(listOf(Sheet.Where, Sheet.When, Sheet.Reach, Sheet.Menu, Sheet.Share)[dice.nextInt(5)]) },
                "cross" to { planner.closeSheet() },
                "back" to { planner.back() },
                "back" to { planner.back() },
                "stop" to bare { planner.stop() },
                "pick" to bare { planner.goTo(Screen.Pick) },
                "step 1" to bare { planner.goTo(Screen.Say) },
                "retry" to { planner.retry() },
                "stay" to { planner.stopRows.firstOrNull()?.let { planner.changeStay(it.stop.id, 15) } },
                "undo" to { planner.undo() },
                "clear" to bare { planner.clearDay() },
                "wait" to {},
            )
            repeat(25) {
                val (name, run) = moves[dice.nextInt(moves.size)]
                did += name
                run()
                t.advance(dice.nextInt(3) * 200L)
            }
            if (planner.sheet != null) planner.closeSheet()
            t.advance(5_000)
            val at = "${did.joinToString()} -> ${planner.screen}"
            // Nothing goes on for ever, no step stands there empty, and no change is left hanging.
            assertFalse(planner.searching, at)
            assertEquals(DayWork.None, planner.dayWork, at)
            assertNull(planner.draft, at)
            if (planner.screen == Screen.Day) assertNotNull(planner.day, at)
            if (planner.screen == Screen.Pick) assertNotNull(planner.current, at)
            assertEquals(listOf(planner.screen, null), planner.trail.entries.last().let { listOf(it.screen, it.sheet) }, at)
        }
    }

    // endregion
}
