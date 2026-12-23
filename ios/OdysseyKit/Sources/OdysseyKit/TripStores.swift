import Foundation

// What a phone remembers about group trips: which ones it may open, and the last one it left.

/// One trip pass per trip, so that opening Odyssey again does not make you a second pin on the map.
/// It grants nothing beyond that one trip and holds no position.
public protocol TripPassStoring: Sendable {
    func pass(for code: String) -> String?
    func setPass(_ pass: String?, for code: String)
    /// Every pass on this phone: whoever signs in next is not in any of these trips.
    func clear()
}

/// The last trip somebody left, so that "Join again" is a button rather than a hope that somebody
/// still has the link. Only a code and a name: nothing that grants access.
public struct LeftTrip: Codable, Sendable, Equatable {
    public let code: String
    public let name: String

    public init(code: String, name: String) {
        self.code = code
        self.name = name
    }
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
        defaults.data(forKey: key).flatMap { try? JSONDecoder().decode(LeftTrip.self, from: $0) }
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

    public func clear() {
        for key in defaults.dictionaryRepresentation().keys where key.hasPrefix(prefix) { defaults.removeObject(forKey: key) }
    }
}
