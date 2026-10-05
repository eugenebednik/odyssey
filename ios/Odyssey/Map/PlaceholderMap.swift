import OdysseyKit
import SwiftUI

/// Keyless stand-in for Google Maps so the app runs in the simulator with zero keys. It behaves
/// like the real thing: drag to pan, pinch to zoom, never locked; pins, the radius circle, the
/// route and the user dot are all anchored to coordinates through `FlatMapCamera`.
struct PlaceholderMap: View {
    let scene: MapScene
    let camera: MapCameraModel
    let onSelect: (String) -> Void
    let onViewport: (MapViewport?) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var flat = FlatMapCamera(center: Coordinate(lat: 38.7118, lng: -9.13), metersPerPoint: 12)
    @State private var gestureStart: FlatMapCamera?
    @State private var handledCommandID = 0

    var body: some View {
        GeometryReader { proxy in
            let size = proxy.size
            let userPoint = scene.user.map { flat.point(for: $0, in: size, padding: scene.padding) }
            let viewport = userPoint.map { MapViewport(userPoint: $0, radiusPoints: flat.points(forMeters: scene.radiusMeters)) }

            ZStack {
                GeoGrid(camera: flat, focus: FlatMapCamera.focus(in: size, padding: scene.padding))
                    .contentShape(Rectangle())
                    .gesture(panGesture)
                    .simultaneousGesture(zoomGesture)

                if let userPoint {
                    let radius = flat.points(forMeters: scene.radiusMeters)
                    Circle()
                        .strokeBorder(Theme.accent(0.45), style: StrokeStyle(lineWidth: 1, dash: [3, 5]))
                        .background(Circle().fill(Theme.accent(0.05)))
                        .frame(width: radius * 2, height: radius * 2)
                        .position(userPoint)
                        .allowsHitTesting(false)
                        .accessibilityHidden(true)

                    // The others in a group trip. Drawn under the venue pins and the "you"
                    // dot: useful, but not what the screen is primarily about.
                    ForEach(scene.members) { member in
                        TripMemberPin(name: member.name, isHost: member.isHost)
                            .position(flat.point(for: member.coordinate, in: size, padding: scene.padding))
                            .allowsHitTesting(false)
                    }

                    let route = scene.routeCoordinates.map { flat.point(for: $0, in: size, padding: scene.padding) }
                    if route.count >= 2 {
                        RouteLine(points: route, isLoop: !scene.planRoute.isEmpty)
                    }
                    // The "you are here" pin is drawn by MapCanvas, above the radar.
                }

                ForEach(Array(scene.pins.enumerated()), id: \.element.id) { index, pin in
                    Button { onSelect(pin.id) } label: {
                        PinBadge(pin: pin)
                            .frame(width: Theme.hitTarget, height: Theme.hitTarget, alignment: .bottom)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(pin.name), pin \(pin.indexText)")
                    .accessibilityAddTraits(pin.isSelected ? .isSelected : [])
                    // The stem's tip sits on the coordinate.
                    .position(flat.point(for: pin.coordinate, in: size, padding: scene.padding).applying(.init(translationX: 0, y: -Theme.hitTarget / 2)))
                    .zIndex(pin.isSelected ? 2 : 1)
                    .fadeUp(index: index)
                }
            }
            .onChange(of: scene.commandID, initial: true) { apply(in: size) }
            .onChange(of: size) { apply(in: size, force: true) }
            .onChange(of: viewport, initial: true) { onViewport(viewport) }
        }
        .background(Theme.canvas)
        .overlay(alignment: .topLeading) {
            Text("Placeholder map · set GMS_API_KEY for Google Maps")
                .odyMono(Theme.mutedDeep)
                .padding(.leading, 14)
                .padding(.top, scene.padding.top + 4)
                .allowsHitTesting(false)
        }
    }

    // MARK: Camera

    /// Programmatic moves from `MapCameraModel`. Gestures never go through here.
    private func apply(in size: CGSize, force: Bool = false) {
        guard size.width > 1, size.height > 1, let command = scene.command else { return }
        guard force ? !camera.hasPannedAway : scene.commandID != handledCommandID else { return }
        handledCommandID = scene.commandID
        let next = flat.applying(command, in: size, padding: scene.padding)
        guard next != flat else { return }
        withAnimation(reduceMotion ? nil : Theme.Motion.sheet) { flat = next }
    }

    private var panGesture: some Gesture {
        DragGesture(minimumDistance: 4)
            .onChanged { value in
                if gestureStart == nil {
                    gestureStart = flat
                    camera.userDidMoveMap()
                }
                flat = (gestureStart ?? flat).panned(by: value.translation)
            }
            .onEnded { _ in gestureStart = nil }
    }

    private var zoomGesture: some Gesture {
        MagnifyGesture()
            .onChanged { value in
                if gestureStart == nil {
                    gestureStart = flat
                    camera.userDidMoveMap()
                }
                flat = (gestureStart ?? flat).zoomed(by: Double(value.magnification))
            }
            .onEnded { _ in gestureStart = nil }
    }
}

// MARK: - Layers

/// A grid anchored to geography rather than the screen, so panning and zooming read as movement.
private struct GeoGrid: View {
    let camera: FlatMapCamera
    let focus: CGPoint

    var body: some View {
        Canvas { context, size in
            // Pick a spacing (in metres) that lands between ~68 and ~136 points on screen.
            let majorMeters = pow(2, (log2(camera.metersPerPoint * 96)).rounded())
            let major = majorMeters / camera.metersPerPoint
            let minor = major / 4

            // Metres east / north of a fixed origin, at a latitude quantised so the grid does
            // not shimmer while panning north–south.
            let referenceLatitude = (camera.center.lat / 2).rounded() * 2
            let east = camera.center.lng * 111_320 * cos(referenceLatitude * .pi / 180)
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

            lines(step: minor, color: Theme.text.opacity(0.035))
            lines(step: major, color: Theme.text.opacity(0.07))
        }
        .background(Theme.canvas)
        .accessibilityLabel("Map")
        .accessibilityHint("Drag to pan, pinch to zoom")
    }
}

/// The accent route: dashed with a marching dash offset (`odyDash`, 1s) from the user to the
/// selected venue; a solid glowing loop for a day plan.
private struct RouteLine: View {
    let points: [CGPoint]
    let isLoop: Bool
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var phase: CGFloat = 0

    var body: some View {
        Path { path in
            path.addLines(points)
        }
        .stroke(
            Theme.accent,
            style: isLoop
                ? StrokeStyle(lineWidth: 2.5, lineCap: .round, lineJoin: .round)
                : StrokeStyle(lineWidth: 1.5, dash: [6, 6], dashPhase: phase)
        )
        .shadow(color: Theme.accent(0.8), radius: isLoop ? 4 : 2)
        .onAppear {
            guard !reduceMotion, !isLoop else { return }
            withAnimation(.linear(duration: 1).repeatForever(autoreverses: false)) { phase = -12 }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// Another person in a group trip: their name on a hairline stem over an accent dot — the same
/// language as the "you" pin, quieter, so a glance separates you from everyone else. The name is
/// always shown, because an anonymous dot tells the host nothing.
struct TripMemberPin: View {
    let name: String
    var isHost = false

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 4) {
                Text(name)
                    .odyMono(Theme.accentText, size: 9.5, tracking: 0.8, uppercase: false)
                    .lineLimit(1)
                if isHost {
                    Text("·").odyMono(Theme.accent, size: 9.5, tracking: 0, uppercase: false)
                }
            }
            .padding(.horizontal, 7)
            .padding(.vertical, 3)
            .background(
                RoundedRectangle(cornerRadius: 7)
                    .fill(Theme.glassTint.opacity(0.86))
                    .overlay(RoundedRectangle(cornerRadius: 7).stroke(Theme.accent(0.45), lineWidth: 1))
            )
            .frame(maxWidth: 130)

            Rectangle()
                .fill(LinearGradient(colors: [Theme.accent(0.8), Theme.accent(0.15)], startPoint: .top, endPoint: .bottom))
                .frame(width: 1, height: 10)

            Circle()
                .fill(Theme.accent)
                .frame(width: 8, height: 8)
                .shadow(color: Theme.accent(0.9), radius: 5)
        }
        .offset(y: -22) // anchor the dot on the coordinate, not the label
        .accessibilityLabel(isHost ? "\(name), host" : name)
    }
}
