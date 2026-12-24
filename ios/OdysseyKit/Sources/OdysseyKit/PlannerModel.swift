import Foundation
import Observation

// The app's state machine: Say it, Pick places, Your day. The website's `lib/planner.ts` and
// `android/core`'s PlannerModel are the same machine, with the same names and the same test cases.
//
// Two rules hold everywhere. Nothing a person has (a list, their picks, a day) is taken away before
// what replaces it is there. And an answer that comes late, to a question nobody is asking any more,
// is dropped.
//
// This file: what it knows, the way back, the place, and settings. `PlannerModel+Search`, `+Day` and
// `+Texts` hold the rest.

@MainActor
@Observable
public final class PlannerModel {
    /// A day holds at most this many stops (API limit).
    public nonisolated static let maxStops = 8
    public nonisolated static let minStops = 2
    /// Tapping one searches with exactly these words.
    public nonisolated static let allIdeas = ["Museums", "Food", "A bike ride", "Just explore"]
    /// How many lists stay in memory, each one step back.
    nonisolated static let keptLists = 5
    /// Taps on a stop are gathered for this long, then sent as one.
    public nonisolated static let editWait: Duration = .milliseconds(500)
    /// From this moment on "Still looking" is the honest thing to say.
    public nonisolated static let slowAfter: Duration = .seconds(6)
    /// How long the phone may take once it is allowed to look.
    public nonisolated static let fixDeadline: Duration = .seconds(12)
    /// The longest a search or a plan waits to learn what time it is at a typed place.
    public nonisolated static let zoneWait: Duration = .seconds(3)
    /// Within this distance the time zone and the weather are the same.
    nonisolated static let sameContextMeters = 10_000.0
    nonisolated static let contextMaxAge: TimeInterval = 30 * 60
    /// A search from "where I am" starts anew from there once the person is this far from it.
    nonisolated static let movedOnMeters = 500.0
    /// GPS jitters by a few metres on the spot, and a pin that twitches reads as a fault.
    nonisolated static let minMoveMeters = 15.0
    nonisolated static let stayStep = 15
    nonisolated static let stayRange = 15...480
    /// This long after "Leave", a day for now that nobody has started is late. A chosen time this long
    /// ago is over.
    nonisolated static let lateMinutes = 20
    /// How long a search waits for the phone, when it may look and the last position is from before
    /// Odyssey was closed.
    public nonisolated static let freshFixWait: Duration = .seconds(5)
    /// When everything is closed: so many days ahead are looked at, each at this time.
    nonisolated static let daysAhead = 6
    nonisolated static let morning = 10 * 60
    /// From this long before leaving, the way to the first stop is what a person on the street wants.
    nonisolated static let soonMinutes = 120
    /// Longer after the last stop than this, nobody is still on the way back.
    nonisolated static let homewardMinutes = 12 * 60
    nonisolated static let plainMessageSeconds = 6
    /// A 429 without a `Retry-After`.
    nonisolated static let defaultRetrySeconds: TimeInterval = 30

    // MARK: State

    /// False until `start()`: what is kept on this phone has not been looked at yet.
    public internal(set) var ready = false
    public internal(set) var screen: Screen = .say { didSet { searchingMayHaveChanged() } }
    public internal(set) var sheet: Sheet?

    public internal(set) var place: LocationResult? { didSet { if place != oldValue { changed() } } }
    public internal(set) var placeSource: PlaceSource = .device
    /// The place's time zone. Nil = not known (yet): the phone's clock stands in.
    public internal(set) var zone: String? { didSet { if zone != oldValue { changed() } } }

    public enum Locating: Sendable { case no, asking, finding }
    public internal(set) var locating: Locating = .no
    public internal(set) var locationBlocked = false
    /// Nil until `start()`.
    public internal(set) var permission: LocationPermission?
    public internal(set) var choices: [LocationResult]?
    public internal(set) var placeError: PlaceError?
    public internal(set) var placeBusy = false
    /// What was typed as a place.
    public internal(set) var typed = ""
    /// Said before a place was known.
    public internal(set) var pendingWords: String? { didSet { searchingMayHaveChanged() } }
    /// A far place, waiting for yes or no.
    public internal(set) var pendingPlace: LocationResult?
    /// Where the phone is right now. The place itself never moves with it.
    public internal(set) var here: Coordinate? { didSet { if here != oldValue { onHere?() } } }

    public internal(set) var when: When = .now { didSet { if when != oldValue { changed() } } }
    public internal(set) var reach: Reach = .default { didSet { if reach != oldValue { changed() } } }
    /// How to get around on the day; nil = as in "How far".
    public internal(set) var dayMode: TravelMode? { didSet { if dayMode != oldValue { changed() } } }

    public internal(set) var searches: [Search] = [] { didSet { searchingMayHaveChanged() } }
    /// The one on screen, -1 = none.
    public internal(set) var n = -1 { didSet { searchingMayHaveChanged() } }
    /// The last words said. In memory only.
    public internal(set) var lastWords = ""
    /// Typed on "Say it" and not searched for yet; nil = nothing has been typed. In memory only.
    public internal(set) var typedWords: String?
    /// Whole places, in the order they were added.
    public internal(set) var picks: [Venue] = [] { didSet { if picks != oldValue { changed() } } }
    public internal(set) var openVenueID: String?
    public internal(set) var editStopID: String?
    /// The places picked in another search are listed.
    public var earlierOpen = false

    public internal(set) var day: Day? { didSet { if day != oldValue { changed() } } }
    public internal(set) var draft: Draft? { didSet { if draft != oldValue { changed() } } }
    public enum DayWork: Sendable { case none, making, measuring }
    public internal(set) var dayWork: DayWork = .none { didSet { if dayWork != oldValue { changed() } } }
    public internal(set) var dayError: ApiFailure?

    /// The day the group of a trip sees, for whoever started that trip. Told by `AppModel`.
    public enum GroupPlan: Equatable, Sendable {
        case noTrip
        /// With the last day of the trip, where it has one.
        case hosting(TripPlan?, until: String?)
    }
    public internal(set) var groupPlan: GroupPlan = .noTrip

    public internal(set) var message: Message?
    /// For VoiceOver, politely.
    public internal(set) var announcement = ""
    /// A search or a plan is taking its time.
    public internal(set) var slow = false
    public internal(set) var linking = false
    public internal(set) var exporting = false
    /// A link or a file is ready: show the system's share menu, then call `handedOver`.
    public internal(set) var handOver: HandOver?
    /// What is in the store right now, as far as this model put it there.
    public internal(set) var kept: StoredDay?

    public internal(set) var context: ContextResponse?
    public internal(set) var units: UnitSystem
    public internal(set) var timeFormat: TimeFormat
    public internal(set) var temperatureUnit: TemperatureUnit
    public internal(set) var clock: Date
    /// Advances each second while somebody waits for "try again".
    var countdown = Date.distantPast
    /// The list was last put in order for this time. It does not shuffle under somebody's finger as
    /// the clock moves on.
    var orderAt = WallClock(year: 1970, month: 1, day: 1, hour: 0, minute: 0)

    // MARK: Bookkeeping: what is under way, and what it may still change

    @ObservationIgnored let api: any OdysseyAPI
    /// The way back. `MemoryTrail` in the app.
    public let trail: any Trail
    @ObservationIgnored let location: any DeviceLocation
    @ObservationIgnored let timers: any Timers
    @ObservationIgnored let preferences: any PreferencesStoring
    @ObservationIgnored let dayStore: any DayStore
    @ObservationIgnored let deviceTimeZone: TimeZone
    /// Which launch this is: an entry of another one has nothing to show.
    @ObservationIgnored let run: Int

    @ObservationIgnored var lastSearchID = 0
    @ObservationIgnored var placeSeq = 0
    @ObservationIgnored var contextSeq = 0
    @ObservationIgnored var locateSeq = 0
    @ObservationIgnored var pendingSource: PlaceSource = .typed
    @ObservationIgnored var searchAbort: Abort?
    @ObservationIgnored var planAbort: Abort?
    @ObservationIgnored var planFrom: PlanFrom = .day
    @ObservationIgnored var planHow: (anew: Bool, putBack: LeftOut?) = (false, nil)
    @ObservationIgnored var editAbort: Abort?
    @ObservationIgnored var editTimer: Waiting?
    /// The day and the picks before the first tap that is not answered yet.
    @ObservationIgnored var editBase: Before?
    @ObservationIgnored var placeAbort: Abort?
    @ObservationIgnored var fixTimer: Waiting?
    @ObservationIgnored var slowTimer: Waiting?
    @ObservationIgnored var messageTimer: Waiting?
    @ObservationIgnored var countdownTimer: Waiting?
    @ObservationIgnored var locationWatch: LocationWatch?
    /// Odyssey is not on screen.
    @ObservationIgnored var away = false
    /// How often it has left the screen, and requests that wait until it is back.
    @ObservationIgnored var absences = 0
    @ObservationIgnored var waitingForScreen: [CheckedContinuation<Void, Never>] = []
    /// Of the last few places, so that going back to one asks for nothing.
    @ObservationIgnored var contexts: [(at: Coordinate, answer: ContextResponse, since: Date)] = []
    @ObservationIgnored var contextRequest: Task<Void, Never>?
    /// The same day gets the same link.
    @ObservationIgnored var link: (link: DayLink, of: DayPlan)?
    /// Which row and which stop were open last.
    @ObservationIgnored var lastRow: String?
    @ObservationIgnored var lastStop: String?
    @ObservationIgnored private var wasSearching = false
    @ObservationIgnored private var keepPlanned = false
    /// The last attempt to keep the day did not work: tried again when Odyssey is next on screen.
    @ObservationIgnored private var keepFailed = false
    /// A step back that was asked for here, rather than by the person's own Back.
    @ObservationIgnored private var step: Step?

    /// The person moved, or may be looked for now: what a group trip wants to know.
    @ObservationIgnored var onHere: (@MainActor () -> Void)?
    @ObservationIgnored var onPermissionChange: (@MainActor (LocationPermission) -> Void)?

    enum PlanFrom { case list, day }

    struct Before {
        var day: Day?
        var picks: [Venue]
    }

    /// What the picks and the day stand on. An Undo brings it back with them: once nothing is picked,
    /// nobody is asked before the place is another city, and an old day would begin there.
    struct Ground {
        var place: LocationResult?
        var source: PlaceSource
        var zone: String?
        var when: When
        /// Nil = as in "How far".
        var mode: TravelMode?
    }

    /// Stops that were over and left out, and the day as it was with them: for "Put it back".
    struct LeftOut {
        var picks: [Venue]
        var day: Day
        var draft: Draft?
        /// "Museum of Design is done, so I left it out."
        var text: String
        var link: String
    }

    struct Step {
        /// The screen shows it already.
        var applied: Bool
        var then: (@MainActor () -> Void)?
    }

    public init(
        api: any OdysseyAPI,
        location: any DeviceLocation,
        trail: any Trail = MemoryTrail(),
        timers: any Timers = SystemTimers(),
        preferences: any PreferencesStoring = UserDefaultsPreferences(),
        dayStore: any DayStore = FileDayStore(),
        locale: Locale = .autoupdatingCurrent,
        deviceTimeZone: TimeZone = .autoupdatingCurrent,
        run: Int = .random(in: 1...999_999)
    ) {
        self.api = api
        self.location = location
        self.trail = trail
        self.timers = timers
        self.preferences = preferences
        self.dayStore = dayStore
        self.deviceTimeZone = deviceTimeZone
        self.run = run
        let saved = preferences.load()
        units = saved.units ?? .default(for: locale)
        timeFormat = saved.timeFormat ?? .default(for: locale)
        temperatureUnit = saved.temperatureUnit ?? .default(for: locale)
        clock = timers.now
        reach = saved.reach ?? .default
    }

    // MARK: Beginning

    /// Once, when the app's window is first on screen (while the phone is unlocked: what is kept
    /// cannot be read before): what is kept on this phone, before anything is shown. It asks for no
    /// location and no search.
    public func start() {
        guard !ready else { return }
        tick()
        if let stored = dayStore.load() {
            if stored.isOver(at: timers.now, device: deviceTimeZone) { dayStore.clear() } else { restore(stored) }
        }
        orderAt = chosen
        wasSearching = searching
        ready = true
        finishDraft()

        // "Say it" lies under everything, so that Back from a restored day goes there and not away.
        let present = screen
        screen = .say
        trail.replace(entry())
        if present != .say { go(present) }

        trail.listen { [weak self] in self?.show($0) }
        location.watchPermission { [weak self] in self?.permissionChanged($0) }
        let api = api
        Task { await api.warmUp() }
        if let place {
            if Format.isCoordinateLabel(place.label) { askName(place) }
            loadContext()
        }
    }

    /// The clock moves on. Texts follow it; the day does not.
    public func tick() {
        clock = timers.now
        if keepFailed { changed() }
    }

    // MARK: Messages

    public func tell(_ next: Message) {
        messageTimer?.cancel()
        message = next
        announcement = next.text
        guard let seconds = next.seconds else { return }
        messageTimer = timers.after(.seconds(seconds)) { [weak self] in
            if self?.message?.id == next.id { self?.message = nil }
        }
    }

    func tellPlain(_ text: String) {
        tell(Message(text: text, seconds: Self.plainMessageSeconds, own: true))
    }

    public func dismissMessage() {
        messageTimer?.cancel()
        message = nil
    }

    public func undo() {
        message?.undo?()
    }

    func failure(of error: Error) -> ApiFailure {
        guard let error = error as? APIError else { return ApiFailure(kind: .server) }
        if error.code == "network_error" { return ApiFailure(kind: .offline) }
        if error.code == "connection_lost" { return ApiFailure(kind: .lost) }
        if error.code == "timeout" { return ApiFailure(kind: .timeout) }
        guard error.status == 429 else { return ApiFailure(kind: .server) }
        let retryAt = timers.now.addingTimeInterval(error.retryAfter ?? Self.defaultRetrySeconds)
        countDown(to: retryAt)
        return ApiFailure(kind: .tooMany, retryAt: retryAt)
    }

    private func countDown(to moment: Date) {
        countdownTimer?.cancel()
        countdown = timers.now
        countdownTimer = timers.every(.seconds(1)) { [weak self] in
            guard let self else { return }
            countdown = timers.now
            if countdown >= moment { countdownTimer?.cancel() }
        }
    }

    func startSlow() {
        slowTimer?.cancel()
        slow = false
        slowTimer = timers.after(Self.slowAfter) { [weak self] in self?.slow = true }
    }

    func endSlow() {
        slowTimer?.cancel()
        slow = false
    }

    // MARK: The way back

    func entry() -> Entry {
        Entry(run: run, screen: screen, n: current?.id ?? 0, open: openVenueID != nil, edit: editStopID != nil, sheet: sheet)
    }

    var hasLayer: Bool { sheet != nil || openVenueID != nil || editStopID != nil }

    /// Whatever lies over the screen: an open row, an open stop or a sheet. One at a time.
    func closeLayers() {
        if sheet == .where { leavePlaceForm(goOnFinding: findingOnTheWay) }
        if sheet == .newDay {
            pendingPlace = nil
            pendingWords = nil
        }
        sheet = nil
        openVenueID = nil
        editStopID = nil
    }

    /// Shows a screen. What lies over the present one is replaced, so that Back does not come back
    /// to it.
    func go(_ next: Screen, replace: Bool = false) {
        let replace = replace || hasLayer
        closeLayers()
        screen = next
        put(replace: replace)
    }

    private func openLayer(_ open: () -> Void) {
        let replace = hasLayer
        closeLayers()
        open()
        put(replace: replace)
    }

    private func put(replace: Bool) {
        if replace { trail.replace(entry()) } else { trail.push(entry()) }
    }

    /// Whether `back()` would do anything. False = Back leaves Odyssey.
    public var canGoBack: Bool {
        hasLayer || isBusy || trail.entries.dropLast().contains { canShow($0) && !isRepeat($0) }
    }

    /// Back, however the person asked for it. False = there is nothing to go back to.
    @discardableResult
    public func back() -> Bool {
        canGoBack && trail.back()
    }

    func goBack(applied: Bool, then: (@MainActor () -> Void)? = nil) {
        step = Step(applied: applied, then: then)
        if trail.back() { return }
        step = nil
        if !applied { cancelWork() }
        then?()
    }

    /// Closes what lies over the screen, at once. What is under way there goes on.
    func closeLayer(then: (@MainActor () -> Void)? = nil) {
        guard hasLayer else {
            then?()
            return
        }
        closeLayers()
        findOn()
        goBack(applied: true, then: then)
    }

    /// "Type a place instead", and then nothing typed: the search on screen still needs a place.
    private func findOn() {
        if findingOnTheWay, locating == .no { useDevice() }
    }

    /// It is the step on screen, whatever lies over it. A day that did not come about is none.
    private func isHere(_ e: Entry) -> Bool {
        guard e.screen == screen else { return false }
        switch e.screen {
        case .say, .where: return true
        case .pick: return e.n == (current?.id ?? 0)
        case .day: return day != nil || dayWork == .making
        }
    }

    /// An entry of an earlier launch, a list that is not kept any more, the question about a place
    /// that is known by now.
    private func canShow(_ e: Entry) -> Bool {
        guard e.run == run else { return false }
        if isHere(e) { return true }
        switch e.screen {
        case .say: return true
        case .where: return place == nil
        case .day: return day != nil
        case .pick: return searches.contains { $0.id == e.n && $0.state != .busy && isNear($0.place.coordinate) }
        }
    }

    /// It is what is on screen already: going there would look as if Back did nothing.
    private func isRepeat(_ e: Entry) -> Bool {
        !hasLayer && !e.open && !e.edit && e.sheet == nil && isHere(e)
    }

    /// The trail has arrived somewhere.
    public func show(_ e: Entry?) {
        let own = step
        if let e, !canShow(e) || (own == nil && isRepeat(e) && !isBusy) {
            // Nothing to show there: one more step. Without another one, "Say it" always has something.
            if !trail.back(), !canShow(e) {
                step = nil
                cancelWork()
                closeLayers()
                n = -1
                screen = .say
                trail.replace(entry())
            }
            return
        }
        step = nil
        if own?.applied != true { apply(e) }
        own?.then?()
    }

    var isBusy: Bool { searching || dayWork == .making }

    private func apply(_ e: Entry?) {
        guard let e else { return closeLayers() }
        // Something that only lay over the step was closed: that does not stop what is under way.
        let moved = !isHere(e) || (isBusy && isRepeat(e))
        if moved {
            cancelWork()
            dismissMessage()
            dayError = nil
        }
        closeLayers()
        screen = e.screen
        if moved {
            n = searches.firstIndex { $0.id == e.n } ?? -1
            if e.screen == .pick, let list = current { readyToRead(list) }
        } else {
            findOn()
        }
        // As far as it is still there.
        if e.open, let lastRow, (rows + earlierRows).contains(where: { $0.id == lastRow }) { openVenueID = lastRow }
        if e.edit, let lastStop, day?.response.stops.contains(where: { $0.id == lastStop }) == true { editStopID = lastStop }
        if let sheet = e.sheet, Self.reopened.contains(sheet) { self.sheet = sheet }
    }

    /// Its own words, place and distance; not the time, which has nothing to do with that list.
    private func readyToRead(_ list: Search) {
        reach = list.reach
        if place?.coordinate != list.place.coordinate { changePlace(list.place, list.placeSource) }
        orderAt = chosen
    }

    /// Sheets that need nothing but themselves. A question to answer does not come back by itself.
    private static let reopened: Set<Sheet> = [.where, .when, .reach, .mode, .share, .menu]

    /// The step bar.
    public func goTo(_ next: Screen) {
        if next == .day { return openDay() }
        if next == screen { return closeLayer() }
        if next == .pick {
            if shown == nil {
                guard let last = searches.lastIndex(where: { $0.state == .ok && isNear($0.place.coordinate) }) else { return }
                n = last
            }
            guard let list = current else { return }
            readyToRead(list)
        }
        cancelWork()
        dismissMessage()
        dayError = nil
        go(next)
    }

    public func openSheet(_ name: Sheet) {
        openLayer { sheet = name }
    }

    public func closeSheet() {
        if sheet != nil { closeLayer() }
    }

    /// Escape on a keyboard: closes what is open. False = nothing was.
    @discardableResult
    public func escape() -> Bool {
        guard hasLayer else { return false }
        closeLayer()
        return true
    }

    /// The same row again closes it.
    public func openRow(_ id: String) {
        if openVenueID == id { return closeLayer() }
        lastRow = id
        openLayer { openVenueID = id }
    }

    public func openStop(_ id: String) {
        if editStopID == id { return closeLayer() }
        lastStop = id
        openLayer { editStopID = id }
    }

    // MARK: The place

    private func permissionChanged(_ state: LocationPermission) {
        permission = state
        defer { onPermissionChange?(state) }
        if state == .granted, locating == .asking {
            locating = .finding
            startFixDeadline()
        }
        if state == .denied, locating != .no { return noPlace(blocked: true) }
        if state != .denied, locationBlocked {
            locationBlocked = false
            // Allowed in Settings: that is the answer to the question still on screen.
            if state == .granted, screen == .where || sheet == .where { useDevice() }
        }
    }

    private func startFixDeadline() {
        fixTimer?.cancel()
        fixTimer = timers.after(Self.fixDeadline) { [weak self] in self?.noPlace(blocked: false) }
    }

    /// "Use my location". Nothing runs out while the phone is still asking whether it may.
    public func useDevice() {
        guard locating == .no else { return }
        placeError = nil
        choices = nil
        if permission == .denied { return noPlace(blocked: true) }
        locateSeq += 1
        let seq = locateSeq
        locating = permission == .granted ? .finding : .asking
        if locating == .finding { startFixDeadline() }
        Task {
            do {
                let at = try await location.currentPosition()
                guard seq == locateSeq else { return }
                locationBlocked = false
                here = at
                // Everything works from here on: what the place is called is not worth waiting for.
                setPlace(.unnamed(at), source: .device)
            } catch {
                guard seq == locateSeq else { return }
                noPlace(blocked: error as? LocationError == .denied)
            }
        }
    }

    private func noPlace(blocked: Bool) {
        let onTheWay = findingOnTheWay
        stopFinding()
        if blocked { locationBlocked = true } else { placeError = PlaceError(kind: .noFix) }
        if onTheWay { go(.where, replace: true) }
    }

    /// "Type a place instead".
    public func stopFinding() {
        locateSeq += 1
        fixTimer?.cancel()
        locating = .no
    }

    func leavePlaceForm(goOnFinding: Bool = false) {
        if !goOnFinding { stopFinding() }
        placeAbort?.abort()
        placeAbort = nil
        placeBusy = false
        placeError = nil
        choices = nil
    }

    public func typePlace(_ text: String) {
        let query = String(text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(200))
        leavePlaceForm()
        typed = query
        guard !query.isEmpty else {
            placeError = PlaceError(kind: .empty)
            return
        }
        let abort = Abort()
        placeAbort = abort
        placeBusy = true
        abort.task = Task {
            var results: [LocationResult] = []
            do {
                results = try await api.searchLocations(query: query)
            } catch {
                if abort.aborted { return }
                if (error as? APIError)?.code != "location_not_found" {
                    placeBusy = false
                    placeError = PlaceError(kind: .failed, typed: query, failure: failure(of: error))
                    return
                }
            }
            if abort.aborted { return }
            placeBusy = false
            if results.isEmpty { placeError = PlaceError(kind: .missing, typed: query) }
            else if results.count == 1 { setPlace(results[0]) }
            else { choices = results }
        }
    }

    /// "Type another place", under several with the same name.
    public func typeAnother() {
        choices = nil
    }

    public func setPlace(_ next: LocationResult, source: PlaceSource = .typed) {
        leavePlaceForm()
        // A day can only be in one area, and what is picked is not thrown away without asking.
        guard isNear(next.coordinate) else {
            let words = pendingWords
            openLayer {
                sheet = .newDay
                pendingPlace = next
                pendingSource = source
                pendingWords = words
            }
            return
        }
        usePlace(next, source)
    }

    func usePlace(_ next: LocationResult, _ source: PlaceSource) {
        let words = pendingWords ?? (screen == .pick ? current?.words : nil)
        // Before `pendingWords` goes: a layer that closes takes its own words with it.
        pendingWords = nil
        changePlace(next, source)
        if let words { search(words) }
        else if screen == .where { go(.say, replace: true) }
        else { closeLayer() }
    }

    /// Only the place, and what is known about it. Nobody's list, picks or day.
    func changePlace(_ next: LocationResult, _ source: PlaceSource) {
        placeSeq += 1
        place = next
        placeSource = source
        // The clock and the weather belong to the place that was left.
        context = nil
        zone = nil
        if source == .device {
            // Kept since before Odyssey was closed, it says where the phone was then and not where it is.
            if here != nil { follow() }
            if Format.isCoordinateLabel(next.label) { askName(next) }
        } else {
            unfollow()
        }
        loadContext()
    }

    /// A day keeps its own way to get around, whatever "How far" says by then.
    var ground: Ground { Ground(place: place, source: placeSource, zone: zone, when: when, mode: day == nil ? dayMode : mode) }

    func putBackPlace(_ ground: Ground) {
        guard let before = ground.place, before.coordinate != place?.coordinate || ground.source != placeSource else { return }
        changePlace(before, ground.source)
        zone = zone ?? ground.zone
    }

    func putBack(_ ground: Ground) {
        putBackPlace(ground)
        when = ground.when
        dayMode = ground.mode == reach.mode ? nil : ground.mode
        orderAt = chosen
    }

    private func askName(_ at: LocationResult) {
        let id = placeSeq
        Task {
            // Without one, "Near you" is a name too; the position itself is good.
            if let name = try? await api.reverseGeocode(at.coordinate) { namePlace(id, name) }
        }
    }

    /// The name comes after the search has begun, so it changes the label and nothing else.
    func namePlace(_ id: Int, _ name: LocationResult) {
        guard id == placeSeq, let old = place else { return }
        var named = old
        named.label = name.label
        named.city = name.city
        place = named
        searches = searches.map { search in
            guard search.place == old else { return search }
            var search = search
            search.place = named
            return search
        }
    }

    /// "Start a new day in …": what was picked elsewhere goes, and Undo brings all of it back.
    public func startNewDay() {
        guard let next = pendingPlace else { return }
        let words = pendingWords ?? current?.words
        let base = editBase ?? Before(day: day, picks: picks)
        cancelSearch()
        let before = (ground: ground, screen: screen, searches: searches, n: n)
        stopRequests()
        picks = []
        day = nil
        dayMode = nil
        searches = []
        n = -1
        pendingWords = words
        usePlace(next, pendingSource)
        tell(Message(text: next.shortName.map { "New day in \($0)." } ?? "New day where you are.", undo: { [weak self] in
            guard let self else { return }
            cancelWork()
            searches = before.searches
            n = before.n
            putBack(before.ground)
            putBack(base, showIt: false)
            go(before.screen, replace: true)
        }, own: true))
    }

    public func keepDay() {
        // They have travelled on and mean to stay with this area: from here on it is a place like a
        // typed one.
        if pendingSource == .device, placeSource == .device {
            placeSource = .typed
            unfollow()
        }
        closeSheet()
    }

    // MARK: Weather, daylight and the clock at the place

    func loadContext() {
        guard let at = place?.coordinate else { return }
        contextSeq += 1
        let seq = contextSeq
        let now = timers.now
        if let known = contexts.first(where: { $0.at.distance(to: at) <= Self.sameContextMeters && now.timeIntervalSince($0.since) < Self.contextMaxAge }) {
            contextRequest = nil
            use(known.answer)
            return
        }
        let time = localNow.localTimeString
        contextRequest = Task {
            // A line that is not there interrupts nobody.
            if let answer = try? await api.context(location: at, localTime: time) {
                // Another place by now, or nobody's phone: nothing of this one is kept.
                guard seq == contextSeq else { return }
                // One that does not know the clock there is asked for again the next time.
                if Self.zone(in: answer) != nil { contexts = contexts.suffix(4) + [(at: at, answer: answer, since: now)] }
                use(answer)
            }
            if seq == contextSeq { contextRequest = nil }
        }
    }

    private static func zone(in answer: ContextResponse) -> String? {
        answer.timeZone.flatMap { TimeZone(identifier: $0) == nil ? nil : $0 }
    }

    private func use(_ answer: ContextResponse) {
        context = answer
        // What is not known replaces nothing that is.
        guard let next = Self.zone(in: answer), next != zone else { return }
        let before = localNow
        zone = next
        // Nobody has had time to read the list by the wrong clock.
        if localNow != before { orderAt = chosen }
    }

    /// The phone's own clock is right for where the phone is.
    private var clockKnown: Bool { zone != nil || placeSource == .device || place == nil }

    /// Waits, briefly, until we know what time it is at the place. Asking "what is open" by the
    /// clock in the visitor's hand gets a certain-looking wrong answer: at 7 AM in Los Angeles every
    /// museum in Lisbon was "closed" at 3 in the afternoon. A time the person picked waits too: only
    /// that clock says whether it has passed.
    func zoneReady() async {
        if !clockKnown { await askZone() }
    }

    /// The same for a day that others are to see, also one that starts where the phone is: its clock
    /// would become theirs.
    func groupZoneReady() async {
        if zone == nil, place != nil { await askZone() }
    }

    private func askZone() async {
        // Nothing under way: the last attempt failed, so this is also the moment to ask again.
        if contextRequest == nil { loadContext() }
        if let contextRequest { await timers.wait(for: contextRequest, atMost: Self.zoneWait) }
    }

    /// A chosen time that is over: what is asked for next is asked for now. Says so, when it was.
    func dropPastTime() -> String? {
        guard clockKnown, case .at(let time) = when, time.minutes(to: localNow) > Self.lateMinutes else { return nil }
        when = .now
        return "\(time.clockText(timeFormat)) has passed, so this is for now."
    }

    // MARK: The choices behind the cells

    /// False = that time is over.
    @discardableResult
    public func setWhen(_ next: When) -> Bool {
        if clockKnown, case .at(let time) = next, time.hasPassed(at: localNow) { return false }
        let again = when == next && !startLate
        when = next
        orderAt = chosen
        closeLayer()
        // On the list only the hours change, which nobody hears.
        if screen == .pick {
            var time = "this moment"
            if case .at(let chosen) = next { time = Format.whenInSentence(chosen, now: localNow, timeFormat) }
            announcement = "Hours are now for \(time)."
        }
        if screen == .day, day != nil, !again || dayChanged { plan(from: .day) }
        return true
    }

    /// "Plan the next day": what is said from here on is for then. It can be changed like any other.
    func plan(for next: When) {
        when = next
        orderAt = chosen
    }

    public func setReach(_ next: Reach) {
        let before = Search.Settings(reach: reach, dayMode: dayMode)
        if next == reach { return closeLayer() }
        reach = next
        dayMode = nil
        savePreferences()
        if screen == .pick, let words = current?.words { startSearch(words, before: before) } else { closeLayer() }
    }

    public func setDayMode(_ next: TravelMode) {
        closeLayer()
        if next == mode, !dayChanged { return }
        dayMode = next == reach.mode ? nil : next
        if day != nil { plan(from: .day) }
    }

    // MARK: Settings

    func savePreferences() {
        preferences.save(Preferences(units: units, timeFormat: timeFormat, temperatureUnit: temperatureUnit, reach: reach))
    }

    public func setUnits(_ next: UnitSystem) {
        units = next
        savePreferences()
    }

    public func setTimeFormat(_ next: TimeFormat) {
        timeFormat = next
        savePreferences()
    }

    public func setTemperatureUnit(_ next: TemperatureUnit) {
        temperatureUnit = next
        savePreferences()
    }

    // MARK: The person's own pin

    /// The place is where the phone is, so its pin moves with it.
    var startsHere: Bool { place != nil && placeSource == .device }

    /// Follows the phone while Odyssey is on screen. Only the pin moves: a walk is not a new request.
    func follow() {
        guard !away, locationWatch == nil, permission != .denied else { return }
        locationWatch = location.watch(
            onFix: { [weak self] fix in
                guard let self else { return }
                if let here, here.distance(to: fix.coordinate) < Self.minMoveMeters { return }
                here = fix.coordinate
            },
            onError: { [weak self] error in
                if error == .denied { self?.unfollow() }
            }
        )
    }

    func unfollow() {
        locationWatch?.stop()
        locationWatch = nil
    }

    /// Nobody sees the pin, so nothing asks where it is: not even a place that becomes known now.
    func offScreen() {
        away = true
        absences += 1
        unfollow()
    }

    /// On screen again, maybe days later: a day that is over by now is gone, as when Odyssey is
    /// opened anew.
    func backOnScreen() {
        away = false
        tick()
        if let kept, !isBusy, dayWork == .none, kept.isOver(at: timers.now, device: deviceTimeZone) { dropDay() }
        if startsHere, here != nil { follow() }
        let waiting = waitingForScreen
        waitingForScreen = []
        for goOn in waiting { goOn.resume() }
    }

    // MARK: The day kept on this phone

    /// Gathered: one event can change several of the things that are kept.
    private func changed() {
        guard ready, !keepPlanned else { return }
        keepPlanned = true
        Task {
            keepPlanned = false
            keep()
        }
    }

    private func searchingMayHaveChanged() {
        guard ready, searching != wasSearching else { return }
        wasSearching.toggle()
        changed()
    }

    private func keep() {
        // Only what is certain: a search or a plan under way is not. What was tapped on the day is kept
        // beside it.
        guard !searching, dayWork != .making else { return }
        keepFailed = false
        let picks = editBase?.picks ?? picks
        guard let place, !picks.isEmpty else {
            if kept != nil { dayStore.clear() }
            kept = nil
            return
        }
        let stored = StoredDay(
            changedAt: timers.now, picks: picks, day: day, place: place, placeSource: placeSource,
            zone: zone, when: when, reach: reach, dayMode: dayMode, draft: draft
        )
        keepFailed = !dayStore.save(stored)
        kept = keepFailed ? nil : stored
    }

    private func restore(_ stored: StoredDay) {
        place = stored.place
        placeSource = stored.placeSource
        zone = stored.zone.flatMap { TimeZone(identifier: $0) == nil ? nil : $0 }
        when = stored.when
        reach = stored.reach
        dayMode = stored.dayMode
        picks = stored.picks
        day = stored.day
        kept = stored
        screen = stored.day != nil && !dayChanged ? .day : .say
    }

    /// Tapped just before Odyssey was closed, and not answered. It is worked out now, without a word.
    private func finishDraft() {
        guard let kept, let day = kept.day, let draft = kept.draft else { return }
        send(Edit(
            base: Before(day: day, picks: kept.picks), next: draft, after: kept.picks.filter { draft.order.contains($0.id) }, said: nil, id: nil
        ), wait: .zero)
    }

    /// Nothing of a day that is over is left, and nobody is asked.
    private func dropDay() {
        stopRequests()
        dismissMessage()
        picks = []
        day = nil
        dayMode = nil
        when = .now
        orderAt = chosen
        dayError = nil
        link = nil
        dayStore.clear()
        kept = nil
        // The step on screen has nothing to show any more.
        if screen == .day || (screen == .pick && !canShow(entry())) { go(.say, replace: true) }
    }

    /// "Clear my day". Undo brings it back as long as the message is there.
    public func clearDay() {
        let nothing = picks.isEmpty && day == nil
        // During the first search of a new day the one from before is still kept.
        if nothing, kept == nil { return }
        // A list or a day that is still being worked out takes its settings with it.
        cancelSearch()
        cancelPlan()
        let base = editBase ?? Before(day: day, picks: picks), ground = ground
        stopRequests()
        picks = []
        day = nil
        dayMode = nil
        when = .now
        dayError = nil
        link = nil
        dayStore.clear()
        kept = nil
        go(.say, replace: true)
        let text = "Your day is cleared."
        if nothing { return tellPlain(text) }
        tell(Message(text: text, undo: { [weak self] in
            self?.putBack(ground)
            self?.putBack(base, showIt: true)
        }, own: true))
    }

    /// Somebody signed out: this phone may be somebody else's next. Nothing of the day stays, here
    /// or in storage.
    public func forgetDay() {
        stopRequests()
        leavePlaceForm()
        unfollow()
        dismissMessage()
        placeSeq += 1
        contextSeq += 1
        closeLayers()
        picks = []
        day = nil
        dayMode = nil
        when = .now
        place = nil
        here = nil
        zone = nil
        context = nil
        contexts = []
        contextRequest = nil
        searches = []
        n = -1
        lastWords = ""
        typedWords = nil
        typed = ""
        pendingWords = nil
        pendingPlace = nil
        dayError = nil
        link = nil
        handOver = nil
        announcement = ""
        lastRow = nil
        lastStop = nil
        dayStore.clear()
        kept = nil
        screen = .say
        trail.replace(entry())
    }

    func stopRequests() {
        cancelSearch()
        planAbort?.abort()
        planAbort = nil
        cancelEditRequest()
        editBase = nil
        draft = nil
        dayWork = .none
        endSlow()
    }
}
