import Foundation

// "How far can it be?": eight answers in minutes, because people know how long they want to walk
// and not how many metres that is. One answer sets the distance and the way of getting there.

public struct Reach: Codable, Hashable, Sendable {
    public let mode: TravelMode
    public let minutes: Int

    public init(mode: TravelMode, minutes: Int) {
        self.mode = mode
        self.minutes = minutes
    }

    public static let all: [Reach] = [
        Reach(mode: .walk, minutes: 15), Reach(mode: .walk, minutes: 30), Reach(mode: .walk, minutes: 45), Reach(mode: .walk, minutes: 60),
        Reach(mode: .drive, minutes: 10), Reach(mode: .drive, minutes: 20), Reach(mode: .drive, minutes: 40), Reach(mode: .drive, minutes: 60),
    ]

    public static let `default` = Reach(mode: .walk, minutes: 30)

    /// A day can only be in one area: further than this from the nearest picked place is another one.
    public static let farMeters = 100_000.0

    /// Straight-line radius: minutes × 80 m on foot or 833 m by car, divided by the detour of 1.3, rounded.
    private static let metersByMinutes: [TravelMode: [Int: Double]] = [
        .walk: [15: 900, 30: 1_850, 45: 2_800, 60: 3_700],
        .drive: [10: 6_400, 20: 12_800, 40: 25_600, 60: 38_500],
    ]
    private static let detour = 1.3

    /// One of the eight. What comes out of storage need not be.
    public var isKnown: Bool { Self.all.contains(self) }

    public var meters: Double { Self.metersByMinutes[mode]?[minutes] ?? 1_850 }

    /// As the API wants it: always in km, whatever unit is shown.
    public var radius: Radius { Radius(value: meters / 1_000, unit: .km) }

    /// The next one further out, for "Look within a … instead". After an hour on foot comes 20
    /// minutes by car: 10 would hardly reach further. After an hour by car there is none.
    public var next: Reach? {
        if mode == .walk, minutes == 60 { return Reach(mode: .drive, minutes: 20) }
        guard let index = Self.all.firstIndex(of: self), index + 1 < Self.all.count else { return nil }
        let next = Self.all[index + 1]
        return next.mode == mode ? next : nil
    }

    /// The radius somebody had before there were eight choices, as the nearest of them. Somebody
    /// who went by car keeps the car; a wide circle on foot becomes a drive.
    public static func nearest(toMeters meters: Double, mode: TravelMode = .walk) -> Reach {
        let choices = mode == .drive ? all.filter { $0.mode == .drive } : all
        return choices.dropFirst().reduce(choices[0]) { best, reach in
            abs(reach.meters - meters) < abs(best.meters - meters) ? reach : best
        }
    }

    /// How long the way takes, from the straight line, until the routed time is known. Reckoned
    /// with the same detour as the circle itself, so nothing inside "30 min walk" says 31.
    public func estimatedMinutes(forMeters distance: Double) -> Int {
        let perMinute = mode == .walk ? 80.0 : 833.0
        let estimate = max(1, Int((distance * Self.detour / perMinute).rounded(.up)))
        return distance <= meters ? min(estimate, minutes) : estimate
    }
}
