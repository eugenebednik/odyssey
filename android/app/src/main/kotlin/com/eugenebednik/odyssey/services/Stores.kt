package com.eugenebednik.odyssey.services

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.eugenebednik.odyssey.core.DistanceUnit
import com.eugenebednik.odyssey.core.LeftTrip
import com.eugenebednik.odyssey.core.LeftTripStoring
import com.eugenebednik.odyssey.core.LegalContent
import com.eugenebednik.odyssey.core.LegalStoring
import com.eugenebednik.odyssey.core.OdysseyJson
import com.eugenebednik.odyssey.core.PreferencesStoring
import com.eugenebednik.odyssey.core.Radius
import com.eugenebednik.odyssey.core.StoredLegal
import com.eugenebednik.odyssey.core.TemperatureUnit
import com.eugenebednik.odyssey.core.TimeFormat
import com.eugenebednik.odyssey.core.TravelMode
import com.eugenebednik.odyssey.core.TripPassStoring

// What the app keeps on the phone, each in its own SharedPreferences file named after the entry
// in the privacy policy's storage table (odyssey.prefs, odyssey.legal…). Private to the app and
// excluded from backups (res/xml/data_extraction_rules.xml). Never a location, a prompt or a
// result.

/** Display choices only: radius, units, clock and travel mode. */
class SharedPreferencesStore(private val prefs: SharedPreferences) : PreferencesStoring {
    constructor(context: Context) : this(context.getSharedPreferences("odyssey.prefs", Context.MODE_PRIVATE))

    override fun loadRadius(): Radius? {
        if (!prefs.contains(VALUE)) return null
        val unit = DistanceUnit.fromWire(prefs.getString(UNIT, null)) ?: return null
        val radius = Radius(java.lang.Double.longBitsToDouble(prefs.getLong(VALUE, 0)), unit)
        return radius.takeIf { it.isValid }
    }

    override fun saveRadius(radius: Radius) = prefs.edit {
        putLong(VALUE, java.lang.Double.doubleToRawLongBits(radius.value))
        putString(UNIT, radius.unit.wire)
    }

    override fun loadTravelMode(): TravelMode? = TravelMode.fromWire(prefs.getString(MODE, null))
    override fun saveTravelMode(mode: TravelMode) = prefs.edit { putString(MODE, mode.wire) }

    // Stores written before these keys existed simply return null → locale defaults apply.
    override fun loadTimeFormat(): TimeFormat? = TimeFormat.fromWire(prefs.getString(TIME_FORMAT, null))
    override fun saveTimeFormat(format: TimeFormat) = prefs.edit { putString(TIME_FORMAT, format.wire) }

    override fun loadTemperatureUnit(): TemperatureUnit? = TemperatureUnit.fromWire(prefs.getString(TEMPERATURE, null))
    override fun saveTemperatureUnit(unit: TemperatureUnit) = prefs.edit { putString(TEMPERATURE, unit.wire) }

    private companion object {
        const val VALUE = "odyssey.radius.value"
        const val UNIT = "odyssey.radius.unit"
        const val MODE = "odyssey.travel.mode"
        const val TIME_FORMAT = "odyssey.time.format"
        const val TEMPERATURE = "odyssey.temperature.unit"
    }
}

/** The About / Legal text as last fetched. Not user data: the same public text for everyone. */
class SharedPreferencesLegalStore(private val prefs: SharedPreferences) : LegalStoring {
    constructor(context: Context) : this(context.getSharedPreferences("odyssey.legal", Context.MODE_PRIVATE))

    override fun load(): StoredLegal? {
        val payload = prefs.getString(PAYLOAD, null) ?: return null
        val content = runCatching { OdysseyJson.decodeFromString(LegalContent.Serializer, payload) }.getOrNull() ?: return null
        return StoredLegal(content, prefs.getString(ETAG, null))
    }

    override fun save(content: LegalContent, etag: String?) = prefs.edit {
        putString(PAYLOAD, OdysseyJson.encodeToString(LegalContent.Serializer, content))
        if (etag != null) putString(ETAG, etag) else remove(ETAG)
    }

    override fun touch(etag: String?) {
        if (!prefs.contains(PAYLOAD) || etag == null) return
        prefs.edit { putString(ETAG, etag) }
    }

    private companion object {
        const val PAYLOAD = "odyssey.legal.payload"
        const val ETAG = "odyssey.legal.etag"
    }
}

/**
 * Trip passes, one per trip joined, and the last trip this phone left. A pass proves you are the
 * member who already joined, so a relaunch does not put a second you on the map.
 */
class SharedPreferencesTrips(private val prefs: SharedPreferences) : TripPassStoring, LeftTripStoring {
    constructor(context: Context) : this(context.getSharedPreferences("odyssey.trips", Context.MODE_PRIVATE))

    override fun pass(code: String): String? = prefs.getString(PASS_PREFIX + code, null)

    override fun setPass(pass: String?, code: String) = prefs.edit {
        if (pass != null) putString(PASS_PREFIX + code, pass) else remove(PASS_PREFIX + code)
    }

    override fun left(): LeftTrip? = prefs.getString(LEFT, null)?.let {
        runCatching { OdysseyJson.decodeFromString(LeftTrip.serializer(), it) }.getOrNull()
    }

    override fun remember(trip: LeftTrip?) = prefs.edit {
        if (trip != null) putString(LEFT, OdysseyJson.encodeToString(LeftTrip.serializer(), trip)) else remove(LEFT)
    }

    private companion object {
        const val PASS_PREFIX = "odyssey.trip."
        const val LEFT = "odyssey.left-trip"
    }
}
