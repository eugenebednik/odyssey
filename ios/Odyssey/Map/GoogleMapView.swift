#if canImport(GoogleMaps) && os(iOS)
@preconcurrency import GoogleMaps
import OdysseyKit
import SwiftUI
import UIKit

/// Google Maps SDK for iOS, styled to the Nocturne canvas. The map is always freely pannable and
/// zoomable (rotate / tilt off); everything drawn on it — user dot, radius circle, venue badges,
/// route — is a geographic overlay. The camera only moves programmatically through
/// `MapCameraModel` commands.
struct GoogleMapView: UIViewRepresentable {
    let scene: MapScene
    let camera: MapCameraModel
    let onSelect: (String) -> Void
    /// User position + radius length in screen space, for the radar and pin layered above the map.
    let onViewport: (MapViewport?) -> Void

    func makeCoordinator() -> Coordinator {
        Coordinator(camera: camera, onSelect: onSelect, onViewport: onViewport)
    }

    func makeUIView(context: Context) -> GMSMapView {
        let options = GMSMapViewOptions()
        options.camera = GMSCameraPosition(latitude: scene.user?.lat ?? 38.7118, longitude: scene.user?.lng ?? -9.13, zoom: 14)
        let map = GMSMapView(options: options)
        map.delegate = context.coordinator
        map.mapStyle = try? GMSMapStyle(jsonString: NocturneMapStyle.json)
        map.overrideUserInterfaceStyle = .dark
        map.backgroundColor = UIColor(Theme.canvas)
        map.settings.scrollGestures = true
        map.settings.zoomGestures = true
        map.settings.rotateGestures = false
        map.settings.tiltGestures = false
        map.settings.compassButton = false
        map.settings.myLocationButton = false
        map.settings.consumesGesturesInView = true
        map.isBuildingsEnabled = false
        map.isIndoorEnabled = false
        map.setMinZoom(3, maxZoom: 20)
        context.coordinator.apply(scene, to: map)
        return map
    }

    func updateUIView(_ map: GMSMapView, context: Context) {
        context.coordinator.onSelect = onSelect
        context.coordinator.onViewport = onViewport
        context.coordinator.apply(scene, to: map)
    }

    @MainActor
    final class Coordinator: NSObject, @preconcurrency GMSMapViewDelegate {
        var onSelect: (String) -> Void
        var onViewport: (MapViewport?) -> Void
        private let camera: MapCameraModel
        private var applied: MapScene?
        private var handledCommandID = 0
        private var sizeRetries = 0
        private var markers: [String: GMSMarker] = [:]
        private var memberMarkers: [String: GMSMarker] = [:]
        private var radiusCircle: GMSCircle?
        private var route: GMSPolyline?

        init(camera: MapCameraModel, onSelect: @escaping (String) -> Void, onViewport: @escaping (MapViewport?) -> Void) {
            self.camera = camera
            self.onSelect = onSelect
            self.onViewport = onViewport
        }

        func apply(_ scene: MapScene, to map: GMSMapView) {
            guard scene != applied || scene.commandID != handledCommandID else { return }
            applied = scene

            // Padding first: fitting, the visible region and the Google logo all respect it.
            let padding = UIEdgeInsets(top: scene.padding.top, left: scene.padding.leading, bottom: scene.padding.bottom, right: 0)
            if map.padding != padding { map.padding = padding }

            updateUser(scene, on: map)
            updatePins(scene, on: map)
            updateMembers(scene, on: map)
            updateRoute(scene, on: map)
            run(scene, on: map)
            reportViewport(on: map, deferred: true)
        }

        // MARK: Camera commands

        private func run(_ scene: MapScene, on map: GMSMapView) {
            guard scene.commandID != handledCommandID, let command = scene.command else { return }

            // Fitting needs a laid-out view; SwiftUI sizes it just after creation.
            guard map.bounds.width > 1, map.bounds.height > 1 else {
                guard sizeRetries < 20 else { return }
                sizeRetries += 1
                DispatchQueue.main.async { [weak self, weak map] in
                    guard let self, let map, let latest = self.applied else { return }
                    self.run(latest, on: map)
                    self.reportViewport(on: map)
                }
                return
            }
            handledCommandID = scene.commandID
            sizeRetries = 0

            switch command {
            case .frame(let center, let radiusMeters):
                map.animate(with: .fit(Self.gmsBounds(GeoBounds(center: center, radiusMeters: radiusMeters)), withPadding: 24))
            case .fit(let bounds):
                map.animate(with: .fit(Self.gmsBounds(bounds), withPadding: 36))
            case .moveTo(let coordinate):
                map.animate(toLocation: CLLocationCoordinate2D(latitude: coordinate.lat, longitude: coordinate.lng))
            case .ensureRadar(let center, let radiusMeters):
                // The live radius slider: zoom out only once the radar outgrows what is visible.
                guard MapCameraModel.radarOutgrows(center: center, radiusMeters: radiusMeters, visible: Self.visible(on: map)) else { return }
                map.animate(with: .fit(Self.gmsBounds(GeoBounds(center: center, radiusMeters: radiusMeters)), withPadding: 24))
            case .reveal(let coordinate, let bounds):
                let visible = Self.visible(on: map)
                guard MapCameraModel.needsReveal(coordinate, visible: visible) else { return }
                map.animate(with: .fit(Self.gmsBounds(bounds), withPadding: 48))
            }
        }

        /// `visibleRegion` already excludes the padded (covered) parts of the view.
        private static func visible(on map: GMSMapView) -> GeoBounds {
            let region = GMSCoordinateBounds(region: map.projection.visibleRegion())
            return GeoBounds(
                south: region.southWest.latitude, west: region.southWest.longitude,
                north: region.northEast.latitude, east: region.northEast.longitude
            )
        }

        private static func gmsBounds(_ bounds: GeoBounds) -> GMSCoordinateBounds {
            GMSCoordinateBounds(
                coordinate: CLLocationCoordinate2D(latitude: bounds.south, longitude: bounds.west),
                coordinate: CLLocationCoordinate2D(latitude: bounds.north, longitude: bounds.east)
            )
        }

        private var lastViewport: MapViewport?

        /// `deferred` when called from a SwiftUI update pass, where state must not change.
        private func reportViewport(on map: GMSMapView, deferred: Bool = false) {
            var viewport: MapViewport?
            if let scene = applied, let user = scene.user, map.bounds.width > 1 {
                let position = CLLocationCoordinate2D(latitude: user.lat, longitude: user.lng)
                viewport = MapViewport(
                    userPoint: map.projection.point(for: position),
                    // Mercator-correct at the user's latitude, so the radar's edge is the radius.
                    radiusPoints: Double(map.projection.points(forMeters: scene.radiusMeters, at: position))
                )
            }
            guard viewport != lastViewport else { return }
            lastViewport = viewport
            if deferred {
                DispatchQueue.main.async { [weak self] in self?.onViewport(viewport) }
            } else {
                onViewport(viewport)
            }
        }

        /// The radius circle is geographic. The "you are here" pin itself is drawn by `MapCanvas`
        /// (projected through `reportViewport`) so that it always sits above the radar layers.
        private func updateUser(_ scene: MapScene, on map: GMSMapView) {
            guard let user = scene.user else {
                radiusCircle?.map = nil
                radiusCircle = nil
                return
            }
            let circle = radiusCircle ?? {
                let circle = GMSCircle()
                circle.strokeColor = UIColor(Theme.accent).withAlphaComponent(0.45)
                circle.fillColor = UIColor(Theme.accent).withAlphaComponent(0.05)
                circle.strokeWidth = 1
                circle.isTappable = false
                radiusCircle = circle
                return circle
            }()
            circle.position = CLLocationCoordinate2D(latitude: user.lat, longitude: user.lng)
            circle.radius = scene.radiusMeters
            circle.map = map
        }

        private func updatePins(_ scene: MapScene, on map: GMSMapView) {
            let wanted = Set(scene.pins.map(\.id))
            for (id, marker) in markers where !wanted.contains(id) {
                marker.map = nil
                markers[id] = nil
            }
            for pin in scene.pins {
                let marker = markers[pin.id] ?? GMSMarker()
                marker.position = CLLocationCoordinate2D(latitude: pin.coordinate.lat, longitude: pin.coordinate.lng)
                // Rendered once to an image: cheap for the map and no hosting-view lifetime issues.
                marker.icon = Self.image(PinBadge(pin: pin).padding(Self.pinPadding))
                marker.groundAnchor = CGPoint(x: 0.5, y: (Self.pinPadding + 40) / (Self.pinPadding * 2 + 40))
                marker.tracksViewChanges = false
                marker.userData = pin.id
                marker.title = nil
                marker.zIndex = pin.isSelected ? 4 : 2
                marker.accessibilityLabel = "\(pin.name), pin \(pin.indexText)"
                marker.map = map
                markers[pin.id] = marker
            }
        }

        /// The others in a group trip. Kept in their own dictionary so a member leaving removes
        /// only their pin, and so a member id can never collide with a venue id.
        private func updateMembers(_ scene: MapScene, on map: GMSMapView) {
            let wanted = Set(scene.members.map(\.id))
            for (id, marker) in memberMarkers where !wanted.contains(id) {
                marker.map = nil
                memberMarkers[id] = nil
            }
            for member in scene.members {
                let marker = memberMarkers[member.id] ?? GMSMarker()
                marker.position = CLLocationCoordinate2D(latitude: member.coordinate.lat, longitude: member.coordinate.lng)
                marker.icon = Self.image(TripMemberPin(name: member.name, isHost: member.isHost).padding(Self.pinPadding))
                marker.groundAnchor = CGPoint(x: 0.5, y: 1)
                marker.tracksViewChanges = false
                // Below the venue pins and the user: useful, not the point of the screen.
                marker.zIndex = 1
                marker.isTappable = false
                marker.accessibilityLabel = member.isHost ? "\(member.name), host" : member.name
                marker.map = map
                memberMarkers[member.id] = marker
            }
        }

        /// The accent route: a dashed line from the user to the selected venue, or — while a day
        /// plan is shown — the planned loop as a solid line (decoded road geometry when the API
        /// sent it). The marching-dash animation is placeholder-only; GMSPolyline cannot animate.
        private func updateRoute(_ scene: MapScene, on map: GMSMapView) {
            route?.map = nil
            route = nil
            let coordinates = scene.routeCoordinates
            guard coordinates.count >= 2 else { return }

            let path = GMSMutablePath()
            for coordinate in coordinates {
                path.add(CLLocationCoordinate2D(latitude: coordinate.lat, longitude: coordinate.lng))
            }
            let line = GMSPolyline(path: path)
            line.geodesic = false
            line.zIndex = 1
            if scene.planRoute.isEmpty {
                line.strokeWidth = 2
                let dash = max(8, GMSGeometryLength(path) / 40)
                let styles = [GMSStrokeStyle.solidColor(UIColor(Theme.accent)), GMSStrokeStyle.solidColor(.clear)]
                line.spans = GMSStyleSpans(path, styles, [NSNumber(value: dash), NSNumber(value: dash)], .rhumb)
            } else {
                line.strokeWidth = 3.5
                line.strokeColor = UIColor(Theme.accent)
            }
            line.map = map
            route = line
        }

        /// Room around the 30×40 badge so its glow is not clipped by the rendered image.
        private static let pinPadding: CGFloat = 12

        private static func image<V: View>(_ view: V) -> UIImage? {
            let renderer = ImageRenderer(content: view.environment(\.colorScheme, .dark))
            renderer.scale = UIScreen.main.scale
            return renderer.uiImage
        }

        // MARK: GMSMapViewDelegate
        // The SDK calls its delegate on the main thread; `@preconcurrency` lets these stay
        // main-actor isolated under Swift 6.

        func mapView(_ mapView: GMSMapView, willMove gesture: Bool) {
            guard gesture else { return }
            // A finger moved the map: never fight it, just offer the re-centre button.
            camera.userDidMoveMap()
        }

        func mapView(_ mapView: GMSMapView, didChange position: GMSCameraPosition) {
            reportViewport(on: mapView)
        }

        func mapView(_ mapView: GMSMapView, idleAt position: GMSCameraPosition) {
            reportViewport(on: mapView)
        }

        func mapView(_ mapView: GMSMapView, didTap marker: GMSMarker) -> Bool {
            guard let id = marker.userData as? String else { return false }
            onSelect(id)
            return true // handled: no info window, no automatic camera jump
        }
    }
}

/// Dark style close to the canvas: #12141f land, slightly lighter roads, muted labels,
/// deep-indigo water.
enum NocturneMapStyle {
    static let json = """
    [
      {"elementType":"geometry","stylers":[{"color":"#12141f"}]},
      {"elementType":"labels.icon","stylers":[{"visibility":"off"}]},
      {"elementType":"labels.text.fill","stylers":[{"color":"#75798c"}]},
      {"elementType":"labels.text.stroke","stylers":[{"color":"#0f1019"}]},
      {"featureType":"administrative","elementType":"geometry","stylers":[{"color":"#292b31"}]},
      {"featureType":"administrative.locality","elementType":"labels.text.fill","stylers":[{"color":"#b2b6ca"}]},
      {"featureType":"poi","stylers":[{"visibility":"off"}]},
      {"featureType":"poi.park","elementType":"geometry","stylers":[{"visibility":"on"},{"color":"#141a24"}]},
      {"featureType":"road","elementType":"geometry","stylers":[{"color":"#1d2030"}]},
      {"featureType":"road","elementType":"geometry.stroke","stylers":[{"color":"#161826"}]},
      {"featureType":"road","elementType":"labels.text.fill","stylers":[{"color":"#595d6c"}]},
      {"featureType":"road.highway","elementType":"geometry","stylers":[{"color":"#262a44"}]},
      {"featureType":"road.arterial","elementType":"geometry","stylers":[{"color":"#20233a"}]},
      {"featureType":"transit","stylers":[{"visibility":"off"}]},
      {"featureType":"water","elementType":"geometry","stylers":[{"color":"#15183a"}]},
      {"featureType":"water","elementType":"labels.text.fill","stylers":[{"color":"#5d5294"}]}
    ]
    """
}
#endif
