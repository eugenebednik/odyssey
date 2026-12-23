import OdysseyKit
import SwiftUI

/// Design 2b: full-bleed map, location gate first, then the glass sheet over the map. One state
/// machine (`PlannerModel`) drives every layer.
struct RootView: View {
    @Bindable var model: PlannerModel
    let legal: LegalModel
    let trips: TripModel
    /// A plan someone sent, opened from its /p/ link.
    let links: PlanLinkModel
    /// Carries out the sign-in chosen on the trip screen and hands the identity token to the trip model.
    let onSignIn: (SignInChoice) -> Void

    @Environment(\.scenePhase) private var scenePhase
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @State private var topControlsHeight: CGFloat = 0
    @State private var showTimeSetter = false
    @State private var showRadius = false
    @State private var unitsInTopRow = true
    @State private var sharedLink: SharedLink?
    /// "Start a group trip from this" closes the plan sheet first; the trip sheet follows.
    @State private var tripAfterPlanLink = false
    @State private var legalSection: LegalPanelSection?
    @State private var showTrip = false

    var body: some View {
        GeometryReader { proxy in
            let safe = proxy.safeAreaInsets
            let topInset = safe.top + topControlsHeight + 12

            ZStack {
                MapCanvas(
                    scene: MapScene(
                        model: model, safeArea: safe, trip: trips.trip,
                        // Landscape only: the sidebar covers this much of the map.
                        leadingInset: Self.prefersSidebar(proxy.size) ? sidebarWidth(safe: safe, size: proxy.size) : 0,
                        memberRoute: trips.routePath(from: model.location?.coordinate),
                        headingFor: trips.route?.stop.index
                    ),
                    camera: model.camera
                ) { id in
                    model.toggleSelection(id)
                }
                // Gate: filter brightness(.55) saturate(.6) blur(2px), .6s — on the real map too.
                .overlay(Color.black.opacity(model.isMapDimmed ? 0.45 : 0).allowsHitTesting(false))
                .saturation(model.isMapDimmed ? 0.6 : 1)
                .blur(radius: model.isMapDimmed ? 2 : 0)
                .allowsHitTesting(!model.isMapDimmed)
                .animation(reduceMotion ? nil : Theme.Motion.mapDim, value: model.isMapDimmed)
                .ignoresSafeArea()

                switch model.phase {
                case .needsLocation:
                    LocationGateView(model: model, bottomSafeArea: safe.bottom)
                        .ignoresSafeArea(.container, edges: .bottom)
                        .transition(.opacity)
                case .locating:
                    LocatingToast(message: model.locatingMessage)
                        .transition(.opacity)
                case .idle, .thinking, .results, .planning, .plan:
                    mainLayers(safe: safe, size: proxy.size, topInset: topInset)
                        .transition(.opacity)
                }

                // Change-location sheet over everything: map, results, selection and plan stay
                // exactly as they are underneath until a new location actually resolves.
                if model.isChangingLocation, model.hasLocation {
                    LocationGateView(model: model, bottomSafeArea: safe.bottom)
                        .ignoresSafeArea(.container, edges: .bottom)
                        .transition(.opacity.combined(with: .move(edge: .bottom)))
                        .zIndex(5)
                }

                if let toast = model.toast {
                    ToastView(message: toast) { model.dismissToast() }
                        .frame(maxHeight: .infinity, alignment: .top)
                        .padding(.top, topInset + 4)
                        .zIndex(6)
                }
            }
            .animation(.easeOut(duration: 0.25), value: model.isChangingLocation)
            .animation(.easeOut(duration: 0.2), value: model.toast)
            .animation(.easeOut(duration: 0.25), value: model.phase == .needsLocation)
            .animation(.easeOut(duration: 0.25), value: model.phase == .locating)
            // The camera frames content between the top controls and the sheet.
            .onChange(of: topInset, initial: true) { model.camera.topInset = topInset }
        }
        .background(Theme.canvas.ignoresSafeArea())
        .task {
            // On launch, try the device first; the gate appears only if that fails.
            await model.useDeviceLocation()
        }
        .task {
            #if DEBUG
            // `simctl launch … -odysseyPanel privacy` opens that panel straight away. The
            // simulator does not expose the app's accessibility tree to macOS, so this is how a
            // panel gets reviewed on a virtual device without guessing at tap coordinates.
            // `-odysseyPanel trip` opens the group trip sheet the same way.
            if let raw = UserDefaults.standard.string(forKey: "odysseyPanel") {
                if raw == "trip" { showTrip = true } else { legalSection = LegalPanelSection(rawValue: raw) }
            }
            // `-odysseyInvite CODE` opens an invite as a link would, without the system asking
            // "Open in Odyssey?" first, which a screenshot run cannot answer.
            if let code = UserDefaults.standard.string(forKey: "odysseyInvite") {
                await trips.open(code: code)
            }
            // `-odysseyPlanLink ID` opens a shared plan the same way.
            if let id = UserDefaults.standard.string(forKey: "odysseyPlanLink") {
                await links.open(id: id)
            }
            #endif
        }
        .task(id: scenePhase) {
            guard scenePhase == .active else { return }
            await runClock()
        }
        .sheet(isPresented: $showTimeSetter) {
            TimeSetterView(model: model).glassSheet(height: 440)
        }
        .sheet(item: $legalSection) { section in
            LegalPanelView(model: legal, section: section).glassSheet(height: 560, detents: [.large])
        }
        .sheet(item: $sharedLink) { link in
            // Messages, Mail, AirDrop, Copy… — the system share sheet, with the plan's link.
            ShareSheet(url: link.url).presentationDetents([.medium, .large])
        }
        // A plan someone sent. Its one button starts a group trip from it, which is the trip
        // sheet's job, so this sheet steps aside first and the trip sheet takes its place.
        .sheet(isPresented: Binding(get: { links.openID != nil }, set: { if !$0 { links.close() } }), onDismiss: {
            if tripAfterPlanLink {
                tripAfterPlanLink = false
                showTrip = true
            }
        }) {
            ScrollView {
                PlanLinkView(
                    links: links, trips: trips, timeFormat: model.timeFormat,
                    onStartTrip: { link in
                        Task {
                            if trips.trip != nil {
                                await trips.sharePlan(title: link.title, stops: link.tripStops)
                            } else {
                                await trips.startTrip(title: link.title, stops: link.tripStops)
                            }
                        }
                        tripAfterPlanLink = true
                        links.close()
                    },
                    onDone: { links.close() }
                )
            }
            .glassSheet(height: 0, detents: [.medium, .large])
        }
        .sheet(isPresented: $showRadius) {
            RadiusSheet(model: model).glassSheet(height: 250)
        }
        // The group trip, in a sheet of its own: it scrolls, rises above the keyboard, and is
        // the same in portrait and in the landscape sidebar.
        .sheet(isPresented: $showTrip, onDismiss: {
            // Closed without signing in: "Start a group trip from this" is off.
            trips.forgetPendingPlan()
        }) {
            ScrollView {
                GroupTripView(trips: trips, onSignIn: onSignIn, onDone: { showTrip = false })
            }
            .scrollDismissesKeyboard(.interactively)
            .glassSheet(height: 0, detents: [.medium, .large])
        }
        // An invite link was opened: the next step is joining, so it is what comes up, rather
        // than a row somebody would have to notice first.
        .onChange(of: trips.joiningCode, initial: true) { _, code in
            if code != nil { showTrip = true }
        }
    }

    /// Wide enough for a sidebar beside the map, rather than a sheet over it.
    ///
    /// The question is the width actually given, not the orientation: an iPad in Split View is
    /// landscape while holding a slice narrower than a phone, and an iPad in portrait is wider
    /// than a phone held sideways. Asking about orientation gets both of those wrong.
    static func prefersSidebar(_ size: CGSize) -> Bool {
        size.width >= 700
    }

    /// A bottom sheet over a short or narrow screen eats most of it and leaves a letterbox of
    /// map. Given the width, the same content becomes a left sidebar instead — the shape the
    /// desktop web console already uses, for the same reason: the map is the thing, and it
    /// wants the width.
    private func mainLayers(safe: EdgeInsets, size: CGSize, topInset: CGFloat) -> some View {
        Self.prefersSidebar(size)
            ? AnyView(sidebarLayers(safe: safe, size: size))
            : AnyView(portraitLayers(safe: safe, size: size, topInset: topInset))
    }

    /// The row of controls is built for a portrait phone's width. Anything narrower and the
    /// units truncate, "Change" wraps and the radius chip stacks into "1.2 m i".
    private func sidebarWidth(safe: EdgeInsets, size: CGSize) -> CGFloat {
        // Never less than a portrait phone's width, or the controls row squeezes; never so much
        // of an iPad that the map becomes the smaller half.
        min(460, max(400, size.width * 0.38)) + safe.leading
    }

    private func sidebarLayers(safe: EdgeInsets, size: CGSize) -> some View {
        HStack(spacing: 0) {
            // Wide enough for the planner's rows, narrow enough to leave the map usable; the
            // notch side gets its inset so the panel never sits under the sensor housing.
            ScrollView {
                VStack(spacing: 0) {
                    TopControls(model: model, onChangeTime: { showTimeSetter = true }, isTripMember: trips.isMember)
                        .onPreferenceChange(UnitsInTopRowKey.self) { unitsInTopRow = $0 }

                    SheetContent(
                        model: model,
                        showsUnits: !unitsInTopRow,
                        onChangeRadius: { showRadius = true },
                        legal: legal,
                        trips: trips,
                        onOpenTrip: { showTrip = true },
                        onOpenLegal: { legalSection = $0 },
                        onSharePlan: {
                            Task {
                                if let url = await model.sharePlanLink() { sharedLink = SharedLink(url: url) }
                            }
                        }
                    )
                }
                // The panel runs under the sensor housing and the status bar so no strip of map
                // shows along either edge; the content is inset instead. On an iPad in portrait
                // the status bar is real estate the first row was sitting underneath.
                .padding(.leading, safe.leading)
                .padding(.top, safe.top + 10)
                .padding(.bottom, safe.bottom)
            }
            // The row of controls is built for a portrait phone's width. Anything narrower and
            // the units truncate, "Change" wraps and the radius chip stacks into "1.2 m i", so
            // the sidebar carries that width plus whatever the notch takes.
            .frame(width: sidebarWidth(safe: safe, size: size))
            // The same glass as the portrait sheet. A tint alone let the map's street labels
            // read straight through the panel; the material is what blurs them out.
            .glass(Rectangle(), tintOpacity: 0.88)
            .overlay(alignment: .trailing) { Rectangle().fill(Theme.hairline()).frame(width: 1) }
            .ignoresSafeArea(edges: [.leading, .top, .bottom])
            .ignoresSafeArea(.keyboard)

            ZStack(alignment: .bottomTrailing) {
                Color.clear
                if model.camera.hasPannedAway {
                    RecenterButton { model.recenterMap() }
                        .padding(.trailing, 16)
                        .padding(.bottom, 16)
                        .transition(.opacity.combined(with: .scale(scale: 0.85)))
                }
            }
        }
        .animation(.easeOut(duration: 0.2), value: model.camera.hasPannedAway)
    }

    private func portraitLayers(safe: EdgeInsets, size: CGSize, topInset: CGFloat) -> some View {
        ZStack {
            VStack(spacing: 0) {
                TopControls(model: model, onChangeTime: { showTimeSetter = true }, isTripMember: trips.isMember)
                    .background(
                        GeometryReader { controls in
                            Color.clear.preference(key: HeightKey.self, value: controls.size.height)
                        }
                    )
                Spacer(minLength: 0)
            }
            .padding(.top, 6)
            .onPreferenceChange(HeightKey.self) { topControlsHeight = $0 }
            .onPreferenceChange(UnitsInTopRowKey.self) { unitsInTopRow = $0 }

            VStack(spacing: 0) {
                Spacer(minLength: 0)
                BottomSheet(
                    model: model,
                    maxHeight: max(200, size.height - topControlsHeight - 24),
                    bottomSafeArea: safe.bottom,
                    showsUnits: !unitsInTopRow,
                    onChangeRadius: { showRadius = true },
                    legal: legal,
                    trips: trips,
                    onOpenTrip: { showTrip = true },
                    onOpenLegal: { legalSection = $0 },
                    onSharePlan: {
                        Task {
                            if let url = await model.sharePlanLink() { sharedLink = SharedLink(url: url) }
                        }
                    }
                )
            }
            .ignoresSafeArea(.container, edges: .bottom)
            .ignoresSafeArea(.keyboard)

            // Appears once the user has panned away; returns to their position.
            if model.camera.hasPannedAway {
                RecenterButton { model.recenterMap() }
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .bottomTrailing)
                    .padding(.trailing, 16)
                    .padding(.bottom, min(CGFloat(model.sheetHeight), size.height * 0.6) + 12)
                    .ignoresSafeArea(.keyboard)
                    .transition(.opacity.combined(with: .scale(scale: 0.85)))
            }
        }
        .animation(.easeOut(duration: 0.2), value: model.camera.hasPannedAway)
        .animation(reduceMotion ? nil : Theme.Motion.sheet, value: model.sheetHeight)
    }

    /// Keeps the device clock current, waking on each minute boundary while active.
    private func runClock() async {
        while !Task.isCancelled {
            let now = Date()
            await model.tick(WallClock(date: now))
            let seconds = 60 - Calendar.current.component(.second, from: now)
            try? await Task.sleep(for: .seconds(max(1, seconds)))
        }
    }
}

private struct SharedLink: Identifiable {
    let url: URL
    var id: URL { url }
}

/// UIActivityViewController for a plan's link (Messages, Mail, AirDrop, Copy…).
#if canImport(UIKit)
private struct ShareSheet: UIViewControllerRepresentable {
    let url: URL

    func makeUIViewController(context: Context) -> UIActivityViewController {
        UIActivityViewController(activityItems: [url], applicationActivities: nil)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}
#else
// macOS type-check only (scripts/typecheck-app.sh); the app ships the UIKit version above.
private struct ShareSheet: View {
    let url: URL
    var body: some View { ShareLink(item: url) { Text("Share \(url.lastPathComponent)") } }
}
#endif

private struct HeightKey: PreferenceKey {
    static let defaultValue: CGFloat = 0
    static func reduce(value: inout CGFloat, nextValue: () -> CGFloat) {
        value = max(value, nextValue())
    }
}

private extension View {
    /// System sheet dressed as a Nocturne glass panel.
    func glassSheet(height: CGFloat, detents: Set<PresentationDetent>? = nil) -> some View {
        self
            .presentationDetents(detents ?? [.height(height)])
            .presentationDragIndicator(.visible)
            .presentationCornerRadius(Theme.Radius.sheet)
            .presentationBackground {
                ZStack {
                    Rectangle().fill(.ultraThinMaterial)
                    Theme.glassTint.opacity(0.72)
                }
            }
            .preferredColorScheme(.dark)
    }
}
