package com.eugenebednik.odyssey.core

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.ceil
import kotlin.math.sign
import kotlin.properties.ReadWriteProperty
import kotlin.random.Random
import kotlin.reflect.KProperty
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield

/**
 * The app's state machine: Say it, Pick places, Your day. Free of Android, so it can be tested
 * directly. OdysseyKit's PlannerModel and the website's planner.ts are the same machine, with the
 * same names and the same test cases.
 *
 * Two rules hold everywhere. Nothing a person has (a list, their picks, a day) is taken away before
 * what replaces it is there. And an answer that comes late, to a question nobody is asking any
 * more, is dropped.
 *
 * All of it runs on the main thread. The events return at once and start what they need in [scope],
 * which should live as long as the model does.
 */
class PlannerModel(
    private val api: OdysseyApi,
    private val location: LocationProviding,
    private val preferences: PreferencesStoring,
    private val dayStore: DayStore,
    private val scope: CoroutineScope,
    /** Continuous fixes, so the person's own pin follows them. */
    private val watcher: LocationWatching? = null,
    private val now: () -> Instant = Instant::now,
    private val deviceZone: () -> ZoneId = ZoneId::systemDefault,
    private val locale: Locale = Locale.getDefault(),
    /** The phone's own 12- or 24-hour switch, which its language does not tell. */
    private val defaultTimeFormat: TimeFormat = TimeFormat.default(locale),
    random: Random = Random.Default,
) {
    val trail = MemoryTrail()

    /** Which launch this is: an entry of another one has nothing to show. */
    private val run = random.nextInt(1, 1_000_000)

    // region State

    /** False until [start]: what is kept on the phone has not been looked at yet. */
    var ready: Boolean by mutableStateOf(false)
        private set
    var screen: Screen by watched(Screen.Say)
        private set
    var sheet: Sheet? by mutableStateOf(null)
        private set

    var place: LocationResult? by watched(null)
        private set
    var placeSource: PlaceSource by mutableStateOf(PlaceSource.Device)
        private set

    /** The place's time zone. Null = not known (yet): the phone's clock stands in. */
    var zone: String? by watched(null)
        private set
    var locating: Locating by mutableStateOf(Locating.No)
        private set
    var locationBlocked: Boolean by mutableStateOf(false)
        private set
    var permission: PermissionState? by mutableStateOf(null)
        private set

    /** Several places with the name that was typed. */
    var choices: List<LocationResult>? by mutableStateOf(null)
        private set
    var placeError: PlaceError? by mutableStateOf(null)
        private set
    var placeBusy: Boolean by mutableStateOf(false)
        private set

    /** What was typed as a place. */
    var typed: String by mutableStateOf("")
        private set

    /** Said before a place was known. */
    var pendingWords: String? by watched(null)
        private set

    /** A far place, waiting for yes or no. */
    var pendingPlace: LocationResult? by mutableStateOf(null)
        private set
    private var pendingSource = PlaceSource.Typed

    /** Where the phone is right now. The place itself never moves with it. */
    var here: Coordinate? by mutableStateOf(null)
        private set

    var `when`: When by watched(When.Now)
        private set
    var reach: Reach by watched(Reach.Default)
        private set

    /** How to get around on the day; null = as in "How far". */
    var dayMode: TravelMode? by watched(null)
        private set

    var searches: List<Search> by watched(emptyList())
        private set

    /** The one on screen, -1 = none. */
    var n: Int by watched(-1)
        private set

    /** The last words said. In memory only. */
    private var lastWords: String by mutableStateOf("")

    /** Whole places, in the order they were added. */
    var picks: List<Venue> by watched(emptyList())
        private set
    var openVenueId: String? by mutableStateOf(null)
        private set
    var editStopId: String? by mutableStateOf(null)
        private set

    var day: Day? by watched(null)
        private set

    /** Taps on the day that the server has not answered yet. */
    var draft: Draft? by mutableStateOf(null)
        private set
    var dayWork: DayWork by watched(DayWork.None)
        private set
    var dayError: ApiFailure? by mutableStateOf(null)
        private set

    /** The trip this person hosts, and the day its group sees; null = they host none. Set by the app from [TripModel]. */
    var groupPlan: GroupPlan? by mutableStateOf(null)

    var message: Message? by mutableStateOf(null)
        private set

    /** For the screen reader. */
    var announcement: String by mutableStateOf("")
        private set

    /** A search or a plan is taking its time. */
    var slow: Boolean by mutableStateOf(false)
        private set

    /** The last link, and the day it was made for. */
    private var link: Pair<DayPlan, DayLink>? = null
    var linking: Boolean by mutableStateOf(false)
        private set
    var exporting: Boolean by mutableStateOf(false)
        private set

    /** For the phone's share menu. Call [handedOver] once it has been given to it. */
    var handOver: HandOver? by mutableStateOf(null)
        private set
    private var kept: StoredDay? by mutableStateOf(null)

    var context: ContextResponse? by mutableStateOf(null)
        private set
    var units: UnitSystem by mutableStateOf(UnitSystem.Metric)
        private set
    var timeFormat: TimeFormat by mutableStateOf(TimeFormat.H24)
        private set
    var temperatureUnit: TemperatureUnit by mutableStateOf(TemperatureUnit.Celsius)
        private set
    private var clock: Instant by mutableStateOf(Instant.EPOCH)

    /** Advances each second while somebody waits for "try again". */
    private var countdown: Instant by mutableStateOf(Instant.EPOCH)

    /** The list was last put in order for this time. It does not shuffle under somebody's finger as the clock moves on. */
    private var orderAt: WallClock by mutableStateOf(WallClock.at("1970-01-01"))

    // endregion

    // region Bookkeeping: what is under way, and what it may still change

    /** Something asked for that somebody can stop. What comes after [stop] changes nothing. */
    private class Request {
        var stopped = false
            private set
        private var job: Job? = null

        fun run(scope: CoroutineScope, work: suspend () -> Unit) {
            job = scope.launch(start = CoroutineStart.UNDISPATCHED) { work() }
        }

        fun stop() {
            stopped = true
            job?.cancel()
        }
    }

    private var lastSearchId = 0
    private var placeSeq = 0
    private var contextSeq = 0
    private var locateRequest: Request? = null
    private var searchRequest: Request? = null
    private var planRequest: Request? = null

    /** Asked for on the day itself, rather than from the list. */
    private var planFromDay = true
    private var editRequest: Request? = null

    /** The day and the picks before the first tap that is not answered yet. */
    private class Before(val day: Day?, val picks: List<Venue>)

    private var editBase: Before? = null
    private var placeRequest: Request? = null
    private var fixTimer: Job? = null
    private var slowTimer: Job? = null
    private var messageTimer: Job? = null
    private var countdownTimer: Job? = null
    private var watch: LocationWatch? = null
    private var keeping: Job? = null

    /** Which row and which stop were open. */
    private var lastRow: String? = null
    private var lastStop: String? = null

    private fun after(milliseconds: Long, work: () -> Unit): Job = scope.launch {
        delay(milliseconds)
        work()
    }

    /** State whose change is a reason to look at what is kept on the phone. */
    private fun <T> watched(initial: T) = object : ReadWriteProperty<PlannerModel, T> {
        private var value by mutableStateOf(initial)

        override fun getValue(thisRef: PlannerModel, property: KProperty<*>): T = value

        override fun setValue(thisRef: PlannerModel, property: KProperty<*>, value: T) {
            if (this.value == value) return
            this.value = value
            thisRef.keepSoon()
        }
    }

    // endregion

    // region Derived: the clock at the place

    val localNow: WallClock by derivedStateOf { WallClock.of(clock, zoneOrNull(zone) ?: deviceZone()) }
    val today: String get() = localNow.dateKey

    /** The time it is all about. */
    val chosen: WallClock get() = (`when` as? When.At)?.local ?: localNow

    /** The clocks there and here disagree. Two zones that read the same (Lisbon, London) do not count. */
    val zoneDiffers: Boolean get() = localNow != WallClock.of(clock, deviceZone())

    private fun show(hhmm: String) = Format.clock(hhmm, timeFormat)

    // endregion

    // region Derived: the place in words

    /** "SoHo"; null while it has no name. */
    val placeName: String? get() = place?.shortName

    /** The Where cell. */
    val whereText: String get() = if (place == null) "" else placeName ?: "Near you"

    /** The end of a sentence: "near SoHo", "near you". */
    val nearText: String get() = placeName?.let { "near $it" } ?: "near you"
    val whenCell: WhenCell get() = WhenCell(Format.whenText((`when` as? When.At)?.local, localNow, timeFormat), planned = `when` is When.At)
    val howFarText: String get() = reach.text
    val mode: TravelMode get() = dayMode ?: reach.mode

    // endregion

    // region Derived: lists

    val current: Search? get() = searches.getOrNull(n)

    private fun isNear(at: Coordinate) = picks.isEmpty() || picks.minOf { Ground.meters(it.location, at) } <= Reach.FAR_METERS

    /** The list to read: the newest that found something, at or before the one on screen. */
    val shown: Search?
        get() {
            val found = searches.take(n + 1).lastOrNull { it.state == Search.State.Ok } ?: return null
            // A list from another part of the world is no stand-in while this one is being looked for.
            return found.takeIf { place?.let { Ground.meters(found.place.coordinate, it.coordinate) <= Reach.FAR_METERS } == true }
        }

    /** The place is still being found for words already said. */
    private val findingOnTheWay: Boolean get() = screen == Screen.Pick && current == null && pendingWords != null
    val searching: Boolean get() = current?.state == Search.State.Busy || findingOnTheWay

    /** The words in the field above the list. */
    val wordsOnScreen: String get() = current?.words ?: pendingWords ?: ""

    /** What the field of "Say it" starts with. */
    val fieldWords: String get() = if (picks.isEmpty()) lastWords else ""
    val ideas: List<String> get() = IDEAS.filterNot { sameWords(it, wordsOnScreen) }

    private val sortedVenues: List<Venue> by derivedStateOf { shown?.let { HoursLogic.sorted(it.venues, orderAt) } ?: emptyList() }

    /** Picked, but not in the list on screen. */
    val earlierPicks: List<Venue> get() = picks.filter { pick -> shown?.venues?.any { it.id == pick.id } != true }

    private fun isPicked(id: String) = picks.any { it.id == id }
    private fun statusNow(venue: Venue) = HoursLogic.status(venue.hours, chosen)

    private fun rowOf(venue: Venue, number: Int, from: Search?): PlaceRow {
        val status = statusNow(venue)
        val way = from?.reach ?: reach
        val start = (from?.place ?: place)?.coordinate
        val straight = start?.let { Ground.meters(it, venue.location) } ?: venue.distanceMeters
        val routed = from?.travel?.get(venue.id)
        return PlaceRow(
            venue = venue,
            number = number,
            status = status,
            statusText = status.text(today, timeFormat),
            way = Format.travel(routed?.minutes ?: way.estimatedMinutes(straight), way.mode),
            distance = Format.distance(routed?.distanceMeters ?: straight, units.distanceUnit),
            rating = Format.rating(venue),
            picked = isPicked(venue.id),
            canAdd = status.kind != StatusKind.Closed,
            open = venue.id == openVenueId,
            directions = Format.directionsUrl(
                MapPlace(venue.location, venue.id), way.mode, start?.takeIf { placeSource == PlaceSource.Typed }?.let { MapPlace(it) },
            ),
        )
    }

    val rows: List<PlaceRow> by derivedStateOf { shown.let { list -> sortedVenues.mapIndexed { i, venue -> rowOf(venue, i + 1, list) } } }
    val earlierRows: List<PlaceRow> by derivedStateOf {
        earlierPicks.mapIndexed { i, venue ->
            rowOf(venue, i + 1, searches.firstOrNull { list -> list.place == place && list.venues.any { it.id == venue.id } })
        }
    }

    /** Under the heading of the list, when the hours are not about right now or right here. */
    val pickNote: PickNote?
        get() {
            (`when` as? When.At)?.let { return PickNote("Hours are for ${Format.whenInSentence(it.local, localNow, timeFormat)}.", null) }
            return if (zoneDiffers) PickNote("It's ${show(localNow.clockText)} there now. Planning ahead?", "Choose a day") else null
        }

    // endregion

    // region Derived: the day

    private fun basisNow(at: Coordinate) = Basis(at, `when`, mode, picks.map { it.id }.sorted(), zone)

    /** Something it was made for is different now. A clock that moves on is not. */
    val dayChanged: Boolean
        get() {
            val basis = day?.basis ?: return false
            val now = basisNow(place?.coordinate ?: return false)
            val ids = draft?.order?.sorted() ?: basis.ids
            return basis.place != now.place || basis.mode != now.mode || ids != now.ids || basis.`when` != now.`when` ||
                // "Now" was read by the wrong clock. A zone that arrives late and reads the same changes nothing.
                (now.`when` == When.Now && WallClock.of(clock, zoneOrNull(basis.zone) ?: deviceZone()) != localNow)
        }
    val canPlan: Boolean get() = place != null && (picks.size >= MIN_STOPS || (day != null && picks.isNotEmpty()))
    val weatherLine: String? get() = if (chosen.dateKey == today) Format.weather(context, temperatureUnit, timeFormat) else null
    val canEdit: Boolean get() = day != null && dayWork != DayWork.Making && !dayChanged

    /** The number of the stop to go to, from 1. Null = all of them are over. */
    val nextStop: Int? get() = day?.let { DayPlanning.nextStopIndex(it.response.date, it.response.stops, localNow) }?.plus(1)

    /** The place a day starts from, by its latest name. */
    val dayPlace: LocationResult?
        get() {
            val of = day ?: return null
            return place?.takeIf { it.coordinate == of.basis.place } ?: of.place
        }

    /** Made for now, not started, and "Leave" is well over. It never moves by itself. */
    val startLate: Boolean
        get() {
            val of = day ?: return false
            return of.basis.`when` == When.Now && !of.started && dayWork == DayWork.None &&
                DayPlanning.minutesInto(of.response.date, localNow) > minutesOf(of.response.startTime) + LATE_MINUTES
        }

    /** The stops as they were tapped, with the times the server last gave: it alone reckons times. */
    val stopRows: List<StopRow> by derivedStateOf { workOutStopRows() }

    private fun workOutStopRows(): List<StopRow> {
        val of = day ?: return emptyList()
        val start = MapPlace((dayPlace ?: return emptyList()).coordinate)
        val response = of.response
        val taps = draft
        val byId = response.stops.associateBy { it.id }
        val times = response.stops.map { it.id }.zip(DayPlanning.timeline(response.stops)).toMap()
        val order = taps?.order ?: response.stops.map { it.id }
        fun changedStay(id: String) = taps != null && taps.dwell[id] != of.dwell[id]
        val firstChange = if (taps == null) -1 else order.indices.indexOfFirst { order[it] != response.stops.getOrNull(it)?.id || changedStay(order[it]) }

        return order.mapIndexedNotNull { i, id ->
            val stop = byId[id] ?: return@mapIndexedNotNull null
            val venue = picks.firstOrNull { it.id == id }
            val previous = order.getOrNull(i - 1)?.let(byId::get)
            val leg = DayPlanning.legBetween(response, previous?.id, id)
            val at = statusAt(venue, response.date, times[id]?.arrive ?: 0)
            // Any change before it moves its times. A shorter day (the last stop taken out) moves none.
            val dim = firstChange in 0..i
            val stay = if (changedStay(id)) taps?.dwell?.get(id) ?: stop.dwellMinutes else stop.dwellMinutes
            val warning = stop.warning.takeUnless { dim }
            StopRow(
                stop = stop,
                number = i + 1,
                leg = leg?.let { textOf(it, response.mode) },
                time = Format.clockRange(stop.arrive, stop.depart, timeFormat),
                dim = dim,
                stay = stay,
                stayText = "${Format.minutes(stay)} here${openText(at)}",
                // Cut short because the place closes: a longer wish would change nothing.
                canStayLonger = stay < STAY_MAX && (changedStay(id) || stop.dwellMinutes >= stop.intendedMinutes),
                canStayShorter = stay > STAY_MIN,
                canGoEarlier = i > 0,
                canGoLater = i < order.lastIndex,
                warning = warning,
                warningFix = when {
                    warning == null -> null
                    i > 0 && helpsToGoFirst(venue, response, at) -> StopRow.Fix.GoFirst
                    else -> StopRow.Fix.Remove
                },
                open = id == editStopId,
                directions = Format.directionsUrl(MapPlace(stop.location, id), response.mode, previous?.let { MapPlace(it.location, it.id) } ?: start),
            )
        }
    }

    private fun textOf(leg: DayPlanning.Leg, mode: TravelMode) =
        StopRow.LegText(leg.minutes, leg.meters, "${Format.travel(leg.minutes, mode)}, ${Format.distance(leg.meters, units.distanceUnit)}")

    private fun statusAt(venue: Venue?, date: String, minutes: Int): PlaceStatus? =
        venue?.let { HoursLogic.status(it.hours, WallClock.at(date, minutes)) }

    private fun openText(status: PlaceStatus?): String = when (status?.kind) {
        null, StatusKind.Closed, StatusKind.Later -> ""
        StatusKind.Unknown -> ", hours unknown"
        StatusKind.Open, StatusKind.Soon -> status.closes?.let { ", open until ${show(it)}" } ?: ", open 24 hours"
    }

    /** It is over by the time one gets there, but was not when the day began. */
    private fun helpsToGoFirst(venue: Venue?, response: DayPlan, onArrival: PlaceStatus?): Boolean =
        onArrival?.kind == StatusKind.Closed && statusAt(venue, response.date, minutesOf(response.startTime))?.kind != StatusKind.Closed

    /** The words around the stops. Null without a day. */
    val dayTexts: DayTexts? by derivedStateOf { workOutDayTexts() }

    private fun workOutDayTexts(): DayTexts? {
        val of = day ?: return null
        val response = of.response
        val name = dayPlace?.shortName
        val order = draft?.order ?: response.stops.map { it.id }
        val sky = if (response.date == today) Format.weather(context, temperatureUnit, timeFormat, short = true) else null
        val first = response.stops.firstOrNull()
        val waits = of.asked.minutesTo(WallClock.at(response.date, minutesOf(response.startTime))) > 10
        val opens = statusAt(picks.firstOrNull { it.id == first?.id }, of.asked.dateKey, of.asked.minutesOfDay)?.opens ?: first?.arrive
        val moving = if (response.mode == TravelMode.Walk) "walking" else "driving"
        return DayTexts(
            whenText = "${CalendarDay.text(response.date)}, ${Format.clockRange(response.startTime, response.endTime, timeFormat)}",
            summary = listOfNotNull("${Format.plural(order.size, "stop")}, ${Format.minutes(response.travelMinutes)} $moving.", sky).joinToString(" "),
            leave = "Leave ${name?.let { "$it " } ?: ""}at ${show(response.startTime)}",
            leaveNote = if (waits && opens != null) "No need to go sooner: it opens at ${show(opens)}." else null,
            back = "Back ${name?.let { "in $it" } ?: "at the start"} at ${show(response.endTime)}",
            backLeg = DayPlanning.legBetween(response, order.lastOrNull(), null)?.let { textOf(it, response.mode) },
            late = if (startLate) "This day was to start at ${show(response.startTime)}." else null,
            title = "${name ?: "My day"}, ${CalendarDay.monthDay(response.date)}".take(80),
        )
    }

    /** What the map draws: the roads, or straight lines from stop to stop while there are none. */
    val path: List<Coordinate>? by derivedStateOf {
        day?.takeIf { screen == Screen.Day }?.let { of ->
            val road = if (draft == null) of.response.encodedPolyline?.let { Polyline.decode(it) } ?: emptyList() else emptyList()
            if (road.size >= 2) road else listOf(of.basis.place) + stopRows.map { it.stop.location } + of.basis.place
        }
    }

    /** What the map has to have in view: the start, and what can be visited or is picked. */
    val mapPoints: List<Coordinate> by derivedStateOf {
        val start = place?.coordinate
        val of = day
        when {
            start == null -> emptyList()
            screen == Screen.Day && of != null -> listOf(of.basis.place) + stopRows.map { it.stop.location }
            else -> listOf(start) + rows.filter { it.picked || it.canAdd }.ifEmpty { rows }.map { it.venue.location }
        }
    }

    val placeErrorText: String?
        get() {
            val error = placeError ?: return null
            return when (error.kind) {
                PlaceError.Kind.Empty -> "Type a city, an area or an address first."
                PlaceError.Kind.Missing -> "I can't find \"${error.typed}\". Check the spelling, or add the country."
                PlaceError.Kind.NoFix -> "I couldn't find where you are. Type a place, or try again."
                PlaceError.Kind.Failed -> "I couldn't look for \"${error.typed}\". ${error.failure?.let(::reasonText) ?: ""}".trim()
            }
        }

    // endregion

    // region Derived: what went wrong, in words

    private val failureOnScreen: ApiFailure?
        get() = dayError ?: current?.takeIf { it.state == Search.State.Failed }?.error ?: placeError?.failure

    /** Seconds until trying again can work. 0 = now. */
    val retryIn: Int
        get() {
            val at = failureOnScreen?.retryAt ?: return 0
            return ceil((at.toEpochMilli() - maxOf(countdown, clock).toEpochMilli()) / 1000.0).toInt().coerceAtLeast(0)
        }

    private fun reasonText(failure: ApiFailure): String = when (failure.kind) {
        ApiFailure.Kind.Offline -> "You seem to be offline."
        ApiFailure.Kind.Timeout -> "It took too long."
        ApiFailure.Kind.TooMany ->
            "That was a lot of searches in a minute. You can try again ${if (retryIn > 0) "in ${Format.plural(retryIn, "second")}" else "now"}."
        ApiFailure.Kind.Server -> "Something went wrong on our side."
    }

    /** The box with "Try again". */
    val problem: Problem?
        get() {
            dayError?.let { return Problem("I couldn't plan your day.", reasonText(it), boxed = true) }
            val failed = current?.takeIf { screen == Screen.Pick && it.state == Search.State.Failed } ?: return null
            val reason = reasonText(failed.error ?: return null)
            val list = shown ?: return Problem("I couldn't look for that", "$reason Your words are still here.", boxed = false)
            val safe = when (picks.size) {
                0 -> ""
                1 -> ", and your place is safe"
                else -> ", and your ${picks.size} places are safe"
            }
            return Problem("I couldn't look for \"${failed.words}\"", "$reason The places below are from \"${list.words}\"$safe.", boxed = true)
        }

    // endregion

    // region Derived: the one thing to do next

    val bar: Bar
        get() {
            val places = Format.plural(picks.size, "place")
            fun quiet(text: String) = Bar(BarKind.None, text, glows = false)
            if (searching) return Bar(BarKind.Stop, "Stop", glows = true)
            if (current?.state == Search.State.Failed && shown == null) return Bar(BarKind.Retry, "Try again", glows = true)
            if (current?.state == Search.State.Empty) {
                val wider = reach.next ?: return quiet("Try other words above, or another place.")
                return Bar(BarKind.Widen, "Look within a ${wider.text}", glows = true)
            }
            // Something else glows already: "Add" of the open row, or "Try again".
            val glows = problem == null && openVenueId?.let(::isPicked) != false
            return when {
                picks.isEmpty() -> quiet("Add 2 or more places to plan your day.")
                day != null && dayChanged -> Bar(BarKind.Update, "Update my day · $places", glows)
                day != null -> Bar(BarKind.Back, "Back to my day", glows)
                picks.size == 1 -> quiet("1 place added. Add 1 more to plan your day.")
                else -> Bar(BarKind.Plan, "Plan my day · $places", glows)
            }
        }

    val mainAction: MainAction?
        get() {
            if (dayWork == DayWork.Making) return MainAction.Stop()
            val of = day ?: return null
            if (dayError != null) return MainAction.Retry()
            // Reached by Back: it is still the old day, and nothing is worked out without being asked.
            if (dayChanged) return MainAction.Update("Update my day · ${Format.plural(picks.size, "place")}")
            val group = groupPlan
            if (group != null && dayWork == DayWork.None && !DayPlanning.isSameDay(of.response, group.plan)) return MainAction.SendToGroup()
            return directions(of) ?: MainAction.Share()
        }

    private fun directions(of: Day): MainAction? {
        val start = dayPlace ?: return null
        val into = DayPlanning.minutesInto(of.response.date, localNow)
        val number = nextStop
        if (number == null) {
            val end = DayPlanning.timeline(of.response.stops).lastOrNull()?.depart ?: return null
            if (into - end >= HOMEWARD_MINUTES) return null
            return MainAction.DirectionsBack(
                "Directions back to ${start.shortName ?: "the start"}", Format.directionsUrl(MapPlace(start.coordinate), of.response.mode),
            )
        }
        if (into < minutesOf(of.response.startTime) - SOON_MINUTES) return null
        val stop = stopRows.getOrNull(number - 1)?.stop ?: return null
        // On the way the phone knows best where from. Before setting off from a typed place, the place does.
        val from = MapPlace(start.coordinate).takeIf { number == 1 && placeSource == PlaceSource.Typed }
        return MainAction.Directions(
            "Directions to stop $number", number, stop.name, Format.directionsUrl(MapPlace(stop.location, stop.id), of.response.mode, from),
        )
    }

    /** Which steps can be opened from the step bar. "Say it" always can. */
    val canOpen: CanOpen
        get() = CanOpen(pick = searches.any { it.state == Search.State.Ok && isNear(it.place.coordinate) }, day = canPlan)

    /** "Dec 24", when the day is kept on this phone; null when it is not, or could not be. */
    val keptUntil: String? get() = kept?.let { CalendarDay.monthDay(it.keptUntil(deviceZone())) }

    // endregion

    // region Messages

    fun tell(next: Message) {
        messageTimer?.cancel()
        message = next
        announcement = next.text
        if (next.seconds != null) {
            messageTimer = after(next.seconds * 1000L) { if (message === next) message = null }
        }
    }

    private fun tellPlain(text: String) = tell(Message(text, seconds = PLAIN_MESSAGE_SECONDS))

    fun dismissMessage() {
        messageTimer?.cancel()
        message = null
    }

    fun undo() {
        message?.undo?.invoke()
    }

    private fun failureOf(error: Exception): ApiFailure {
        val answer = error as? ApiError
        return when {
            answer?.code == ApiError.OFFLINE -> ApiFailure(ApiFailure.Kind.Offline)
            answer?.code == ApiError.TIMEOUT -> ApiFailure(ApiFailure.Kind.Timeout)
            answer?.status == 429 -> {
                val retryAt = now().plusSeconds((answer.retryAfter ?: DEFAULT_RETRY_SECONDS).toLong())
                countDownTo(retryAt)
                ApiFailure(ApiFailure.Kind.TooMany, retryAt)
            }
            else -> ApiFailure(ApiFailure.Kind.Server)
        }
    }

    private fun countDownTo(moment: Instant) {
        countdownTimer?.cancel()
        countdown = now()
        countdownTimer = scope.launch {
            while (countdown < moment) {
                delay(1000)
                countdown = now()
            }
        }
    }

    private fun startSlow() {
        endSlow()
        slowTimer = after(SLOW_MS) { slow = true }
    }

    private fun endSlow() {
        slowTimer?.cancel()
        slow = false
    }

    // endregion

    // region The way back

    private fun entry() = Entry(
        run, screen, n = current?.id ?: 0, open = openVenueId != null, edit = editStopId != null, sheet = sheet,
    )

    private val hasLayer: Boolean get() = sheet != null || openVenueId != null || editStopId != null

    /** Whatever lies over the screen: an open row, an open stop or a sheet. One at a time. */
    private fun closeLayers() {
        if (sheet == Sheet.Where) leavePlaceForm()
        if (sheet == Sheet.NewDay) {
            pendingPlace = null
            pendingWords = null
        }
        sheet = null
        openVenueId = null
        editStopId = null
    }

    /** Shows a screen. What lies over the present one is replaced, so that Back does not come back to it. */
    private fun go(next: Screen, replace: Boolean = false) {
        val instead = replace || hasLayer
        closeLayers()
        screen = next
        if (instead) trail.replace(entry()) else trail.push(entry())
    }

    private fun openLayer(open: () -> Unit) {
        val instead = hasLayer
        closeLayers()
        open()
        if (instead) trail.replace(entry()) else trail.push(entry())
    }

    /** Steps back that were asked for here, and what happens when they have been taken. */
    private class Step(val applied: Boolean, val then: (() -> Unit)? = null)

    private val steps = ArrayDeque<Step>()

    private fun goBack(step: Step) {
        steps.addLast(step)
        if (trail.back()) return
        steps.removeLast()
        if (!step.applied) cancelWork()
        step.then?.invoke()
    }

    /** Closes what lies over the screen, at once. */
    private fun closeLayer() {
        if (!hasLayer) return
        closeLayers()
        goBack(Step(applied = true))
    }

    /** An entry of an earlier launch, a list that is not kept any more, the question about a place that is known by now. */
    private fun canShow(entry: Entry): Boolean = entry.run == run && when (entry.screen) {
        Screen.Say -> true
        Screen.Where -> place == null
        Screen.Day -> day != null
        Screen.Pick -> searches.any { it.id == entry.n && it.state != Search.State.Busy && isNear(it.place.coordinate) }
    }

    /** It is what is on screen already: going there would look as if Back did nothing. */
    private fun isRepeat(entry: Entry) = !hasLayer && !entry.open && !entry.edit && entry.sheet == null && entry.screen == screen &&
        (entry.screen != Screen.Pick || entry.n == current?.id)

    private val isBusy: Boolean get() = searching || dayWork == DayWork.Making

    /**
     * Whether the phone's own Back stays inside Odyssey: it closes something, stops something, or
     * goes to a step that is not on screen already. False = it is Android's, and leaves the app.
     */
    val canGoBack: Boolean get() = hasLayer || isBusy || trail.entries.dropLast(1).any { canShow(it) && !isRepeat(it) }

    /** The phone's own Back. False = there was nothing to go back to. */
    fun back(): Boolean = canGoBack && trail.back()

    /** The trail has arrived somewhere. */
    private fun show(entry: Entry) {
        val own = steps.firstOrNull()
        if (!canShow(entry) || (own == null && isRepeat(entry) && !isBusy)) {
            // Nothing to show there: one more step. Without another one, "Say it" always has something.
            if (!trail.back() && !canShow(entry)) {
                steps.removeFirstOrNull()
                cancelWork()
                closeLayers()
                n = -1
                screen = Screen.Say
                trail.replace(entry())
            }
            return
        }
        steps.removeFirstOrNull()
        if (own?.applied != true) apply(entry)
        own?.then?.invoke()
    }

    private fun apply(entry: Entry) {
        val moved = entry.screen != screen || (entry.screen == Screen.Pick && entry.n != current?.id) || isBusy
        if (moved) {
            cancelWork()
            dismissMessage()
            dayError = null
        }
        closeLayers()
        screen = entry.screen
        if (moved) {
            n = searches.indexOfFirst { it.id == entry.n }
            // Its own words, place and distance; not the time, which has nothing to do with that list.
            if (entry.screen == Screen.Pick) current?.let(::takeUp)
        }
        if (entry.open && rows.any { it.venue.id == lastRow }) openVenueId = lastRow
        if (entry.edit && day?.response?.stops?.any { it.id == lastStop } == true) editStopId = lastStop
        if (entry.sheet in REOPENED) sheet = entry.sheet
    }

    /** The cells show what a list was looked for with. */
    private fun takeUp(list: Search) {
        reach = list.reach
        if (place?.coordinate != list.place.coordinate) changePlace(list.place, list.placeSource)
        orderAt = chosen
    }

    /** The step bar: Say, Pick or Day. */
    fun goTo(next: Screen) {
        if (next == Screen.Day) return openDay()
        if (next == screen) return closeLayer()
        if (next == Screen.Pick) {
            if (shown == null) {
                val last = searches.indexOfLast { it.state == Search.State.Ok && isNear(it.place.coordinate) }
                if (last < 0) return
                n = last
            }
            current?.let(::takeUp)
        }
        cancelWork()
        dismissMessage()
        dayError = null
        go(next)
    }

    fun openSheet(name: Sheet) = openLayer { sheet = name }

    fun closeSheet() {
        if (sheet != null) closeLayer()
    }

    /** Opens the row in place, or closes it. */
    fun openRow(id: String) {
        if (openVenueId == id) return closeLayer()
        lastRow = id
        openLayer { openVenueId = id }
    }

    fun openStop(id: String) {
        if (editStopId == id) return closeLayer()
        lastStop = id
        openLayer { editStopId = id }
    }

    // endregion

    // region The place

    /** Somebody said what they feel like. False = there was nothing in it. */
    fun say(words: String): Boolean {
        val query = words.trim().take(200)
        if (query.isEmpty()) return false
        lastWords = query
        dismissMessage()
        if (place != null) {
            search(query)
            return true
        }
        pendingWords = query
        // Allowed already: no question to ask, the place is found on the way.
        if (permission == PermissionState.Granted) {
            n = -1
            go(Screen.Pick)
            useDevice()
        } else {
            locationBlocked = permission == PermissionState.Denied
            go(Screen.Where)
        }
        return true
    }

    /**
     * Whether the location may be used. To be told at the start, after the phone's own question, and
     * whenever the app comes to the front: it can have been changed in the phone's settings.
     */
    fun permissionChanged(state: PermissionState) {
        permission = state
        if (state == PermissionState.Granted && locating == Locating.Asking) {
            locating = Locating.Finding
            startFixDeadline()
        }
        if (state == PermissionState.Denied && locating != Locating.No) return noPlaceFrom(blocked = true)
        if (state != PermissionState.Denied && locationBlocked) {
            locationBlocked = false
            // Allowed in the phone's own settings: that is the answer to the question still on screen.
            if (state == PermissionState.Granted && (screen == Screen.Where || sheet == Sheet.Where)) useDevice()
        }
    }

    private fun startFixDeadline() {
        fixTimer?.cancel()
        fixTimer = after(FIX_DEADLINE_MS) { noPlaceFrom(blocked = false) }
    }

    /** "Use my location". Nothing runs out while the phone is still asking whether it may. */
    fun useDevice() {
        if (locating != Locating.No) return
        placeError = null
        choices = null
        if (permission == PermissionState.Denied) return noPlaceFrom(blocked = true)
        val request = Request().also { locateRequest = it }
        locating = if (permission == PermissionState.Granted) Locating.Finding else Locating.Asking
        if (locating == Locating.Finding) startFixDeadline()
        request.run(scope) {
            try {
                val at = location.currentLocation()
                if (request.stopped) return@run
                locationBlocked = false
                here = at
                // Everything works from here on: what the place is called is not worth waiting for.
                setPlace(unnamed(at), PlaceSource.Device)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (!request.stopped) noPlaceFrom(blocked = error is LocationError.Denied)
            }
        }
    }

    private fun noPlaceFrom(blocked: Boolean) {
        val onTheWay = findingOnTheWay
        stopFinding()
        if (blocked) locationBlocked = true else placeError = PlaceError(PlaceError.Kind.NoFix)
        if (onTheWay) go(Screen.Where, replace = true)
    }

    /** "Type a place instead". */
    fun stopFinding() {
        locateRequest?.stop()
        locateRequest = null
        fixTimer?.cancel()
        locating = Locating.No
    }

    private fun leavePlaceForm() {
        stopFinding()
        placeRequest?.stop()
        placeRequest = null
        placeBusy = false
        placeError = null
        choices = null
    }

    fun typePlace(text: String) {
        val query = text.trim().take(200)
        leavePlaceForm()
        typed = query
        if (query.isEmpty()) {
            placeError = PlaceError(PlaceError.Kind.Empty)
            return
        }
        val request = Request().also { placeRequest = it }
        placeBusy = true
        request.run(scope) {
            val results = try {
                api.searchLocations(query)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (request.stopped) return@run
                if ((error as? ApiError)?.code != "location_not_found") {
                    placeBusy = false
                    placeError = PlaceError(PlaceError.Kind.Failed, query, failureOf(error))
                    return@run
                }
                emptyList()
            }
            if (request.stopped) return@run
            placeBusy = false
            when (results.size) {
                0 -> placeError = PlaceError(PlaceError.Kind.Missing, query)
                1 -> setPlace(results[0])
                else -> choices = results
            }
        }
    }

    /** "Type another place", under several with the same name. */
    fun typeAnother() {
        choices = null
    }

    /** A place was chosen: one of [choices], or where the phone is. */
    fun setPlace(next: LocationResult, source: PlaceSource = PlaceSource.Typed) {
        leavePlaceForm()
        if (isNear(next.coordinate)) return usePlace(next, source)
        // A day can only be in one area, and what is picked is not thrown away without asking.
        val words = pendingWords
        openLayer {
            sheet = Sheet.NewDay
            pendingPlace = next
            pendingSource = source
            pendingWords = words
        }
    }

    private fun usePlace(next: LocationResult, source: PlaceSource) {
        val words = pendingWords ?: current?.words?.takeIf { screen == Screen.Pick }
        pendingWords = null
        changePlace(next, source)
        when {
            words != null -> search(words)
            screen == Screen.Where -> go(Screen.Say, replace = true)
            else -> closeLayer()
        }
    }

    /** Only the place, and what is known about it. Nobody's list, picks or day. */
    private fun changePlace(next: LocationResult, source: PlaceSource) {
        placeSeq += 1
        place = next
        placeSource = source
        // The clock and the weather belong to the place that was left.
        context = null
        zone = null
        if (source == PlaceSource.Device) {
            if (here == null) here = next.coordinate
            follow()
            if (next.isUnnamed) askName(next)
        } else {
            unfollow()
        }
        loadContext()
    }

    /** The name comes after the search has begun, so it changes the label and nothing else. */
    private fun askName(at: LocationResult) {
        val id = placeSeq
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val name = try {
                api.reverseGeocode(at.coordinate)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // "Near you" is a name too; the position itself is good.
                return@launch
            }
            val old = place
            if (id != placeSeq || old == null) return@launch
            val named = old.copy(label = name.label, city = name.city)
            place = named
            searches = searches.map { if (it.place == old) it.copy(place = named) else it }
        }
    }

    /** "Start a new day" there: what was picked here goes. */
    fun startNewDay() {
        val next = pendingPlace ?: return
        val words = pendingWords ?: current?.words
        stopRequests()
        picks = emptyList()
        day = null
        dayMode = null
        searches = emptyList()
        n = -1
        pendingWords = words
        usePlace(next, pendingSource)
    }

    /** "Keep my day" here. */
    fun keepDay() {
        // They have travelled on and mean to stay with this area: from here on it is a place like a typed one.
        if (pendingSource == PlaceSource.Device && placeSource == PlaceSource.Device) {
            placeSource = PlaceSource.Typed
            unfollow()
        }
        closeSheet()
    }

    // endregion

    // region Weather, daylight and the clock at the place

    private class KnownContext(val at: Coordinate, val answer: ContextResponse, val since: Instant)

    /** Of the last few places, so that going back to one asks for nothing. */
    private var contexts = emptyList<KnownContext>()
    private var contextRequest: Job? = null

    /** The request it takes; null when the answer is known. */
    private fun loadContext(): Job? {
        val at = place?.coordinate ?: return null
        contextSeq += 1
        val seq = contextSeq
        val since = now()
        val known = contexts.firstOrNull {
            Ground.meters(it.at, at) <= SAME_CONTEXT_METERS && since < it.since.plusSeconds(CONTEXT_MAX_AGE_SECONDS)
        }
        contextRequest = null
        if (known != null) {
            useContext(known.answer)
            return null
        }
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val answer = api.context(at, localNow.localTimeString)
                contexts = contexts.takeLast(4) + KnownContext(at, answer, since)
                if (seq == contextSeq) useContext(answer)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // A line that is not there interrupts nobody.
            }
        }.also { contextRequest = it }
    }

    private fun useContext(answer: ContextResponse) {
        context = answer
        val next = answer.timeZone?.takeIf { zoneOrNull(it) != null }
        if (next == zone) return
        val before = localNow
        zone = next
        // Nobody has had time to read the list by the wrong clock.
        if (localNow != before) orderAt = chosen
    }

    /**
     * Waits, briefly, until we know what time it is at the place. Asking "what is open" by the clock
     * in the visitor's hand gets a certain-looking wrong answer: at 7 AM in Los Angeles every museum
     * in Lisbon was "closed" at 3 in the afternoon. A time the person picked needs no zone, and the
     * phone's own clock is right for where the phone is.
     */
    private suspend fun zoneReady() {
        if (`when` is When.At || placeSource == PlaceSource.Device || zone != null) return
        // Nothing under way: the last attempt failed, so this is also the moment to ask again.
        val request = contextRequest?.takeIf { it.isActive } ?: loadContext() ?: return
        withTimeoutOrNull(ZONE_WAIT_MS) { request.join() }
    }

    /** A chosen day that is over: what is asked for next is asked for now. */
    private fun dropPastTime() {
        if (chosen.dateKey < today) `when` = When.Now
    }

    // endregion

    // region Searching

    fun search(words: String) {
        val query = words.trim().take(200)
        if (query.isEmpty()) return
        val at = place
        if (at == null) {
            say(query)
            return
        }
        lastWords = query
        // "Where I am" is where the person is now, not where they were when they first asked.
        val here = here
        if (placeSource == PlaceSource.Device && here != null && Ground.meters(at.coordinate, here) > MOVED_ON_METERS) {
            pendingWords = query
            return setPlace(unnamed(here), PlaceSource.Device)
        }

        val list = shown
        if (list != null && current?.state != Search.State.Busy && sameWords(list.words, query) &&
            list.place.coordinate == at.coordinate && list.reach == reach
        ) {
            val text = "These are the places for those words."
            if (screen == Screen.Pick && current == list && sheet == null) return tellPlain(text)
            // It is under a search that failed or found nothing, or this is "Say it" again.
            val replace = screen != Screen.Say
            searches = searches.take(n + 1).filter { it.state == Search.State.Ok }
            n = searches.indexOfFirst { it.id == list.id }
            go(Screen.Pick, replace)
            return tellPlain(text)
        }
        startSearch(query)
    }

    private fun startSearch(words: String, replace: Boolean = false, before: Search.Before? = null) {
        val at = place ?: return
        val last = current
        val putBack = last?.before?.takeIf { last.state == Search.State.Busy } ?: before ?: Search.Before(reach, dayMode)
        // What is on screen without being a list (looking, failed, nothing found) is not worth a step back.
        val instead = replace || screen == Screen.Where || (screen == Screen.Pick && last?.state != Search.State.Ok)
        cancelPlan()
        searchRequest?.stop()
        dismissMessage()
        dayError = null

        lastSearchId += 1
        val next = Search(lastSearchId, words, at, placeSource, reach, before = putBack)
        searches = (searches.take(n + 1).filter { it.state == Search.State.Ok } + next).takeLast(KEPT_LISTS)
        n = searches.lastIndex
        go(Screen.Pick, instead)
        announcement = "Looking for $words $nearText"
        runSearch(next)
    }

    private fun patchSearch(id: Int, patch: (Search) -> Search) {
        searches = searches.map { if (it.id == id) patch(it) else it }
    }

    /** The label is read by the language model, and coordinates are not a name. */
    private fun labelOf(at: LocationResult) = at.label.take(120).takeUnless { at.isUnnamed }

    private fun runSearch(asked: Search) {
        val request = Request().also { searchRequest = it }
        startSlow()
        request.run(scope) {
            try {
                zoneReady()
                if (request.stopped) return@run
                dropPastTime()
                val at = place ?: asked.place
                val venues = api.searchVenues(
                    VenueSearchRequest(
                        location = SearchLocation(at.lat, at.lng, labelOf(at)),
                        localTime = chosen.localTimeString,
                        radius = asked.reach.radius,
                        query = asked.words,
                        timeFormat = timeFormat,
                    ),
                ).venues
                if (request.stopped) return@run
                // Finding nothing is an answer, not a failure.
                patchSearch(asked.id) { it.copy(state = if (venues.isEmpty()) Search.State.Empty else Search.State.Ok, venues = venues) }
                orderAt = chosen
                announcement = if (venues.isEmpty()) "Nothing for \"${asked.words}\" within a ${asked.reach.text}"
                else "${Format.plural(venues.size, "place")} found. Pick the places you like."
                if (venues.isNotEmpty()) loadTravel(asked.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (request.stopped) return@run
                val failure = failureOf(error)
                patchSearch(asked.id) { it.copy(state = Search.State.Failed, error = failure) }
                announcement = problem?.let { "${it.title} ${it.text}" } ?: ""
            } finally {
                if (searchRequest === request) {
                    searchRequest = null
                    endSlow()
                }
            }
        }
    }

    /** Quiet: until it is there, and if it never comes, the reckoned times stand. */
    private fun loadTravel(id: Int) {
        val list = searches.firstOrNull { it.id == id } ?: return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val results = api.travelTimes(
                    TravelTimesRequest(
                        origin = list.place.coordinate,
                        mode = list.reach.mode,
                        destinations = list.venues.take(25).map { TravelDestination(it.id, it.location.lat, it.location.lng) },
                    ),
                ).results
                patchSearch(id) { it.copy(travel = results.associateBy(TravelTime::id)) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // As above.
            }
        }
    }

    /** The next distance further out, for a search that found nothing. */
    fun widen() {
        val found = current?.takeIf { it.state == Search.State.Empty } ?: return
        val wider = reach.next ?: return
        val before = Search.Before(reach, dayMode)
        reach = wider
        dayMode = null
        savePrefs()
        startSearch(found.words, replace = true, before = before)
    }

    /** What failed, once more, in the same place. */
    fun retry() {
        if (retryIn > 0) return
        val failed = current?.takeIf { it.state == Search.State.Failed }
        val missing = placeError
        when {
            dayError != null -> if (screen == Screen.Day) plan(fromDay = true) else openDay()
            failed != null -> startSearch(failed.words, replace = true, before = failed.before)
            missing?.kind == PlaceError.Kind.Failed -> typePlace(missing.typed)
            missing?.kind == PlaceError.Kind.NoFix -> useDevice()
        }
    }

    /** "Stop", and Back while something is under way. What was there before is there again. */
    fun stop() {
        if (dayWork == DayWork.Making && planFromDay) {
            cancelPlan()
            tellPlain("Nothing changed.")
        } else if (isBusy) {
            // The step back puts everything in its place ([apply]).
            goBack(Step(applied = false))
        } else if (locating != Locating.No) {
            stopFinding()
        }
    }

    /** What a person stops waiting for by going somewhere else. Changes by hand go on: they are made already. */
    private fun cancelWork() {
        leavePlaceForm()
        pendingWords = null
        cancelSearch()
        cancelPlan()
    }

    private fun cancelSearch() {
        val busy = current
        searchRequest?.stop()
        searchRequest = null
        if (busy?.state != Search.State.Busy) return
        endSlow()
        searches = searches.filter { it.id != busy.id }
        n = searches.lastIndex
        if (reach != busy.before.reach) {
            reach = busy.before.reach
            savePrefs()
        }
        dayMode = busy.before.dayMode
    }

    private fun cancelPlan() {
        if (dayWork != DayWork.Making) return
        planRequest?.stop()
        planRequest = null
        dayWork = DayWork.None
        endSlow()
        dropDraft()
        // Asked for by a new time or another way to get around: the old day is the day again.
        val old = day?.basis
        if (planFromDay && old != null) {
            `when` = old.`when`
            dayMode = old.mode.takeIf { it != reach.mode }
        }
    }

    // endregion

    // region The choices behind the cells

    /** False = that time is over. */
    @JvmName("chooseWhen")
    fun setWhen(next: When): Boolean {
        if (next is When.At && next.local.hasPassed(localNow)) return false
        val again = `when` == next && !startLate
        `when` = next
        orderAt = chosen
        closeLayer()
        if (screen == Screen.Day && day != null && (!again || dayChanged)) plan(fromDay = true)
        return true
    }

    @JvmName("chooseReach")
    fun setReach(next: Reach) {
        if (next == reach) return closeLayer()
        val before = Search.Before(reach, dayMode)
        reach = next
        dayMode = null
        savePrefs()
        val words = current?.words?.takeIf { screen == Screen.Pick }
        if (words != null) startSearch(words, before = before) else closeLayer()
    }

    @JvmName("chooseDayMode")
    fun setDayMode(next: TravelMode) {
        closeLayer()
        if (next == mode && !dayChanged) return
        dayMode = next.takeIf { it != reach.mode }
        if (day != null) plan(fromDay = true)
    }

    // endregion

    // region Picking

    fun togglePick(venue: Venue) {
        dismissMessage()
        if (isPicked(venue.id)) {
            picks = picks.filter { it.id != venue.id }
            announcement = "${venue.name} taken out. ${Format.plural(picks.size, "place")} in your day."
            return
        }
        if (statusNow(venue).kind == StatusKind.Closed) return
        if (picks.size >= MAX_STOPS) return tellPlain("A day holds $MAX_STOPS places. Take one out first.")
        picks = picks + venue
        announcement = "${venue.name} added. ${Format.plural(picks.size, "place")} in your day."
    }

    // endregion

    // region The day

    /** Shows it, working it out first when it is not (or no longer) the day for what is picked. */
    fun openDay() {
        if (!canPlan) return
        if (screen == Screen.Day) {
            closeLayer()
            if (dayChanged) plan(fromDay = true)
            return
        }
        val upToDate = day != null && !dayChanged
        cancelSearch()
        dismissMessage()
        dayError = null
        go(Screen.Day)
        if (!upToDate) plan(fromDay = false)
    }

    private fun plan(fromDay: Boolean) {
        if (!canPlan) return
        cancelEdit()
        planRequest?.stop()
        val request = Request().also { planRequest = it }
        planFromDay = fromDay
        dayWork = DayWork.Making
        dayError = null
        dismissMessage()
        startSlow()
        dropPastTime()
        val old = day
        /** The order the person made, with what they tapped a moment ago in it. */
        val order = draft?.order ?: old?.response?.stops?.map { it.id } ?: emptyList()
        val own = draft != null || old?.own == true
        val stays = draft?.dwell ?: old?.dwell ?: emptyMap()
        announcement = "Putting your ${Format.plural(picks.size, "place")} in order"

        request.run(scope) {
            try {
                zoneReady()
                val at = place
                if (request.stopped || at == null) return@run
                val asked = chosen
                val basis = basisNow(at.coordinate)
                val dwell = stays.filterKeys(::isPicked)
                // The person's order stands as long as the places are the same. One place has only one order.
                val asBefore = own && order.sorted() == basis.ids
                val keepOrder = asBefore || picks.size == 1
                val intended = old?.response?.stops?.associate { it.id to it.intendedMinutes } ?: emptyMap()
                val stops = if (asBefore) order.mapNotNull { id -> picks.firstOrNull { it.id == id } } else picks
                val response = api.plan(
                    PlanRequest(
                        origin = PlanOrigin(at.lat, at.lng, labelOf(at)),
                        localTime = asked.localTimeString,
                        mode = basis.mode,
                        keepOrder = true.takeIf { keepOrder },
                        timeFormat = timeFormat,
                        // Without the model there is no advice on how long to stay, so every stay goes along.
                        stops = stops.map { DayPlanning.stopRequest(it, asked, dwell[it.id] ?: intended[it.id].takeIf { keepOrder }) },
                    ),
                )
                if (request.stopped) return@run
                draft = null
                editBase = null
                day = Day(DayPlanning.withNotes(response, old?.response), basis, at, dwell, own = asBefore, asked = asked)
                dayWork = DayWork.None
                announcement = "Your day is ready. ${Format.plural(response.stops.size, "stop")}, back at ${show(response.endTime)}."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (request.stopped) return@run
                val failure = failureOf(error)
                dayWork = DayWork.None
                dropDraft()
                // Without an old day there is nothing to show here: back to the list, and said there.
                if (day == null && screen == Screen.Day) goBack(Step(applied = false) { dayError = failure }) else dayError = failure
                announcement = "I couldn't plan your day. ${reasonText(failure)}"
            } finally {
                if (planRequest === request) {
                    planRequest = null
                    endSlow()
                }
            }
        }
    }

    // endregion

    // region Changing the day by hand

    private fun cancelEdit() {
        editRequest?.stop()
        editRequest = null
        if (dayWork == DayWork.Measuring) dayWork = DayWork.None
    }

    /** Taps nobody confirmed are undone, with the picks that went with them. */
    private fun dropDraft() {
        editBase?.let { picks = it.picks }
        editBase = null
        draft = null
    }

    /**
     * Drawn at once from what is known; sent when no more taps come for half a second. [change] gets
     * the order and the stays as they are on screen and says how they are to be, or null for "not
     * possible".
     */
    private fun edit(id: String, text: (order: List<String>) -> String, change: (Draft) -> Draft?) {
        val of = day ?: return
        if (!canEdit) return
        val next = change(draft ?: Draft(of.response.stops.map { it.id }, of.dwell)) ?: return
        val base = editBase ?: Before(of, picks)
        cancelEdit()
        val after = picks.filter { it.id in next.order }
        val said = text(next.order)
        if (next.order.isNotEmpty()) return send(base, next, after, said, id, EDIT_WAIT_MS)

        draft = null
        editBase = null
        picks = after
        day = null
        // The step before: the list it came from, or the question when there is none.
        val list = shown
        if (list != null) orderAt = chosen
        go(if (list != null) Screen.Pick else Screen.Say, replace = true)
        tell(Message("$said Your day is empty.", undo = { putBack(base, showIt = true) }))
    }

    private fun send(base: Before, next: Draft, after: List<Venue>, said: String, id: String, wait: Long) {
        val of = base.day ?: return
        editBase = base
        draft = next
        picks = after
        dayWork = DayWork.Measuring
        val undo = { putBack(base, showIt = false) }
        val saying = Message(said, undo = undo, stopId = id)
        tell(saying)
        val request = Request().also { editRequest = it }
        request.run(scope) {
            try {
                delay(wait)
                val intended = of.response.stops.associate { it.id to it.intendedMinutes }
                val response = api.plan(
                    PlanRequest(
                        origin = PlanOrigin(of.basis.place.lat, of.basis.place.lng),
                        localTime = of.asked.localTimeString,
                        mode = of.basis.mode,
                        keepOrder = true,
                        timeFormat = timeFormat,
                        stops = next.order.mapNotNull { stop -> after.firstOrNull { it.id == stop } }
                            .map { DayPlanning.stopRequest(it, of.asked, next.dwell[it.id] ?: intended[it.id]) },
                    ),
                )
                if (request.stopped) return@run
                day = of.copy(
                    response = DayPlanning.withNotes(response, of.response), dwell = next.dwell, own = true, basis = of.basis.copy(ids = next.order.sorted()),
                    // Directions asked for while it was being worked out.
                    started = day?.started == true,
                )
                draft = null
                editBase = null
                dayWork = DayWork.None
                // Gone by now, when the person went on to something else.
                if (message === saying) tell(Message("$said Back at ${show(response.endTime)}.", undo = undo, stopId = id))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (request.stopped) return@run
                failureOf(error)
                dayWork = DayWork.None
                dropDraft()
                val again = { if (day === of && dayWork == DayWork.None) send(base, next, after, said, id, 0) }
                tell(Message("That change didn't work. Your day is as it was.", retry = again, stopId = id))
            } finally {
                if (editRequest === request) editRequest = null
            }
        }
    }

    /** Undo: nothing is asked, because the day from before is still known. */
    private fun putBack(before: Before, showIt: Boolean) {
        cancelEdit()
        editBase = null
        draft = null
        picks = before.picks
        day = before.day
        dismissMessage()
        announcement = "Your day is as it was."
        if (showIt && day != null) go(Screen.Day)
    }

    private fun nameOf(id: String) = day?.response?.stops?.firstOrNull { it.id == id }?.name ?: ""

    /** [by] is a quarter of an hour more (above 0) or less. */
    fun changeStay(id: String, by: Int) {
        val row = stopRows.firstOrNull { it.stop.id == id } ?: return
        if (by > 0 && !row.canStayLonger) return
        val stay = (row.stay + by.sign * STAY_STEP).coerceIn(STAY_MIN, STAY_MAX)
        if (stay == row.stay) return
        val name = nameOf(id)
        edit(id, { "${Format.minutes(stay)} at $name." }) { it.copy(dwell = it.dwell + (id to stay)) }
    }

    private fun moveTo(id: String, target: (index: Int) -> Int) {
        val name = nameOf(id)
        edit(id, { order -> "$name is now stop ${order.indexOf(id) + 1}." }) { taps ->
            val index = taps.order.indexOf(id)
            val to = target(index)
            if (index < 0 || to == index || to !in taps.order.indices) null
            else taps.copy(order = (taps.order - id).toMutableList().apply { add(to, id) })
        }
    }

    /** [by] is 1 (later) or -1 (earlier). */
    fun moveStop(id: String, by: Int) = moveTo(id) { it + by }

    fun goFirst(id: String) = moveTo(id) { 0 }

    fun removeStop(id: String) {
        val name = nameOf(id)
        val count = draft?.order?.size ?: day?.response?.stops?.size ?: 0
        if (editStopId == id && count > 1) closeLayer()
        edit(id, { "$name removed." }) { taps -> if (id in taps.order) Draft(taps.order - id, taps.dwell - id) else null }
    }

    /** "Start from now", for a day that was to start a while ago. */
    fun startFromNow() {
        `when` = When.Now
        plan(fromDay = true)
    }

    /** Somebody asked for the way: this day is under way, whatever the clock says. */
    fun setOff() {
        day?.let { if (!it.started) day = it.copy(started = true) }
    }

    // endregion

    // region Sharing

    /** A link to the stops and their times, handed over in [handOver] when it is there. The same day gets the same link. */
    fun makeLink() {
        val of = day ?: return
        if (linking) return
        link?.takeIf { it.first == of.response }?.let { (_, made) ->
            handOver = HandOver.Link(made)
            return
        }
        val title = dayTexts?.title ?: return
        linking = true
        dismissMessage()
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val created = api.createPlanLink(title, DayPlanning.sharedDay(of.response, of.basis.zone ?: zone))
                // Cleared, or signed out, while it was being made.
                if (day == null) return@launch
                val made = DayLink(created.shareUrl, created.lastDay(deviceZone()) ?: "")
                link = of.response to made
                handOver = HandOver.Link(made)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                tell(Message("I couldn't make the link. ${reasonText(failureOf(error))}", retry = ::makeLink))
            } finally {
                linking = false
            }
        }
    }

    fun savePdf() {
        val of = day ?: return
        if (exporting) return
        exporting = true
        dismissMessage()
        val request = PlanPdfRequest(units, timeFormat, (dayPlace?.longName ?: "My day").take(120), of.response)
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                val bytes = api.planPdf(request)
                // Our own name for it: what the server calls it is nothing to build a path from.
                if (day != null) handOver = HandOver.Pdf(bytes, "odyssey-day-${of.response.date}.pdf")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                tell(Message("I couldn't make the PDF. ${reasonText(failureOf(error))}", retry = ::savePdf))
            } finally {
                exporting = false
            }
        }
    }

    /** The phone's share menu has it. [sent] = something was done with it, as far as anybody can tell. */
    fun handedOver(sent: Boolean) {
        val link = (handOver as? HandOver.Link)?.link
        handOver = null
        if (sent && link != null) tellPlain("Anyone with the link can see it until ${link.until}.")
    }

    // endregion

    // region The day kept on this phone

    /** Gathered: one event can change several things. */
    private fun keepSoon() {
        if (!ready || keeping?.isActive == true) return
        keeping = scope.launch {
            yield()
            keep()
        }
    }

    private fun keep() {
        // Only what is certain: a search or a plan under way, or a tap that is not confirmed, is not.
        if (searching || dayWork != DayWork.None) return
        val at = place
        if (at == null || picks.isEmpty()) {
            if (kept != null) dayStore.clear()
            kept = null
            return
        }
        val stored = StoredDay(
            changedAt = now(), picks = picks, day = day, place = at, placeSource = placeSource, zone = zone, `when` = `when`, reach = reach, dayMode = dayMode,
        )
        // Looking at another screen is no change, and does not keep it any longer.
        val last = kept
        if (last != null && last == stored.copy(changedAt = last.changedAt)) return
        kept = stored.takeIf(dayStore::save)
    }

    private fun restore(stored: StoredDay) {
        place = stored.place
        placeSource = stored.placeSource
        zone = stored.zone?.takeIf { zoneOrNull(it) != null }
        `when` = stored.`when`
        reach = stored.reach
        dayMode = stored.dayMode
        picks = stored.picks
        day = stored.day
        kept = stored
    }

    /** "Clear my day". Undo brings it back as long as the message is there. */
    fun clearDay() {
        val base = editBase ?: Before(day, picks)
        if (base.picks.isEmpty() && base.day == null) return
        val before = `when` to dayMode
        stopRequests()
        picks = emptyList()
        day = null
        dayMode = null
        `when` = When.Now
        dayError = null
        link = null
        go(Screen.Say, replace = true)
        val undo = {
            `when` = before.first
            dayMode = before.second
            putBack(base, showIt = true)
        }
        tell(Message("Your day is cleared.", undo = undo))
    }

    /** Somebody signed out: this phone may be somebody else's next. Nothing of the day stays, here or in storage. */
    fun forgetDay() {
        stopRequests()
        leavePlaceForm()
        unfollow()
        dismissMessage()
        placeSeq += 1
        contextSeq += 1
        picks = emptyList()
        day = null
        dayMode = null
        `when` = When.Now
        place = null
        here = null
        zone = null
        context = null
        contexts = emptyList()
        searches = emptyList()
        n = -1
        lastWords = ""
        typed = ""
        pendingWords = null
        pendingPlace = null
        dayError = null
        link = null
        handOver = null
        announcement = ""
        lastRow = null
        lastStop = null
        dayStore.clear()
        kept = null
        closeLayers()
        screen = Screen.Say
        trail.replace(entry())
    }

    private fun stopRequests() {
        cancelSearch()
        planRequest?.stop()
        planRequest = null
        cancelEdit()
        editBase = null
        draft = null
        dayWork = DayWork.None
        endSlow()
    }

    // endregion

    // region Settings

    private fun savePrefs() = preferences.save(Prefs(units, timeFormat, temperatureUnit, reach))

    @JvmName("chooseUnits")
    fun setUnits(next: UnitSystem) {
        units = next
        savePrefs()
    }

    @JvmName("chooseTimeFormat")
    fun setTimeFormat(next: TimeFormat) {
        timeFormat = next
        savePrefs()
    }

    @JvmName("chooseTemperatureUnit")
    fun setTemperatureUnit(next: TemperatureUnit) {
        temperatureUnit = next
        savePrefs()
    }

    // endregion

    // region The person's own pin

    /** Follows the phone while Odyssey is on screen. Only the pin moves: a walk is not a new request. */
    fun follow() {
        if (watch != null || watcher == null || permission == PermissionState.Denied) return
        watch = watcher.watch(
            onFix = { fix, _ -> if (here.let { it == null || Ground.meters(it, fix) >= MIN_MOVE_METERS }) here = fix },
            onError = { if (it is LocationError.Denied) unfollow() },
        )
    }

    fun unfollow() {
        watch?.stop()
        watch = null
    }

    // endregion

    // region Beginning

    /** The clock moves on. Texts follow it; the day does not. */
    fun tick() {
        clock = now()
        // A day that could not be kept (a full phone) is tried again.
        if (kept == null && place != null && picks.isNotEmpty()) keepSoon()
    }

    /**
     * Once, before anything is shown: what is kept on this phone. It asks for no location and no
     * search.
     */
    fun start() {
        if (ready) return
        tick()
        val prefs = preferences.load()
        units = prefs.units ?: UnitSystem.default(locale)
        timeFormat = prefs.timeFormat ?: defaultTimeFormat
        temperatureUnit = prefs.temperatureUnit ?: TemperatureUnit.default(locale)
        reach = prefs.reach?.takeIf { it.isKnown } ?: Reach.Default

        val stored = dayStore.load()
        if (stored != null) if (stored.isOver(now(), deviceZone())) dayStore.clear() else restore(stored)
        orderAt = chosen
        // "Say it" lies under everything, so that Back from a restored day goes there and not away.
        trail.replace(entry())
        if (day != null && !dayChanged) go(Screen.Day)
        trail.listen(::show)
        ready = true

        scope.launch(start = CoroutineStart.UNDISPATCHED) { api.warmUp() }
        place?.let {
            if (it.isUnnamed) askName(it)
            loadContext()
        }
    }

    // endregion

    companion object {
        /** A day holds at most this many stops (API limit). */
        const val MAX_STOPS = 8
        const val MIN_STOPS = 2

        /** Tapping one searches with exactly these words. */
        val IDEAS = listOf("Museums", "Food", "A bike ride", "Just explore")

        /** How many lists stay in memory, each one step back. */
        private const val KEPT_LISTS = 5

        /** Taps on a stop are gathered for this long, then sent as one. */
        const val EDIT_WAIT_MS = 500L

        /** From this moment on "Still looking" is the honest thing to say. */
        const val SLOW_MS = 6_000L

        /** How long the phone may take once it is allowed to look. */
        const val FIX_DEADLINE_MS = 12_000L

        /** The longest a search or a plan waits to learn what time it is at a typed place. */
        const val ZONE_WAIT_MS = 3_000L

        /** Within this distance the time zone and the weather are the same. */
        private const val SAME_CONTEXT_METERS = 10_000.0
        private const val CONTEXT_MAX_AGE_SECONDS = 30 * 60L

        /** A search from "where I am" starts anew from there once the person is this far from it. */
        private const val MOVED_ON_METERS = 500.0

        /** GPS jitters by a few metres on the spot, and a pin that twitches reads as a fault. */
        private const val MIN_MOVE_METERS = 15.0
        private const val STAY_STEP = 15
        private const val STAY_MIN = 15
        private const val STAY_MAX = 480

        /** This long after "Leave", a day for now that nobody has started is late. */
        private const val LATE_MINUTES = 20

        /** From this long before leaving, the way to the first stop is what a person on the street wants. */
        private const val SOON_MINUTES = 120

        /** Longer after the last stop than this, nobody is still on the way back. */
        private const val HOMEWARD_MINUTES = 12 * 60
        private const val PLAIN_MESSAGE_SECONDS = 6

        /** A 429 without a `Retry-After`. */
        private const val DEFAULT_RETRY_SECONDS = 30

        /** Sheets that need nothing but themselves. A question to answer does not come back by itself. */
        private val REOPENED = setOf(Sheet.Where, Sheet.When, Sheet.Reach, Sheet.Mode, Sheet.Share, Sheet.Menu)

        private fun sameWords(a: String, b: String) = a.trim().equals(b.trim(), ignoreCase = true)

        /** Times of a day come from the server: one that cannot be read counts as midnight, not as a crash. */
        private fun minutesOf(hhmm: String) = HoursLogic.minutes(hhmm) ?: 0

        /** A place of the phone's own, until it has a name: "42.2076, -83.3608". */
        private fun unnamed(at: Coordinate) =
            LocationResult(label = String.format(Locale.ROOT, "%.4f, %.4f", at.lat, at.lng), lat = at.lat, lng = at.lng)
    }
}
