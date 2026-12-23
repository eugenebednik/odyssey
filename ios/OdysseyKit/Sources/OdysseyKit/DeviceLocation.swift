import CoreLocation
import Foundation

public enum LocationPermission: Sendable, Equatable {
    case granted, prompt, denied
}

public enum LocationError: Error, Sendable, Equatable {
    /// Refused, or switched off for the whole phone.
    case denied
    /// It cannot tell right now: a tunnel, a lift. A watch goes on all the same.
    case unavailable
}

public struct DeviceFix: Sendable, Equatable {
    public var coordinate: Coordinate
    /// Metres. Nil when the phone could not say.
    public var accuracy: Int?

    public init(_ coordinate: Coordinate, accuracy: Int? = nil) {
        self.coordinate = coordinate
        self.accuracy = accuracy
    }
}

/// A running watch. Stopping twice is fine.
@MainActor
public final class LocationWatch {
    private var onStop: (@MainActor () -> Void)?

    public init(_ onStop: @escaping @MainActor () -> Void) {
        self.onStop = onStop
    }

    public func stop() {
        onStop?()
        onStop = nil
    }
}

/// Where the phone is. One for the whole app, whoever listens: the planner moving the person's own
/// pin, a group trip sharing a position, or both. CoreLocation in the app, a fake in tests.
@MainActor
public protocol DeviceLocation: AnyObject {
    var permission: LocationPermission { get }
    /// Told at once and on every change, also when somebody comes back from Settings.
    func watchPermission(_ onState: @escaping @MainActor (LocationPermission) -> Void)
    /// One fix, asking for permission first when that has not been given. It may take for ever
    /// while the question is on screen: that has no deadline, and any other is the caller's.
    func currentPosition() async throws -> Coordinate
    /// Continuous fixes until the watch is stopped. After `.denied` nothing more comes.
    func watch(onFix: @escaping @MainActor (DeviceFix) -> Void, onError: @escaping @MainActor (LocationError) -> Void) -> LocationWatch
}

/// When-in-use and foreground only, deliberately. `allowsBackgroundLocationUpdates` is never set and
/// the background mode is not in the Info.plist, so iOS stops the updates the moment Odyssey leaves
/// the screen, which is what lets the privacy policy say "only while the app is open" and mean it.
@MainActor
public final class CoreLocationProvider: NSObject, DeviceLocation, CLLocationManagerDelegate {
    private struct Listener {
        let onFix: @MainActor (DeviceFix) -> Void
        let onError: @MainActor (LocationError) -> Void
    }

    /// A position from longer ago than this is where somebody was, not where they are. iOS hands
    /// out its last one first.
    private nonisolated static let maxAge: TimeInterval = 60

    private let manager: CLLocationManager
    private var waiting: [CheckedContinuation<Coordinate, Error>] = []
    private var listeners: [Int: Listener] = [:]
    private var lastListener = 0
    /// What the running watch last reported.
    private var latest: DeviceFix?
    private var permissionListeners: [@MainActor (LocationPermission) -> Void] = []

    public init(manager: CLLocationManager = CLLocationManager()) {
        self.manager = manager
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        // Only after a real move: a phone on a table has nothing new to say.
        manager.distanceFilter = 10
    }

    public var permission: LocationPermission { Self.permission(from: manager.authorizationStatus) }

    public func watchPermission(_ onState: @escaping @MainActor (LocationPermission) -> Void) {
        permissionListeners.append(onState)
        onState(permission)
    }

    public func currentPosition() async throws -> Coordinate {
        // A watch that is running already knows.
        if let latest { return latest.coordinate }
        return try await withCheckedThrowingContinuation { continuation in
            waiting.append(continuation)
            act(on: permission)
        }
    }

    public func watch(onFix: @escaping @MainActor (DeviceFix) -> Void, onError: @escaping @MainActor (LocationError) -> Void) -> LocationWatch {
        lastListener += 1
        let id = lastListener
        listeners[id] = Listener(onFix: onFix, onError: onError)
        // On the next turn: the caller does not hold its watch yet.
        Task {
            guard self.listeners[id] != nil else { return }
            // One that joins a watch already running is told at once what it last reported. That is
            // not an old position: it would have said if the phone had moved.
            if let latest = self.latest { onFix(latest) } else { self.act(on: self.permission) }
        }
        return LocationWatch { [weak self] in
            guard let self, self.listeners.removeValue(forKey: id) != nil, self.listeners.isEmpty else { return }
            self.endWatch()
        }
    }

    private func act(on permission: LocationPermission) {
        switch permission {
        case .prompt:
            manager.requestWhenInUseAuthorization() // continues in didChangeAuthorization
        case .denied:
            refuse()
        case .granted:
            if !listeners.isEmpty {
                // Which end of the street someone is on is what a group wants to know.
                manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
                manager.startUpdatingLocation()
            } else if !waiting.isEmpty {
                manager.requestLocation()
            }
        }
    }

    private func refuse() {
        let refused = listeners.values
        listeners = [:]
        endWatch()
        answer(.failure(LocationError.denied))
        for listener in refused { listener.onError(.denied) }
    }

    private func endWatch() {
        latest = nil
        manager.stopUpdatingLocation()
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
        // Stopping takes a request for a single fix down with it.
        if !waiting.isEmpty, permission == .granted { manager.requestLocation() }
    }

    private func answer(_ result: Result<Coordinate, Error>) {
        let all = waiting
        waiting = []
        for continuation in all { continuation.resume(with: result) }
    }

    private func arrived(_ fix: DeviceFix) {
        if !listeners.isEmpty { latest = fix }
        answer(.success(fix.coordinate))
        for listener in listeners.values { listener.onFix(fix) }
    }

    private func failed(_ error: LocationError) {
        if error == .denied { return refuse() }
        // It no longer knows where it is, so its last answer is not one to hand on.
        latest = nil
        // A watch keeps trying, and whoever waits for one fix has a deadline of their own.
        if listeners.isEmpty { answer(.failure(error)) }
        for listener in listeners.values { listener.onError(error) }
    }

    private nonisolated static func permission(from status: CLAuthorizationStatus) -> LocationPermission {
        switch status {
        case .notDetermined: return .prompt
        case .restricted, .denied: return .denied
        default: return .granted
        }
    }

    // MARK: CLLocationManagerDelegate

    // Read on the delegate's own thread, and only the values are sent on: a CLLocationManager is
    // not Sendable.

    nonisolated public func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let permission = Self.permission(from: manager.authorizationStatus)
        Task { @MainActor in
            for listener in self.permissionListeners { listener(permission) }
            // Still undecided is not an answer, and the question is already up.
            if permission != .prompt, !self.waiting.isEmpty || !self.listeners.isEmpty { self.act(on: permission) }
        }
    }

    nonisolated public func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let last = locations.last, -last.timestamp.timeIntervalSinceNow < Self.maxAge else { return }
        let fix = DeviceFix(
            Coordinate(lat: last.coordinate.latitude, lng: last.coordinate.longitude),
            // A negative accuracy means it could not be worked out: better to say nothing.
            accuracy: last.horizontalAccuracy >= 0 ? Int(last.horizontalAccuracy.rounded()) : nil
        )
        Task { @MainActor in self.arrived(fix) }
    }

    nonisolated public func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        let denied = (error as? CLError)?.code == .denied
        Task { @MainActor in self.failed(denied ? .denied : .unavailable) }
    }
}
