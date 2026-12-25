package com.eugenebednik.odyssey.core

import java.time.Instant
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

// What PlannerModel holds and what it hands to the screens. The same names as in
// web/app/lib/planner.ts and OdysseyKit.

// region State

/** Always a time on the clock of the place, never of the phone. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("kind")
sealed interface When {
    @Serializable
    @SerialName("now")
    data object Now : When

    @Serializable
    @SerialName("at")
    data class At(val local: WallClock) : When
}

@Serializable
enum class PlaceSource {
    @SerialName("device") Device,
    @SerialName("typed") Typed,
}

enum class PermissionState { Granted, Prompt, Denied }

/** [Asking] = the phone's own question is on screen. */
enum class Locating { No, Asking, Finding }

data class ApiFailure(
    val kind: Kind,
    /** From when on trying again can work; [Kind.TooMany] only. */
    val retryAt: Instant? = null,
) {
    enum class Kind { Offline, Lost, Timeout, TooMany, Server }
}

data class Search(
    /** Counted from 1. It is the `n` of the entry that shows this list. */
    val id: Int,
    val words: String,
    val place: LocationResult,
    val placeSource: PlaceSource,
    val reach: Reach,
    val state: State = State.Busy,
    val venues: List<Venue> = emptyList(),
    val error: ApiFailure? = null,
    /** Routed times by venue id, once they are known. Until then they are reckoned from the distance. */
    val travel: Map<String, TravelTime>? = null,
    /** What a stopped search puts back. */
    val before: Before,
) {
    enum class State { Busy, Ok, Empty, Failed }

    data class Before(val reach: Reach, val dayMode: TravelMode?)
}

/** What a day was made for. Something else now, and it is out of date. */
@Serializable
data class Basis(
    val place: Coordinate,
    val `when`: When,
    val mode: TravelMode,
    /** Sorted: the order is not what makes it another day. */
    val ids: List<String>,
    /** The clock "now" was read by. */
    val zone: String? = null,
)

/** Always as the server last confirmed it. What was tapped since is in [PlannerModel.draft]. */
@Serializable
data class Day(
    val response: DayPlan,
    val basis: Basis,
    /** Where it starts and ends. */
    val place: LocationResult,
    /** Minutes, only of the stops whose stay the person set. */
    val dwell: Map<String, Int> = emptyMap(),
    /** The person has put it in this order by hand: it stays so as long as the places are the same. */
    val own: Boolean = false,
    /** The time it was asked for. A change by hand asks for the same one, not for the time it is by then. */
    val asked: WallClock,
    /** Somebody asked for directions, so it is under way. */
    val started: Boolean = false,
)

/** The order and the stays as they were tapped, until the server has answered. */
@Serializable
data class Draft(val order: List<String>, val dwell: Map<String, Int>)

enum class DayWork { None, Making, Measuring }

data class PlaceError(val kind: Kind, val typed: String = "", val failure: ApiFailure? = null) {
    enum class Kind { Empty, Missing, NoFix, Failed }
}

/** The one message strip. Not a data class: two that read the same are still two. */
class Message(
    val text: String,
    val undo: (() -> Unit)? = null,
    val retry: (() -> Unit)? = null,
    /** Another way on, by name ("Join again", "Look"). */
    val action: Action? = null,
    /** Goes by itself after this long; null = stays until something else happens. */
    val seconds: Int? = null,
    /** The stop it is about: the focus goes there after Undo. */
    val stopId: String? = null,
    /** About the person's own day: only the three steps show it, not a sent day or a group trip. */
    val own: Boolean = false,
    /** Only as long as this is so is it said: the trip or the day it is about can be left. */
    val holds: () -> Boolean = { true },
) {
    class Action(val label: String, val run: () -> Unit)

    override fun toString(): String = "Message($text)"
}

/** The day the group sees, of the trip this person hosts. Null [plan] = the group has none. */
data class GroupPlan(val plan: TripPlan?, val lastDay: String? = null) {
    /** Whether a day on [date] is one for this trip. Long before or after it, it is planned as if there were none. */
    fun takes(date: String): Boolean = !DayPlanning.isLongBefore(date, plan) && !DayPlanning.isLongAfter(date, lastDay)
}

/** A link to the day, and the last day it works ("Jan 22"). */
data class DayLink(val url: String, val until: String)

/** Finished, and to be handed to the phone's own share menu. */
sealed interface HandOver {
    data class Link(val link: DayLink) : HandOver

    class Pdf(val bytes: ByteArray, val filename: String) : HandOver
}

// endregion

// region What the screens show

data class PlaceRow(
    val venue: Venue,
    /** The same as on its pin. */
    val number: Int,
    val status: PlaceStatus,
    val statusText: String,
    /** "12 min walk" */
    val way: String,
    /** "0.7 mi" */
    val distance: String,
    /** "★ 4.8 from 5,210 reviews · medium prices" */
    val rating: String?,
    val picked: Boolean,
    /** Closed then: nothing to add. */
    val canAdd: Boolean,
    val open: Boolean,
    val directions: String,
)

data class StopRow(
    val stop: PlanStop,
    val number: Int,
    /** The way to it. Null right after a change by hand, when nobody has measured it yet. */
    val leg: LegText?,
    /** "12:51 – 1:36 PM", and ", done" once it is over. */
    val time: String,
    val done: Boolean,
    /** The times are those from before a change that is still being worked out. */
    val dim: Boolean,
    /** Minutes. */
    val stay: Int,
    /** "45 min here, open until 5 PM" */
    val stayText: String,
    val canStayLonger: Boolean,
    val canStayShorter: Boolean,
    val canGoEarlier: Boolean,
    val canGoLater: Boolean,
    /** The server's sentence, and the one thing that puts it right, if there is one. */
    val warning: String?,
    val warningFix: Fix?,
    val open: Boolean,
    /** From the stop before it, or from the start. */
    val directions: String,
) {
    enum class Fix { GoFirst, AnotherTime, Remove }

    /** "11 min walk, 0.5 mi" */
    data class LegText(val minutes: Int, val meters: Double, val text: String)
}

/** The words around the stops of a day. */
data class DayTexts(
    /** "Wed, Dec 23, 12:40 – 5:45 PM" */
    val whenText: String,
    /** "4 stops, 1 h 5 min walking. 46°F, dark from 4:32 PM." */
    val summary: String,
    /** "Leave SoHo at 12:40 PM" */
    val leave: String,
    /** Why it starts later than asked. */
    val leaveNote: String?,
    /** "Back in SoHo at 5:45 PM" */
    val back: String,
    /** The way back, when it has been measured. */
    val backLeg: StopRow.LegText?,
    /** "This day was to start at 12:40 PM.", or "This day was yesterday." */
    val late: String?,
    /** What a trip or a link is called: "A day out, Dec 23". Never the place it starts from, which can be where somebody lives. */
    val title: String,
)

data class WhenCell(
    val text: String,
    /** Shown in amber; the words say it too. */
    val planned: Boolean,
)

/** A line under the heading of the list, and the link at its end. */
data class PickNote(val text: String, val link: String?)

/** The box with "Try again". [boxed] = there is something usable under it. */
data class Problem(val title: String, val text: String, val boxed: Boolean)

enum class BarKind {
    /** Only words: too few places, or nothing further to try. */
    None, Stop, Retry, Widen, AnotherDay, Plan, Back, Update
}

/** The bar under the list. */
data class Bar(
    val kind: BarKind,
    val text: String,
    /** One thing glows per screen. */
    val glows: Boolean,
)

/** The glowing button of the day. */
sealed interface MainAction {
    val text: String

    data class Stop(override val text: String = "Stop") : MainAction
    data class Retry(override val text: String = "Try again") : MainAction
    data class Update(override val text: String) : MainAction
    data class NewDay(override val text: String = "Plan a new day") : MainAction
    data class SendToGroup(override val text: String = "Send the new day to the group") : MainAction
    data class Share(override val text: String = "Share this day") : MainAction
    data class Directions(override val text: String, val number: Int, val name: String, val url: String) : MainAction
    data class DirectionsBack(override val text: String, val url: String) : MainAction
}

/** Which steps can be opened from the step bar. "Say it" always can. */
data class CanOpen(val pick: Boolean, val day: Boolean)

// endregion

// region Names of a place

/** The label is only the API's stand-in for a place without a name: "42.2076, -83.3608". */
val LocationResult.isUnnamed: Boolean get() = label.isBlank() || Regex("""\s*-?\d+(\.\d+)?\s*,\s*-?\d+(\.\d+)?\s*""").matches(label)

/** "SoHo" of "SoHo · New York"; null while it has no name. */
val LocationResult.shortName: String?
    get() = if (isUnnamed) city?.trim()?.ifEmpty { null } else label.substringBefore(" · ").trim()

/** "SoHo, New York" */
val LocationResult.longName: String?
    get() = if (isUnnamed) shortName else label.split(" · ").joinToString(", ") { it.trim() }

// endregion
