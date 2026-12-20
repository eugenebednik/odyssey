package com.eugenebednik.odyssey.core

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Twin of HoursLogicTests.swift: hours status, copy and bar geometry.
class HoursLogicTest {
    private fun at(hour: Int, minute: Int = 0) = hour * 60 + minute
    private fun hours(vararg windows: Pair<String, String>, status: HoursStatus = HoursStatus.Open, alwaysOpen: Boolean = false) =
        Fixtures.hours(windows.toList(), status, alwaysOpen)

    // region Parsing

    @Test
    fun `parses clock text`() {
        val cases = listOf("00:00" to 0, "08:00" to 480, "14:20" to 860, "23:59" to 1439, "24:00" to 1440)
        for ((text, expected) in cases) assertEquals(expected, HoursLogic.minutes(text), text)
    }

    @Test
    fun `rejects malformed clock text`() {
        for (text in listOf("", "8:00", "08:0", "25:00", "24:01", "12:60", "ab:cd", "12-30", "12:30:00")) {
            assertNull(HoursLogic.minutes(text), "'$text'")
        }
    }

    @Test
    fun `renders clock text`() {
        val cases = listOf(0 to "00:00", 605 to "10:05", 1440 to "24:00", 1560 to "02:00", 1439 to "23:59")
        for ((minutes, expected) in cases) assertEquals(expected, HoursLogic.clockText(minutes), "$minutes")
    }

    // endregion

    // region Status: strings must match the prototype exactly

    @Test
    fun `open well before closing`() {
        val derived = HoursLogic.derive(hours("10:00" to "18:00"), at(14, 20))
        assertEquals(DerivedHours(HoursStatus.Open, "Open until 18:00", "10:00–18:00"), derived)
        assertFalse(derived.isClosed)
    }

    @Test
    fun `closing soon at exactly ninety minutes`() {
        val hours = hours("10:00" to "18:00")
        assertEquals(HoursStatus.ClosingSoon, HoursLogic.derive(hours, at(16, 30)).status)
        assertEquals("Closing soon · 18:00", HoursLogic.derive(hours, at(16, 30)).statusText)
        assertEquals(HoursStatus.Open, HoursLogic.derive(hours, at(16, 29)).status)
        assertEquals(HoursStatus.ClosingSoon, HoursLogic.derive(hours, at(17, 59)).status)
    }

    @Test
    fun `opens later today`() {
        val derived = HoursLogic.derive(hours("17:00" to "24:00"), at(14, 20))
        assertEquals(HoursStatus.Closed, derived.status)
        assertEquals("Opens 17:00", derived.statusText)
        assertEquals("17:00–24:00", derived.hoursText)
        assertTrue(derived.isClosed)
    }

    @Test
    fun `closed for today after last window`() {
        val hours = hours("10:00" to "17:00")
        assertEquals("Closed for today", HoursLogic.derive(hours, at(17, 0)).statusText)
        assertEquals(HoursStatus.Closed, HoursLogic.derive(hours, at(17, 0)).status)
        assertEquals(HoursStatus.Closed, HoursLogic.derive(hours, at(22, 0)).status)
    }

    @Test
    fun `opens exactly at opening minute`() {
        val hours = hours("10:00" to "18:00")
        assertEquals("Opens 10:00", HoursLogic.derive(hours, at(9, 59)).statusText)
        assertEquals("Open until 18:00", HoursLogic.derive(hours, at(10, 0)).statusText)
    }

    @Test
    fun `always open`() {
        val derived = HoursLogic.derive(hours(alwaysOpen = true), at(3, 0))
        assertEquals(DerivedHours(HoursStatus.Open, "Always open", "Open 24h"), derived)
    }

    @Test
    fun `closes at midnight renders as 2400`() {
        assertEquals("Open until 24:00", HoursLogic.derive(hours("12:00" to "24:00"), at(20, 0)).statusText)
        val zero = HoursLogic.derive(hours("12:00" to "00:00"), at(23, 0))
        assertEquals(HoursStatus.ClosingSoon, zero.status)
        assertEquals("Closing soon · 24:00", zero.statusText)
    }

    @Test
    fun `after midnight close`() {
        val hours = hours("18:00" to "02:00")
        assertEquals("Open until 02:00", HoursLogic.derive(hours, at(23, 0)).statusText)
        assertEquals("Opens 18:00", HoursLogic.derive(hours, at(14, 0)).statusText)
        // Small hours: still inside last night's window.
        assertEquals(HoursStatus.Open, HoursLogic.derive(hours, at(0, 15)).status)
        assertEquals("Closing soon · 02:00", HoursLogic.derive(hours, at(1, 0)).statusText)
        assertEquals("Opens 18:00", HoursLogic.derive(hours, at(2, 0)).statusText)
    }

    @Test
    fun `split service picks the right window`() {
        val hours = hours("19:00" to "23:00", "12:00" to "15:00")
        assertEquals("Opens 12:00", HoursLogic.derive(hours, at(11, 0)).statusText)
        assertEquals("Open until 15:00", HoursLogic.derive(hours, at(13, 0)).statusText)
        assertEquals("Opens 19:00", HoursLogic.derive(hours, at(16, 0)).statusText)
        assertEquals("Closing soon · 23:00", HoursLogic.derive(hours, at(22, 0)).statusText)
        assertEquals("Closed for today", HoursLogic.derive(hours, at(23, 30)).statusText)
        assertEquals("12:00–15:00, 19:00–23:00", HoursLogic.derive(hours, at(13, 0)).hoursText)
    }

    @Test
    fun `no windows means closed all day or unknown`() {
        val closed = HoursLogic.derive(hours(status = HoursStatus.Closed), at(12))
        assertEquals(DerivedHours(HoursStatus.Closed, "Closed for today", ""), closed)

        val unknown = HoursLogic.derive(hours(status = HoursStatus.Unknown), at(12))
        assertEquals(DerivedHours(HoursStatus.Unknown, "Hours unknown", ""), unknown)
        assertFalse(unknown.isClosed)
    }

    @Test
    fun `malformed windows are ignored`() {
        assertEquals("Open until 18:00", HoursLogic.derive(hours("nope" to "18:00", "10:00" to "18:00"), at(12)).statusText)
        assertEquals(HoursStatus.Unknown, HoursLogic.derive(hours("nope" to "x", status = HoursStatus.Unknown), at(12)).status)
    }

    @Test
    fun `derives from wall clock`() {
        assertEquals("Open until 18:00", HoursLogic.derive(hours("10:00" to "18:00"), Fixtures.afternoon).statusText)
    }

    @Test
    fun `server status is ignored when windows are known`() {
        // The user moved the time setter: the stale server status must not win.
        assertEquals(HoursStatus.Closed, HoursLogic.derive(hours("10:00" to "18:00", status = HoursStatus.Open), at(20)).status)
    }

    // endregion

    // region Bar geometry (08:00–24:00 scale)

    @Test
    fun `bar segment matches the prototype`() {
        // Prototype: barL = (open-8)/16*100, barW = (close-open)/16*100
        assertEquals(listOf(HoursBarSegment(12.5, 50.0)), HoursLogic.barSegments(hours("10:00" to "18:00")))
    }

    @Test
    fun `bar clips before eight and after midnight`() {
        assertEquals(listOf(HoursBarSegment(0.0, 25.0)), HoursLogic.barSegments(hours("06:00" to "12:00")))
        assertEquals(listOf(HoursBarSegment(75.0, 25.0)), HoursLogic.barSegments(hours("20:00" to "02:00")))
        assertTrue(HoursLogic.barSegments(hours("05:00" to "07:30")).isEmpty())
    }

    @Test
    fun `bar for always open split and empty`() {
        assertEquals(listOf(HoursBarSegment(0.0, 100.0)), HoursLogic.barSegments(hours(alwaysOpen = true)))
        assertTrue(HoursLogic.barSegments(hours()).isEmpty())
        assertEquals(
            listOf(HoursBarSegment(25.0, 25.0), HoursBarSegment(75.0, 25.0)),
            HoursLogic.barSegments(hours("12:00" to "16:00", "20:00" to "24:00")),
        )
    }

    @Test
    fun `now marker position and clamping`() {
        assertEquals(50.0, HoursLogic.nowMarker(at(16)))
        assertEquals(0.0, HoursLogic.nowMarker(at(8)))
        assertEquals(0.0, HoursLogic.nowMarker(at(3)))
        assertEquals(100.0, HoursLogic.nowMarker(1440))
        assertTrue(abs(HoursLogic.nowMarker(at(14, 20)) - 39.5833) < 0.001)
    }

    // endregion
}
