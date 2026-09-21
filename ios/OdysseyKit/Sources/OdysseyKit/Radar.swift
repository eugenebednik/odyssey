import CoreGraphics
import Foundation

/// The radar IS the search area: centred on the user, its edge is the search radius. Both maps
/// report how many points the radius currently spans, so the sweep, rings and edge label scale
/// with zoom and animate live while the radius slider moves.
public struct RadarGeometry: Equatable, Sendable {
    /// Beyond this the sweep / rings are skipped: zoomed that far in, the edge is off-screen and
    /// the layers would only cost fill-rate.
    public static let maxDrawnRadiusPoints = 1_400.0
    /// Below this the radar is a speck; the edge label is hidden rather than overlapping the pin.
    public static let minLabelledRadiusPoints = 28.0

    public var metersPerPoint: Double

    public init(metersPerPoint: Double) {
        self.metersPerPoint = metersPerPoint.isFinite && metersPerPoint > 0 ? metersPerPoint : 1
    }

    /// From what the map reports: the radius in metres and its on-screen length.
    public init(radiusMeters: Double, radiusPoints: Double) {
        self.init(metersPerPoint: radiusPoints > 0 ? radiusMeters / radiusPoints : 1)
    }

    public func points(forMeters meters: Double) -> Double { meters / metersPerPoint }
    public func meters(forPoints points: Double) -> Double { points * metersPerPoint }

    /// On-screen diameter of the radar for a search radius.
    public func diameter(forRadiusMeters meters: Double) -> Double { points(forMeters: meters) * 2 }

    /// The mono radius label sits on the ring's east edge.
    public func edgeAnchor(center: CGPoint, radiusMeters: Double) -> CGPoint {
        CGPoint(x: center.x + points(forMeters: radiusMeters), y: center.y)
    }

    public func drawsSweep(radiusMeters: Double) -> Bool {
        let points = points(forMeters: radiusMeters)
        return points >= 8 && points <= Self.maxDrawnRadiusPoints
    }

    public func showsLabel(radiusMeters: Double) -> Bool {
        points(forMeters: radiusMeters) >= Self.minLabelledRadiusPoints
    }
}
