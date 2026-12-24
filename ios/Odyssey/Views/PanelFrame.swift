import OdysseyKit
import SwiftUI

/// How far the sheet of a phone is pulled up.
enum PanelSize { case map, half, full }

enum PanelShape {
    /// Over the map, at one of three heights.
    case sheet
    /// The same, but only as high as what is in it.
    case content
    /// As high as what is in it, under the bar at the top.
    case card
    /// A page without a map.
    case middle
}

/// The frame of every page: the bar at the top, the panel with the next action at its foot, and the
/// map behind them. On an upright phone the panel is a sheet at the bottom or a card under the bar;
/// from 700 points on it is a column on the left. It is one tree of views for all of them, so that
/// turning the phone loses nothing. What has to be the same everywhere is here: one message, where
/// VoiceOver goes after a step, which part of the map is free, and where a list was left.
struct PanelFrame<Top: View, Content: View, Bar: View>: View {
    /// Above the bar; nil when there is nothing to say on this page.
    let message: Message?
    let shape: PanelShape
    var scene: MapScene?
    let camera: MapCameraModel
    /// The step on screen. A new one starts at the usual height, with the focus on its heading.
    let step: String
    /// Of a phone's height, and of one that is not higher than 700 points.
    var share: (tall: CGFloat, short: CGFloat) = (0.67, 0.69)
    @Binding var size: PanelSize
    /// The row, stop or person that is open: it is brought into view.
    var open: String?
    var hasBar = true
    /// What comes of it is another day, and that is read from its top.
    var isWorking = false
    var onPress: (String) -> Void = { _ in }
    @ViewBuilder let top: Top
    @ViewBuilder let content: Content
    @ViewBuilder let bar: Bar

    @Environment(\.windowFrame) private var window
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.accessibilityVoiceOverEnabled) private var voiceOver
    @AccessibilityFocusState private var focus: FocusTarget?
    @State private var covers = PanelCovers()
    @State private var memory = ScrollMemory()
    @State private var free: MapPadding?
    @State private var contentHeight: CGFloat = 0
    @State private var topHeight: CGFloat = 52
    /// While a finger holds the sheet.
    @State private var held: CGFloat?
    @State private var atTop = true
    @State private var restored: CGFloat = 0

    private var upright: Bool { !window.wide }
    private var isSheet: Bool { upright && shape == .sheet }
    /// At the bottom of an upright phone, wall to wall.
    private var isLow: Bool { upright && (shape == .sheet || shape == .content) }
    private var fits: Bool { shape != .sheet }
    private var gap: CGFloat { window.sideways ? 6 : 8 }
    /// Twice the usual text needs all of the height; the map is behind the handle then.
    private var resting: PanelSize { typeSize.fillsScreen ? .full : .half }

    var body: some View {
        ZStack(alignment: .topLeading) {
            if let scene, let free {
                MapCanvas(scene: scene, camera: camera, free: free, names: window.showsNames, onPress: onPress)
                    .ignoresSafeArea()
                    .accessibilitySortPriority(-1)
            }
            column
        }
        .background { FreeAreaWatch(covers: covers, window: window.size, isHeld: held != nil, free: $free) }
        .onChange(of: scene, initial: true) { camera.show(scene) }
        .onChange(of: free) { camera.freeAreaChanged() }
        .onAppear { size = resting }
        .onChange(of: typeSize.fillsScreen) { size = resting }
        .focusBinding($focus)
    }

    // MARK: The column

    private var column: some View {
        VStack(spacing: gap) {
            top
                .dynamicTypeSize(...barLimit)
                .frame(maxWidth: shape == .middle && !upright ? 440 : .infinity)
                .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: {
                    covers.top = $0
                    topHeight = $0.height
                }
                .padding(.horizontal, isLow ? 10 : 0)
                .zIndex(1)
            if isLow { Spacer(minLength: 0) }
            panel
                .layoutPriority(1)
        }
        .frame(maxWidth: columnWidth)
        .padding(edges)
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: upright ? .top : shape == .middle ? .center : .topLeading)
    }

    /// On a phone on its side the bars must leave room for what is between them.
    private var barLimit: DynamicTypeSize { window.sideways ? .accessibility2 : .accessibility5 }

    private var columnWidth: CGFloat {
        if upright { return .infinity }
        if shape == .middle { return window.sideways ? 640 : 520 }
        return window.columnWidth
    }

    private var edges: EdgeInsets {
        if upright { return EdgeInsets(top: window.insets.top > 24 ? 0 : 8, leading: isLow ? 0 : 10, bottom: 0, trailing: isLow ? 0 : 10) }
        let side: CGFloat = window.sideways ? 8 : 20
        // Beside the camera of a phone on its side there is room enough already.
        return EdgeInsets(top: side, leading: window.insets.leading > 0 ? 0 : side, bottom: window.insets.bottom > 0 ? 0 : side, trailing: side)
    }

    private var panel: some View {
        PanelHeight(most: maxHeight, fits: fits) { filled }
            .animation(reduceMotion || held != nil ? nil : Theme.Motion.sheet, value: size)
    }

    private var filled: some View {
        VStack(spacing: 0) {
            if isSheet {
                SheetHandle(size: $size, height: height(of: size), held: $held, heights: (height(of: .map), height(of: .half), height(of: .full)), resting: resting)
            }
            scroll
                .frame(maxHeight: fits ? contentHeight + 8 : .infinity)
                // A list that reaches the end of the screen is drawn on beyond it: good for a sheet, but a card has an edge there.
                .clipShape(Rectangle().inset(by: isLow ? -100 : 0))
            // All of its words first; the list has what is left.
            if hasBar || message != nil { foot.dynamicTypeSize(...barLimit).fixedSize(horizontal: false, vertical: true) }
        }
        .odyPanel(shape(radius: isLow ? Theme.Radius.sheet : window.sideways ? 14 : Theme.Radius.card), reaches: isLow ? .bottom : [])
        .overlay(alignment: .top) { AccentHairline().padding(.horizontal, 18) }
        .onGeometryChange(for: CGRect.self) { $0.frame(in: .global) } action: { covers.panel = $0 }
    }

    private func shape(radius: CGFloat) -> UnevenRoundedRectangle {
        UnevenRoundedRectangle(
            topLeadingRadius: radius, bottomLeadingRadius: isLow ? 0 : radius, bottomTrailingRadius: isLow ? 0 : radius, topTrailingRadius: radius, style: .continuous
        )
    }

    /// Less what lies under the sheet's content at the bottom of the screen: its background runs on there.
    private func height(of size: PanelSize) -> CGFloat {
        let all = window.size.height, below = window.insets.bottom
        let full = all - window.insets.top - topHeight - gap - below - (window.insets.top > 24 ? 0 : 8)
        switch size {
        case .map: return min(230, all * 0.34) - below
        case .half: return min(full, all * (window.short ? share.short : share.tall) - below)
        case .full: return full
        }
    }

    private var maxHeight: CGFloat {
        guard isLow else { return PanelHeight.all }
        if shape == .content { return typeSize.fillsScreen ? PanelHeight.all : window.size.height * 0.75 - window.insets.bottom }
        return held ?? height(of: size)
    }

    // MARK: What is scrolled

    private var padding: EdgeInsets {
        if isLow { return EdgeInsets(top: shape == .sheet ? 4 : 16, leading: 16, bottom: 6, trailing: 16) }
        if upright { return EdgeInsets(top: 16, leading: 16, bottom: 8, trailing: 16) }
        if shape == .middle { return window.sideways ? EdgeInsets(top: 12, leading: 20, bottom: 4, trailing: 20) : EdgeInsets(top: 28, leading: 30, bottom: 20, trailing: 30) }
        return window.sideways ? EdgeInsets(top: 9, leading: 14, bottom: 2, trailing: 14) : EdgeInsets(top: 16, leading: 18, bottom: 6, trailing: 18)
    }

    /// At half height the first pull on the list takes the sheet along, and the list scrolls after that.
    private var pullsFirst: Bool { isSheet && size != .full && !voiceOver }

    private var scroll: some View {
        ScrollViewReader { reader in
            ScrollView {
                content
                    .id(ScrollMemory.top)
                    .environment(\.scrollMemory, memory)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding(padding)
                    .overlay(alignment: .top) {
                        // As far down as the list was: the way back to there.
                        VStack(spacing: 0) {
                            Color.clear.frame(height: max(0, restored))
                            Color.clear.frame(height: 1).id(ScrollMemory.place)
                        }
                        .accessibilityHidden(true)
                        .allowsHitTesting(false)
                    }
                    .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { contentHeight = $0 }
                    .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named(ScrollMemory.space)).minY } action: {
                        memory.moved(to: -$0)
                        if atTop != ($0 > -1) { atTop.toggle() }
                    }
            }
            // Kept clear below what is brought into view, too.
            .contentMargins(.bottom, 8, for: .scrollContent)
            .coordinateSpace(.named(ScrollMemory.space))
            .scrollBounceBehavior(.basedOnSize)
            .scrollDisabled(pullsFirst)
            .scrollDismissesKeyboard(.interactively)
            .highPriorityGesture(pull, including: pullsFirst ? .all : .subviews)
            .simultaneousGesture(drop, including: isSheet && size == .full && atTop ? .all : .subviews)
            .onChange(of: step) { before, now in
                memory.offsets[before] = memory.offset
                restored = memory.offsets[now] ?? 0
                size = resting
                held = nil
                Task { reader.scrollTo(ScrollMemory.place, anchor: .top) }
                look(at: .heading)
            }
            .onChange(of: isWorking) { if !isWorking { reader.scrollTo(ScrollMemory.top, anchor: .top) } }
            .onChange(of: open) { before, now in
                guard let id = now ?? before else { return }
                look(at: .item(id))
                guard let now else { return }
                if size == .map { size = .half }
                bring(now, into: reader)
            }
            .onChange(of: window.wide) {
                let row = open ?? memory.top
                Task {
                    try? await Task.sleep(for: .milliseconds(80))
                    if let row { reader.scrollTo(ScrollMemory.row(row), anchor: open == nil ? .top : nil) }
                }
            }
            .onChange(of: message?.id) {
                // Undo and "Try again" lead back to the stop they are about.
                guard let stop = memory.stopID else {
                    // The message takes room at the bottom, and the open stop it is about may stand there.
                    if let open, message?.stopID == open { bring(open, into: reader) }
                    return
                }
                memory.stopID = nil
                look(at: .item(stop))
                bring(stop, into: reader)
            }
        }
    }

    private func bring(_ id: String, into reader: ScrollViewProxy) {
        Task {
            // Once it has its new height.
            try? await Task.sleep(for: .milliseconds(40))
            withAnimation(reduceMotion ? nil : Theme.Motion.sheet) { reader.scrollTo(ScrollMemory.row(id)) }
        }
    }

    private func look(at target: FocusTarget) {
        guard voiceOver else { return }
        Task {
            try? await Task.sleep(for: .milliseconds(350))
            focus = target
        }
    }

    private var pull: some Gesture {
        DragGesture(minimumDistance: 8, coordinateSpace: .global)
            .onChanged { held = clamp(height(of: size) - $0.translation.height) }
            .onEnded { settle(height(of: size) - $0.predictedEndTranslation.height) }
    }

    /// Pulled down at the top of the list, it comes down again.
    private var drop: some Gesture {
        DragGesture(minimumDistance: 20, coordinateSpace: .global)
            .onEnded { if $0.translation.height > 90, abs($0.translation.width) < 80 { size = resting == .full ? .map : .half } }
    }

    private func clamp(_ next: CGFloat) -> CGFloat { min(height(of: .full), max(height(of: .map), next)) }

    private func settle(_ end: CGFloat) {
        let choices: [PanelSize] = typeSize.fillsScreen ? [.map, .full] : [.map, .half, .full]
        let next = choices.min { abs(height(of: $0) - end) < abs(height(of: $1) - end) } ?? .half
        withAnimation(reduceMotion ? nil : Theme.Motion.sheet) {
            held = nil
            size = next
        }
    }

    // MARK: The foot

    private var foot: some View {
        VStack(spacing: 9) {
            if let message { MessageStrip(message: message) { memory.stopID = message.stopID } }
            if hasBar { bar }
        }
        .padding(window.sideways ? EdgeInsets(top: 7, leading: 10, bottom: 8, trailing: 10) : EdgeInsets(top: 10, leading: 14, bottom: isLow && window.insets.bottom > 0 ? 2 : 12, trailing: 14))
        .overlay(alignment: .top) { Divider1() }
    }
}

/// As high as `most`, or only as what is in it when that is less. A frame with a `maxHeight` would
/// always take all of it.
private struct PanelHeight: Layout {
    /// Instead of infinity, which cannot be animated to.
    static let all: CGFloat = 100_000

    var most: CGFloat
    let fits: Bool

    var animatableData: CGFloat {
        get { most }
        set { most = newValue }
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let size = ProposedViewSize(width: proposal.width, height: min(proposal.height ?? most, most))
        let needed = subviews.first?.sizeThatFits(size) ?? .zero
        return fits ? needed : CGSize(width: needed.width, height: size.height ?? needed.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        subviews.first?.place(at: bounds.origin, proposal: ProposedViewSize(bounds.size))
    }
}

/// Pulled with the finger, or tapped: half, and all of the height.
private struct SheetHandle: View {
    @Binding var size: PanelSize
    let height: CGFloat
    @Binding var held: CGFloat?
    let heights: (map: CGFloat, half: CGFloat, full: CGFloat)
    let resting: PanelSize

    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        Capsule()
            .fill(Theme.muted.opacity(0.75))
            .frame(width: 40, height: 4)
            .frame(maxWidth: .infinity, minHeight: 26)
            // The finger may land above the edge too: there is only map there.
            .padding(.top, 18)
            .contentShape(Rectangle())
            .onTapGesture { move(to: next) }
            .gesture(
                DragGesture(minimumDistance: 4, coordinateSpace: .global)
                    .onChanged { held = min(heights.full, max(heights.map, height - $0.translation.height)) }
                    .onEnded { drag in
                        let end = height - drag.predictedEndTranslation.height
                        let choices: [(PanelSize, CGFloat)] = resting == .full
                            ? [(.map, heights.map), (.full, heights.full)] : [(.map, heights.map), (.half, heights.half), (.full, heights.full)]
                        let to = choices.min { abs($0.1 - end) < abs($1.1 - end) }?.0 ?? resting
                        withAnimation(reduceMotion ? nil : Theme.Motion.sheet) {
                            held = nil
                            size = to
                        }
                    }
            )
            .padding(.top, -18)
            .accessibilityElement()
            .accessibilityLabel(size == .full ? "Show more of the map" : "Show more of the list")
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { move(to: next) }
    }

    private var next: PanelSize {
        if size == .full { return resting == .full ? .map : .half }
        return size == .map ? resting : .full
    }

    private func move(to next: PanelSize) {
        withAnimation(reduceMotion ? nil : Theme.Motion.sheet) { size = next }
    }
}

// MARK: - The free part of the map

/// Where the panels are, in points of the window.
@MainActor
@Observable
final class PanelCovers {
    var top = CGRect.null
    var panel = CGRect.null
}

/// Works out what the panels leave of the map, once they stand still: a map that follows every step
/// of a moving sheet is busy for nothing.
private struct FreeAreaWatch: View {
    private struct Seen: Equatable {
        var window: CGSize
        var top: CGRect
        var panel: CGRect
        var isHeld: Bool
    }

    /// With less than this left there is no map to speak of. It stays as it was, for when it is back.
    private static let least: Double = 90

    let covers: PanelCovers
    let window: CGSize
    let isHeld: Bool
    @Binding var free: MapPadding?

    var body: some View {
        let seen = Seen(window: window, top: covers.top, panel: covers.panel, isHeld: isHeld)
        Color.clear.task(id: seen) {
            guard !seen.isHeld, !seen.panel.isNull else { return }
            if free != nil {
                try? await Task.sleep(for: .milliseconds(80))
                if Task.isCancelled { return }
            }
            let map = CGRect(origin: .zero, size: window)
            let next = MapPadding.freeArea(of: map, covers: [seen.top, seen.panel].map { $0.intersection(map) }, margin: 0)
            if free != nil, window.height - next.top - next.bottom < Self.least { return }
            if next != free { free = next }
        }
    }
}

// MARK: - Where a list was

/// Each list is where it was left when it is on screen again, and what was at the top is at the top
/// after the phone was turned.
@MainActor
final class ScrollMemory {
    nonisolated static let space = "panel"
    nonisolated static let place = "odyssey.place"
    nonisolated static let top = "odyssey.top"
    /// Not the bare id: in a list that has already given it to the line above the row as well.
    nonisolated static func row(_ id: String) -> String { "row \(id)" }

    var offsets: [String: CGFloat] = [:]
    private(set) var offset: CGFloat = 0
    private(set) var top: String?
    fileprivate var rows: [String: CGFloat] = [:]
    /// The stop a message with Undo was about.
    var stopID: String?
    private var resting: Task<Void, Never>?

    func moved(to next: CGFloat) {
        offset = next
        resting?.cancel()
        resting = Task {
            try? await Task.sleep(for: .milliseconds(120))
            if Task.isCancelled { return }
            top = offset < 8 ? nil : rows.filter { $0.value <= 8 }.max { $0.value < $1.value }?.key
        }
    }
}

private struct ScrollMemoryKey: EnvironmentKey {
    static let defaultValue: ScrollMemory? = nil
}

extension EnvironmentValues {
    fileprivate(set) var scrollMemory: ScrollMemory? {
        get { self[ScrollMemoryKey.self] }
        set { self[ScrollMemoryKey.self] = newValue }
    }
}

private struct ScrollRow: ViewModifier {
    let id: String
    @Environment(\.scrollMemory) private var memory

    func body(content: Content) -> some View {
        content
            .id(ScrollMemory.row(id))
            .onGeometryChange(for: CGFloat.self) { $0.frame(in: .named(ScrollMemory.space)).minY } action: { memory?.rows[id] = $0 }
            .onDisappear { memory?.rows[id] = nil }
    }
}

extension View {
    /// A row or a stop that can be brought into view by its id.
    func scrollRow(_ id: String) -> some View { modifier(ScrollRow(id: id)) }
}
