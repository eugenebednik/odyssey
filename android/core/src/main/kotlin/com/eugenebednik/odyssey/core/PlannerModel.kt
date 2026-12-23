package com.eugenebednik.odyssey.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.URI
import java.time.DateTimeException
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

// The Kotlin twin of ios/OdysseyKit/Sources/OdysseyKit/PlannerModel.swift. The seams it needs
// (LocationProviding, PreferencesStoring, LocationError) live in Seams.kt.

// region State types

enum class LocationSource {
    Device,

    /** Typed or picked by the user: shown in the warning tint wherever it appears. */
    Manual;

    /**
     * True when the value came from the user rather than the device. Views tint anything edited
     * amber instead of captioning it: the words cost width the pills do not have.
     */
    val isEdited: Boolean get() = this == Manual
}

data class PlannerLocation(
    val label: String,
    /** Nearest town / city from the API, when it could name the place. */
    val city: String? = null,
    /** What the user typed or picked, for a manual location. */
    val typedText: String? = null,
    val coordinate: Coordinate,
    val source: LocationSource,
    /** A device fix whose name is still on its way. The place is usable without it. */
    val isNaming: Boolean = false,
) {
    /** The label is only the coordinate fallback: no place name is known. */
    val isCoordinateOnly: Boolean
        get() = label.trim(' ', '\t').isEmpty() || Format.isCoordinateLabel(label)

    /**
     * TOP pill: the place name, or labelled coordinates in mono when there is none. While the name
     * is on its way it says so in words: a second of raw coordinates explains nothing.
     */
    val pillText: String
        get() = when {
            !isCoordinateOnly -> label
            isNaming -> UNNAMED_PLACE
            else -> Format.pillCoordinates(coordinate)
        }

    /**
     * BOTTOM sheet, results header and the "Locating you · …" step: the nearest town / city for
     * a device fix; for a manual location what the user picked (label → city → typed text).
     * Never raw coordinates.
     */
    val placeName: String
        get() {
            val candidates = when (source) {
                LocationSource.Device -> listOf(city, if (isCoordinateOnly) null else label)
                LocationSource.Manual -> listOf(if (isCoordinateOnly) null else label, city, typedText)
            }
            return candidates
                .mapNotNull { it?.trim() }
                .firstOrNull { it.isNotEmpty() && !Format.isCoordinateLabel(it) }
                ?: UNNAMED_PLACE
        }

    companion object {
        const val UNNAMED_PLACE = "Current location"
    }
}

enum class TimeSource {
    Device, Manual;

    /** See [LocationSource.isEdited]. */
    val isEdited: Boolean get() = this == Manual
}

enum class SheetDetent { Half, Full }

/** A short message over the map. Only a [Kind.Problem] is drawn in the warning colour. */
data class Toast(val message: String, val kind: Kind) {
    enum class Kind {
        /** Something the person asked for was done ("Address copied"). */
        Confirmation,

        /** Something failed. It goes when a later request works. */
        Problem,
    }

    val isProblem: Boolean get() = kind == Kind.Problem
}

/**
 * The inputs a plan depends on besides the stops. The live clock ticking does not count: only
 * the user moving the time setter does, or learning that the clock was the wrong one.
 */
data class PlanBasis(
    val mode: TravelMode,
    val timeOverride: WallClock?,
    /** How far the clock that "now" was read on is from GMT; null for a chosen time. */
    val clockOffset: ZoneOffset?,
)

enum class PlannerPhase {
    NeedsLocation, Locating, Idle, Thinking, Results,

    /** "Plan my day": waiting for the plan, then showing it. */
    Planning, Plan,
}

data class PlannerStep(
    val id: Int,
    val text: String,
    /** Active steps get the accent ring + glow; pending ones are muted. */
    val isActive: Boolean,
)

/** A venue plus everything the row / pin / detail card renders, derived for the planning time. */
data class VenuePresentation(
    val venue: Venue,
    val indexText: String,
    val hours: DerivedHours,
    val barSegments: List<HoursBarSegment>,
    val distanceText: String,
    /** Straight-line walking estimate from the search response. */
    val walkText: String,
    /**
     * Time for the chosen travel mode: routed minutes once known (`7 min`, `≈7 min` when
     * estimated); until then `≈6 min` for walking or `…` for driving.
     */
    val travelText: String,
    val travelMode: TravelMode,
    val isSelected: Boolean,
    /** Ticked for "Plan my day". */
    val isInDay: Boolean = false,
    /** Visiting order while a plan is shown. */
    val planOrder: Int? = null,
    /** A plan is shown and this venue is not part of it. */
    val isDimmed: Boolean = false,
) {
    val id: String get() = venue.id

    /** What the map badge prints: the visiting order in a plan, the list index otherwise. */
    val badgeText: String get() = planOrder?.let(Format::index) ?: indexText
}

/** Design 2b's sheet heights, in dp. */
data class SheetHeights(val idle: Double, val thinking: Double, val results: Double, val selected: Double, val full: Double)

/** A suggestion chip: the short label, and the prompt it submits. */
data class QuickPrompt(val chip: String, val prompt: String)

// endregion

/**
 * The single state machine behind every screen (design README § State):
 * needsLocation → locating → idle → thinking → results.
 *
 * Every property a screen reads is snapshot state, so Compose redraws when it changes. The
 * actions are suspend functions the screen calls from its own coroutine scope; the model starts
 * no work of its own, so nothing here outlives the screen that asked for it.
 */
class PlannerModel(
    private val api: OdysseyApi,
    private val locator: LocationProviding,
    private val preferences: PreferencesStoring,
    now: Instant = Instant.now(),
    deviceTimeZone: ZoneId = ZoneId.systemDefault(),
    defaultUnits: UnitSystem = UnitSystem.default(),
    defaultTimeFormat: TimeFormat = TimeFormat.default(),
    defaultTemperature: TemperatureUnit = TemperatureUnit.default(),
    private val radiusDebounce: Duration = 400.milliseconds,
    private val placeClockWait: Duration = PLACE_CLOCK_WAIT,
) {
    // region Inputs

    var prompt: String by mutableStateOf("")
    var locationText: String by mutableStateOf("")

    // endregion

    // region State

    var location: PlannerLocation? by mutableStateOf(null)
        private set
    var isLocating: Boolean by mutableStateOf(false)
        private set

    /** Toast copy for State B: a GPS fix, or a typed place being looked up. */
    var locatingMessage: String by mutableStateOf("Finding where you are…")
        private set
    var isThinking: Boolean by mutableStateOf(false)
        private set
    var result: VenueSearchResponse? by mutableStateOf(null)
        private set
    var selectedVenueId: String? by mutableStateOf(null)
        private set
    var sheet: SheetDetent by mutableStateOf(SheetDetent.Half)
        private set
    var context: ContextResponse? by mutableStateOf(null)
        private set
    var locationError: String? by mutableStateOf(null)
        private set

    /**
     * The last try at the device location was refused. After a refusal (and always after "Don't
     * ask again") the button that helps is "Open settings", not another try that silently does
     * nothing.
     */
    var locationDenied: Boolean by mutableStateOf(false)
        private set
    var searchError: String? by mutableStateOf(null)
        private set
    var radius: Radius by mutableStateOf(preferences.loadRadius()?.snapped() ?: defaultUnits.defaultRadius)
        private set
    var travelMode: TravelMode by mutableStateOf(preferences.loadTravelMode() ?: TravelMode.Walk)
        private set
    var timeFormat: TimeFormat by mutableStateOf(preferences.loadTimeFormat() ?: defaultTimeFormat)
        private set

    /** Independent of KM · MI, and never inferred from a stored "mi": older stores fall back to the locale. */
    var temperatureUnit: TemperatureUnit by mutableStateOf(preferences.loadTemperatureUnit() ?: defaultTemperature)
        private set

    /** Routed times for the current result set and mode, by venue id. */
    var travelTimes: Map<String, TravelTime> by mutableStateOf(emptyMap())
        private set

    /** The current moment. What a clock shows at it depends on whose clock is asked. */
    private var moment: Instant by mutableStateOf(now)

    /** The zone this phone's clock is set to. */
    var deviceTimeZone: ZoneId by mutableStateOf(deviceTimeZone)
        private set

    /** The zone of the place being planned, once the API has said which; null until then. */
    var placeTimeZone: ZoneId? by mutableStateOf(null)
        private set

    /** A day and time the user chose. Always the clock at the place, whatever zone that is. */
    var timeOverride: WallClock? by mutableStateOf(null)
        private set

    // endregion

    // region Plan my day

    /** Venue ids ticked for the day, in the order they were picked. */
    var daySelection: List<String> by mutableStateOf(emptyList())
        private set
    var isPlanning: Boolean by mutableStateOf(false)
        private set
    var plan: DayPlan? by mutableStateOf(null)
        private set

    /** What the shown plan was made with; see [isPlanStale]. */
    var planBasis: PlanBasis? by mutableStateOf(null)
        private set

    /** Making the link "Share plan" hands to the share sheet. */
    var isSharingPlan: Boolean by mutableStateOf(false)
        private set

    /**
     * The change-location sheet is open over an existing location. Nothing is reset until a new
     * location actually resolves.
     */
    var isChangingLocation: Boolean by mutableStateOf(false)
        private set

    /** Quiet toast: plan / sharing errors, a failed device retry while a location exists, "Address copied". */
    var toast: Toast? by mutableStateOf(null)
        private set

    // endregion

    /** Camera rules for the (always freely pannable) map: framing, re-centre, reveal. */
    val camera = MapCameraModel()

    /** [dateKey] is the day the hours were asked for; null while a search still waits to be sent. */
    private data class LastSearch(val prompt: String, val dateKey: String?)

    private var lastSearch: LastSearch? = null
    private var lastSearchRadiusMeters: Double? = null
    private var lastRunRadiusMeters: Double? = null

    // Bumped whenever in-flight work becomes stale, so late responses are dropped.
    private var searchGeneration = 0
    private var locationGeneration = 0
    private var radiusGeneration = 0
    private var travelGeneration = 0
    private var planGeneration = 0
    private var contextGeneration = 0

    /** Open while the first answer about the place, its time zone included, is on its way. */
    private var placeClockAnswer: CompletableDeferred<Unit>? = null

    // region Derived

    val phase: PlannerPhase
        get() = when {
            location == null -> if (isLocating) PlannerPhase.Locating else PlannerPhase.NeedsLocation
            isThinking -> PlannerPhase.Thinking
            isPlanning -> PlannerPhase.Planning
            plan != null -> PlannerPhase.Plan
            result == null -> PlannerPhase.Idle
            else -> PlannerPhase.Results
        }

    val needsLocation: Boolean get() = phase == PlannerPhase.NeedsLocation
    val hasLocation: Boolean get() = location != null
    val isIdle: Boolean get() = phase == PlannerPhase.Idle

    /** Results exist (they stay underneath while a plan is made or shown). */
    val hasResults: Boolean get() = result != null && !isThinking
    val isShowingPlan: Boolean get() = phase == PlannerPhase.Plan
    val hasSelection: Boolean get() = selectedVenue != null

    /** The map is dimmed and blurred until a location is known. */
    val isMapDimmed: Boolean get() = location == null

    /** The "KM · MI" choice. Distances, radius, radar label and weather all follow it. */
    val unitSystem: UnitSystem get() = UnitSystem.of(radius.unit)
    val temperatureText: String get() = Format.temperature(context?.weather, temperatureUnit)

    /** `16° · Cloudy` for the idle sheet's weather chip; null without a reading. */
    val weatherChipText: String?
        get() {
            val weather = context?.weather ?: return null
            return "${Format.temperature(weather, temperatureUnit)} · ${weather.condition}"
        }

    /** `14:20` / `2:20 PM` */
    val planningClockText: String get() = planningTime.clockText(timeFormat)
    val sunsetText: String? get() = context?.daylight?.let { Format.clock(it.sunset, timeFormat) }

    // The property's private setter already owns the JVM name setTimeFormat.
    @JvmName("chooseTimeFormat")
    fun setTimeFormat(format: TimeFormat) {
        if (format == timeFormat) return
        timeFormat = format
        preferences.saveTimeFormat(format)
    }

    @JvmName("chooseTemperatureUnit")
    fun setTemperatureUnit(unit: TemperatureUnit) {
        if (unit == temperatureUnit) return
        temperatureUnit = unit
        preferences.saveTemperatureUnit(unit)
    }

    /** What this phone's own clock reads. For anything about the place, use [placeTime]. */
    val deviceTime: WallClock get() = WallClock.of(moment, deviceTimeZone)

    /**
     * Now, on the clocks at the place: opening hours, "today" and daylight are about the place, not
     * about where the phone is. Until the zone is known, the phone's own clock stands in.
     */
    val placeTime: WallClock get() = WallClock.of(moment, placeTimeZone ?: deviceTimeZone)

    val planningTime: WallClock get() = timeOverride ?: placeTime

    /**
     * The clocks at the place read something else than this phone at the planning time, so a time
     * on screen needs its place beside it. Two zones with the same clock do not count.
     */
    val placeClockDiffers: Boolean
        get() {
            val zone = placeTimeZone ?: return false
            val at = planningTime.toInstant(zone) ?: moment
            return zone.rules.getOffset(at) != deviceTimeZone.rules.getOffset(at)
        }

    /** `3:06 PM in Lisbon` when [placeClockDiffers], otherwise null: at home it goes without saying. */
    val placeClockText: String?
        get() {
            if (!placeClockDiffers) return null
            val place = location?.let { it.city?.trim()?.takeIf(String::isNotEmpty) ?: it.placeName }
            return if (place == null || place == PlannerLocation.UNNAMED_PLACE) "$planningClockText local time"
            else "$planningClockText in $place"
        }

    val timeSource: TimeSource get() = if (timeOverride == null) TimeSource.Device else TimeSource.Manual

    val selectedVenue: VenuePresentation? get() = venues.firstOrNull { it.isSelected }

    val venues: List<VenuePresentation>
        get() {
            val result = result
            if (result == null || !hasResults) return emptyList()
            val now = planningTime.minutesOfDay
            val shownPlan = if (phase == PlannerPhase.Plan) plan else null
            return result.venues.mapIndexed { offset, venue ->
                val walkMinutes = if (venue.walkMinutes > 0) venue.walkMinutes else Format.walkMinutes(venue.distanceMeters)
                val routed = travelTimes[venue.id]
                val travelText = when {
                    routed != null -> Format.travel(routed.minutes, routed.estimated)
                    travelMode == TravelMode.Walk -> Format.travel(walkMinutes, estimated = true)
                    else -> "…"
                }
                val order = shownPlan?.stops?.firstOrNull { it.id == venue.id }?.order
                VenuePresentation(
                    venue = venue,
                    indexText = Format.index(offset + 1),
                    hours = HoursLogic.derive(venue.hours, now, timeFormat),
                    barSegments = HoursLogic.barSegments(venue.hours),
                    // The travelled distance for the mode once routed, straight-line until then.
                    distanceText = Format.distance(routed?.distanceMeters ?: venue.distanceMeters, radius.unit),
                    walkText = Format.walk(walkMinutes),
                    travelText = travelText,
                    travelMode = travelMode,
                    isSelected = venue.id == selectedVenueId,
                    isInDay = venue.id in daySelection,
                    planOrder = order?.let { if (it > 0) it else 1 },
                    isDimmed = shownPlan != null && order == null,
                )
            }
        }

    /** Map padding for the current sheet height, so framed pins are never under the chrome. */
    val mapPadding: MapPadding get() = camera.padding(sheetHeight)

    val nowMarker: Double get() = HoursLogic.nowMarker(planningTime.minutesOfDay)

    /** Sheet heights from the design: idle 210 · thinking 170 · results 320 · +selected 440 · full 640. */
    val sheetHeight: Double
        get() = when (phase) {
            PlannerPhase.NeedsLocation, PlannerPhase.Locating -> 0.0
            PlannerPhase.Thinking, PlannerPhase.Planning -> SHEET_HEIGHTS.thinking
            PlannerPhase.Idle -> if (sheet == SheetDetent.Full) SHEET_HEIGHTS.full else SHEET_HEIGHTS.idle
            PlannerPhase.Plan -> if (sheet == SheetDetent.Full) SHEET_HEIGHTS.full else SHEET_HEIGHTS.results
            PlannerPhase.Results -> when {
                sheet == SheetDetent.Full -> SHEET_HEIGHTS.full
                hasSelection -> SHEET_HEIGHTS.selected
                else -> SHEET_HEIGHTS.results
            }
        }

    val steps: List<PlannerStep>
        get() {
            if (isPlanning) {
                return listOf(
                    PlannerStep(0, "Measuring the roads between your picks", isActive = true),
                    PlannerStep(1, "Working out how long each deserves", isActive = true),
                    PlannerStep(2, "Closing the loop back to you", isActive = false),
                )
            }
            if (!isThinking) return emptyList()
            return listOf(
                PlannerStep(0, "Understanding “${lastSearch?.prompt ?: prompt}”", isActive = true),
                PlannerStep(1, "Locating you · ${location?.placeName ?: PlannerLocation.UNNAMED_PLACE}", isActive = true),
                PlannerStep(2, "Checking today’s hours across nearby venues", isActive = false),
            )
        }

    /** Minutes of daylight left at the planning time, re-derived locally as the time setter moves. */
    val daylightRemainingMinutes: Int?
        get() {
            val daylight = context?.daylight ?: return null
            val sunset = HoursLogic.minutes(daylight.sunset) ?: return null
            return max(0, sunset - planningTime.minutesOfDay)
        }

    // endregion

    // region Location

    /**
     * State A → B → C. Called on launch, from "Allow location access", and from the
     * change-location sheet, where a failure keeps everything and only shows a toast.
     *
     * The position is all a search needs, so the place is usable as soon as the phone knows it.
     * Its name, time zone and weather follow, side by side, and hold nothing up.
     */
    suspend fun useDeviceLocation() {
        if (isLocating) return
        locationGeneration += 1
        val generation = locationGeneration
        isLocating = true
        locatingMessage = "Finding where you are…"
        locationError = null
        locationDenied = false

        val coordinate = try {
            locator.currentLocation()
        } catch (cancelled: CancellationException) {
            if (generation == locationGeneration) isLocating = false
            throw cancelled
        } catch (error: Exception) {
            if (generation != locationGeneration) return
            isLocating = false
            locationDenied = error == LocationError.Denied
            if (location != null) reportProblem(messageForLocation(error)) else locationError = messageForLocation(error)
            return
        }
        if (generation != locationGeneration) return
        isLocating = false
        val fix = PlannerLocation(
            label = Format.coordinateLabel(coordinate),
            coordinate = coordinate,
            source = LocationSource.Device,
            isNaming = true,
        )
        setLocation(fix)
        coroutineScope {
            launch { nameLocation(fix) }
            refreshContext()
        }
    }

    /**
     * Best-effort: the coordinates are what matters. Never through [setLocation], which would clear
     * a search somebody has already made from here.
     */
    private suspend fun nameLocation(fix: PlannerLocation) {
        val named = attempt { api.reverseGeocode(fix.coordinate) }
        // Another place was chosen meanwhile: it has a name of its own.
        if (location != fix) return
        location = fix.copy(label = named?.label ?: fix.label, city = named?.city, isNaming = false)
    }

    /** "Set" in the location gate, or Enter in its field. */
    suspend fun submitLocationText() = resolveLocation(locationText)

    /** Location chips submit immediately. */
    suspend fun pickLocation(name: String) {
        locationText = name
        resolveLocation(name)
    }

    private suspend fun resolveLocation(text: String) {
        val query = text.trim()
        if (query.isEmpty() || isLocating) return
        locationGeneration += 1
        val generation = locationGeneration
        isLocating = true
        locatingMessage = "Finding $query…"
        locationError = null

        val matches = try {
            api.searchLocations(query)
        } catch (cancelled: CancellationException) {
            if (generation == locationGeneration) isLocating = false
            throw cancelled
        } catch (error: Exception) {
            if (generation != locationGeneration) return
            isLocating = false
            locationError = message(error)
            return
        }
        if (generation != locationGeneration) return
        isLocating = false
        val best = matches.firstOrNull()
        if (best == null) {
            locationError = ApiError.NotFound("location_not_found", "").userMessage
            return
        }
        setLocation(PlannerLocation(best.label, best.city, query, best.coordinate, LocationSource.Manual))
        refreshContext()
    }

    /**
     * Only a successfully resolved location gets here: the one place where results, the day
     * selection and the plan are cleared and the map recentres. What is learned about the same
     * place afterwards (its name, zone, weather) must not come through here again.
     */
    @JvmName("adoptLocation")
    private fun setLocation(new: PlannerLocation) {
        if (location != null) clearForNewLocation()
        location = new
        placeTimeZone = null
        placeClockAnswer = CompletableDeferred()
        locationText = ""
        isChangingLocation = false
        clearProblem()
        camera.setUser(new.coordinate, radius.meters)
    }

    private fun clearForNewLocation() {
        searchGeneration += 1
        invalidateTravelTimes()
        invalidatePlan()
        isThinking = false
        result = null
        selectedVenueId = null
        daySelection = emptyList()
        context = null
        lastSearch = null
        searchError = null
        sheet = SheetDetent.Half
    }

    /** The location pill / "Change": opens the change-location sheet. Nothing is reset. */
    fun beginChangeLocation() {
        if (location == null) return
        locationText = ""
        locationError = null
        isChangingLocation = true
    }

    /**
     * Cancel or swipe-down: closes the sheet with no state change. A lookup still in flight is
     * abandoned.
     */
    fun cancelChangeLocation() {
        if (!isChangingLocation) return
        isChangingLocation = false
        if (isLocating) {
            locationGeneration += 1
            isLocating = false
        }
        locationText = ""
        locationError = null
    }

    /** Quiet confirmations from the UI ("Address copied"). */
    fun showToast(message: String) {
        toast = Toast(message, Toast.Kind.Confirmation)
    }

    private fun reportProblem(message: String) {
        toast = Toast(message, Toast.Kind.Problem)
    }

    /** Something the person asked for worked, so what went wrong before it is over. */
    private fun clearProblem() {
        if (toast?.isProblem == true) toast = null
    }

    fun dismissToast() {
        toast = null
    }

    // endregion

    // region Search

    /** Enter / arrow button. An empty prompt does nothing. */
    suspend fun submit() = run(prompt, keepingDaySelection = false)

    /** Suggestion chips fill the prompt and submit immediately. */
    suspend fun runQuick(text: String) = run(text, keepingDaySelection = false)

    /** The last search failed and "Try again" can repeat it as it was asked. */
    val canRetrySearch: Boolean get() = searchError != null && lastSearch != null

    /**
     * "Try again" after a failed search: the same question (whatever has been typed since), where
     * and when it now applies, with the ticks kept.
     */
    suspend fun retrySearch() {
        val last = lastSearch ?: return
        if (canRetrySearch) run(last.prompt)
    }

    /**
     * A user-initiated search starts a new day selection. Internal re-runs of the same query
     * (another date, another radius) keep the ticks of venues that are still in the results.
     */
    private suspend fun run(text: String, keepingDaySelection: Boolean = true) {
        val query = text.trim()
        val location = location
        if (query.isEmpty() || location == null) return

        searchGeneration += 1
        val generation = searchGeneration
        prompt = query
        lastSearch = LastSearch(query, dateKey = null)
        isThinking = true
        result = null
        selectedVenueId = null
        searchError = null
        invalidateTravelTimes()
        invalidatePlan()
        if (!keepingDaySelection) daySelection = emptyList()

        try {
            waitForPlaceClock()
            if (generation != searchGeneration) return
            val time = planningTime
            lastSearch = LastSearch(query, time.dateKey)
            lastSearchRadiusMeters = radius.meters
            val radiusChanged = lastRunRadiusMeters?.let { it != radius.meters } ?: false
            lastRunRadiusMeters = radius.meters

            val request = VenueSearchRequest(
                // A coordinate-only label tells the LLM nothing the lat / lng do not.
                location = SearchLocation(
                    lat = location.coordinate.lat,
                    lng = location.coordinate.lng,
                    label = if (location.isCoordinateOnly) null else location.label.takeCodePoints(120),
                ),
                localTime = time.localTimeString,
                radius = radius,
                query = query.takeCodePoints(200),
                timeFormat = timeFormat,
            )

            val response = api.searchVenues(request)
            if (generation != searchGeneration) return
            result = response
            clearProblem()
            sheet = SheetDetent.Half
            val ids = response.venues.map { it.id }.toSet()
            daySelection = daySelection.filter { it in ids }
            camera.showResults(response.venues.map { it.location }, includingRadar = radiusChanged)
        } catch (cancelled: CancellationException) {
            if (generation == searchGeneration) isThinking = false
            throw cancelled
        } catch (error: Exception) {
            if (generation != searchGeneration) return
            searchError = message(error)
        }
        isThinking = false
        if (result != null) refreshTravelTimes()
    }

    // endregion

    // region Plan my day

    /**
     * Travel mode or planning time changed since the plan was made, or it was made before we knew
     * what time it is at the place: amber "Plan is out of date" + "Re-plan". Never refetched
     * automatically; switching back clears it.
     */
    val isPlanStale: Boolean
        get() {
            val basis = planBasis
            if (plan == null || basis == null) return false
            return basis != currentBasis
        }

    /**
     * The offset and not the zone: at home the zone often arrives a moment after a plan, and one
     * that reads the same as the phone changes nothing.
     */
    private val currentBasis: PlanBasis
        get() = PlanBasis(
            travelMode, timeOverride,
            clockOffset = if (timeOverride == null) (placeTimeZone ?: deviceTimeZone).rules.getOffset(moment) else null,
        )

    fun isInDay(venueId: String): Boolean = venueId in daySelection
    val dayLimitReached: Boolean get() = daySelection.size >= MAX_DAY_STOPS
    val canPlanDay: Boolean get() = daySelection.size >= MIN_DAY_STOPS && !isPlanning

    /** `Plan my day`, or `Plan my day · 3` once it is enabled. */
    val planButtonTitle: String
        get() = if (daySelection.size >= MIN_DAY_STOPS) "Plan my day · ${daySelection.size}" else "Plan my day"

    /** Mono hint under the list once the limit is hit. */
    val dayLimitHint: String? get() = if (dayLimitReached) "$MAX_DAY_STOPS stops max" else null

    /**
     * The row checkbox and the detail card's "Add to day" toggle. Independent of focusing a row.
     * Returns false when the 8-stop limit refused the tick.
     */
    fun toggleDaySelection(venueId: String): Boolean {
        if (venueId in daySelection) {
            daySelection = daySelection - venueId
            return true
        }
        if (result?.venues?.any { it.id == venueId } != true || dayLimitReached) return false
        daySelection = daySelection + venueId
        return true
    }

    /** What goes to POST /v1/plans, or null when fewer than two stops are ticked. */
    val planRequest: PlanRequest?
        get() {
            val location = location ?: return null
            val result = result ?: return null
            val stops = daySelection.mapNotNull { id -> result.venues.firstOrNull { it.id == id } }
            if (stops.size < MIN_DAY_STOPS) return null
            val place = location.placeName
            val label = if (place == PlannerLocation.UNNAMED_PLACE) null else place.takeCodePoints(120)
            return PlanRequest(
                origin = PlanOrigin(location.coordinate.lat, location.coordinate.lng, label),
                localTime = planningTime.localTimeString,
                mode = travelMode,
                timeFormat = timeFormat,
                stops = stops.take(MAX_DAY_STOPS).map { PlanRequestStop(it) },
            )
        }

    /** "Plan my day" and "Re-plan". Errors surface as the quiet toast; stale answers are dropped. */
    suspend fun planDay() {
        if (isPlanning || planRequest == null) return
        val origin = location?.coordinate ?: return
        planGeneration += 1
        val generation = planGeneration
        isPlanning = true
        toast = null

        try {
            waitForPlaceClock()
            if (generation != planGeneration) return
            val basis = currentBasis
            val request = planRequest
            if (request == null) {
                isPlanning = false
                return
            }

            val answer = api.plan(request)
            if (generation != planGeneration) return
            plan = answer.plan
            planBasis = basis
            clearProblem()
            selectedVenueId = null
            sheet = SheetDetent.Full
            camera.showPlan(answer.plan.route(origin))
        } catch (cancelled: CancellationException) {
            if (generation == planGeneration) isPlanning = false
            throw cancelled
        } catch (error: Exception) {
            if (generation != planGeneration) return
            // A failed re-plan keeps the (stale) plan on screen, and the ticks for another try.
            reportProblem(message(error))
        }
        isPlanning = false
    }

    /** "Back to results": the plan goes, the ticks stay. */
    fun backToResults() {
        if (plan == null && !isPlanning) return
        invalidatePlan()
        selectedVenueId = null
        sheet = SheetDetent.Half
        camera.showResultsAgain()
    }

    /** Tapping a stop card focuses it on the map. */
    fun focusPlanStop(stopId: String) {
        val stop = plan?.stops?.firstOrNull { it.id == stopId } ?: return
        selectedVenueId = if (selectedVenueId == stopId) null else stopId
        if (selectedVenueId != null) camera.reveal(stop.location)
    }

    /** The loop drawn on the map while a plan is shown. */
    val planRoute: List<Coordinate>
        get() {
            if (phase != PlannerPhase.Plan) return emptyList()
            val plan = plan ?: return emptyList()
            val origin = location?.coordinate ?: return emptyList()
            return plan.route(origin)
        }

    val planPresentation: PlanPresentation?
        get() {
            if (phase != PlannerPhase.Plan) return null
            val plan = plan ?: return null
            return PlanPresentation(plan, radius.unit, timeFormat, selectedVenueId)
        }

    /**
     * What the plan is called wherever it is sent: what was asked for and which day, the two
     * things anyone deciding whether to follow it needs. "Museums · Sat 19 Dec".
     */
    val planTitle: String
        get() {
            val day = Format.planDate(plan?.date ?: "")
            val intent = result?.intent?.label ?: ""
            return if (intent.isEmpty()) day else "$intent · $day"
        }

    /**
     * Makes the link "Share plan" hands to the share sheet. Returns null (and shows the toast) on
     * failure. Sends the stops and their times only: the plan's origin, which is where this
     * person is standing, stays on the phone.
     */
    suspend fun sharePlanLink(): String? {
        if (isSharingPlan) return null
        val plan = plan ?: return null
        isSharingPlan = true
        try {
            val created = api.createPlanLink(planTitle, PlanLinkPlan(plan))
            val url = created.shareUrl.takeIf { isLink(it) }
            if (url == null) reportProblem(ApiError.Decoding("No link came back.").userMessage) else clearProblem()
            return url
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            reportProblem(message(error))
            return null
        } finally {
            isSharingPlan = false
        }
    }

    private fun invalidatePlan() {
        planGeneration += 1
        plan = null
        planBasis = null
        isPlanning = false
    }

    // endregion

    // region Travel times

    /** WALK / DRIVE. Re-times the venues on screen; the search itself is not re-run. */
    suspend fun setTravelMode(mode: TravelMode) {
        if (mode == travelMode) return
        travelMode = mode
        preferences.saveTravelMode(mode)
        invalidateTravelTimes()
        refreshTravelTimes()
    }

    /**
     * Routed times from the user's real position to every venue shown. Stale answers (another
     * mode, another result set, another position) are dropped; on error the fallback text stays.
     */
    suspend fun refreshTravelTimes() {
        val origin = location?.coordinate ?: return
        val venues = result?.venues ?: return
        if (venues.isEmpty()) return
        travelGeneration += 1
        val generation = travelGeneration
        val mode = travelMode
        val request = TravelTimesRequest(
            origin = origin,
            mode = mode,
            destinations = venues.take(25).map { TravelDestination(it.id, it.location.lat, it.location.lng) },
        )

        val response = attempt { api.travelTimes(request) } ?: return
        if (generation != travelGeneration || response.mode != travelMode) return
        // The first answer for an id wins, as on the iPhone.
        travelTimes = response.results.reversed().associateBy { it.id }
    }

    private fun invalidateTravelTimes() {
        travelGeneration += 1
        travelTimes = emptyMap()
    }

    /** Google Maps directions from the user's position to a venue, for the chosen mode. */
    fun directionsUrl(venue: Venue): String {
        val origin = location?.coordinate ?: return venue.googleMapsUrl
        return Format.directionsUrl(origin, venue, travelMode)
    }

    /** "New request": clears prompt and results, keeps the location. */
    fun newRequest() {
        searchGeneration += 1
        invalidateTravelTimes()
        invalidatePlan()
        daySelection = emptyList()
        prompt = ""
        result = null
        isThinking = false
        selectedVenueId = null
        searchError = null
        lastSearch = null
        sheet = SheetDetent.Half
        camera.clearResults()
    }

    // endregion

    // region Selection & sheet

    /** Row tap and pin tap both toggle; selecting always returns the sheet to half. */
    fun toggleSelection(venueId: String) {
        val venues = result?.venues ?: return
        if (venues.none { it.id == venueId }) return
        selectedVenueId = if (selectedVenueId == venueId) null else venueId
        sheet = SheetDetent.Half
        // Off-screen selections (the user may have panned away) are animated into view.
        venues.firstOrNull { it.id == selectedVenueId }?.let { camera.reveal(it.location) }
    }

    /** The glass re-centre button, shown once the user has panned away. */
    fun recenterMap() = camera.recenter()

    /**
     * The sheet can be pulled up with results, and on the idle screen too: what is under the
     * prompt grows (somebody else's trip, larger text) and a height that cannot move hides
     * whatever does not fit.
     */
    val canResizeSheet: Boolean get() = (hasResults || phase == PlannerPhase.Idle) && !isPlanning

    fun toggleSheet() {
        if (!canResizeSheet) return
        sheet = if (sheet == SheetDetent.Full) SheetDetent.Half else SheetDetent.Full
    }

    @JvmName("chooseSheet")
    fun setSheet(detent: SheetDetent) {
        if (!canResizeSheet) return
        sheet = detent
    }

    // endregion

    // region Time setter

    /** Statuses re-derive locally; only a different *date* needs new opening hours. */
    suspend fun setTime(time: WallClock) {
        timeOverride = time
        planningTimeDidChange()
    }

    /** "Now": back to the live clock at the place. */
    suspend fun resetTimeToNow() {
        timeOverride = null
        planningTimeDidChange()
    }

    /**
     * Minute tick from the app, with the zone the phone is in by then: people land. Ignored for
     * planning while a manual time is set.
     */
    suspend fun tick(now: Instant, deviceTimeZone: ZoneId = ZoneId.systemDefault()) {
        if (WallClock.of(now, deviceTimeZone) == deviceTime && deviceTimeZone == this.deviceTimeZone) return
        moment = now
        this.deviceTimeZone = deviceTimeZone
        if (timeOverride == null) planningTimeDidChange()
    }

    private suspend fun planningTimeDidChange() {
        // A shown plan is never refetched (or wiped by a re-search) behind the user's back.
        if (plan != null || isPlanning) return
        val last = lastSearch ?: return
        // A search that has not been sent yet reads the clock when it is.
        if (last.dateKey == null || last.dateKey == planningTime.dateKey || (result == null && !isThinking)) return
        refreshContext()
        run(last.prompt)
    }

    // endregion

    // region Radius

    /** Sets a radius at once (accessibility steps, tests): persists and re-runs the last search. */
    suspend fun setRadius(new: Radius) {
        val snapped = new.snapped()
        if (snapped == radius) return
        radiusGeneration += 1
        radius = snapped
        preferences.saveRadius(snapped)
        camera.setRadius(snapped.meters)
        val last = lastSearch
        if (last != null && (result != null || isThinking)) run(last.prompt)
    }

    /** While the slider moves: the radar resizes live, nothing is searched or saved yet. */
    fun previewRadius(new: Radius) {
        val snapped = new.snapped()
        if (snapped == radius) return
        radius = snapped
        camera.setRadius(snapped.meters, reframe = false)
    }

    /**
     * Slider released: save, then (debounced, so quick successive nudges cost one request)
     * re-run the current query if results are showing, or just re-frame the radar when idle.
     */
    suspend fun commitRadius() {
        radiusGeneration += 1
        val generation = radiusGeneration
        preferences.saveRadius(radius)

        delay(radiusDebounce)
        if (generation != radiusGeneration) return

        val last = lastSearch
        if (last != null && (result != null || isThinking)) {
            if (lastSearchRadiusMeters == radius.meters) return
            run(last.prompt)
        } else {
            camera.setRadius(radius.meters)
        }
    }

    /**
     * km ↔ mi converts the radius to the nearest sensible step and only reformats: results stay,
     * no new search.
     */
    fun setUnitSystem(units: UnitSystem) {
        if (units == unitSystem) return
        radius = radius.converted(units.distanceUnit)
        preferences.saveRadius(radius)
        camera.setRadius(radius.meters, reframe = false)
    }

    fun setUnit(unit: DistanceUnit) = setUnitSystem(UnitSystem.of(unit))

    // endregion

    // region Context tiles

    suspend fun refreshContext() {
        val coordinate = location?.coordinate ?: return
        contextGeneration += 1
        val generation = contextGeneration
        val answer = placeClockAnswer
        try {
            val fetched = attempt { api.context(coordinate, planningTime.localTimeString) }
            if (location?.coordinate != coordinate) return
            // Tiles are decorative: failures just render "—".
            if (generation == contextGeneration) context = fetched
            // The zone is not: once known it stays, and an answer without one takes nothing away.
            val zone = fetched?.timeZone?.let(::zoneNamed)
            if (zone == null || zone == placeTimeZone) return
            placeTimeZone = zone
        } finally {
            // Whatever came of it, there is nothing more to wait for.
            answer?.complete(Unit)
        }
        // Every status follows the new clock by itself. Only another *day* there needs new hours.
        if (timeOverride == null) planningTimeDidChange()
    }

    /**
     * Before a search or a plan in a typed place asks about "now": the zone usually arrives a
     * moment after the place, and asking with this phone's clock would call open places closed.
     * Short, because an answer by the wrong clock beats none. Not needed for a time the user chose,
     * nor where the phone itself is.
     */
    private suspend fun waitForPlaceClock() {
        if (placeTimeZone != null || timeOverride != null || location?.source != LocationSource.Manual) return
        val answer = placeClockAnswer
        withTimeoutOrNull(placeClockWait) {
            // Answered without a zone (the call failed, say): one more try for this request.
            if (answer == null || answer.isCompleted) refreshContext() else answer.await()
        }
    }

    // endregion

    companion object {
        /**
         * Design 2b's heights. `idle` is the one deviation: the mockup's 150 predates the weather
         * chip and the About · Legal footer, which do not fit in it.
         */
        val SHEET_HEIGHTS = SheetHeights(idle = 210.0, thinking = 170.0, results = 320.0, selected = 440.0, full = 640.0)

        val QUICK_PROMPTS = listOf(
            QuickPrompt("Bike", "I want to bike today"),
            QuickPrompt("Museums", "I want to go see museums today"),
            QuickPrompt("Eat now", "I'm here and I want to eat"),
            QuickPrompt("Explore", "I'm travelling — what's around me?"),
        )
        val QUICK_LOCATIONS = listOf("Lisbon", "Porto", "Barcelona")
        /** How long a search waits to learn what time it is in a typed place. */
        val PLACE_CLOCK_WAIT: Duration = 3.seconds
        const val MAX_DAY_STOPS = 8
        const val MIN_DAY_STOPS = 2

        internal fun message(error: Throwable): String =
            (error as? ApiError)?.userMessage ?: "Something went wrong. Try again."

        internal fun messageForLocation(error: Throwable): String = when (error) {
            LocationError.Denied ->
                "Location access is off for Odyssey. Type where you are, or turn it on in Settings."
            LocationError.TimedOut -> "I couldn’t find where you are in time. Type where you are instead."
            else -> "I couldn’t get your location. Tell me where you are."
        }

        /** Swift's `try?`: a failure is null, but cancellation still cancels. */
        private suspend fun <T> attempt(block: suspend () -> T): T? = try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }

        /** An IANA name from the API; null for one this phone has never heard of. */
        private fun zoneNamed(name: String): ZoneId? = try {
            ZoneId.of(name)
        } catch (_: DateTimeException) {
            null
        }

        /** What `URL(string:)` accepts: something that parses, with a scheme. */
        private fun isLink(text: String): Boolean =
            text.isNotBlank() && runCatching { URI(text).scheme != null }.getOrDefault(false)
    }
}

/**
 * The first [count] code points, never splitting a surrogate pair: the API's length limits count
 * code points, and half an emoji is not a character.
 */
internal fun String.takeCodePoints(count: Int): String {
    if (codePointCount(0, length) <= count) return this
    return substring(0, offsetByCodePoints(0, count))
}
