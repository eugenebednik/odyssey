package com.eugenebednik.odyssey.core

import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

// Shapes and values as the API sends them: taken from its answers with mock providers, on Wednesday,
// 23 December 2026. The same as web/tests/fixtures.ts and OdysseyKit's Fixtures.swift: the same
// cases on all three is what stops them drifting apart.

internal const val DATE = "2026-12-23"
/** 12:40 in New York, 17:40 in Lisbon. */
internal val NOW: Instant = Instant.parse("2026-12-23T17:40:00Z")
internal const val NEW_YORK = "America/New_York"
internal const val LISBON_ZONE = "Europe/Lisbon"
/** The space before AM and PM, where no line breaks. */
internal const val S = "\u00a0"

/** The API writes "neighbourhood · city". */
internal val SOHO = LocationResult(lat = 40.7233, lng = -74.0, label = "SoHo · New York", city = "New York")
internal val LISBON = LocationResult(lat = 38.7118, lng = -9.13, label = "Alfama · Lisbon", city = "Lisbon")
internal val MIDTOWN = LocationResult(lat = 40.758, lng = -73.985, label = "Midtown · New York", city = "New York")
internal val SPRINGFIELDS = listOf(
    LocationResult("Springfield", "Springfield", "Illinois, United States", 39.7817, -89.6501),
    LocationResult("Springfield", "Springfield", "Missouri, United States", 37.209, -93.2923),
    LocationResult("Springfield", "Springfield", "Massachusetts, United States", 42.1015, -72.5898),
)

/** A position of the phone in SoHo, without a name as every such position is. */
internal val HERE = SOHO.coordinate

internal fun window(open: String, close: String) = HoursWindow(open, close)

/** The same windows every day, unless `week` or `usual` say otherwise. */
internal fun makeHours(
    windows: List<HoursWindow> = listOf(window("10:00", "18:00")),
    status: HoursStatus = if (windows.isEmpty()) HoursStatus.Closed else HoursStatus.Open,
    statusText: String = if (windows.isEmpty()) "Closed today" else "Open until ${windows[0].close}",
) = Hours(
    status, statusText, alwaysOpen = false, today = windows,
    week = (0..6).map { DatedWindows(CalendarDay.adding(it, DATE), windows) },
    usual = (1..7).map { WeekdayWindows(it, windows) },
)

/** What the API says about a place without opening hours, such as a park. */
internal val UNKNOWN_HOURS = Hours(HoursStatus.Unknown, "Hours unknown", alwaysOpen = false, today = emptyList())

/** Other windows on some dates: a holiday, say. */
internal fun Hours.onDates(vararg dates: Pair<String, List<HoursWindow>>) =
    copy(week = week!!.map { day -> day.copy(windows = dates.toMap()[day.date] ?: day.windows) })

/** Other windows on some weekdays of an ordinary week (1 = Monday). */
internal fun Hours.onWeekdays(vararg days: Pair<Int, List<HoursWindow>>) = copy(
    week = week!!.map { day -> day.copy(windows = days.toMap()[CalendarDay.weekday(day.date)] ?: day.windows) },
    usual = usual!!.map { day -> day.copy(windows = days.toMap()[day.weekday] ?: day.windows) },
)

internal fun makeContext(timeZone: String? = NEW_YORK) = ContextResponse(
    weather = Weather(8.0, 46.4, "Clear"), daylight = Daylight("07:17", "16:32", 232), timeZone = timeZone,
)

internal val ART = Venue(
    id = "mock-city-museum-of-art", name = "City Museum of Art", kind = "Art museum",
    blurb = "Impressionists on the top floor, and a quiet courtyard.", knownFor = "Impressionist collection and rooftop view",
    tryThis = listOf(TryThis("Water Lilies room", TryThis.Source.Reviews)), location = Coordinate(40.727838, -73.995807), address = "Mock Street 19",
    distanceMeters = 616.0, walkMinutes = 8, rating = 4.8, ratingCount = 5210, priceLevel = 2, hours = makeHours(),
    googleMapsUrl = "https://maps.google.com/?cid=19", websiteUrl = "https://example.com/art",
)
internal val DESIGN = ART.copy(
    id = "mock-museum-of-design", name = "Museum of Design", kind = "Design & architecture", location = Coordinate(40.72483, -74.011453),
    distanceMeters = 980.0, walkMinutes = 12, address = "Mock Street 17", hours = makeHours(listOf(window("11:00", "20:00"))), knownFor = null, tryThis = emptyList(),
)
internal val MARITIME = ART.copy(
    id = "mock-maritime-museum", name = "Maritime Museum", kind = "History", location = Coordinate(40.716374, -73.984176),
    distanceMeters = 1540.0, walkMinutes = 19, address = "Mock Street 16", hours = makeHours(listOf(window("10:00", "17:00"))),
)
internal val MARKET = ART.copy(
    id = "mock-market-hall", name = "Market Hall", kind = "Food hall", location = Coordinate(40.726276, -73.999308),
    distanceMeters = 336.0, walkMinutes = 4, address = "Mock Street 12", hours = makeHours(listOf(window("08:00", "20:00"))),
)
internal val KITCHEN = ART.copy(
    id = "mock-nordic-kitchen", name = "Nordic Kitchen", kind = "Restaurant", location = Coordinate(40.715206, -73.987275),
    distanceMeters = 1400.0, walkMinutes = 18, address = "Mock Street 14", hours = makeHours(listOf(window("17:00", "24:00")), HoursStatus.Closed, "Opens 17:00"),
)
internal val PARK = ART.copy(
    id = "mock-riverside-park", name = "Riverside Park", kind = "Park", location = Coordinate(40.7205, -73.991),
    distanceMeters = 820.0, walkMinutes = 10, address = null, rating = null, ratingCount = null, priceLevel = null, hours = UNKNOWN_HOURS, websiteUrl = null,
)

internal val MUSEUMS = listOf(MARITIME, ART, DESIGN)
internal val LUNCH = listOf(MARKET, KITCHEN)

internal fun makeResponse(venues: List<Venue> = MUSEUMS) = VenueSearchResponse(
    intent = SearchIntent("museums", "Museums · today"), summary = "${venues.size} places for museums nearby.", venues = venues,
    meta = SearchMeta(1850.0, 38, SearchProviders("heuristic", "mock")),
)

/** Minutes the server allows without being told how long. */
private const val DEFAULT_STAY = 60
private const val LEG_MINUTES = 10
private const val LEG_METERS = 800.0

private fun hhmm(minutes: Int) = "%02d:%02d".format(minutes / 60 % 24, minutes % 60)

/**
 * Answers a plan request the way the server does, with ten minutes between any two places: it leaves
 * later when the first place is not open yet, waits at the door, and cuts a stay at closing time.
 */
internal fun answerPlan(request: PlanRequest): DayPlan {
    fun windowOf(hours: PlanStopHours) = hours.today.firstOrNull()?.let { HoursLogic.minutes(it.open)!! to HoursLogic.minutes(it.close)!! }
    val start = maxOf(HoursLogic.minutes(request.localTime.drop(11))!!, (windowOf(request.stops[0].hours)?.first ?: 0) - LEG_MINUTES)
    var at = start
    val stops = request.stops.mapIndexed { i, stop ->
        val window = windowOf(stop.hours)
        val reached = at + LEG_MINUTES
        val arrive = maxOf(reached, window?.first ?: 0)
        val intended = stop.dwellMinutes ?: DEFAULT_STAY
        val late = window != null && arrive >= window.second
        val dwell = if (window != null && !late) minOf(intended, window.second - arrive) else intended
        at = arrive + dwell
        PlanStop(
            id = stop.id, order = i + 1, name = stop.name, kind = stop.kind, location = Coordinate(stop.lat, stop.lng), address = stop.address,
            knownFor = stop.knownFor, tryThis = stop.tryThis, travelMinutes = LEG_MINUTES, distanceMeters = LEG_METERS, arrive = hhmm(arrive), depart = hhmm(at),
            waitMinutes = arrive - reached, dwellMinutes = dwell, intendedMinutes = intended, note = if (request.keepOrder == true) "" else "About ${stop.name}.",
            warning = if (late) "Likely closed when you get there." else null,
        )
    }
    val end = at + LEG_MINUTES
    val own = request.keepOrder == true
    return DayPlan(
        headline = if (own) null else "A loop through your picks, ordered to keep the road time short.", mode = request.mode, date = request.localTime.take(10),
        startTime = hhmm(start), endTime = hhmm(end), endsNextDay = end >= 1440, totalMinutes = end - start, travelMinutes = LEG_MINUTES * (stops.size + 1),
        visitMinutes = stops.sumOf { it.dwellMinutes }, waitMinutes = stops.sumOf { it.waitMinutes }, distanceMeters = LEG_METERS * (stops.size + 1), stops = stops,
        returnLeg = PlanReturnLeg(LEG_MINUTES, LEG_METERS, hhmm(end)),
        meta = PlanMeta(PlanMeta.Providers(if (own) null else "heuristic", "estimate", if (own) "person" else "optimizer")),
    )
}

internal val ANA = Account("account-ana", "Ana", "ana@example.com", "apple")

internal val ANA_MEMBER = TripMember("member-ana", "Ana", isHost = true, isYou = true, sharing = false)
internal val BEN_MEMBER = TripMember("member-ben", "Ben", isHost = false, isYou = false, sharing = false)

internal fun makeTrip() = Trip(
    code = "K7M2PQ4T", name = "SoHo, Dec 23", shareUrl = "https://odyssey.example/t/K7M2PQ4T", expiresAt = "2027-01-22T17:40:00Z",
    youAreHost = true, sharedPlan = null, members = listOf(ANA_MEMBER),
)

internal fun offline() = ApiError(ApiError.OFFLINE, message = "Network request failed.")
internal fun lost() = ApiError(ApiError.LOST, message = "The connection was lost.")
internal fun broken() = ApiError("upstream_failed", 502, "Venue search is unavailable.")

internal fun atTime(local: String) = When.At(WallClock.parse(local)!!)

// region Fakes

/** Scripted HTTP transport: pops one canned response per request and records what was sent. */
internal class FakeTransport : HttpTransport {
    class Reply(val status: Int, val body: String, val headers: Map<String, String> = emptyMap())

    private val queue = ArrayDeque<Result<Reply>>()
    val requests = mutableListOf<HttpRequest>()
    val paths: List<String> get() = requests.map { it.path }

    fun enqueue(status: Int, body: String, headers: Map<String, String> = emptyMap()) = queue.addLast(Result.success(Reply(status, body, headers)))

    fun enqueue(error: Throwable) = queue.addLast(Result.failure(error))

    fun enqueueSession(token: String = "tok-1", expiresAt: String = "2099-01-01T00:00:00Z") =
        enqueue(201, """{"token":"$token","tokenType":"Bearer","expiresAt":"$expiresAt"}""")

    override suspend fun send(request: HttpRequest): HttpResponse {
        requests += request
        val reply = (queue.removeFirstOrNull() ?: throw IOException("No scripted response")).getOrThrow()
        return HttpResponse(reply.status, reply.body.encodeToByteArray(), reply.headers)
    }
}

/** One kind of question: what was asked, and how it is answered. Never at once, as no server does. */
internal class Question<Q, A>(var answer: suspend (Q) -> A) {
    val asked = mutableListOf<Q>()
    private val next = ArrayDeque<suspend (Q) -> A>()

    /** Another answer, to the next question only. */
    fun once(answer: suspend (Q) -> A) = next.addLast(answer)

    fun failsOnce(error: Exception) = once { throw error }

    fun neverOnce() = once { awaitCancellation() }

    /**
     * An answer that comes when the test says so. It comes even to somebody who has stopped waiting:
     * that is what a late answer is.
     */
    fun later(): CompletableDeferred<A> = CompletableDeferred<A>().also { gate -> once { withContext(NonCancellable) { gate.await() } } }

    suspend operator fun invoke(question: Q): A {
        asked += question
        val how = next.removeFirstOrNull() ?: answer
        yield()
        return how(question)
    }
}

internal class FakeApi : OdysseyApi {
    val lists = mutableMapOf("museums" to MUSEUMS, "lunch" to LUNCH, "parks" to listOf(PARK, ART), "nothing" to emptyList())
    private val places = mapOf("soho" to listOf(SOHO), "lisbon" to listOf(LISBON), "springfield" to SPRINGFIELDS)

    val searchLocations = Question<String, List<LocationResult>> {
        places[it.lowercase()] ?: throw ApiError("location_not_found", 404, "No place matches that description.")
    }
    val reverse = Question<Coordinate, LocationResult> { SOHO.copy(lat = it.lat, lng = it.lng) }
    val context = Question<Pair<Coordinate, String>, ContextResponse> { (at, _) -> makeContext(if (at.lng > -20) LISBON_ZONE else NEW_YORK) }
    val search = Question<VenueSearchRequest, VenueSearchResponse> { makeResponse(lists[it.query.lowercase()] ?: MUSEUMS) }
    val travel = Question<TravelTimesRequest, TravelTimesResponse> { request ->
        TravelTimesResponse(request.mode, "estimate", request.destinations.mapIndexed { i, to -> TravelTime(to.id, 5 + i, 1000.0 + i, estimated = false) })
    }
    val plan = Question<PlanRequest, DayPlan> { answerPlan(it) }
    val pdf = Question<PlanPdfRequest, ByteArray> { "%PDF".encodeToByteArray() }
    val link = Question<Pair<String, TripPlan>, CreatedPlanLink> {
        CreatedPlanLink("K7M2PQ4TXH", "https://odyssey.example/p/K7M2PQ4TXH", "2027-01-22T17:40:00Z")
    }
    val openLink = Question<String, PlanLink> { throw ApiError("shared_plan_not_found", 404, "This link does not work any more.") }

    override suspend fun searchLocations(query: String) = searchLocations.invoke(query)
    override suspend fun reverseGeocode(coordinate: Coordinate) = reverse(coordinate)
    override suspend fun context(location: Coordinate, localTime: String) = context.invoke(location to localTime)
    override suspend fun searchVenues(request: VenueSearchRequest) = search(request)
    override suspend fun travelTimes(request: TravelTimesRequest) = travel(request)
    override suspend fun plan(request: PlanRequest) = plan.invoke(request)
    override suspend fun planPdf(request: PlanPdfRequest) = pdf(request)
    override suspend fun createPlanLink(title: String, plan: TripPlan) = link(title to plan)
    override suspend fun planLink(id: String) = openLink(id)
    override suspend fun warmUp() = Unit
}

/** It is over when that day ends at the place, and deleted 30 days later. */
internal fun Trip.endingOn(day: String, zone: String = LISBON_ZONE): Trip {
    val end = LocalDate.parse(day).plusDays(1).atStartOfDay(ZoneId.of(zone)).toInstant()
    return copy(lastDay = day, timeZone = zone, endsAt = end.toString(), expiresAt = end.plus(Duration.ofDays(30)).toString(), over = false)
}

/** Accounts and trips. What one call changes, the next one sees, as on the real server. What was asked is kept as a list of what was sent. */
internal class FakeTripApi(
    /** The trip as the server has it. A test that is about the end of a trip asks for it with [current]. */
    var server: Trip = makeTrip(),
    override var isSignedIn: Boolean = false,
    var mine: List<Trip> = emptyList(),
    private val now: () -> Instant = { NOW },
) : TripApi {
    override var signInProviders = listOf("apple", "google")

    val loadProviders = Question<Unit, List<String>> { signInProviders }
    val signIn = Question<List<Any?>, Account> {
        isSignedIn = true
        ANA
    }
    val me = Question<Unit, Account> { ANA }
    /** The passes that went along. */
    val deleteAccount = Question<List<String>, Unit> {}
    val createTrip = Question<List<Any?>, TripResponse> { TripResponse(current(), "pass-host") }
    val changeLastDay = Question<List<Any?>, Trip> { (_, _, day, zone) ->
        // Whoever was on the map when it ended is off it before it can go on again.
        server = current().endingOn(day as String, server.timeZone ?: zone as String)
        current()
    }
    val myTrips = Question<Unit, List<Trip>> { mine }
    val joinTrip = Question<List<Any?>, TripResponse> { TripResponse(current(), "pass-guest") }
    val tripIsOpen = Question<String, Boolean> { true }
    val trip = Question<List<Any?>, Trip> { (code) -> about(code) { current() } }
    val putPosition = Question<List<Any?>, Trip> { (code, _, at, accuracy) ->
        about(code) {
            if (current().over) throw ApiError("trip_over", 409, "The trip is over. Nobody is on the map any more.")
            place(at as Coordinate, accuracy as Int?)
            current()
        }
    }
    val stopSharing = Question<List<Any?>, Trip> { (code) ->
        about(code) {
            place(null)
            current()
        }
    }
    val leaveTrip = Question<List<Any?>, Unit> {}
    val endTrip = Question<List<Any?>, Unit> {}
    val sharePlan = Question<List<Any?>, Trip> { (_, _, title, plan) ->
        val day = plan as TripPlan
        server = current().copy(sharedPlan = SharedPlan(title as String, "Ana", now().toString(), day))
        // It never makes a trip shorter.
        server.lastDay?.let { last -> day.date?.takeIf { it > last }?.let { server = server.endingOn(it, day.timeZone!!) } }
        current()
    }
    val unsharePlan = Question<List<Any?>, Trip> {
        server = server.copy(sharedPlan = null)
        current()
    }
    val memberRoute = Question<List<Any?>, MemberRoute> { asked -> routeTo(asked[5] as Int) }

    /** The person it is told of reads it, so only the host's own [server] would show it. */
    val report = Question<List<Any?>, Trip> { current() }
    val dismissReports = Question<List<Any?>, Trip> { (_, _, id) ->
        if (id == null) server = server.copy(sharedPlan = server.sharedPlan?.copy(reports = emptyList())) else change(id) { it.copy(reports = emptyList()) }
        current()
    }
    val setBlocked = Question<List<Any?>, Trip> { (_, _, id, blocked) ->
        change(id) { if (blocked == true) it.copy(blocked = true, sharing = false, position = null) else it.copy(blocked = false) }
        current()
    }
    val removeMember = Question<List<Any?>, Trip> { (_, _, id) ->
        server = server.copy(members = server.members.filter { it.id != id }, inviteOpen = false)
        current()
    }
    val openInvite = Question<List<Any?>, Trip> {
        server = server.copy(inviteOpen = true)
        current()
    }

    private val questions = listOf(
        loadProviders, signIn, me, deleteAccount, createTrip, changeLastDay, myTrips, joinTrip, tripIsOpen, trip, putPosition, stopSharing, leaveTrip, endTrip,
        sharePlan, unsharePlan, memberRoute, report, dismissReports, setBlocked, removeMember, openInvite,
    )
    val isUntouched: Boolean get() = questions.all { it.asked.isEmpty() }

    /** The trip as it is told at this moment. Once it is over, nobody's position is there any more, and none comes back. */
    fun current(): Trip {
        val end = server.endsAt?.let(Instant::parse) ?: return server
        val over = now() >= end
        server = server.copy(over = over, now = now().toString())
        if (over) server = server.copy(members = server.members.map { it.copy(sharing = false, position = null) })
        return server
    }

    /** Other trips on this server, by their code. Any code that is not here is that of [server]. */
    val more = mutableMapOf<String, Trip>()

    private fun about(code: Any?, work: () -> Trip): Trip {
        val there = more[code] ?: return work()
        val here = server
        server = there
        return try {
            work()
        } finally {
            more[there.code] = server
            server = here
        }
    }

    /** The next answer carries this one, because the trip lives longer or shorter than the last one says. */
    var newPass: String? = null
    private fun answered(trip: Trip) = TripAnswer(trip, newPass).also { newPass = null }

    fun routeTo(index: Int): MemberRoute {
        val stop = server.sharedPlan!!.plan.stops[index]
        return MemberRoute(MemberRoute.Stop(index, stop.name, stop.lat, stop.lng, stop.arrive, stop.depart), 14, 1120.0, estimated = false)
    }

    fun change(id: Any?, change: (TripMember) -> TripMember) {
        server = server.copy(members = server.members.map { if (it.id == id) change(it) else it })
    }

    private fun changeYou(change: (TripMember) -> TripMember) = change(server.you?.id, change)

    fun place(at: Coordinate?, accuracy: Int? = null) =
        changeYou { it.copy(sharing = at != null, position = at?.let { TripPosition(at.lat, at.lng, accuracy, now().toString()) }) }

    /** Five minutes without a word from this phone: the pin is no longer shown, `sharing` stays. */
    fun goQuiet() = changeYou { it.copy(position = null) }

    val yours: TripPosition? get() = server.you!!.position

    override suspend fun loadSignInProviders() = loadProviders(Unit)
    override suspend fun signIn(provider: String, idToken: String, name: String?) = signIn.invoke(listOf(provider, idToken, name))
    override fun signOut() {
        isSignedIn = false
    }

    override suspend fun me() = me.invoke(Unit)
    override suspend fun deleteAccount(tripTokens: List<String>) = deleteAccount.invoke(tripTokens)
    override suspend fun createTrip(name: String, lastDay: String, timeZone: String) = createTrip.invoke(listOf(name, lastDay, timeZone))
    override suspend fun changeLastDay(code: String, pass: String, lastDay: String, timeZone: String) =
        answered(changeLastDay.invoke(listOf(code, pass, lastDay, timeZone)))

    override suspend fun myTrips() = myTrips.invoke(Unit)
    override suspend fun joinTrip(code: String, displayName: String) = joinTrip.invoke(listOf(code, displayName))
    override suspend fun tripIsOpen(code: String) = tripIsOpen.invoke(code)
    override suspend fun trip(code: String, pass: String) = answered(trip.invoke(listOf(code, pass)))
    override suspend fun putPosition(code: String, pass: String, lat: Double, lng: Double, accuracyM: Int?) =
        answered(putPosition.invoke(listOf(code, pass, Coordinate(lat, lng), accuracyM)))

    override suspend fun stopSharing(code: String, pass: String) = answered(stopSharing.invoke(listOf(code, pass)))
    override suspend fun leaveTrip(code: String, pass: String) = leaveTrip.invoke(listOf(code, pass))
    override suspend fun endTrip(code: String, pass: String) = endTrip.invoke(listOf(code, pass))
    override suspend fun sharePlan(code: String, pass: String, title: String, plan: TripPlan) = answered(sharePlan.invoke(listOf(code, pass, title, plan)))
    override suspend fun unsharePlan(code: String, pass: String) = answered(unsharePlan.invoke(listOf(code, pass)))
    override suspend fun memberRoute(code: String, pass: String, origin: Coordinate, mode: TravelMode, localTime: String, stopIndex: Int?) =
        memberRoute.invoke(listOf(code, pass, origin, mode, localTime, stopIndex))

    override suspend fun report(code: String, pass: String, memberId: String?, reason: ReportReason) = answered(report.invoke(listOf(code, pass, memberId, reason)))
    override suspend fun dismissReports(code: String, pass: String, memberId: String?) = answered(dismissReports.invoke(listOf(code, pass, memberId)))
    override suspend fun setBlocked(code: String, pass: String, memberId: String, blocked: Boolean) = answered(setBlocked.invoke(listOf(code, pass, memberId, blocked)))
    override suspend fun removeMember(code: String, pass: String, memberId: String) = answered(removeMember.invoke(listOf(code, pass, memberId)))
    override suspend fun openInvite(code: String, pass: String) = answered(openInvite.invoke(listOf(code, pass)))
}

/** One server for all of it, as the real client is. */
internal class FakeServer(val planning: FakeApi = FakeApi(), val trips: FakeTripApi = FakeTripApi()) : OdysseyApi by planning, TripApi by trips

/** The phone's location: single fixes, and as many watches as somebody asks for. */
internal class FakeLocation : LocationProviding, LocationWatching {
    class Watch(val onFix: (Coordinate, Int?) -> Unit, val onError: (Throwable) -> Unit)

    val fix = Question<Unit, Coordinate> { HERE }
    val watches = mutableListOf<Watch>()

    /** Said before the call that asked has even returned: a phone without a location, say. */
    var refusal: Throwable? = null
    var watchesAsked = 0
        private set

    override suspend fun currentLocation() = fix(Unit)

    override fun watch(onFix: (Coordinate, Int?) -> Unit, onError: (Throwable) -> Unit): LocationWatch {
        watchesAsked += 1
        refusal?.let {
            onError(it)
            return LocationWatch {}
        }
        val watch = Watch(onFix, onError).also { watches += it }
        return LocationWatch { watches -= watch }
    }

    fun moveTo(at: Coordinate, accuracy: Int? = 12) = watches.toList().forEach { it.onFix(at, accuracy) }

    fun lose(error: Throwable) = watches.toList().forEach { it.onError(error) }
}

internal class MemoryPreferences(var saved: Prefs = Prefs()) : PreferencesStoring {
    override fun load(): Prefs = saved
    override fun save(prefs: Prefs) {
        saved = prefs
    }
}

internal class MemoryPasses : TripPassStoring {
    val all = mutableMapOf<String, String>()

    override fun pass(code: String) = all[code]
    override fun setPass(pass: String?, code: String) {
        if (pass == null) all.remove(code) else all[code] = pass
    }

    override fun all() = all.toMap()

    /** The trips it is in, the one opened last first. */
    var known: List<KnownTrip> = emptyList()
    val last: KnownTrip? get() = known.firstOrNull()
    override fun opened() = known
    override fun rememberOpened(trips: List<KnownTrip>) {
        known = trips
    }

    override fun clear() {
        all.clear()
        known = emptyList()
    }
}

internal class MemoryLeftTrip : LeftTripStoring {
    var trip: KnownTrip? = null

    override fun left() = trip
    override fun remember(trip: KnownTrip?) {
        this.trip = trip
    }
}

// endregion

/** The planner on a phone of its own, and everything around it. A launch of the app. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class Phone(
    private val test: TestScope,
    permission: PermissionState? = null,
    zone: String = NEW_YORK,
    locale: Locale = Locale.US,
    prefs: Prefs = Prefs(),
    /** Storage of one phone: it stays when the app is opened again. Everything goes through JSON, as it does there. */
    val store: MemoryDayStore = MemoryDayStore(),
    private var now: Instant = NOW,
    run: Int = 1,
    /** Answers that have to be there before the app is started. */
    set: FakeApi.() -> Unit = {},
) {
    val api = FakeApi().apply(set)
    val location = FakeLocation()
    val prefs = MemoryPreferences(prefs)
    val planner = PlannerModel(
        api, location, this.prefs, store, test.backgroundScope, watcher = location, now = { now }, deviceZone = { ZoneId.of(zone) }, locale = locale,
        random = Random(run),
    )

    init {
        if (permission != null) planner.permissionChanged(permission)
        planner.start()
    }

    /** Lets every answer that is ready arrive. */
    fun settle() = test.runCurrent()

    fun advance(milliseconds: Long) {
        test.advanceTimeBy(milliseconds)
        test.runCurrent()
    }

    /** The clock moves on, and the app notices. */
    fun pass(minutes: Double) = setNow(now.plusMillis((minutes * 60_000).toLong()))

    fun pass(minutes: Int) = pass(minutes.toDouble())

    fun setNow(next: Instant) {
        now = next
        planner.tick()
    }

    fun pick(vararg venues: Venue) = venues.forEach(planner::togglePick)

    /** The day as it is kept. */
    fun saved(): StoredDay = StoredDay.parse(store.text!!)!!

    val lastPlan: PlanRequest get() = api.plan.asked.last()
    val order: List<String> get() = planner.stopRows.map { it.stop.name }
    val pickNames: List<String> get() = planner.picks.map { it.name }

    /** Which screens lie behind the one on screen, the present one last. */
    val steps: List<String>
        get() = planner.trail.entries.map { entry ->
            entry.screen.wire + (if (entry.screen == Screen.Pick) entry.n else "") + (if (entry.open || entry.edit) "+" else "") +
                (entry.sheet?.let { ":${it.wire}" } ?: "")
        }
}

/** SoHo is known, and "museums" have been looked for. */
internal fun Phone.withList(words: String = "museums", place: LocationResult = SOHO): Phone {
    planner.setPlace(place)
    settle()
    planner.say(words)
    settle()
    return this
}

/** A finished day of the art museum, the design museum and the market. */
internal fun Phone.withDay(vararg venues: Venue = arrayOf(ART, DESIGN, MARKET)): Phone {
    withList()
    pick(*venues)
    planner.openDay()
    settle()
    return this
}
