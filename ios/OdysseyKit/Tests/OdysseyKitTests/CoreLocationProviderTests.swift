import CoreLocation
import Foundation
import Testing
@testable import OdysseyKit

/// The system's location manager with the permission question left open until the test answers
/// it, and a position only when the test sends one.
private final class StandInManager: CLLocationManager {
    nonisolated(unsafe) var status = CLAuthorizationStatus.notDetermined
    nonisolated(unsafe) var questions = 0
    nonisolated(unsafe) var fixRequests = 0

    override var authorizationStatus: CLAuthorizationStatus { status }
    override func requestWhenInUseAuthorization() { questions += 1 }
    override func requestLocation() { fixRequests += 1 }

    func answer(_ answer: CLAuthorizationStatus) {
        status = answer
        delegate?.locationManagerDidChangeAuthorization?(self)
    }

    func send(_ coordinate: Coordinate) {
        delegate?.locationManager?(self, didUpdateLocations: [CLLocation(latitude: coordinate.lat, longitude: coordinate.lng)])
    }
}

@MainActor
@Suite("One device fix: the question and the time limit")
struct CoreLocationProviderTests {
    private let limit = Duration.milliseconds(250)

    private func eventually(_ condition: () -> Bool) async {
        for _ in 0..<2000 {
            if condition() { return }
            await Task.yield()
        }
    }

    // The 12 seconds used to run while the person was still reading the question. A later "Allow"
    // was then ignored, and the screen asked them to allow what they had just allowed.
    @Test func readingTheQuestionIsNotTheDeviceBeingSlow() async throws {
        let manager = StandInManager()
        let provider = CoreLocationProvider(manager: manager, timeout: limit)

        let fix = Task { try await provider.currentLocation() }
        await eventually { manager.questions == 1 }
        #expect(manager.questions == 1)
        try await Task.sleep(for: limit * 2)

        manager.answer(.authorizedAlways)
        await eventually { manager.fixRequests == 1 }
        #expect(manager.fixRequests == 1)
        manager.send(Coordinate(lat: 40.75, lng: -73.98))

        #expect(try await fix.value == Coordinate(lat: 40.75, lng: -73.98))
    }

    @Test func theLimitStillHoldsOnceTheQuestionIsAnswered() async {
        let manager = StandInManager()
        let provider = CoreLocationProvider(manager: manager, timeout: limit)

        let fix = Task { try await provider.currentLocation() }
        await eventually { manager.questions == 1 }
        manager.answer(.authorizedAlways)

        await #expect(throws: LocationError.timedOut) { try await fix.value }
    }

    @Test func withPermissionTheLimitStartsAtOnce() async {
        let manager = StandInManager()
        manager.status = .authorizedAlways
        let provider = CoreLocationProvider(manager: manager, timeout: limit)

        await #expect(throws: LocationError.timedOut) { try await provider.currentLocation() }
        #expect(manager.questions == 0)
        #expect(manager.fixRequests == 1)
    }

    @Test func aRefusalIsARefusalHoweverLongItTook() async throws {
        let manager = StandInManager()
        let provider = CoreLocationProvider(manager: manager, timeout: limit)

        let fix = Task { try await provider.currentLocation() }
        await eventually { manager.questions == 1 }
        try await Task.sleep(for: limit * 2)
        manager.answer(.denied)

        await #expect(throws: LocationError.denied) { try await fix.value }
    }
}
