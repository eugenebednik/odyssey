package com.eugenebednik.odyssey.core

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Instant
import java.time.ZoneId
import java.util.Base64
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * The switch "Show me on the map". Off, waiting for the first position, on, on without a signal, off
 * but the others still see an older position, not allowed by the phone, and "I couldn't take you off".
 */
enum class SwitchState { Off, Waiting, On, Paused, Old, Blocked, Stuck }

internal object TripPass {
    /**
     * When a pass stops working, which is when its trip is deleted. The app does not check a pass, it only
     * reads this from it; null when it says nothing.
     */
    fun expiry(pass: String): Instant? = try {
        val claims = pass.split(".").takeIf { it.size == 3 }?.get(1)?.let { Base64.getUrlDecoder().decode(it).decodeToString() }
        (claims?.let(OdysseyJson::parseToJsonElement) as? JsonObject)?.get("exp")?.jsonPrimitive?.longOrNull?.let(Instant::ofEpochSecond)
    } catch (_: IllegalArgumentException) {
        // No Base64, no JSON, or no number: all of them are this.
        null
    }
}

/** "Next stop for everyone": where, when, and how far that is for this person. */
data class TripCard(
    val stop: TripStop,
    val index: Int,
    val number: Int,
    val isNext: Boolean,
    /** "The group is there 2:21 – 3:21 PM.", with the day in front when that is not today: "Thu, Dec 24, 10 – 11 AM." */
    val time: String?,
    /** "23 min walk for you.", or "You're about 5,570 km away." */
    val way: String?,
    /** Too far to walk or drive to it today, or there is no way at all. */
    val far: Boolean,
    val directions: String,
)

/**
 * Group trips: signing in, hosting, joining by link, and putting yourself on the map. The twin of
 * OdysseyKit's TripModel and the website's groupTrip.ts.
 *
 * Two behaviours here are promises rather than implementation details, and the privacy policy says
 * both out loud:
 *
 *  - Sharing only runs while Odyssey is actually on screen. [AppModel] calls [offScreen] the moment
 *    it is hidden, so a phone in a pocket is not quietly reporting its position. Back on screen it
 *    goes on ([backOnScreen]), but only when the person turned it on since the app was opened:
 *    opening it never starts it.
 *  - Switching sharing off erases the position on the server rather than just stopping the sends. So does
 *    going on to another trip, for the one before.
 *  - The moment the trip is over nobody is on the map any more, and nothing is sent: by itself, on any
 *    screen, with or without a signal. Nothing but the person's own hand turns it on again.
 *
 * All of it runs on the main thread. What a person asks for is a suspending function that returns
 * when it is done; call it in a scope that outlives the screen. Everything that goes on by itself
 * runs in [scope].
 */
class TripModel(
    private val api: TripApi,
    private val watcher: LocationWatching,
    private val passes: TripPassStoring,
    private val leftTrips: LeftTripStoring,
    private val scope: CoroutineScope,
    /** Whether the location may be used. Null = not known yet. */
    private val permission: () -> PermissionState?,
    /** Where this phone is, for the way to the group. Null until there is a fix. */
    private val here: () -> Coordinate?,
    /** Walk or drive, as the planner has it: what a member starts with. */
    private val travelMode: () -> TravelMode,
    private val timeFormat: () -> TimeFormat,
    private val units: () -> UnitSystem,
    /** The one message strip of the app. */
    private val tell: (Message) -> Unit,
    /** Signing out hands the phone to whoever is next: the day on it goes too. */
    private val forgetDay: () -> Unit,
    /** Shows what was reported in that trip: a person, or with null the day. */
    private val lookInto: (code: String, memberId: String?) -> Unit,
    private val now: () -> Instant = Instant::now,
    private val deviceZone: () -> ZoneId = ZoneId::systemDefault,
) {
    private data class Fix(val at: Coordinate, val accuracy: Int?)

    /** This phone's place in a trip, and its switch there. The server can hand out a new pass for it while a question is on its way. */
    private class Seat(val code: String, var pass: String) {
        /** Turned off, but the server has not taken the position away yet. Tried again until it has. */
        var stuck: Boolean by mutableStateOf(false)

        /** A position is being taken off the map right now. */
        var switching: Boolean by mutableStateOf(false)

        /** The position on its way to the server. One at a time. */
        var sending: Job? = null

        /** Counts how often sharing was turned on: a position can have been sent while one was being taken off. */
        var starts = 0

        /** The name of the trip, as long as they have yet to read that another one took them off its map. */
        var leaving: String? = null

        /** They have read that they are off the map, and the server has not said yet whether they are. */
        var toldOff = false
    }

    /** What went wrong, and what it was about: only the same thing working again makes it old news. */
    private class Trouble(
        val message: String,
        val about: About,
        /** The open trip it is about. With another one open it says nothing, and there is nothing to try again. */
        val code: String? = null,
        /** Does again what failed. Absent when the same thing would only fail the same way. */
        val again: (suspend () -> Unit)? = null,
    ) {
        /** Something the person asked for; or a position or a route, which are also sent and asked for by themselves. */
        enum class About { Action, Position, Route }
    }

    /** What there is to say about something this person did, and the way to take it back, or on from it. */
    private class Said(val text: String, val action: Message.Action? = null, val undo: (() -> Unit)? = null)

    // region State

    var account: Account? by mutableStateOf(null)
        private set
    var trip: Trip? by mutableStateOf(null)
        private set

    /** The trips this phone is in, the one opened last first. They outlive the app, until they are left, over or deleted. */
    var known: List<KnownTrip> by mutableStateOf(emptyList())
        private set

    /** The one to come back to: a trip that is over never takes the place of one that goes on. */
    val opened: KnownTrip? get() = known.firstOrNull { !hasEnded(it) } ?: known.firstOrNull()

    /**
     * A trip to come back to as the server told it last: when Odyssey was opened again, or before another
     * one was opened. It is not open: nothing asks for it every few seconds, and nothing of it is on screen.
     */
    var resting: Trip? by mutableStateOf(null)
        private set
    var myTrips: List<Trip> by mutableStateOf(emptyList())
        private set

    /** This app is sending where you are, or about to. */
    var sharing: Boolean by mutableStateOf(false)
        private set

    /** True between asking to share and a position actually reaching the server. */
    private var awaitingFix = false

    /** The person turned sharing on since the app was opened, and has not turned it off. */
    private var wanted: Boolean by mutableStateOf(false)

    /** The phone does not let Odyssey use the location. */
    private var blocked: Boolean by mutableStateOf(false)

    private val stuck: Boolean get() = seat?.stuck == true

    /** A position is being taken off the map right now. */
    val switching: Boolean get() = seat?.switching == true

    /** A position of this app has reached the server since sharing was turned on. */
    private var reached: Boolean by mutableStateOf(false)

    /** When the server last told us anything. */
    private var heardAt: Instant by mutableStateOf(Instant.EPOCH)
    private var clock: Instant by mutableStateOf(Instant.EPOCH)

    /** So many milliseconds the server's clock is ahead of this phone's, which may be wrong. */
    private var ahead: Long by mutableStateOf(0L)
    var busy: Boolean by mutableStateOf(false)
        private set
    private var trouble: Trouble? by mutableStateOf(null)
    val error: String? get() = trouble?.message

    /** [retry] can help with what [error] says. */
    val canRetry: Boolean get() = trouble?.again != null

    /** A live invite was opened, and no name has been given yet: its code. */
    var joining: String? by mutableStateOf(null)
        private set

    /** The link that was opened leads nowhere (any more). */
    var dead: Boolean by mutableStateOf(false)
        private set

    /** What is [dead] is a trip this person was in, and no invite. */
    var ended: Boolean by mutableStateOf(false)
        private set

    /** It was still going on, so it was the host who ended it. */
    var endedByHost: Boolean by mutableStateOf(false)
        private set

    /** The trip goes on, without this person: the host has removed them, or they have left it on another device. */
    var removed: Boolean by mutableStateOf(false)
        private set

    /** A link is being looked into: who this is, and whether they are in the trip already. */
    var opening: Boolean by mutableStateOf(false)
        private set

    /** The trip whose screen is up, or its invite, or what came of its link. Not always the open one. */
    private var page: String? by mutableStateOf(null)

    /** That page came over the screen of the open trip, so the way back leads there. */
    private var overTrip = false

    /** A trip's own screen (or its invite) is up. Leaving it leaves the trip running. */
    val viewing: Boolean get() = page != null

    /** The screen of the open trip is up, and not the invite to another one. */
    val isOnScreen: Boolean get() = page != null && page == trip?.code

    /** This member's own way to the stop in the card. */
    var route: MemberRoute? by mutableStateOf(null)
        private set
    var routing: Boolean by mutableStateOf(false)
        private set

    /** The stop somebody tapped. Null = the one that is next, whichever that is by now. */
    private var picked: Int? by mutableStateOf(null)

    /** How this person gets there, once they have said so. */
    private var ownMode: TravelMode? by mutableStateOf(null)

    /** The last trip this phone left, so "you can join again" is a button. */
    var left: KnownTrip? by mutableStateOf(null)
        private set

    /** Which sign-in providers this deployment can use; learned from the API at session time. */
    var providers: List<String> by mutableStateOf(emptyList())
        private set
    private var providersKnown = false

    /** In the open trip. */
    private var seat: Seat? by mutableStateOf(null)

    /** In the trips this person went on from while they were on the map there, until they are off it. */
    private val others = mutableListOf<Seat>()
    private var othersTimer: Job? = null
    private var watch: LocationWatch? = null
    private var refreshTimer: Job? = null

    /** Rings at the moment the open trip is over. */
    private var endTimer: Job? = null
    private var pingTimer: Job? = null
    private var fixDeadline: Job? = null
    private var latest: Fix? by mutableStateOf(null)

    /** What the host has been told of already ("code id reason"), so that each report is said once. */
    private val toldReports = mutableSetOf<String>()

    /** Counts what this app changed in the trip: a picture asked for before that is out of date. */
    private var changes = 0

    /** Counts how often a trip was over and Odyssey went to sleep: what was asked before says nothing about now. */
    private var breaks = 0

    /** Counts the people at this phone: an answer meant for the one before is dropped. */
    private var person = 0

    /** Only the last trip opened counts, and the last list of them. */
    private var openSeq = 0
    private var listSeq = 0
    private var restingAsked = false

    /** Odyssey is not on screen: an answer that comes now starts nothing. */
    private var away = false

    /**
     * The trip has not answered since Odyssey was asleep, or since before it was to end ([waitForWord]). Until it
     * does, nobody is told where this phone is.
     */
    private var unheard = false

    /** And the first question is still under way: whether it is over is for that answer to say. */
    private var waking: Boolean by mutableStateOf(false)

    /** Only the last route asked for counts. */
    private var routeSeq = 0

    /** What the route on screen was measured for. */
    private var routedFrom: Coordinate? = null
    private var routedTo: Int? by mutableStateOf(null)

    // endregion

    // region Derived

    /** Also while nobody could be asked yet whose sign-in it is: it can be used, and there is something to sign out of. */
    val isSignedIn: Boolean get() = account != null || api.isSignedIn

    /** The server has said nothing for so long that every place it told of is too old: an old pin sends the group to the wrong one. */
    private val isLost: Boolean get() = clock.toEpochMilli() - heardAt.toEpochMilli() >= LOST_AFTER_MS

    /** As they are shown: without a word from the server nobody stays on the map, and past the end nobody is on it. */
    val members: List<TripMember>
        get() {
            val open = trip ?: return emptyList()
            return if (isLost || hasEnded(open)) open.members.map { it.copy(position = null) } else open.members
        }

    /** Everyone with something worth drawing: the map shows nothing for the rest. */
    val pins: List<TripMember> get() = members.filter { it.position != null }
    val you: TripMember? get() = trip?.you

    /** Whoever started the trip, and reads what is reported. */
    val host: TripMember? get() = trip?.members?.firstOrNull { it.isHost }

    /** After somebody was removed the link lets nobody new in, until the host opens it again. */
    val inviteOpen: Boolean get() = trip?.inviteOpen != false

    /** What the name field of an invite starts with. */
    val inviteName: String get() = account?.displayName ?: ""

    /**
     * Every trip there is something to show of: the ones this account started, and the one this phone opened
     * last. Of the open one the list has an older copy.
     */
    val trips: List<Trip>
        get() {
            val last = trip ?: resting ?: return myTrips
            return if (myTrips.none { it.code == last.code }) listOf(last) + myTrips else myTrips.map { if (it.code == trip?.code) last else it }
        }

    /** The others this phone is in, and has only the name of. */
    val alsoIn: List<KnownTrip> get() = known.filter { one -> trips.none { it.code == one.code } }

    /** What time it is for the server, and so on every phone. */
    private val serverClock: Instant get() = clock.plusMillis(ahead)

    /** The moment it is over. Before there was a last day that was when it was deleted. */
    private fun endOf(of: Trip): Instant? = InstantSerializer.parseIso8601(of.endsAt ?: of.expiresAt)

    /** By the server's clock, so it is the same moment on every phone. */
    private fun hasEnded(of: Trip): Boolean = of.over || endOf(of)?.let { serverClock >= it } == true
    fun hasEnded(of: KnownTrip): Boolean = of.endsAt?.let(InstantSerializer::parseIso8601)?.let { serverClock >= it } == true

    /** While the trip is asked how it is by now, its old end says nothing. */
    fun isOver(of: Trip): Boolean = of.over || (!(waking && of.code == trip?.code) && hasEnded(of))

    /** The open trip is over: nobody is on the map, and nobody can be. */
    val over: Boolean get() = trip?.let(::isOver) == true

    /** Until it is over. One without a last day goes with its day, but never while this phone is on its map. */
    private fun goesOn(of: Trip): Boolean {
        if (isOver(of)) return false
        val day = of.sharedPlan?.plan
        return of.lastDay != null || day == null || (of.code == trip?.code && (wanted || stuck)) || !DayPlanning.hasPassed(day, clockAt(day, clock, of))
    }

    /**
     * The trip this phone is in, for the strip over the three steps: also after Odyssey was closed, and
     * between two of its days, until it is over. Then it is the one before that, if that goes on.
     */
    val running: KnownTrip?
        get() {
            val told = listOfNotNull(trip, resting)
            val last = told.firstOrNull(::goesOn) ?: return known.firstOrNull { one -> !hasEnded(one) && told.none { it.code == one.code } }
            return KnownTrip(last.code, last.name)
        }

    /** Until when that is so, as far as it is known now. */
    private fun stripEnd(of: Trip): String =
        of.sharedPlan?.plan?.takeIf { of.lastDay == null }?.let { DayPlanning.endOf(it, zoneOf(it, of)) }?.toString() ?: of.endsAt ?: of.expiresAt

    /** The others see where this person is, or will again with the next signal. The strip says so on every step. */
    val isOnMap: Boolean get() = stuck || (wanted && (reached || you?.position != null))

    /** That trip, when this person started it: the day being planned is its day. */
    val hosted: Trip? get() = listOfNotNull(trip, resting).firstOrNull(::goesOn)?.takeIf { it.youAreHost }

    /** This person's trip that was over at most a week ago, when a day on [date] makes it go on, with the same people. */
    fun goesOnWith(date: String): Trip? = (trip ?: resting)?.takeIf { known ->
        val last = known.lastDay
        known.youAreHost && isOver(known) && last != null && date > last && !DayPlanning.isLongAfter(date, last) &&
            endOf(known)?.let { serverClock <= it.plusMillis(GOES_ON_WITHIN_MS) } == true
    }

    /**
     * What the switch shows is what the server says, not what this app would like: "You're on the
     * map" only while its last answer has the position in it, and is not so old that it no longer has.
     * And only while this app sends one: an older position that nobody renews is not where they are.
     */
    val switchState: SwitchState
        get() = when {
            stuck -> SwitchState.Stuck
            you?.position != null && !isLost ->
                if (wanted || switching) SwitchState.On else if (blocked) SwitchState.Blocked else SwitchState.Old
            wanted -> if (reached) SwitchState.Paused else SwitchState.Waiting
            blocked -> SwitchState.Blocked
            else -> SwitchState.Off
        }

    /** Until when the others see that older position: "4:26 PM", by this phone's clock. Never after the end of the trip. */
    val seenUntil: String?
        get() {
            val until = you?.position?.let { InstantSerializer.parseIso8601(it.at) }?.plusMillis(LOST_AFTER_MS) ?: return null
            val end = trip?.let(::endOf)
            return WallClock.of(if (end != null && end < until) end else until, deviceZone()).clockText(timeFormat())
        }

    /** The day the group sees. */
    val plan: TripPlan? get() = trip?.sharedPlan?.plan

    /** The day's own clock; else the trip's; else there is only this phone's. */
    private fun zoneOf(plan: TripPlan, of: Trip?): ZoneId = zoneOrNull(plan.timeZone) ?: zoneOrNull(of?.timeZone) ?: deviceZone()
    private fun clockAt(plan: TripPlan, moment: Instant, of: Trip? = trip) = WallClock.of(moment, zoneOf(plan, of))

    /** The stop the group is at, or due at next, by the clock at its place. Null = no plan, or all of it is over. */
    val nextIndex: Int? by derivedStateOf { plan?.let { DayPlanning.nextStopIndex(it, clockAt(it, clock)) } }
    val cardIndex: Int? get() = picked?.takeIf { plan?.stops?.getOrNull(it) != null } ?: nextIndex

    /** By the clock alone: looking back at one of its stops does not bring the day back. */
    val dayDone: Boolean get() = plan != null && nextIndex == null

    /** The day on the trip is done, and it is not the last one. */
    val awaitsNextDay: Boolean
        get() {
            val last = trip?.lastDay ?: return false
            val day = plan ?: return false
            return !over && dayDone && (day.date ?: clockAt(day, clock).dateKey) < last
        }

    /** The host is asked for a day: there is none yet, or the one there is is done and not the last. */
    val asksForDay: Boolean get() = trip?.youAreHost == true && !over && (plan == null || awaitsNextDay)

    /** What the next day is planned for: 10 AM on the day after this one, by the clock there. Null = that has passed. */
    val nextDayStart: WallClock?
        get() {
            val day = plan?.takeIf { awaitsNextDay } ?: return null
            val there = clockAt(day, clock)
            return WallClock.at(CalendarDay.adding(1, day.date ?: there.dateKey), 10 * 60).takeUnless { it.hasPassed(there) }
        }

    /** "These are the times there. It's 11 PM there now.", for whoever's phone shows another time than the clocks at the place. */
    val timesThere: String?
        get() {
            val day = plan?.takeIf { day -> !over && day.stops.any { !it.arrive.isNullOrEmpty() } } ?: return null
            val there = clockAt(day, serverClock)
            if (there == WallClock.of(serverClock, deviceZone())) return null
            return "These are the times there. It's ${there.clockText(timeFormat())} there now."
        }

    /** The days a trip with this day on it can end on. Which one is today is asked on the clock of the trip. */
    fun lastDays(day: TripPlan?, timeZone: String? = day?.timeZone): ClosedRange<String> =
        DayPlanning.lastDays(day, WallClock.of(now().plusMillis(ahead), zoneOrNull(timeZone) ?: deviceZone()))

    val mode: TravelMode get() = ownMode ?: travelMode()

    val stopRows: List<SharedStopRow>
        get() = plan?.stops.orEmpty().mapIndexed { index, stop ->
            SharedStopRow(
                stop = stop,
                index = index,
                time = stop.arrive?.takeIf { it.isNotEmpty() }?.let { Format.clock(it, timeFormat()) },
                state = SharedStopRow.State.of(index, nextIndex),
                directions = Format.directionsUrl(MapPlace(stop.coordinate), mode),
                shown = index == cardIndex,
            )
        }

    val card: TripCard?
        get() {
            val index = cardIndex ?: return null
            val stop = plan?.stops?.getOrNull(index) ?: return null
            val way = route?.takeIf { it.stop.index == index && routedTo == index }
            val far = way != null && (way.estimated || way.minutes > FAR_MINUTES)
            return TripCard(
                stop = stop,
                index = index,
                number = index + 1,
                isNext = index == nextIndex,
                time = timeAt(stop, isOver = SharedStopRow.State.of(index, nextIndex) == SharedStopRow.State.Done),
                way = way?.let {
                    if (far) "You're about ${Format.roughDistance(it.distanceMeters, units().distanceUnit)} away." else "${Format.travel(it.minutes, mode)} for you."
                },
                far = far,
                // From another country neither on foot nor by car is the answer: Google Maps knows the flights.
                directions = Format.directionsUrl(MapPlace(stop.coordinate), mode.takeUnless { far }),
            )
        }

    private fun timeAt(stop: TripStop, isOver: Boolean): String? {
        if (stop.arrive.isNullOrEmpty() || stop.depart.isNullOrEmpty()) return null
        // Without the day, somebody would set out for tomorrow's stop now.
        val day = plan?.let { shared -> shared.date?.takeIf { it != clockAt(shared, clock).dateKey } }
        return "The group ${if (isOver) "was" else "is"} there ${day?.let { "${CalendarDay.text(it)}, " } ?: ""}${Format.clockRange(stop.arrive, stop.depart, timeFormat())}."
    }

    /** The host, and whoever put it there. Anybody else would be taking something from the group. */
    val canTakeOff: Boolean
        get() {
            val open = trip ?: return false
            val shared = open.sharedPlan ?: return false
            return open.youAreHost || shared.setBy == open.you?.displayName
        }

    /** The host reads the reports, so there is nobody to report them to: the way is to write to us. */
    fun canReport(member: TripMember): Boolean = trip?.youAreHost == false && !member.isHost && !member.isYou

    /** Whoever may take it off does that instead. */
    val canReportDay: Boolean get() = trip?.youAreHost == false && plan != null && !canTakeOff && !over

    private val hereNow: Coordinate? get() = latest?.at ?: here()

    /**
     * The line to draw: this member's own way there. The trip's plan is a loop from whoever made it,
     * and its roads would be a path they are not on. When the router returned no geometry, a straight
     * line from them to the stop is the honest fallback.
     */
    val routePath: List<Coordinate>?
        get() {
            val from = hereNow ?: return null
            val current = route?.takeIf { it.stop.index == cardIndex } ?: return null
            val road = current.encodedPolyline?.let { Polyline.decode(it) } ?: emptyList()
            return if (road.size > 1) road else listOf(from, Coordinate(current.stop.lat, current.stop.lng))
        }

    // endregion

    // region What went wrong, and news

    private fun isEnded(error: Exception) = (error as? ApiError)?.code == "trip_ended"

    /** The pass opens nothing any more: the trip is gone, or this person is no longer in it. */
    private fun isOut(error: Exception) = (error as? ApiError)?.code.let { it == "trip_not_found" || it == "not_a_member" }

    /** The pass is good and the trip goes on, but they are not in it. With a 401 it is the pass that is bad. */
    private fun isRemoved(error: Exception) = error is ApiError && error.code == "not_a_member" && error.status == 404

    /** That the trip is gone, or over, is news and not a failed request, whatever was asked. False = it is something else. */
    private fun isNews(error: Exception, code: String): Boolean {
        when {
            isEnded(error) -> noteEnded(code)
            isOut(error) -> noteGone(code, isRemoved(error))
            (error as? ApiError)?.code == "trip_over" -> if (trip?.code == code) scope.launch(start = CoroutineStart.UNDISPATCHED) { atTheEnd() }
            else -> return false
        }
        return true
    }

    /** What failed by itself, in the background, does not talk over a message about something else. */
    private fun fail(error: Exception, about: Trouble.About, code: String? = trip?.code, again: suspend () -> Unit) {
        val present = trouble
        if (about != Trouble.About.Action && present != null && present.about != about) return
        trouble = Trouble(describeError(error), about, code, again.takeIf { canRetry(error) })
    }

    /** It works again, so the message about it can go. Any other message stays. */
    private fun works(about: Trouble.About) {
        if (trouble?.about == about) trouble = null
    }

    /** "Try again" on the message. */
    suspend fun retry() {
        val last = trouble ?: return
        trouble = null
        // Another trip than the one it was said of may be open by now.
        if (last.code == null || last.code == trip?.code) last.again?.invoke()
    }

    fun dismissError() {
        trouble = null
    }

    /** News, on the app's one message strip. */
    private fun say(text: String) = tell(Message(text, seconds = MESSAGE_SECONDS))

    /** What was pressed on the strip. What went wrong with it is said there too, unless the trip's own screen says it. */
    private fun onStrip(held: Seat, run: suspend () -> Unit) {
        if (busy) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            run()
            val wrong = trouble?.takeIf { it.about == Trouble.About.Action && !isOnScreen } ?: return@launch
            trouble = null
            val retry = wrong.again?.let { again -> { onStrip(held, again) } }
            tell(Message(wrong.message, retry = retry, seconds = if (retry == null) MESSAGE_SECONDS else null, holds = { isFree(held) }))
        }
    }

    /** That trip is still the open one, and nothing is being done to it. */
    private fun isFree(held: Seat): Boolean = seat === held && !busy

    /**
     * Everything the person asks for goes through here. [again] is the whole of it, with what they
     * gave the first time; [code] is the trip it is about. Null means it did not happen, and that
     * whatever there was to say about it has been said. [opening] = which trip opened it belongs to:
     * nobody waits for it any more once another one has been opened.
     */
    private suspend fun <T : Any> attempt(again: suspend () -> Unit, code: String? = null, opening: Int? = null, run: suspend () -> T): T? {
        val asker = person
        fun isWaitedFor() = asker == person && (opening == null || opening == openSeq)
        busy = true
        trouble = null
        try {
            return run().takeIf { isWaitedFor() }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!isWaitedFor()) return null
            if (code != null && isNews(error, code)) return null
            // The client has let go of a sign-in the server no longer takes, so the screen does too.
            if (!api.isSignedIn) account = null
            // About a trip they have gone on from: with another one open nobody would know what it means.
            val aboutOpen = code.takeIf { opening == null }
            if (aboutOpen == null || aboutOpen == trip?.code) fail(error, Trouble.About.Action, aboutOpen, again)
            return null
        } finally {
            if (isWaitedFor()) busy = false
        }
    }

    /** What [run] answers; null when the trip is gone or this person is out of it. */
    private suspend fun <T : Any> unlessOut(run: suspend () -> T): T? = try {
        run()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        if (!isOut(error)) throw error
        null
    }

    /**
     * Every answer that carries the trip comes through here, whatever was asked, so a plan that was
     * changed or taken off is noticed no matter which request heard of it first. [asOf] is what
     * [changes] was when it was asked. [mine] = it is what this person just did, so it is no news:
     * [said] is what there is to say about it.
     */
    private fun show(answer: TripAnswer, held: Seat, asOf: Int = changes, mine: Boolean = false, said: Said? = null) {
        keepPass(answer, held)
        // Closed or signed out meanwhile, or another trip is open by now.
        if (seat !== held) return
        // Asked before something we have changed since, before the end, or before Odyssey went to sleep.
        if (asOf != changes) return
        val before = trip
        val wasOnMap = isOnMap || you?.position != null
        val woke = unheard && !away
        if (woke) {
            unheard = false
            waking = false
        }
        trip = answer.trip
        heard(answer.trip)
        // The host may have made it shorter: the end is not only a matter of the clock.
        val ended = over
        if (ended) {
            if (before?.over != true) countNothingBefore()
            takeEveryoneOff()
        } else {
            watchEnd()
        }
        val offNews = if (woke && !ended) goOnSharing(before) else null
        keepOpened()
        val next = answer.trip

        // They have read that they are off, and the host had made it longer in the last moment.
        if (held.toldOff) {
            held.toldOff = false
            if (!ended && (you?.sharing == true || you?.position != null)) scope.launch(start = CoroutineStart.UNDISPATCHED) { withdraw(held) }
        }

        if (you?.position == null) {
            // Sharing is on and the others have lost you all the same: it is looking again.
            if (sharing) awaitingFix = true
            // It has gone by itself, or on another device: there is nothing left to take off.
            held.stuck = false
        }

        if (before != null && !mine) {
            for (member in next.members) {
                if (!member.isYou && before.members.none { it.id == member.id }) say("${member.displayName} joined the trip.")
            }
        }

        // The plan changed under us: the old route goes to the wrong place, or to no place at all.
        val day = next.sharedPlan
        val changed = day?.setAt != before?.sharedPlan?.setAt
        if (changed) {
            picked = null
            dropRoute()
        }
        if (before != null) {
            val dayNews = when {
                mine -> said?.text
                !changed -> null
                day == null -> "The day was taken off the trip."
                day.plan.date != null && day.plan.date != before.sharedPlan?.plan?.date -> "${day.setBy} added a new day."
                else -> "${day.setBy} changed the day."
            }
            val lastDayNews = next.lastDay?.takeIf { it != before.lastDay }?.let { "The last day is now ${CalendarDay.text(it)}." }
            val news = listOfNotNull(offNews, dayNews, lastDayNews).joinToString(" ")
            // Gone as soon as it is pressed.
            if (said?.undo != null || said?.action != null) tell(Message(news, undo = said.undo, action = said.action, seconds = UNDO_SECONDS, holds = { isFree(held) }))
            else if (news.isNotEmpty()) say(news)
        }
        if (ended && wasOnMap && !isOnScreen) say(OFF_AT_THE_END)
        tellReports(next)
        keepRoute()
    }

    /** What was reported, and never by whom. For the host, on any screen, until it has been looked at. */
    private fun tellReports(of: Trip) {
        if (!of.youAreHost) return
        fun tellOf(id: String?, name: String, reasons: (Trip) -> List<String>) {
            // All of them are noted, not only the first new one.
            if (reasons(of).filter { toldReports.add("${of.code} $id $it") }.isEmpty()) return
            val look = Message.Action("Look") { lookInto(of.code, id) }
            tell(Message("Somebody reported $name.", action = look, holds = { tripOf(of.code)?.let(reasons).orEmpty().isNotEmpty() }))
        }
        tellOf(null, "the day") { it.sharedPlan?.reports.orEmpty() }
        for (member in of.members) tellOf(member.id, member.displayName) { trip -> trip.members.firstOrNull { it.id == member.id }?.reports.orEmpty() }
    }

    /** A new pass is kept however late it comes, but not for a trip that this phone has left, or somebody who signed out. */
    private fun keepPass(answer: TripAnswer, held: Seat) {
        val pass = answer.tripToken ?: return
        if (seat !== held && passes.pass(held.code) != held.pass) return
        held.pass = pass
        passes.setPass(pass, held.code)
    }

    /** The trip is over, or Odyssey goes to sleep: no answer to what was asked until now is about what comes after. */
    private fun countNothingBefore() {
        changes += 1
        breaks += 1
    }

    private fun heard(from: Trip) {
        clock = now()
        heardAt = clock
        learnTime(from)
    }

    private fun learnTime(from: Trip?) {
        from?.now?.let(InstantSerializer::parseIso8601)?.let { ahead = it.toEpochMilli() - now().toEpochMilli() }
    }

    // endregion

    // region Account

    suspend fun signIn(provider: String, idToken: String, name: String? = null) {
        attempt(again = { signIn(provider, idToken, name) }) {
            val signedIn = api.signIn(provider, idToken, name)
            account = signedIn
            loadMyTrips()
        }
    }

    private var restoring: Job? = null
    private var accountAsked: Deferred<Result<Unit>>? = null

    /**
     * Picks up a session kept from before, quietly: a failure just means signed out. What is known is
     * not asked for again. It opens no trip and shares nothing.
     */
    suspend fun restore() {
        clock = now()
        if (left == null) left = leftTrips.left()
        // Nobody gets back into a trip that is over.
        if (left?.let(::hasEnded) == true) remember(null)
        val running = restoring?.takeIf { it.isActive } ?: scope.launch(start = CoroutineStart.UNDISPATCHED) {
            coroutineScope {
                launch { loadProviders() }
                launch { loadResting() }
                loadAccount()
            }
        }.also { restoring = it }
        running.join()
    }

    /** The Menu lists the trips of the account: asked for again each time it opens, so that none is older than what is on screen. */
    suspend fun menuOpened() {
        val known = account != null
        restore()
        if (known) loadMyTrips()
    }

    /** The first thing after the app was started: what this phone remembers, without what is over. */
    fun begin() {
        clock = now()
        for ((code, pass) in passes.all()) if (TripPass.expiry(pass)?.let { it <= clock } == true) passes.setPass(null, code)
        known = passes.opened()
        val there = known.filter { passes.pass(it.code) != null }
        // The Menu leads to the last one until it is deleted, unless there is one that goes on.
        keep(there.filterNot(::hasEnded).ifEmpty { there.take(1) })
    }

    /** The trip to come back to, beside the open one. */
    private val remembered: String?
        get() = known.filter { it.code != trip?.code }.let { all -> all.firstOrNull { !hasEnded(it) } ?: all.firstOrNull().takeIf { trip == null } }?.code

    /**
     * Whether the trip to come back to still goes on, and which day it has: looked at once each time Odyssey
     * comes on screen, quietly, and without opening it.
     */
    private suspend fun loadResting() {
        val code = remembered ?: return
        val held = passes.pass(code) ?: return
        if (restingAsked) return
        restingAsked = true
        val asker = person
        val since = breaks
        fun isWaitedFor() = asker == person && remembered == code
        try {
            val found = api.trip(code, held)
            if (!isWaitedFor()) return
            found.tripToken?.let { passes.setPass(it, code) }
            // Asked before Odyssey went to sleep: it is asked again when it is back.
            if (since != breaks) return
            learnTime(found.trip)
            resting = found.trip
            myTrips = myTrips.map { if (it.code == code) found.trip else it }
            keepOpened()
            tellReports(found.trip)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Not reachable: its name is known, and opening it asks again.
            if (isEnded(error) || isOut(error)) {
                if (isWaitedFor()) forgetTrip(code)
            } else if (since == breaks) {
                restingAsked = false
            }
        }
    }

    /**
     * The provider list comes with an anonymous session. A launch that starts signed in never asks
     * for one by itself, so it is asked for here: otherwise signing out would find the list empty and
     * the screen would say that signing in is not set up on this deployment.
     */
    private suspend fun loadProviders() {
        if (providersKnown) return
        try {
            providers = api.loadSignInProviders()
            providersKnown = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The API cannot be reached: nothing known for now, which is the honest answer.
        }
    }

    private suspend fun loadAccount() {
        if (account != null) return
        try {
            knowAccount()
            if (account != null) loadMyTrips()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Not reachable. Still signed in as far as anyone knows; the next question asks again.
        }
    }

    /**
     * Who is signed in, asked once however many need to know. Throws only when it could not be asked:
     * a sign-in that has run out is an answer, and the answer is nobody.
     */
    private suspend fun knowAccount() {
        if (!api.isSignedIn || account != null) return
        val asked = accountAsked?.takeIf { it.isActive } ?: person.let { asker ->
            scope.async(start = CoroutineStart.UNDISPATCHED) {
                try {
                    val me = api.me()
                    if (asker == person) account = me
                    Result.success(Unit)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    if (canRetry(error)) Result.failure(error) else Result.success(Unit)
                }
            }.also { accountAsked = it }
        }
        asked.await().getOrThrow()
    }

    /**
     * Signing out hands this phone to whoever is next, so nothing that opens a trip stays on it: not
     * the open trip, and not a pass that would let them see everyone in it, or end it. Nor does the
     * day that was being put together.
     */
    fun signOut() {
        // Every trip this phone has a pass to, whatever its switch says: also one that was not opened again since
        // Odyssey was closed, and one they went on from. The others may still see where this phone was last.
        val seats = (listOfNotNull(seat) + others + passes.all().map { (code, pass) -> Seat(code, pass) }).distinctBy { it.code }
        forgetPerson()
        forgetDay()
        // Off the map while the pass is still in hand. If it does not get through, the position goes
        // by itself in a few minutes, as it does for an app that was closed.
        for (held in seats) {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    takeOffMap(held)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // As above.
                }
            }
        }
        // The buttons are about to be shown again: take what the client knows by now.
        providers = api.signInProviders
    }

    /**
     * The passes go along: a trip joined before signing in is known only to this phone, and the server takes
     * the person out of it in the same step. Everything goes, or nothing does.
     */
    suspend fun deleteAccount() {
        attempt(again = ::deleteAccount) {
            val signedIn = api.isSignedIn
            try {
                api.deleteAccount(passes.all().values.toList())
            } catch (error: ApiError) {
                // There is no such account any more: an earlier try got through, and its answer was lost.
                if (!signedIn || error.code != "sign_in_required") throw error
            }
        } ?: return
        forgetPerson()
        forgetDay()
    }

    private fun forgetPerson() {
        person += 1
        openSeq += 1
        api.signOut()
        account = null
        myTrips = emptyList()
        close()
        others.clear()
        takeOffOthers()
        passes.clear()
        known = emptyList()
        resting = null
        remember(null)
        opening = false
        busy = false
        trouble = null
        joining = null
        dead = false
        ownMode = null
        toldReports.clear()
    }

    private suspend fun loadMyTrips() {
        val asker = person
        val since = breaks
        listSeq += 1
        val seq = listSeq
        val mine = try {
            api.myTrips()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Not reachable: the list there is is the best there is. Signed out: nothing to list.
            if (api.isSignedIn) return
            emptyList()
        }
        if (asker != person || seq != listSeq) return
        myTrips = mine
        if (since != breaks) return
        learnTime(mine.firstOrNull())
        // Asked for just now, so it is newer than what was found when Odyssey was opened.
        resting = resting?.let { old -> mine.firstOrNull { it.code == old.code } ?: old }
        keepOpened()
    }

    // endregion

    // region Hosting and joining

    /** One without a day yet, and only for today. */
    suspend fun create(name: String) {
        create(name, lastDays(null).start, null, again = { create(name) })
    }

    /** The place in it. Null = it could not be started. */
    private suspend fun create(name: String, lastDay: String, timeZone: String?, again: suspend () -> Unit): Seat? {
        val since = breaks
        val seq = openSeq
        val created = attempt(again) { api.createTrip(name, lastDay, timeZone ?: deviceZone().id) } ?: return null
        // Another one was opened meanwhile. That one stays, and this one is in the Menu.
        if (seq == openSeq) adopt(created.trip, created.tripToken, since) else passes.setPass(created.tripToken, created.trip.code)
        val held = seat?.takeIf { it.code == created.trip.code } ?: Seat(created.trip.code, created.tripToken)
        loadMyTrips()
        return held
    }

    /**
     * Opening a share link, or one of the trips in the menu.
     *
     * Whoever is in it already goes straight in: with the pass this phone holds, or because they
     * started it. Everybody else sees the invitation, but only once it is known to lead somewhere:
     * nobody types a name for a trip that is over, and none is asked for because a request failed.
     */
    suspend fun open(code: String) {
        // From one invite to the next the way back is still the same.
        if (!viewing || isOnScreen) overTrip = isOnScreen
        page = code
        openSeq += 1
        val seq = openSeq
        joining = null
        dead = false
        ended = false
        endedByHost = false
        removed = false
        if (trip?.code == code) {
            opening = false
            busy = false
            return refresh()
        }
        opening = true
        try {
            enter(code, seq)
        } finally {
            if (seq == openSeq) opening = false
        }
    }

    private enum class Looked { Mine, Open, Dead }

    private suspend fun enter(code: String, seq: Int) {
        val again: suspend () -> Unit = { open(code) }
        val existing = passes.pass(code)

        if (existing != null) {
            // Over, or not reachable: said, and nothing to be invited to.
            val since = breaks
            val answer = attempt(again, code, seq) { listOfNotNull(unlessOut { api.trip(code, existing) }) } ?: return
            val opened = answer.firstOrNull()
            if (opened != null) return adopt(opened.trip, opened.tripToken ?: existing, since)
            forgetPass(code)
        }

        // Who this is comes first: the host does not get invited to their own trip, and a name that
        // is known is filled in.
        val looked = attempt(again, code, seq) {
            knowAccount()
            if (account != null && myTrips.isEmpty()) loadMyTrips()
            when {
                account != null && myTrips.any { it.code == code } -> Looked.Mine
                api.tripIsOpen(code) -> Looked.Open
                else -> Looked.Dead
            }
        }
        when (looked) {
            Looked.Mine -> join(code, inviteName)
            Looked.Open -> joining = code
            Looked.Dead -> noteGone(code)
            null -> {}
        }
    }

    /** False = no name was given. */
    suspend fun join(code: String, displayName: String): Boolean {
        val name = displayName.trim()
        if (name.isEmpty()) {
            trouble = Trouble("Type a name first. A nickname is fine.", Trouble.About.Action)
            return false
        }
        val asker = person
        val since = breaks
        val answer = attempt(again = { join(code, name) }, code, openSeq) {
            // They are in it, also when they have gone on to another trip meanwhile.
            listOfNotNull(unlessOut { api.joinTrip(code, name) }?.also { if (asker == person) passes.setPass(it.tripToken, code) })
        } ?: return true
        joining = null
        val joined = answer.firstOrNull()
        // Gone: it ended while they were typing.
        if (joined == null) noteGone(code) else adopt(joined.trip, joined.tripToken, since)
        return true
    }

    /**
     * That trip is the first to come back to: by the strip while it goes on, and by the Menu until it is deleted.
     * The ones before it stay until they are over.
     */
    private fun keepOpened() {
        val last = trip ?: resting ?: return
        fun name(of: Trip) = KnownTrip(of.code, of.name, stripEnd(of))
        val before = known.filter { it.code != last.code }.map { one -> resting?.takeIf { it.code == one.code }?.let(::name) ?: one }
        keep(listOf(name(last)) + before.filterNot(::hasEnded))
    }

    private fun keep(next: List<KnownTrip>) {
        if (next == known) return
        known = next
        passes.rememberOpened(next)
    }

    /** [since] is what [breaks] was when it was asked for. */
    private fun adopt(next: Trip, tripToken: String, since: Int) {
        val before = listOfNotNull(trip, resting).firstOrNull { it.code != next.code && goesOn(it) }
        // Sharing was turned on for the people in the other trip, not for these.
        if (next.code != trip?.code) {
            leaveBehind(next.code)
            // What went wrong there is not about this one.
            if (trouble?.code != null) trouble = null
            wanted = false
            stopWatching()
            reached = false
            picked = null
        }
        dead = false
        dropRoute()
        // Back in one they are still being taken off: that goes on, and its switch says so.
        val held = seat?.takeIf { it.code == next.code } ?: others.firstOrNull { it.code == next.code } ?: Seat(next.code, tripToken)
        others -= held
        held.leaving = null
        held.pass = tripToken
        if (next.you?.position == null) held.stuck = false
        // Odyssey was asleep in between: this is how it was before that.
        val isNow = since == breaks && !away
        unheard = !isNow
        waking = !isNow
        trip = next
        resting = before?.withNobodyOnTheMap()
        seat = held
        if (viewing) page = next.code
        if (isNow) {
            heard(next)
        } else {
            clock = now()
            heardAt = Instant.EPOCH
        }
        passes.setPass(tripToken, next.code)
        if (over) takeEveryoneOff()
        keepOpened()
        if (next.code == left?.code) remember(null)
        startRefreshing()
        takeOffOthers()
        if (!isNow && !away) scope.launch(start = CoroutineStart.UNDISPATCHED) { wake() }
        // Opening somebody else's trip, the first question is "where am I supposed to be?", so it is
        // answered without waiting for a refresh or a tap.
        keepRoute()
        tellReports(next)
    }

    /**
     * Whoever goes on to the trip [code] is taken off the map of the one before, also of those that were not opened
     * again since Odyssey was closed. When nobody could be asked whether they are on it, they are taken to be.
     */
    private fun leaveBehind(code: String) {
        val open = seat
        val seats = if (open != null) listOf(open) else known.mapNotNull { last -> passes.pass(last.code)?.let { Seat(last.code, it) } }
        for (held in seats) {
            if (held.code == code || others.any { it.code == held.code }) continue
            val from = (trip ?: resting)?.takeIf { it.code == held.code }
            val me = from?.you
            val seen = from == null || wanted || held.stuck || held.toldOff || held.switching || held.sending?.isActive == true || me?.sharing == true || me?.position != null
            if (!seen) continue
            if (isOnMap || me?.position != null) held.leaving = from?.name
            others += held
        }
    }

    suspend fun leave() {
        val open = trip ?: return
        val held = seat ?: return
        val me = open.you?.displayName ?: inviteName
        // Still in it as long as the server has not heard: closing the trip here and dropping the
        // pass would leave them on everyone's map with nothing to leave by.
        attempt(again = ::leave, open.code) {
            unlessOut { api.leaveTrip(open.code, held.pass) }
            true
        } ?: return
        val wasOver = isOver(open) || over
        forgetPass(open.code)
        close()
        // Nobody can join a trip that is over, so there is no way back to promise.
        if (wasOver) return say("You left the trip.")
        // Remembered so leaving is reversible from the app rather than only from whoever still has
        // the link. The row and the position are gone from the server either way.
        remember(KnownTrip(open.code, open.name, open.endsAt ?: open.expiresAt))
        val again = Message.Action("Join again") { scope.launch(start = CoroutineStart.UNDISPATCHED) { rejoin(me) } }
        tell(Message("You left the trip. The same link lets you back in.", action = again, holds = { left?.code == open.code }))
    }

    /**
     * Back into a trip this phone left. A fresh join: the old row and position went when they left,
     * so this is a new membership under the same name.
     */
    suspend fun rejoin(displayName: String) {
        val code = left?.code ?: return
        join(code, displayName)
        if (trip?.code != code) return
        remember(null)
        page = code
        keepRoute()
    }

    private fun remember(next: KnownTrip?) {
        left = next
        leftTrips.remember(next)
    }

    suspend fun end() {
        val held = seat ?: return
        attempt(again = ::end, held.code) {
            unlessOut { api.endTrip(held.code, held.pass) }
            true
        } ?: return
        forgetTrip(held.code)
        say("The trip has ended for everyone.")
        loadMyTrips()
    }

    /**
     * Starts a trip around a day: the thing most people want after planning one. Created and filled
     * in one step rather than making someone start a trip, find it, and come back for the plan. True
     * = the trip is there, and its screen is up.
     */
    suspend fun createAround(name: String, title: String, day: TripPlan, lastDay: String = lastDays(day).start): Boolean {
        val held = create(name, lastDay, day.timeZone, again = { createAround(name, title, day, lastDay) }) ?: return false
        // Its screen shows the day, so nothing has to be said about it.
        putDay(title, day, held, said = null)
        if (seat !== held) return true
        page = held.code
        keepRoute()
        return true
    }

    /** The host moves the end of the trip, in either direction, also when it is over already. */
    suspend fun changeLastDay(lastDay: String) {
        if (lastDay != trip?.lastDay) moveLastDay(lastDay, seat ?: return)
    }

    private suspend fun moveLastDay(lastDay: String, held: Seat, said: Said? = null) {
        val zone = tripOf(held.code)?.let { it.timeZone ?: it.sharedPlan?.plan?.timeZone } ?: deviceZone().id
        change(held, said, again = { moveLastDay(lastDay, held, said) }) { api.changeLastDay(it.code, it.pass, lastDay, zone) }
    }

    /**
     * Puts the day on the trip [code]. One plan per trip: adding another replaces it, which is the same
     * thing the API does, so the screen never has to reconcile two.
     */
    suspend fun sharePlan(title: String, day: TripPlan, code: String? = trip?.code ?: opened?.code) {
        val held = takeUp(code ?: return, again = { sharePlan(title, day, code) }) ?: return
        putDay(title, day, held, saidOf(day, held))
    }

    /** To the trip it is meant for, whichever is open by now. False = it did not work. */
    private suspend fun putDay(title: String, day: TripPlan, held: Seat, said: Said?, again: suspend () -> Unit = { putDay(title, day, held, said) }): Boolean {
        // Its clock is what "today" and the end of the trip are read by, so there is always one. One that is not
        // known never takes the place of the trip's.
        val sent = day.copy(timeZone = day.timeZone ?: tripOf(held.code)?.timeZone ?: deviceZone().id)
        return change(held, said, again) { api.sharePlan(it.code, it.pass, title, sent) }
    }

    /** As the server told it last, whether it is open or not. */
    private fun tripOf(code: String): Trip? = (listOfNotNull(trip, resting) + myTrips).firstOrNull { it.code == code }

    /**
     * The group sees one day at a time, and nobody else has the one that goes: so it is said which one that was, and
     * it can be put back. One that is over is in nobody's way.
     */
    private fun saidOf(day: TripPlan, held: Seat): Said {
        val before = trip.takeIf { seat === held }
        val old = before?.sharedPlan ?: return Said(SEEN_NOW)
        val there = clockAt(old.plan, clock)
        val from = old.plan.date ?: there.dateKey
        val to = day.date ?: from
        if (to == from || DayPlanning.nextStopIndex(old.plan, there) == null) return Said(SEEN_NOW)
        return Said("The group sees ${CalendarDay.text(to)} now, instead of ${CalendarDay.text(from)}.") {
            // This day has moved the end of the trip, and nobody has moved it since.
            val lastDay = before.lastDay?.takeIf { it < to && trip?.lastDay == to && before.youAreHost }
            onStrip(held) { putBack(old, lastDay, held, Said("The group sees ${CalendarDay.text(from)} again.")) }
        }
    }

    /**
     * With its [lastDay], if there is one to put back: the trip must not go on longer because of a day that was taken
     * back. That is one thing to the person, so it is [said] once, when all of it is done.
     */
    private suspend fun putBack(old: SharedPlan, lastDay: String?, held: Seat, said: Said) {
        if (putDay(old.title, old.plan, held, said.takeIf { lastDay == null }, again = { putBack(old, lastDay, held, said) }) && lastDay != null) moveLastDay(lastDay, held, said)
    }

    /**
     * The place in that trip. The one that was open before Odyssey was closed is open again; its screen stays away.
     * But another one that is on screen, or was opened meanwhile, stays there: then what is asked for is done without.
     */
    private suspend fun takeUp(code: String, again: suspend () -> Unit): Seat? {
        seat?.takeIf { it.code == code }?.let { return it }
        val pass = passes.pass(code) ?: return null
        val seq = openSeq
        if (!viewing) {
            val since = breaks
            val answer = attempt(again, code, seq) { listOfNotNull(unlessOut { api.trip(code, pass) }) }
            if (seq == openSeq) {
                val found = (answer ?: return null).firstOrNull()
                if (found == null) noteGone(code) else adopt(found.trip, found.tripToken ?: pass, since)
                return seat?.takeIf { it.code == code }
            }
        }
        return others.firstOrNull { it.code == code } ?: Seat(code, pass)
    }

    suspend fun unsharePlan() {
        change(seat ?: return, Said("The day was taken off the trip."), again = ::unsharePlan) { api.unsharePlan(it.code, it.pass) }
    }

    /** To the person who started the trip. Null = the day on it. False = it did not get there. */
    suspend fun report(member: TripMember?, reason: ReportReason): Boolean {
        val held = seat ?: return false
        val block = member?.takeUnless { it.blocked }?.let { Message.Action("Block ${it.displayName}") { onStrip(held) { setBlocked(it, true) } } }
        val said = Said("${host?.displayName ?: "Whoever started the trip"} sees this now.", block)
        return change(held, said, again = { report(member, reason) }) { api.report(it.code, it.pass, member?.id, reason) }
    }

    /** The host has looked at it, and everything is fine. Null = the day. */
    suspend fun dismissReports(member: TripMember?): Boolean =
        change(seat ?: return false, said = null, again = { dismissReports(member) }) { api.dismissReports(it.code, it.pass, member?.id) }

    suspend fun setBlocked(member: TripMember, blocked: Boolean): Boolean {
        val said = if (blocked) "You and ${member.displayName} don't see each other on the map any more." else "You and ${member.displayName} see each other on the map again."
        return change(seat ?: return false, Said(said), again = { setBlocked(member, blocked) }) { api.setBlocked(it.code, it.pass, member.id, blocked) }
    }

    /** The host only. The link lets nobody new in after that ([inviteOpen]). */
    suspend fun removeMember(member: TripMember): Boolean =
        change(seat ?: return false, Said("${member.displayName} is out of the trip."), again = { removeMember(member) }) { api.removeMember(it.code, it.pass, member.id) }

    suspend fun openInvite(): Boolean =
        change(seat ?: return false, Said("The link lets people in again."), again = { openInvite() }) { api.openInvite(it.code, it.pass) }

    /** Something the person changes in a trip, as a rule the open one. The answer is the trip as it is now. False = it did not work. */
    private suspend fun change(held: Seat, said: Said?, again: suspend () -> Unit, ask: suspend (Seat) -> TripAnswer): Boolean {
        val since = breaks
        val changed = attempt(again, held.code) { ask(held) } ?: return false
        took(changed, held, since, mine = true, said = said)
        return true
    }

    /** The answer to something this person did. Asked before the trip was over, or before Odyssey was asleep, it does not say how it is now. */
    private suspend fun took(answer: TripAnswer, held: Seat, since: Int, mine: Boolean = false, said: Said? = null) {
        changes += 1
        if (since == breaks) return show(answer, held, mine = mine, said = said)
        keepPass(answer, held)
        if (!away) look(mine, said)
    }

    // endregion

    // region The way to the group

    /** Tapping a stop makes it the one in the card; tapping the next one follows the clock again. */
    suspend fun showStop(index: Int) {
        if (plan?.stops?.getOrNull(index) == null) return
        picked = index.takeIf { it != nextIndex }
        askRoute()
    }

    /** "Go by car" / "Go on foot": this person's way only. */
    @JvmName("chooseMode")
    suspend fun setMode(next: TravelMode) {
        if (next == mode) return
        ownMode = next
        dropRoute()
        askRoute()
    }

    /**
     * Asks again when the answer on screen is about another stop than the card (the group has moved
     * on), or about somewhere this person no longer is. Called often, asks seldom: each is paid for, and
     * says where this person is. So only while somebody looks at it.
     */
    fun keepRoute() {
        if (!isOnScreen || over || unheard) return
        val from = hereNow ?: return
        val to = cardIndex ?: return
        val before = routedFrom
        if (routing || (before != null && routedTo == to && Ground.meters(before, from) < NEW_ROUTE_METERS)) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) { askRoute() }
    }

    private suspend fun askRoute() {
        val held = seat ?: return
        val from = hereNow
        val to = cardIndex
        val day = plan
        // Nowhere to route from, or to. Not an error: the phone simply has not said where it is yet,
        // or the group has no plan, or has done it. Back from sleep, [show] asks once the trip has answered.
        if (from == null || to == null || day == null || over || unheard) return dropRoute()

        routeSeq += 1
        val seq = routeSeq
        val since = breaks
        routedFrom = from
        routedTo = to
        routing = true
        try {
            // The stop is always named: the way has to be the way to the one in the card.
            val next = api.memberRoute(held.code, held.pass, from, mode, clockAt(day, now()).localTimeString, to)
            if (seq != routeSeq) return
            route = next
            works(Trouble.About.Route)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (seq != routeSeq || since != breaks) return
            when {
                isNews(error, held.code) -> {}
                // Taken off a moment ago, and we have not heard yet. Nothing went wrong.
                (error as? ApiError)?.code == "no_shared_plan" -> {
                    dropRoute()
                    refresh()
                }
                // A route that failed is not worth throwing someone out of a trip for; the stops are
                // still on the map and the next attempt is a tap away.
                else -> fail(error, Trouble.About.Route, again = ::askRoute)
            }
        } finally {
            if (seq == routeSeq) routing = false
        }
    }

    /** There is nothing to go to any more, so neither is there a way to it, or a complaint about it. */
    private fun dropRoute() {
        routeSeq += 1
        route = null
        routedFrom = null
        routedTo = null
        routing = false
        works(Trouble.About.Route)
    }

    // endregion

    // region The map

    /**
     * Everyone who is on it, the stops, and this person's own way to the one in the card. Null = no
     * trip is open, or there is nothing in it to show.
     */
    val mapScene: MapScene?
        get() {
            val open = trip ?: return null
            val stops = stopRows.map { row ->
                ScenePin(
                    id = "stop-${row.index}", at = row.stop.coordinate, label = row.number.toString(), name = row.stop.name, status = "Stop ${row.number}",
                    rank = when {
                        row.shown -> PinRank.Open
                        row.state == SharedStopRow.State.Done -> PinRank.Other
                        else -> PinRank.Picked
                    },
                    picked = row.state != SharedStopRow.State.Done,
                    closed = false,
                )
            }
            val people = pins.filterNot { it.isYou }.mapNotNull { member -> member.position?.let { ScenePerson(member.id, member.displayName, it.coordinate) } }
            val marks = listOfNotNull((hereNow ?: pins.firstOrNull { it.isYou }?.position?.coordinate)?.let { SceneMark("You", it) })
            // Somebody still in another country would make a dot of the group's day. "Show everyone" shows them.
            fun isNear(at: Coordinate) = stops.isEmpty() || stops.any { Ground.meters(it.at, at) <= Reach.FAR_METERS }
            return MapScene(
                step = "trip ${open.code} ${open.sharedPlan?.setAt}",
                fit = stops.map { it.at } + (people.map { it.at } + marks.map { it.at }).filter(::isNear),
                focus = cardIndex?.takeIf { picked != null }?.let { "stop-$it" },
                pins = stops,
                people = people,
                marks = marks,
                path = routePath,
            ).takeIf { it.fit.isNotEmpty() }
        }

    // endregion

    // region The trip's screen, and the end of a trip

    /** Leaves the trip's screen only: the trip goes on, everyone stays on the map, and so do you. */
    fun leaveView() {
        // What is still being opened is not waited for any more.
        openSeq += 1
        opening = false
        busy = false
        page = null
        joining = null
        dead = false
        trouble = null
    }

    /** One step back: from an invite to the trip whose screen it came over, else to the three steps. */
    fun back() {
        val under = trip?.code?.takeIf { overTrip && !isOnScreen }
        leaveView()
        page = under ?: return
        keepRoute()
    }

    /** There is no trip here any more: after leaving or ending it, or because it is gone. */
    private fun close() {
        wanted = false
        stopWatching()
        stopRefreshing()
        dropRoute()
        if (trouble?.code != null) trouble = null
        trip = null
        seat = null
        unheard = false
        waking = false
        picked = null
        reached = false
        blocked = false
    }

    /** A trip that is gone is forgotten: no pass, no line in the menu, no "join again". */
    private fun forgetTrip(code: String) {
        forgetPass(code)
        if (left?.code == code) remember(null)
        myTrips = myTrips.filter { it.code != code }
        others.removeAll { it.code == code }
        if (trip?.code == code) close()
    }

    private fun forgetPass(code: String) {
        passes.setPass(null, code)
        if (resting?.code == code) resting = null
        keep(known.filter { it.code != code })
    }

    /** The trip was deleted while we were in it, or since we last looked. */
    private fun noteEnded(code: String) {
        val wasOpen = trip?.code == code
        // Of one that was over, or that nothing is known of, nobody can say that it was the host.
        val byHost = tripOf(code)?.let { !isOver(it) } == true
        forgetTrip(code)
        // Its screen has nothing else to show, and on that of another trip nobody would know what the message
        // means; anywhere else the message is enough.
        if (page == code) dead = true
        if (page == null || page == code) {
            ended = true
            endedByHost = byHost
            removed = false
            trouble = null
        }
        if (wasOpen || page == null) tell(Message(if (byHost) "The host ended this trip." else "This trip has ended."))
    }

    /** The link leads nowhere any more, and nobody can say why; or the trip [goesOnWithoutThem]. */
    private fun noteGone(code: String, goesOnWithoutThem: Boolean = false) {
        val wasOpen = trip?.code == code
        forgetTrip(code)
        if (page != null && page != code) return
        if (page == code) dead = true
        else if (goesOnWithoutThem) tell(Message("You're not in the group trip any more."))
        else say("Your group trip is over.")
        // For whoever was in it a moment ago it is no invite that does not work.
        ended = wasOpen
        endedByHost = false
        removed = goesOnWithoutThem
    }

    /**
     * The end this phone remembers has come, but the server has said nothing since Odyssey was asleep, or for five
     * minutes, and the host may have made the trip longer. Until it answers nothing is sent and nobody is shown, and
     * only its answer ([show]) turns off what was turned on here, or goes on with it.
     */
    private fun waitForWord() {
        unheard = true
        stopWatching()
        dropRoute()
        works(Trouble.About.Position)
    }

    /** The moment has come: by the server's clock, or because it says so itself. Nobody has to be asked for this. */
    private suspend fun atTheEnd() {
        val open = trip ?: return
        val wasOnMap = isOnMap || you?.position != null
        countNothingBefore()
        trip = open.copy(over = true)
        takeEveryoneOff()
        keepOpened()
        if (wasOnMap && !isOnScreen) say(OFF_AT_THE_END)
        // The host may have made it longer a moment ago. That puts nobody back on the map, and whoever the
        // others still see there is taken off: they have just read that they are.
        if (wasOnMap) seat?.toldOff = true
        refresh()
    }

    /** Nobody is on the map of a trip that is over, and nothing more is sent. */
    private fun takeEveryoneOff() {
        wanted = false
        reached = false
        seat?.stuck = false
        stopWatching()
        dropRoute()
        works(Trouble.About.Position)
        endTimer?.cancel()
        endTimer = null
        trip = trip?.withNobodyOnTheMap()?.copy(over = true)
    }

    private fun Trip.withNobodyOnTheMap() = copy(members = members.map { it.copy(sharing = false, position = null) })

    /** To the moment. Should the phone sleep through it, [tick] sees it, and so does every position before it is sent. */
    private fun watchEnd() {
        endTimer?.cancel()
        endTimer = null
        val end = trip?.takeUnless { away || isOver(it) }?.let(::endOf) ?: return
        endTimer = scope.launch {
            delay(end.toEpochMilli() - now().toEpochMilli() - ahead)
            endTimer = null
            tick()
        }
    }

    // endregion

    // region Sharing where you are

    fun startSharing() {
        val held = seat ?: return
        if (watch != null || over) return
        trouble = null
        wanted = true
        held.starts += 1
        blocked = false
        held.stuck = false
        reached = false
        startWatching()
    }

    /**
     * The first answer since Odyssey was asleep, and the trip goes on: so does what the person turned on, and
     * never anything else. The switch may have been on before the app was closed, or on another phone; that is
     * not this one's to start again. Nor is one that the end of the trip turned off, when the host had it go on
     * after that. Then this is what to say about it.
     */
    private fun goOnSharing(before: Trip?): String? {
        // With a watch, they have turned it on since they are back.
        if (!wanted || watch != null) return null
        val hadEnded = before?.let(::hasEnded) == true
        // While this phone's own switch-off is under way, that is what the server says, and not what was pressed last.
        if (you?.sharing != true && (hadEnded || (reached && !switching))) {
            wanted = false
            reached = false
            return OFF_MEANWHILE.takeIf { hadEnded }
        }
        startWatching()
        return null
    }

    private fun startWatching() {
        if (away) return
        sharing = true
        awaitingFix = true
        var refused = false

        val started = watcher.watch(
            onFix = { at, accuracy ->
                latest = Fix(at, accuracy)
                // Send the first one at once rather than waiting out the interval: the point of
                // turning this on is appearing on the map, and five seconds of nothing reads as broken.
                if (awaitingFix) scope.launch(start = CoroutineStart.UNDISPATCHED) { flush() }
                keepRoute()
            },
            onError = { error ->
                if (error is LocationError.Unavailable) {
                    // "Cannot tell right now". The watch carries on, but the last fix is no longer one
                    // to keep sending as though it were current.
                    latest = null
                } else {
                    // Refused, or a phone without a location. Nothing more will come, so say which.
                    refused = true
                    if (error is LocationError.Denied) blocked = true else trouble = Trouble(LOCATION_NOT_SUPPORTED, Trouble.About.Position, trip?.code)
                    scope.launch(start = CoroutineStart.UNDISPATCHED) { withdraw() }
                }
            },
        )
        // It can say so before that call returns. There is nothing to wait for then, and a handle kept
        // here would make the next press do nothing.
        if (refused) return started.stop()
        watch = started

        // Sent on a timer rather than on every fix: a phone can report many times a second, and the
        // map does not move meaningfully between them.
        pingTimer = every(PING_INTERVAL_MS) { flush() }

        // While the phone is still asking, nothing runs out: [permissionChanged] starts it.
        if (permission() == PermissionState.Granted) startDeadline()
    }

    /**
     * Permission granted with no position forthcoming is silent by design, so it needs its own
     * deadline: otherwise the switch lies.
     */
    private fun startDeadline() {
        if (fixDeadline != null) return
        fixDeadline = scope.launch {
            delay(FIRST_FIX_DEADLINE_MS)
            fixDeadline = null
            // With a position in hand it is the connection that is in the way, and [flush] says so. It
            // was on before: that is "no signal", which the switch says, and it keeps looking.
            if (!awaitingFix || latest != null || reached) return@launch
            trouble = Trouble(NO_POSITION_IN_TIME, Trouble.About.Position, trip?.code) { startSharing() }
            // "Nobody sees you" has to be so: an older position may still be on everyone's map.
            if (you?.position != null) {
                withdraw()
            } else {
                wanted = false
                stopWatching()
            }
        }
    }

    /** The phone was asked, or somebody changed it in its settings. */
    fun permissionChanged(state: PermissionState) {
        if (state != PermissionState.Denied) blocked = false
        if (state == PermissionState.Granted && sharing && awaitingFix && latest == null) startDeadline()
    }

    private suspend fun flush() {
        // When the trip is over by now, this stops the watch, and there is no position left to send.
        tick()
        val held = seat ?: return
        // Turned on by hand before the trip has answered since Odyssey was asleep: that comes first.
        if (unheard && latest != null) {
            val error = look()
            if (unheard) {
                if (error != null && sharing) fail(error, Trouble.About.Position, again = ::flush)
                return
            }
        }
        val position = latest ?: return
        if (seat !== held || held.sending?.isActive == true) return
        val next = scope.launch(start = CoroutineStart.UNDISPATCHED) { send(held, position) }
        held.sending = next
        next.join()
    }

    private suspend fun send(held: Seat, position: Fix) {
        val asOf = changes
        val since = breaks
        val start = held.starts
        try {
            val answer = api.putPosition(held.code, held.pass, position.at.lat, position.at.lng, position.accuracy)
            show(answer, held, asOf)
            // Another trip is open by now, this one was over in between, or Odyssey was asleep.
            if (seat !== held || since != breaks) return
            changes += 1
            // Turned off, refused or hidden while this was on its way: what is said now is about that. Turned on
            // again since, it is one from before, and about to be taken off.
            if (!sharing || start != held.starts) return
            works(Trouble.About.Position)
            reached = true
            awaitingFix = false
            clearDeadline()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (seat !== held || since != breaks) return
            if (!isNews(error, held.code) && sharing) fail(error, Trouble.About.Position, again = ::flush)
        }
    }

    private fun clearDeadline() {
        fixDeadline?.cancel()
        fixDeadline = null
    }

    /** Withdrawing consent: the position is erased on the server, not merely no longer sent. */
    suspend fun stopSharing() {
        trouble = null
        withdraw()
    }

    /** Off the map of the open trip, or of one they went on from. */
    private suspend fun withdraw(held: Seat? = seat) {
        if (held === seat) {
            wanted = false
            reached = false
            stopWatching()
        }
        if (held == null || held.switching) return
        fun isOpen() = seat === held
        held.switching = true
        try {
            do {
                val before = held.starts
                val since = breaks
                val answer = takeOffMap(held)
                held.stuck = false
                if (isOpen()) took(answer, held, since) else keepPass(answer, held)
                // Turned on and off again meanwhile: a position may have been sent after this one was taken off.
            } while (before != held.starts && !(isOpen() && wanted))
            isOff(held)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            when {
                // Said by the switch itself, and tried again with the next look at the trip. Unless they
                // have turned it on again meanwhile, or are not in it any more.
                isOpen() -> if (!isNews(error, held.code)) held.stuck = !wanted
                // Signed out meanwhile.
                held !in others -> {}
                // Gone, and every position with it.
                isEnded(error) || isOut(error) -> {
                    isOff(held)
                    forgetTrip(held.code)
                }
                else -> held.stuck = true
            }
        } finally {
            held.switching = false
            // Turned on again meanwhile: what the others saw before that is gone, or about to go.
            if (isOpen() && wanted) reached = false
        }
    }

    /** Off the map of a trip they went on from, and now it is true: so now it is said. */
    private fun isOff(held: Seat) {
        if (!others.remove(held)) return
        held.leaving?.let { say("You're off the map of $it.") }
        held.leaving = null
    }

    /** Off the maps of the trips they went on from: now, and every few seconds until it has worked. */
    private fun takeOffOthers() {
        othersTimer?.cancel()
        othersTimer = null
        if (others.isEmpty() || away) return
        fun takeOff() = others.toList().forEach { scope.launch(start = CoroutineStart.UNDISPATCHED) { withdraw(it) } }
        othersTimer = every(REFRESH_INTERVAL_MS) { if (others.isEmpty()) takeOffOthers() else takeOff() }
        takeOff()
    }

    private suspend fun takeOffMap(held: Seat): TripAnswer {
        // A position still on its way would arrive after the erasing and put them back.
        held.sending?.join()
        return api.stopSharing(held.code, held.pass)
    }

    /**
     * Stops the phone reporting, without touching what the server holds. Hiding or closing the app is
     * not the same as withdrawing consent, and the position we already sent ages out by itself within
     * a few minutes.
     */
    fun stopWatching() {
        watch?.stop()
        watch = null
        latest = null
        sharing = false
        awaitingFix = false
        clearDeadline()
        pingTimer?.cancel()
        pingTimer = null
    }

    // endregion

    // region Seeing everyone else

    private fun every(milliseconds: Long, work: suspend () -> Unit): Job = scope.launch {
        while (true) {
            delay(milliseconds)
            // On its own, so that a slow answer holds up nothing and stopping the timer cancels none.
            scope.launch(start = CoroutineStart.UNDISPATCHED) { work() }
        }
    }

    private fun startRefreshing() {
        stopRefreshing()
        if (away) return
        // No immediate call: whoever starts this has just been told, or asks by themselves.
        refreshTimer = every(REFRESH_INTERVAL_MS) {
            tick()
            if (isWatched) refresh()
        }
        watchEnd()
    }

    /**
     * A trip that is over is looked at until it has answered once, when Odyssey is back on screen. Every few
     * seconds only while its own screen is up, or while there is a position to take off the map.
     */
    private val isWatched: Boolean get() = isOnScreen || stuck || unheard || trip?.let(::goesOn) == true

    private fun stopRefreshing() {
        refreshTimer?.cancel()
        refreshTimer = null
        endTimer?.cancel()
        endTimer = null
    }

    /** Off screen nobody looks, so nobody asks either, and nobody is told where this phone is. */
    fun offScreen() {
        away = true
        countNothingBefore()
        unheard = trip != null
        waking = trip != null
        // The trip opened last is looked at again at every return, also when an old question still hangs.
        restingAsked = false
        restoring = null
        stopWatching()
        stopRefreshing()
        takeOffOthers()
    }

    /**
     * Asks at once how the trip is by now, and only then goes on with what was turned on here ([goOnSharing]).
     * It can have ended meanwhile, by the clock or because the host made it shorter, and then not one more
     * position goes out. Or the host made it longer, and its old end is none.
     */
    suspend fun backOnScreen() {
        away = false
        takeOffOthers()
        tick()
        if (trip == null) return
        startRefreshing()
        wake()
    }

    private suspend fun wake() {
        val since = breaks
        refresh()
        // Asleep again meanwhile, or it is over.
        if (since != breaks) return
        waking = false
        // No answer yet: it is asked for again every few seconds, on every screen.
        if (unheard) tick()
    }

    /** The clock moves on, also while no trip is open: one that is over by now is not a running trip. */
    fun tick() {
        clock = now()
        val open = trip
        if (open != null && !open.over && !away && isOver(open)) {
            if (unheard || isLost) waitForWord() else scope.launch(start = CoroutineStart.UNDISPATCHED) { atTheEnd() }
        }
        keepOpened()
    }

    suspend fun refresh() {
        clock = now()
        if (stuck) withdraw() else look()
    }

    /** The trip as it is now. Null = it answered; else why it did not. */
    private suspend fun look(mine: Boolean = false, said: Said? = null): Exception? {
        val held = seat ?: return null
        val asOf = changes
        try {
            show(api.trip(held.code, held.pass), held, asOf, mine, said)
            // Whatever the message on screen is about, it is not this: a refresh that works says
            // nothing about a location that is blocked or a plan that could not be shared.
            return null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Only a trip that is genuinely gone closes the view. Everything else (a blip, a cold
            // start, a 500) is transient, and the next look in five seconds will sort it out. Closing
            // on any failure meant one bad request threw someone out of a live trip and deleted the
            // pass that would have let them back in without rejoining.
            if (seat === held) isNews(error, held.code)
            return error
        }
    }

    // endregion

    companion object {
        /** How often we send our own position, and how often we ask where everyone else is. */
        const val PING_INTERVAL_MS = 5_000L
        const val REFRESH_INTERVAL_MS = 5_000L

        /**
         * How long to wait for a first fix before giving up, once it is allowed. Permission can be
         * granted and still produce no position: a phone indoors, or an emulator with no location
         * set. Without a deadline the switch would sit there claiming to share.
         */
        const val FIRST_FIX_DEADLINE_MS = 20_000L

        /** The server shows a position for this long after it was sent. */
        const val LOST_AFTER_MS = 5 * 60_000L

        /** The way to the group is measured again once the person is this far from where it was measured. */
        private const val NEW_ROUTE_METERS = 100.0
        private const val MESSAGE_SECONDS = 6

        /** Long enough to read which day took the place of which, and to take it back; or to block who was reported. */
        private const val UNDO_SECONDS = 12

        /** Longer than this, a time says less than how far away somebody is. */
        private const val FAR_MINUTES = 180

        /** So long after it was over, a trip is offered for another day. */
        private const val GOES_ON_WITHIN_MS = 7 * 86_400_000L

        private const val SEEN_NOW = "The group sees this day now."
        private const val OFF_AT_THE_END = "The trip is over, so you're off the map."

        /** It goes on again by now. */
        private const val OFF_MEANWHILE = "The trip was over, so you're off the map."

        // Each says what happened and what to do about it. None of them is a fault in Odyssey.
        private const val LOCATION_NOT_SUPPORTED = "This device cannot give Odyssey a position, so nobody sees you."
        private const val NO_POSITION_IN_TIME =
            "I couldn't find where you are, so nobody sees you. Check that location is switched on for this device, then try again."
    }
}
