import OdysseyKit
import SwiftUI

/// Where the ring of a search is on screen, reported by either map on every move, so that the radar
/// above it stays where it belongs.
struct MapViewport: Equatable {
    var center: CGPoint
    var radiusPoints: Double
}

/// The map behind the panels: Google's, or a drawn stand-in without a key. Both draw the same scene
/// from the kit. It can always be dragged and pinched; what moves it by itself is decided by
/// `MapCameraModel`.
struct MapCanvas: View {
    let scene: MapScene
    let camera: MapCameraModel
    /// How much of the map the panels cover.
    let free: MapPadding
    /// Names of places beside their numbers, where they fit.
    let names: Bool
    /// A pin or a person, by id.
    let onPress: (String) -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase
    @State private var viewport: MapViewport?

    var body: some View {
        ZStack {
            baseMap
            Vignette()
            if let ring = scene.ring, let viewport,
               RadarGeometry.turns(searching: scene.searching, onScreen: scenePhase != .background, reducedMotion: reduceMotion) {
                let radar = RadarGeometry(radiusMeters: ring.meters, radiusPoints: viewport.radiusPoints)
                if radar.drawsSweep(radiusMeters: ring.meters) {
                    RadarSweep(diameter: radar.diameter(forRadiusMeters: ring.meters)).position(viewport.center)
                }
            }
        }
        .background(Theme.canvas)
        .overlay {
            if camera.hasPannedAway { showAll }
        }
        .clipped()
        .accessibilityElement(children: .contain)
        .accessibilityLabel("Map")
    }

    /// In the lower corner of what is free of the map.
    private var showAll: some View {
        Button("Show all") { camera.showAll() }
            .buttonStyle(LinkButtonStyle(color: Theme.text, size: 14))
            .padding(.horizontal, 14)
            .odyPanel(radius: Theme.Radius.button)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
            .padding(EdgeInsets(top: free.top, leading: free.leading, bottom: free.bottom + 10, trailing: free.trailing + 10))
    }

    @ViewBuilder
    private var baseMap: some View {
        #if canImport(GoogleMaps) && os(iOS)
        if AppConfig.shared.hasGoogleMapsKey {
            GoogleMapView(scene: scene, camera: camera, free: free, names: names, moves: !reduceMotion, onPress: onPress) { viewport = $0 }
        } else {
            PlaceholderMap(scene: scene, camera: camera, free: free, names: names, onPress: onPress) { viewport = $0 }
        }
        #else
        PlaceholderMap(scene: scene, camera: camera, free: free, names: names, onPress: onPress) { viewport = $0 }
        #endif
    }
}

/// Darker towards the edges, where the panels are.
private struct Vignette: View {
    var body: some View {
        GeometryReader { proxy in
            RadialGradient(
                stops: [.init(color: .clear, location: 0.4), .init(color: Theme.canvasDeep.opacity(0.55), location: 1)],
                center: .center, startRadius: 0, endRadius: max(proxy.size.width, proxy.size.height) * 0.62
            )
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// Turns while something is being looked for, and is not there otherwise.
private struct RadarSweep: View {
    let diameter: CGFloat
    @State private var turning = false

    var body: some View {
        Circle()
            .fill(AngularGradient(
                stops: [.init(color: Theme.accent(0.3), location: 0), .init(color: .clear, location: 0.28), .init(color: .clear, location: 1)],
                center: .center
            ))
            .frame(width: diameter, height: diameter)
            .rotationEffect(.degrees(turning ? 360 : 0))
            .onAppear { withAnimation(.linear(duration: 4).repeatForever(autoreverses: false)) { turning = true } }
            .allowsHitTesting(false)
            .accessibilityHidden(true)
    }
}

// MARK: - Pins

/// The name beside a number. Pins have one size whatever the text size is: the list says it all too.
enum PinText {
    static let size: CGFloat = 12.5

    static func width(of name: String) -> Double {
        #if canImport(UIKit)
        let font = UIFont.systemFont(ofSize: size, weight: .medium)
        #else
        let font = NSFont.systemFont(ofSize: size, weight: .medium)
        #endif
        return Double((name as NSString).size(withAttributes: [.font: font]).width.rounded(.up))
    }
}

extension MapScene {
    static func focus(on person: String) -> String { "person \(person)" }

    /// "Show" was pressed beside this name.
    func shows(_ person: ScenePerson) -> Bool { focus == Self.focus(on: person.id) }

    /// Which pins keep their number, and which show their name, given where they are on screen.
    func placed(free: MapPadding, in size: CGSize, names: Bool, point: (Coordinate) -> CGPoint) -> [String: PlacedPin] {
        PinLabels.place(
            pins.map { PinToPlace(id: $0.id, at: point($0.at), rank: $0.rank, nameWidth: names ? PinText.width(of: $0.name) : 0) },
            free: free.freeRect(in: size), names: names, you: marks.first.map { point($0.at) }
        )
    }
}

/// A number in a box on a stem, with the name beside it where there is room; or a small dot where it
/// would cover a more important one. Its lower end stands on the place.
struct PinView: View {
    /// The box and its stem, as `PinLabels` reckons with them.
    static let height: CGFloat = 42

    let pin: ScenePin
    let placed: PlacedPin

    private var isOpen: Bool { pin.rank == .open }
    private var fill: Color { isOpen ? Theme.accent : pin.closed ? Theme.closedFill : Theme.pinFill }
    private var ink: Color { isOpen ? Theme.canvasDeep : pin.closed ? Theme.textTertiary : Theme.text }
    private var line: Color { isOpen || pin.picked ? Theme.accent : Theme.off }

    var body: some View {
        if placed.dot {
            Circle()
                .fill(pin.closed ? Theme.closedFill : Theme.off)
                .overlay { Circle().strokeBorder(Theme.canvasDeep, lineWidth: 1.5) }
                .frame(width: 14, height: 14)
        } else {
            let shape = RoundedRectangle(cornerRadius: 10, style: .continuous)
            VStack(spacing: 0) {
                HStack(spacing: 8) {
                    Text(pin.label).font(.system(size: 12, weight: .semibold, design: .monospaced)).foregroundStyle(ink)
                    if placed.nameShift != nil {
                        Text(pin.name).font(.system(size: PinText.size, weight: .medium)).foregroundStyle(ink)
                            .lineLimit(1).truncationMode(.tail).frame(maxWidth: PinLabels.nameMaxWidth)
                    }
                }
                .fixedSize()
                .padding(.horizontal, placed.nameShift == nil ? 0 : 11)
                .frame(minWidth: 30, minHeight: 30)
                .background { shape.fill(fill) }
                .overlay { shape.strokeBorder(line, lineWidth: pin.picked || isOpen ? 1.5 : 1) }
                .shadow(color: isOpen || pin.picked ? Theme.accent(0.5) : .black.opacity(0.5), radius: 6)
                LinearGradient(colors: [line, .clear], startPoint: .top, endPoint: .bottom)
                    .frame(width: 1.5, height: 12)
                    .offset(x: -(placed.nameShift ?? 0))
            }
            .fixedSize()
        }
    }
}

/// A white dot: "You" or "Start".
struct MarkView: View {
    let label: String

    var body: some View {
        Circle()
            .fill(.white)
            .frame(width: 14, height: 14)
            .shadow(color: Theme.accent, radius: 7)
            .overlay { Circle().stroke(Theme.accent(0.6), lineWidth: 4).padding(-3) }
            .overlay(alignment: .top) {
                Text(label)
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(Theme.canvas)
                    .fixedSize()
                    .padding(.horizontal, 7)
                    .padding(.vertical, 2)
                    .background { RoundedRectangle(cornerRadius: 6, style: .continuous).fill(Theme.text) }
                    .offset(y: 20)
            }
    }
}

/// Somebody else in the trip, by name: a dot without one would say nothing.
struct PersonView: View {
    /// From the dot up to the upper edge of the name.
    static let height: CGFloat = 40
    let name: String

    var body: some View {
        VStack(spacing: 0) {
            Text(name)
                .font(.system(size: 12, weight: .medium))
                .foregroundStyle(Theme.accentText)
                .lineLimit(1)
                .padding(.horizontal, 8)
                .frame(height: 22)
                .background { RoundedRectangle(cornerRadius: 7, style: .continuous).fill(Theme.panel) }
                .overlay { RoundedRectangle(cornerRadius: 7, style: .continuous).strokeBorder(Theme.accent(0.6), lineWidth: 1) }
                .frame(maxWidth: 140)
            Rectangle().fill(Theme.accent(0.7)).frame(width: 1, height: 8)
            Circle().fill(Theme.accent).frame(width: 10, height: 10).shadow(color: Theme.accent(0.9), radius: 5)
        }
        .fixedSize()
    }
}
