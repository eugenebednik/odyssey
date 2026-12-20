import OdysseyKit
import SwiftUI

/// Whatever the sheet is showing for the current phase.
///
/// Shared by the portrait sheet and the landscape sidebar: two layouts, one body, so a change
/// to the planner never lands in one orientation and not the other.
struct SheetContent: View {
    @Bindable var model: PlannerModel
    let showsUnits: Bool
    let onChangeRadius: () -> Void
    let legal: LegalModel
    let trips: TripModel
    let onOpenTrip: () -> Void
    let onOpenLegal: (LegalPanelSection) -> Void
    let onExportPlan: () -> Void

    var body: some View {
        // On somebody else's trip the planner is not yours to use: no prompt, no results, no
        // "Plan my day". What replaces it is where to go and how long it takes *you*.
        if trips.isMember, model.phase != .needsLocation, model.phase != .locating {
            MemberTripView(model: model, trips: trips, onOpenTrip: onOpenTrip)
        } else {
            switch model.phase {
            case .idle:
                IdleSheetContent(model: model, showsUnits: showsUnits, onChangeRadius: onChangeRadius, legal: legal, trips: trips, onOpenTrip: onOpenTrip, onOpenLegal: onOpenLegal)
            case .thinking, .planning:
                ThinkingSheetContent(steps: model.steps)
            case .results:
                ResultsSheetContent(model: model, showsUnits: showsUnits)
            case .plan:
                if let plan = model.planPresentation {
                    PlanSheetContent(model: model, plan: plan, trips: trips, onExport: onExportPlan, onOpenTrip: onOpenTrip)
                }
            case .needsLocation, .locating:
                EmptyView()
            }
        }
    }
}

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
    let legal: LegalModel
    let trips: TripModel
    let onOpenTrip: () -> Void
    let onOpenLegal: (LegalPanelSection) -> Void
    let onExportPlan: () -> Void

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

            // Idle and on somebody else's trip, what is under the handle can be taller than the
            // sheet (larger text, a long list of stops), so it scrolls instead of being cut off.
            // Results and plans bring their own scrolling.
            if model.phase == .idle || trips.isMember {
                ScrollView {
                    content
                }
                .scrollIndicators(.hidden)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            } else {
                content
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
            }
        }
        .padding(.bottom, bottomSafeArea)
        .frame(height: height + bottomSafeArea, alignment: .top)
        .overlay(alignment: .top) { AccentHairline() }
        .glass(SheetShape())
        .animation(reduceMotion ? .easeOut(duration: 0.2) : Theme.Motion.sheet, value: model.sheetHeight)
        .animation(reduceMotion ? nil : Theme.Motion.sheet, value: drag == 0)
    }

    private var content: some View {
        SheetContent(
            model: model, showsUnits: showsUnits, onChangeRadius: onChangeRadius,
            legal: legal, trips: trips, onOpenTrip: onOpenTrip, onOpenLegal: onOpenLegal,
            onExportPlan: onExportPlan
        )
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
                        if model.canResizeSheet { state = value.translation.height }
                    }
                    .onEnded { value in
                        if value.translation.height < -40 { model.setSheet(.full) }
                        if value.translation.height > 40 { model.setSheet(.half) }
                    }
            )
            .padding(.bottom, -22) // the 44pt hit area overlaps the content instead of pushing it
            .accessibilityElement()
            .accessibilityLabel("Sheet")
            .accessibilityValue(model.sheet == .full ? "Expanded" : "Collapsed")
            .accessibilityHint(model.canResizeSheet ? "Expands or collapses the sheet" : "")
            .accessibilityAddTraits(.isButton)
            .accessibilityAction { model.toggleSheet() }
    }
}

// MARK: - Idle (State C)

private struct IdleSheetContent: View {
    let model: PlannerModel
    let showsUnits: Bool
    let onChangeRadius: () -> Void
    let legal: LegalModel
    let trips: TripModel
    let onOpenTrip: () -> Void
    let onOpenLegal: (LegalPanelSection) -> Void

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
                Button("Change") { model.beginChangeLocation() }
                    .buttonStyle(GhostButtonStyle())
                    .fixedSize()
                    .frame(minHeight: Theme.hitTarget)
            }

            // Weather chip with its own °C · °F — independent of KM · MI.
            if let weather = model.weatherChipText {
                HStack(spacing: 8) {
                    Text(weather).odyMono(Theme.textTertiary, size: 10.5, tracking: 0.6).textCase(nil).lineLimit(1)
                    if let sunset = model.sunsetText {
                        Text("Sunset \(sunset)").odyMono(size: 10.5, tracking: 0.6).textCase(nil).lineLimit(1)
                    }
                    Spacer(minLength: 4)
                    TemperatureControl(model: model)
                }
                .padding(.vertical, -8)
            }

            if let error = model.searchError {
                Text(error)
                    .odyFont(13)
                    .lineSpacing(3)
                    .foregroundStyle(Theme.warning)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                Text("Tell me what you feel like doing, and I’ll show what’s open around you today. Wrong place? Tap Change.")
                    .odyFont(13)
                    .lineSpacing(3)
                    .foregroundStyle(Theme.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }

            // The whole trip lives in its own sheet; here is the one row that opens it.
            if TripEntryRow.isWorthShowing(trips) {
                TripEntryRow(trips: trips, action: onOpenTrip)
                    .padding(.top, 8)
            }

            LegalFooter(copyright: legal.copyright, onOpen: onOpenLegal)
        }
        .padding(.horizontal, 20)
        .padding(.bottom, 14)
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
                    model.beginChangeLocation()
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
                        VenueRow(
                            item: item, canTick: !model.dayLimitReached,
                            onTick: { model.toggleDaySelection(item.id) },
                            action: { model.toggleSelection(item.id) }
                        )
                        .fadeUp(index: index)
                    }
                }
                .padding(.horizontal, 8)
                .padding(.bottom, 12)
            }
            .scrollIndicators(.hidden)

            if !model.venues.isEmpty { planFooter }
        }
    }

    /// "Plan my day": disabled with 0–1 ticked, enabled with the count from 2.
    private var planFooter: some View {
        HStack(spacing: 10) {
            Button {
                Task { await model.planDay() }
            } label: {
                Text(model.planButtonTitle).frame(maxWidth: .infinity, minHeight: 26)
            }
            .buttonStyle(GlowButtonStyle())
            .frame(minHeight: Theme.hitTarget)
            .disabled(!model.canPlanDay)
            .accessibilityHint(model.canPlanDay ? "Builds a round trip through the ticked places" : "Tick at least two places")

            if let hint = model.dayLimitHint {
                Text(hint).odyMono(Theme.warning).fixedSize()
            } else if model.daySelection.count < PlannerModel.minDayStops {
                Text("Tick 2+ places").odyMono().fixedSize()
            }
        }
        .padding(.horizontal, 12)
        .padding(.top, 8)
        .padding(.bottom, 10)
        .overlay(alignment: .top) { Theme.hairline(0.08).frame(height: 1) }
    }
}
