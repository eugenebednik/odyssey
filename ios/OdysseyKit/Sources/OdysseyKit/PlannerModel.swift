import Foundation
import Observation

// MARK: - Seams

public enum LocationError: Error, Equatable, Sendable {
    case denied
    case unavailable
    case timedOut
}

/// Device location. `CoreLocationProvider` in the app, a fake in tests.
public protocol LocationProviding: Sendable {
    func currentLocation() async throws -> Coordinate
}

/// Preferences only (radius + unit) — never locations, prompts or results.
public protocol PreferencesStoring: Sendable {
    func loadRadius() -> Radius?
    func saveRadius(_ radius: Radius)
    func loadTravelMode() -> TravelMode?
    func saveTravelMode(_ mode: TravelMode)
    func loadTimeFormat() -> TimeFormat?
    func saveTimeFormat(_ format: TimeFormat)
    func loadTemperatureUnit() -> TemperatureUnit?
    func saveTemperatureUnit(_ unit: TemperatureUnit)
}

public final class UserDefaultsPreferences: PreferencesStoring, @unchecked Sendable {
    private let defaults: UserDefaults
    private let valueKey = "odyssey.radius.value"
    private let unitKey = "odyssey.radius.unit"
    private let modeKey = "odyssey.travel.mode"
    private let timeFormatKey = "odyssey.time.format"
    private let temperatureKey = "odyssey.temperature.unit"

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    public func loadRadius() -> Radius? {
        guard defaults.object(forKey: valueKey) != nil,
              let unit = defaults.string(forKey: unitKey).flatMap(DistanceUnit.init(rawValue:))
        else { return nil }
        let radius = Radius(value: defaults.double(forKey: valueKey), unit: unit)
        return radius.isValid ? radius : nil
    }

    public func saveRadius(_ radius: Radius) {
        defaults.set(radius.value, forKey: valueKey)
        defaults.set(radius.unit.rawValue, forKey: unitKey)
    }

    public func loadTravelMode() -> TravelMode? {
        defaults.string(forKey: modeKey).flatMap(TravelMode.init(rawValue:))
    }

    public func saveTravelMode(_ mode: TravelMode) {
        defaults.set(mode.rawValue, forKey: modeKey)
    }

    // Stores written before these keys existed simply return nil → locale defaults apply.
    public func loadTimeFormat() -> TimeFormat? {
        defaults.string(forKey: timeFormatKey).flatMap(TimeFormat.init(rawValue:))
    }

    public func saveTimeFormat(_ format: TimeFormat) {
        defaults.set(format.rawValue, forKey: timeFormatKey)
    }

    public func loadTemperatureUnit() -> TemperatureUnit? {
        defaults.string(forKey: temperatureKey).flatMap(TemperatureUnit.init(rawValue:))
    }

    public func saveTemperatureUnit(_ unit: TemperatureUnit) {
        defaults.set(unit.rawValue, forKey: temperatureKey)
    }
}

// MARK: - State types

public enum LocationSource: Sendable, Equatable {
    case device
    /// Typed or picked by the user — shown in the warning tint wherever it appears.
    case manual

    /// True when the value came from the user rather than the device. Views tint anything
    /// edited amber instead of captioning it: the words cost width the pills do not have.
    public var isEdited: Bool { self == .manual }
}

public struct PlannerLocation: Sendable, Equatable {
    public static let unnamedPlace = "Current location"

    public var label: String
    /// Nearest town / city from the API, when it could name the place.
    public var city: String?
    /// What the user typed or picked, for a manual location.
    public var typedText: String?
    public var coordinate: Coordinate
    public var source: LocationSource
    /// A device fix whose name is still on its way. The place is usable without it.
    public var isNaming: Bool

    public init(
        label: String, city: String? = nil, typedText: String? = nil, coordinate: Coordinate, source: LocationSource,
        isNaming: Bool = false
    ) {
        self.label = label
        self.city = city
        self.typedText = typedText
        self.coordinate = coordinate
        self.source = source
        self.isNaming = isNaming
    }

    /// The label is only the coordinate fallback — no place name is known.
    public var isCoordinateOnly: Bool {
        label.trimmingCharacters(in: .whitespaces).isEmpty || Format.isCoordinateLabel(label)
    }

    /// TOP pill: the place name, or labelled coordinates in mono when there is none. While the
    /// name is on its way it says so in words: a second of raw coordinates explains nothing.
    public var pillText: String {
        guard isCoordinateOnly else { return label }
        return isNaming ? Self.unnamedPlace : Format.pillCoordinates(coordinate)
    }

    /// BOTTOM sheet, results header and the "Locating you · …" step: the nearest town / city for
    /// a device fix; for a manual location what the user picked (label → city → typed text).
    /// Never raw coordinates.
    public var placeName: String {
        let candidates: [String?]
        switch source {
        case .device: candidates = [city, isCoordinateOnly ? nil : label]
        case .manual: candidates = [isCoordinateOnly ? nil : label, city, typedText]
        }
        let name = candidates
            .compactMap { $0?.trimmingCharacters(in: .whitespacesAndNewlines) }
            .first { !$0.isEmpty && !Format.isCoordinateLabel($0) }
        return name ?? Self.unnamedPlace
    }
}

public enum TimeSource: Sendable, Equatable {
    case device
    case manual

    /// See LocationSource.isEdited.
    public var isEdited: Bool { self == .manual }
}

public enum SheetDetent: Sendable, Equatable {
    case half, full
}

/// A short message over the map. Only a `.problem` is drawn in the warning colour.
public struct Toast: Sendable, Equatable {
    public enum Kind: Sendable {
        /// Something the person asked for was done ("Address copied").
        case confirmation
        /// Something failed. It goes when a later request works.
        case problem
    }

    public var message: String
    public var kind: Kind

    public init(_ message: String, kind: Kind) {
        self.message = message
        self.kind = kind
    }

    public var isProblem: Bool { kind == .problem }
}

/// The inputs a plan depends on besides the stops. The live clock ticking does not count —
/// only the user moving the time setter does, or learning that the clock was the wrong one.
public struct PlanBasis: Sendable, Equatable {
    public var mode: TravelMode
    public var timeOverride: WallClock?
    /// How far the clock that "now" was read on is from GMT, in seconds; nil for a chosen time.
    public var clockOffset: Int?
}

public enum PlannerPhase: Sendable, Equatable {
    case needsLocation, locating, idle, thinking, results
    /// "Plan my day": waiting for the plan, then showing it.
    case planning, plan
}

public struct PlannerStep: Sendable, Equatable, Identifiable {
    public var id: Int
    public var text: String
    /// Active steps get the accent ring + glow; pending ones are muted.
    public var isActive: Bool
}

/// A venue plus everything the row / pin / detail card renders, derived for the planning time.
public struct VenuePresentation: Sendable, Equatable, Identifiable {
    public var venue: Venue
    public var indexText: String
    public var hours: DerivedHours
    public var barSegments: [HoursBarSegment]
    public var distanceText: String
    /// Straight-line walking estimate from the search response.
    public var walkText: String
    /// Time for the chosen travel mode: routed minutes once known (`7 min`, `≈7 min` when
    /// estimated); until then `≈6 min` for walking or `…` for driving.
    public var travelText: String
    public var travelMode: TravelMode
    public var isSelected: Bool
    /// Ticked for "Plan my day".
    public var isInDay: Bool = false
    /// Visiting order while a plan is shown.
    public var planOrder: Int?
    /// A plan is shown and this venue is not part of it.
    public var isDimmed: Bool = false

    public var id: String { venue.id }
    /// What the map badge prints: the visiting order in a plan, the list index otherwise.
    public var badgeText: String { planOrder.map(Format.index) ?? indexText }
}

// MARK: - Model

/// The single state machine behind every screen (design README § State):
/// needsLocation → locating → idle → thinking → results.
@MainActor
@Observable
public final class PlannerModel {
    /// Design 2b's heights. `idle` is the one deviation: the mockup's 150 predates the weather
    /// chip and the About · Legal footer, which do not fit in it.
    public static let sheetHeights = (idle: 210.0, thinking: 170.0, results: 320.0, selected: 440.0, full: 640.0)
    public static let quickPrompts: [(chip: String, prompt: String)] = [
        ("Bike", "I want to bike today"),
        ("Museums", "I want to go see museums today"),
        ("Eat now", "I'm here and I want to eat"),
        ("Explore", "I'm travelling — what's around me?"),
    ]
    public static let quickLocations = ["Lisbon", "Porto", "Barcelona"]
    public static let maxDayStops = 8
    public static let minDayStops = 2

    // Inputs
    public var prompt = ""
    public var locationText = ""

    // State
    public private(set) var location: PlannerLocation?
    public private(set) var isLocating = false
    /// Toast copy for State B: a GPS fix, or a typed place being looked up.
    public private(set) var locatingMessage = "Finding where you are…"
    public private(set) var isThinking = false
    public private(set) var result: VenueSearchResponse?
    public private(set) var selectedVenueID: String?
    public private(set) var sheet: SheetDetent = .half
    public private(set) var context: ContextResponse?
    public private(set) var locationError: String?
    /// The last try at the device location was refused. iOS asks only once, so from then on the
    /// button that helps is "Open Settings", not another try that silently does nothing.
    public private(set) var locationDenied = false
    public private(set) var searchError: String?
    public private(set) var radius: Radius
    public private(set) var travelMode: TravelMode
    public private(set) var timeFormat: TimeFormat
    /// Independent of KM · MI.
    public private(set) var temperatureUnit: TemperatureUnit
    /// Routed times for the current result set and mode, by venue id.
    public private(set) var travelTimes: [String: TravelTime] = [:]
    /// The current moment. What a clock shows at it depends on whose clock is asked.
    private var now: Date
    /// The zone this phone's clock is set to.
    public private(set) var deviceTimeZone: TimeZone
    /// The zone of the place being planned, once the API has said which; nil until then.
    public private(set) var placeTimeZone: TimeZone?
    /// A day and time the user chose. Always the clock at the place, whatever zone that is.
    public private(set) var timeOverride: WallClock?

    // Plan my day
    /// Venue ids ticked for the day, in the order they were picked.
    public private(set) var daySelection: [String] = []
    public private(set) var isPlanning = false
    public private(set) var plan: DayPlan?
    /// What the shown plan was made with; see `isPlanStale`.
    public private(set) var planBasis: PlanBasis?
    /// Making the link "Share plan" hands to the share sheet.
    public private(set) var isSharingPlan = false
    /// The change-location sheet is open over an existing location. Nothing is reset until a
    /// new location actually resolves.
    public private(set) var isChangingLocation = false
    /// Quiet toast: plan / sharing errors, a failed device retry while a location exists, "Address copied".
    public private(set) var toast: Toast?

    /// Camera rules for the (always freely pannable) map: framing, re-centre, reveal.
    public let camera = MapCameraModel()

    @ObservationIgnored private let api: OdysseyAPI
    @ObservationIgnored private let locator: LocationProviding
    @ObservationIgnored private let preferences: PreferencesStoring
    /// `dateKey` is the day the hours were asked for; nil while a search still waits to be sent.
    @ObservationIgnored private var lastSearch: (prompt: String, dateKey: String?)?
    @ObservationIgnored private var lastSearchRadiusMeters: Double?
    @ObservationIgnored private var lastRunRadiusMeters: Double?
    // Bumped whenever in-flight work becomes stale, so late responses are dropped.
    @ObservationIgnored private var searchGeneration = 0
    @ObservationIgnored private var locationGeneration = 0
    @ObservationIgnored private var radiusGeneration = 0
    @ObservationIgnored private var travelGeneration = 0
    @ObservationIgnored private var planGeneration = 0
    @ObservationIgnored private var contextGeneration = 0
    @ObservationIgnored private let radiusDebounce: Duration
    /// The first answer about the place, its time zone included, is on its way.
    @ObservationIgnored private var isPlaceClockPending = false
    /// One timer for each search or plan waiting for that answer; it ends them early.
    @ObservationIgnored private var placeClockWaits: [Task<Void, Never>] = []
    @ObservationIgnored private let placeClockWait: Duration

    /// How long a search waits to learn what time it is in a typed place.
    public nonisolated static let placeClockWait: Duration = .seconds(3)

    public init(
        api: OdysseyAPI,
        locator: LocationProviding,
        preferences: PreferencesStoring = UserDefaultsPreferences(),
        now: Date = Date(),
        deviceTimeZone: TimeZone = .current,
        defaultUnits: UnitSystem = .default(),
        defaultTimeFormat: TimeFormat = .default(),
        defaultTemperature: TemperatureUnit = .default(),
        radiusDebounce: Duration = .milliseconds(400),
        placeClockWait: Duration = PlannerModel.placeClockWait
    ) {
        self.api = api
        self.locator = locator
        self.preferences = preferences
        self.now = now
        self.deviceTimeZone = deviceTimeZone
        self.radiusDebounce = radiusDebounce
        self.placeClockWait = placeClockWait
        self.travelMode = preferences.loadTravelMode() ?? .walk
        self.timeFormat = preferences.loadTimeFormat() ?? defaultTimeFormat
        // Never inferred from a stored "mi": older stores fall back to the locale.
        self.temperatureUnit = preferences.loadTemperatureUnit() ?? defaultTemperature
        // First run: units follow the locale (US / UK → miles); afterwards the saved choice wins.
        self.radius = preferences.loadRadius()?.snapped() ?? defaultUnits.defaultRadius
    }

    // MARK: Derived

    public var phase: PlannerPhase {
        if location == nil { return isLocating ? .locating : .needsLocation }
        if isThinking { return .thinking }
        if isPlanning { return .planning }
        if plan != nil { return .plan }
        return result == nil ? .idle : .results
    }

    public var needsLocation: Bool { phase == .needsLocation }
    public var hasLocation: Bool { location != nil }
    public var isIdle: Bool { phase == .idle }
    /// Results exist (they stay underneath while a plan is made or shown).
    public var hasResults: Bool { result != nil && !isThinking }
    public var isShowingPlan: Bool { phase == .plan }
    public var hasSelection: Bool { selectedVenue != nil }
    /// The map is dimmed and blurred until a location is known.
    public var isMapDimmed: Bool { location == nil }

    /// The "KM · MI" choice. Distances, radius, radar label and weather all follow it.
    public var unitSystem: UnitSystem { UnitSystem(radius.unit) }
    public var temperatureText: String { Format.temperature(context?.weather, unit: temperatureUnit) }
    /// `16° · Cloudy` for the idle sheet's weather chip; nil without a reading.
    public var weatherChipText: String? {
        guard let weather = context?.weather else { return nil }
        return "\(Format.temperature(weather, unit: temperatureUnit)) · \(weather.condition)"
    }
    /// `14:20` / `2:20 PM`
    public var planningClockText: String { planningTime.clockText(timeFormat) }
    public var sunsetText: String? { context?.daylight.map { Format.clock($0.sunset, timeFormat) } }

    public func setTimeFormat(_ format: TimeFormat) {
        guard format != timeFormat else { return }
        timeFormat = format
        preferences.saveTimeFormat(format)
    }

    public func setTemperatureUnit(_ unit: TemperatureUnit) {
        guard unit != temperatureUnit else { return }
        temperatureUnit = unit
        preferences.saveTemperatureUnit(unit)
    }

    /// What this phone's own clock reads. For anything about the place, use `placeTime`.
    public var deviceTime: WallClock { WallClock(date: now, in: deviceTimeZone) }
    /// Now, on the clocks at the place: opening hours, "today" and daylight are about the place,
    /// not about where the phone is. Until the zone is known, the phone's own clock stands in.
    public var placeTime: WallClock { WallClock(date: now, in: placeTimeZone ?? deviceTimeZone) }
    public var planningTime: WallClock { timeOverride ?? placeTime }

    /// The clocks at the place read something else than this phone at the planning time, so a time
    /// on screen needs its place beside it. Two zones with the same clock do not count.
    public var placeClockDiffers: Bool {
        guard let placeTimeZone else { return false }
        let moment = planningTime.date(in: placeTimeZone) ?? now
        return placeTimeZone.secondsFromGMT(for: moment) != deviceTimeZone.secondsFromGMT(for: moment)
    }

    /// `3:06 PM in Lisbon` when `placeClockDiffers`, otherwise nil: at home it goes without saying.
    public var placeClockText: String? {
        guard placeClockDiffers, let location else { return nil }
        let place = location.city?.isEmpty == false ? location.city! : location.placeName
        return place == PlannerLocation.unnamedPlace ? "\(planningClockText) local time" : "\(planningClockText) in \(place)"
    }

    public var timeSource: TimeSource { timeOverride == nil ? .device : .manual }

    public var selectedVenue: VenuePresentation? {
        venues.first { $0.isSelected }
    }

    public var venues: [VenuePresentation] {
        guard let result, hasResults else { return [] }
        let now = planningTime.minutesOfDay
        let shownPlan = phase == .plan ? plan : nil
        return result.venues.enumerated().map { offset, venue in
            let walkMinutes = venue.walkMinutes > 0 ? venue.walkMinutes : Format.walkMinutes(forMeters: venue.distanceMeters)
            let routed = travelTimes[venue.id]
            let travelText: String
            if let routed {
                travelText = Format.travel(minutes: routed.minutes, estimated: routed.estimated)
            } else {
                travelText = travelMode == .walk ? Format.travel(minutes: walkMinutes, estimated: true) : "…"
            }
            let order = shownPlan?.stops.firstIndex { $0.id == venue.id }.map { shownPlan?.stops[$0].order ?? $0 + 1 }
            return VenuePresentation(
                venue: venue,
                indexText: Format.index(offset + 1),
                hours: HoursLogic.derive(venue.hours, at: now, timeFormat: timeFormat),
                barSegments: HoursLogic.barSegments(venue.hours),
                // The travelled distance for the mode once routed, straight-line until then.
                distanceText: Format.distance(meters: routed?.distanceMeters ?? venue.distanceMeters, unit: radius.unit),
                walkText: Format.walk(minutes: walkMinutes),
                travelText: travelText,
                travelMode: travelMode,
                isSelected: venue.id == selectedVenueID,
                isInDay: daySelection.contains(venue.id),
                planOrder: order.map { $0 > 0 ? $0 : 1 },
                isDimmed: shownPlan != nil && order == nil
            )
        }
    }

    /// Map padding for the current sheet height, so framed pins are never under the chrome.
    public var mapPadding: MapPadding { camera.padding(forSheetHeight: sheetHeight) }

    public var nowMarker: Double { HoursLogic.nowMarker(at: planningTime.minutesOfDay) }

    /// Sheet heights from the design: idle 150 · thinking 170 · results 320 · +selected 440 · full 640.
    public var sheetHeight: Double {
        switch phase {
        case .needsLocation, .locating: return 0
        case .thinking, .planning: return Self.sheetHeights.thinking
        case .idle: return sheet == .full ? Self.sheetHeights.full : Self.sheetHeights.idle
        case .plan:
            return sheet == .full ? Self.sheetHeights.full : Self.sheetHeights.results
        case .results:
            if sheet == .full { return Self.sheetHeights.full }
            return hasSelection ? Self.sheetHeights.selected : Self.sheetHeights.results
        }
    }

    public var steps: [PlannerStep] {
        if isPlanning {
            return [
                PlannerStep(id: 0, text: "Measuring the roads between your picks", isActive: true),
                PlannerStep(id: 1, text: "Working out how long each deserves", isActive: true),
                PlannerStep(id: 2, text: "Closing the loop back to you", isActive: false),
            ]
        }
        guard isThinking else { return [] }
        return [
            PlannerStep(id: 0, text: "Understanding “\(lastSearch?.prompt ?? prompt)”", isActive: true),
            PlannerStep(id: 1, text: "Locating you · \(location?.placeName ?? PlannerLocation.unnamedPlace)", isActive: true),
            PlannerStep(id: 2, text: "Checking today’s hours across nearby venues", isActive: false),
        ]
    }

    /// Minutes of daylight left at the planning time, re-derived locally as the time setter moves.
    public var daylightRemainingMinutes: Int? {
        guard let daylight = context?.daylight, let sunset = HoursLogic.minutes(daylight.sunset) else { return nil }
        return max(0, sunset - planningTime.minutesOfDay)
    }

    // MARK: Location

    /// State A → B → C. Called on launch, from "Allow location access", and from the
    /// change-location sheet — where a failure keeps everything and only shows a toast.
    ///
    /// The position is all a search needs, so the place is usable as soon as the phone knows it.
    /// Its name, time zone and weather follow, side by side, and hold nothing up.
    public func useDeviceLocation() async {
        guard !isLocating else { return }
        locationGeneration += 1
        let generation = locationGeneration
        isLocating = true
        locatingMessage = "Finding where you are…"
        locationError = nil
        locationDenied = false

        let coordinate: Coordinate
        do {
            coordinate = try await locator.currentLocation()
        } catch {
            guard generation == locationGeneration else { return }
            isLocating = false
            locationDenied = (error as? LocationError) == .denied
            if location != nil {
                toast = Toast(Self.message(forLocation: error), kind: .problem)
            } else {
                locationError = Self.message(forLocation: error)
            }
            return
        }
        guard generation == locationGeneration else { return }
        isLocating = false
        setLocation(PlannerLocation(
            label: Format.coordinateLabel(coordinate), coordinate: coordinate, source: .device, isNaming: true
        ))
        async let name: Void = nameLocation(coordinate)
        async let context: Void = refreshContext()
        _ = await (name, context)
    }

    /// Best-effort: the coordinates are what matters. Never through `setLocation`, which would
    /// clear a search somebody has already made from here.
    private func nameLocation(_ coordinate: Coordinate) async {
        let named = try? await api.reverseGeocode(coordinate)
        // Another place was chosen meanwhile: it has a name of its own.
        guard var current = location, current.isNaming, current.coordinate == coordinate else { return }
        current.label = named?.label ?? current.label
        current.city = named?.city
        current.isNaming = false
        location = current
    }

    /// "Set" in the location gate, or Return in its field.
    public func submitLocationText() async {
        await resolveLocation(locationText)
    }

    /// Location chips submit immediately.
    public func pickLocation(_ name: String) async {
        locationText = name
        await resolveLocation(name)
    }

    private func resolveLocation(_ text: String) async {
        let query = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty, !isLocating else { return }
        locationGeneration += 1
        let generation = locationGeneration
        isLocating = true
        locatingMessage = "Finding \(query)…"
        locationError = nil

        do {
            let matches = try await api.searchLocations(query: query)
            guard generation == locationGeneration else { return }
            isLocating = false
            guard let best = matches.first else {
                locationError = APIError.notFound(code: "location_not_found", message: "").userMessage
                return
            }
            setLocation(PlannerLocation(label: best.label, city: best.city, typedText: query, coordinate: best.coordinate, source: .manual))
            await refreshContext()
        } catch {
            guard generation == locationGeneration else { return }
            isLocating = false
            locationError = Self.message(for: error)
        }
    }

    /// Only a successfully resolved location gets here — the one place where results, the day
    /// selection and the plan are cleared and the map recentres. What is learned about the same
    /// place afterwards (its name, zone, weather) must not come through here again. Callers ask
    /// for the context next.
    private func setLocation(_ new: PlannerLocation) {
        if location != nil { clearForNewLocation() }
        location = new
        locationText = ""
        isChangingLocation = false
        placeTimeZone = nil
        isPlaceClockPending = true
        clearProblem()
        camera.setUser(new.coordinate, radiusMeters: radius.meters)
    }

    private func clearForNewLocation() {
        searchGeneration += 1
        invalidateTravelTimes()
        invalidatePlan()
        isThinking = false
        result = nil
        selectedVenueID = nil
        daySelection = []
        context = nil
        lastSearch = nil
        searchError = nil
        sheet = .half
    }

    /// The location pill / "Change": opens the change-location sheet. Nothing is reset.
    public func beginChangeLocation() {
        guard location != nil else { return }
        locationText = ""
        locationError = nil
        isChangingLocation = true
    }

    /// Cancel or swipe-down: closes the sheet with no state change. A lookup still in flight is
    /// abandoned.
    public func cancelChangeLocation() {
        guard isChangingLocation else { return }
        isChangingLocation = false
        if isLocating {
            locationGeneration += 1
            isLocating = false
        }
        locationText = ""
        locationError = nil
    }

    /// Quiet confirmations from the UI ("Address copied").
    public func showToast(_ message: String) {
        toast = Toast(message, kind: .confirmation)
    }

    public func dismissToast() {
        toast = nil
    }

    /// Something the person asked for worked, so what went wrong before it is over.
    private func clearProblem() {
        if toast?.isProblem == true { toast = nil }
    }

    // MARK: Search

    /// Enter / arrow button. An empty prompt does nothing.
    public func submit() async {
        await run(prompt, keepingDaySelection: false)
    }

    /// Suggestion chips fill the prompt and submit immediately.
    public func runQuick(_ text: String) async {
        await run(text, keepingDaySelection: false)
    }

    /// The last search failed and "Try again" can repeat it as it was asked.
    public var canRetrySearch: Bool { searchError != nil && lastSearch != nil }

    /// "Try again" after a failed search: the same question (whatever has been typed since), where
    /// and when it now applies, with the ticks kept.
    public func retrySearch() async {
        guard canRetrySearch, let lastSearch else { return }
        await run(lastSearch.prompt)
    }

    /// A user-initiated search starts a new day selection. Internal re-runs of the same query
    /// (another date, another radius) keep the ticks of venues that are still in the results.
    private func run(_ text: String, keepingDaySelection: Bool = true) async {
        let query = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !query.isEmpty, location != nil else { return }

        searchGeneration += 1
        let generation = searchGeneration
        prompt = query
        lastSearch = (query, nil)
        isThinking = true
        result = nil
        selectedVenueID = nil
        searchError = nil
        invalidateTravelTimes()
        invalidatePlan()
        if !keepingDaySelection { daySelection = [] }

        await waitForPlaceClock()
        guard generation == searchGeneration, let location else { return }
        let time = planningTime
        lastSearch = (query, time.dateKey)
        lastSearchRadiusMeters = radius.meters
        let radiusChanged = lastRunRadiusMeters.map { $0 != radius.meters } ?? false
        lastRunRadiusMeters = radius.meters

        let request = VenueSearchRequest(
            // A coordinate-only label tells the LLM nothing the lat / lng do not.
            location: SearchLocation(
                lat: location.coordinate.lat, lng: location.coordinate.lng,
                label: location.isCoordinateOnly ? nil : String(location.label.prefix(120))
            ),
            localTime: time.localTimeString,
            radius: radius,
            query: String(query.prefix(200)),
            timeFormat: timeFormat
        )

        do {
            let response = try await api.searchVenues(request)
            guard generation == searchGeneration else { return }
            clearProblem()
            result = response
            sheet = .half
            let ids = Set(response.venues.map(\.id))
            daySelection.removeAll { !ids.contains($0) }
            camera.showResults(response.venues.map(\.location), includingRadar: radiusChanged)
        } catch is CancellationError {
            guard generation == searchGeneration else { return }
        } catch {
            guard generation == searchGeneration else { return }
            searchError = Self.message(for: error)
        }
        isThinking = false
        if result != nil { await refreshTravelTimes() }
    }

    // MARK: Plan my day

    /// Travel mode or planning time changed since the plan was made, or it was made before we
    /// knew what time it is at the place: amber "Plan is out of date" + "Re-plan". Never
    /// refetched automatically; switching back clears it.
    public var isPlanStale: Bool {
        guard plan != nil, let planBasis else { return false }
        return planBasis != currentBasis
    }

    /// The offset and not the zone: at home the zone often arrives a moment after a plan, and one
    /// that reads the same as the phone changes nothing.
    private var currentBasis: PlanBasis {
        PlanBasis(
            mode: travelMode, timeOverride: timeOverride,
            clockOffset: timeOverride == nil ? (placeTimeZone ?? deviceTimeZone).secondsFromGMT(for: now) : nil
        )
    }

    public func isInDay(_ venueID: String) -> Bool { daySelection.contains(venueID) }
    public var dayLimitReached: Bool { daySelection.count >= Self.maxDayStops }
    public var canPlanDay: Bool { daySelection.count >= Self.minDayStops && !isPlanning }
    /// `Plan my day`, or `Plan my day · 3` once it is enabled.
    public var planButtonTitle: String {
        daySelection.count >= Self.minDayStops ? "Plan my day · \(daySelection.count)" : "Plan my day"
    }
    /// Mono hint under the list once the limit is hit.
    public var dayLimitHint: String? { dayLimitReached ? "\(Self.maxDayStops) stops max" : nil }

    /// The row checkbox and the detail card's "Add to day" toggle. Independent of focusing a
    /// row. Returns false when the 8-stop limit refused the tick.
    @discardableResult
    public func toggleDaySelection(_ venueID: String) -> Bool {
        if let index = daySelection.firstIndex(of: venueID) {
            daySelection.remove(at: index)
            return true
        }
        guard result?.venues.contains(where: { $0.id == venueID }) == true, !dayLimitReached else { return false }
        daySelection.append(venueID)
        return true
    }

    /// What goes to POST /v1/plans, or nil when fewer than two stops are ticked.
    public var planRequest: PlanRequest? {
        guard let location, let result else { return nil }
        let stops = daySelection.compactMap { id in result.venues.first { $0.id == id } }
        guard stops.count >= Self.minDayStops else { return nil }
        let label = location.placeName == PlannerLocation.unnamedPlace ? nil : String(location.placeName.prefix(120))
        return PlanRequest(
            origin: PlanOrigin(lat: location.coordinate.lat, lng: location.coordinate.lng, label: label),
            localTime: planningTime.localTimeString,
            mode: travelMode,
            timeFormat: timeFormat,
            stops: stops.prefix(Self.maxDayStops).map(PlanRequestStop.init(venue:))
        )
    }

    /// "Plan my day" and "Re-plan". Errors surface as the quiet toast; stale answers are dropped.
    public func planDay() async {
        guard !isPlanning, planRequest != nil else { return }
        planGeneration += 1
        let generation = planGeneration
        isPlanning = true
        toast = nil

        await waitForPlaceClock()
        guard generation == planGeneration else { return }
        guard let request = planRequest, let origin = location?.coordinate else {
            isPlanning = false
            return
        }
        let basis = currentBasis

        do {
            let answer = try await api.plan(request)
            guard generation == planGeneration else { return }
            plan = answer.plan
            planBasis = basis
            selectedVenueID = nil
            sheet = .full
            camera.showPlan(route: answer.plan.route(from: origin))
        } catch {
            guard generation == planGeneration else { return }
            // A failed re-plan keeps the (stale) plan on screen, and the ticks for another try.
            if !(error is CancellationError) { toast = Toast(Self.message(for: error), kind: .problem) }
        }
        isPlanning = false
    }

    /// "Back to results": the plan goes, the ticks stay.
    public func backToResults() {
        guard plan != nil || isPlanning else { return }
        invalidatePlan()
        selectedVenueID = nil
        sheet = .half
        camera.showResultsAgain()
    }

    /// Tapping a stop card focuses it on the map.
    public func focusPlanStop(_ stopID: String) {
        guard let stop = plan?.stops.first(where: { $0.id == stopID }) else { return }
        selectedVenueID = selectedVenueID == stopID ? nil : stopID
        if selectedVenueID != nil { camera.reveal(stop.location) }
    }

    /// The loop drawn on the map while a plan is shown.
    public var planRoute: [Coordinate] {
        guard phase == .plan, let plan, let origin = location?.coordinate else { return [] }
        return plan.route(from: origin)
    }

    public var planPresentation: PlanPresentation? {
        guard phase == .plan, let plan else { return nil }
        return PlanPresentation(plan: plan, unit: radius.unit, timeFormat: timeFormat, focusedStopID: selectedVenueID)
    }

    /// What the plan is called wherever it is sent: what was asked for and which day, the
    /// two things anyone deciding whether to follow it needs. "Museums · Sat 19 Dec".
    public var planTitle: String {
        let day = Format.planDate(plan?.date ?? "")
        let intent = result?.intent.label ?? ""
        return intent.isEmpty ? day : "\(intent) · \(day)"
    }

    /// Makes the link "Share plan" hands to the share sheet. Returns nil (and shows the toast)
    /// on failure. Sends the stops and their times only: the plan's origin, which is where this
    /// person is standing, stays on the phone.
    public func sharePlanLink() async -> URL? {
        guard !isSharingPlan, let plan else { return nil }
        isSharingPlan = true
        defer { isSharingPlan = false }
        do {
            let created = try await api.createPlanLink(title: planTitle, plan: PlanLinkPlan(plan))
            guard let url = URL(string: created.shareUrl) else {
                toast = Toast(APIError.decoding(message: "No link came back.").userMessage, kind: .problem)
                return nil
            }
            clearProblem()
            return url
        } catch {
            if !(error is CancellationError) { toast = Toast(Self.message(for: error), kind: .problem) }
            return nil
        }
    }

    private func invalidatePlan() {
        planGeneration += 1
        plan = nil
        planBasis = nil
        isPlanning = false
    }

    // MARK: Travel times

    /// WALK / DRIVE. Re-times the venues on screen; the search itself is not re-run.
    public func setTravelMode(_ mode: TravelMode) async {
        guard mode != travelMode else { return }
        travelMode = mode
        preferences.saveTravelMode(mode)
        invalidateTravelTimes()
        await refreshTravelTimes()
    }

    /// Routed times from the user's real position to every venue shown. Stale answers (another
    /// mode, another result set, another position) are dropped; on error the fallback text stays.
    public func refreshTravelTimes() async {
        guard let origin = location?.coordinate, let venues = result?.venues, !venues.isEmpty else { return }
        travelGeneration += 1
        let generation = travelGeneration
        let mode = travelMode
        let request = TravelTimesRequest(
            origin: origin, mode: mode,
            destinations: venues.prefix(25).map { TravelDestination(id: $0.id, lat: $0.location.lat, lng: $0.location.lng) }
        )

        guard let response = try? await api.travelTimes(request),
              generation == travelGeneration, response.mode == travelMode
        else { return }
        travelTimes = Dictionary(response.results.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
    }

    private func invalidateTravelTimes() {
        travelGeneration += 1
        travelTimes = [:]
    }

    /// Google Maps directions from the user's position to a venue, for the chosen mode.
    public func directionsURL(for venue: Venue) -> URL? {
        guard let origin = location?.coordinate else { return URL(string: venue.googleMapsUrl) }
        return Format.directionsURL(origin: origin, venue: venue, mode: travelMode)
    }

    /// "New request": clears prompt and results, keeps the location.
    public func newRequest() {
        searchGeneration += 1
        invalidateTravelTimes()
        invalidatePlan()
        daySelection = []
        prompt = ""
        result = nil
        isThinking = false
        selectedVenueID = nil
        searchError = nil
        lastSearch = nil
        sheet = .half
        camera.clearResults()
    }

    // MARK: Selection & sheet

    /// Row tap and pin tap both toggle; selecting always returns the sheet to half.
    public func toggleSelection(_ venueID: String) {
        guard result?.venues.contains(where: { $0.id == venueID }) == true else { return }
        selectedVenueID = selectedVenueID == venueID ? nil : venueID
        sheet = .half
        // Off-screen selections (the user may have panned away) are animated into view.
        if let selected = result?.venues.first(where: { $0.id == selectedVenueID }) {
            camera.reveal(selected.location)
        }
    }

    /// The glass re-centre button, shown once the user has panned away.
    public func recenterMap() {
        camera.recenter()
    }

    /// The sheet can be pulled up with results, and on the idle screen too: what is under the
    /// prompt grows (somebody else's trip, larger text) and a height that cannot move hides
    /// whatever does not fit.
    public var canResizeSheet: Bool {
        (hasResults || phase == .idle) && !isPlanning
    }

    public func toggleSheet() {
        guard canResizeSheet else { return }
        sheet = sheet == .full ? .half : .full
    }

    public func setSheet(_ detent: SheetDetent) {
        guard canResizeSheet else { return }
        sheet = detent
    }

    // MARK: Time setter

    /// Statuses re-derive locally; only a different *date* needs new opening hours.
    public func setTime(_ time: WallClock) async {
        timeOverride = time
        await planningTimeDidChange()
    }

    /// "Now": back to the live clock at the place.
    public func resetTimeToNow() async {
        timeOverride = nil
        await planningTimeDidChange()
    }

    /// Minute tick from the app, with the zone the phone is in by then: people land. Ignored for
    /// planning while a manual time is set.
    public func tick(_ now: Date, in deviceTimeZone: TimeZone = .current) async {
        guard WallClock(date: now, in: deviceTimeZone) != deviceTime || deviceTimeZone != self.deviceTimeZone else { return }
        self.now = now
        self.deviceTimeZone = deviceTimeZone
        if timeOverride == nil { await planningTimeDidChange() }
    }

    private func planningTimeDidChange() async {
        // A shown plan is never refetched (or wiped by a re-search) behind the user's back.
        guard plan == nil, !isPlanning else { return }
        // A search that has not been sent yet reads the clock when it is.
        guard let lastSearch, let dateKey = lastSearch.dateKey, dateKey != planningTime.dateKey, result != nil || isThinking else { return }
        await refreshContext()
        await run(lastSearch.prompt)
    }

    // MARK: Radius

    /// Sets a radius at once (accessibility steps, tests): persists and re-runs the last search.
    public func setRadius(_ new: Radius) async {
        let snapped = new.snapped()
        guard snapped != radius else { return }
        radiusGeneration += 1
        radius = snapped
        preferences.saveRadius(snapped)
        camera.setRadius(snapped.meters)
        if let lastSearch, result != nil || isThinking {
            await run(lastSearch.prompt)
        }
    }

    /// While the slider moves: the radar resizes live, nothing is searched or saved yet.
    public func previewRadius(_ new: Radius) {
        let snapped = new.snapped()
        guard snapped != radius else { return }
        radius = snapped
        camera.setRadius(snapped.meters, reframe: false)
    }

    /// Slider released: save, then — debounced, so quick successive nudges cost one request —
    /// re-run the current query if results are showing, or just re-frame the radar when idle.
    public func commitRadius() async {
        radiusGeneration += 1
        let generation = radiusGeneration
        preferences.saveRadius(radius)

        try? await Task.sleep(for: radiusDebounce)
        guard generation == radiusGeneration else { return }

        if let lastSearch, result != nil || isThinking {
            guard lastSearchRadiusMeters != radius.meters else { return }
            await run(lastSearch.prompt)
        } else {
            camera.setRadius(radius.meters)
        }
    }

    /// km ↔ mi converts the radius to the nearest sensible step and only reformats — results
    /// stay, no new search.
    public func setUnitSystem(_ units: UnitSystem) {
        guard units != unitSystem else { return }
        radius = radius.converted(to: units.distanceUnit)
        preferences.saveRadius(radius)
        camera.setRadius(radius.meters, reframe: false)
    }

    public func setUnit(_ unit: DistanceUnit) {
        setUnitSystem(UnitSystem(unit))
    }

    // MARK: Context tiles

    public func refreshContext() async {
        guard let location else { return }
        let coordinate = location.coordinate
        contextGeneration += 1
        let generation = contextGeneration
        let fetched = try? await api.context(location: coordinate, localTime: planningTime.localTimeString)
        guard self.location?.coordinate == coordinate else { return }
        // Tiles are decorative: failures just render "—".
        if generation == contextGeneration { context = fetched }

        // The zone is not: once known it stays, and an answer without one takes nothing away.
        // Whatever came of it, there is nothing more to wait for.
        let zone = fetched?.timeZone.flatMap(TimeZone.init(identifier:))
        let isNews = zone != nil && zone != placeTimeZone
        if isNews { placeTimeZone = zone }
        isPlaceClockPending = false
        placeClockWaits.forEach { $0.cancel() }
        placeClockWaits = []
        // Every status follows the new clock by itself. Only another *day* there needs new hours.
        if isNews, timeOverride == nil { await planningTimeDidChange() }
    }

    /// Before a search or a plan in a typed place asks about "now": the zone usually arrives a
    /// moment after the place, and asking with this phone's clock would call open places closed.
    /// Short, because an answer by the wrong clock beats none. Not needed for a time the user
    /// chose, nor where the phone itself is.
    private func waitForPlaceClock() async {
        guard placeTimeZone == nil, timeOverride == nil, location?.source == .manual else { return }
        if !isPlaceClockPending {
            // Answered without a zone (the call failed, say): one more try for this request.
            isPlaceClockPending = true
            Task { await refreshContext() }
        }
        let limit = placeClockWait
        let wait = Task { _ = try? await Task.sleep(for: limit) }
        placeClockWaits.append(wait)
        await wait.value
    }

    // MARK: Messages

    static func message(for error: Error) -> String {
        (error as? APIError)?.userMessage ?? "Something went wrong. Try again."
    }

    static func message(forLocation error: Error) -> String {
        switch error as? LocationError {
        case .denied: return "Location access is off for Odyssey. Type where you are, or turn it on in Settings."
        case .timedOut: return "I couldn’t find where you are in time. Type where you are instead."
        case .unavailable, nil: return "I couldn’t get your location. Tell me where you are."
        }
    }
}
