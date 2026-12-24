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

/// What a trip needs to know from the planner, and tells it. `PlannerModel` in the app.
@MainActor
public protocol TripSurroundings: AnyObject {
    /// Where this phone is, for the way to the group. Nil until there is a fix.
    var here: Coordinate? { get }
    /// On foot or by car: what a member starts with.
    var mode: TravelMode { get }
    var timeFormat: TimeFormat { get }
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
    /// "12 min walk for you."
    public var way: String?
    public var directions: URL?

    public var number: Int { index + 1 }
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

    // Says what happened and what to do about it. It is no fault in Odyssey.
    nonisolated static let noPositionInTime = "I couldn't find where you are, so nobody sees you. Check that location is switched on for this phone, then try again."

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
    public private(set) var trip: Trip? { didSet { if trip != oldValue { onChange?() } } }
    /// The trip opened last. It outlives the app, until the trip is left or over.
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
    /// Turned off, but the server has not taken the position away yet. Tried again until it has.
    public private(set) var stuck = false
    /// A position is being taken off the map right now.
    public private(set) var switching = false
    public private(set) var busy = false
    private(set) var trouble: Trouble?
    /// A live invite was opened, and no name has been given yet.
    public private(set) var joining: String?
    /// The link that was opened leads nowhere (any more).
    public private(set) var dead = false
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

    @ObservationIgnored private var pass: String?
    @ObservationIgnored private var watch: LocationWatch?
    @ObservationIgnored private var refreshTimer: Waiting?
    @ObservationIgnored private var pingTimer: Waiting?
    @ObservationIgnored private var fixDeadline: Waiting?
    /// Odyssey is not on screen: whatever answer still comes in, nothing starts now.
    @ObservationIgnored private var away = false
    /// The position on its way to the server. One at a time.
    @ObservationIgnored private var sending: Task<Void, Never>?
    /// Counts what this phone changed in the trip: a picture asked for before that is out of date.
    @ObservationIgnored private var changes = 0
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

    public var isSignedIn: Bool { account != nil }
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

    /// The trip this phone is in, for the strip over the three steps: also after Odyssey was closed,
    /// and not any more once its day has passed.
    public var running: KnownTrip? {
        guard let trip else { return opened }
        if let plan, let date = plan.date, DayPlanning.hasPassed(plan.stops, date: date, at: localTime(clock, of: plan)) {
            return nil
        }
        return KnownTrip(code: trip.code, name: trip.name)
    }

    /// That trip, when this person started it: the day being planned is its day.
    public var hosted: Trip? {
        running != nil && trip?.youAreHost == true ? trip : nil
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

    // The plan, by the clock at its place.

    public var plan: TripPlan? { trip?.sharedPlan?.plan }

    private func localTime(_ moment: Date, of plan: TripPlan) -> WallClock {
        WallClock(date: moment, in: plan.timeZone.flatMap(TimeZone.init(identifier:)) ?? deviceTimeZone)
    }

    /// The stop the group is at, or due at next. Nil = no plan, or all of it is over.
    public var nextIndex: Int? {
        plan.flatMap { DayPlanning.nextStopIndex($0.stops, date: $0.date, at: localTime(clock, of: $0)) }
    }
    public var cardIndex: Int? {
        if let picked, let plan, plan.stops.indices.contains(picked) { return picked }
        return nextIndex
    }
    public var dayDone: Bool { plan != nil && cardIndex == nil }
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
        return TripCard(
            stop: stop, index: index, isNext: index == nextIndex, time: time,
            way: way.map { "\(Format.travel(minutes: $0.minutes, mode: mode)) for you." },
            directions: Format.directionsURL(to: MapPlace(stop.coordinate), mode: mode)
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

    /// Everything the person asks for goes through here. `again` is the whole of it, with what they
    /// gave the first time; `code` is the trip it is about. Nil means it did not happen, and that
    /// whatever there was to say about it has been said. `opening` = which trip opened it belongs
    /// to: nobody waits for it any more once another one has been opened.
    private func attempt<T: Sendable>(
        about code: String? = nil, opening seq: Int? = nil, again: @escaping @MainActor () async -> Void,
        _ run: @MainActor () async throws -> T
    ) async -> T? {
        let asker = person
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
            // An ended trip is news, not a failed request, wherever it surfaces: reopening it from
            // the menu, sending a position, or the five-second refresh.
            if Self.isEnded(error) {
                if isWaitedFor { noteEnded(code ?? trip?.code) } else if let code { forgetTrip(code) }
                return nil
            }
            guard isWaitedFor else { return nil }
            // The client has let go of a sign-in the server no longer takes, so the screen does too.
            if (error as? APIError)?.code == "sign_in_required", await !api.isSignedIn, asker == person { account = nil }
            guard isWaitedFor else { return nil }
            fail(error, .action, again)
            return nil
        }
    }

    /// Every answer that carries the trip comes through here, whatever was asked, so a plan that was
    /// changed or taken off is noticed no matter which request heard of it first. `asOf` is what
    /// `changes` was when it was asked. `mine` = it is what this person just did, so it is no news.
    private func show(_ next: Trip, _ held: String, asOf: Int, mine: Bool = false) {
        // Closed or signed out meanwhile, or asked before something we have changed since.
        guard pass == held, asOf == changes else { return }
        let before = trip
        trip = next
        heard()

        // Sharing is on and the others have lost you all the same: say that it is looking again.
        if sharing, you?.position == nil { awaitingFix = true }
        // It has gone by itself, or on another device: there is nothing left to take off.
        if you?.position == nil { stuck = false }
        keepOpened()
        keepRefreshing()

        if let before, !mine {
            for member in next.members where !member.isYou && !before.members.contains(where: { $0.id == member.id }) {
                tell("\(member.displayName) joined the trip.")
            }
        }

        // The plan changed under us: the old route goes to the wrong place, or to no place at all.
        if next.sharedPlan?.setAt != before?.sharedPlan?.setAt {
            picked = nil
            dropRoute()
            if !mine, before != nil {
                tell(next.sharedPlan.map { "\($0.setBy) changed the day." } ?? "The day was taken off the trip.")
            }
        }
        keepRoute()
    }

    private func heard() {
        clock = timers.now
        heardAt = clock
    }

    // MARK: Account

    public func signIn(provider: String, idToken: String, name: String? = nil) async {
        let asker = person
        _ = await attempt(again: { [weak self] in await self?.signIn(provider: provider, idToken: idToken, name: name) }) {
            let account = try await api.signIn(provider: provider, idToken: idToken, name: name)
            guard asker == person else { return }
            self.account = account
            await loadMyTrips()
        }
    }

    /// Picks up a sign-in kept from before, quietly: a failure just means signed out. Several
    /// screens call this as they appear; what is known is not asked for again.
    public func restore() async {
        if left == nil { left = leftTrips.left() }
        async let providers: Void = loadProviders()
        async let account: Void = loadAccount()
        async let found: Void = findAgain()
        _ = await (providers, account, found)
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
        let seq = openSeq
        do {
            let found = try await api.trip(code: code, pass: held)
            if seq == openSeq { adopt(found, held, quietly: true) }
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
        guard account == nil, await api.isSignedIn, account == nil else { return }
        let asker = person
        let asked = accountAsked ?? Task {
            defer { accountAsked = nil }
            do {
                let me = try await api.me()
                if asker == person { account = me }
            } catch let error as APIError where !error.canRetry {
                return
            }
        }
        accountAsked = asked
        try await asked.value
    }

    /// Signing out hands this phone to whoever is next, so nothing that opens a trip stays on it:
    /// not the open trip, and not a pass that would let them see everyone in it, or end it. Nor does
    /// the day that was being put together.
    public func signOut() async {
        let code = trip?.code, held = pass
        let seen = sharing || sending != nil || you?.position != nil
        let last = sending
        forgetPerson()
        surroundings.forgetDay()
        let asker = person
        await api.signOut()
        // The buttons are about to be shown again: take what the client knows by now.
        let known = await api.signInProviders
        if asker == person { providers = known }
        // Off the map while the pass is still in hand. If it does not get through, the position goes
        // by itself in a few minutes, as it does for an app that was closed.
        if let code, let held, seen {
            await last?.value
            _ = try? await api.stopSharing(code: code, pass: held)
        }
    }

    public func deleteAccount() async {
        let deleted: Bool? = await attempt(again: { [weak self] in await self?.deleteAccount() }) {
            try await api.deleteAccount()
            return true
        }
        guard deleted == true else { return }
        let held = passes.all(), last = sending
        forgetPerson()
        surroundings.forgetDay()
        await api.signOut()
        // The server has taken them out of the trips it knows this account is in. A trip joined
        // before signing in is known only to this phone, by its pass.
        await last?.value
        for (code, pass) in held { _ = try? await api.leaveTrip(code: code, pass: pass) }
    }

    /// Whoever was here is gone.
    private func forgetPerson() {
        person += 1
        account = nil
        myTrips = []
        openSeq += 1
        close()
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
        let asker = person
        // Signed out, or not reachable: nothing to list.
        let mine = (try? await api.myTrips()) ?? []
        if asker == person { myTrips = mine }
    }

    // MARK: Hosting and joining

    public func create(name: String) async {
        await started(name) { [weak self] in await self?.create(name: name) }
    }

    /// False = it could not be started, or another trip has been opened since.
    @discardableResult
    private func started(_ name: String, again: @escaping @MainActor () async -> Void) async -> Bool {
        openSeq += 1
        let asker = person
        let created = await attempt(opening: openSeq, again: again) {
            let answer = try await api.createTrip(name: name)
            // It is theirs, also when they have gone on to another trip meanwhile.
            if asker == person { passes.setPass(answer.tripToken, for: answer.trip.code) }
            return answer
        }
        if let created {
            adopt(created.trip, created.tripToken)
            viewing = true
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
        if trip?.code == code {
            opening = false
            return await refresh()
        }
        opening = true
        await enter(code, seq)
        if seq == openSeq { opening = false }
    }

    private enum Looked { case mine, open, dead }

    private func enter(_ code: String, _ seq: Int) async {
        let again: @MainActor () async -> Void = { [weak self] in await self?.open(code: code) }

        if let existing = passes.pass(for: code) {
            let opened = await attempt(about: code, opening: seq, again: again) { () async throws -> Trip? in
                do {
                    return try await api.trip(code: code, pass: existing)
                } catch where Self.isOut(error) {
                    passes.setPass(nil, for: code)
                    return nil
                }
            }
            // Over, or not reachable: said, and nothing to be invited to.
            guard let opened else { return }
            if let trip = opened { return adopt(trip, existing) }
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
        let asker = person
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
        if let joined { adopt(joined.trip, joined.tripToken) } else { noteGone(code) }
        return true
    }

    private func adopt(_ next: Trip, _ token: String, quietly: Bool = false) {
        // Sharing was turned on for the people in the other trip, not for these.
        if next.code != trip?.code {
            wanted = false
            stopWatching()
            reachedAt = nil
            stuck = false
            picked = nil
        }
        dead = false
        dropRoute()
        pass = token
        trip = next
        oldAt = you?.position?.at
        heard()
        passes.setPass(token, for: next.code)
        keepOpened()
        if next.code == left?.code { remember(nil) }
        // No look at once: this is the current trip, from the answer that has just come.
        stopRefreshing()
        keepRefreshing()
        // Opening somebody else's trip, the first question is "where am I supposed to be?", so it is
        // answered without waiting for a refresh or a tap.
        if !quietly { askRoute() }
    }

    public func leave() async {
        guard let trip, let held = pass else { return }
        let code = trip.code, name = trip.name
        let me = you?.displayName ?? inviteName
        // Still in it as long as the server has not heard: closing the trip here and dropping the
        // pass would leave them on everyone's map with nothing to leave by.
        guard await unlessOut(code, again: { [weak self] in await self?.leave() }, { try await api.leaveTrip(code: code, pass: held) }) else { return }
        forgetPass(code)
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
    }

    private func remember(_ next: KnownTrip?) {
        left = next
        leftTrips.remember(next)
    }

    public func end() async {
        guard let code = trip?.code, let held = pass else { return }
        guard await unlessOut(code, again: { [weak self] in await self?.end() }, { try await api.endTrip(code: code, pass: held) }) else { return }
        forgetTrip(code)
        viewing = false
        tell("The trip has ended for everyone.")
        await loadMyTrips()
    }

    /// Starts a trip around a day: the thing most people want after planning one.
    ///
    /// Created and filled in one step rather than making someone start a trip, find it, and come
    /// back for the plan. True = the trip is there, and its screen is up.
    @discardableResult
    public func createAround(name: String, title: String, plan: TripPlan) async -> Bool {
        guard await started(name, again: { [weak self] in _ = await self?.createAround(name: name, title: title, plan: plan) }) else { return false }
        await sharePlan(title: title, plan: plan)
        return true
    }

    /// Puts the day on the trip. One day per trip: adding another replaces it, which is the same
    /// thing the API does, so the screen never has to reconcile two.
    public func sharePlan(title: String, plan: TripPlan) async {
        let first = trip?.sharedPlan == nil
        let done = await change(again: { [weak self] in await self?.sharePlan(title: title, plan: plan) }) { code, held in
            try await api.sharePlan(code: code, pass: held, title: title, plan: plan)
        }
        if done, !first { tell("The group sees this day now.") }
    }

    public func unsharePlan() async {
        let done = await change(again: { [weak self] in await self?.unsharePlan() }) { code, held in
            try await api.unsharePlan(code: code, pass: held)
        }
        if done { tell("The day was taken off the trip.") }
    }

    /// Something the person changes in the open trip. The answer is the trip as it is now.
    private func change(again: @escaping @MainActor () async -> Void, _ ask: @MainActor (String, String) async throws -> Trip) async -> Bool {
        guard let code = trip?.code, let held = pass else { return false }
        guard let changed = await attempt(about: code, again: again, { try await ask(code, held) }) else { return false }
        changes += 1
        show(changed, held, asOf: changes, mine: true)
        return true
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
    /// on), or about somewhere this person no longer is. Called often, asks seldom: each is paid for.
    public func keepRoute() {
        guard let from = hereNow, let to = cardIndex, !routing else { return }
        if let routedFrom, routedTo == to, routedFrom.distance(to: from) < Self.newRouteMeters { return }
        askRoute()
    }

    @discardableResult
    private func askRoute() -> Task<Void, Never>? {
        guard let code = trip?.code, let pass else { return nil }
        guard let from = hereNow, let to = cardIndex, let plan else {
            // Nowhere to route from, or to. Not an error: the phone simply has not said where it is
            // yet, or the group has no plan, or has done it.
            dropRoute()
            return nil
        }

        routeSeq += 1
        let seq = routeSeq
        routedFrom = from
        routedTo = to
        routing = true
        let time = localTime(timers.now, of: plan).localTimeString, mode = mode
        return Task {
            defer { if seq == routeSeq { routing = false } }
            do {
                // The stop is always named: the way has to be the way to the one in the card.
                let next = try await api.memberRoute(code: code, pass: pass, origin: from, mode: mode, localTime: time, stopIndex: to)
                guard seq == routeSeq else { return }
                route = next
                works(.route)
            } catch {
                guard seq == routeSeq else { return }
                if Self.isEnded(error) { return noteEnded(code) }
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
        dropRoute()
        pass = nil
        trip = nil
        picked = nil
        reachedAt = nil
        stuck = false
        blocked = false
    }

    /// A trip that is over is forgotten: no pass, no line in the menu, no "join again".
    private func forgetTrip(_ code: String) {
        forgetPass(code)
        if left?.code == code { remember(nil) }
        myTrips = myTrips.filter { $0.code != code }
        if trip?.code == code { close() }
    }

    private func forgetPass(_ code: String) {
        passes.setPass(nil, for: code)
        if opened?.code == code { rememberOpened(nil) }
    }

    /// The open trip is the one to come back to, for as long as its day has not passed.
    private func keepOpened() {
        if running != opened { rememberOpened(running) }
    }

    private func rememberOpened(_ next: KnownTrip?) {
        opened = next
        passes.rememberOpened(next)
    }

    /// The trip was ended while we were in it, or since we last looked.
    private func noteEnded(_ code: String?) {
        let wasOpen = trip != nil && trip?.code == code
        if let code { forgetTrip(code) }
        trouble = nil
        // Its screen has nothing else to show; anywhere else the message is enough.
        dead = viewing
        if wasOpen || !viewing { surroundings.tell(Message(text: "The host ended this trip.")) }
    }

    /// The link leads nowhere any more, and nobody can say why.
    private func noteGone(_ code: String) {
        forgetTrip(code)
        dead = viewing
        if !viewing { tell("Your group trip is over.") }
    }

    // MARK: Sharing where you are

    public func startSharing() {
        guard trip != nil, pass != nil, watch == nil else { return }
        trouble = nil
        wanted = true
        blocked = false
        stuck = false
        reachedAt = nil
        startWatching()
    }

    /// Back on screen: goes on with what the person turned on, and never with anything else. The
    /// switch may have been on before the app was started, or on another device; that is not this
    /// phone's to start again.
    public func resumeSharing() {
        guard wanted, trip != nil, pass != nil, watch == nil else { return }
        startWatching()
    }

    private func startWatching() {
        // Then `backOnScreen` does it: `wanted` says that it is to.
        guard !away else { return }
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
        guard let code = trip?.code, let held = pass, let latest, sending == nil else { return }
        let request = Task {
            await send(code, held, latest)
            sending = nil
        }
        sending = request
        await request.value
    }

    private func send(_ code: String, _ held: String, _ fix: DeviceFix) async {
        let asOf = changes
        do {
            let answer = try await api.putPosition(
                code: code, pass: held, lat: fix.coordinate.lat, lng: fix.coordinate.lng, accuracyM: fix.accuracy
            )
            guard pass == held else { return }
            show(answer, held, asOf: asOf)
            changes += 1
            // Turned off, refused or hidden while this was on its way: what is said now is about
            // that.
            guard sharing else { return }
            works(.position)
            reachedAt = timers.now
            awaitingFix = false
            clearDeadline()
        } catch {
            guard pass == held else { return }
            if Self.isEnded(error) { return noteEnded(code) }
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
        guard let code = trip?.code, let held = pass, !switching else { return }
        switching = true
        defer { switching = false }
        do {
            // A position still on its way would arrive after the erasing and put them back.
            await sending?.value
            let answer = try await api.stopSharing(code: code, pass: held)
            guard pass == held else { return }
            changes += 1
            stuck = false
            show(answer, held, asOf: changes)
        } catch {
            guard pass == held else { return }
            // Said by the switch itself, and tried again with the next look at the trip. Unless they
            // have turned it on again meanwhile.
            if Self.isEnded(error) { return noteEnded(code) }
            stuck = !wanted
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

    /// Its day has not passed, or its screen is up. Or this person is still to be taken off its map.
    private var isWorthAsking: Bool { trip != nil && (running != nil || viewing || stuck) }

    /// Nobody sees anything of a trip that is over: one look when Odyssey comes back is enough.
    private func keepRefreshing() {
        guard !away, refreshTimer == nil, isWorthAsking else { return }
        refreshTimer = timers.every(Self.refreshInterval) { [weak self] in
            guard let self else { return }
            guard isWorthAsking else { return stopRefreshing() }
            Task { await self.refresh() }
        }
    }

    private func stopRefreshing() {
        refreshTimer?.cancel()
        refreshTimer = nil
    }

    /// Off screen nobody looks, so nobody asks either. `backOnScreen` goes on.
    func offScreen() {
        away = true
        stopWatching()
        stopRefreshing()
    }

    /// The clock moves on, also while no trip is open: a day that has passed is not a running trip.
    func tick() {
        clock = timers.now
    }

    func backOnScreen() async {
        away = false
        tick()
        resumeSharing()
        // What could not be found for want of a signal may be found now.
        guard trip != nil else { return await findAgain() }
        keepRefreshing()
        await refresh()
    }

    public func refresh() async {
        guard let code = trip?.code, let held = pass else { return }
        clock = timers.now
        if stuck { return await withdraw() }
        let asOf = changes
        do {
            show(try await api.trip(code: code, pass: held), held, asOf: asOf)
            // Whatever the message on screen is about, it is not this: a refresh that works says
            // nothing about a location that is blocked or a plan that could not be shared.
        } catch {
            guard pass == held else { return }
            // Only a trip that is genuinely gone closes the view. Everything else (a blip, a cold
            // start, a 500) is transient, and the next look in five seconds will sort it out.
            if Self.isEnded(error) { return noteEnded(code) }
            if Self.isOut(error) { noteGone(code) }
        }
    }

    // MARK: The map

    /// The trip on the map: everyone who is on it, the stops, and this person's own way to the one
    /// in the card. Nil = no trip is open, or there is nothing in it to show.
    public var mapScene: MapScene? {
        guard let trip else { return nil }
        let rows = stopRows, card = cardIndex, others = pins.filter { !$0.isYou }
        let you = hereNow ?? you?.position?.coordinate
        var scene = MapScene(step: "trip \(trip.code) \(trip.sharedPlan?.setAt ?? "")")
        scene.pins = rows.map {
            ScenePin(
                id: "stop-\($0.index)", at: $0.stop.coordinate, label: String($0.number), name: $0.stop.name, status: "Stop \($0.number)",
                rank: $0.shown ? .open : $0.state == .done ? .other : .picked, picked: $0.state != .done
            )
        }
        scene.people = others.compactMap { member in member.position.map { ScenePerson(id: member.id, at: $0.coordinate, name: member.displayName) } }
        scene.marks = you.map { [MapScene.Mark(label: "You", at: $0)] } ?? []
        scene.fit = scene.pins.map(\.at) + scene.people.map(\.at) + scene.marks.map(\.at)
        scene.focus = picked.flatMap { _ in card.map { "stop-\($0)" } }
        scene.path = routePath
        return scene.fit.isEmpty ? nil : scene
    }
}
