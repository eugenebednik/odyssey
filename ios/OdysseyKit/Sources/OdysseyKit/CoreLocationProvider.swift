import CoreLocation
import Foundation

/// One-shot, when-in-use device fix. Nothing is stored; the coordinate goes straight to the model.
@MainActor
public final class CoreLocationProvider: NSObject, LocationProviding, CLLocationManagerDelegate {
    private let manager: CLLocationManager
    private var continuation: CheckedContinuation<Coordinate, Error>?
    private var deadline: Task<Void, Never>?
    private let timeout: Duration

    public init(manager: CLLocationManager = CLLocationManager(), timeout: Duration = .seconds(12)) {
        self.manager = manager
        self.timeout = timeout
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
    }

    public func currentLocation() async throws -> Coordinate {
        // A second request supersedes the first.
        finish(.failure(LocationError.unavailable))

        return try await withCheckedThrowingContinuation { continuation in
            self.continuation = continuation
            act(on: manager.authorizationStatus)
        }
    }

    private func act(on status: CLAuthorizationStatus) {
        switch status {
        case .notDetermined:
            manager.requestWhenInUseAuthorization() // continues in didChangeAuthorization
        case .restricted, .denied:
            finish(.failure(LocationError.denied))
        default:
            requestFix()
        }
    }

    /// The time limit starts here and not with the question: reading it is not the phone being
    /// slow, and an "Allow" that took a while must still count.
    private func requestFix() {
        guard deadline == nil else { return } // Core Location reports its status more than once.
        deadline = Task { [weak self, timeout] in
            try? await Task.sleep(for: timeout)
            guard !Task.isCancelled else { return }
            self?.finish(.failure(LocationError.timedOut))
        }
        manager.requestLocation()
    }

    private func finish(_ result: Result<Coordinate, Error>) {
        deadline?.cancel()
        deadline = nil
        continuation?.resume(with: result)
        continuation = nil
    }

    // MARK: CLLocationManagerDelegate

    nonisolated public func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let status = manager.authorizationStatus
        Task { @MainActor in
            // Still undecided is not an answer, and the question is already up.
            guard self.continuation != nil, status != .notDetermined else { return }
            self.act(on: status)
        }
    }

    nonisolated public func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let fix = locations.last?.coordinate else { return }
        let coordinate = Coordinate(lat: fix.latitude, lng: fix.longitude)
        Task { @MainActor in self.finish(.success(coordinate)) }
    }

    nonisolated public func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        let denied = (error as? CLError)?.code == .denied
        Task { @MainActor in self.finish(.failure(denied ? LocationError.denied : LocationError.unavailable)) }
    }
}
