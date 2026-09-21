import OdysseyKit
import SwiftUI

/// The mobile glass sheet. Heights come from the model (idle 150 · thinking 170 · results 320 ·
/// +selected 440 · full 640) and animate on the design's `.35s cubic-bezier(.2,.8,.2,1)`.
struct BottomSheet: View {
    @Bindable var model: PlannerModel
    /// Tallest the sheet may get on this device (space below the top controls).
    let maxHeight: CGFloat
    let bottomSafeArea: CGFloat
    /// True when the unit control did not fit in the top pill row.
    let showsUnits: Bool
    let onChangeRadius: () -> Void

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @GestureState private var drag: CGFloat = 0

    private var height: CGFloat {
        let target = min(CGFloat(model.sheetHeight), maxHeight)
        // Follow the finger a little, with resistance; the detent decides on release.
        return max(120, min(maxHeight, target - drag * 0.6))
    }

    var body: some View {
        VStack(spacing: 0) {
            handle

            Group {
                switch model.phase {
                case .idle:
                    IdleSheetContent(model: model, showsUnits: showsUnits, onChangeRadius: onChangeRadius)
                case .thinking:
                    ThinkingSheetContent(steps: model.steps)
                case .results:
                    ResultsSheetContent(model: model, showsUnits: showsUnits)
                case .needsLocation, .locating:
                    EmptyView()
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        }
        .padding(.bottom, bottomSafeArea)
        .frame(height: height + bottomSafeArea, alignment: .top)
        .overlay(alignment: .top) { AccentHairline() }
        .glass(SheetShape())
        .animation(reduceMotion ? .easeOut(duration: 0.2) : Theme.Motion.sheet, value: model.sheetHeight)
        .animation(reduceMotion ? nil : Theme.Motion.sheet, value: drag == 0)
    }

    private var handle: some View {
        Capsule()
            .fill(Theme.mutedDeep)
            .frame(width: 36, height: 4)
            .padding(.top, 12)
            .padding(.bottom, 6)
            .frame(maxWidth: .infinity, minHeight: Theme.hitTarget, alignment: .top)
            .contentShape(Rectangle())
            .onTapGesture { model.toggleSheet() }
            .gesture(
                DragGesture(minimumDistance: 8)
                    .updating($drag) { value, state, _ in
                        if model.hasResults { state = value.translation.height }
                    }
                    .onEnded { value in
                        if value.translation.height < -40 { model.setSheet(.full) }
                        if value.translation.height > 40 { model.setSheet(.half) }
                    }
            )
            .padding(.bottom, -22) // the 44pt hit area overlaps the content instead of pushing it
            .accessibilityElement()
            .accessibilityLabel("Results sheet")
            .accessibilityValue(model.sheet == .full ? "Expanded" : "Half height")
            .accessibilityHint("Toggles between half and full height")
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { model.toggleSheet() }
    }
}

// MARK: - Idle (State C)

private struct IdleSheetContent: View {
    let model: PlannerModel
    let showsUnits: Bool
    let onChangeRadius: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack(spacing: 8) {
                if showsUnits {
                    UnitControl(model: model)
                } else {
                    Text("Located").odyMono(Theme.accent)
                }
                // The town / city — never the raw coordinates the pill may be showing.
                Text(model.location?.placeName ?? "")
                    .odyFont(13, .medium)
                    .foregroundStyle(Theme.text)
                    .lineLimit(1)
                Spacer(minLength: 4)
                TravelModeControl(model: model, showsLabels: false)
                RadiusChip(radius: model.radius, action: onChangeRadius)
                Button("Change") { model.changeLocation() }
                    .buttonStyle(GhostButtonStyle())
                    .frame(minHeight: Theme.hitTarget)
            }

            if let error = model.searchError {
                Text(error)
                    .odyFont(13)
                    .lineSpacing(3)
                    .foregroundStyle(Theme.warning)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                Text("Tell me what you feel like doing and I’ll show what’s open around you today. Not where you actually are (VPN)? Tap Change.")
                    .odyFont(13)
                    .lineSpacing(3)
                    .foregroundStyle(Theme.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 20)
    }
}

// MARK: - Thinking (State D)

private struct ThinkingSheetContent: View {
    let steps: [PlannerStep]

    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            ForEach(steps) { step in
                HStack(spacing: 10) {
                    Circle()
                        .strokeBorder(step.isActive ? Theme.accent : Theme.mutedDeep, lineWidth: 1)
                        .frame(width: 14, height: 14)
                        .overlay(Circle().fill(step.isActive ? Theme.accent : Theme.mutedDeep).frame(width: 4, height: 4))
                        .shadow(color: step.isActive ? Theme.accent(0.6) : .clear, radius: 4)
                    Text(step.text)
                        .odyFont(12.5)
                        .foregroundStyle(Theme.textTertiary)
                        .lineLimit(1)
                }
                .fadeUp(index: step.id)
            }
            ShimmerBar().padding(.top, 2)
        }
        .padding(.horizontal, 20)
        .padding(.top, 6)
        .padding(.bottom, 16)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Planning. \(steps.map(\.text).joined(separator: ". "))")
    }
}

// MARK: - Results (State E)

private struct ResultsSheetContent: View {
    let model: PlannerModel
    let showsUnits: Bool

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: 8) {
                if showsUnits {
                    UnitControl(model: model)
                }
                TravelModeControl(model: model, showsLabels: !showsUnits)
                Text(model.result?.intent.label ?? "").odyMono(Theme.accent).lineLimit(1)
                Button {
                    model.changeLocation()
                } label: {
                    Text("\(model.location?.placeName ?? "") ✎").odyMono(Theme.textTertiary).lineLimit(1)
                }
                .buttonStyle(.plain)
                .frame(minHeight: Theme.hitTarget)
                .accessibilityLabel("Change location, currently \(model.location?.placeName ?? "")")

                Spacer(minLength: 4)
                Button("New request") { model.newRequest() }
                    .buttonStyle(GhostButtonStyle())
                    .frame(minHeight: Theme.hitTarget)
            }
            .padding(.horizontal, 20)
            .padding(.top, -4)

            if let selected = model.selectedVenue {
                VenueDetailCard(model: model, item: selected, nowMarker: model.nowMarker)
                    .padding(.horizontal, 12)
                    .padding(.bottom, 10)
                    .id(selected.id)
                    .fadeUp()
            }

            ScrollView {
                LazyVStack(spacing: 4) {
                    if model.sheet == .full || model.venues.isEmpty, let summary = model.result?.summary, !summary.isEmpty {
                        Text(summary)
                            .odyFont(13.5)
                            .lineSpacing(3.5)
                            .foregroundStyle(Theme.textSecondary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(.horizontal, 12)
                            .padding(.bottom, 8)
                    }
                    ForEach(Array(model.venues.enumerated()), id: \.element.id) { index, item in
                        VenueRow(item: item) { model.toggleSelection(item.id) }
                            .fadeUp(index: index)
                    }
                }
                .padding(.horizontal, 8)
                .padding(.bottom, 24)
            }
            .scrollIndicators(.hidden)
        }
    }
}
