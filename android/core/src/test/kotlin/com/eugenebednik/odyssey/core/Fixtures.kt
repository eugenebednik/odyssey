package com.eugenebednik.odyssey.core

import java.time.ZoneId
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred

// The Kotlin twin of ios/OdysseyKit/Tests/OdysseyKitTests/Fixtures.swift. Keep the two in step:
// the same cases on both sides is what stops the apps drifting apart.

object Fixtures {
    fun hours(
        windows: List<Pair<String, String>>,
        status: HoursStatus = HoursStatus.Open,
        alwaysOpen: Boolean = false,
    ) = Hours(status, "", alwaysOpen, windows.map { HoursWindow(it.first, it.second) })

    fun venue(
        id: String,
        name: String = "City Museum of Art",
        distance: Double = 450.0,
        walk: Int = 6,
        hours: Hours = hours(listOf("10:00" to "18:00")),
        knownFor: String? = "Impressionist collection and rooftop view",
        tryThis: List<TryThis> = listOf(TryThis("Water Lilies room", TryThis.Source.Reviews)),
    ) = Venue(
        id = id, name = name, kind = "Art museum", blurb = "Free entry after 16:00 today.",
        knownFor = knownFor, tryThis = tryThis,
        location = Coordinate(38.7139, -9.1334), address = "R. Example 1, Lisboa",
        distanceMeters = distance, walkMinutes = walk, rating = 4.6, ratingCount = 1832, priceLevel = 2,
        hours = hours, googleMapsUrl = "https://maps.google.com/?cid=1", websiteUrl = null,
    )

    fun response(venues: List<Venue> = listOf(venue("a"), venue("b", name = "Museum of Design"))) = VenueSearchResponse(
        intent = SearchIntent("museums", "Museums · today"),
        summary = "Two museums nearby.",
        venues = venues,
        meta = SearchMeta(2000.0, 38, SearchProviders("mock", "mock")),
    )

    val lisbon = LocationResult(label = "Alfama · Lisbon", lat = 38.7118, lng = -9.13)
    val afternoon = WallClock(2026, 9, 20, 14, 20)

    /** Where the tests' phone lives, unless a test says otherwise: the place [lisbon] is in. */
    val lisbonZone: ZoneId = ZoneId.of("Europe/Lisbon")

    /** The venue-search example from docs/api-contract.md, verbatim. */
    val contractSearchJson = """
    {
      "intent": { "key": "museums", "label": "Museums · today" },
      "summary": "Four museums within a 20-minute walk. The Museum of Design stays open late tonight.",
      "venues": [
        {
          "id": "ChIJ…",
          "name": "City Museum of Art",
          "kind": "Art museum",
          "blurb": "Free entry after 16:00 today. Allow 90 minutes.",
          "knownFor": "Impressionist collection and rooftop view",
          "tryThis": [ { "name": "Water Lilies room", "source": "reviews" } ],
          "location": { "lat": 38.7139, "lng": -9.1334 },
          "address": "R. Example 1, Lisboa",
          "distanceMeters": 450,
          "walkMinutes": 6,
          "rating": 4.6,
          "ratingCount": 1832,
          "priceLevel": 2,
          "hours": {
            "status": "open",
            "statusText": "Open until 18:00",
            "alwaysOpen": false,
            "today": [ { "open": "10:00", "close": "18:00" } ]
          },
          "googleMapsUrl": "https://maps.google.com/?cid=…",
          "websiteUrl": null
        }
      ],
      "meta": { "radiusMeters": 2000, "candidatesChecked": 38, "providers": { "llm": "gemini", "places": "google" } }
    }
    """.trimIndent()

    /** A plausible answer: the requested stops in reverse order, 90 minutes each. */
    fun plan(request: PlanRequest, polyline: String? = null): DayPlan {
        val stops = request.stops.reversed().mapIndexed { index, stop ->
            PlanStop(
                id = stop.id, order = index + 1, name = stop.name, kind = stop.kind,
                location = Coordinate(stop.lat, stop.lng),
                // The API echoes back what it was given.
                address = stop.address, knownFor = stop.knownFor, tryThis = stop.tryThis ?: emptyList(),
                travelMinutes = 12, distanceMeters = 950.0,
                arrive = "10:12", depart = "11:42", dwellMinutes = 90, note = "Start here while it is quiet.",
                warning = if (index == 1) "Likely closed when you get there." else null,
            )
        }
        return DayPlan(
            headline = "Museums first while they are quiet.", mode = request.mode, date = request.localTime.take(10),
            startTime = request.localTime.takeLast(5), endTime = "19:55", totalMinutes = 335, travelMinutes = 65,
            visitMinutes = 270, distanceMeters = 5200.0, stops = stops,
            returnLeg = PlanReturnLeg(14, 1100.0, "19:55"),
            encodedPolyline = polyline, meta = PlanMeta(PlanMeta.Providers("mock", "estimate", "optimizer")),
        )
    }

    fun manyVenues(count: Int) = (1..count).map { venue("v$it", name = "Venue $it") }
}

// region Fakes

/** Scripted HTTP transport: pops one canned response per request and records what was sent. */
class FakeTransport : HttpTransport {
    class Reply(val status: Int, val body: String, val headers: Map<String, String> = emptyMap())

    private val queue = ArrayDeque<Result<Reply>>()
    private val recorded = mutableListOf<HttpRequest>()

    val requests: List<HttpRequest> get() = synchronized(this) { recorded.toList() }
    val paths: List<String> get() = requests.map { it.path }

    fun enqueue(status: Int, body: String, headers: Map<String, String> = emptyMap()) = synchronized(this) {
        queue.addLast(Result.success(Reply(status, body, headers)))
    }

    fun enqueue(error: Throwable) = synchronized(this) {
        queue.addLast(Result.failure(error))
    }

    fun enqueueSession(token: String = "tok-1", expiresAt: String = "2099-01-01T00:00:00Z") =
        enqueue(201, """{"token":"$token","tokenType":"Bearer","expiresAt":"$expiresAt"}""")

    override suspend fun send(request: HttpRequest): HttpResponse {
        val next = synchronized(this) {
            recorded += request
            queue.removeFirstOrNull()
        } ?: throw java.io.IOException("No scripted response")
        val reply = next.getOrThrow()
        return HttpResponse(reply.status, reply.body.encodeToByteArray(), reply.headers)
    }
}

/** Lets a test hold a suspending call open and release it later. */
class Gate {
    private val opened = CompletableDeferred<Unit>()
    private val waiting = AtomicInteger()

    suspend fun await() {
        if (opened.isCompleted) return
        waiting.incrementAndGet()
        try {
            opened.await()
        } finally {
            waiting.decrementAndGet()
        }
    }

    fun open() {
        opened.complete(Unit)
    }

    val waitingCount: Int get() = waiting.get()
}

class FakeApi : OdysseyApi {
    private val _searchRequests = mutableListOf<VenueSearchRequest>()
    private val _locationQueries = mutableListOf<String>()
    private val _contextCalls = mutableListOf<String>()
    private val _travelRequests = mutableListOf<TravelTimesRequest>()
    private val _planRequests = mutableListOf<PlanRequest>()
    private val _legalETags = mutableListOf<String?>()
    private val _planLinkRequests = mutableListOf<Pair<String, PlanLinkPlan>>()

    var locationResults: Result<List<LocationResult>> = Result.success(listOf(Fixtures.lisbon))
    var reverseResult: Result<LocationResult> = Result.success(Fixtures.lisbon)

    /** When set, [reverseGeocode] suspends until the test opens it: the name comes late. */
    var reverseGate: Gate? = null
    var contextResult: Result<ContextResponse> = Result.success(
        ContextResponse(
            weather = Weather(22.0, 71.6, "Clear"),
            daylight = Daylight("07:21", "19:48", 328),
            timeZone = "Europe/Lisbon",
        ),
    )

    /** When set, [context] suspends until the test opens it: weather and time zone come late. */
    var contextGate: Gate? = null
    var searchResult: Result<VenueSearchResponse> = Result.success(Fixtures.response())

    /** When set, [searchVenues] suspends until the test opens it. */
    var searchGate: Gate? = null

    /** Null answers every destination with a routed time derived from the mode. */
    var travelResult: Result<TravelTimesResponse>? = null

    /** Gates by mode, so one slow answer can be overtaken by a later request. */
    val travelGates = mutableMapOf<TravelMode, Gate>()

    /** Null builds a plan that visits the requested stops in reverse order. */
    var planResult: Result<DayPlan>? = null
    var planGate: Gate? = null
    var legalResult: Result<LegalFetch> = Result.success(LegalFetch.Modified(LegalContent.bundled, "W/\"bundled\""))
    var planLinkResult: Result<CreatedPlanLink> = Result.success(
        CreatedPlanLink("K7M2PQ4TXH", "https://odyssey.eugenebednik.com/p/K7M2PQ4TXH", "2099-01-01T00:00:00Z"),
    )

    val searchRequests: List<VenueSearchRequest> get() = synchronized(this) { _searchRequests.toList() }
    val locationQueries: List<String> get() = synchronized(this) { _locationQueries.toList() }
    val contextCalls: List<String> get() = synchronized(this) { _contextCalls.toList() }
    val travelRequests: List<TravelTimesRequest> get() = synchronized(this) { _travelRequests.toList() }
    val planRequests: List<PlanRequest> get() = synchronized(this) { _planRequests.toList() }

    /** Every `ifNoneMatch` the model sent, in order. */
    val legalETags: List<String?> get() = synchronized(this) { _legalETags.toList() }
    val planLinkRequests: List<Pair<String, PlanLinkPlan>> get() = synchronized(this) { _planLinkRequests.toList() }

    override suspend fun searchLocations(query: String): List<LocationResult> {
        synchronized(this) { _locationQueries += query }
        return locationResults.getOrThrow()
    }

    override suspend fun reverseGeocode(coordinate: Coordinate): LocationResult {
        val result = reverseResult
        reverseGate?.await()
        return result.getOrThrow()
    }

    override suspend fun context(location: Coordinate, localTime: String): ContextResponse {
        synchronized(this) { _contextCalls += localTime }
        val result = contextResult
        contextGate?.await()
        return result.getOrThrow()
    }

    override suspend fun searchVenues(request: VenueSearchRequest): VenueSearchResponse {
        synchronized(this) { _searchRequests += request }
        val result = searchResult
        searchGate?.await()
        return result.getOrThrow()
    }

    override suspend fun travelTimes(request: TravelTimesRequest): TravelTimesResponse {
        synchronized(this) { _travelRequests += request }
        val scripted = travelResult
        travelGates[request.mode]?.await()
        if (scripted != null) return scripted.getOrThrow()
        // Walking: 7 min / 520 m; driving: 3 min / 1400 m, distinct from the search estimate.
        return TravelTimesResponse(
            mode = request.mode, source = "google",
            results = request.destinations.map {
                val walk = request.mode == TravelMode.Walk
                TravelTime(it.id, if (walk) 7 else 3, if (walk) 520.0 else 1400.0, estimated = false)
            },
        )
    }

    override suspend fun plan(request: PlanRequest): PlanResult {
        synchronized(this) { _planRequests += request }
        val scripted = planResult
        planGate?.await()
        if (scripted != null) return PlanResult(scripted.getOrThrow())
        return PlanResult(Fixtures.plan(request))
    }

    override suspend fun legal(ifNoneMatch: String?): LegalFetch {
        synchronized(this) { _legalETags += ifNoneMatch }
        return legalResult.getOrThrow()
    }

    override suspend fun createPlanLink(title: String, plan: PlanLinkPlan): CreatedPlanLink {
        synchronized(this) { _planLinkRequests += title to plan }
        return planLinkResult.getOrThrow()
    }
}

class FakeLocator(
    var result: Result<Coordinate> = Result.success(Coordinate(38.7118, -9.13)),
) : LocationProviding {
    override suspend fun currentLocation(): Coordinate = result.getOrThrow()
}

class MemoryPreferences(
    initial: Radius? = null,
    mode: TravelMode? = null,
    timeFormat: TimeFormat? = null,
    temperature: TemperatureUnit? = null,
) : PreferencesStoring {
    @Volatile var saved: Radius? = initial
        private set

    @Volatile var savedMode: TravelMode? = mode
        private set

    @Volatile var savedTimeFormat: TimeFormat? = timeFormat
        private set

    @Volatile var savedTemperature: TemperatureUnit? = temperature
        private set

    override fun loadRadius(): Radius? = saved
    override fun saveRadius(radius: Radius) {
        saved = radius
    }

    override fun loadTravelMode(): TravelMode? = savedMode
    override fun saveTravelMode(mode: TravelMode) {
        savedMode = mode
    }

    override fun loadTimeFormat(): TimeFormat? = savedTimeFormat
    override fun saveTimeFormat(format: TimeFormat) {
        savedTimeFormat = format
    }

    override fun loadTemperatureUnit(): TemperatureUnit? = savedTemperature
    override fun saveTemperatureUnit(unit: TemperatureUnit) {
        savedTemperature = unit
    }
}

// endregion
