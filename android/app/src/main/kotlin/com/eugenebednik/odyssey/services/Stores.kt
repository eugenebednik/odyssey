package com.eugenebednik.odyssey.services

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.eugenebednik.odyssey.core.DistanceUnit
import com.eugenebednik.odyssey.core.KnownTrip
import com.eugenebednik.odyssey.core.LeftTripStoring
import com.eugenebednik.odyssey.core.LegalContent
import com.eugenebednik.odyssey.core.LegalStoring
import com.eugenebednik.odyssey.core.OdysseyJson
import com.eugenebednik.odyssey.core.Prefs
import com.eugenebednik.odyssey.core.PreferencesStoring
import com.eugenebednik.odyssey.core.Radius
import com.eugenebednik.odyssey.core.Reach
import com.eugenebednik.odyssey.core.StoredLegal
import com.eugenebednik.odyssey.core.TemperatureUnit
import com.eugenebednik.odyssey.core.TimeFormat
import com.eugenebednik.odyssey.core.TravelMode
import com.eugenebednik.odyssey.core.TripPassStoring
import com.eugenebednik.odyssey.core.UnitSystem
import kotlinx.serialization.builtins.ListSerializer

// What the app keeps on the phone, each in its own SharedPreferences file named after the entry
// in the privacy policy's storage table (odyssey.prefs, odyssey.legal…). Private to the app and
// excluded from backups (res/xml/data_extraction_rules.xml). Never a location, a prompt or a
// result.

/** Choices only: how far, units, clock and temperature. */
class SharedPreferencesStore(private val prefs: SharedPreferences) : PreferencesStoring {
    constructor(context: Context) : this(context.getSharedPreferences("odyssey.prefs", Context.MODE_PRIVATE))

    // Anything missing or unreadable is null, so the default of the phone's region applies.
    override fun load() = Prefs(
        units = UnitSystem.fromWire(text(UNITS)) ?: oldRadius()?.let { UnitSystem.of(it.unit) },
        timeFormat = TimeFormat.fromWire(text(TIME_FORMAT)),
        temperatureUnit = TemperatureUnit.fromWire(text(TEMPERATURE)),
        reach = reach() ?: oldRadius()?.let { Reach.nearest(it.meters, TravelMode.fromWire(text(OLD_MODE)) ?: TravelMode.Walk) },
    )

    override fun save(prefs: Prefs) = this.prefs.edit {
        put(UNITS, prefs.units?.wire)
        put(TIME_FORMAT, prefs.timeFormat?.wire)
        put(TEMPERATURE, prefs.temperatureUnit?.wire)
        put(REACH_MODE, prefs.reach?.mode?.wire)
        prefs.reach?.let { putInt(REACH_MINUTES, it.minutes) } ?: remove(REACH_MINUTES)
        // Taken over into the lines above.
        for (old in listOf(OLD_RADIUS, OLD_RADIUS_UNIT, OLD_MODE)) remove(old)
    }

    /** A value of another type than expected would throw: then it reads as nothing stored. */
    private fun text(key: String): String? = runCatching { prefs.getString(key, null) }.getOrNull()

    private fun reach(): Reach? {
        val mode = TravelMode.fromWire(text(REACH_MODE)) ?: return null
        val minutes = runCatching { prefs.getInt(REACH_MINUTES, 0) }.getOrNull() ?: return null
        return Reach(mode, minutes).takeIf { it.isKnown }
    }

    /** What an app from before the eight choices kept: a free distance, with walk or drive beside it. */
    private fun oldRadius(): Radius? {
        if (!prefs.contains(OLD_RADIUS)) return null
        val unit = DistanceUnit.fromWire(text(OLD_RADIUS_UNIT)) ?: return null
        val value = runCatching { java.lang.Double.longBitsToDouble(prefs.getLong(OLD_RADIUS, 0)) }.getOrNull() ?: return null
        return Radius(value, unit).takeIf { it.meters.isFinite() && it.meters > 0 }
    }

    private fun SharedPreferences.Editor.put(key: String, value: String?) {
        if (value != null) putString(key, value) else remove(key)
    }

    private companion object {
        const val UNITS = "odyssey.units"
        const val TIME_FORMAT = "odyssey.time.format"
        const val TEMPERATURE = "odyssey.temperature.unit"
        const val REACH_MODE = "odyssey.reach.mode"
        const val REACH_MINUTES = "odyssey.reach.minutes"
        const val OLD_RADIUS = "odyssey.radius.value"
        const val OLD_RADIUS_UNIT = "odyssey.radius.unit"
        const val OLD_MODE = "odyssey.travel.mode"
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
 * Trip passes, one per trip joined, with the names of the trips this phone is in, and the last trip it
 * left. A pass proves you are the
 * member who already joined, so a relaunch does not put a second you on the map.
 */
class SharedPreferencesTrips(private val prefs: SharedPreferences) : TripPassStoring, LeftTripStoring {
    constructor(context: Context) : this(context.getSharedPreferences("odyssey.trips", Context.MODE_PRIVATE))

    override fun pass(code: String): String? = prefs.getString(PASS_PREFIX + code, null)

    override fun setPass(pass: String?, code: String) = prefs.edit {
        if (pass != null) putString(PASS_PREFIX + code, pass) else remove(PASS_PREFIX + code)
    }

    override fun all(): Map<String, String> = buildMap {
        for ((key, value) in prefs.all) if (key.startsWith(PASS_PREFIX) && value is String) put(key.removePrefix(PASS_PREFIX), value)
    }

    // An earlier version kept a single one, not in a list.
    override fun opened(): List<KnownTrip> = known(OPENED)?.let(::listOf) ?: prefs.getString(OPENED, null)?.let {
        runCatching { OdysseyJson.decodeFromString(TRIPS, it) }.getOrNull()
    }.orEmpty()

    override fun rememberOpened(trips: List<KnownTrip>) = prefs.edit {
        if (trips.isNotEmpty()) putString(OPENED, OdysseyJson.encodeToString(TRIPS, trips)) else remove(OPENED)
    }

    override fun clear() = prefs.edit {
        for (key in prefs.all.keys) if (key.startsWith(PASS_PREFIX)) remove(key)
        remove(OPENED)
    }

    override fun left(): KnownTrip? = known(LEFT)
    override fun remember(trip: KnownTrip?) = keep(LEFT, trip)

    private fun known(key: String): KnownTrip? = prefs.getString(key, null)?.let {
        runCatching { OdysseyJson.decodeFromString(KnownTrip.serializer(), it) }.getOrNull()
    }

    private fun keep(key: String, trip: KnownTrip?) = prefs.edit {
        if (trip != null) putString(key, OdysseyJson.encodeToString(KnownTrip.serializer(), trip)) else remove(key)
    }

    private companion object {
        const val PASS_PREFIX = "odyssey.trip."
        const val OPENED = "odyssey.opened-trip"
        const val LEFT = "odyssey.left-trip"
        val TRIPS = ListSerializer(KnownTrip.serializer())
    }
}
