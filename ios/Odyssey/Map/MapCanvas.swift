import OdysseyKit
import SwiftUI

/// Everything either map implementation needs, as one value, so Google Maps and the keyless
/// placeholder are driven identically.
struct MapScene: Equatable {
    struct Pin: Equatable, Identifiable {
        let id: String
        /// The list index, or the visiting order while a plan is shown.
        let indexText: String
        let name: String
        let coordinate: Coordinate
        let isClosed: Bool
        let isSelected: Bool
        /// Ticked for "Plan my day" (or a stop of the shown plan): accent ring.
        var isInDay = false
        /// A plan is shown and this venue is not part of it.
        var isDimmed = false
    }

    /// Another person in a group trip, where they are right now. Absent from the list entirely
    /// when there is nothing worth drawing — not sharing, or gone quiet.
    struct Member: Equatable, Identifiable {
        let id: String
        let name: String
        let isHost: Bool
        let coordinate: Coordinate
    }

    var user: Coordinate?
    var radiusMeters: Double
    /// `2 km` / `1.2 mi`, in the chosen units — shown on the radar's edge.
    var radiusLabel: String
    var pins: [Pin]
    var members: [Member] = []
    /// The planned loop (road geometry, or straight segments) — drawn as the accent route while
    /// a plan is shown. Empty otherwise: the route is then user → selected venue.
    var planRoute: [Coordinate] = []
    /// Screen space under the top controls and the sheet; content is framed in what is left.
    var padding: MapPadding
    /// Latest programmatic camera move; acted on when `commandID` changes.
    var command: MapCameraCommand?
    var commandID: Int

    var selected: Pin? { pins.first { $0.isSelected } }

    /// What the accent route connects: the planned loop, else user → selected venue.
    var routeCoordinates: [Coordinate] {
        if planRoute.count >= 2 { return planRoute }
        guard let user, let selected else { return [] }
        return [user, selected.coordinate]
    }

    @MainActor
    init(
        model: PlannerModel,
        safeArea: EdgeInsets,
        trip: Trip? = nil,
        leadingInset: CGFloat = 0,
        /// A member's own way to the group. Drawn instead of the host's loop, which was built
        /// from the host's doorstep and traces a path this person is not on.
        memberRoute: [Coordinate] = [],
        /// Which stop they are heading for, so the map and the itinerary agree about "next".
        headingFor: Int? = nil
    ) {
        members = (trip?.pins ?? []).compactMap { member in
            guard let position = member.position else { return nil }
            return Member(id: member.id, name: member.displayName, isHost: member.isHost, coordinate: position.coordinate)
        }

        user = model.location?.coordinate
        radiusMeters = model.radius.meters
        radiusLabel = model.radius.displayText
        // A member has no venues of their own — they did not search for anything. What belongs
        // on their map is the plan the group agreed on, numbered the way the itinerary is.
        let sharedStops = trip?.youAreHost == false ? (trip?.sharedPlan?.plan.stops ?? []) : []

        if sharedStops.isEmpty {
            pins = model.venues.map {
                Pin(id: $0.id, indexText: $0.badgeText, name: $0.venue.name, coordinate: $0.venue.location,
                    isClosed: $0.hours.isClosed, isSelected: $0.isSelected,
                    isInDay: $0.isInDay || $0.planOrder != nil, isDimmed: $0.isDimmed)
            }
            planRoute = model.planRoute
        } else {
            pins = sharedStops.enumerated().map { index, stop in
                Pin(id: "shared-\(index)", indexText: String(format: "%02d", index + 1), name: stop.name,
                    coordinate: stop.coordinate, isClosed: false, isSelected: headingFor == index,
                    isInDay: true, isDimmed: false)
            }
            planRoute = memberRoute
        }
        // The map is full-bleed, so the home-indicator area counts as covered too.
        let base = model.mapPadding
        if leadingInset > 0 {
            // Landscape: the panel is beside the map, not over it, so the only vertical
            // obstructions are the system's own. Keeping the sheet's height here left the
            // radar riding high in the visible area with empty map beneath it.
            padding = MapPadding(top: safeArea.top, bottom: safeArea.bottom, leading: leadingInset)
        } else {
            padding = model.hasLocation
                ? MapPadding(top: base.top, bottom: base.bottom + safeArea.bottom)
                : MapPadding(top: safeArea.top, bottom: safeArea.bottom)
        }
        command = model.camera.command
        commandID = model.camera.commandID
    }
}

/// What the map reports on every camera change, so the SwiftUI layers above it stay anchored
/// to geography: where the user is on screen, and how many points the search radius spans.
struct MapViewport: Equatable {
    var userPoint: CGPoint
    var radiusPoints: Double
}

/// The full-bleed, always freely pannable map with the Nocturne treatment layered on top.
///
/// Bottom → top: the live map (Google Maps, or the keyless SwiftUI stand-in) with its geographic
/// overlays · translucent atmosphere (indigo bloom, accent grid, vignette) · the radar · the
/// "you are here" pin. The radar IS the search area: centred on the user and geo-scaled so its
/// edge equals the search radius at any zoom, live while the radius slider moves. Every layer
/// here ignores touches, so pan / zoom always reach the map.
struct MapCanvas: View {
    let scene: MapScene
    let camera: MapCameraModel
    let onSelect: (String) -> Void

    @State private var viewport: MapViewport?

    var body: some View {
        ZStack {
            baseMap

            NocturneAtmosphere()

            if scene.user != nil, let viewport {
                let radar = RadarGeometry(radiusMeters: scene.radiusMeters, radiusPoints: viewport.radiusPoints)
                let diameter = radar.diameter(forRadiusMeters: scene.radiusMeters)

                ZStack {
                    if radar.drawsSweep(radiusMeters: scene.radiusMeters) {
                        RadarSweep(diameter: diameter).position(viewport.userPoint)
                        RangingRing(diameter: diameter, delay: 0).position(viewport.userPoint)
                        RangingRing(diameter: diameter, delay: 1.7).position(viewport.userPoint)
                    }
                    if radar.showsLabel(radiusMeters: scene.radiusMeters) {
                        RadarEdgeLabel(text: scene.radiusLabel)
                            .position(radar.edgeAnchor(center: viewport.userPoint, radiusMeters: scene.radiusMeters))
                    }
                    // Always above the radar layers.
                    UserPin().position(viewport.userPoint)
                }
                .allowsHitTesting(false)
                .transition(.opacity)
            }
        }
        .background(Theme.canvas)
        .clipped()
    }

    @ViewBuilder
    private var baseMap: some View {
        #if canImport(GoogleMaps) && os(iOS)
        if AppConfig.shared.hasGoogleMapsKey {
            GoogleMapView(scene: scene, camera: camera, onSelect: onSelect) { viewport = $0 }
        } else {
            PlaceholderMap(scene: scene, camera: camera, onSelect: onSelect) { viewport = $0 }
        }
        #else
        PlaceholderMap(scene: scene, camera: camera, onSelect: onSelect) { viewport = $0 }
        #endif
    }
}

/// Mono radius label riding the ring's east edge ("2 km" / "1.2 mi"). Not interactive — the
/// radius slider is how the search area is resized.
struct RadarEdgeLabel: View {
    let text: String

    var body: some View {
        Text(text)
            .odyMono(Theme.accentText, size: 10, tracking: 0.8)
            .padding(.horizontal, 7)
            .padding(.vertical, 3)
            .background(Capsule().fill(Theme.glassTint.opacity(0.85)))
            .overlay(Capsule().strokeBorder(Theme.accent(0.45), lineWidth: 1))
            .fixedSize()
            .accessibilityLabel("Search radius \(text)")
    }
}

/// "You are here", in the venue-pin language: a 30pt glass badge with the ring-dot glyph on a
/// short hairline stem that ends in the white dot with its accent pulse and glow. The dot —
/// not the badge — sits on the coordinate.
struct UserPin: View {
    private static let badge: CGFloat = 30
    private static let stem: CGFloat = 12

    var body: some View {
        UserDot()
            .overlay(alignment: .bottom) {
                VStack(spacing: 0) {
                    LogoMark(size: 14)
                        .frame(width: Self.badge, height: Self.badge)
                        .glass(RoundedRectangle(cornerRadius: 10, style: .continuous), tintOpacity: 0.8)
                        .overlay(RoundedRectangle(cornerRadius: 10, style: .continuous).strokeBorder(Theme.accent(0.55), lineWidth: 1))
                        .shadow(color: Theme.accent(0.35), radius: 8)
                    LinearGradient(colors: [Theme.accent, Theme.text.opacity(0.9)], startPoint: .top, endPoint: .bottom)
                        .frame(width: 1, height: Self.stem)
                }
                .fixedSize()
                .offset(y: -6) // the stem ends at the top of the 12pt dot
            }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("You are here")
    }
}

/// The "flashy" part of `.ody-map2`, as see-through layers above the real map: indigo bloom,
/// faint accent grid, edge vignette.
struct NocturneAtmosphere: View {
    var body: some View {
        GeometryReader { proxy in
            let reach = max(proxy.size.width, proxy.size.height)
            ZStack {
                // radial-gradient(ellipse 55% 45% at 50% 55%, rgba(38,42,96,.55), transparent 70%)
                RadialGradient(
                    colors: [Color(red: 38 / 255, green: 42 / 255, blue: 96 / 255).opacity(0.34), .clear],
                    center: UnitPoint(x: 0.5, y: 0.55), startRadius: 0, endRadius: reach * 0.42
                )
                .blendMode(.screen)

                AccentGrid()

                // radial-gradient(ellipse 70% 60%, transparent 40%, rgba(15,16,25,.85) 100%)
                RadialGradient(
                    stops: [
                        .init(color: .clear, location: 0.4),
                        .init(color: Color(red: 15 / 255, green: 16 / 255, blue: 25 / 255).opacity(0.62), location: 1),
                    ],
                    center: .center, startRadius: 0, endRadius: reach * 0.62
                )
            }
        }
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

private struct AccentGrid: View {
    var body: some View {
        Canvas { context, size in
            var path = Path()
            for x in stride(from: 0, through: size.width, by: 120) {
                path.move(to: CGPoint(x: x, y: 0))
                path.addLine(to: CGPoint(x: x, y: size.height))
            }
            for y in stride(from: 0, through: size.height, by: 120) {
                path.move(to: CGPoint(x: 0, y: y))
                path.addLine(to: CGPoint(x: size.width, y: y))
            }
            context.stroke(path, with: .color(Theme.accent(0.05)), lineWidth: 1)
        }
    }
}

/// 30pt square badge pin with a hairline stem — the mobile pin spec. Shared by both maps.
struct PinBadge: View {
    let pin: MapScene.Pin

    private var fill: Color { pin.isSelected ? Theme.accent : (pin.isClosed ? Theme.closedFill : Theme.pinFill) }
    private var foreground: Color { pin.isSelected ? Theme.panel : (pin.isClosed ? Theme.muted : Theme.text) }

    var body: some View {
        VStack(spacing: 0) {
            Text(pin.indexText)
                .font(.system(size: 11, design: .monospaced))
                .foregroundStyle(foreground)
                .frame(width: 30, height: 30)
                .background(RoundedRectangle(cornerRadius: 10, style: .continuous).fill(fill))
                .overlay(
                    RoundedRectangle(cornerRadius: 10, style: .continuous)
                        .strokeBorder(pin.isSelected || pin.isInDay ? Theme.accent : Theme.mutedDeep, lineWidth: pin.isInDay && !pin.isSelected ? 1.5 : 1)
                )
                // Ticked for the day: an accent ring just outside the badge.
                .overlay(
                    RoundedRectangle(cornerRadius: 13, style: .continuous)
                        .strokeBorder(Theme.accent(pin.isInDay ? 0.55 : 0), lineWidth: 1)
                        .padding(-3)
                )
                .shadow(color: pin.isSelected || pin.isInDay ? Theme.accent(0.55) : .black.opacity(0.5), radius: pin.isSelected ? 9 : 6, y: pin.isSelected || pin.isInDay ? 0 : 4)
            LinearGradient(colors: [fill, .clear], startPoint: .top, endPoint: .bottom)
                .frame(width: 1, height: 10)
        }
        .opacity(pin.isDimmed ? 0.38 : 1)
    }
}

/// Conic radar sweep, 6s per turn. Static wedge under Reduce Motion.
struct RadarSweep: View {
    let diameter: CGFloat
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var turning = false

    var body: some View {
        Circle()
            .fill(AngularGradient(
                stops: [.init(color: Theme.accent(0.22), location: 0), .init(color: .clear, location: 0.28), .init(color: .clear, location: 1)],
                center: .center
            ))
            .mask(RadialGradient(
                stops: [.init(color: .clear, location: 0.04), .init(color: .black, location: 0.05), .init(color: .black, location: 0.6), .init(color: .clear, location: 1)],
                center: .center, startRadius: 0, endRadius: diameter / 2
            ))
            .frame(width: diameter, height: diameter)
            .rotationEffect(.degrees(turning ? 360 : 0))
            .onAppear {
                guard !reduceMotion else { return }
                withAnimation(.linear(duration: 6).repeatForever(autoreverses: false)) { turning = true }
            }
            .accessibilityHidden(true)
    }
}

/// Expanding accent ring (`odyRing`, 3.4s). A single faint static ring under Reduce Motion.
struct RangingRing: View {
    let diameter: CGFloat
    let delay: Double
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var expanded = false

    var body: some View {
        Circle()
            .strokeBorder(Theme.accent, lineWidth: 1)
            .frame(width: diameter, height: diameter)
            .scaleEffect(reduceMotion ? 1 : (expanded ? 1 : 0.2))
            .opacity(reduceMotion ? (delay == 0 ? 0.25 : 0) : (expanded ? 0 : 0.8))
            .onAppear {
                guard !reduceMotion else { return }
                withAnimation(.easeOut(duration: 3.4).repeatForever(autoreverses: false).delay(delay)) { expanded = true }
            }
            .accessibilityHidden(true)
    }
}

/// 12px white dot with an accent pulse (`odyPulse`, 2.2s).
struct UserDot: View {
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var pulsing = false

    var body: some View {
        ZStack {
            Circle()
                .fill(Theme.accent)
                .frame(width: 12, height: 12)
                .scaleEffect(pulsing ? 3 : 1)
                .opacity(reduceMotion ? 0 : (pulsing ? 0 : 0.7))
            Circle()
                .fill(Theme.text)
                .frame(width: 12, height: 12)
                .overlay(Circle().stroke(Theme.canvas, lineWidth: 3).padding(-1.5))
                .shadow(color: Theme.accent, radius: 9)
        }
        .onAppear {
            guard !reduceMotion else { return }
            withAnimation(.easeOut(duration: 2.2).repeatForever(autoreverses: false)) { pulsing = true }
        }
        .accessibilityLabel("Your position")
    }
}

/// Glass 44pt re-centre button with the accent ring-dot; shown once the user has panned away.
struct RecenterButton: View {
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            LogoMark(size: 18)
                .frame(width: Theme.hitTarget, height: Theme.hitTarget)
                .glass(Circle())
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Re-centre on my position")
    }
}
