import Foundation
import Observation

/// Continuous device fixes, for sharing your position inside a group trip.
///
/// Separate from `LocationProviding`, which is one-shot: this one keeps reporting, and the
/// caller stops it. CoreLocation in the app, a fake in tests.
public protocol LocationWatching: Sendable {
    /// Starts reporting. Returns a handle; releasing or cancelling it stops the updates.
    func watch(onFix: @escaping @Sendable (Coordinate, Int?) -> Void, onError: @escaping @Sendable (Error) -> Void) -> LocationWatch
}

public protocol LocationWatch: Sendable {
    func stop()
}

/// One trip pass per trip, so relaunching does not make you a second pin on the map.
public protocol TripPassStoring: Sendable {
    func pass(for code: String) -> String?
    func setPass(_ pass: String?, for code: String)
}

/// A trip somebody left, kept so that leaving is not a dead end.
public struct LeftTrip: Codable, Sendable, Equatable {
    public let code: String
    public let name: String

    public init(code: String, name: String) {
        self.code = code
        self.name = name
    }
}

/// Remembers the last trip this device left, so "you can rejoin later" is a button rather than
/// a hope that somebody still has the link.
/// A day plan someone wants to start a group trip from, kept while they sign in.
public struct PendingTripPlan: Equatable, Sendable {
    public let title: String
    public let stops: [SharedPlanStop]
}

public protocol LeftTripStoring: Sendable {
    func left() -> LeftTrip?
    func remember(_ trip: LeftTrip?)
}

public final class UserDefaultsLeftTrip: LeftTripStoring, @unchecked Sendable {
    private let defaults: UserDefaults
    private let key = "odyssey.left-trip"

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    public func left() -> LeftTrip? {
        guard let data = defaults.data(forKey: key) else { return nil }
        return try? JSONDecoder().decode(LeftTrip.self, from: data)
    }

    public func remember(_ trip: LeftTrip?) {
        guard let trip, let data = try? JSONEncoder().encode(trip) else {
            defaults.removeObject(forKey: key)
            return
        }
        defaults.set(data, forKey: key)
    }
}

public final class UserDefaultsTripPasses: TripPassStoring, @unchecked Sendable {
    private let defaults: UserDefaults
    private let prefix = "odyssey.trip."

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    public func pass(for code: String) -> String? {
        defaults.string(forKey: prefix + code)
    }

    public func setPass(_ pass: String?, for code: String) {
        if let pass {
            defaults.set(pass, forKey: prefix + code)
        } else {
            defaults.removeObject(forKey: prefix + code)
        }
    }
}

/// How often the app sends its own position, and how often it asks where everyone else is.
public enum TripTiming {
    public static let ping: Duration = .seconds(5)
    public static let refresh: Duration = .seconds(5)
    /// Permission can be granted and still produce no position — a phone indoors, or a
    /// simulator with no location set. Without a deadline the switch would sit there claiming
    /// to share while nothing was being sent.
    public static let firstFix: Duration = .seconds(20)
}

/// Group trips on the phone: signing in, hosting, joining by link, and putting yourself on the
/// map for the others.
///
/// Two behaviours here are promises the privacy policy makes out loud, not implementation
/// details: sharing runs only while Odyssey is on screen, and switching it off erases the
/// position on the server rather than merely ceasing to send.
@MainActor
@Observable
public final class TripModel {
    public private(set) var account: Account?
    public private(set) var trip: Trip? {
        didSet {
            // A way to the group belongs to one shared plan: when that plan is taken off, or
            // another takes its place, nobody may be sent along the old one.
            if trip?.sharedPlan?.setAt != oldValue?.sharedPlan?.setAt { forgetRoute() }
        }
    }
    public private(set) var myTrips: [Trip] = []
    public private(set) var sharing = false
    /// Asked to share, but nothing has reached the server yet.
    public private(set) var awaitingFix = false
    public private(set) var busy = false
    public private(set) var error: String?
    /// What became of a trip that is no longer here, for the people who were in it.
    ///
    /// Kept apart from `error` because nothing failed: the request worked and the answer was
    /// that the trip is over. It also has to outlive `close()`, since it is read after the map
    /// has emptied rather than before.
    public private(set) var notice: String?
    /// This member's own way to where the group is going. Nil for the host, who has their own
    /// plan on screen, and nil before anyone has shared one.
    public private(set) var route: MemberRoute?
    public private(set) var routing = false
    /// What the last `routeToStop` that failed asked for (nil: wherever the group is) and said.
    private var failedRoute: (stopIndex: Int?, message: String)?
    /// The last trip left on this device, offered back as "Rejoin". Leaving is a decision about
    /// today, not a door that locks behind you.
    public private(set) var left: LeftTrip?
    /// Set when a share link was opened and we do not yet know what to call the person.
    public private(set) var joiningCode: String?
    /// A plan waiting on the sign-in that "Start a group trip from this" asked for. The trip
    /// starts the moment sign-in succeeds, so nobody has to go back and find the button again.
    public private(set) var pendingPlan: PendingTripPlan?
    /// Which sign-in buttons are worth showing at all.
    public private(set) var providers: [String] = []
    /// The panel is collapsed, but the trip is still open and still refreshing. These used to be
    /// the same thing: "Hide" called close(), which cleared the trip — so everyone else's pins
    /// vanished off the map, which is the opposite of what the button says it does.
    public private(set) var panelHidden = false
    /// Sharing stopped because the device refused location. Kept apart from `error` so the
    /// screen can offer the one thing that fixes it, which is Settings, not "Try again".
    public private(set) var sharingBlocked = false
    /// The sign-in buttons could not be fetched: offline, or the API is down. Not the same as a
    /// deployment with no sign-in at all, and the screen must not say that it is.
    public private(set) var providersUnavailable = false

    @ObservationIgnored private let api: APIClient
    @ObservationIgnored private let watcher: LocationWatching
    @ObservationIgnored private let passes: TripPassStoring
    @ObservationIgnored private let leftTrips: LeftTripStoring

    @ObservationIgnored private var pass: String?
    @ObservationIgnored private var watch: LocationWatch?
    @ObservationIgnored private var refreshTask: Task<Void, Never>?
    @ObservationIgnored private var pingTask: Task<Void, Never>?
    @ObservationIgnored private var deadlineTask: Task<Void, Never>?
    @ObservationIgnored private var latest: (Coordinate, Int?)?

    /// How long between asking where everyone is. Injectable only so a test can prove what the
    /// loop does: whether an ended trip reaches the panel depends on the loop, not just on
    /// `refresh()`, and five real seconds per assertion is not a test anybody runs.
    @ObservationIgnored private let refreshInterval: Duration

    public init(
        api: APIClient,
        watcher: LocationWatching,
        passes: TripPassStoring = UserDefaultsTripPasses(),
        leftTrips: LeftTripStoring = UserDefaultsLeftTrip(),
        refreshInterval: Duration = TripTiming.refresh,
    ) {
        self.api = api
        self.watcher = watcher
        self.passes = passes
        self.leftTrips = leftTrips
        self.refreshInterval = refreshInterval
        left = leftTrips.left()
    }

    public var isSignedIn: Bool { account != nil }
    /// Everyone with something worth drawing. The map shows nothing for the rest.
    public var pins: [TripMember] { trip?.pins ?? [] }
    public var members: [TripMember] { trip?.members ?? [] }

    // MARK: Account

    public func restore() async {
        // The provider list comes with an anonymous session. A launch that starts signed in never
        // asks for one by itself, so it is asked for here: otherwise signing out would find the
        // list empty and the screen would say that signing in is not set up.
        await reloadProviders()

        guard await api.isSignedIn else { return }
        do {
            account = try await api.me()
            await loadMyTrips()
        } catch {
            // A stored token the server no longer honours simply means signed out.
            account = nil
        }
    }

    public func signIn(provider: String, idToken: String, name: String?) async {
        await guarded {
            self.account = try await self.api.signIn(provider: provider, idToken: idToken, name: name)
            await self.loadMyTrips()
        }
        if isSignedIn, let pending = pendingPlan {
            pendingPlan = nil
            await createAround(title: pending.title, stops: pending.stops)
        }
    }

    /// "Start a group trip from this": now when signed in, otherwise straight after signing in.
    public func startTrip(title: String, stops: [SharedPlanStop]) async {
        if isSignedIn {
            pendingPlan = nil
            await createAround(title: title, stops: stops)
        } else {
            pendingPlan = PendingTripPlan(title: title, stops: stops)
        }
    }

    /// The trip screen closed without signing in: the person changed their mind, and a trip
    /// they did not ask for again must not appear the next time they sign in.
    public func forgetPendingPlan() {
        pendingPlan = nil
    }

    /// A sign-in that never got as far as the API — a cancelled sheet is handled by the caller,
    /// but a misconfigured client or a sheet that failed to open has to say something.
    public func reportSignInProblem(_ message: String = "Could not sign in with Google. Try again.") {
        error = message
    }

    public func signOut() async {
        await api.signOut()
        account = nil
        pendingPlan = nil
        myTrips = []
        // The buttons are about to be shown again: take what the client knows by now.
        await reloadProviders()
    }

    /// Asks again which sign-in buttons to show. "Try again" after a launch with no connection.
    public func reloadProviders() async {
        do {
            providers = try await api.loadSignInProviders()
            providersUnavailable = false
        } catch {
            providersUnavailable = true
        }
    }

    public func deleteAccount() async {
        await guarded {
            try await self.api.deleteAccount()
            self.stopWatching()
            self.account = nil
            self.myTrips = []
            self.trip = nil
            self.pass = nil
            // Said once, plainly, because the only other sign is that the buttons came back.
            self.notice = "Your account is deleted, with the trips you started and everyone's positions in them."
        }
    }

    private func loadMyTrips() async {
        myTrips = (try? await api.myTrips()) ?? []
    }

    // MARK: Hosting and joining

    public func create(name: String) async {
        await guarded {
            let created = try await self.api.createTrip(name: name)
            self.adopt(created.trip, pass: created.tripToken)
            await self.loadMyTrips()
        }
    }

    /// Starts a trip around a day plan: the thing most people actually want after planning one.
    ///
    /// Creating and attaching in one step rather than making someone start a trip, find it, and
    /// then go back for the plan. The trip takes the plan's name, because "Museums · Mon 5 Oct"
    /// is what the group is being invited to.
    public func createAround(title: String, stops: [SharedPlanStop]) async {
        await guarded {
            let created = try await self.api.createTrip(name: title)
            self.adopt(created.trip, pass: created.tripToken)
            self.trip = try await self.api.sharePlan(
                code: created.trip.code, pass: created.tripToken, title: title, stops: stops,
            )
            await self.loadMyTrips()
        }
    }

    /// Opening a share link, or reopening one of your own trips.
    ///
    /// A pass held on this device rejoins silently. Without one, someone signed in is rejoined
    /// under their account name — the API hands a signed-in person their existing membership
    /// back — so a host is never asked to join their own trip and a second device does not add
    /// a second pin. Only a guest with no account has to say what to call them.
    public func open(code: String) async {
        notice = nil

        if let existing = passes.pass(for: code) {
            do {
                adopt(try await api.trip(code: code, pass: existing), pass: existing)
                return
            } catch let api as APIError where Self.hasEnded(api) {
                // Ended means ended: there is nothing to rejoin, and trying would replace a clear
                // explanation with "that trip link is not valid any more".
                noteEnded(code)
                return
            } catch {
                passes.setPass(nil, for: code)
            }
        }

        if let name = account?.displayName {
            await join(code: code, displayName: name)
            return
        }

        joiningCode = code
    }

    /// "Not now" on an invite: nothing was joined, so there is nothing to undo.
    public func cancelJoining() {
        joiningCode = nil
    }

    public func join(code: String, displayName: String) async {
        await guarded {
            let joined = try await self.api.joinTrip(code: code, displayName: displayName)
            self.adopt(joined.trip, pass: joined.tripToken)
            self.joiningCode = nil
        }
    }

    private func adopt(_ next: Trip, pass token: String) {
        notice = nil
        error = nil
        forgetRoute()
        if next.code == left?.code { remember(nil) }
        trip = next
        pass = token
        passes.setPass(token, for: next.code)
        sharing = next.you?.sharing ?? false
        startRefreshing()
    }

    public func leave() async {
        guard let code = trip?.code, let pass else { return }
        let name = trip?.name ?? code
        await guarded { try await self.api.leaveTrip(code: code, pass: pass) }
        passes.setPass(nil, for: code)
        // Remembered so leaving is reversible from the app rather than only from whoever still
        // has the link. The row and the position are gone from the server either way.
        remember(LeftTrip(code: code, name: name))
        close()
    }

    /// Back into a trip this device left. A fresh join: the old row and position went when they
    /// left, so this is a new membership under the same name.
    public func rejoin(displayName: String) async {
        guard let code = left?.code else { return }
        await join(code: code, displayName: displayName)
        if trip != nil { remember(nil) }
    }

    public func forgetLeftTrip() {
        remember(nil)
    }

    private func remember(_ trip: LeftTrip?) {
        left = trip
        leftTrips.remember(trip)
    }

    public func end() async {
        guard let code = trip?.code, let pass else { return }
        await guarded { try await self.api.endTrip(code: code, pass: pass) }
        passes.setPass(nil, for: code)
        close()
        await loadMyTrips()
    }

    /// You are on somebody else's trip: the planner is not yours, and the map should show your
    /// way to the group rather than the host's loop.
    public var isMember: Bool { trip != nil && trip?.youAreHost == false }

    public var sharedStops: [SharedPlanStop] { trip?.sharedPlan?.plan.stops ?? [] }

    /**
     Asks for your own way to where the group is going.

     `stopIndex` is what tapping a stop in the itinerary sends; without it the server reads the
     plan's timetable, so three clients cannot each decide where the group is.
     */
    public func routeToStop(_ stopIndex: Int? = nil, from origin: Coordinate?, mode: TravelMode, localTime: String) async {
        guard let code = trip?.code, let pass, isMember, let plan = trip?.sharedPlan, let origin else {
            // Nowhere to go, or nowhere to route from. Not a failure: there is no plan, or the
            // device has not said where it is yet. Either way the old directions are over.
            forgetRoute()
            return
        }

        routing = true
        defer { routing = false }
        do {
            let answer = try await api.memberRoute(
                code: code, pass: pass, origin: origin, mode: mode, localTime: localTime, stopIndex: stopIndex,
            )
            // The plan was taken off or swapped while this was on its way: it leads nowhere now.
            guard trip?.sharedPlan?.setAt == plan.setAt else { return }
            route = answer
            failedRoute = nil
            error = nil
        } catch let api as APIError where Self.hasEnded(api) {
            noteEnded(code)
        } catch is CancellationError {
            // Asked again from another place, or the other way round: the newer answer counts.
        } catch {
            guard trip?.sharedPlan?.setAt == plan.setAt else { return }
            // A route that failed is not worth throwing somebody out of a trip for: the stops
            // are still on the map and trying again is a tap away.
            let message = Self.describe(error)
            self.error = message
            failedRoute = (stopIndex, message)
        }
    }

    /// The last `routeToStop` failed, its message is still up, and "Try again" can ask for the
    /// same stop.
    public var canRetryRoute: Bool { failedRoute != nil && failedRoute?.message == error }

    /// "Try again" after a failed `routeToStop`: the stop is the one that was asked for, everything
    /// else is as it is now.
    public func retryRoute(from origin: Coordinate?, mode: TravelMode, localTime: String) async {
        guard canRetryRoute, let failedRoute else { return }
        await routeToStop(failedRoute.stopIndex, from: origin, mode: mode, localTime: localTime)
    }

    private func forgetRoute() {
        // Not finding the way to a plan that is gone is no longer a problem either.
        if canRetryRoute { error = nil }
        route = nil
        failedRoute = nil
    }

    /// The line to draw: their own way there, or a straight one when no geometry came back.
    public func routePath(from origin: Coordinate?) -> [Coordinate] {
        guard let route, let origin else { return [] }

        let road = route.encodedPolyline.map { Polyline.decode($0) } ?? []
        return road.count > 1 ? road : [origin, route.stop.coordinate]
    }

    /// Hands the day plan to the group. One plan per trip, so this replaces whatever was there.
    public func sharePlan(title: String, stops: [SharedPlanStop]) async {
        guard let code = trip?.code, let pass else { return }
        await guarded {
            self.trip = try await self.api.sharePlan(code: code, pass: pass, title: title, stops: stops)
        }
    }

    public func unsharePlan() async {
        guard let code = trip?.code, let pass else { return }
        await guarded {
            self.trip = try await self.api.unsharePlan(code: code, pass: pass)
        }
    }

    /// Collapses the panel. The trip stays open and the pins keep moving.
    public func hidePanel() {
        panelHidden = true
    }

    public func showPanel() {
        panelHidden = false
        // Worth a request: the app may have been in the background with the refresh suspended.
        Task { await refresh() }
    }

    /// Leaves the trip *view*: used when the trip is gone, or after leaving or ending it. This
    /// does stop the pins, because there is no longer a trip to draw.
    public func close() {
        stopWatching()
        refreshTask?.cancel()
        refreshTask = nil
        trip = nil
        pass = nil
        sharing = false
        panelHidden = false
    }

    // MARK: Sharing where you are

    public func startSharing() {
        guard trip != nil, pass != nil, watch == nil else { return }
        sharing = true
        awaitingFix = true
        error = nil
        sharingBlocked = false

        watch = watcher.watch(
            onFix: { [weak self] coordinate, accuracy in
                Task { @MainActor in
                    guard let self else { return }
                    self.latest = (coordinate, accuracy)
                    // Send the first one at once: five seconds of nothing reads as broken.
                    if self.awaitingFix { await self.flush() }
                }
            },
            onError: { [weak self] failure in
                Task { @MainActor in
                    guard let self else { return }
                    await self.stopSharing()
                    // Turning location off for Odyssey is the usual reason, and the switch
                    // flicking back to off with no word said reads as a bug.
                    if (failure as? LocationError) == .denied {
                        self.sharingBlocked = true
                        self.error = "Location access is off for Odyssey, so nothing was shared. Allow it in Settings, then switch this on again."
                    }
                }
            }
        )

        pingTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: TripTiming.ping)
                guard let self, !Task.isCancelled else { return }
                await self.flush()
            }
        }

        deadlineTask = Task { [weak self] in
            try? await Task.sleep(for: TripTiming.firstFix)
            guard let self, !Task.isCancelled, self.awaitingFix else { return }
            self.stopWatching()
            self.error = "Could not get a position from this device, so nothing was shared."
        }
    }

    private func flush() async {
        guard let code = trip?.code, let pass, let (coordinate, accuracy) = latest else { return }
        do {
            trip = try await api.putPosition(code: code, pass: pass, lat: coordinate.lat, lng: coordinate.lng, accuracyM: accuracy)
            awaitingFix = false
            deadlineTask?.cancel()
            deadlineTask = nil
            clearBackgroundError()
        } catch let api as APIError where Self.hasEnded(api) {
            noteEnded(code)
        } catch {
            self.error = Self.describe(error)
            backgroundError = self.error
        }
    }

    /// The message the background send last put up, which a later success may take down.
    private var backgroundError: String?

    private func clearBackgroundError() {
        if let error, error == backgroundError { self.error = nil }
        backgroundError = nil
    }

    private static func hasEnded(_ error: APIError) -> Bool {
        if case .tripEnded = error { return true }
        return false
    }

    /// Withdrawing consent. The coordinates are erased on the server, not merely no longer sent.
    public func stopSharing() async {
        let code = trip?.code
        let heldPass = pass
        stopWatching()
        guard let code, let heldPass else { return }
        do {
            trip = try await api.stopSharing(code: code, pass: heldPass)
            error = nil
        } catch {
            self.error = Self.describe(error)
        }
    }

    /// Stops the device reporting without touching what the server holds. This is what
    /// backgrounding the app calls: closing Odyssey is not the same as withdrawing consent,
    /// and the position already sent ages out by itself within a few minutes.
    public func stopWatching() {
        watch?.stop()
        watch = nil
        latest = nil
        sharing = false
        awaitingFix = false
        pingTask?.cancel()
        pingTask = nil
        deadlineTask?.cancel()
        deadlineTask = nil
    }

    // MARK: Seeing everyone else

    private func startRefreshing() {
        refreshTask?.cancel()
        let interval = refreshInterval
        refreshTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: interval)
                guard let self, !Task.isCancelled else { return }
                await self.refresh()
            }
        }
    }

    public func refresh() async {
        guard let code = trip?.code, let pass else { return }
        do {
            trip = try await api.trip(code: code, pass: pass)
            // A refresh that works clears the complaint of a background send that did not, and
            // only that one: a message about something the person did (no position found,
            // location refused, a failed share) stays until they act or dismiss it, not five
            // seconds.
            clearBackgroundError()
        } catch let api as APIError {
            if case .tripEnded = api {
                noteEnded(code)
                return
            }

            // Only a trip that is genuinely gone closes the view. A blip, a cold start, a 503 is
            // transient, and the next tick five seconds from now sorts it out — closing on any
            // failure threw someone out of a live trip and deleted the pass that would have let
            // them back in without rejoining. The web client learned this first.
            guard Self.isGone(api) else { return }

            passes.setPass(nil, for: code)
            close()
            // Last: closing takes down what was said about the route, which can be the same words.
            error = api.userMessage
        } catch {
            // Not an API answer at all — no signal about the trip, so nothing is closed.
        }
    }

    /// Whether an error means this trip no longer exists for us, as opposed to a bad moment.
    private static func isGone(_ error: APIError) -> Bool {
        switch error {
        case .notFound(let code, _):
            return code == "trip_not_found"
        case .unauthenticated:
            return true
        default:
            return false
        }
    }

    /// The trip was ended while we were in it. Named, because "this trip has ended" on its own is
    /// thin when someone is holding a phone that was showing a map a second ago.
    private func noteEnded(_ code: String) {
        if let name = trip?.name {
            notice = "“\(name)” has ended. The host closed it, and everyone’s pins are gone."
        } else {
            notice = "That trip has ended. The host closed it, and everyone’s pins are gone."
        }
        error = nil
        passes.setPass(nil, for: code)
        close()
        Task { await loadMyTrips() }
    }

    public func dismissNotice() {
        notice = nil
    }

    // MARK: Helpers

    private func guarded(_ run: @escaping () async throws -> Void) async {
        busy = true
        error = nil
        do {
            try await run()
        } catch let api as APIError where Self.hasEnded(api) {
            // Wherever it surfaces, an ended trip is news rather than a failed request.
            if let code = trip?.code { noteEnded(code) }
        } catch {
            self.error = Self.describe(error)
        }
        busy = false
    }

    private static func describe(_ error: Error) -> String {
        if let api = error as? APIError { return api.userMessage }
        return "Something went wrong. Try again."
    }
}
