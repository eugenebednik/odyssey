import CoreLocation
import OdysseyKit

/// One-shot, when-in-use device fix. Nothing is stored; the coordinate goes straight to the model.
@MainActor
final class CoreLocationProvider: NSObject, LocationProviding, CLLocationManagerDelegate {
    private let manager = CLLocationManager()
    private var continuation: CheckedContinuation<Coordinate, Error>?
    private var timeout: Task<Void, Never>?
    private let timeoutSeconds: Double

    init(timeoutSeconds: Double = 12) {
        self.timeoutSeconds = timeoutSeconds
        super.init()
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyHundredMeters
    }

    func currentLocation() async throws -> Coordinate {
        // A second request supersedes the first.
        finish(.failure(LocationError.unavailable))

        return try await withCheckedThrowingContinuation { continuation in
            self.continuation = continuation
            timeout = Task { [weak self, timeoutSeconds] in
                try? await Task.sleep(for: .seconds(timeoutSeconds))
                guard !Task.isCancelled else { return }
                self?.finish(.failure(LocationError.timedOut))
            }

            switch manager.authorizationStatus {
            case .notDetermined:
                manager.requestWhenInUseAuthorization() // continues in didChangeAuthorization
            case .restricted, .denied:
                finish(.failure(LocationError.denied))
            default:
                manager.requestLocation()
            }
        }
    }

    private func finish(_ result: Result<Coordinate, Error>) {
        timeout?.cancel()
        timeout = nil
        continuation?.resume(with: result)
        continuation = nil
    }

    // MARK: CLLocationManagerDelegate

    nonisolated func locationManagerDidChangeAuthorization(_ manager: CLLocationManager) {
        let status = manager.authorizationStatus
        Task { @MainActor in
            guard self.continuation != nil else { return }
            switch status {
            case .notDetermined: break
            case .restricted, .denied: self.finish(.failure(LocationError.denied))
            default: self.manager.requestLocation()
            }
        }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didUpdateLocations locations: [CLLocation]) {
        guard let fix = locations.last?.coordinate else { return }
        let coordinate = Coordinate(lat: fix.latitude, lng: fix.longitude)
        Task { @MainActor in self.finish(.success(coordinate)) }
    }

    nonisolated func locationManager(_ manager: CLLocationManager, didFailWithError error: Error) {
        let denied = (error as? CLError)?.code == .denied
        Task { @MainActor in self.finish(.failure(denied ? LocationError.denied : LocationError.unavailable)) }
    }
}
