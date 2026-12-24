package com.eugenebednik.odyssey.core

/**
 * The bottom button becomes another one under the finger: the second tap of a double tap on "Plan my
 * day" is not meant for the "Stop" that has taken its place. Only a press on the button itself starts
 * this. Whoever taps "Add" and then the button means both.
 */
class PressGuard(
    /** Milliseconds, from wherever: only the difference counts. */
    private val now: () -> Long,
) {
    private var kind: Any? = null
    private var pressedAt: Long? = null
    private var changedAt: Long? = null

    private fun Long?.isWithin(ms: Long) = this != null && now() - this < ms

    /** What the button on screen does. To be told whenever it is drawn. */
    fun shows(next: Any) {
        if (next == kind) return
        kind = next
        if (pressedAt.isWithin(CAUSED_MS)) changedAt = now()
        pressedAt = null
    }

    /** A press on it. False = it was meant for what was there a moment ago. */
    fun hears(): Boolean {
        if (changedAt.isWithin(PAUSE_MS)) return false
        pressedAt = now()
        return true
    }

    companion object {
        const val PAUSE_MS = 700L

        /** Another button that comes later than this after a press does not come from it. A slow phone takes a moment to draw one. */
        const val CAUSED_MS = 2_000L
    }
}
