package com.eugenebednik.odyssey.core

import kotlinx.serialization.Serializable

// Accounts and group trips. Everything here is optional to the app: planning works signed out
// and stores nothing. Signing in unlocks hosting a trip and keeping a plan, and nothing else.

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
) {
    /** What to show beside the name: the same three states the web panel shows. */
    val status: String
        get() = when {
            position != null -> "On the map"
            sharing -> "Gone quiet"
            else -> "Not sharing"
        }
}

/**
 * One stop in a plan a trip is sharing.
 *
 * Deliberately thinner than [PlanStop]: what a group needs from a shared plan is the order and
 * the names, and the rest (legs, waits, warnings) is computed against a position nobody else is
 * standing at.
 */
@Serializable
data class SharedPlanStop(
    val name: String,
    val lat: Double,
    val lng: Double,
    /**
     * "HH:MM", and absent on plans shared before the timetable was kept. What lets a member
     * arriving late be sent to the stop the group is at *now* rather than to the start.
     */
    val arrive: String? = null,
    val depart: String? = null,
) {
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

@Serializable
data class SharedPlanPayload(val stops: List<SharedPlanStop>)

/** The one day plan a trip is sharing, and who put it there. */
@Serializable
data class SharedPlan(val title: String, val setBy: String, val setAt: String, val plan: SharedPlanPayload)

@Serializable
data class Trip(
    val code: String,
    val name: String,
    val shareUrl: String,
    val expiresAt: String,
    val youAreHost: Boolean,
    /** Absent on older responses, so decoding must not depend on it. */
    val sharedPlan: SharedPlan? = null,
    val members: List<TripMember>,
) {
    val id: String get() = code

    /** Everyone with something worth drawing on the map. */
    val pins: List<TripMember> get() = members.filter { it.position != null }

    val you: TripMember? get() = members.firstOrNull { it.isYou }
}

/** Joining or creating hands back the pass that proves membership on later calls. */
@Serializable
data class TripResponse(val trip: Trip, val tripToken: String)

@Serializable
data class SavedPlanSummary(val id: String, val title: String, val savedAt: String)

/** What the sign-in endpoint hands back: a session token that carries the account. */
@Serializable
data class SignInResult(val token: String, val expiresAt: String, val account: Account)
