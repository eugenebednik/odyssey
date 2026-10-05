import CoreGraphics
import Foundation
import Observation

// Camera behaviour shared by both map implementations (Google Maps and the keyless placeholder).
// The map is always freely pannable / zoomable; the camera is only moved programmatically at
// well-defined moments, expressed here as commands so the rules are unit-tested.

private let metersPerDegreeLatitude = 111_320.0

private func metersPerDegreeLongitude(at latitude: Double) -> Double {
    // Clamped so the projection stays finite near the poles.
    metersPerDegreeLatitude * max(0.01, cos(latitude * .pi / 180))
}

// MARK: - Geometry

/// A latitude / longitude box. Does not handle the antimeridian — search radii top out at 50 km.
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

    /// Shrunk towards the centre by a fraction of each dimension (0.1 = 10 % off every edge).
    public func insetBy(fraction: Double) -> GeoBounds {
        let dLat = (north - south) * fraction
        let dLng = (east - west) * fraction
        return GeoBounds(south: south + dLat, west: west + dLng, north: north - dLat, east: east - dLng)
    }
}

/// Screen space covered by chrome: the top controls and the bottom sheet. Pins are framed
/// inside what is left.
public struct MapPadding: Equatable, Sendable {
    public var top: Double
    public var bottom: Double
    /// Covered along the leading edge — the landscape sidebar. Zero in portrait, where the
    /// panel sits along the bottom instead.
    public var leading: Double

    public init(top: Double = 0, bottom: Double = 0, leading: Double = 0) {
        self.top = top
        self.bottom = bottom
        self.leading = leading
    }
}

public enum MapCameraCommand: Equatable, Sendable {
    /// Centre on the user and frame the search radius.
    case frame(center: Coordinate, radiusMeters: Double)
    /// Fit these bounds inside the padded viewport (results + user).
    case fit(GeoBounds)
    /// Pan to a coordinate, keeping the zoom (re-centre).
    case moveTo(Coordinate)
    /// Zoom out to the radar only if it has outgrown the visible area (live radius slider).
    case ensureRadar(center: Coordinate, radiusMeters: Double)
    /// Bring a coordinate into view — only acted on if it is currently off-screen, in which
    /// case the map fits `bounds` (user + venue, so the route is visible end to end).
    case reveal(Coordinate, bounds: GeoBounds)
}

// MARK: - Camera model

@MainActor
@Observable
public final class MapCameraModel {
    /// Pins this close to the edge of the visible region count as off-screen.
    public nonisolated static let revealEdgeFraction = 0.06
    /// The full-height sheet (640) would leave no map to frame; padding stops growing here.
    public nonisolated static let maxBottomPadding = 440.0

    /// True once the user has dragged / zoomed the map away from a programmatic framing —
    /// drives the re-centre button.
    public private(set) var hasPannedAway = false
    /// Latest programmatic camera move. Views act on it when `commandID` changes.
    public private(set) var command: MapCameraCommand?
    public private(set) var commandID = 0
    /// Height of the top controls incl. the status bar — measured and set by the view.
    public var topInset: Double = 0

    @ObservationIgnored public private(set) var user: Coordinate?
    @ObservationIgnored public private(set) var radiusMeters: Double = Radius.default.meters
    @ObservationIgnored private var results: [Coordinate] = []

    public init() {}

    // MARK: Reported by the map view

    /// A gesture (not a programmatic animation) moved the camera.
    public func userDidMoveMap() {
        guard user != nil else { return }
        hasPannedAway = true
    }

    // MARK: Driven by the planner

    /// A location was set (device fix or manual): centre on it. `nil` returns to the gate.
    public func setUser(_ user: Coordinate?, radiusMeters: Double) {
        self.user = user
        self.radiusMeters = radiusMeters
        results = []
        guard let user else {
            command = nil
            hasPannedAway = false
            return
        }
        issue(.frame(center: user, radiusMeters: radiusMeters))
    }

    /// The radius changed. Without results the circle is re-framed; with results the search
    /// re-runs and `showResults` follows.
    public func setRadius(_ meters: Double, reframe: Bool = true) {
        let grew = meters > radiusMeters
        radiusMeters = meters
        guard let user else { return }
        guard reframe, results.isEmpty else {
            // Live slider previews and unit switches leave the camera alone — unless the radar
            // has outgrown the viewport, which only the view can tell.
            if grew {
                command = .ensureRadar(center: user, radiusMeters: meters)
                commandID += 1
            }
            return
        }
        issue(.frame(center: user, radiusMeters: meters))
    }

    /// After a search: fit results + user. No results → back to the radius framing.
    public func showResults(_ venues: [Coordinate], includingRadar: Bool = false) {
        guard let user else { return }
        results = venues
        guard var bounds = GeoBounds(coordinates: venues + [user]), !venues.isEmpty else {
            issue(.frame(center: user, radiusMeters: radiusMeters))
            return
        }
        if includingRadar {
            // After a radius change the whole (new) search area should be on screen too.
            let radar = GeoBounds(center: user, radiusMeters: radiusMeters)
            bounds = bounds.including(radar.southWest).including(radar.northEast)
        }
        issue(.fit(bounds))
    }

    /// A day plan: fit the whole loop (route geometry, stops and the user).
    public func showPlan(route: [Coordinate]) {
        guard let user, let bounds = GeoBounds(coordinates: route + [user]) else { return }
        issue(.fit(bounds))
    }

    /// "Back to results": frame the venues again.
    public func showResultsAgain() {
        showResults(results)
    }

    /// "New request": back to the radius framing around the user.
    public func clearResults() {
        results = []
        guard let user else { return }
        issue(.frame(center: user, radiusMeters: radiusMeters))
    }

    /// A venue was selected: bring it into view if needed. Never resets `hasPannedAway` —
    /// the view decides whether any movement happens at all.
    public func reveal(_ venue: Coordinate) {
        guard let user, let bounds = GeoBounds(coordinates: [user, venue]) else { return }
        command = .reveal(venue, bounds: bounds)
        commandID += 1
    }

    /// The re-centre button: back to the user's position, keeping the zoom.
    public func recenter() {
        guard let user else { return }
        issue(.moveTo(user))
    }

    private func issue(_ new: MapCameraCommand) {
        command = new
        commandID += 1
        hasPannedAway = false
    }

    // MARK: Pure rules

    /// Padding for a given sheet height: the map frames content between the top controls and
    /// the sheet, but stops following the sheet past its "selected" height.
    public func padding(forSheetHeight sheetHeight: Double) -> MapPadding {
        MapPadding(top: max(0, topInset), bottom: min(max(0, sheetHeight), Self.maxBottomPadding))
    }

    /// Whether a `.reveal` should move the camera, given the region currently visible inside
    /// the padding. Unknown region → move, so a selection is never left hidden.
    /// Whether the radar no longer fits inside the visible region.
    public nonisolated static func radarOutgrows(center: Coordinate, radiusMeters: Double, visible: GeoBounds?) -> Bool {
        guard let visible else { return true }
        let box = GeoBounds(center: center, radiusMeters: radiusMeters)
        return !(visible.contains(box.southWest) && visible.contains(box.northEast))
    }

    public nonisolated static func needsReveal(_ coordinate: Coordinate, visible: GeoBounds?) -> Bool {
        guard let visible else { return true }
        return !visible.insetBy(fraction: revealEdgeFraction).contains(coordinate)
    }
}

// MARK: - Flat camera (placeholder map)

/// A tiny equirectangular camera for the keyless SwiftUI map: a centre, a scale, and the same
/// pan / zoom / fit behaviour Google Maps provides, so both maps feel the same.
public struct FlatMapCamera: Equatable, Sendable {
    public static let minMetersPerPoint = 0.25
    /// Far enough out for a 160 km radar on a phone.
    public static let maxMetersPerPoint = 4_000.0
    /// Fitting never zooms in tighter than this, however close the pins are.
    public static let minFitSpanMeters = 300.0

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

    /// The point `center` maps to: the middle of the unobscured part of the viewport.
    ///
    /// Horizontal matters in landscape, where the sidebar covers the leading edge: without it
    /// the user pin and the radar sit behind the panel, which is where they were before this
    /// existed.
    public static func focus(in size: CGSize, padding: MapPadding) -> CGPoint {
        let top = min(padding.top, Double(size.height))
        let bottom = max(top, Double(size.height) - padding.bottom)
        let leading = min(padding.leading, Double(size.width))
        return CGPoint(x: (leading + Double(size.width)) / 2, y: (top + bottom) / 2)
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

    /// On-screen length of a distance in metres (radius circle, ranging rings).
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

    public func moved(to coordinate: Coordinate) -> FlatMapCamera {
        FlatMapCamera(center: coordinate, metersPerPoint: metersPerPoint)
    }

    /// Camera that shows all of `bounds` inside the padded viewport with `margin` points to spare.
    public static func fitting(_ bounds: GeoBounds, in size: CGSize, padding: MapPadding, margin: Double = 36) -> FlatMapCamera {
        let width = max(40, Double(size.width) - padding.leading - margin * 2)
        let height = max(40, Double(size.height) - padding.top - padding.bottom - margin * 2)
        let spanX = max(minFitSpanMeters, bounds.widthMeters)
        let spanY = max(minFitSpanMeters, bounds.heightMeters)
        return FlatMapCamera(center: bounds.center, metersPerPoint: max(spanX / width, spanY / height))
    }

    /// Region visible between the top controls and the sheet.
    public func visibleBounds(in size: CGSize, padding: MapPadding) -> GeoBounds {
        let top = min(padding.top, Double(size.height))
        let bottom = max(top, Double(size.height) - padding.bottom)
        let northWest = coordinate(at: CGPoint(x: padding.leading, y: top), in: size, padding: padding)
        let southEast = coordinate(at: CGPoint(x: Double(size.width), y: bottom), in: size, padding: padding)
        return GeoBounds(south: southEast.lat, west: northWest.lng, north: northWest.lat, east: southEast.lng)
    }

    /// Applies a programmatic command. `.reveal` only moves when the target is off-screen.
    public func applying(_ command: MapCameraCommand, in size: CGSize, padding: MapPadding) -> FlatMapCamera {
        switch command {
        case .frame(let center, let radiusMeters):
            return Self.fitting(GeoBounds(center: center, radiusMeters: radiusMeters), in: size, padding: padding, margin: 24)
        case .fit(let bounds):
            return Self.fitting(bounds, in: size, padding: padding)
        case .moveTo(let coordinate):
            return moved(to: coordinate)
        case .ensureRadar(let center, let radiusMeters):
            guard MapCameraModel.radarOutgrows(center: center, radiusMeters: radiusMeters, visible: visibleBounds(in: size, padding: padding)) else { return self }
            return Self.fitting(GeoBounds(center: center, radiusMeters: radiusMeters), in: size, padding: padding, margin: 24)
        case .reveal(let coordinate, let bounds):
            guard MapCameraModel.needsReveal(coordinate, visible: visibleBounds(in: size, padding: padding)) else { return self }
            return Self.fitting(bounds, in: size, padding: padding)
        }
    }
}
