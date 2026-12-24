import Foundation
import Observation

/// Everything the app's screens stand on, wired together: the planner, group trips, a day opened
/// from a link, and what happens as Odyssey comes onto the screen and leaves it.
@MainActor
@Observable
public final class AppModel {
    public let planner: PlannerModel
    public let trips: TripModel
    public let links: PlanLinkModel

    /// The clock on screen moves this often.
    public nonisolated static let tickInterval: Duration = .seconds(10)

    @ObservationIgnored private let timers: any Timers
    @ObservationIgnored private var ticking: Waiting?
    @ObservationIgnored private var onScreen = false

    public init(
        api: any OdysseyAPI & TripAPI, location: any DeviceLocation, timers: any Timers = SystemTimers(),
        preferences: any PreferencesStoring = UserDefaultsPreferences(), dayStore: any DayStore = FileDayStore(),
        passes: any TripPassStoring = UserDefaultsTripPasses(), leftTrips: any LeftTripStoring = UserDefaultsLeftTrip(),
        locale: Locale = .autoupdatingCurrent, deviceTimeZone: TimeZone = .autoupdatingCurrent
    ) {
        self.timers = timers
        planner = PlannerModel(
            api: api, location: location, timers: timers, preferences: preferences, dayStore: dayStore,
            locale: locale, deviceTimeZone: deviceTimeZone
        )
        trips = TripModel(
            api: api, location: location, surroundings: planner, passes: passes, leftTrips: leftTrips,
            timers: timers, deviceTimeZone: deviceTimeZone
        )
        links = PlanLinkModel(api: api, timers: timers, deviceTimeZone: deviceTimeZone)

        planner.onPermissionChange = { [weak self] state in
            self?.trips.permissionChanged(state)
            self?.tripChanged()
        }
        // The way to the group is measured from where they are, so it cannot be asked for until they
        // are somewhere; and again once they are somewhere else.
        planner.onHere = { [weak self] in self?.trips.keepRoute() }
        trips.onChange = { [weak self] in self?.tripChanged() }
    }

    private func tripChanged() {
        // What the group sees, for "Send the new day to the group". Only the host is asked to.
        let group: PlannerModel.GroupPlan = trips.hosted.map { .hosting($0.sharedPlan?.plan, until: $0.lastDay) } ?? .noTrip
        if planner.groupPlan != group { planner.groupPlan = group }
        // Seeing a trip is reason enough to know the way to it, but not to ask for the location:
        // only where that is allowed already. Once nobody needs it, the phone is not asked any more.
        if trips.needsLocation {
            if onScreen, planner.permission == .granted { planner.follow() }
        } else if !planner.startsHere {
            planner.unfollow()
        }
    }

    // MARK: On screen and off

    /// Each time the scene becomes active. The first time also begins: what is kept on this phone is
    /// read, and who is signed in is asked. It opens no trip and shares nothing.
    public func cameOnScreen() {
        guard !onScreen else { return }
        onScreen = true
        let first = !planner.ready
        if first { trips.begin() }
        planner.start()
        planner.backOnScreen()
        links.tick()
        ticking = timers.every(Self.tickInterval) { [weak self] in
            self?.planner.tick()
            self?.links.tick()
            self?.trips.tick()
            // The day of a trip can have passed since.
            self?.tripChanged()
        }
        tripChanged()
        Task {
            if first { await trips.restore() }
            // It may have gone again meanwhile.
            if onScreen { await trips.backOnScreen() }
            if !first, onScreen { await trips.knowWho() }
        }
    }

    /// The scene went to the background. Not for `inactive`: that is also what the question about the
    /// location makes it. From here on the phone's location is not used, by anything.
    public func leftScreen() {
        guard onScreen else { return }
        onScreen = false
        ticking?.cancel()
        ticking = nil
        planner.offScreen()
        trips.offScreen()
    }

    // MARK: From a trip to the three steps

    /// The trip the day being planned is for: the one this person started, unless this day is more than
    /// a week away from it.
    public var groupTrip: Trip? {
        trips.hosted.flatMap { isApart(from: $0) ? nil : $0 }
    }

    /// This person's trip that was over a short while ago, when the day on screen would make it go on.
    public var tripToGoOn: Trip? {
        guard let trip = trips.endedLately, let lastDay = trip.lastDay, let date = planner.day?.response.date, date > lastDay else { return nil }
        return isApart(from: trip) ? nil : trip
    }

    private func isApart(from trip: Trip) -> Bool {
        planner.day.map { DayPlanning.isApart($0.response.date, from: trip.sharedPlan?.plan, until: trip.lastDay) } ?? false
    }

    /// This person has a day with something left of it to do.
    public var hasOwnDay: Bool { planner.day != nil && !planner.dayOver && planner.nextStop != nil }

    /// For the group's first or next day, or for one of this person's own. Their old one goes when there
    /// is nothing left of it to do.
    public func planAnotherDay() {
        let start = trips.nextDayStart
        trips.leaveView()
        if hasOwnDay {
            if planner.canOpen(.day) { planner.goTo(.day) }
            return
        }
        if planner.day != nil { planner.clearDay() }
        if let start { planner.plan(for: start) }
    }

    // MARK: A day for the group

    /// A trip is being started, or a day sent to it. The button says so, and hears no second press.
    public private(set) var isSending = false

    /// What a trip starts with: the day of the link that is open, or this person's own.
    public var groupDay: (title: String, plan: TripPlan)? {
        links.openID != nil ? links.groupDay : planner.groupDay
    }

    /// Its clock becomes that of the whole trip, so while it is still being asked for it is waited for,
    /// but no longer than a search would. Nil = there is no such day any more.
    private func dayWithItsClock() async -> (title: String, plan: TripPlan)? {
        guard let asked = groupDay else { return nil }
        guard asked.plan.timeZone == nil else { return asked }
        if links.openID != nil { await links.zoneReady() } else { await planner.groupZoneReady() }
        guard let day = groupDay, day.plan.date == asked.plan.date, day.plan.stops == asked.plan.stops else { return nil }
        return day
    }

    /// "Start the trip". False = it could not be started, and `trips.error` says why.
    public func startTrip(name: String, lastDay: String) async -> Bool {
        guard !isSending else { return false }
        isSending = true
        defer { isSending = false }
        guard let day = await dayWithItsClock() else { return false }
        // Midnight can have passed there with the question open.
        let lastDay = max(lastDay, trips.lastDays(for: day.plan).lowerBound)
        guard await trips.createAround(name: name, title: day.title, plan: day.plan, lastDay: lastDay) else { return false }
        links.close()
        return true
    }

    /// "Send the new day to the group". The trip has a screen of its own, so when it did not work, that
    /// has to be said here. False = it did not.
    @discardableResult
    public func sendDay() async -> Bool {
        guard !isSending else { return false }
        isSending = true
        defer { isSending = false }
        planner.dismissMessage()
        let code = trips.trip?.code
        // It is for this group, and for no other that was opened meanwhile.
        guard let day = await dayWithItsClock(), trips.trip?.code == code else { return false }
        await trips.sharePlan(title: day.title, plan: day.plan, said: TripModel.groupSeesIt)
        guard let error = trips.error else { return true }
        trips.dismissError()
        planner.tell(Message(text: error, retry: { [weak self] in Task { await self?.sendDay() } }))
        return false
    }

    // MARK: Links

    /// A tapped link. False = it is none of ours.
    @discardableResult
    public func open(_ url: URL) -> Bool {
        guard let link = AppLink(url: url) else { return false }
        planner.escape()
        switch link {
        case .trip(let code):
            links.close()
            Task { await trips.open(code: code) }
        case .plan(let id):
            trips.leaveView()
            Task { await links.open(id: id) }
        }
        return true
    }

    /// The one message, as far as it belongs on the page that is on screen: on a sent day and on a
    /// group trip, what is said about the person's own day would read as if it were about that one.
    public var message: Message? {
        guard let message = planner.message, !message.own || (links.openID == nil && !trips.viewing) else { return nil }
        return message
    }

    // MARK: Back

    /// Whether `back()` would do anything. False = the gesture is the system's.
    public var canGoBack: Bool {
        planner.sheet != nil || links.openID != nil || trips.viewing || planner.canGoBack
    }

    /// One step back, however the person asked for it: what lies on top goes first. A trip that is
    /// left this way goes on.
    @discardableResult
    public func back() -> Bool {
        if planner.sheet != nil { return planner.back() }
        if links.openID != nil {
            links.close()
            return true
        }
        if trips.viewing {
            trips.leaveView()
            return true
        }
        return planner.back()
    }

    /// What the map shows. Nil = there is nothing to show, so no map is loaded.
    public func mapScene(compact: Bool = false) -> MapScene? {
        if let plan = links.link?.plan, links.openID != nil { return links.mapScene(plan) }
        return trips.viewing ? trips.mapScene : planner.mapScene(compact: compact)
    }
}

extension PlanLinkModel {
    func mapScene(_ plan: TripPlan) -> MapScene? {
        guard !plan.stops.isEmpty else { return nil }
        var scene = MapScene(step: "link \(openID ?? "")")
        scene.pins = plan.stops.enumerated().map { index, stop in
            ScenePin(
                id: "stop-\(index)", at: stop.coordinate, label: String(index + 1), name: stop.name, status: "Stop \(index + 1)",
                rank: index == nextIndex ? .open : .picked, picked: true
            )
        }
        scene.fit = scene.pins.map(\.at)
        // Straight from stop to stop: a link does not say which roads.
        scene.path = scene.fit
        scene.sketch = true
        return scene
    }
}
