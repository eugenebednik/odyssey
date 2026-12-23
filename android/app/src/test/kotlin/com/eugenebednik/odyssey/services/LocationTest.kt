package com.eugenebednik.odyssey.services

import com.eugenebednik.odyssey.core.Coordinate
import com.eugenebednik.odyssey.core.LocationError
import com.eugenebednik.odyssey.core.PermissionState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking

/** One watch of the phone's location for whoever listens, and the phone's own question about it. */
class LocationTest {
    private class Device {
        var started = 0
        var stopped = 0
        lateinit var fix: (Coordinate, Int?) -> Unit
        lateinit var fail: (Throwable) -> Unit
        val later = mutableListOf<() -> Unit>()
        val watch = SharedLocationWatch(soon = { later += it }) { onFix, onError ->
            started += 1
            fix = onFix
            fail = onError
            DeviceWatch { stopped += 1 }
        }

        fun soon() = later.toList().also { later.clear() }.forEach { it() }
    }

    private val soho = Coordinate(40.7233, -74.0)

    @Test
    fun twoListenersShareOneWatch() {
        val device = Device()
        val first = mutableListOf<Coordinate>()
        val second = mutableListOf<Coordinate>()
        val a = device.watch.watch({ at, _ -> first += at }, {})
        device.fix(soho, 12)
        // Somebody who stands still is heard of all the same.
        val b = device.watch.watch({ at, _ -> second += at }, {})
        device.soon()
        assertEquals(listOf(soho), second)
        assertEquals(listOf(soho), first)
        assertEquals(1, device.started)

        a.stop()
        assertEquals(0, device.stopped)
        b.stop()
        assertEquals(1, device.stopped)
    }

    @Test
    fun aListenerThatStoppedHearsNothing() {
        val device = Device()
        val heard = mutableListOf<Coordinate>()
        val a = device.watch.watch({ _, _ -> }, {})
        device.fix(soho, 12)
        device.watch.watch({ at, _ -> heard += at }, {}).stop()
        device.soon()
        assertEquals(emptyList(), heard)
        a.stop()
    }

    @Test
    fun aTunnelIsNotTheEndButARefusalIs() {
        val device = Device()
        val errors = mutableListOf<Throwable>()
        val listener = device.watch.watch({ _, _ -> }, { errors += it })
        device.fail(LocationError.Unavailable)
        assertEquals(0, device.stopped)
        device.fail(LocationError.Denied)
        assertEquals(1, device.stopped)
        assertEquals(listOf<Throwable>(LocationError.Unavailable, LocationError.Denied), errors)
        listener.stop()
        // The next one starts over.
        val again = device.watch.watch({ _, _ -> }, {})
        assertEquals(2, device.started)
        again.stop()
    }

    @Test
    fun offForTheWholePhoneIsANoAsWell() {
        val permission = LocationPermission()
        assertEquals(PermissionState.Prompt, permission.state(granted = false, on = true))
        assertEquals(PermissionState.Granted, permission.state(granted = true, on = true))
        assertEquals(PermissionState.Denied, permission.state(granted = true, on = false))
    }

    @Test
    fun theQuestionIsAskedOnceAndItsAnswerIsKnownFirst() = runBlocking {
        val permission = LocationPermission()
        val order = mutableListOf<String>()
        val one = async(start = CoroutineStart.UNDISPATCHED) { permission.request().also { order += "one" } }
        val two = async(start = CoroutineStart.UNDISPATCHED) { permission.request() }
        val asked = assertNotNull(permission.pending)
        permission.answer(granted = false) { order += "told" }
        assertFalse(one.await())
        assertFalse(two.await())
        assertTrue(asked.isCompleted)
        assertNull(permission.pending)
        assertEquals(listOf("told", "one"), order)
        assertEquals(PermissionState.Denied, permission.state(granted = false, on = true))
    }
}
