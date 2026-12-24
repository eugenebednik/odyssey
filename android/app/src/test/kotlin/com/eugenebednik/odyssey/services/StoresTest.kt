package com.eugenebednik.odyssey.services

import android.content.SharedPreferences
import com.eugenebednik.odyssey.core.ApiClient
import com.eugenebednik.odyssey.core.KnownTrip
import com.eugenebednik.odyssey.core.LegalContent
import com.eugenebednik.odyssey.core.LegalModel
import com.eugenebednik.odyssey.core.Prefs
import com.eugenebednik.odyssey.core.Reach
import com.eugenebednik.odyssey.core.TemperatureUnit
import com.eugenebednik.odyssey.core.TimeFormat
import com.eugenebednik.odyssey.core.TravelMode
import com.eugenebednik.odyssey.core.UnitSystem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The twins of OdysseyKit's UserDefaults store tests: what the phone keeps must read back as it
 * was written, and anything corrupt or out of range must read as "nothing stored", never be
 * sent to the API.
 */
class StoresTest {
    @Test
    fun preferencesRoundTrip() {
        val prefs = MemoryPreferences()
        val store = SharedPreferencesStore(prefs)
        assertEquals(Prefs(), store.load())

        val chosen = Prefs(UnitSystem.Metric, TimeFormat.H24, TemperatureUnit.Fahrenheit, Reach(TravelMode.Drive, 20))
        store.save(chosen)
        assertEquals(chosen, store.load())

        // One that is taken back is gone, and the others stay.
        store.save(chosen.copy(timeFormat = null, reach = null))
        assertEquals(Prefs(UnitSystem.Metric, null, TemperatureUnit.Fahrenheit, null), store.load())
    }

    @Test
    fun whatDoesNotFitReadsAsNothingStored() {
        val prefs = MemoryPreferences()
        val store = SharedPreferencesStore(prefs)
        prefs.edit().putString("odyssey.time.format", "13h").putString("odyssey.temperature.unit", "kelvin").putString("odyssey.units", "furlongs")
            .putString("odyssey.reach.mode", "walk").putInt("odyssey.reach.minutes", 7000).apply()
        assertEquals(Prefs(), store.load())

        // Of another type altogether, as another version might have written it.
        prefs.edit().putInt("odyssey.units", 4).putString("odyssey.reach.minutes", "thirty").apply()
        assertEquals(Prefs(), store.load())
    }

    @Test
    fun theDistanceOfAnOlderAppIsTakenOver() {
        val prefs = MemoryPreferences()
        prefs.edit().putLong("odyssey.radius.value", java.lang.Double.doubleToRawLongBits(1.2)).putString("odyssey.radius.unit", "mi")
            .putString("odyssey.travel.mode", "walk").putString("odyssey.time.format", "12h").apply()
        val store = SharedPreferencesStore(prefs)
        val before = store.load()
        assertEquals(UnitSystem.Imperial, before.units)
        assertEquals(TravelMode.Walk, before.reach?.mode)
        assertEquals(Reach.nearest(1.2 * 1609.344, TravelMode.Walk), before.reach)

        // Written the new way from then on, and the old keys are gone.
        store.save(before)
        assertEquals(before, store.load())
        assertEquals(emptyList(), prefs.all.keys.filter { "radius" in it || "travel" in it })

        // Of no use: then the default applies.
        val broken = MemoryPreferences()
        broken.edit().putLong("odyssey.radius.value", java.lang.Double.doubleToRawLongBits(Double.NaN)).putString("odyssey.radius.unit", "mi").apply()
        assertNull(SharedPreferencesStore(broken).load().reach)
    }

    @Test
    fun legalStoreRoundTrip() {
        val prefs = MemoryPreferences()
        val store = SharedPreferencesLegalStore(prefs)
        val content = LegalContent.bundled

        assertNull(store.load())
        store.save(content, "W/\"abc\"")
        assertEquals(content, store.load()?.content)
        assertEquals("W/\"abc\"", store.load()?.etag)

        // A later response without an ETag must not leave the old one behind.
        store.save(content, null)
        assertNull(store.load()?.etag)

        store.touch("W/\"xyz\"")
        assertEquals("W/\"xyz\"", store.load()?.etag)

        // Corrupt payload: fall through to the bundled copy rather than crash.
        prefs.edit().putString("odyssey.legal.payload", "not json").apply()
        assertNull(store.load())
        assertEquals(LegalContent.bundled, LegalModel(ApiClient(), store).content)
    }

    @Test
    fun touchOnAnEmptyLegalStoreStoresNothing() {
        val prefs = MemoryPreferences()
        val store = SharedPreferencesLegalStore(prefs)

        store.touch("W/\"abc\"")
        assertNull(store.load())
        assertNull(prefs.getString("odyssey.legal.etag", null))
    }

    @Test
    fun tripPassesAndTheLeftTrip() {
        val prefs = MemoryPreferences()
        val trips = SharedPreferencesTrips(prefs)

        assertNull(trips.pass("ABC123"))
        trips.setPass("pass-1", "ABC123")
        assertEquals("pass-1", trips.pass("ABC123"))
        assertNull(trips.pass("XYZ789"))
        trips.setPass(null, "ABC123")
        assertNull(trips.pass("ABC123"))

        assertNull(trips.left())
        trips.remember(KnownTrip("ABC123", "Lisbon weekend"))
        assertEquals(KnownTrip("ABC123", "Lisbon weekend"), trips.left())
        prefs.edit().putString("odyssey.left-trip", "{broken").apply()
        assertNull(trips.left())
        trips.remember(null)
        assertNull(prefs.getString("odyssey.left-trip", null))
    }

    @Test
    fun theTripsThisPhoneIsIn() {
        val prefs = MemoryPreferences()
        val trips = SharedPreferencesTrips(prefs)
        assertEquals(emptyList<KnownTrip>(), trips.opened())
        // Each with the moment it is over, the one opened last first.
        val both = listOf(KnownTrip("ABC123", "Lisbon weekend", "2026-12-29T05:00:00Z"), KnownTrip("XYZ789", "Porto"))
        trips.rememberOpened(both)
        assertEquals(both, trips.opened())
        assertEquals(both, SharedPreferencesTrips(prefs).opened())

        trips.rememberOpened(emptyList())
        assertNull(prefs.getString("odyssey.opened-trip", null))
        prefs.edit().putString("odyssey.opened-trip", "{broken").apply()
        assertEquals(emptyList<KnownTrip>(), trips.opened())
        // As the version before this one left it.
        prefs.edit().putString("odyssey.opened-trip", """{"code":"ABC123","name":"Lisbon weekend","endsAt":"2026-12-29T05:00:00Z"}""").apply()
        assertEquals(both.take(1), trips.opened())
    }

    @Test
    fun signingOutTakesEveryTripPass() {
        val trips = SharedPreferencesTrips(MemoryPreferences())
        trips.setPass("pass-1", "ABC123")
        trips.setPass("pass-2", "XYZ789")
        trips.rememberOpened(listOf(KnownTrip("ABC123", "Lisbon weekend")))
        trips.clear()
        assertEquals(emptyList<KnownTrip>(), trips.opened())
        assertNull(trips.pass("ABC123"))
        assertNull(trips.pass("XYZ789"))
    }
}

/** SharedPreferences is an interface: an in-memory one keeps these tests on the plain JVM. */
private class MemoryPreferences : SharedPreferences {
    private val values = mutableMapOf<String, Any?>()

    override fun getAll(): Map<String, *> = values.toMap()
    override fun getString(key: String, defValue: String?): String? = values[key] as String? ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? = values[key] as Set<String>? ?: defValues
    override fun getInt(key: String, defValue: Int): Int = values[key] as Int? ?: defValue
    override fun getLong(key: String, defValue: Long): Long = values[key] as Long? ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = values[key] as Float? ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as Boolean? ?: defValue
    override fun contains(key: String): Boolean = key in values
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val changes = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clear = false

        override fun putString(key: String, value: String?) = apply { changes[key] = value }
        override fun putStringSet(key: String, values: Set<String>?) = apply { changes[key] = values }
        override fun putInt(key: String, value: Int) = apply { changes[key] = value }
        override fun putLong(key: String, value: Long) = apply { changes[key] = value }
        override fun putFloat(key: String, value: Float) = apply { changes[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { changes[key] = value }
        override fun remove(key: String) = apply { removals += key }
        override fun clear() = apply { clear = true }
        override fun commit(): Boolean {
            if (clear) values.clear()
            removals.forEach(values::remove)
            changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
            return true
        }
        override fun apply() {
            commit()
        }
    }
}
