package com.eugenebednik.odyssey.core

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Two presses on the bottom button. Twin of PressGuardTests.swift.
class PressGuardTest {
    private var now = 0L
    private val presses = PressGuard { now }

    private fun hears(at: Long): Boolean {
        now = at
        return presses.hears()
    }

    private fun shows(kind: String, at: Long) {
        now = at
        presses.shows(kind)
    }

    @Test
    fun theSecondTapOfADoubleTapDoesNotLandOnWhatTheButtonHasBecome() {
        shows("plan", at = 0)
        assertTrue(hears(at = 0))
        shows("stop", at = 0)
        assertFalse(hears(at = 200))
        // A press that is not heard does not make it wait any longer.
        assertFalse(hears(at = 699))
        assertTrue(hears(at = 700))
    }

    @Test
    fun `a slow phone that draws the other button late counts from then`() {
        shows("plan", at = 0)
        assertTrue(hears(at = 0))
        shows("stop", at = 900)
        assertFalse(hears(at = 1000))
        assertTrue(hears(at = 1600))
    }

    /** "Back to my day" becomes "Update my day" by a tap on "Add", and then it is pressed at once. */
    @Test
    fun aChangeByATapElsewhereIsNoReasonToWait() {
        shows("update", at = 0)
        assertTrue(hears(at = 0))
        shows("back", at = 5_000)
        assertTrue(hears(at = 5_000))
        shows("update", at = 8_000)
        assertTrue(hears(at = 8_000))
    }

    @Test
    fun theSameButtonHearsEveryPress() {
        shows("directions", at = 0)
        assertTrue(hears(at = 0))
        shows("directions", at = 50)
        assertTrue(hears(at = 100))
    }
}
