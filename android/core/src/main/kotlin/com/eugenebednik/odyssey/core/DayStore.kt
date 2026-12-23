package com.eugenebednik.odyssey.core

import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import kotlin.math.abs
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

// The day somebody is putting together, kept on their own phone so that closing the app does not
// lose it. It is never sent anywhere by being kept. What is NOT in it is as much the point: no
// words of a search, no result lists, no messages, and nobody's position in a group trip.

@Serializable
data class StoredDay(
    val version: Int = VERSION,
    /** When it was last changed. */
    @Serializable(with = InstantSerializer::class) val changedAt: Instant,
    val picks: List<Venue>,
    val day: Day? = null,
    val place: LocationResult,
    val placeSource: PlaceSource,
    val zone: String? = null,
    val `when`: When,
    val reach: Reach,
    val dayMode: TravelMode? = null,
) {
    /** The last date it is kept for: the day after the one it is about, by the clock at the place. */
    fun keptUntil(phoneZone: ZoneId = ZoneId.systemDefault()): String {
        val changedOn = WallClock.of(changedAt, zoneOrNull(zone) ?: phoneZone).dateKey
        val chosen = (`when` as? When.At)?.local?.dateKey ?: changedOn
        val about = maxOf(chosen, day?.response?.date ?: chosen)
        return minOf(CalendarDay.adding(1, about), CalendarDay.adding(DAYS, changedOn))
    }

    fun isOver(now: Instant, phoneZone: ZoneId = ZoneId.systemDefault()): Boolean =
        WallClock.of(now, zoneOrNull(zone) ?: phoneZone).dateKey > keptUntil(phoneZone)

    fun encoded(): String = OdysseyJson.encodeToString(serializer(), this)

    companion object {
        const val VERSION = 1

        /** Never kept longer than this after the last change, whatever day it is for. */
        const val DAYS = 30

        /** What comes out of storage is untrusted: another version wrote it. What does not fit is none. */
        fun parse(raw: String): StoredDay? = try {
            OdysseyJson.decodeFromString(serializer(), raw).takeIf(Sound::day)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** What the types alone do not say about a day out of storage. */
private object Sound {
    /** It becomes a link's address: "javascript:" is not one. */
    private val webAddress = Regex("""https?://[^\s"'<>]+""")
    private val date = Regex("""\d{4}-\d{2}-\d{2}""")

    // Without a picked place there is no day: a place and settings alone are not kept.
    fun day(stored: StoredDay): Boolean = stored.version == StoredDay.VERSION && stored.picks.size in 1..PlannerModel.MAX_STOPS &&
        stored.picks.all(::venue) && spot(stored.place.coordinate) && stored.reach.isKnown &&
        stored.day.let { it == null || (plan(it.response) && spot(it.basis.place) && spot(it.place.coordinate)) }

    private fun spot(at: Coordinate) = abs(at.lat) <= 90 && abs(at.lng) <= 180
    private fun clock(text: String) = HoursLogic.minutes(text) != null
    private fun windows(all: List<HoursWindow>) = all.all { clock(it.open) && clock(it.close) }

    private fun venue(venue: Venue): Boolean {
        val hours = venue.hours
        return spot(venue.location) && webAddress.matches(venue.googleMapsUrl) &&
            venue.websiteUrl.let { it == null || webAddress.matches(it) } && windows(hours.today) &&
            hours.week.orEmpty().all { date.matches(it.date) && windows(it.windows) } && hours.usual.orEmpty().all { windows(it.windows) }
    }

    private fun plan(plan: DayPlan): Boolean = date.matches(plan.date) && clock(plan.startTime) && clock(plan.endTime) &&
        clock(plan.returnLeg.arrive) && plan.stops.size in 1..PlannerModel.MAX_STOPS &&
        plan.stops.all { spot(it.location) && clock(it.arrive) && clock(it.depart) }
}

/**
 * Where it is kept: one file in the app's private storage. It may fail, on a full phone for one,
 * and everything has to work without it.
 */
interface DayStore {
    /** Null when there is none. What does not fit is removed and counts as none. */
    fun load(): StoredDay?

    /** False = it could not be kept, so nobody may be told that it was. */
    fun save(day: StoredDay): Boolean
    fun clear()
}

/**
 * The file. Which one is the app's to say, and it says one that no backup takes along (see
 * `DayFile.kt` in the app).
 */
class FileDayStore(private val file: File) : DayStore {
    /** Written first and then put in place, so that a phone that dies halfway leaves the old day. */
    private val next = File(file.path + ".new")

    override fun load(): StoredDay? {
        val raw = try {
            if (!file.exists()) return null
            file.readText()
        } catch (_: IOException) {
            return null
        }
        return StoredDay.parse(raw) ?: null.also { clear() }
    }

    override fun save(day: StoredDay): Boolean {
        try {
            next.writeText(day.encoded())
            if (next.renameTo(file)) return true
        } catch (_: IOException) {
            // Full, or not allowed: said below.
        }
        // An older day that is still there would come back in place of this one.
        clear()
        return false
    }

    override fun clear() {
        next.delete()
        file.delete()
    }
}

/** For tests and previews: nothing outlives the process. */
class MemoryDayStore(stored: StoredDay? = null, var works: Boolean = true) : DayStore {
    /** What would be in the file. */
    var text: String? = stored?.encoded()

    override fun load(): StoredDay? {
        val raw = text.takeIf { works } ?: return null
        return StoredDay.parse(raw) ?: null.also { clear() }
    }

    override fun save(day: StoredDay): Boolean {
        text = if (works) day.encoded() else null
        return works
    }

    override fun clear() {
        text = null
    }
}
