package com.eugenebednik.odyssey.core

import java.time.Instant
import kotlinx.serialization.Serializable

// Wire models for docs/api-contract.md (v1). Keep these in lockstep with that file, and with
// ios/OdysseyKit/Sources/OdysseyKit/Models.swift.

@Serializable
data class Coordinate(val lat: Double, val lng: Double)

// region Session

@Serializable(with = ClientKind.Serializer::class)
enum class ClientKind(val wire: String) {
    Web("web"), Ios("ios"), Android("android");

    object Serializer : WireEnumSerializer<ClientKind>("ClientKind", entries, { it.wire })
}

@Serializable
data class SessionRequest(val client: ClientKind = ClientKind.Android)

@Serializable
data class Session(
    val token: String,
    /** An older API may leave it out. */
    val tokenType: String = "Bearer",
    @Serializable(with = InstantSerializer::class) val expiresAt: Instant,
    /**
     * Which sign-in providers this deployment can use. Describes the deployment, not the caller,
     * and its absence on an older API means "we were not told", not a broken response.
     */
    val signInProviders: List<String> = emptyList(),
)

// endregion

// region Locations

@Serializable
data class LocationResult(
    val label: String,
    /** The town / city part of the label; null when the place could not be named. */
    val city: String? = null,
    /** Which one it is ("Illinois, United States"), when a search finds more than one. */
    val detail: String? = null,
    val lat: Double,
    val lng: Double,
) {
    val coordinate: Coordinate get() = Coordinate(lat, lng)
}

@Serializable
data class LocationSearchRequest(val query: String)

@Serializable
data class LocationSearchResponse(val results: List<LocationResult>)

@Serializable
data class ReverseGeocodeResponse(val location: LocationResult)

// endregion

// region Context (weather, daylight and the clock at the place)

@Serializable
data class ContextRequest(val location: Coordinate, val localTime: String)

@Serializable
data class Weather(val temperatureC: Double, val temperatureF: Double, val condition: String)

@Serializable
data class Daylight(val sunrise: String, val sunset: String, val remainingMinutes: Int)

@Serializable
data class ContextResponse(
    val weather: Weather? = null,
    val daylight: Daylight? = null,
    val timeZone: String? = null,
)

// endregion

// region Venue search

/** [label] is read by the language model: left out for a place without a name. */
@Serializable
data class SearchLocation(val lat: Double, val lng: Double, val label: String? = null)

@Serializable
data class VenueSearchRequest(
    val location: SearchLocation,
    val localTime: String,
    val radius: Radius,
    val query: String,
    val limit: Int? = null,
    /** Only affects clock times the server writes into `summary` and `blurb`; omitted = 24h. */
    val timeFormat: TimeFormat? = null,
)

/**
 * What the request was understood as. `key` is one of `cycling | museums | eating | exploring |
 * other`, kept as a string so a new server-side key never breaks decoding. Called `Intent` in
 * OdysseyKit; renamed here so it never collides with Android's own `Intent`.
 */
@Serializable
data class SearchIntent(val key: String, val label: String)

@Serializable(with = HoursStatus.Serializer::class)
enum class HoursStatus(val wire: String) {
    Open("open"), ClosingSoon("closing_soon"), Closed("closed"), Unknown("unknown");

    object Serializer : WireEnumSerializer<HoursStatus>("HoursStatus", entries, { it.wire }, Unknown)
}

@Serializable
data class HoursWindow(
    /** `HH:mm`. `close` ≤ `open` means the venue closes after midnight. */
    val open: String,
    val close: String,
)

@Serializable
data class DatedWindows(
    /** `YYYY-MM-DD` */
    val date: String,
    /** Empty = closed that day. */
    val windows: List<HoursWindow>,
)

@Serializable
data class WeekdayWindows(
    /** 1 = Monday to 7 = Sunday. */
    val weekday: Int,
    val windows: List<HoursWindow>,
)

@Serializable
data class Hours(
    val status: HoursStatus,
    val statusText: String = "",
    val alwaysOpen: Boolean,
    /** The windows of the date asked about. */
    val today: List<HoursWindow>,
    /** 7 dates from the asked one on, holidays included. Null = unknown, or an older server. */
    val week: List<DatedWindows>? = null,
    /** An ordinary week, 7 entries. Null = unknown. */
    val usual: List<WeekdayWindows>? = null,
)

/**
 * Something specific worth trying at a venue: a dish, a drink, an exhibit. Server-verified:
 * either the venue's own reviews mention it, or it is well-established common knowledge.
 */
@Serializable
data class TryThis(val name: String, val source: Source) {
    @Serializable(with = Source.Serializer::class)
    enum class Source(val wire: String) {
        /** Praised in this venue's reviews / review summary / editorial text. */
        Reviews("reviews"),

        /** Common knowledge for a famous place. */
        WellKnown("well_known");

        object Serializer : WireEnumSerializer<Source>("TryThis.Source", entries, { it.wire }, WellKnown)
    }

    val id: String get() = name
}

@Serializable
data class Venue(
    val id: String,
    val name: String,
    val kind: String,
    val blurb: String,
    /** What the place is known or famous for (≤120 chars), or null. */
    val knownFor: String? = null,
    /** 0–3 verified things worth trying. Often empty, and absent on older payloads. */
    val tryThis: List<TryThis> = emptyList(),
    val location: Coordinate,
    val address: String? = null,
    val distanceMeters: Double,
    val walkMinutes: Int,
    val rating: Double? = null,
    val ratingCount: Int? = null,
    val priceLevel: Int? = null,
    val hours: Hours,
    val googleMapsUrl: String? = null,
    val websiteUrl: String? = null,
)

@Serializable
data class SearchProviders(val llm: String, val places: String)

@Serializable
data class SearchMeta(val radiusMeters: Double, val candidatesChecked: Int, val providers: SearchProviders)

@Serializable
data class VenueSearchResponse(
    val intent: SearchIntent,
    val summary: String,
    val venues: List<Venue>,
    val meta: SearchMeta,
)

// endregion

// region Travel times

@Serializable(with = TravelMode.Serializer::class)
enum class TravelMode(val wire: String) {
    Walk("walk"), Drive("drive");

    /** What the choice is called. */
    val label: String get() = if (this == Walk) "On foot" else "By car"

    /** `travelmode` in a Google Maps directions link. */
    val googleMapsValue: String get() = if (this == Walk) "walking" else "driving"

    object Serializer : WireEnumSerializer<TravelMode>("TravelMode", entries, { it.wire })

    companion object {
        fun fromWire(raw: String?): TravelMode? = Serializer.fromWire(raw)
    }
}

@Serializable
data class TravelDestination(val id: String, val lat: Double, val lng: Double)

@Serializable
data class TravelTimesRequest(
    /** Where the list was looked for from. */
    val origin: Coordinate,
    val mode: TravelMode,
    val destinations: List<TravelDestination>,
)

@Serializable
data class TravelTime(
    val id: String,
    val minutes: Int,
    val distanceMeters: Double,
    /** No route was available: reckoned from the straight line. */
    val estimated: Boolean,
)

@Serializable
data class TravelTimesResponse(
    val mode: TravelMode,
    /** `google` or `estimate`. */
    val source: String,
    val results: List<TravelTime>,
)

// endregion

// region Error envelope

@Serializable
data class ErrorEnvelope(val error: Body) {
    @Serializable
    data class Body(
        val code: String,
        val message: String,
        val details: Map<String, List<String>>? = null,
    )
}

// endregion
