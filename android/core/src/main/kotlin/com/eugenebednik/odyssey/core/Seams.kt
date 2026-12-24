package com.eugenebednik.odyssey.core

import kotlinx.serialization.Serializable

// The seams between :core and the phone. The app implements each one with Android services
// (fused location, SharedPreferences, the keystore); the tests implement them with fakes.

sealed class LocationError(message: String) : Exception(message) {
    /** Refused, or switched off for the whole phone. */
    data object Denied : LocationError("Location permission denied")

    /** It cannot tell right now: a tunnel, a lift. A watch goes on all the same. */
    data object Unavailable : LocationError("Location unavailable")
}

/** Device location, one fix at a time. */
fun interface LocationProviding {
    /**
     * Asks for the permission first when it is needed, and may take for ever while the phone's own
     * question is on screen: that has no deadline. Throws a [LocationError] when there is no fix to
     * give.
     */
    suspend fun currentLocation(): Coordinate
}

/** What somebody chose. Null = never chosen, so the default of their phone's region applies. */
data class Prefs(
    val units: UnitSystem? = null,
    val timeFormat: TimeFormat? = null,
    /** Its own choice: not tied to miles or kilometres. */
    val temperatureUnit: TemperatureUnit? = null,
    val reach: Reach? = null,
)

/** Choices only: never locations, words or results. */
interface PreferencesStoring {
    fun load(): Prefs
    fun save(prefs: Prefs)
}

/**
 * Continuous device fixes, while Odyssey is on screen: for the person's own pin, and for sharing
 * where they are inside a group trip.
 *
 * Both can listen at once. One watch of the device is shared between them, and a second listener is
 * told the latest fix right away: somebody who stands still would otherwise not be heard of.
 */
interface LocationWatching {
    /**
     * Starts reporting, on the main thread, until the handle is stopped. Accuracy is in metres, null
     * when the phone could not say. After [LocationError.Denied] nothing more comes; an error that is
     * no [LocationError] means that this phone has no location at all.
     */
    fun watch(onFix: (Coordinate, Int?) -> Unit, onError: (Throwable) -> Unit): LocationWatch
}

fun interface LocationWatch {
    fun stop()
}

/** A trip by the code of its link and its name: nothing that grants access. */
@Serializable
data class KnownTrip(
    val code: String,
    val name: String,
    /** When it is over, as far as this phone knows. From then on only the Menu leads to it. */
    val endsAt: String? = null,
)

/**
 * One trip pass per trip, so relaunching does not make you a second pin on the map. It grants nothing
 * beyond that one trip and holds no position.
 */
interface TripPassStoring {
    fun pass(code: String): String?
    fun setPass(pass: String?, code: String)

    /** Every pass on this phone, by the code of its trip. */
    fun all(): Map<String, String>

    /** The trips this phone is in, the one opened last first, so that neither closing Odyssey nor another trip loses the way back. */
    fun opened(): List<KnownTrip>
    fun rememberOpened(trips: List<KnownTrip>)

    /** All of it: somebody signed out, and this phone may be somebody else's next. */
    fun clear()
}

/**
 * Remembers the last trip this device left, so "you can rejoin later" is a button rather than a
 * hope that somebody still has the link.
 */
interface LeftTripStoring {
    fun left(): KnownTrip?
    fun remember(trip: KnownTrip?)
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
