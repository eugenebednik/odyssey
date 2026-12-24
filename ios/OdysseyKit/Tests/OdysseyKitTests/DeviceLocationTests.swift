import CoreLocation
import Foundation
import Testing
@testable import OdysseyKit

/// The system's location manager with the permission question left open until the test answers it,
/// and a position only when the test sends one.
private final class StandInManager: CLLocationManager {
    nonisolated(unsafe) var status = CLAuthorizationStatus.notDetermined
    nonisolated(unsafe) var questions = 0
    nonisolated(unsafe) var fixRequests = 0
    nonisolated(unsafe) var updating = false

    override var authorizationStatus: CLAuthorizationStatus { status }
    override func requestWhenInUseAuthorization() { questions += 1 }
    override func requestLocation() { fixRequests += 1 }
    override func startUpdatingLocation() { updating = true }
    override func stopUpdatingLocation() { updating = false }

    func answer(_ answer: CLAuthorizationStatus) {
        status = answer
        delegate?.locationManagerDidChangeAuthorization?(self)
    }

    func send(_ coordinate: Coordinate, accuracy: Double = 12, age: TimeInterval = 0) {
        delegate?.locationManager?(self, didUpdateLocations: [CLLocation(
            coordinate: CLLocationCoordinate2D(latitude: coordinate.lat, longitude: coordinate.lng),
            altitude: 0, horizontalAccuracy: accuracy, verticalAccuracy: 0, timestamp: Date(timeIntervalSinceNow: -age)
        )])
    }

    func fail(_ code: CLError.Code) {
        delegate?.locationManager?(self, didFailWithError: CLError(code))
    }
}

@Suite("Where the phone is: one location manager for whoever asks")
@MainActor
struct DeviceLocationTests {
    private let here = Coordinate(lat: 40.75, lng: -73.98)

    private func provider(_ status: CLAuthorizationStatus) -> (StandInManager, CoreLocationProvider) {
        let manager = StandInManager()
        manager.status = status
        return (manager, CoreLocationProvider(manager: manager))
    }

    // Reading the question is not the phone being slow: nothing is asked for until it is answered,
    // and every deadline is the caller's and starts then.
    @Test func oneFixAsksForPermissionFirstAndGoesOnWhenItIsGiven() async throws {
        let (manager, provider) = provider(.notDetermined)
        let fix = Task { try await provider.currentPosition() }
        await settle()
        #expect(manager.questions == 1)
        #expect(manager.fixRequests == 0)
        manager.answer(.notDetermined) // iOS says so once by itself: no answer, and no second question
        await settle()
        #expect(manager.questions == 1)
        manager.answer(.authorizedAlways)
        await settle()
        #expect(manager.fixRequests == 1)
        manager.send(here)
        #expect(try await fix.value == here)
    }

    @Test func aRefusalIsARefusal() async {
        let (manager, provider) = provider(.notDetermined)
        let fix = Task { try await provider.currentPosition() }
        await settle()
        manager.answer(.denied)
        await #expect(throws: LocationError.denied) { try await fix.value }
        await #expect(throws: LocationError.denied) { try await provider.currentPosition() }
        #expect(manager.fixRequests == 0)
    }

    @Test func anOldPositionIsWhereSomebodyWas() async throws {
        let (manager, provider) = provider(.authorizedAlways)
        let fix = Task { try await provider.currentPosition() }
        await settle()
        manager.send(Coordinate(lat: 1, lng: 1), age: 600)
        await settle()
        manager.send(here)
        #expect(try await fix.value == here)
    }

    @Test func noSignalFailsTheOneFixButNotAWatch() async {
        let (manager, provider) = provider(.authorizedAlways)
        let fix = Task { try await provider.currentPosition() }
        await settle()
        manager.fail(.locationUnknown)
        await #expect(throws: LocationError.unavailable) { try await fix.value }

        var fixes: [DeviceFix] = [], errors: [LocationError] = []
        let watch = provider.watch(onFix: { fixes.append($0) }, onError: { errors.append($0) })
        await settle()
        manager.fail(.locationUnknown)
        await settle()
        manager.send(here, accuracy: 8.4)
        await settle()
        #expect(errors == [.unavailable])
        #expect(fixes == [DeviceFix(here, accuracy: 8)])
        watch.stop()
    }

    @Test func twoWatchesShareItAndItStopsWithTheLast() async {
        let (manager, provider) = provider(.authorizedAlways)
        var first: [DeviceFix] = [], second: [DeviceFix] = []
        let one = provider.watch(onFix: { first.append($0) }, onError: { _ in })
        #expect(first.isEmpty)
        await settle()
        #expect(manager.updating)
        manager.send(here, accuracy: -1)
        await settle()
        // Unknown accuracy is said to be unknown.
        #expect(first == [DeviceFix(here)])
        // One that joins later is told at once what the running one knows.
        let two = provider.watch(onFix: { second.append($0) }, onError: { _ in })
        await settle()
        #expect(second == first)
        one.stop()
        one.stop()
        #expect(manager.updating)
        two.stop()
        #expect(!manager.updating)
    }

    @Test func takenAwayInSettingsEveryoneIsToldAndNothingRunsOn() async {
        let (manager, provider) = provider(.authorizedAlways)
        var states: [LocationPermission] = [], errors: [LocationError] = []
        provider.watchPermission { states.append($0) }
        #expect(states == [.granted])
        _ = provider.watch(onFix: { _ in }, onError: { errors.append($0) })
        await settle()
        manager.answer(.denied)
        await settle()
        // iOS also reports by itself, once, what it was when the app started.
        #expect(states.filter { $0 != .granted } == [.denied])
        #expect(states.last == .denied)
        #expect(errors == [.denied])
        #expect(!manager.updating)
    }
}
