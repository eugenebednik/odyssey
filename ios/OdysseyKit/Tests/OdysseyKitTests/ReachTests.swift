import Foundation
import Testing
@testable import OdysseyKit

private func walk(_ minutes: Int) -> Reach { Reach(mode: .walk, minutes: minutes) }
private func drive(_ minutes: Int) -> Reach { Reach(mode: .drive, minutes: minutes) }

@Suite("How far")
struct ReachTests {
    @Test func eightAnswersEachWithItsStraightLineRadius() {
        #expect(Reach.all == [walk(15), walk(30), walk(45), walk(60), drive(10), drive(20), drive(40), drive(60)])
        #expect(Reach.all.map(\.meters) == [900, 1_850, 2_800, 3_700, 6_400, 12_800, 25_600, 38_500])
        #expect(Reach.default == walk(30))
        #expect(Reach.default.radius == Radius(value: 1.85, unit: .km))
    }

    @Test func theNextOneOutChangesToTheCarAfterAnHourOnFootAndEndsAfterAnHourByCar() {
        #expect([walk(15), walk(30), walk(45), walk(60)].map(\.next) == [walk(30), walk(45), walk(60), drive(20)])
        #expect([drive(10), drive(20), drive(40), drive(60)].map(\.next) == [drive(20), drive(40), drive(60), nil])
    }

    @Test func takesOnlyTheEightOutOfStorage() {
        #expect(drive(20).isKnown)
        #expect(!walk(20).isKnown)
        #expect(!drive(0).isKnown)
    }

    @Test func anOldRadiusBecomesTheNearestAnswerAndADriverStaysADriver() {
        #expect(Reach.nearest(toMeters: 2000) == walk(30))
        #expect(Reach.nearest(toMeters: 500) == walk(15))
        #expect(Reach.nearest(toMeters: 10_000) == drive(20))
        #expect(Reach.nearest(toMeters: 160_000) == drive(60))
        #expect(Reach.nearest(toMeters: 2000, mode: .drive) == drive(10))
    }

    @Test func minutesToAPlaceUntilTheRoutedOnesAreKnown() {
        #expect(walk(30).estimatedMinutes(forMeters: 616) == 11)
        #expect(walk(30).estimatedMinutes(forMeters: 10) == 1)
        #expect(drive(20).estimatedMinutes(forMeters: 5000) == 8)
    }

    @Test func nothingInsideThirtyMinutesSaysThirtyOne() {
        for reach in Reach.all {
            #expect(reach.estimatedMinutes(forMeters: reach.meters) <= reach.minutes)
            #expect(reach.estimatedMinutes(forMeters: reach.meters * 1.2) > reach.minutes)
        }
    }
}

@Suite("Choices kept on the phone")
@MainActor
struct PreferencesTests {
    private func withDefaults(_ body: (UserDefaults) throws -> Void) throws {
        let suite = "odyssey.tests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        try body(defaults)
    }

    @Test func comeBackAsTheyWereSaved() throws {
        try withDefaults { defaults in
            #expect(UserDefaultsPreferences(defaults: defaults).load() == Preferences())
            let chosen = Preferences(units: .imperial, timeFormat: .h12, temperatureUnit: .fahrenheit, reach: drive(40))
            UserDefaultsPreferences(defaults: defaults).save(chosen)
            #expect(UserDefaultsPreferences(defaults: defaults).load() == chosen)
            // What was never chosen goes on following the phone.
            UserDefaultsPreferences(defaults: defaults).save(Preferences(reach: walk(15)))
            #expect(UserDefaultsPreferences(defaults: defaults).load() == Preferences(reach: walk(15)))
        }
    }

    // Before December 2026 there was one radius, in the unit distances were shown in.
    @Test func anOlderAppsRadiusIsTakenOver() throws {
        try withDefaults { defaults in
            defaults.set(3.0, forKey: "odyssey.radius.value")
            defaults.set("mi", forKey: "odyssey.radius.unit")
            defaults.set("drive", forKey: "odyssey.travel.mode")
            defaults.set("12h", forKey: "odyssey.time.format")
            let preferences = UserDefaultsPreferences(defaults: defaults)
            let taken = preferences.load()
            #expect(taken == Preferences(units: .imperial, timeFormat: .h12, reach: drive(10)))
            preferences.save(taken)
            #expect(defaults.object(forKey: "odyssey.radius.value") == nil)
            #expect(defaults.object(forKey: "odyssey.travel.mode") == nil)
            #expect(preferences.load() == taken)
        }
    }

    @Test func whatNobodyCanHaveChosenIsNoChoice() throws {
        try withDefaults { defaults in
            defaults.set("13h", forKey: "odyssey.time.format")
            defaults.set("kelvin", forKey: "odyssey.temperature.unit")
            defaults.set("walk", forKey: "odyssey.reach.mode")
            defaults.set(31, forKey: "odyssey.reach.minutes")
            #expect(UserDefaultsPreferences(defaults: defaults).load() == Preferences())
        }
    }
}
