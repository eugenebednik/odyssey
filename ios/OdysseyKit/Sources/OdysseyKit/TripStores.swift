import Foundation

// What a phone remembers about group trips: which ones it may open, the ones it is in, and the last
// one it left.

/// A trip by the code of its link and its name: nothing that grants access.
public struct KnownTrip: Codable, Sendable, Equatable {
    public let code: String
    public let name: String
    /// When it is over, so that it is no longer called a trip they are in, or one to join again, after
    /// that, also without a signal.
    public let until: Date?

    public init(code: String, name: String, until: Date? = nil) {
        self.code = code
        self.name = name
        self.until = until
    }
}

/// One trip pass per trip, so that opening Odyssey again does not make you a second pin on the map.
/// It grants nothing beyond that one trip and holds no position.
public protocol TripPassStoring: Sendable {
    func pass(for code: String) -> String?
    func setPass(_ pass: String?, for code: String)
    /// Every pass on this phone, by the code of its trip.
    func all() -> [String: String]
    /// The trips this phone is in, the one opened last first, so that neither closing Odyssey nor going
    /// on to another one loses the way back to them.
    func opened() -> [KnownTrip]
    func rememberOpened(_ trips: [KnownTrip])
    /// All of it: whoever signs in next is not in any of these trips.
    func clear()
}

public enum TripPass {
    /// When a pass stops working, which is when its trip is deleted. The app does not check a pass, it
    /// only reads this from it; nil when it says nothing.
    static func expiry(of pass: String) -> Date? {
        struct Claims: Decodable { var exp: Double? }
        let parts = pass.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count == 3 else { return nil }
        var text = parts[1].replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        text += String(repeating: "=", count: (4 - text.count % 4) % 4)
        guard let data = Data(base64Encoded: text) else { return nil }
        return (try? JSONDecoder().decode(Claims.self, from: data))?.exp.map(Date.init(timeIntervalSince1970:))
    }
}

/// The last trip somebody left, so that "Join again" is a button rather than a hope that somebody
/// still has the link.
public protocol LeftTripStoring: Sendable {
    func left() -> KnownTrip?
    func remember(_ trip: KnownTrip?)
}

extension UserDefaults {
    fileprivate func knownTrip(_ key: String) -> KnownTrip? {
        data(forKey: key).flatMap { try? JSONDecoder().decode(KnownTrip.self, from: $0) }
    }

    fileprivate func set(_ trip: KnownTrip?, for key: String) {
        set(trip.flatMap { try? JSONEncoder().encode($0) }, forKey: key)
    }
}

public final class UserDefaultsLeftTrip: LeftTripStoring, @unchecked Sendable {
    private let defaults: UserDefaults
    private let key = "odyssey.left-trip"

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    public func left() -> KnownTrip? { defaults.knownTrip(key) }
    public func remember(_ trip: KnownTrip?) { defaults.set(trip, for: key) }
}

public final class UserDefaultsTripPasses: TripPassStoring, @unchecked Sendable {
    private let defaults: UserDefaults
    private let prefix = "odyssey.trip."
    private let openedKey = "odyssey.opened-trip"

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    public func pass(for code: String) -> String? {
        defaults.string(forKey: prefix + code)
    }

    public func setPass(_ pass: String?, for code: String) {
        defaults.set(pass, forKey: prefix + code)
    }

    public func all() -> [String: String] {
        var passes: [String: String] = [:]
        for (key, value) in defaults.dictionaryRepresentation() where key.hasPrefix(prefix) {
            passes[String(key.dropFirst(prefix.count))] = value as? String
        }
        return passes
    }

    /// An earlier version kept a single one.
    public func opened() -> [KnownTrip] {
        defaults.data(forKey: openedKey).flatMap { try? JSONDecoder().decode([KnownTrip].self, from: $0) } ?? defaults.knownTrip(openedKey).map { [$0] } ?? []
    }
    public func rememberOpened(_ trips: [KnownTrip]) {
        defaults.set(trips.isEmpty ? nil : try? JSONEncoder().encode(trips), forKey: openedKey)
    }

    public func clear() {
        for code in all().keys { setPass(nil, for: code) }
        rememberOpened([])
    }
}
