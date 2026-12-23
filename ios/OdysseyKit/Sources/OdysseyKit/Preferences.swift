import Foundation

/// How things are shown and how far to look: nothing about the person. Nil = never chosen.
public struct Preferences: Sendable, Equatable {
    public var units: UnitSystem?
    public var timeFormat: TimeFormat?
    public var temperatureUnit: TemperatureUnit?
    public var reach: Reach?

    public init(units: UnitSystem? = nil, timeFormat: TimeFormat? = nil, temperatureUnit: TemperatureUnit? = nil, reach: Reach? = nil) {
        self.units = units
        self.timeFormat = timeFormat
        self.temperatureUnit = temperatureUnit
        self.reach = reach
    }
}

@MainActor
public protocol PreferencesStoring: AnyObject {
    func load() -> Preferences
    func save(_ preferences: Preferences)
}

@MainActor
public final class UserDefaultsPreferences: PreferencesStoring {
    private enum Key {
        static let units = "odyssey.units"
        static let timeFormat = "odyssey.time.format"
        static let temperature = "odyssey.temperature.unit"
        static let reachMode = "odyssey.reach.mode"
        static let reachMinutes = "odyssey.reach.minutes"
        // Up to December 2026: any radius, in the unit distances were shown in.
        static let oldValue = "odyssey.radius.value"
        static let oldUnit = "odyssey.radius.unit"
        static let oldMode = "odyssey.travel.mode"
    }

    private let defaults: UserDefaults

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    public func load() -> Preferences {
        func choice<Value: RawRepresentable & Sendable>(_ key: String) -> Value? where Value.RawValue == String {
            defaults.string(forKey: key).flatMap(Value.init(rawValue:))
        }
        let oldUnit: DistanceUnit? = choice(Key.oldUnit)
        var reach: Reach?
        if let mode: TravelMode = choice(Key.reachMode) {
            let stored = Reach(mode: mode, minutes: defaults.integer(forKey: Key.reachMinutes))
            reach = stored.isKnown ? stored : nil
        } else if let oldUnit, case let value = defaults.double(forKey: Key.oldValue), value.isFinite, value > 0 {
            reach = .nearest(toMeters: value * oldUnit.metersPerUnit, mode: choice(Key.oldMode) ?? .walk)
        }
        return Preferences(
            units: choice(Key.units) ?? oldUnit.map(UnitSystem.init), timeFormat: choice(Key.timeFormat),
            temperatureUnit: choice(Key.temperature), reach: reach
        )
    }

    public func save(_ preferences: Preferences) {
        defaults.set(preferences.units?.rawValue, forKey: Key.units)
        defaults.set(preferences.timeFormat?.rawValue, forKey: Key.timeFormat)
        defaults.set(preferences.temperatureUnit?.rawValue, forKey: Key.temperature)
        defaults.set(preferences.reach?.mode.rawValue, forKey: Key.reachMode)
        defaults.set(preferences.reach?.minutes, forKey: Key.reachMinutes)
        for old in [Key.oldValue, Key.oldUnit, Key.oldMode] { defaults.removeObject(forKey: old) }
    }
}
