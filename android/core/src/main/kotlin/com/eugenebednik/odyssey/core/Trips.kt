package com.eugenebednik.odyssey.core

import kotlinx.serialization.Serializable

// Accounts and group trips. Everything here is optional to the app: planning works signed out
// and stores nothing on the server. Signing in is needed to start a trip, and for nothing else.

@Serializable
data class Account(
    val id: String,
    val displayName: String,
    val email: String? = null,
    val provider: String,
)

/**
 * Where one member is right now.
 *
 * Null whenever there is nothing worth drawing (not opted in, opted out, or gone quiet) and the
 * map draws the same nothing for all three. There is no previous position to ask for: the
 * server keeps one per person and overwrites it.
 */
@Serializable
data class TripPosition(val lat: Double, val lng: Double, val accuracyM: Int? = null, val at: String) {
    val coordinate: Coordinate get() = Coordinate(lat, lng)
}

@Serializable
data class TripMember(
    val id: String,
    val displayName: String,
    val isHost: Boolean,
    val isYou: Boolean,
    val sharing: Boolean,
    val position: TripPosition? = null,
    /** By this person. Neither of the two sees the other on the map. */
    val blocked: Boolean = false,
    /** For the host only: why somebody reported them, each reason once. See [reported]. */
    val reports: List<String> = emptyList(),
) {
    /** "Ana, started the trip", "Ana (you)" */
    val title: String get() = displayName + (if (isHost) ", started the trip" else "") + (if (isYou) " (you)" else "")

    /** What to show beside the name. */
    val status: String get() = if (blocked) "Blocked" else if (position != null) "On the map" else "Not on the map"
}

/**
 * One stop in a plan a trip is sharing.
 *
 * Deliberately thinner than [PlanStop]: what a group needs from a shared plan is the order, the
 * names and the times, and the rest (legs, waits, warnings) is computed against a position nobody
 * else is standing at.
 */
@Serializable
data class TripStop(
    val name: String,
    val kind: String? = null,
    val lat: Double,
    val lng: Double,
    /**
     * "HH:MM", and absent on plans shared before the timetable was kept. What lets a member
     * arriving late be sent to the stop the group is at *now* rather than to the start.
     */
    override val arrive: String? = null,
    override val depart: String? = null,
) : TimedStop {
    val coordinate: Coordinate get() = Coordinate(lat, lng)
}

/**
 * A member's own way to where the group is going.
 *
 * The trip's plan is a loop from whoever made it. This is the other question: the one somebody
 * who joined actually has.
 */
@Serializable
data class MemberRoute(
    val stop: Stop,
    val minutes: Int,
    val distanceMeters: Double,
    /** Null when no route came back; draw a straight line instead. */
    val encodedPolyline: String? = null,
    val estimated: Boolean,
) {
    @Serializable
    data class Stop(
        val index: Int,
        val name: String,
        val lat: Double,
        val lng: Double,
        val arrive: String? = null,
        val depart: String? = null,
    ) {
        val coordinate: Coordinate get() = Coordinate(lat, lng)
    }
}

/** What a trip or a link keeps of a day: never where it starts, and no route, which would show it. */
@Serializable
data class TripPlan(
    /** Missing in a plan sent by an app from before there was one. Then it is today's. */
    override val date: String? = null,
    val mode: TravelMode? = null,
    /** The zone the times are in, from `POST /v1/context`. It decides which stop is next. */
    val timeZone: String? = null,
    /**
     * When the day sets off. It says no place, and only it tells that the first stop of a day which
     * sets off at 23:55 is on the next morning. A link does not keep it.
     */
    override val startTime: String? = null,
    override val stops: List<TripStop>,
) : TimedDay

/** The one day plan a trip is sharing, and who put it there. [reports] are for the host only, as those of a [TripMember]. */
@Serializable
data class SharedPlan(val title: String, val setBy: String, val setAt: String, val plan: TripPlan, val reports: List<String> = emptyList())

@Serializable
data class Trip(
    val code: String,
    val name: String,
    val shareUrl: String,
    /** When it is deleted, and every pass to it with it. */
    val expiresAt: String,
    /** "2026-12-28". A date at the place, so it reads the same in every country. Null = none was set. */
    val lastDay: String? = null,
    /** The zone that date is in. */
    val timeZone: String? = null,
    /** The moment it is over, for everybody at once. The server works it out; to be measured against [now]. */
    val endsAt: String? = null,
    /** That moment had passed when the server answered. */
    val over: Boolean = false,
    /** The server's time as it answered: a phone's own clock may be wrong. */
    val now: String? = null,
    val youAreHost: Boolean,
    /** Absent on older responses, so decoding must not depend on it. */
    val sharedPlan: SharedPlan? = null,
    val members: List<TripMember>,
    /** Whether somebody new can join. Not after a removal, until the host opens it again. */
    val inviteOpen: Boolean = true,
) {
    val id: String get() = code

    /** Everyone with something worth drawing on the map. */
    val pins: List<TripMember> get() = members.filter { it.position != null }

    val you: TripMember? get() = members.firstOrNull { it.isYou }
}

/** Joining or creating hands back the pass that proves membership on later calls. */
@Serializable
data class TripResponse(val trip: Trip, val tripToken: String)

/**
 * Every other answer that carries the trip. [tripToken] is a new pass, to be kept in place of the old one:
 * the day the trip is deleted has moved, and a pass ends with it. Null = the old one is still right.
 */
@Serializable
data class TripAnswer(val trip: Trip, val tripToken: String? = null)

/** What the sign-in endpoint hands back: a session token that carries the account. */
@Serializable
data class SignInResult(val token: String, val expiresAt: String, val account: Account)
