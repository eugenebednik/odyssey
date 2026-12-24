import CoreGraphics
import Foundation
import Observation

// Camera behaviour shared by both map implementations (Google Maps and the keyless placeholder).
// The map is always freely pannable / zoomable; the app only moves it at well-defined moments, and
// those rules are here so that they can be tested.

private let metersPerDegreeLatitude = 111_320.0

private func metersPerDegreeLongitude(at latitude: Double) -> Double {
    // Clamped so the projection stays finite near the poles.
    metersPerDegreeLatitude * max(0.01, cos(latitude * .pi / 180))
}

// MARK: - Geometry

/// A latitude / longitude box. Does not handle the antimeridian: a day is in one area.
public struct GeoBounds: Equatable, Sendable {
    public var south: Double
    public var west: Double
    public var north: Double
    public var east: Double

    public init(south: Double, west: Double, north: Double, east: Double) {
        self.south = min(south, north)
        self.north = max(south, north)
        self.west = min(west, east)
        self.east = max(west, east)
    }

    /// Smallest box containing every coordinate; `nil` when there are none.
    public init?(coordinates: [Coordinate]) {
        guard let first = coordinates.first else { return nil }
        self.init(south: first.lat, west: first.lng, north: first.lat, east: first.lng)
        for coordinate in coordinates.dropFirst() { self = including(coordinate) }
    }

    /// The box around a search circle.
    public init(center: Coordinate, radiusMeters: Double) {
        let dLat = radiusMeters / metersPerDegreeLatitude
        let dLng = radiusMeters / metersPerDegreeLongitude(at: center.lat)
        self.init(south: center.lat - dLat, west: center.lng - dLng, north: center.lat + dLat, east: center.lng + dLng)
    }

    public var center: Coordinate { Coordinate(lat: (south + north) / 2, lng: (west + east) / 2) }
    public var southWest: Coordinate { Coordinate(lat: south, lng: west) }
    public var northEast: Coordinate { Coordinate(lat: north, lng: east) }

    public var heightMeters: Double { (north - south) * metersPerDegreeLatitude }
    public var widthMeters: Double { (east - west) * metersPerDegreeLongitude(at: center.lat) }

    public func including(_ coordinate: Coordinate) -> GeoBounds {
        GeoBounds(
            south: min(south, coordinate.lat), west: min(west, coordinate.lng),
            north: max(north, coordinate.lat), east: max(east, coordinate.lng)
        )
    }

    public func contains(_ coordinate: Coordinate) -> Bool {
        (south...north).contains(coordinate.lat) && (west...east).contains(coordinate.lng)
    }

}

/// How much of the map the things that lie over it cover, from each edge. Everything is framed
/// inside what is left.
public struct MapPadding: Equatable, Sendable {
    public var top: Double
    public var bottom: Double
    public var leading: Double
    public var trailing: Double

    public init(top: Double = 0, bottom: Double = 0, leading: Double = 0, trailing: Double = 0) {
        self.top = top
        self.bottom = bottom
        self.leading = leading
        self.trailing = trailing
    }

    /// What is left of the map beside the column or the sheet and the step bar, from their real
    /// rectangles: they are as high and as wide as their content and the text size make them.
    /// Every one of them stands at an edge, so each is cut off on the side that leaves the most.
    /// `minX` counts as leading: mirror the rectangles for a right-to-left layout.
    public static func freeArea(of map: CGRect, covers: [CGRect], margin: Double = 28) -> MapPadding {
        func area(_ rect: CGRect) -> Double { rect.isNull ? 0 : rect.width * rect.height }
        func rect(_ left: Double, _ top: Double, _ right: Double, _ bottom: Double) -> CGRect {
            CGRect(x: left, y: top, width: max(0, right - left), height: max(0, bottom - top))
        }
        var free = map
        for cover in covers.sorted(by: { area($0) > area($1) }) {
            guard cover.minX < free.maxX, cover.maxX > free.minX, cover.minY < free.maxY, cover.maxY > free.minY else { continue }
            let cuts = [
                rect(cover.maxX, free.minY, free.maxX, free.maxY), rect(free.minX, free.minY, cover.minX, free.maxY),
                rect(free.minX, cover.maxY, free.maxX, free.maxY), rect(free.minX, free.minY, free.maxX, cover.minY),
            ]
            free = cuts.dropFirst().reduce(cuts[0]) { area($1) > area($0) ? $1 : $0 }
        }
        // All of it is covered: then the middle of the map is as good as any other place.
        guard area(free) > 0 else { return MapPadding() }
        return MapPadding(
            top: free.minY - map.minY + margin, bottom: map.maxY - free.maxY + margin,
            leading: free.minX - map.minX + margin, trailing: map.maxX - free.maxX + margin
        )
    }

    /// With less of its height than this there is no map to speak of.
    public static let leastRoom = 96.0

    public func hasRoom(in size: CGSize) -> Bool { size.height - top - bottom >= Self.leastRoom }

    /// What the camera keeps clear around the points it fits: the panels, and the pins themselves,
    /// which stand 42 points above their place. Where that leaves next to nothing, as with very large text,
    /// it fits as if there were a little: some of the points then lie behind the sheet, but a day in one
    /// town does not show a whole continent.
    public func forFitting(in size: CGSize) -> MapPadding {
        let width = size.width - leading - trailing, height = size.height - top - bottom
        let side = min(70, max(28, width * 0.08))
        var fitted = MapPadding(
            top: top + max(20, min(72, 42 + height * 0.05)), bottom: bottom + min(48, max(20, height * 0.08)),
            leading: leading + side, trailing: trailing + side
        )
        var missing: Double { max(0, Self.leastRoom - (size.height - fitted.top - fitted.bottom)) }
        fitted.bottom = max(0, fitted.bottom - missing)
        fitted.top = max(0, fitted.top - missing)
        return fitted
    }

    /// Nowhere more than `other`.
    public func within(_ other: MapPadding) -> MapPadding {
        MapPadding(top: min(top, other.top), bottom: min(bottom, other.bottom), leading: min(leading, other.leading), trailing: min(trailing, other.trailing))
    }

    /// The same area as a rectangle in points of the map, for the names on the pins.
    public func freeRect(in size: CGSize) -> CGRect {
        CGRect(
            x: leading, y: top,
            width: max(0, size.width - leading - trailing), height: max(0, size.height - top - bottom)
        )
    }
}

/// Whether the panel is a sheet over the map or a column beside it.
///
/// The question is the width actually given, not the orientation: an iPad in Split View is
/// landscape while holding a slice narrower than a phone, and an iPad in portrait is wider than a
/// phone held sideways. Orientation gets both of those wrong.
public enum PanelLayout {
    public static func hasColumn(_ size: CGSize) -> Bool { size.width >= 700 }
    /// A phone on its side: what is not needed there goes.
    public static func isSideways(_ size: CGSize) -> Bool { size.height <= 520 }
    public static func columnWidth(_ size: CGSize) -> Double { isSideways(size) ? 432 : 410 }
}

// MARK: - Camera model

/// When the map moves by itself. It fits what a scene has to have in view: on each new step of the
/// person's own, when a row, stop or person is opened, and otherwise only for as long as the person
/// has not moved the map.
@MainActor
@Observable
public final class MapCameraModel {
    /// Fitting never comes closer than this, however near to each other the points are.
    public nonisolated static let closestMeters = 500.0

    /// True once the person has dragged or zoomed the map: "Show all" appears, and the map no
    /// longer moves by itself.
    public private(set) var hasPannedAway = false
    /// What to fit inside the free part of the map. Views act on it when `moveID` changes.
    public private(set) var target: GeoBounds?
    public private(set) var moveID = 0
    @ObservationIgnored private var scene: MapScene?
    @ObservationIgnored private var hadRoom = true

    public init() {}

    /// A gesture (not an animation of ours) moved the camera.
    public func userDidMoveMap() {
        guard scene != nil else { return }
        hasPannedAway = true
    }

    /// Call whenever the scene changes; nil = there is no map now.
    public func show(_ next: MapScene?) {
        let before = scene
        scene = next
        guard let next else {
            target = nil
            hasPannedAway = false
            return
        }
        if next.step != before?.step || (next.focus != before?.focus && next.focus != nil) { return showAll() }
        // Somebody came onto the map or left it, or a row was closed.
        if !hasPannedAway, next.focus != before?.focus || next.people.map(\.id) != before?.people.map(\.id) { showAll() }
    }

    /// The free part of the map has another size: the sheet was pulled, the phone was turned. Once there is
    /// room again after there was none, everything is shown whatever happened to the map meanwhile.
    public func freeAreaChanged(hasRoom: Bool = true) {
        let isBack = hasRoom && !hadRoom
        hadRoom = hasRoom
        if isBack || !hasPannedAway { showAll() }
    }

    /// "Show all"
    public func showAll() {
        guard let bounds = scene.flatMap({ GeoBounds(coordinates: $0.fit) }) else { return }
        let least = GeoBounds(center: bounds.center, radiusMeters: Self.closestMeters / 2)
        target = bounds.including(least.southWest).including(least.northEast)
        moveID += 1
        hasPannedAway = false
    }
}

// MARK: - Flat camera (placeholder map)

/// A tiny equirectangular camera for the keyless SwiftUI map: a centre, a scale, and the same
/// pan / zoom / fit behaviour Google Maps provides, so both maps feel the same.
public struct FlatMapCamera: Equatable, Sendable {
    public static let minMetersPerPoint = 0.25
    /// Far enough out for an hour's drive on a phone.
    public static let maxMetersPerPoint = 4_000.0
    public var center: Coordinate
    public var metersPerPoint: Double

    public init(center: Coordinate, metersPerPoint: Double) {
        self.center = center
        self.metersPerPoint = Self.clamp(metersPerPoint)
    }

    static func clamp(_ metersPerPoint: Double) -> Double {
        guard metersPerPoint.isFinite else { return maxMetersPerPoint }
        return min(maxMetersPerPoint, max(minMetersPerPoint, metersPerPoint))
    }

    /// The point `center` maps to: the middle of the free part of the map. Without the padding the
    /// start and the pins would sit behind the panel.
    public static func focus(in size: CGSize, padding: MapPadding) -> CGPoint {
        let top = min(padding.top, Double(size.height))
        let bottom = max(top, Double(size.height) - padding.bottom)
        let leading = min(padding.leading, Double(size.width))
        let trailing = max(leading, Double(size.width) - padding.trailing)
        return CGPoint(x: (leading + trailing) / 2, y: (top + bottom) / 2)
    }

    public func point(for coordinate: Coordinate, in size: CGSize, padding: MapPadding) -> CGPoint {
        let focus = Self.focus(in: size, padding: padding)
        let east = (coordinate.lng - center.lng) * metersPerDegreeLongitude(at: center.lat)
        let north = (coordinate.lat - center.lat) * metersPerDegreeLatitude
        return CGPoint(x: focus.x + east / metersPerPoint, y: focus.y - north / metersPerPoint)
    }

    public func coordinate(at point: CGPoint, in size: CGSize, padding: MapPadding) -> Coordinate {
        let focus = Self.focus(in: size, padding: padding)
        let east = Double(point.x - focus.x) * metersPerPoint
        let north = Double(focus.y - point.y) * metersPerPoint
        return Coordinate(
            lat: min(85, max(-85, center.lat + north / metersPerDegreeLatitude)),
            lng: center.lng + east / metersPerDegreeLongitude(at: center.lat)
        )
    }

    /// On-screen length of a distance in metres (the radar's circle).
    public func points(forMeters meters: Double) -> Double {
        meters / metersPerPoint
    }

    /// Dragging the map by `translation` moves the content with the finger.
    public func panned(by translation: CGSize) -> FlatMapCamera {
        var next = self
        next.center = Coordinate(
            lat: min(85, max(-85, center.lat + Double(translation.height) * metersPerPoint / metersPerDegreeLatitude)),
            lng: center.lng - Double(translation.width) * metersPerPoint / metersPerDegreeLongitude(at: center.lat)
        )
        return next
    }

    /// Pinch: `scale` > 1 zooms in.
    public func zoomed(by scale: Double) -> FlatMapCamera {
        guard scale.isFinite, scale > 0 else { return self }
        return FlatMapCamera(center: center, metersPerPoint: metersPerPoint / scale)
    }

    /// Camera that shows all of `bounds` inside the free part, with `margin` points to spare.
    public static func fitting(_ bounds: GeoBounds, in size: CGSize, padding: MapPadding, margin: Double = 8) -> FlatMapCamera {
        let width = max(40, Double(size.width) - padding.leading - padding.trailing - margin * 2)
        let height = max(40, Double(size.height) - padding.top - padding.bottom - margin * 2)
        return FlatMapCamera(center: bounds.center, metersPerPoint: max(bounds.widthMeters / width, bounds.heightMeters / height))
    }
}
