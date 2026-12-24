import Foundation
import Observation

// Group trips: signing in, hosting, joining by link, and putting yourself on the map. The website's
// `lib/groupTrip.ts` and `android/core`'s TripModel are the same machine, with the same test cases.
//
// Two behaviours here are promises rather than implementation details, and the privacy policy says
// both out loud:
//
//  - Sharing only runs while Odyssey is on screen. `stopWatching` is called the moment it is not, so
//    a phone in a pocket is not quietly reporting its position. Back on screen it goes on
//    (`resumeSharing`), but only when the person turned it on since the app was started: starting
//    Odyssey never starts it.
//  - Switching sharing off erases the position on the server rather than just stopping the sends.
//  - The moment the trip is over nobody is on the map any more, and nothing is sent: by itself, on
//    any screen, with or without a signal. Nothing but the person's own hand turns it on again.
//  - Whoever goes on to another trip, or signs out, is taken off the map of the one before.

/// What a trip needs to know from the planner, and tells it. `PlannerModel` in the app.
@MainActor
public protocol TripSurroundings: AnyObject {
    /// Where this phone is, for the way to the group. Nil until there is a fix.
    var here: Coordinate? { get }
    /// On foot or by car: what a member starts with.
    var mode: TravelMode { get }
    var timeFormat: TimeFormat { get }
    var units: UnitSystem { get }
    /// The one message strip of the app.
    func tell(_ message: Message)
    /// Signing out hands the phone to whoever is next: the day in it goes too.
    func forgetDay()
}

extension PlannerModel: TripSurroundings {}

/// The switch "Show me on the map". Off, waiting for the first position, on, on without a signal,
/// off but the others still see an older position, not allowed in Settings, and "I couldn't take you
/// off".
public enum SwitchState: Sendable { case off, waiting, on, paused, old, blocked, stuck }

/// "Next stop for everyone": where, when, and how far that is for this person.
public struct TripCard: Equatable, Sendable {
    public var stop: TripStop
    public var index: Int
    public var isNext: Bool
    /// "The group is there 2:21 – 3:06 PM."
    public var time: String?
    /// "12 min walk for you.", or "You're about 5,570 km away."
    public var way: String?
    /// Too far to walk or drive to it today, or there is no way at all.
    public var far = false
    public var directions: URL?

    public var number: Int { index + 1 }
}

/// The one next thing on the screen of a trip.
public enum TripNext: Equatable, Sendable {
    /// The trip is over: back to a day of one's own.
    case ownDay
    /// The host plans the first day of the group, or the one after the day that is over.
    case firstDay, nextDay
    case invite
    case directions(TripCard)
}

@MainActor
@Observable
public final class TripModel {
    /// How often we send our own position, and how often we ask where everyone else is.
    public nonisolated static let pingInterval: Duration = .seconds(5)
    public nonisolated static let refreshInterval: Duration = .seconds(5)
    /// How long to wait for a first fix before giving up, once it is allowed. Being allowed is not
    /// the same as having a position: indoors a phone can go without one for ever, and the switch
    /// would sit there claiming to share.
    public nonisolated static let firstFixDeadline: Duration = .seconds(20)
    /// The server shows a position for this long after it was sent.
    public nonisolated static let lostAfter: TimeInterval = 5 * 60
    /// The way to the group is measured again once the person is this far from where it was measured.
    nonisolated static let newRouteMeters = 100.0
    nonisolated static let messageSeconds = 6
    /// Longer than this, a time says less than how far away somebody is.
    nonisolated static let farMinutes = 180
    /// For so many days after its end a trip is offered to go on with another day.
    nonisolated static let goesOnDays = 7.0

    /// Said to the host who sends a day.
    public nonisolated static let groupSeesIt = "The group sees this day now."
    nonisolated static let offAtTheEnd = "The trip is over, so you're off the map."
    /// It was over while Odyssey was closed, and goes on.
    nonisolated static let offMeanwhile = "The trip was over, so you're off the map."
    // Says what happened and what to do about it. It is no fault in Odyssey.
    nonisolated static let noPositionInTime = "I couldn't find where you are, so nobody sees you. Check that location is switched on for this phone, then try again."

    /// This phone's place in a trip, and what is still to be settled about it, also after the person
    /// has gone on to another trip. The server can hand out a new pass for it while a question is on
    /// its way.
    @Observable
    fileprivate final class Seat {
        let code: String
        var pass: String
        /// Turned off, but the server has not taken the position away yet. Tried again until it has.
        var stuck = false
        /// A position is being taken off the map right now.
        var switching = false
        /// This phone took them off at the end of the trip. The server has to agree.
        var tookOff = false
        /// The position on its way to the server. One at a time.
        @ObservationIgnored var sending: Task<Void, Never>?

        init(_ code: String, _ pass: String) {
            self.code = code
            self.pass = pass
        }
    }

    /// How things stood when something was asked. The answer can come much later.
    private struct Asked {
        var changes: Int
        var era: Int
        var at: Date
    }

    /// What this phone may do by itself.
    private enum Presence {
        case here
        /// Odyssey is not on screen: whatever answer still comes in, nothing starts now.
        case away
        /// It is back, and asks for the trip: until the answer is there nothing is judged by the clock.
        case waking
        /// It is back, and nobody answered: the end that is remembered counts, and nothing is sent.
        case unanswered
    }

    /// What went wrong, and what it was about: only the same thing working again makes it old news.
    struct Trouble {
        /// Something the person asked for; or a position or a route, which are also sent and asked
        /// for by themselves.
        enum About { case action, position, route }
        var message: String
        var about: About
        /// Does again what failed. Nil when the same thing would only fail the same way.
        var again: (@MainActor () async -> Void)?
    }

    // MARK: State

    public private(set) var account: Account?
    /// A sign-in is kept on this phone. Whose it is may not be known yet: nobody could be asked.
    private var holdsSignIn = false
    public private(set) var trip: Trip? {
        didSet {
            guard trip != oldValue else { return }
            // The list of the Menu is never older than what is on screen.
            if let trip, let index = myTrips.firstIndex(where: { $0.code == trip.code }) { myTrips[index] = trip }
            onChange?()
        }
    }
    /// The trip opened last. It outlives the app, until the trip is left or deleted.
    public private(set) var opened: KnownTrip? { didSet { if opened != oldValue { onChange?() } } }
    public private(set) var myTrips: [Trip] = []
    /// This phone is sending where you are, or about to.
    public private(set) var sharing = false
    /// True between asking to share and a position actually reaching the server.
    public private(set) var awaitingFix = false
    /// The person turned sharing on since the app was started, and has not turned it off.
    public private(set) var wanted = false
    /// Odyssey may not use the location: only Settings can change that.
    public private(set) var blocked = false
    public var stuck: Bool { seat?.stuck ?? false }
    public var switching: Bool { seat?.switching ?? false }
    public private(set) var busy = false
    /// A trip is being started with a day, and that day is on its way to it.
    public private(set) var dayOnItsWay = false
    private(set) var trouble: Trouble?
    /// A live invite was opened, and no name has been given yet.
    public private(set) var joining: String?
    /// The link that was opened leads nowhere (any more).
    public private(set) var dead = false
    /// It was still going on when it was deleted: that was the host.
    public private(set) var endedByHost = false
    /// A link is being looked into: who this is, and whether they are in the trip already.
    public private(set) var opening = false
    /// The trip's own screen is up. Leaving it leaves the trip running.
    public private(set) var viewing = false {
        didSet {
            guard viewing != oldValue else { return }
            keepRefreshing()
            onChange?()
        }
    }
    /// Which sign-in providers this deployment can use; learned from the API at session time.
    public private(set) var providers: [String] = []
    /// This member's own way to the stop in the card.
    public private(set) var route: MemberRoute?
    public private(set) var routing = false
    /// The stop somebody tapped. Nil = the one that is next, whichever that is by now.
    public private(set) var picked: Int?
    /// How this person gets there, once they have said so.
    private var ownMode: TravelMode?
    public private(set) var left: KnownTrip?
    /// When a position of this phone last reached the server, and when the server last told us
    /// anything.
    private var reachedAt: Date?
    private var heardAt = Date.distantPast
    private var clock: Date
    /// How far the server's clock is ahead of this phone's, which may be wrong.
    private var ahead: TimeInterval = 0
    /// When the position was sent that was on the map already as this trip was opened here.
    private var oldAt: String?
    private var latest: DeviceFix?
    /// What the route on screen was measured for.
    private var routedTo: Int?
    @ObservationIgnored private var routedFrom: Coordinate?

    // MARK: Bookkeeping

    @ObservationIgnored private let api: any TripAPI
    @ObservationIgnored private let location: any DeviceLocation
    @ObservationIgnored private let passes: any TripPassStoring
    @ObservationIgnored private let leftTrips: any LeftTripStoring
    @ObservationIgnored private let timers: any Timers
    @ObservationIgnored private let surroundings: any TripSurroundings
    @ObservationIgnored private let deviceTimeZone: TimeZone

    private var seat: Seat?
    /// Of trips this person has gone on from, or signed out of, while they may still be on the map.
    @ObservationIgnored private var owed: [Seat] = []
    @ObservationIgnored private var watch: LocationWatch?
    @ObservationIgnored private var refreshTimer: Waiting?
    @ObservationIgnored private var endTimer: Waiting?
    @ObservationIgnored private var pingTimer: Waiting?
    @ObservationIgnored private var fixDeadline: Waiting?
    private var presence = Presence.here { didSet { if presence != oldValue { onChange?() } } }
    /// Counts the times Odyssey left the screen.
    @ObservationIgnored private var absences = 0
    /// Counts what this phone changed in the trip: a picture asked for before that is out of date.
    @ObservationIgnored private var changes = 0
    /// Counts the ends of a trip, and the absences: what was asked before one says nothing about the
    /// time after it.
    @ObservationIgnored private var era = 0
    /// Counts the people at this phone: an answer meant for the one before is dropped.
    @ObservationIgnored private var person = 0
    /// Only the last route asked for counts.
    @ObservationIgnored private var routeSeq = 0
    /// Only the last trip opened counts.
    @ObservationIgnored private var openSeq = 0
    @ObservationIgnored private var attempts = 0
    @ObservationIgnored private var providersAsked: Task<Void, Never>?
    @ObservationIgnored private var accountAsked: Task<Void, Error>?
    /// The trip or its screen came or went: what the planner wants to know.
    @ObservationIgnored var onChange: (@MainActor () -> Void)?

    public init(
        api: any TripAPI, location: any DeviceLocation, surroundings: any TripSurroundings,
        passes: any TripPassStoring = UserDefaultsTripPasses(), leftTrips: any LeftTripStoring = UserDefaultsLeftTrip(),
        timers: any Timers = SystemTimers(), deviceTimeZone: TimeZone = .autoupdatingCurrent
    ) {
        self.api = api
        self.location = location
        self.surroundings = surroundings
        self.passes = passes
        self.leftTrips = leftTrips
        self.timers = timers
        self.deviceTimeZone = deviceTimeZone
        clock = timers.now
    }

    // MARK: What the screens show

    public var error: String? { trouble?.message }
    /// `retry()` can help with what `error` says.
    public var canRetry: Bool { trouble?.again != nil }

    /// Also while nobody could be asked yet whose sign-in it is: it can be used, and there is
    /// something to sign out of.
    public var isSignedIn: Bool { account != nil || holdsSignIn }
    public var members: [TripMember] { trip?.members ?? [] }
    /// Everyone with something worth drawing: the map shows nothing for the rest.
    public var pins: [TripMember] { trip?.pins ?? [] }
    public var you: TripMember? { members.first(where: \.isYou) }
    /// What the name field of an invite starts with.
    public var inviteName: String { account?.displayName ?? "" }
    /// Every trip there is something to open of: the open one, and the ones this account started.
    public var trips: [Trip] {
        guard let trip, !myTrips.contains(where: { $0.code == trip.code }) else { return myTrips }
        return [trip] + myTrips
    }

    /// By the server's clock, so it is the same moment on every phone. One that slept asks first: the
    /// host may have moved the end meanwhile.
    public func isOver(_ trip: Trip) -> Bool {
        trip.over == true || goesByTheClock && hasEnded(trip)
    }

    private var goesByTheClock: Bool { presence == .here || presence == .unanswered }

    /// The end this phone knows of has passed.
    private func hasEnded(_ trip: Trip) -> Bool {
        trip.over == true || trip.endsAt.map { serverNow >= $0 } ?? false
    }

    /// The open trip is over: nobody is on the map, and nobody can be.
    public var over: Bool { trip.map(isOver) ?? false }

    private var serverNow: Date { clock.addingTimeInterval(ahead) }

    /// The trip this phone is in, for the strip over the three steps: also after Odyssey was closed,
    /// and between two of its days, until it is over.
    public var running: KnownTrip? {
        guard let trip else {
            guard let opened, opened.until.map({ serverNow < $0 }) ?? true else { return nil }
            return KnownTrip(code: opened.code, name: opened.name)
        }
        return isRunning(trip) ? KnownTrip(code: trip.code, name: trip.name) : nil
    }

    /// One without a last day goes with its day, but never while this phone is on its map.
    private func isRunning(_ trip: Trip) -> Bool {
        if isOver(trip) { return false }
        guard trip.lastDay == nil, !wanted, !stuck, let plan = trip.sharedPlan?.plan else { return true }
        return !DayPlanning.hasPassed(plan, at: localTime(clock, of: plan))
    }

    /// The strip over the three steps. It says so for as long as the others see where this person
    /// is, or will again with the next signal.
    public var strip: String? {
        guard let running else { return nil }
        switch switchState {
        case .on, .paused, .stuck: return "You're on the group's map: \(running.name)"
        case .off, .waiting, .old, .blocked: return "You're in a group trip: \(running.name)"
        }
    }

    /// That trip, when this person started it: the day being planned is its day.
    public var hosted: Trip? {
        running != nil && trip?.youAreHost == true ? trip : nil
    }

    /// The host's trip that was over a short while ago, for another day with the same people.
    public var endedLately: Trip? {
        guard let trip, trip.youAreHost, over, let end = trip.endsAt, serverNow.timeIntervalSince(end) <= Self.goesOnDays * 86_400 else { return nil }
        return trip
    }

    /// Somebody looks at a trip that goes on: reason enough to follow where the phone is.
    var needsLocation: Bool { trip != nil && viewing && presence == .here && !over }

    /// Only the host is in it.
    public var alone: Bool { members.count == 1 && trip?.youAreHost == true }

    /// The one next thing, for the bar.
    public var next: TripNext? {
        guard let trip else { return nil }
        if over { return .ownDay }
        if trip.youAreHost, plan == nil, !dayOnItsWay { return .firstDay }
        if trip.youAreHost, awaitsNextDay { return .nextDay }
        if alone { return .invite }
        return card.map(TripNext.directions)
    }

    /// "Leave this trip?": what goes with it, and the way back where there is one.
    public var leaveQuestion: String {
        over ? "Your name is deleted from the trip." : "Your name and place on the map are deleted. You can join again with the same link."
    }

    /// What the switch shows is what the server says, not what this phone would like: "You're on
    /// the map" only while its last answer has the position in it, and is not so old that it no
    /// longer has. A position from before this trip was opened here is one that nobody sends any
    /// more; a newer one that this phone has not sent comes from another one of theirs, which is on.
    public var switchState: SwitchState {
        if stuck { return .stuck }
        let position = clock.timeIntervalSince(heardAt) < Self.lostAfter ? you?.position : nil
        if let position, position.at != oldAt { return .on }
        if wanted { return reachedAt == nil ? .waiting : .paused }
        if position != nil { return .old }
        return blocked ? .blocked : .off
    }

    /// Until when the others see that older position: "4:26 PM", by this phone's clock.
    public var seenUntil: String? {
        guard let at = you?.position.flatMap({ APIClient.parseISO8601($0.at) }) else { return nil }
        return WallClock(date: at.addingTimeInterval(Self.lostAfter), in: deviceTimeZone).clockText(surroundings.timeFormat)
    }

    /// Under the name of a trip in the Menu: "4 people, until Dec 28".
    public func line(of trip: Trip) -> String {
        if isOver(trip) { return "Over" }
        return "\(Format.plural(trip.members.count, "person", "people")), until \(trip.lastDay.map(CalendarDay.monthDay) ?? Format.lastDay(trip.expiresAt, in: deviceTimeZone))"
    }

    /// The same for the one opened last, while nothing more is known of it.
    public func line(of known: KnownTrip) -> String? {
        guard let until = known.until, until > .distantPast, serverNow >= until else { return nil }
        return "Over"
    }

    // The plan, by the clock at its place.

    public var plan: TripPlan? { trip?.sharedPlan?.plan }

    private func localTime(_ moment: Date, in timeZone: String?) -> WallClock {
        WallClock(date: moment.addingTimeInterval(ahead), in: timeZone.flatMap(TimeZone.init(identifier:)) ?? deviceTimeZone)
    }

    /// A day that does not say which clock it is on is on that of the trip.
    private func localTime(_ moment: Date, of plan: TripPlan) -> WallClock {
        localTime(moment, in: plan.timeZone ?? trip?.timeZone)
    }

    /// Which day it is where the group is.
    public var today: String { localTime(clock, in: plan?.timeZone ?? trip?.timeZone).dateKey }

    /// The stop the group is at, or due at next. Nil = no plan, or all of it is over.
    public var nextIndex: Int? {
        plan.flatMap { DayPlanning.nextStopIndex($0, at: localTime(clock, of: $0)) }
    }
    public var cardIndex: Int? {
        if let picked, let plan, plan.stops.indices.contains(picked) { return picked }
        return nextIndex
    }
    public var dayDone: Bool { plan != nil && cardIndex == nil }

    /// The day on the trip is done, and it is not the last one.
    public var awaitsNextDay: Bool {
        guard dayDone, !over, let plan, let lastDay = trip?.lastDay else { return false }
        return plan.date ?? today < lastDay
    }

    /// When the day after the one on the trip is planned for: 10 AM by the clock there, or now when that
    /// has passed. Nil = the trip waits for no next day.
    var nextDayStart: When? {
        guard awaitsNextDay, let plan else { return nil }
        let morning = WallClock(dateKey: CalendarDay.adding(1, to: plan.date ?? today), minutes: PlannerModel.morning)
        return morning.hasPassed(at: localTime(clock, of: plan)) ? .now : .at(morning)
    }

    /// Under the card, when the clocks there and here disagree. Two zones that read the same do not
    /// count.
    public var clockThere: String? {
        guard !over, let plan, plan.stops.contains(where: { $0.arrive != nil }) else { return nil }
        let there = localTime(clock, of: plan)
        guard there != localTime(clock, in: nil) else { return nil }
        return "These are the times there. It's \(there.clockText(surroundings.timeFormat)) there now."
    }

    /// The days a trip with this day on it can end on. Which one is today is asked on the clock of
    /// the trip.
    public func lastDays(for day: TripPlan?, in timeZone: String? = nil) -> ClosedRange<String> {
        DayPlanning.lastDays(day, at: localTime(clock, in: timeZone ?? day?.timeZone))
    }

    public var mode: TravelMode { ownMode ?? surroundings.mode }

    public var stopRows: [SharedStopRow] {
        let next = nextIndex, card = cardIndex
        return (plan?.stops ?? []).enumerated().map { index, stop in
            SharedStopRow(
                stop: stop, index: index, time: stop.arrive.map { Format.clock($0, surroundings.timeFormat) },
                state: next.map { index < $0 ? .done : index == $0 ? .next : .later } ?? .done,
                shown: index == card
            )
        }
    }

    public var card: TripCard? {
        guard let index = cardIndex, let stop = plan?.stops[index] else { return nil }
        let way = route?.stop.index == index && routedTo == index ? route : nil
        var time: String?
        if let arrive = stop.arrive, let depart = stop.depart {
            time = "The group is there \(Format.clockRange(arrive, depart, surroundings.timeFormat))."
        }
        let far = way.map { $0.estimated || $0.minutes > Self.farMinutes } ?? false
        return TripCard(
            stop: stop, index: index, isNext: index == nextIndex, time: time,
            way: way.map {
                far ? "You're about \(Format.roughDistance(meters: $0.distanceMeters, unit: surroundings.units.distanceUnit)) away."
                    : "\(Format.travel(minutes: $0.minutes, mode: mode)) for you."
            },
            far: far,
            // From another country neither on foot nor by car is the answer: Google Maps knows the
            // flights.
            directions: Format.directionsURL(to: MapPlace(stop.coordinate), mode: far ? nil : mode)
        )
    }

    /// The host, and whoever put it there. Anybody else would be taking something from the group.
    public var canTakeOff: Bool {
        guard let trip, let shared = trip.sharedPlan else { return false }
        return trip.youAreHost || shared.setBy == you?.displayName
    }

    /// The line to draw: this member's own way there. The trip's plan is a loop from whoever made
    /// it, and its roads would be a path they are not on. When the router returned no geometry, a
    /// straight line from them to the stop is the honest fallback.
    public var routePath: [Coordinate]? {
        guard let route, let here = hereNow, route.stop.index == cardIndex else { return nil }
        if let line = route.encodedPolyline, case let road = Polyline.decode(line), road.count >= 2 { return road }
        return [here, route.stop.coordinate]
    }

    private var hereNow: Coordinate? { latest?.coordinate ?? surroundings.here }

    // MARK: Messages

    /// What failed by itself, in the background, does not talk over a message about something else.
    private func fail(_ error: Error, _ about: Trouble.About, _ again: (@MainActor () async -> Void)? = nil) {
        if about != .action, let trouble, trouble.about != about { return }
        let canHelp = (error as? APIError)?.canRetry ?? false
        trouble = Trouble(message: APIError.describe(error), about: about, again: canHelp ? again : nil)
    }

    /// It works again, so the message about it can go. Any other message stays.
    private func works(_ about: Trouble.About) {
        if trouble?.about == about { trouble = nil }
    }

    /// "Try again" on the message.
    public func retry() async {
        let again = trouble?.again
        trouble = nil
        await again?()
    }

    public func dismissError() {
        trouble = nil
    }

    /// News, on the app's one message strip.
    private func tell(_ text: String) {
        surroundings.tell(Message(text: text, seconds: Self.messageSeconds))
    }

    private static func isEnded(_ error: Error) -> Bool { (error as? APIError)?.code == "trip_ended" }
    /// The pass opens nothing any more: the trip is gone, or this person is no longer in it.
    private static func isOut(_ error: Error) -> Bool {
        ["trip_not_found", "not_a_member"].contains((error as? APIError)?.code)
    }

    /// That the trip is gone, or over, is news and not a failed request, whatever was asked. False =
    /// it is something else.
    private func isNews(_ error: Error, of code: String, _ asked: Asked? = nil) -> Bool {
        if Self.isEnded(error) {
            noteEnded(code)
        } else if Self.isOut(error) {
            noteGone(code)
        } else if (error as? APIError)?.code == "trip_over" {
            // One from before the end, or before a sleep: it may have been made longer since.
            if trip?.code == code, asked.map({ $0.era == era }) ?? true { atTheEnd() }
        } else {
            return false
        }
        return true
    }

    /// Everything the person asks for goes through here. `again` is the whole of it, with what they
    /// gave the first time; `code` is the trip it is about. Nil means it did not happen, and that
    /// whatever there was to say about it has been said. `opening` = which trip opened it belongs
    /// to: nobody waits for it any more once another one has been opened.
    private func attempt<T: Sendable>(
        about code: String? = nil, opening seq: Int? = nil, again: @escaping @MainActor () async -> Void,
        _ run: @MainActor () async throws -> T
    ) async -> T? {
        let asker = person, asked = asking
        var isWaitedFor: Bool { asker == person && (seq == nil || seq == openSeq) }
        attempts += 1
        let mine = attempts
        busy = true
        trouble = nil
        // One that is not waited for any more says nothing about the one that is.
        defer { if mine == attempts { busy = false } }
        do {
            let result = try await run()
            return isWaitedFor ? result : nil
        } catch {
            guard asker == person else { return nil }
            guard isWaitedFor else {
                if let code, Self.isEnded(error) { forgetTrip(code) }
                return nil
            }
            if let code, isNews(error, of: code, asked) { return nil }
            // The client has let go of a sign-in the server no longer takes, so the screen does too.
            if ["sign_in_required", "token_expired"].contains((error as? APIError)?.code), await !api.isSignedIn, asker == person {
                account = nil
                holdsSignIn = false
            }
            guard isWaitedFor else { return nil }
            fail(error, .action, again)
            return nil
        }
    }

    private var asking: Asked { Asked(changes: changes, era: era, at: timers.now) }

    /// Whatever is still being answered was asked too long ago to say how things are now.
    private func beginEra() {
        era += 1
        changes += 1
    }

    /// Not after signing out or leaving: then this phone holds no pass for it any more.
    private func keep(_ pass: String?, _ held: Seat) {
        guard let pass else { return }
        held.pass = pass
        if passes.pass(for: held.code) != nil { passes.setPass(pass, for: held.code) }
    }

    /// Every answer that carries the trip comes through here, whatever was asked, so a plan that was
    /// changed or taken off is noticed no matter which request heard of it first. `mine` = it is what
    /// this person just did, so it is no news: `said` is what there is to say about it. False = it came
    /// too late to count.
    @discardableResult
    private func show(_ answer: TripAnswer, _ held: Seat, _ asked: Asked, mine: Bool = false, said: String? = nil) -> Bool {
        keep(answer.tripToken, held)
        // Closed or signed out meanwhile; or asked before something we have changed since, before the
        // end, or before Odyssey left the screen.
        guard seat === held, asked.changes == changes else { return false }
        let before = trip, seen = isSeen, isBack = presence != .here, next = heard(answer.trip, asked)
        let wasOver = before.map(hasEnded) ?? false
        trip = next
        awake()
        // The host may have made it shorter: the end is not only a matter of the clock.
        if over {
            if !wasOver { beginEra() }
            stopForGood()
        } else {
            watchEnd()
        }

        // The server has taken them off, and not merely lost them: it was over for a while, or this
        // was turned off on another phone. Only the person's own hand puts them back.
        var off: String?
        if wanted, you?.sharing == false, reachedAt != nil || wasOver {
            if seen, wasOver { off = Self.offMeanwhile }
            wanted = false
            reachedAt = nil
            stopWatching()
        }
        // Sharing is on and the others have lost you all the same: say that it is looking again.
        if sharing, you?.position == nil { awaitingFix = true }
        // It has gone by itself, or on another device: there is nothing left to take off.
        if you?.position == nil { held.stuck = false }
        keepOpened()
        keepRefreshing()

        if let before, !mine {
            for member in next.members where !member.isYou && !before.members.contains(where: { $0.id == member.id }) {
                tell("\(member.displayName) joined the trip.")
            }
        }

        // The plan changed under us: the old route goes to the wrong place, or to no place at all.
        let changed = next.sharedPlan?.setAt != before?.sharedPlan?.setAt
        if changed {
            picked = nil
            dropRoute()
        }
        if let before {
            var news = [off, mine ? said : changed ? Self.news(of: next.sharedPlan, after: before.sharedPlan) : nil].compactMap { $0 }
            if let lastDay = next.lastDay, lastDay != before.lastDay { news.append("The last day is now \(CalendarDay.text(lastDay)).") }
            if !news.isEmpty { tell(news.joined(separator: " ")) }
        }
        if over, seen, !viewing { tell(Self.offAtTheEnd) }
        keepRoute()
        if isBack { resumeSharing() }
        return true
    }

    /// The trip has been heard of since Odyssey came back: from here on everything goes on by itself.
    private func awake() {
        if presence != .away { presence = .here }
    }

    private static func news(of day: SharedPlan?, after before: SharedPlan?) -> String {
        guard let day else { return "The day was taken off the trip." }
        let isNew = day.plan.date != nil && day.plan.date != before?.plan.date
        return isNew ? "\(day.setBy) added a new day." : "\(day.setBy) changed the day."
    }

    /// The trip as it is kept here. What time it was is no part of it: with that, every answer would
    /// be a change.
    private func heard(_ next: Trip, _ asked: Asked) -> Trip {
        clock = timers.now
        var next = next
        if asked.era == era {
            heardAt = clock
            learnTime(next, asked)
        } else {
            // From before Odyssey left the screen: who was where is long past.
            next.members = next.members.map(\.offTheMap)
        }
        next.now = nil
        return hasEnded(next) ? next.ended : next
    }

    /// The server said it at some moment between the question and now. What is known already stays while
    /// it fits: an answer that took its time would put the clock back, and the end off. The server leaves
    /// out the fraction of the second.
    private func learnTime(_ from: Trip?, _ asked: Asked) {
        guard asked.era == era, let now = from?.now else { return }
        let least = now.timeIntervalSince(timers.now), most = now.timeIntervalSince(asked.at) + 1
        if ahead < least || ahead > most { ahead = least }
    }

    // MARK: Account

    public func signIn(provider: String, idToken: String, name: String? = nil) async {
        let asker = person
        _ = await attempt(again: { [weak self] in await self?.signIn(provider: provider, idToken: idToken, name: name) }) {
            let account = try await api.signIn(provider: provider, idToken: idToken, name: name)
            guard asker == person else { return }
            self.account = account
            holdsSignIn = true
            await loadMyTrips()
        }
    }

    /// Picks up a sign-in kept from before, quietly: a failure just means signed out. Several
    /// screens call this as they appear; what is known is not asked for again.
    public func restore() async {
        if left == nil { left = leftTrips.left() }
        async let who: Void = knowWho()
        async let found: Void = findAgain()
        _ = await (who, found)
    }

    /// The Menu opens: its list is asked for again, and so is a trip that nobody looks at any more.
    public func menuOpened() async {
        let isKnown = account != nil, isStill = trip != nil && !isWorthAsking
        async let rest: Void = restore()
        if isStill { await refresh() }
        await rest
        if isKnown { await loadMyTrips() }
    }

    /// Who is signed in, and how one can: asked until it is known. The first time there may have been
    /// no connection.
    func knowWho() async {
        async let providers: Void = loadProviders()
        async let account: Void = loadAccount()
        _ = await (providers, account)
    }

    /// The first thing after the app was started: what this phone remembers, without what is over.
    func begin() {
        for (code, pass) in passes.all() {
            if let end = TripPass.expiry(of: pass), end <= timers.now { passes.setPass(nil, for: code) }
        }
        guard let last = passes.opened() else { return }
        if passes.pass(for: last.code) == nil { passes.rememberOpened(nil) } else { opened = last }
    }

    /// The trip that was open before Odyssey was closed is open again: quietly, for nobody has asked
    /// for it. It never starts sharing, and its screen stays away. One that is over is simply not
    /// there any more.
    private func findAgain() async {
        guard trip == nil, !viewing, let code = opened?.code, let held = passes.pass(for: code) else { return }
        openSeq += 1
        let seq = openSeq, asked = asking
        do {
            let found = try await api.trip(code: code, pass: held)
            if seq == openSeq { adopt(found.trip, found.tripToken ?? held, asked) }
        } catch where Self.isEnded(error) || Self.isOut(error) {
            if seq == openSeq { forgetTrip(code) }
        } catch {
            // Not reachable: its line stays, and says what is wrong once it is pressed.
        }
    }

    /// The provider list comes with an anonymous session. A launch that starts signed in never asks
    /// for one by itself, so it is asked for here: otherwise signing out would find the list empty
    /// and the screen would say that signing in is not set up.
    private func loadProviders() async {
        let asked = providersAsked ?? Task {
            if let known = try? await api.loadSignInProviders() {
                providers = known
            } else {
                // The API cannot be reached: no buttons for now, which is the honest answer.
                providersAsked = nil
            }
        }
        providersAsked = asked
        await asked.value
    }

    private func loadAccount() async {
        guard account == nil else { return }
        do {
            try await knowAccount()
            if account != nil { await loadMyTrips() }
        } catch {
            // Not reachable. Still signed in as far as anyone knows; the next question asks again.
        }
    }

    /// Who is signed in, asked once however many need to know. Throws only when it could not be
    /// asked: a sign-in that has run out is an answer, and the answer is nobody.
    private func knowAccount() async throws {
        guard account == nil else { return }
        let asker = person
        let held = await api.isSignedIn
        guard asker == person, account == nil else { return }
        holdsSignIn = held
        guard held else { return }
        let asked = accountAsked ?? Task {
            defer { accountAsked = nil }
            do {
                let me = try await api.me()
                if asker == person { account = me }
            } catch let error as APIError where !error.canRetry {
                let held = await api.isSignedIn
                if asker == person { holdsSignIn = held }
            }
        }
        accountAsked = asked
        try await asked.value
    }

    /// Signing out hands this phone to whoever is next, so nothing that opens a trip stays on it:
    /// not the open trip, and not a pass that would let them see everyone in it, or end it. Nor does
    /// the day that was being put together.
    public func signOut() async {
        // Off the map of every trip there is a pass to, whatever the switch says: also of one that was
        // not found again since Odyssey was closed, and of one opened before that.
        let open = (seat.map { [$0] } ?? []) + owed
        let held = open + passes.all().filter { pass in !open.contains { $0.code == pass.key } }.map { Seat($0.key, $0.value) }
        forgetPerson()
        surroundings.forgetDay()
        let asker = person
        await api.signOut()
        // The buttons are about to be shown again: take what the client knows by now.
        let known = await api.signInProviders
        if asker == person { providers = known }
        // The passes are still in hand here, and nowhere else.
        owed = held
        let stops = held.map { seat in Task { await takeOff(seat) } }
        for stop in stops { await stop.value }
    }

    /// The passes go along: a trip joined before signing in is known only to this phone, and the
    /// server takes the person out of it in the same step. Everything goes, or nothing does.
    public func deleteAccount() async {
        let deleted: Bool? = await attempt(again: { [weak self] in await self?.deleteAccount() }) {
            let signedIn = await api.isSignedIn
            do {
                try await api.deleteAccount(passes: Array(passes.all().values))
            } catch let error as APIError where signedIn && error.code == "sign_in_required" {
                // There is no such account any more: an earlier try got through, and its answer was
                // lost.
            }
            return true
        }
        guard deleted == true else { return }
        forgetPerson()
        surroundings.forgetDay()
        await api.signOut()
    }

    /// Whoever was here is gone.
    private func forgetPerson() {
        person += 1
        account = nil
        holdsSignIn = false
        myTrips = []
        openSeq += 1
        close()
        owed = []
        passes.clear()
        opened = nil
        remember(nil)
        opening = false
        trouble = nil
        joining = nil
        dead = false
        viewing = false
        ownMode = nil
    }

    private func loadMyTrips() async {
        let asker = person, asked = asking
        // Signed out, or not reachable: the list stays as it is.
        guard let mine = try? await api.myTrips(), asker == person else { return }
        learnTime(mine.first, asked)
        // What is known of the open one is newer than the list.
        myTrips = mine.map { listed in trip.flatMap { $0.code == listed.code ? $0 : nil } ?? listed }
    }

    // MARK: Hosting and joining

    /// One without a day yet, and only for today.
    public func create(name: String) async {
        await started(name, lastDays(for: nil).lowerBound, nil) { [weak self] in await self?.create(name: name) }
    }

    /// False = it could not be started, or another trip has been opened since.
    @discardableResult
    private func started(_ name: String, _ lastDay: String, _ timeZone: String?, again: @escaping @MainActor () async -> Void) async -> Bool {
        openSeq += 1
        let asker = person, asked = asking
        let created = await attempt(opening: openSeq, again: again) {
            let answer = try await api.createTrip(name: name, lastDay: lastDay, timeZone: timeZone ?? deviceTimeZone.identifier)
            // It is theirs, also when they have gone on to another trip meanwhile.
            if asker == person { passes.setPass(answer.tripToken, for: answer.trip.code) }
            return answer
        }
        if let created {
            viewing = true
            adopt(created.trip, created.tripToken, asked)
        }
        if asker == person { await loadMyTrips() }
        return created != nil
    }

    /// Opening a share link, or one of the trips in the menu.
    ///
    /// Whoever is in it already goes straight in: with the pass this phone holds, or because they
    /// started it. Everybody else sees the invitation, but only once it is known to lead somewhere:
    /// nobody types a name for a trip that is over, and none is asked for because a request failed.
    public func open(code: String) async {
        viewing = true
        openSeq += 1
        let seq = openSeq
        joining = nil
        dead = false
        endedByHost = false
        if trip?.code == code {
            opening = false
            keepRoute()
            return await refresh()
        }
        opening = true
        await enter(code, seq)
        guard seq == openSeq else { return }
        opening = false
        keepRoute()
    }

    private enum Looked { case mine, open, dead }

    private func enter(_ code: String, _ seq: Int) async {
        let again: @MainActor () async -> Void = { [weak self] in await self?.open(code: code) }
        let asked = asking

        if let existing = passes.pass(for: code) {
            let opened = await attempt(about: code, opening: seq, again: again) { () async throws -> TripAnswer? in
                do {
                    return try await api.trip(code: code, pass: existing)
                } catch where Self.isOut(error) {
                    passes.setPass(nil, for: code)
                    return nil
                }
            }
            // Over, or not reachable: said, and nothing to be invited to.
            guard let opened else { return }
            if let opened { return adopt(opened.trip, opened.tripToken ?? existing, asked) }
        }

        // Who this is comes first: the host does not get invited to their own trip, and a name that
        // is known is filled in.
        let looked: Looked? = await attempt(about: code, opening: seq, again: again) {
            try await knowAccount()
            if account != nil, myTrips.isEmpty { await loadMyTrips() }
            if account != nil, myTrips.contains(where: { $0.code == code }) { return .mine }
            return try await api.tripIsOpen(code: code) ? .open : .dead
        }
        switch looked {
        case .mine: await join(code: code, displayName: account?.displayName ?? "", opening: seq)
        case .open: joining = code
        case .dead: noteGone(code)
        case nil: break
        }
    }

    /// Whether an invite still leads anywhere.
    public func isOpen(code: String) async throws -> Bool {
        try await api.tripIsOpen(code: code)
    }

    /// False = no name was given.
    @discardableResult
    public func join(code: String, displayName: String) async -> Bool {
        openSeq += 1
        return await join(code: code, displayName: displayName, opening: openSeq)
    }

    @discardableResult
    private func join(code: String, displayName: String, opening seq: Int) async -> Bool {
        let name = displayName.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty else {
            trouble = Trouble(message: "Type a name first. A nickname is fine.", about: .action)
            return false
        }
        let again: @MainActor () async -> Void = { [weak self] in await self?.join(code: code, displayName: name) }
        let asker = person, asked = asking
        let joined = await attempt(about: code, opening: seq, again: again) { () async throws -> TripResponse? in
            do {
                let answer = try await api.joinTrip(code: code, displayName: name)
                // They are in it, also when they have gone on to another trip meanwhile.
                if asker == person { passes.setPass(answer.tripToken, for: code) }
                return answer
            } catch where Self.isOut(error) {
                // It ended while they were typing.
                return nil
            }
        }
        guard let joined else { return true }
        joining = nil
        if let joined { adopt(joined.trip, joined.tripToken, asked) } else { noteGone(code) }
        return true
    }

    private func adopt(_ next: Trip, _ token: String, _ asked: Asked) {
        // Sharing was turned on for the people in the other trip, not for these.
        if next.code != trip?.code {
            takeOffTheOther(than: next.code)
            wanted = false
            stopWatching()
            reachedAt = nil
            picked = nil
        }
        dead = false
        dropRoute()
        changes += 1
        // Back in one whose map they are still to be taken off: that goes on here.
        let held = seat.flatMap { $0.code == next.code ? $0 : nil } ?? owed.first { $0.code == next.code } ?? Seat(next.code, token)
        owed.removeAll { $0.code == next.code }
        held.pass = token
        seat = held
        trip = heard(next, asked)
        oldAt = next.you?.position?.at
        passes.setPass(token, for: next.code)
        if asked.era == era {
            awake()
        } else if presence != .away {
            // Asked before Odyssey left the screen: how things are now is still to be heard.
            presence = .unanswered
            Task { await refresh() }
        }
        if over { stopForGood() } else { watchEnd() }
        if you?.position == nil, !held.switching { held.stuck = false }
        keepOpened()
        if next.code == left?.code { remember(nil) }
        // No look at once: this is the current trip, from the answer that has just come.
        stopRefreshing()
        keepRefreshing()
        // Opening somebody else's trip, the first question is "where am I supposed to be?", so it is
        // answered without waiting for a refresh or a tap.
        keepRoute()
    }

    /// Another trip comes in the place of this one, or of one that was not found again since Odyssey
    /// was started: what the others there may still see goes, however long it takes.
    private func takeOffTheOther(than code: String) {
        var last = mayBeSeen ? seat : nil
        if seat == nil, let opened, opened.code != code, opened.until.map({ serverNow < $0 }) ?? true {
            last = passes.pass(for: opened.code).map { Seat(opened.code, $0) }
        }
        guard let last else { return }
        owed.append(last)
        Task { await takeOff(last) }
    }

    public func leave() async {
        guard let trip, let held = seat else { return }
        let code = trip.code, name = trip.name
        let me = you?.displayName ?? inviteName
        // Still in it as long as the server has not heard: closing the trip here and dropping the
        // pass would leave them on everyone's map with nothing to leave by.
        guard await unlessOut(code, again: { [weak self] in await self?.leave() }, { try await api.leaveTrip(code: code, pass: held.pass) }) else { return }
        forgetPass(code)
        // Its link is dead for whoever is not in it: there is no way back to promise.
        if over {
            close()
            viewing = false
            return tell("You left the trip.")
        }
        // Remembered so leaving is reversible from the app rather than only from whoever still has
        // the link. The row and the position are gone from the server either way.
        remember(KnownTrip(code: code, name: name))
        close()
        viewing = false
        surroundings.tell(Message(
            text: "You left the trip. The same link lets you back in.",
            action: Message.Action(label: "Join again") { [weak self] in Task { await self?.rejoin(displayName: me) } }
        ))
    }

    /// Already out of it: what was asked for is so, whoever did it.
    private func unlessOut(_ code: String, again: @escaping @MainActor () async -> Void, _ run: @MainActor () async throws -> Void) async -> Bool {
        let done: Bool? = await attempt(about: code, again: again) {
            do { try await run() } catch where Self.isOut(error) {}
            return true
        }
        return done == true
    }

    /// Back into a trip this phone left. A fresh join: the old row and position went when they left,
    /// so this is a new membership under the same name.
    public func rejoin(displayName: String) async {
        guard let code = left?.code else { return }
        await join(code: code, displayName: displayName)
        guard trip?.code == code else { return }
        remember(nil)
        viewing = true
        keepRoute()
    }

    private func remember(_ next: KnownTrip?) {
        left = next
        leftTrips.remember(next)
    }

    public func end() async {
        guard let held = seat else { return }
        guard await unlessOut(held.code, again: { [weak self] in await self?.end() }, { try await api.endTrip(code: held.code, pass: held.pass) }) else { return }
        forgetTrip(held.code)
        viewing = false
        tell("The trip has ended for everyone.")
        await loadMyTrips()
    }

    /// Starts a trip around a day: the thing most people want after planning one.
    ///
    /// Created and filled in one step rather than making someone start a trip, find it, and come
    /// back for the plan. True = the trip is there, and its screen is up.
    @discardableResult
    public func createAround(name: String, title: String, plan: TripPlan, lastDay: String? = nil) async -> Bool {
        let lastDay = lastDay ?? lastDays(for: plan).lowerBound
        dayOnItsWay = true
        defer { dayOnItsWay = false }
        guard await started(name, lastDay, plan.timeZone, again: { [weak self] in
            _ = await self?.createAround(name: name, title: title, plan: plan, lastDay: lastDay)
        }) else { return false }
        await sharePlan(title: title, plan: plan)
        return true
    }

    /// The host moves the end of the trip, in either direction, also when it is over already.
    public func changeLastDay(to lastDay: String) async {
        guard let trip, lastDay != trip.lastDay else { return }
        let zone = trip.timeZone ?? plan?.timeZone ?? deviceTimeZone.identifier
        await change(again: { [weak self] in await self?.changeLastDay(to: lastDay) }, said: nil) {
            try await api.changeLastDay(code: $0.code, pass: $0.pass, lastDay: lastDay, timeZone: zone)
        }
    }

    /// Puts the day on the trip. One day per trip: adding another replaces it, which is the same
    /// thing the API does, so the screen never has to reconcile two. The first one is news only where
    /// the trip is not on screen: `said`.
    public func sharePlan(title: String, plan: TripPlan, said: String? = nil) async {
        let news = said ?? (trip?.sharedPlan == nil ? nil : Self.groupSeesIt)
        // Its clock is what "today" and the end of the trip are read by, so there is always one. The
        // clock of this phone is only a guess, and replaces none that is known.
        let sent = plan.on(clockOf: trip?.timeZone ?? deviceTimeZone.identifier)
        await change(again: { [weak self] in await self?.sharePlan(title: title, plan: plan, said: said) }, said: news) {
            try await api.sharePlan(code: $0.code, pass: $0.pass, title: title, plan: sent)
        }
    }

    public func unsharePlan() async {
        await change(again: { [weak self] in await self?.unsharePlan() }, said: "The day was taken off the trip.") {
            try await api.unsharePlan(code: $0.code, pass: $0.pass)
        }
    }

    /// Something the person changes in the open trip. The answer is the trip as it is now.
    private func change(again: @escaping @MainActor () async -> Void, said: String?, _ ask: @MainActor (Seat) async throws -> TripAnswer) async {
        var asked = asking
        guard let held = seat, let changed = await attempt(about: held.code, again: again, { try await ask(held) }) else { return }
        changes += 1
        guard asked.era == era else {
            // The trip was over meanwhile, or Odyssey away. It is done, but what else it says is old.
            keep(changed.tripToken, held)
            if presence != .away { await refresh(mine: true, said: said) }
            return
        }
        asked.changes = changes
        show(changed, held, asked, mine: true, said: said)
    }

    // MARK: The way to the group

    /// Tapping a stop makes it the one in the card; tapping the next one follows the clock again.
    public func showStop(_ index: Int) async {
        guard let plan, plan.stops.indices.contains(index) else { return }
        picked = index == nextIndex ? nil : index
        await askRoute()?.value
    }

    /// "Go by car" / "Go on foot": this person's way only.
    public func setMode(_ next: TravelMode) async {
        guard next != mode else { return }
        ownMode = next
        dropRoute()
        await askRoute()?.value
    }

    /// Asks again when the answer on screen is about another stop than the card (the group has moved
    /// on), or about somewhere this person no longer is. Called often, asks seldom: each is paid for,
    /// and says where this person is. So only while somebody looks at it.
    public func keepRoute() {
        guard presence == .here, viewing, !opening, joining == nil, !over, let from = hereNow, let to = cardIndex, !routing else { return }
        if let routedFrom, routedTo == to, routedFrom.distance(to: from) < Self.newRouteMeters { return }
        askRoute()
    }

    @discardableResult
    private func askRoute() -> Task<Void, Never>? {
        guard let held = seat else { return nil }
        guard presence == .here, !over, let from = hereNow, let to = cardIndex, let plan else {
            // Nowhere to route from, or to. Not an error: the phone simply has not said where it is
            // yet, or the group has no plan, or has done it. Or it is not known yet whether the trip
            // still goes on.
            dropRoute()
            return nil
        }

        routeSeq += 1
        let seq = routeSeq, asked = asking
        routedFrom = from
        routedTo = to
        routing = true
        let time = localTime(timers.now, of: plan).localTimeString, mode = mode
        return Task {
            defer { if seq == routeSeq { routing = false } }
            do {
                // The stop is always named: the way has to be the way to the one in the card.
                let next = try await api.memberRoute(code: held.code, pass: held.pass, origin: from, mode: mode, localTime: time, stopIndex: to)
                guard seq == routeSeq else { return }
                route = next
                works(.route)
            } catch {
                guard seq == routeSeq, !isNews(error, of: held.code, asked) else { return }
                // Taken off a moment ago, and we have not heard yet. Nothing went wrong.
                if (error as? APIError)?.code == "no_shared_plan" {
                    dropRoute()
                    return await refresh()
                }
                // A route that failed is not worth throwing someone out of a trip for; the stops are
                // still on the map and the next attempt is a tap away.
                fail(error, .route, routeAgain)
            }
        }
    }

    private var routeAgain: @MainActor () async -> Void {
        { [weak self] in await self?.askRoute()?.value }
    }

    /// There is nothing to go to any more, so neither is there a way to it, or a complaint about it.
    private func dropRoute() {
        routeSeq += 1
        route = nil
        routedFrom = nil
        routedTo = nil
        routing = false
        works(.route)
    }

    // MARK: The trip's screen, and the end of a trip

    /// Leaves the trip's screen only: the trip goes on, everyone stays on the map, and so do you.
    public func leaveView() {
        viewing = false
        joining = nil
        dead = false
        trouble = nil
    }

    /// There is no trip here any more: after leaving or ending it, or because it is gone.
    private func close() {
        wanted = false
        stopWatching()
        stopRefreshing()
        endTimer?.cancel()
        endTimer = nil
        dropRoute()
        seat = nil
        trip = nil
        picked = nil
        reachedAt = nil
        blocked = false
    }

    /// A trip that is gone is forgotten: no pass, no line in the menu, no "join again".
    private func forgetTrip(_ code: String) {
        forgetPass(code)
        owed.removeAll { $0.code == code }
        if left?.code == code { remember(nil) }
        myTrips = myTrips.filter { $0.code != code }
        if trip?.code == code { close() }
    }

    private func forgetPass(_ code: String) {
        passes.setPass(nil, for: code)
        if opened?.code == code { rememberOpened(nil) }
    }

    /// The open trip is the one to come back to: by the strip while it goes on, and by the Menu until
    /// it is deleted.
    private func keepOpened() {
        guard let trip else { return }
        // Without a last day it goes with its day, and that is no moment the server knows.
        let next = KnownTrip(code: trip.code, name: trip.name, until: trip.lastDay != nil || isRunning(trip) ? trip.endsAt : .distantPast)
        if next != opened { rememberOpened(next) }
    }

    private func rememberOpened(_ next: KnownTrip?) {
        opened = next
        passes.rememberOpened(next)
    }

    /// The trip was deleted while we were in it, or since we last looked.
    private func noteEnded(_ code: String) {
        let wasOpen = trip?.code == code
        // Of one that was over, or that nothing is known of, nobody can say that it was the host.
        endedByHost = trips.first { $0.code == code }.map { !isOver($0) } ?? false
        forgetTrip(code)
        trouble = nil
        // Its screen has nothing else to show; anywhere else the message is enough.
        dead = viewing
        if wasOpen || !viewing { surroundings.tell(Message(text: endedByHost ? "The host ended this trip." : "This trip has ended.")) }
    }

    /// The link leads nowhere any more, and nobody can say why.
    private func noteGone(_ code: String) {
        endedByHost = false
        forgetTrip(code)
        dead = viewing
        if !viewing { tell("Your group trip is over.") }
    }

    /// The others have this person on their map, or did a moment ago.
    private var isSeen: Bool { stuck || reachedAt != nil || you?.position != nil }

    /// They are on it, are about to be, or nobody can say for sure that they are not.
    private var mayBeSeen: Bool {
        guard let seat else { return false }
        return seat.stuck || seat.switching || seat.sending != nil || seat.tookOff || !over && (wanted || you?.sharing == true || you?.position != nil)
    }

    /// The moment has come: by the server's clock, or because it says so itself. Nobody has to be
    /// asked for this.
    private func atTheEnd() {
        guard let open = trip, open.over != true else { return }
        let seen = isSeen
        beginEra()
        trip = open.ended
        stopForGood()
        keepOpened()
        if seen, !viewing { tell(Self.offAtTheEnd) }
        seat?.tookOff = seen
        keepRefreshing()
        // The host may have made it longer a moment ago. That puts nobody back on the map.
        Task { await refresh() }
    }

    /// What this phone was doing for its place on the map. Nothing but the person's own hand starts
    /// it again.
    private func stopForGood() {
        wanted = false
        reachedAt = nil
        seat?.stuck = false
        stopWatching()
        dropRoute()
        works(.position)
        endTimer?.cancel()
        endTimer = nil
    }

    /// To the moment. Should the phone sleep through it, `tick` sees it, and so does every position
    /// before it is sent.
    private func watchEnd() {
        endTimer?.cancel()
        endTimer = nil
        guard goesByTheClock, !over, let end = trip?.endsAt else { return }
        endTimer = timers.after(.seconds(end.timeIntervalSince(timers.now) - ahead)) { [weak self] in
            self?.endTimer = nil
            self?.atTheEnd()
        }
    }

    // MARK: Sharing where you are

    public func startSharing() {
        guard seat != nil, watch == nil, !over else { return }
        trouble = nil
        wanted = true
        blocked = false
        seat?.stuck = false
        reachedAt = nil
        startWatching()
    }

    /// Back on screen: goes on with what the person turned on, and never with anything else. The
    /// switch may have been on before the app was started, or on another device; that is not this
    /// phone's to start again.
    public func resumeSharing() {
        guard wanted, seat != nil, watch == nil, !over else { return }
        startWatching()
    }

    private func startWatching() {
        // The first answer after coming back does it then: `wanted` says that it is to.
        guard presence == .here else { return }
        sharing = true
        awaitingFix = true
        watch = location.watch(
            onFix: { [weak self] fix in
                guard let self else { return }
                latest = fix
                // Send the first one at once rather than waiting out the interval: the point of
                // turning this on is appearing on the map, and five seconds of nothing reads as
                // broken.
                if awaitingFix { Task { await self.flush() } }
                keepRoute()
            },
            onError: { [weak self] error in
                guard let self else { return }
                switch error {
                case .unavailable:
                    // "Cannot tell right now": a tunnel, a lift, a phone between masts. The watch
                    // carries on, but the last fix is no longer one to keep sending as though it
                    // were current.
                    latest = nil
                case .denied:
                    // Nothing more will come, so say which. It is no fault in Odyssey, and
                    // "something went wrong" would send the person round the same loop.
                    blocked = true
                    Task { await self.withdraw() }
                }
            }
        )

        // Sent on a timer rather than on every fix: a phone can report many times a second, and the
        // map does not move meaningfully between them.
        pingTimer = timers.every(Self.pingInterval) { [weak self] in Task { await self?.flush() } }

        // While the phone is still asking, nothing runs out: `permissionChanged` starts it.
        if location.permission == .granted { startDeadline() }
    }

    /// Being allowed with no position forthcoming is silent by design, so it needs its own deadline:
    /// otherwise the switch lies.
    private func startDeadline() {
        guard fixDeadline == nil else { return }
        fixDeadline = timers.after(Self.firstFixDeadline) { [weak self] in
            guard let self else { return }
            fixDeadline = nil
            // With a position in hand it is the connection that is in the way, and `flush` says so.
            guard awaitingFix, latest == nil else { return }
            // It was on before: that is "no signal", which the switch says, and it keeps looking.
            guard reachedAt == nil else { return }
            trouble = Trouble(message: Self.noPositionInTime, about: .position) { [weak self] in self?.startSharing() }
            // "Nobody sees you" has to be so: an older position may still be on everyone's map.
            if you?.position != nil {
                Task { await self.withdraw() }
                return
            }
            wanted = false
            stopWatching()
        }
    }

    /// The person answered the question, or changed it in Settings.
    public func permissionChanged(_ state: LocationPermission) {
        if state != .denied { blocked = false }
        if state == .granted, sharing, awaitingFix, latest == nil { startDeadline() }
    }

    private func flush() async {
        // When the trip is over by now, this stops the watch, and there is no position left to send.
        tick()
        // One sent while the last is being taken off could stay on the map after another "off".
        guard let held = seat, let latest, held.sending == nil, !held.switching else { return }
        let request = Task {
            await send(held, latest)
            held.sending = nil
        }
        held.sending = request
        await request.value
    }

    private func send(_ held: Seat, _ fix: DeviceFix) async {
        let asked = asking
        do {
            let answer = try await api.putPosition(
                code: held.code, pass: held.pass, lat: fix.coordinate.lat, lng: fix.coordinate.lng, accuracyM: fix.accuracy
            )
            guard seat === held, asked.era == era else { return keep(answer.tripToken, held) }
            show(answer, held, asked)
            changes += 1
            // Turned off, refused or hidden while this was on its way: what is said now is about
            // that.
            guard sharing else { return }
            works(.position)
            reachedAt = timers.now
            awaitingFix = false
            clearDeadline()
        } catch {
            guard seat === held, asked.era == era, !isNews(error, of: held.code, asked) else { return }
            if sharing { fail(error, .position) { [weak self] in await self?.flush() } }
        }
    }

    private func clearDeadline() {
        fixDeadline?.cancel()
        fixDeadline = nil
    }

    /// Withdrawing consent: the position is erased on the server, not merely no longer sent.
    public func stopSharing() async {
        trouble = nil
        await withdraw()
    }

    private func withdraw() async {
        wanted = false
        reachedAt = nil
        stopWatching()
        if let seat { await takeOff(seat) }
    }

    /// Of the trip that is open, or of one from before.
    private func takeOff(_ held: Seat) async {
        guard !held.switching else { return }
        held.switching = true
        defer { held.switching = false }
        // A position still on its way would arrive after the erasing and put them back.
        await held.sending?.value
        var asked = asking
        do {
            let answer = try await api.stopSharing(code: held.code, pass: held.pass)
            held.stuck = false
            held.tookOff = false
            owed.removeAll { $0 === held }
            guard seat === held, asked.era == era else { return keep(answer.tripToken, held) }
            changes += 1
            asked.changes = changes
            show(answer, held, asked)
        } catch {
            guard !Self.isEnded(error), !Self.isOut(error) else {
                owed.removeAll { $0 === held }
                if seat === held {
                    _ = isNews(error, of: held.code)
                } else if passes.pass(for: held.code) == held.pass {
                    forgetTrip(held.code)
                }
                return
            }
            // Said by the switch itself, and tried again with the next look at the trip. Unless they
            // have turned it on again meanwhile.
            held.stuck = seat !== held || !wanted
            keepRefreshing()
        }
    }

    /// Stops the phone reporting, without touching what the server holds. This is what leaving the
    /// screen calls: closing the app is not the same as withdrawing consent, and the position we
    /// already sent ages out by itself within a few minutes.
    public func stopWatching() {
        watch?.stop()
        watch = nil
        latest = nil
        sharing = false
        awaitingFix = false
        clearDeadline()
        pingTimer?.cancel()
        pingTimer = nil
    }

    // MARK: Seeing everyone else

    /// It is not over, or its screen is up. Or this person is still to be taken off its map.
    private var isWorthAsking: Bool { trip != nil && (running != nil || viewing || stuck || seat?.tookOff == true) }

    /// Nobody sees anything of a trip that is over: one look when Odyssey comes back is enough.
    private func keepRefreshing() {
        guard goesByTheClock, refreshTimer == nil, isWorthAsking || !owed.isEmpty else { return }
        refreshTimer = timers.every(Self.refreshInterval) { [weak self] in
            guard let self else { return }
            guard isWorthAsking || !owed.isEmpty else { return stopRefreshing() }
            takeOffTheOthers()
            if isWorthAsking { Task { await self.refresh() } }
        }
    }

    private func takeOffTheOthers() {
        for held in owed { Task { await takeOff(held) } }
    }

    private func stopRefreshing() {
        refreshTimer?.cancel()
        refreshTimer = nil
    }

    /// Off screen nobody looks, so nobody asks either. `backOnScreen` goes on.
    func offScreen() {
        presence = .away
        absences += 1
        beginEra()
        stopWatching()
        stopRefreshing()
        endTimer?.cancel()
        endTimer = nil
    }

    /// The clock moves on, also while no trip is open: one that is over by now is not a running trip.
    func tick() {
        clock = timers.now
        if let trip, isOver(trip) { atTheEnd() }
        keepOpened()
    }

    /// Asks at once what the others see by now, and judges by the answer: the trip can be over, or go on
    /// for longer than this phone knows. Until then not one more position goes out, and no way is asked
    /// for; the first answer (`show`) goes on with what was turned on here.
    func backOnScreen() async {
        clock = timers.now
        let absence = absences
        // What could not be found for want of a signal may be found now.
        guard let open = trip else {
            presence = .here
            keepRefreshing()
            takeOffTheOthers()
            return await findAgain()
        }
        presence = .waking
        takeOffTheOthers()
        // By all that is known here nobody is on the map any more.
        if hasEnded(open) { trip?.members = open.members.map { $0.isYou ? $0 : $0.offTheMap } }
        await refresh()
        // It was answered, or has gone off screen again.
        guard presence == .waking, absence == absences else { return }
        presence = .unanswered
        tick()
        watchEnd()
        keepRefreshing()
    }

    public func refresh() async { await refresh(mine: false, said: nil) }

    private func refresh(mine: Bool, said: String?) async {
        guard let held = seat else { return }
        clock = timers.now
        if held.stuck { return await withdraw() }
        let asked = asking
        do {
            let answer = try await api.trip(code: held.code, pass: held.pass)
            // Whatever the message on screen is about, it is not this: a refresh that works says
            // nothing about a location that is blocked or a plan that could not be shared.
            guard show(answer, held, asked, mine: mine, said: said), held.tookOff else { return }
            held.tookOff = false
            // For the server a trip that was made longer in time never ended: it still shows them.
            if !wanted, you?.sharing == true || you?.position != nil { await withdraw() }
        } catch {
            guard seat === held else { return }
            // Only a trip that is genuinely gone closes the view. Everything else (a blip, a cold
            // start, a 500) is transient, and the next look in five seconds will sort it out.
            _ = isNews(error, of: held.code, asked)
        }
    }

    // MARK: The map

    /// The trip on the map: everyone who is on it, the stops, and this person's own way to the one
    /// in the card. Nil = no trip is open, or there is nothing in it to show.
    public var mapScene: MapScene? {
        guard let trip else { return nil }
        let rows = stopRows, card = cardIndex, others = pins.filter { !$0.isYou }
        // "Nobody is on the map any more" is true of this phone too.
        let you = over ? nil : hereNow ?? you?.position?.coordinate
        var scene = MapScene(step: "trip \(trip.code) \(trip.sharedPlan?.setAt ?? "")")
        scene.pins = rows.map {
            ScenePin(
                id: "stop-\($0.index)", at: $0.stop.coordinate, label: String($0.number), name: $0.stop.name, status: "Stop \($0.number)",
                rank: $0.shown ? .open : $0.state == .done ? .other : .picked, picked: $0.state != .done
            )
        }
        scene.people = others.compactMap { member in member.position.map { ScenePerson(id: member.id, at: $0.coordinate, name: member.displayName) } }
        scene.marks = you.map { [MapScene.Mark(label: "You", at: $0)] } ?? []
        // Somebody still in another country would make a dot of the group's day. "Show everyone" shows
        // them.
        scene.fit = scene.pins.map(\.at) + (scene.people.map(\.at) + scene.marks.map(\.at)).filter { at in
            rows.isEmpty || rows.contains { $0.stop.coordinate.distance(to: at) <= Reach.farMeters }
        }
        scene.focus = picked.flatMap { _ in card.map { "stop-\($0)" } }
        scene.path = routePath
        return scene.fit.isEmpty ? nil : scene
    }
}
