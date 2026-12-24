package com.eugenebednik.odyssey.core

import java.io.File
import java.time.Instant
import java.time.ZoneId
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject

// The day kept on this phone (section 14 of the design). Twin of planner.test.ts, dayStore.test.ts
// and OdysseyKit's DayStoreTests. What is said there of loading the page again is here opening the app.
class DayStoreTest {
    private val folder: File = createTempDirectory("odyssey").toFile()
    private val file = File(folder, "odyssey.day")

    @AfterTest
    fun cleanUp() {
        folder.deleteRecursively()
    }

    /** The app is closed and opened again. */
    private fun kotlinx.coroutines.test.TestScope.again(t: Phone, permission: PermissionState? = null, now: Instant = NOW) =
        Phone(this, permission, store = t.store, now = now, run = 2)

    // region Opening the app again

    @Test
    fun aReloadKeepsPicksAndDay() = runTest {
        val t = Phone(this).withDay()
        t.planner.goFirst(MARKET.id)
        t.advance(PlannerModel.EDIT_WAIT_MS)
        t.planner.setDayMode(TravelMode.Drive)
        t.settle()
        val planner = again(t).planner
        assertTrue(planner.ready)
        assertEquals(Screen.Day, planner.screen)
        assertEquals(t.planner.day, planner.day)
        assertEquals(t.planner.picks, planner.picks)
        assertEquals(SOHO, planner.place)
        assertEquals(TravelMode.Drive, planner.mode)
        assertFalse(planner.dayChanged)
        assertEquals("Dec 24", planner.keptUntil)
        // It goes on from there: the order made by hand is still the person's.
        assertTrue(planner.day!!.own)
    }

    @Test
    fun `with picks only, it is the question again, and the picks are there`() = runTest {
        val t = Phone(this).withList()
        t.pick(ART, DESIGN)
        t.settle()
        val planner = again(t).planner
        assertEquals(Screen.Say, planner.screen)
        assertEquals(2, planner.picks.size)
        assertEquals(CanOpen(pick = false, day = true), planner.canOpen)
        // The field is empty: the words were not kept.
        assertEquals("", planner.fieldWords)
    }

    @Test
    fun `a day that no longer fits the picks is not shown as if it did`() = runTest {
        val t = Phone(this).withDay()
        t.planner.goTo(Screen.Pick)
        t.pick(MARITIME)
        t.settle()
        val planner = again(t).planner
        assertEquals(Screen.Say, planner.screen)
        assertTrue(planner.dayChanged)
    }

    @Test
    fun aReloadAsksForNothing() = runTest {
        val t = Phone(this, PermissionState.Granted).withDay()
        val again = again(t, PermissionState.Granted)
        again.settle()
        assertTrue(again.location.fix.asked.isEmpty())
        assertEquals(0, again.api.run { search.asked.size + plan.asked.size + travel.asked.size + searchLocations.asked.size })
        // The weather may be.
        assertEquals(1, again.api.context.asked.size)
    }

    @Test
    fun aRestoredDayGoesBackToSayIt() = runTest {
        val planner = again(Phone(this).withDay()).planner
        assertTrue(planner.back())
        assertEquals(Screen.Say, planner.screen)
        assertEquals(3, planner.picks.size)
        assertFalse(planner.back())
    }

    @Test
    fun aStoredDayIsForgottenTheDayAfter() = runTest {
        val t = Phone(this).withDay()
        // Until the last minute of the 24th, by the clock in New York.
        assertNotNull(again(t, now = Instant.parse("2026-12-25T04:59:00Z")).planner.day)
        val over = again(t, now = Instant.parse("2026-12-25T05:00:00Z"))
        assertNull(over.planner.day)
        assertTrue(over.planner.picks.isEmpty())
        assertNull(over.planner.place)
        assertEquals(Screen.Say, over.planner.screen)
        assertNull(over.store.text)
    }

    @Test
    fun `a day further ahead is kept until the day after it but never longer than thirty days`() = runTest {
        val t = Phone(this).withDay()
        t.planner.setWhen(atTime("2027-01-04T10:00"))
        t.settle()
        assertEquals("Jan 5", t.planner.keptUntil)
        t.planner.setWhen(atTime("2027-03-01T10:00"))
        t.settle()
        assertEquals("Jan 22", t.planner.keptUntil)
    }

    @Test
    fun `planned for Saturday, and 'Now' chosen again since - the day itself is still for Saturday`() = runTest {
        val t = Phone(this).withList()
        t.pick(ART, DESIGN)
        t.planner.setWhen(atTime("2026-12-26T12:00"))
        t.planner.openDay()
        t.settle()
        val zone = ZoneId.of(NEW_YORK)
        assertEquals("2026-12-27", t.saved().copy(`when` = When.Now).keptUntil(zone))
        assertEquals("2026-12-24", t.saved().copy(`when` = When.Now, day = null).keptUntil(zone))
        // Over the end of a year.
        assertEquals("2027-01-01", t.saved().copy(`when` = atTime("2026-12-31T10:00")).keptUntil(zone))
    }

    @Test
    fun aDayCountsFromItsOwnDateNotFromTheLastChange() = runTest {
        val t = Phone(this).withDay()
        t.settle()
        val zone = ZoneId.of(NEW_YORK)
        val stored = t.saved().copy(changedAt = NOW.plusSeconds(24 * 3600))
        assertEquals("2026-12-24", stored.keptUntil(zone))
        // Another place was picked that day, for a day that is still to be made.
        assertEquals("2026-12-25", stored.copy(picks = listOf(ART, KITCHEN)).keptUntil(zone))
        // Another date was chosen for it, and it is not worked out yet.
        assertEquals("2026-12-29", stored.copy(`when` = atTime("2026-12-28T10:00")).keptUntil(zone))
    }

    @Test
    fun clearedAndPutBackTheDayAfterItIsKeptNoLonger() = runTest {
        val t = Phone(this).withDay()
        t.settle()
        // The next morning: cleared, and brought back.
        t.setNow(NOW.plusSeconds(20 * 3600))
        t.planner.clearDay()
        t.settle()
        t.planner.undo()
        t.settle()
        assertEquals("Dec 24", t.planner.keptUntil)
        assertNull(again(t, now = Instant.parse("2026-12-25T05:00:00Z")).planner.day)
        // Without a day, it is about the day the places were picked.
        val picked = Phone(this, now = NOW.plusSeconds(20 * 3600)).withList()
        picked.pick(ART)
        picked.settle()
        assertEquals("Dec 25", picked.planner.keptUntil)
    }

    @Test
    fun `looking around does not keep it any longer`() = runTest {
        val t = Phone(this).withDay()
        val kept = t.saved().changedAt
        t.pass(60)
        t.planner.goTo(Screen.Pick)
        t.settle()
        assertEquals(kept, t.saved().changedAt)
        t.pick(MARITIME)
        t.settle()
        assertTrue(t.saved().changedAt > kept)
    }

    // endregion

    // region Clearing it

    @Test
    fun clearingTheDayCanBeUndone() = runTest {
        val t = Phone(this).withDay()
        val day = t.planner.day
        val picks = t.planner.picks
        t.planner.openSheet(Sheet.Menu)
        t.planner.clearDay()
        t.settle()
        assertEquals(Screen.Say, t.planner.screen)
        assertTrue(t.planner.picks.isEmpty())
        assertNull(t.planner.day)
        assertEquals("Your day is cleared." to null, t.planner.message?.let { it.text to it.seconds })
        assertNull(t.store.text)
        assertNull(t.planner.keptUntil)

        t.planner.undo()
        t.settle()
        assertEquals(Screen.Day, t.planner.screen)
        assertSame(day, t.planner.day)
        assertSame(picks, t.planner.picks)
        assertEquals(3, t.saved().picks.size)
    }

    @Test
    fun signingOutClearsTheStoredDay() = runTest {
        val t = Phone(this, PermissionState.Granted).withDay()
        t.planner.forgetDay()
        t.settle()
        assertNull(t.store.text)
        assertEquals(Screen.Say, t.planner.screen)
        val left = listOf(t.planner.message, t.planner.day, t.planner.place, t.planner.here, t.planner.shown, t.planner.context, t.planner.handOver)
        assertTrue(left.all { it == null }, left.toString())
        assertTrue(t.planner.picks.isEmpty())
        assertEquals("", t.planner.fieldWords)
        assertTrue(t.location.watches.isEmpty())
        // Nor does Back bring anything of it.
        t.planner.back()
        assertEquals(Screen.Say, t.planner.screen)
    }

    @Test
    fun `there is nothing to clear without a day`() = runTest {
        val t = Phone(this).withList()
        t.planner.clearDay()
        assertNull(t.planner.message)
        assertEquals(Screen.Pick, t.planner.screen)
    }

    @Test
    fun `a day that began where the person was gets its name after a reload too`() = runTest {
        val t = Phone(this, PermissionState.Granted)
        t.api.reverse.failsOnce(offline())
        t.planner.say("museums")
        t.settle()
        t.pick(ART)
        t.settle()
        val again = again(t)
        assertEquals("Near you", again.planner.whereText)
        again.settle()
        assertEquals("SoHo", again.planner.whereText)
        assertTrue(again.location.fix.asked.isEmpty())
    }

    // endregion

    // region What is in it

    @Test
    fun theStoreHoldsNoWordsAndNoLists() = runTest {
        // Near the person themselves, so that their pin follows them as well.
        val t = Phone(this, PermissionState.Granted)
        t.planner.say("museums")
        t.settle()
        t.pick(ART, DESIGN)
        t.planner.openDay()
        t.settle()
        t.planner.goTo(Screen.Pick)
        t.planner.search("a very particular wish")
        t.settle()
        t.planner.openRow(MARITIME.id)
        val walked = Coordinate(HERE.lat + 0.0019, HERE.lng + 0.0023)
        t.location.moveTo(walked)
        t.planner.setReach(Reach(TravelMode.Walk, 45))
        t.settle()
        val text = t.store.text!!
        val stored = t.saved()
        assertEquals(
            setOf("changedAt", "day", "picks", "place", "placeSource", "reach", "version", "when", "zone"),
            OdysseyJson.parseToJsonElement(text).jsonObject.keys,
        )
        assertFalse("particular wish" in text)
        assertFalse("museums" in text)
        // Where the day starts is kept; where the person has walked since is not.
        assertEquals(HERE, stored.place.coordinate)
        assertEquals(walked, t.planner.here)
        assertFalse(walked.lat.toString() in text || walked.lng.toString() in text)
        // Neither a place that was only in the list.
        assertFalse(MARITIME.name in text)
    }

    @Test
    fun `what is not confirmed yet is kept beside the day, not as the day`() = runTest {
        val t = Phone(this).withDay()
        val before = t.saved()
        t.planner.removeStop(ART.id)
        t.advance(PlannerModel.EDIT_WAIT_MS - 1)
        assertEquals(before.copy(changedAt = t.saved().changedAt, draft = Draft(listOf(DESIGN.id, MARKET.id), emptyMap())), t.saved())
        t.advance(1)
        t.settle()
        assertEquals(listOf(DESIGN, MARKET), t.saved().picks)
        assertNull(t.saved().draft)
    }

    @Test
    fun aChangeUnderWayIsKept() = runTest {
        val t = Phone(this).withDay()
        t.planner.removeStop(ART.id)
        t.planner.changeStay(DESIGN.id, 15)
        t.settle()
        val again = Phone(this, store = t.store)
        // The same as before: the new order, with times that are still being worked out.
        assertEquals(Screen.Day, again.planner.screen)
        assertEquals(listOf(DESIGN.name, MARKET.name), again.order)
        assertEquals(listOf(75, true), again.planner.stopRows[0].let { listOf(it.stay, it.dim) })
        again.settle()
        assertEquals(1, again.api.plan.asked.size)
        assertEquals(true, again.lastPlan.keepOrder)
        assertEquals(listOf(DESIGN.id to 75, MARKET.id to 60), again.lastPlan.stops.map { it.id to it.dwellMinutes })
        assertEquals(2, again.planner.day!!.response.stops.size)
        assertNull(again.planner.message)
        assertNull(t.saved().draft)
    }

    @Test
    fun `a change that does not work afterwards leaves the day as it was before it`() = runTest {
        val t = Phone(this).withDay()
        t.planner.removeStop(ART.id)
        t.settle()
        val again = Phone(this, store = t.store, set = { plan.failsOnce(offline()) })
        again.settle()
        assertEquals(3, again.order.size)
        assertEquals(3, again.planner.picks.size)
        assertEquals("That change didn't work. Your day is as it was.", again.planner.message?.text)
    }

    @Test
    fun everythingThatWasKeptCanBeOpenedAgain() = runTest {
        val t = Phone(this).withList()
        val odd = listOf("https://www.joe's-pizza.example/o'neill", "HTTPS://EXAMPLE.COM/Menu", "www.example.com", "http://example.com/a menu", "javascript:alert(1)", "")
        t.pick(*odd.mapIndexed { i, url -> ART.copy(id = "v$i", name = "Place $i", websiteUrl = url, googleMapsUrl = url) }.toTypedArray())
        t.settle()
        val picks = Phone(this, store = t.store).planner.picks
        assertEquals(6, picks.size)
        // Only what is no address is gone.
        val good = listOf(odd[0], odd[1], null, null, null, null)
        assertEquals(good to good, picks.map { it.websiteUrl } to picks.map { it.googleMapsUrl })
    }

    @Test
    fun `a change that does not fit the day goes, the day stays`() = runTest {
        val good = Phone(this).withDay().saved()
        for (order in listOf(emptyList(), listOf("somewhere-else"), listOf(ART.id, ART.id))) {
            val raw = OdysseyJson.encodeToString(StoredDay.serializer(), good.copy(draft = Draft(order, emptyMap())))
            assertEquals(good, StoredDay.parse(raw), order.toString())
        }
    }

    /** The JSON with one value in it replaced; numbers in the path are places in a list. */
    private fun JsonElement.with(vararg path: Any, to: JsonElement): JsonElement {
        if (path.isEmpty()) return to
        val rest = path.drop(1).toTypedArray()
        return when (val step = path[0]) {
            is Int -> JsonArray(jsonArray.mapIndexed { i, item -> if (i == step) item.with(*rest, to = to) else item })
            else -> JsonObject(jsonObject + (step.toString() to (jsonObject[step] ?: to).with(*rest, to = to)))
        }
    }

    @Test
    fun aBrokenStoredDayIsIgnored() = runTest {
        val good = OdysseyJson.parseToJsonElement(Phone(this).withDay().store.text!!)
        assertNotNull(StoredDay.parse(good.toString()))
        val spoiled = mapOf(
            "no JSON" to "{\"version\":1,",
            "another version" to good.with("version", to = JsonPrimitive(99)).toString(),
            "no picks" to good.with("picks", to = JsonArray(emptyList())).toString(),
            "too many picks" to good.with("picks", to = JsonArray(List(9) { good.jsonObject["picks"]!!.jsonArray[0] })).toString(),
            "a time that is none" to good.with("day", "response", "stops", 0, "arrive", to = JsonPrimitive("noon")).toString(),
            "a reach that is not offered" to good.with("reach", "minutes", to = JsonPrimitive(7)).toString(),
            "a place that is nowhere" to good.with("place", "lat", to = JsonPrimitive(191.0)).toString(),
            "a date that is none" to good.with("when", to = JsonObject(mapOf("kind" to JsonPrimitive("at"), "local" to JsonPrimitive("soon")))).toString(),
            "no place" to good.with("place", to = JsonNull).toString(),
            "changed nobody knows when" to good.with("changedAt", to = JsonPrimitive("recently")).toString(),
            "a day without stops" to good.with("day", "response", "stops", to = JsonArray(emptyList())).toString(),
            "a stay in words" to good.with("day", "dwell", to = JsonObject(mapOf(ART.id to JsonPrimitive("long")))).toString(),
            "a list" to "[]",
            "null" to "null",
            "nothing" to "",
        )
        for ((what, raw) in spoiled) {
            val store = MemoryDayStore().apply { text = raw }
            val planner = Phone(this, store = store).planner
            assertTrue(planner.picks.isEmpty(), what)
            assertEquals(Screen.Say, planner.screen, what)
            assertNull(store.text, what)
        }
    }

    @Test
    fun withoutStorageEverythingWorks() = runTest {
        val t = Phone(this, store = MemoryDayStore(works = false)).withDay()
        assertEquals(3, t.order.size)
        // Nobody is told that it is kept.
        assertNull(t.planner.keptUntil)
        t.planner.clearDay()
        t.planner.undo()
        assertNotNull(t.planner.day)
    }

    @Test
    fun whatCouldNotBeKeptIsTriedAgain() = runTest {
        // As on a phone that had no room left.
        val t = Phone(this, store = MemoryDayStore(works = false)).withDay()
        assertNull(t.planner.keptUntil)
        t.store.works = true
        t.planner.tick()
        t.settle()
        assertEquals("Dec 24", t.planner.keptUntil)
        assertEquals(3, t.saved().picks.size)
    }

    @Test
    fun `is written the way the other two write it`() = runTest {
        val t = Phone(this).withDay()
        val json = OdysseyJson.parseToJsonElement(t.store.text!!).jsonObject
        assertEquals("""{"kind":"now"}""", json["when"].toString())
        assertEquals("""{"mode":"walk","minutes":30}""", json["reach"].toString())
        assertEquals("\"2026-12-23T17:40:00Z\"", json["changedAt"].toString())
        t.planner.setWhen(atTime("2026-12-24T10:00"))
        t.settle()
        assertEquals("""{"kind":"at","local":"2026-12-24T10:00"}""", OdysseyJson.parseToJsonElement(t.store.text!!).jsonObject["when"].toString())
    }

    // endregion

    // region The file

    @Test
    fun `the file is there after a save, whole, and gone after clearing`() = runTest {
        val day = Phone(this).withDay().saved()
        val store = FileDayStore(file)
        assertNull(store.load())
        assertTrue(store.save(day))
        assertEquals(day, FileDayStore(file).load())
        assertTrue(store.save(day.copy(picks = day.picks.take(1), day = null)))
        assertEquals(1, FileDayStore(file).load()?.picks?.size)
        // Nothing else is left lying about.
        assertEquals(listOf("odyssey.day"), folder.list()?.toList())
        store.clear()
        assertNull(store.load())
        assertEquals(emptyList(), folder.list()?.toList())
    }

    @Test
    fun `what does not fit is removed`() {
        file.writeText("{\"version\":99}")
        assertNull(FileDayStore(file).load())
        assertFalse(file.exists())
    }

    @Test
    fun `a day that cannot be written is said to be, and an older one does not come back`() = runTest {
        val day = Phone(this).withDay().saved()
        val nowhere = File(folder, "missing/odyssey.day")
        assertFalse(FileDayStore(nowhere).save(day))
        assertNull(FileDayStore(nowhere).load())

        // Something is in the way of the new file only.
        val store = FileDayStore(file)
        assertTrue(store.save(day))
        File(file.path + ".new").mkdir()
        File(file.path + ".new", "x").writeText("x")
        assertFalse(store.save(day))
        assertFalse(file.exists())
    }

    @Test
    fun `by the clock at the place, and by the phone's while that is not known`() = runTest {
        val day = Phone(this).withDay().saved()
        val tokyo = ZoneId.of("Asia/Tokyo")
        assertEquals("2026-12-24", day.keptUntil(tokyo))
        // 2:40 AM on the 24th in Tokyo when it was changed.
        assertEquals("2026-12-25", day.copy(zone = null, day = null).keptUntil(tokyo))
        assertFalse(day.isOver(Instant.parse("2026-12-24T16:00:00Z"), tokyo))
        assertTrue(day.copy(zone = null).isOver(Instant.parse("2026-12-25T15:00:00Z"), tokyo))
    }

    // endregion
}
