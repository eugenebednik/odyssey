import OdysseyKit
import SwiftUI

/// Stand-in for Google Maps, so that the app runs without a key. It behaves like the real one: drag
/// to move, pinch to zoom, and everything on it stands at its coordinates.
struct PlaceholderMap: View {
    let scene: MapScene
    let camera: MapCameraModel
    let free: MapPadding
    let names: Bool
    let onPress: (String) -> Void
    let onViewport: (MapViewport?) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var flat: FlatMapCamera?
    @State private var gestureStart: FlatMapCamera?
    @State private var handledMove = 0

    var body: some View {
        GeometryReader { proxy in
            let size = proxy.size
            let flat = flat ?? start(in: size)
            let point = { (at: Coordinate) in flat.point(for: at, in: size, padding: free) }
            let viewport = scene.ring.map { MapViewport(center: point($0.center), radiusPoints: flat.points(forMeters: $0.meters)) }
            let placed = scene.placed(free: free, in: size, names: names, point: point)

            ZStack {
                GeoGrid(camera: flat, focus: FlatMapCamera.focus(in: size, padding: free))
                    .contentShape(Rectangle())
                    .gesture(panGesture(from: flat))
                    .simultaneousGesture(zoomGesture(from: flat))

                if let viewport {
                    Circle()
                        .strokeBorder(Theme.accent(0.55), lineWidth: 1)
                        .background { Circle().fill(Theme.accent(0.05)) }
                        .frame(width: viewport.radiusPoints * 2, height: viewport.radiusPoints * 2)
                        .position(viewport.center)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)
                }
                if let path = scene.path, path.count >= 2 {
                    WayLine(points: path.map(point), sketch: scene.sketch)
                }
                ForEach(Array(scene.marks.enumerated()), id: \.offset) { _, mark in
                    MarkView(label: mark.label).position(point(mark.at)).allowsHitTesting(false)
                }
                // Somebody at a stop stands in front of its number, unless it is the one that is open;
                // whoever was asked for stands in front of everything.
                ForEach(scene.people) { person in
                    Button { onPress(person.id) } label: { PersonView(name: person.name) }
                        .buttonStyle(.plain)
                        .position(point(person.at).moved(up: PersonView.height / 2 - 5))
                        .zIndex(scene.shows(person) ? 3 : 1)
                }
                // The less important ones first, so that they lie underneath.
                ForEach(scene.pins.sorted { $0.rank > $1.rank }) { pin in
                    let at = placed[pin.id] ?? PlacedPin(dot: false)
                    Button { onPress(pin.id) } label: {
                        PinView(pin: pin, placed: at)
                            .frame(minWidth: Theme.hitTarget, minHeight: Theme.hitTarget, alignment: at.dot ? .center : .bottom)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(pin.name), \(pin.status)")
                    .position(point(pin.at).moved(right: at.nameShift ?? 0, up: at.dot ? 0 : Theme.hitTarget / 2))
                    .zIndex(pin.rank == .open ? 2 : 0)
                }
            }
            .onChange(of: camera.moveID, initial: true) { move(in: size) }
            .onChange(of: size) { move(in: size, again: !camera.hasPannedAway) }
            .onChange(of: viewport, initial: true) { onViewport(viewport) }
        }
        .background(Theme.canvas)
        .overlay(alignment: .bottomLeading) {
            Text("No Google Maps key: drawn map")
                .font(.system(size: 12))
                .foregroundStyle(Theme.muted)
                .padding(.leading, free.leading + 12)
                .padding(.bottom, free.bottom + 6)
                .allowsHitTesting(false)
                .accessibilityHidden(true)
        }
    }

    // MARK: Camera

    private func start(in size: CGSize) -> FlatMapCamera {
        fitting(in: size) ?? FlatMapCamera(center: scene.fit.first ?? Coordinate(lat: 0, lng: 0), metersPerPoint: 12)
    }

    private func fitting(in size: CGSize) -> FlatMapCamera? {
        guard size.width > 1, size.height > 1, let target = camera.target else { return nil }
        var next = FlatMapCamera.fitting(target, in: size, padding: free.forFitting(in: size))
        // `point(for:)` goes by the free part, fitting by that part less the room the pins need: the
        // centre moves by half of the difference.
        let fit = FlatMapCamera.focus(in: size, padding: free.forFitting(in: size)), focus = FlatMapCamera.focus(in: size, padding: free)
        next = next.panned(by: CGSize(width: fit.x - focus.x, height: fit.y - focus.y))
        return next
    }

    private func move(in size: CGSize, again: Bool = false) {
        guard again || camera.moveID != handledMove, let next = fitting(in: size) else { return }
        let first = handledMove == 0
        handledMove = camera.moveID
        withAnimation(reduceMotion || first ? nil : Theme.Motion.sheet) { flat = next }
    }

    private func panGesture(from now: FlatMapCamera) -> some Gesture {
        DragGesture(minimumDistance: 4)
            .onChanged { value in
                if gestureStart == nil { begin(now) }
                flat = (gestureStart ?? now).panned(by: value.translation)
            }
            .onEnded { _ in gestureStart = nil }
    }

    private func zoomGesture(from now: FlatMapCamera) -> some Gesture {
        MagnifyGesture()
            .onChanged { value in
                if gestureStart == nil { begin(now) }
                flat = (gestureStart ?? now).zoomed(by: Double(value.magnification))
            }
            .onEnded { _ in gestureStart = nil }
    }

    private func begin(_ now: FlatMapCamera) {
        gestureStart = now
        camera.userDidMoveMap()
    }
}

private extension CGPoint {
    func moved(right: Double = 0, up: Double) -> CGPoint { CGPoint(x: x + right, y: y - up) }
}

// MARK: - Layers

/// A grid that stands on the ground and not on the screen, so that moving looks like moving.
private struct GeoGrid: View {
    let camera: FlatMapCamera
    let focus: CGPoint

    var body: some View {
        Canvas { context, size in
            // A spacing in metres that comes to between 68 and 136 points on screen.
            let majorMeters = pow(2, (log2(camera.metersPerPoint * 96)).rounded())
            let major = majorMeters / camera.metersPerPoint

            // Metres east and north of a fixed origin, at a rounded latitude: else the grid would
            // shimmer on the way north.
            let latitude = (camera.center.lat / 2).rounded() * 2
            let east = camera.center.lng * 111_320 * cos(latitude * .pi / 180)
            let north = camera.center.lat * 111_320

            func lines(step: Double, color: Color) {
                guard step > 6 else { return }
                let phaseX = -(east / camera.metersPerPoint).truncatingRemainder(dividingBy: step)
                let phaseY = (north / camera.metersPerPoint).truncatingRemainder(dividingBy: step)
                var path = Path()
                var x = Double(focus.x) + phaseX - (Double(focus.x) / step).rounded(.up) * step
                while x <= Double(size.width) {
                    path.move(to: CGPoint(x: x, y: 0))
                    path.addLine(to: CGPoint(x: x, y: Double(size.height)))
                    x += step
                }
                var y = Double(focus.y) + phaseY - (Double(focus.y) / step).rounded(.up) * step
                while y <= Double(size.height) {
                    path.move(to: CGPoint(x: 0, y: y))
                    path.addLine(to: CGPoint(x: Double(size.width), y: y))
                    y += step
                }
                context.stroke(path, with: .color(color), lineWidth: 1)
            }

            lines(step: major / 4, color: Theme.text.opacity(0.035))
            lines(step: major, color: Theme.text.opacity(0.07))
        }
        .background(Theme.canvas)
        .accessibilityHidden(true)
    }
}

/// The roads of a day; dashed while it is only the straight line from place to place.
private struct WayLine: View {
    let points: [CGPoint]
    let sketch: Bool

    var body: some View {
        Path { $0.addLines(points) }
            .stroke(Theme.accent, style: StrokeStyle(lineWidth: sketch ? 1.8 : 3, lineCap: .round, lineJoin: .round, dash: sketch ? [5, 6] : []))
            .shadow(color: Theme.accent(0.7), radius: sketch ? 2 : 5)
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}
