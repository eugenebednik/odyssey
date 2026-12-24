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
    /**
     * A change by hand that the server had not answered yet: worked out when Odyssey is opened again.
     * [picks] and [day] are still those from before it.
     */
    val draft: Draft? = null,
) {
    /** The day there is is the one for what is picked: then it is about its own date, however late something was changed. */
    private val isMade: Boolean get() = day != null && day.basis.`when` == `when` && day.basis.ids == picks.map { it.id }.sorted()

    /** The last date it is kept for: the day after the one it is about, by the clock at the place. */
    fun keptUntil(phoneZone: ZoneId = ZoneId.systemDefault()): String {
        val changedOn = WallClock.of(changedAt, zoneOrNull(zone) ?: phoneZone).dateKey
        val chosen = (`when` as? When.At)?.local?.dateKey ?: if (isMade) null else changedOn
        val about = listOfNotNull(chosen, day?.response?.date).max()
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
            OdysseyJson.decodeFromString(serializer(), raw).takeIf(Sound::day)?.let(Sound::tidy)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}

/** What the types alone do not say about a day out of storage. */
private object Sound {
    /** It becomes a link's address: "javascript:" is not one. An apostrophe is allowed there, and places have it. */
    private val webAddress = Regex("""https?://[^\s"<>]+""", RegexOption.IGNORE_CASE)
    private val date = Regex("""\d{4}-\d{2}-\d{2}""")

    /** A link that is no web address goes, and a change that does not fit the day. Never the day with them. */
    fun tidy(stored: StoredDay): StoredDay = stored.copy(
        picks = stored.picks.map(::links), draft = stored.draft?.takeIf { stored.day != null && draft(it, stored.day.response, stored.picks) },
    )

    private fun links(venue: Venue): Venue = venue.copy(
        googleMapsUrl = venue.googleMapsUrl?.takeIf(webAddress::matches), websiteUrl = venue.websiteUrl?.takeIf(webAddress::matches),
    )

    // Without a picked place there is no day: a place and settings alone are not kept.
    fun day(stored: StoredDay): Boolean = stored.version == StoredDay.VERSION && stored.picks.size in 1..PlannerModel.MAX_STOPS &&
        stored.picks.all(::venue) && spot(stored.place.coordinate) && stored.reach.isKnown &&
        stored.day.let { it == null || (plan(it.response) && spot(it.basis.place) && spot(it.place.coordinate)) }

    private fun draft(taps: Draft, plan: DayPlan, picks: List<Venue>) = taps.order.isNotEmpty() && taps.order.distinct().size == taps.order.size &&
        taps.order.all { id -> picks.any { it.id == id } && plan.stops.any { it.id == id } } && taps.dwell.values.all { it in PlannerModel.STAY_RANGE }

    private fun spot(at: Coordinate) = abs(at.lat) <= 90 && abs(at.lng) <= 180
    private fun clock(text: String) = HoursLogic.minutes(text) != null
    private fun windows(all: List<HoursWindow>) = all.all { clock(it.open) && clock(it.close) }

    private fun venue(venue: Venue): Boolean {
        val hours = venue.hours
        return spot(venue.location) && windows(hours.today) &&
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
        val text = day.encoded()
        try {
            // Nobody may be told that something is kept that could not be read again.
            if (StoredDay.parse(text) != null) {
                next.writeText(text)
                if (next.renameTo(file)) return true
            }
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
        text = if (works) day.encoded().takeIf { StoredDay.parse(it) != null } else null
        return text != null
    }

    override fun clear() {
        text = null
    }
}
