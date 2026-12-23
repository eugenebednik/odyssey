import CoreGraphics
import Foundation

/// The radar is drawn over the area a search is looking in. Both maps report how many points the
/// radius currently spans, so that the sweep and the rings scale with the zoom.
public struct RadarGeometry: Equatable, Sendable {
    /// Beyond this the sweep / rings are skipped: zoomed that far in, the edge is off-screen and
    /// the layers would only cost fill-rate.
    public static let maxDrawnRadiusPoints = 1_400.0

    public var metersPerPoint: Double

    public init(metersPerPoint: Double) {
        self.metersPerPoint = metersPerPoint.isFinite && metersPerPoint > 0 ? metersPerPoint : 1
    }

    /// From what the map reports: the radius in metres and its on-screen length.
    public init(radiusMeters: Double, radiusPoints: Double) {
        self.init(metersPerPoint: radiusPoints > 0 ? radiusMeters / radiusPoints : 1)
    }

    /// Whether the radar turns. Only while something is being looked for and somebody can see it:
    /// otherwise no frame may be asked for at all.
    public static func turns(searching: Bool, onScreen: Bool, reducedMotion: Bool) -> Bool {
        searching && onScreen && !reducedMotion
    }

    public func points(forMeters meters: Double) -> Double { meters / metersPerPoint }
    public func meters(forPoints points: Double) -> Double { points * metersPerPoint }

    /// On-screen diameter of the radar for a search radius.
    public func diameter(forRadiusMeters meters: Double) -> Double { points(forMeters: meters) * 2 }

    public func drawsSweep(radiusMeters: Double) -> Bool {
        let points = points(forMeters: radiusMeters)
        return points >= 8 && points <= Self.maxDrawnRadiusPoints
    }
}

extension Coordinate {
    private static let earthRadius = 6_371_008.8

    /// Along the ground, as the crow flies.
    public func distance(to other: Coordinate) -> Double {
        func rad(_ degrees: Double) -> Double { degrees * .pi / 180 }
        let dLat = rad(other.lat - lat), dLng = rad(other.lng - lng)
        let h = pow(sin(dLat / 2), 2) + cos(rad(lat)) * cos(rad(other.lat)) * pow(sin(dLng / 2), 2)
        return 2 * Self.earthRadius * asin(min(1, h.squareRoot()))
    }
}
