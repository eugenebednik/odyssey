import OdysseyKit
import SwiftUI

/// The one window: a day somebody sent, a group trip, or the three steps, in this order; the sheets
/// over them; and the texts about Odyssey over everything.
struct RootView: View {
    let app: AppModel
    let legal: LegalModel
    let signIn: SignInFlow

    @State private var window = WindowFrame()
    @State private var presses = PressGuard()
    @State private var page: InfoPage?
    /// What a sheet showed stays on it while it slides away.
    @State private var lastSheet = Sheet.menu

    private var planner: PlannerModel { app.planner }

    var body: some View {
        ZStack {
            Ground()
            // Until it is known whether there is a day to come back to, nothing: the first question
            // would flash up.
            if planner.ready, window.size != .zero {
                screen
                    .accessibilityHidden(page != nil)
                    // The keyboard of a sheet is not a reason for what lies under it to move.
                    .ignoresSafeArea(planner.sheet == nil ? [] : .keyboard, edges: .bottom)
            }
            if let page {
                LegalPanelView(content: legal.content, page: page) { self.page = nil }
                    .transition(.move(edge: .trailing))
                    .task { await legal.refreshOnce() }
            }
        }
        .background { measure }
        .overlay(alignment: .leading) { edgeSwipe }
        .background { escapeKey }
        .animation(.easeOut(duration: 0.22), value: page)
        .environment(\.windowFrame, window)
        .environment(\.presses, presses)
        .environment(\.legalTexts, legal)
        .environment(\.openPage) { page in
            planner.closeSheet()
            self.page = page
        }
        .sheet(isPresented: Binding(get: { planner.sheet != nil }, set: { if !$0 { planner.closeSheet() } })) {
            ChoiceSheets(app: app, signIn: signIn, sheet: planner.sheet ?? lastSheet)
                .environment(\.windowFrame, window)
                .environment(\.legalTexts, legal)
                .environment(\.openPage) { page in
                    planner.closeSheet()
                    self.page = page
                }
                .preferredColorScheme(.dark)
                .tint(Theme.accentTextStrong)
        }
        .onChange(of: planner.sheet) { _, sheet in
            if let sheet { lastSheet = sheet }
        }
        // Ready, but the sheet it was asked for on is closed: they have thought better of it.
        .onChange(of: planner.handOver) { _, made in
            if made != nil, planner.sheet != .share { planner.handedOver(sent: false) }
        }
        .onChange(of: planner.announcement) { _, text in
            if !text.isEmpty { AccessibilityNotification.Announcement(text).post() }
        }
        // A link leads somewhere of its own, whatever was being read.
        .onChange(of: app.links.openID) { _, id in if id != nil { page = nil } }
        .onChange(of: app.trips.viewing) { _, viewing in if viewing { page = nil } }
        .accessibilityAction(.escape) {
            if page != nil { page = nil } else { app.back() }
        }
    }

    @ViewBuilder
    private var screen: some View {
        if app.links.openID != nil {
            PlanLinkView(app: app)
        } else if app.trips.viewing {
            TripPage(app: app)
        } else {
            PlannerPage(app: app)
        }
    }

    /// The size of the whole window, also under the keyboard: a phone does not lie on its side
    /// because somebody types.
    private var measure: some View {
        ZStack {
            Color.clear
                .onGeometryChange(for: CGSize.self) { $0.size } action: { window.size = $0 }
                .ignoresSafeArea()
            Color.clear
                .onGeometryChange(for: EdgeInsets.self) { $0.safeAreaInsets } action: { window.insets = $0 }
                .ignoresSafeArea(.keyboard)
        }
        .accessibilityHidden(true)
    }

    /// Back, the way it is everywhere on an iPhone.
    @ViewBuilder
    private var edgeSwipe: some View {
        if page != nil || app.canGoBack {
            Color.clear
                .frame(width: 14)
                .contentShape(Rectangle())
                .gesture(DragGesture(minimumDistance: 16, coordinateSpace: .global).onEnded { drag in
                    guard drag.translation.width > 60, abs(drag.translation.height) < drag.translation.width else { return }
                    if page != nil { page = nil } else { app.back() }
                })
                .ignoresSafeArea()
                .accessibilityHidden(true)
        }
    }

    /// With a keyboard: closes the open row or stop. A sheet of the system closes by itself.
    private var escapeKey: some View {
        Button("Close") {
            if page != nil { page = nil } else { planner.escape() }
        }
        .keyboardShortcut(.escape, modifiers: [])
        .opacity(0)
        .accessibilityHidden(true)
    }
}

/// Before a place is known there is no map, only this.
private struct Ground: View {
    var body: some View {
        Canvas { context, size in
            var dots = Path()
            for x in stride(from: 13.0, through: size.width, by: 26) {
                for y in stride(from: 13.0, through: size.height, by: 26) { dots.addEllipse(in: CGRect(x: x, y: y, width: 1.6, height: 1.6)) }
            }
            context.fill(dots, with: .color(.white.opacity(0.05)))
        }
        .background {
            GeometryReader { proxy in
                RadialGradient(colors: [Theme.accent(0.13), .clear], center: .top, startRadius: 0, endRadius: max(proxy.size.width, proxy.size.height * 0.6))
            }
        }
        .background(Theme.canvasDeep)
        .ignoresSafeArea()
        .accessibilityHidden(true)
    }
}

/// One of the four texts about Odyssey.
enum InfoPage: String, CaseIterable, Identifiable {
    case about, privacy, cookies, terms

    var id: String { rawValue }

    var title: String {
        switch self {
        case .about: "How it works"
        case .privacy: "Privacy"
        case .cookies: "Cookies"
        case .terms: "Terms"
        }
    }
}

private struct LegalTextsKey: EnvironmentKey {
    static let defaultValue: LegalModel? = nil
}

private struct OpenPageKey: EnvironmentKey {
    static let defaultValue: @MainActor (InfoPage) -> Void = { _ in }
}

extension EnvironmentValues {
    /// For what a sheet shows of them itself: leaving it would lose what was typed there.
    var legalTexts: LegalModel? {
        get { self[LegalTextsKey.self] }
        set { self[LegalTextsKey.self] = newValue }
    }
    var openPage: @MainActor (InfoPage) -> Void {
        get { self[OpenPageKey.self] }
        set { self[OpenPageKey.self] = newValue }
    }
}
