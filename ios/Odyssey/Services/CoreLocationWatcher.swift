import CoreLocation
import OdysseyKit

/// Continuous device position, for sharing where you are inside a group trip and for keeping
/// the "You" pin under your feet as you walk.
///
/// Foreground only, deliberately. `allowsBackgroundLocationUpdates` is never set and the
/// background location mode is not in the Info.plist, so iOS stops these updates the moment
/// Odyssey leaves the screen — which is what lets the privacy policy say "only while the app
/// is open" and mean it. Turning that into background tracking would take an entitlement, an
/// App Store justification, and a different promise to the people using it.
@MainActor
final class CoreLocationWatcher: NSObject, LocationWatching, CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private var onFix: (@Sendable (Coordinate, Int?) -> Void)?
    private var onError: (@Sendable (Error) -> Void)?

    override init() {
        super.init()
        manager.delegate = self
        // Which end of the street someone is on is the whole point, so this is the one place
        // Odyssey asks for the better fix rather than the cheaper one.
        manager.desiredAccuracy = kCLLocationAccuracyNearestTenMeters
        // Report only after a real move. A phone on a table should not be sending updates, and
        // the server would overwrite the same position with itself every few seconds.
        manager.distanceFilter = 10
    }

    nonisolated func watch(
        onFix: @escaping @Sendable (Coordinate, Int?) -> Void,
        onError: @escaping @Sendable (Error) -> Void
    ) -> LocationWatch {
        let handle = Watch { [weak self] in
            Task { @MainActor in self?.stop() }
        }

        Task { @MainActor in
            self.onFix = onFix
            self.onError = onError

            switch self.manager.authorizationStatus {
            case .notDetermined:
                self.manager.requestWhenInUseAuthorization() // continues in didChangeAuthorization
            case .restricted, .denied:
                onError(LocationError.denied)
            default:
                self.manager.startUpdatingLocation()
            }
        }

        return handle
    }

    private func stop() {
        manager.stopUpdatingLocation()
        onFix = nil
        onError = nil
    }

    // MARK: CLLocationManagerDelegate

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        // Read on the delegate's own thread and send only the value. A CLLocationManager is not
        // Sendable, so carrying the parameter into the actor is a data race Swift 6 rejects —
        // the status enum is, and it is all this needs.
        let status = manager.authorizationStatus

        Task { @MainActor in
            switch status {
            case .notDetermined:
                break
            case .restricted, .denied:
                self.onError?(LocationError.denied)
                self.stop()
            default:
                // Only if somebody is still listening: authorisation can land after a stop.
                // `self.manager` rather than the delegate's argument: the parameter is
                // nonisolated and sending it into this actor is a data race Swift 6 rejects.
                if self.onFix != nil { self.manager.startUpdatingLocation() }
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let last = locations.last else { return }
        let coordinate = Coordinate(lat: last.coordinate.latitude, lng: last.coordinate.longitude)
        // A negative accuracy means CoreLocation could not work one out; better to say nothing
        // than to report a number that is not a number.
        let accuracy = last.horizontalAccuracy >= 0 ? Int(last.horizontalAccuracy.rounded()) : nil

        Task { @MainActor in self.onFix?(coordinate, accuracy) }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        // `.locationUnknown` is CoreLocation saying "not yet", not "never" — it keeps trying,
        // so treating it as a failure would end a share that was about to start working.
        if let clError = error as? CLError, clError.code == .locationUnknown { return }

        Task { @MainActor in self.onError?(error) }
    }
}

/// Stopping is idempotent: the model calls it on withdrawal, on backgrounding and on teardown,
/// and any of those can happen twice.
private final class Watch: LocationWatch, @unchecked Sendable {
    private let onStop: @Sendable () -> Void
    private var stopped = false
    private let lock = NSLock()

    init(onStop: @escaping @Sendable () -> Void) {
        self.onStop = onStop
    }

    func stop() {
        let shouldStop = lock.withLock {
            defer { stopped = true }
            return !stopped
        }
        if shouldStop { onStop() }
    }
}
