#if canImport(GoogleMaps) && os(iOS)
@preconcurrency import GoogleMaps
import OdysseyKit
import SwiftUI
import UIKit

/// Google's map, in the colours of Odyssey. It draws a `MapScene` and nothing else, and moves by
/// itself only when `MapCameraModel` has a new target.
struct GoogleMapView: UIViewRepresentable {
    let scene: MapScene
    let camera: MapCameraModel
    let free: MapPadding
    let names: Bool
    /// False = it jumps instead.
    let moves: Bool
    let onPress: (String) -> Void
    let onViewport: (MapViewport?) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(self) }

    func makeUIView(context: Context) -> GMSMapView {
        let options = GMSMapViewOptions()
        if let first = scene.fit.first { options.camera = GMSCameraPosition(latitude: first.lat, longitude: first.lng, zoom: 14) }
        let map = GMSMapView(options: options)
        map.delegate = context.coordinator
        map.mapStyle = try? GMSMapStyle(jsonString: NocturneMapStyle.json)
        map.overrideUserInterfaceStyle = .dark
        map.backgroundColor = UIColor(Theme.canvas)
        map.settings.rotateGestures = false
        map.settings.tiltGestures = false
        map.settings.compassButton = false
        map.settings.myLocationButton = false
        map.settings.consumesGesturesInView = true
        map.isBuildingsEnabled = false
        map.isIndoorEnabled = false
        map.setMinZoom(3, maxZoom: 20)
        // The pins are read out one by one, by name.
        map.accessibilityElementsHidden = false
        context.coordinator.apply(self, to: map)
        return map
    }

    func updateUIView(_ map: GMSMapView, context: Context) {
        // Reading `moveID` here is what makes a new target reach the map.
        _ = camera.moveID
        context.coordinator.apply(self, to: map)
    }

    @MainActor
    final class Coordinator: NSObject, @preconcurrency GMSMapViewDelegate {
        private struct Drawn: Equatable {
            var pin: ScenePin
            var placed: PlacedPin
        }

        private var view: GoogleMapView
        private var applied: MapScene?
        private var handledMove = 0
        private var sizeRetries = 0
        private var markers: [String: GMSMarker] = [:]
        private var drawn: [String: Drawn] = [:]
        private var people: [String: GMSMarker] = [:]
        private var marks: [String: GMSMarker] = [:]
        private var ring: GMSCircle?
        private var way: GMSPolyline?
        private var lastViewport: MapViewport?

        init(_ view: GoogleMapView) { self.view = view }

        func apply(_ next: GoogleMapView, to map: GMSMapView) {
            let namesChanged = next.names != view.names
            view = next
            // First: what fits, and where Google's own mark stands, goes by it.
            let paddingChanged = pad(map)

            let changed = next.scene != applied
            if changed {
                applied = next.scene
                drawRing(on: map)
                drawWay(on: map)
                drawMarks(on: map)
                drawPeople(on: map)
            }
            if changed || paddingChanged || namesChanged { drawPins(on: map) }
            move(map)
            report(map, deferred: true)
        }

        // MARK: Camera

        /// What the panels cover, but never more than fitting keeps clear: what a fit adds to it cannot be
        /// less than nothing. True = it is another one now.
        @discardableResult
        private func pad(_ map: GMSMapView) -> Bool {
            let free = map.bounds.height > 1 ? view.free.within(view.free.forFitting(in: map.bounds.size)) : view.free
            let padding = UIEdgeInsets(top: free.top, left: free.leading, bottom: free.bottom, right: free.trailing)
            guard map.padding != padding else { return false }
            map.padding = padding
            return true
        }

        private func move(_ map: GMSMapView) {
            guard view.camera.moveID != handledMove, let target = view.camera.target else { return }
            // Fitting needs a size, which SwiftUI gives it a moment after it was made.
            guard map.bounds.width > 1, map.bounds.height > 1 else {
                guard sizeRetries < 20 else { return }
                sizeRetries += 1
                DispatchQueue.main.async { [weak self, weak map] in
                    guard let self, let map else { return }
                    move(map)
                }
                return
            }
            sizeRetries = 0
            let first = handledMove == 0
            handledMove = view.camera.moveID

            pad(map)
            let room = view.free.forFitting(in: map.bounds.size)
            let update = GMSCameraUpdate.fit(
                GMSCoordinateBounds(
                    coordinate: CLLocationCoordinate2D(latitude: target.south, longitude: target.west),
                    coordinate: CLLocationCoordinate2D(latitude: target.north, longitude: target.east)
                ),
                // On top of the padding the map has already.
                with: UIEdgeInsets(
                    top: room.top - map.padding.top, left: room.leading - map.padding.left,
                    bottom: room.bottom - map.padding.bottom, right: room.trailing - map.padding.right
                )
            )
            guard view.moves, !first else { return map.moveCamera(update) }
            CATransaction.begin()
            CATransaction.setValue(0.3, forKey: kCATransactionAnimationDuration)
            map.animate(with: update)
            CATransaction.commit()
        }

        /// `deferred` from within a SwiftUI update, where no state may change.
        private func report(_ map: GMSMapView, deferred: Bool = false) {
            var viewport: MapViewport?
            if let ring = applied?.ring, map.bounds.width > 1 {
                let at = CLLocationCoordinate2D(ring.center)
                viewport = MapViewport(center: map.projection.point(for: at), radiusPoints: Double(map.projection.points(forMeters: ring.meters, at: at)))
            }
            guard viewport != lastViewport else { return }
            lastViewport = viewport
            if deferred { DispatchQueue.main.async { [weak self] in self?.view.onViewport(viewport) } } else { view.onViewport(viewport) }
        }

        // MARK: What is on it

        private func drawRing(on map: GMSMapView) {
            guard let next = applied?.ring else {
                ring?.map = nil
                ring = nil
                return
            }
            let circle = ring ?? GMSCircle()
            circle.position = CLLocationCoordinate2D(next.center)
            circle.radius = next.meters
            circle.strokeColor = UIColor(Theme.accent).withAlphaComponent(0.55)
            circle.fillColor = UIColor(Theme.accent).withAlphaComponent(0.05)
            circle.strokeWidth = 1
            circle.isTappable = false
            circle.map = map
            ring = circle
        }

        /// Solid along the roads of a day; dashed while it is only the straight line from place to place.
        private func drawWay(on map: GMSMapView) {
            way?.map = nil
            way = nil
            guard let scene = applied, let points = scene.path, points.count >= 2 else { return }
            let path = GMSMutablePath()
            for point in points { path.add(CLLocationCoordinate2D(point)) }
            let line = GMSPolyline(path: path)
            line.zIndex = 1
            if scene.sketch {
                line.strokeWidth = 2
                let dash = max(8, GMSGeometryLength(path) / 60)
                let styles = [GMSStrokeStyle.solidColor(UIColor(Theme.accent)), GMSStrokeStyle.solidColor(.clear)]
                line.spans = GMSStyleSpans(path, styles, [NSNumber(value: dash), NSNumber(value: dash)], .rhumb)
            } else {
                line.strokeWidth = 3.5
                line.strokeColor = UIColor(Theme.accent)
            }
            line.map = map
            way = line
        }

        /// Again whenever the map has come to rest: which numbers and names fit depends on the zoom.
        private func drawPins(on map: GMSMapView) {
            guard let scene = applied, map.bounds.width > 1 else { return }
            let placed = scene.placed(free: view.free, in: map.bounds.size, names: view.names) { map.projection.point(for: CLLocationCoordinate2D($0)) }
            forget(&markers, but: Set(scene.pins.map(\.id)))
            drawn = drawn.filter { markers[$0.key] != nil }
            for pin in scene.pins {
                let now = Drawn(pin: pin, placed: placed[pin.id] ?? PlacedPin(dot: false))
                guard drawn[pin.id] != now else { continue }
                drawn[pin.id] = now
                let marker = markers[pin.id] ?? GMSMarker()
                markers[pin.id] = marker
                let icon = Self.image(PinView(pin: pin, placed: now.placed))
                marker.icon = icon
                marker.groundAnchor = Self.anchor(of: icon, up: now.placed.dot ? 7 : 0, left: now.placed.nameShift ?? 0)
                marker.zIndex = Int32(20 - 2 * pin.rank.rawValue)
                marker.accessibilityLabel = "\(pin.name), \(pin.status)"
                place(marker, pin.id, at: pin.at, on: map)
            }
        }

        private func drawPeople(on map: GMSMapView) {
            guard let scene = applied else { return }
            forget(&people, but: Set(scene.people.map(\.id)))
            for person in scene.people {
                let marker = people[person.id] ?? GMSMarker()
                if people[person.id] == nil || marker.accessibilityLabel != person.name {
                    marker.icon = Self.image(PersonView(name: person.name))
                    marker.groundAnchor = Self.anchor(of: marker.icon, up: 5)
                    marker.accessibilityLabel = person.name
                }
                // Between the pin that is open and the others; in front of all when asked for.
                marker.zIndex = scene.shows(person) ? 21 : 19
                people[person.id] = marker
                place(marker, person.id, at: person.at, on: map)
            }
        }

        private func drawMarks(on map: GMSMapView) {
            guard let scene = applied else { return }
            forget(&marks, but: Set(scene.marks.map(\.label)))
            for mark in scene.marks {
                let marker = marks[mark.label] ?? GMSMarker()
                if marks[mark.label] == nil {
                    // The label hangs below the dot, and the picture is only as large as the dot.
                    marker.icon = Self.image(MarkView(label: mark.label).padding(.horizontal, 24).padding(.vertical, 34))
                    marker.groundAnchor = CGPoint(x: 0.5, y: 0.5)
                    marker.isTappable = false
                    marker.zIndex = 3
                    marker.accessibilityLabel = mark.label
                }
                marks[mark.label] = marker
                place(marker, mark.label, at: mark.at, on: map)
            }
        }

        private func place(_ marker: GMSMarker, _ id: String, at: Coordinate, on map: GMSMapView) {
            marker.position = CLLocationCoordinate2D(at)
            marker.tracksViewChanges = false
            marker.userData = id
            if marker.map == nil { marker.map = map }
        }

        private func forget(_ markers: inout [String: GMSMarker], but wanted: Set<String>) {
            for (id, marker) in markers where !wanted.contains(id) {
                marker.map = nil
                markers[id] = nil
            }
        }

        /// Around a pin, so that its glow is not cut off.
        private static let room: CGFloat = 12

        /// The point of the picture that stands on the place: its lower edge less `up`, its middle
        /// less `left`.
        private static func anchor(of image: UIImage?, up: CGFloat, left: CGFloat = 0) -> CGPoint {
            guard let size = image?.size, size.width > 0, size.height > 0 else { return CGPoint(x: 0.5, y: 1) }
            return CGPoint(x: (size.width / 2 - left) / size.width, y: (size.height - room - up) / size.height)
        }

        private static func image(_ view: some View) -> UIImage? {
            let renderer = ImageRenderer(content: view.padding(room).environment(\.colorScheme, .dark))
            renderer.scale = UITraitCollection.current.displayScale
            return renderer.uiImage
        }

        // MARK: GMSMapViewDelegate
        // The SDK calls its delegate on the main thread; `@preconcurrency` lets these stay
        // main-actor isolated under Swift 6.

        func mapView(_ mapView: GMSMapView, willMove gesture: Bool) {
            // A finger moved the map: from here on it stays where it is put.
            if gesture { view.camera.userDidMoveMap() }
        }

        func mapView(_ mapView: GMSMapView, didChange position: GMSCameraPosition) {
            report(mapView)
        }

        func mapView(_ mapView: GMSMapView, idleAt position: GMSCameraPosition) {
            drawPins(on: mapView)
            report(mapView)
        }

        func mapView(_ mapView: GMSMapView, didTap marker: GMSMarker) -> Bool {
            guard let id = marker.userData as? String else { return false }
            view.onPress(id)
            return true // no bubble, and no jump of the map
        }
    }
}

private extension CLLocationCoordinate2D {
    init(_ at: Coordinate) { self.init(latitude: at.lat, longitude: at.lng) }
}

/// Dark style close to the canvas: #12141f land, slightly lighter roads, muted labels,
/// deep-indigo water.
enum NocturneMapStyle {
    static let json = """
    [
      {"elementType":"geometry","stylers":[{"color":"#12141f"}]},
      {"elementType":"labels.icon","stylers":[{"visibility":"off"}]},
      {"elementType":"labels.text.fill","stylers":[{"color":"#9397ab"}]},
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
