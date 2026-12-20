package com.eugenebednik.odyssey.services

import android.content.SharedPreferences
import com.eugenebednik.odyssey.core.ApiClient
import com.eugenebednik.odyssey.core.DistanceUnit
import com.eugenebednik.odyssey.core.LeftTrip
import com.eugenebednik.odyssey.core.LegalContent
import com.eugenebednik.odyssey.core.LegalModel
import com.eugenebednik.odyssey.core.Radius
import com.eugenebednik.odyssey.core.TemperatureUnit
import com.eugenebednik.odyssey.core.TimeFormat
import com.eugenebednik.odyssey.core.TravelMode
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
        val preferences = SharedPreferencesStore(prefs)

        assertNull(preferences.loadRadius())
        preferences.saveRadius(Radius(4.5, DistanceUnit.Mi))
        assertEquals(Radius(4.5, DistanceUnit.Mi), preferences.loadRadius())

        // Corrupt or out-of-range values are ignored rather than sent to the API.
        prefs.edit().putLong("odyssey.radius.value", java.lang.Double.doubleToRawLongBits(9999.0)).apply()
        assertNull(preferences.loadRadius())
        prefs.edit().putString("odyssey.radius.unit", "furlongs").apply()
        assertNull(preferences.loadRadius())
    }

    @Test
    fun travelModeRoundTrip() {
        val prefs = MemoryPreferences()
        val preferences = SharedPreferencesStore(prefs)

        assertNull(preferences.loadTravelMode())
        preferences.saveTravelMode(TravelMode.Drive)
        assertEquals(TravelMode.Drive, preferences.loadTravelMode())
        prefs.edit().putString("odyssey.travel.mode", "teleport").apply()
        assertNull(preferences.loadTravelMode())
    }

    @Test
    fun clockAndTemperatureRoundTripAndMigration() {
        val prefs = MemoryPreferences()
        val preferences = SharedPreferencesStore(prefs)

        // A store written by an older build: radius and mode only.
        preferences.saveRadius(Radius(3.0, DistanceUnit.Mi))
        preferences.saveTravelMode(TravelMode.Drive)
        assertNull(preferences.loadTimeFormat())
        assertNull(preferences.loadTemperatureUnit())

        preferences.saveTimeFormat(TimeFormat.H12)
        preferences.saveTemperatureUnit(TemperatureUnit.Fahrenheit)
        assertEquals(TimeFormat.H12, preferences.loadTimeFormat())
        assertEquals(TemperatureUnit.Fahrenheit, preferences.loadTemperatureUnit())
        assertEquals(Radius(3.0, DistanceUnit.Mi), preferences.loadRadius()) // untouched

        prefs.edit().putString("odyssey.time.format", "13h").putString("odyssey.temperature.unit", "kelvin").apply()
        assertNull(preferences.loadTimeFormat())
        assertNull(preferences.loadTemperatureUnit())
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
        trips.remember(LeftTrip("ABC123", "Lisbon weekend"))
        assertEquals(LeftTrip("ABC123", "Lisbon weekend"), trips.left())
        prefs.edit().putString("odyssey.left-trip", "{broken").apply()
        assertNull(trips.left())
        trips.remember(null)
        assertNull(prefs.getString("odyssey.left-trip", null))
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
