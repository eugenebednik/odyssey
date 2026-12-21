package com.eugenebednik.odyssey.core

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlinx.serialization.Serializable

// The seams between :core and the phone. The app implements each one with Android services
// (fused location, SharedPreferences, the keystore); the tests implement them with fakes.

sealed class LocationError(message: String) : Exception(message) {
    data object Denied : LocationError("Location permission denied")
    data object Unavailable : LocationError("Location unavailable")
    data object TimedOut : LocationError("Location timed out")
}

/** Device location, one fix at a time. */
fun interface LocationProviding {
    /** Throws a [LocationError] when there is no fix to give. */
    suspend fun currentLocation(): Coordinate
}

/** Preferences only (radius, units, clock, mode): never locations, prompts or results. */
interface PreferencesStoring {
    fun loadRadius(): Radius?
    fun saveRadius(radius: Radius)
    fun loadTravelMode(): TravelMode?
    fun saveTravelMode(mode: TravelMode)
    fun loadTimeFormat(): TimeFormat?
    fun saveTimeFormat(format: TimeFormat)
    fun loadTemperatureUnit(): TemperatureUnit?
    fun saveTemperatureUnit(unit: TemperatureUnit)
}

/**
 * Continuous device fixes, for sharing your position inside a group trip.
 *
 * Separate from [LocationProviding], which is one-shot: this one keeps reporting until the
 * caller stops it.
 */
interface LocationWatching {
    /** Starts reporting. Returns a handle; stopping it stops the updates. */
    fun watch(onFix: (Coordinate, Int?) -> Unit, onError: (Throwable) -> Unit): LocationWatch
}

fun interface LocationWatch {
    fun stop()
}

/** One trip pass per trip, so relaunching does not make you a second pin on the map. */
interface TripPassStoring {
    fun pass(code: String): String?
    fun setPass(pass: String?, code: String)
}

/** A trip somebody left, kept so that leaving is not a dead end. */
@Serializable
data class LeftTrip(val code: String, val name: String)

/**
 * Remembers the last trip this device left, so "you can rejoin later" is a button rather than a
 * hope that somebody still has the link.
 */
interface LeftTripStoring {
    fun left(): LeftTrip?
    fun remember(trip: LeftTrip?)
}

/** A day plan someone wants to start a group trip from, kept while they sign in. */
data class PendingTripPlan(val title: String, val stops: List<SharedPlanStop>)

/** How often the app sends its own position, and how often it asks where everyone else is. */
object TripTiming {
    val ping: Duration = 5.seconds
    val refresh: Duration = 5.seconds

    /**
     * Permission can be granted and still produce no position: a phone indoors, or an emulator
     * with no location set. Without a deadline the switch would sit there claiming to share
     * while nothing was being sent.
     */
    val firstFix: Duration = 20.seconds
}

/**
 * Where the sign-in token is kept between launches.
 *
 * Anonymous session tokens stay in memory (there is nothing worth persisting about them), but
 * being signed out on every launch would make an account pointless, so that one token is
 * written down. It is a credential: the app keeps it encrypted with a key from the Android
 * keystore, and out of backups.
 */
interface AccountTokenStoring {
    fun read(): String?
    fun write(token: String?)
}

/** For tests and previews: nothing leaves the process. */
class InMemoryAccountTokenStore(token: String? = null) : AccountTokenStoring {
    @Volatile private var token: String? = token

    override fun read(): String? = token

    override fun write(token: String?) {
        this.token = token
    }
}
