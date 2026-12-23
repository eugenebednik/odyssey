import OdysseyKit
import SwiftUI

/// Under the status bar: the centred location pill (+ the time pill beside it), the prompt
/// field with its 40px arrow button, and the idle-state suggestion chips.
struct TopControls: View {
    @Bindable var model: PlannerModel
    let onChangeTime: () -> Void
    /// True when this person joined somebody else's trip: the prompt and the suggestion chips
    /// are the planner, and the planner is not theirs to use. The location pill stays, because
    /// where they are is exactly what their own way to the group is measured from.
    var isTripMember = false

    var body: some View {
        VStack(spacing: 10) {
            // Units sit in the pill row when the row fits the width (short place names on a
            // 390pt device); otherwise the sheet's header row carries them.
            ViewThatFits(in: .horizontal) {
                pillRow(withUnits: true).preference(key: UnitsInTopRowKey.self, value: true)
                pillRow(withUnits: false).preference(key: UnitsInTopRowKey.self, value: false)
            }
            .frame(maxWidth: .infinity)

            if !isTripMember {
            ZStack(alignment: .trailing) {
                OdyTextField(
                    placeholder: "What do you feel like?", text: $model.prompt,
                    trailingInset: 56, fill: Theme.glassTint.opacity(0.85)
                ) { submit() }
                .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: Theme.Radius.input, style: .continuous))

                Button(action: submit) {
                    Image(systemName: "arrow.right")
                        .font(.system(size: 15, weight: .medium))
                        .frame(width: 40, height: 40)
                }
                .buttonStyle(GlowButtonStyle(cornerRadius: 11, horizontalPadding: 0, verticalPadding: 0))
                .frame(width: Theme.hitTarget, height: Theme.hitTarget)
                .padding(.trailing, 4)
                .accessibilityLabel("Search")
            }

            }

            if model.isIdle, !isTripMember {
                ScrollView(.horizontal) {
                    HStack(spacing: 6) {
                        ForEach(Array(PlannerModel.quickPrompts.enumerated()), id: \.offset) { _, quick in
                            ChipButton(title: quick.chip, solid: true) {
                                Task { await model.runQuick(quick.prompt) }
                            }
                        }
                    }
                }
                .scrollIndicators(.hidden)
                .padding(.vertical, -7) // chips keep a 44pt hit area without adding visual height
                .transition(.opacity)
            }
        }
        .padding(.horizontal, 16)
        .animation(.easeOut(duration: 0.2), value: model.isIdle)
    }

    private func pillRow(withUnits: Bool) -> some View {
        HStack(spacing: 8) {
            // Opens the change-location sheet; nothing is reset until a new place resolves.
            LocationPill(location: model.location) { model.beginChangeLocation() }
            TimePill(time: model.planningTime, clockText: model.planningClockText, now: model.placeTime, source: model.timeSource, action: onChangeTime)
                .layoutPriority(1)
            if withUnits {
                UnitControl(model: model, solid: true).layoutPriority(1)
            }
        }
    }

    private func submit() {
        Task { await model.submit() }
    }
}

// MARK: - Pills

/// The location changer, present in every post-gate state. Tapping returns to the gate —
/// a detected location is never assumed correct.
private struct LocationPill: View {
    let location: PlannerLocation?
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Circle().fill(Theme.accent).frame(width: 7, height: 7).shadow(color: Theme.accent, radius: 5)
                if let location, location.isCoordinateOnly, !location.isNaming {
                    // No place name: labelled coordinates, in mono.
                    Text(location.pillText)
                        .odyMono(Theme.text, size: 10.5, tracking: 0.6, uppercase: false)
                        .lineLimit(1)
                        .minimumScaleFactor(0.85)
                } else {
                    Text(location?.pillText ?? "")
                        .odyFont(12.5, .medium)
                        .foregroundStyle(location?.source.isEdited == true ? Theme.warning : Theme.text)
                        .lineLimit(1)
                        .truncationMode(.tail)
                }
                Text("✎").odyFont(11).foregroundStyle(location?.source.isEdited == true ? Theme.warning : Theme.textTertiary)
            }
            .padding(.leading, 10)
            .padding(.trailing, 12)
            .frame(minHeight: 36)
            .glass(Capsule())
            .frame(minHeight: Theme.hitTarget)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Location: \(location?.pillText ?? "unknown")\(location?.source.isEdited == true ? ", edited" : "")")
        .accessibilityHint("Change location")
    }
}

/// The time setter's entry point — same glass pill language as the location pill.
private struct TimePill: View {
    let time: WallClock
    /// Already in the user's 12h / 24h format.
    let clockText: String
    /// Now at the place, whose "today" is the one that needs no date.
    let now: WallClock
    let source: TimeSource
    let action: () -> Void

    private var text: String {
        time.dateKey == now.dateKey ? clockText : "\(TimeSetterView.shortDate(time)) · \(clockText)"
    }

    var body: some View {
        Button(action: action) {
            HStack(spacing: 8) {
                Text(text)
                    .odyMono(source.isEdited ? Theme.warning : Theme.accent, size: 11, tracking: 0.6, uppercase: false)
                    .fixedSize()
                if source.isEdited {
                    Text("✎").odyFont(11).foregroundStyle(Theme.warning)
                }
            }
            .padding(.horizontal, 12)
            .frame(minHeight: 36)
            .glass(Capsule())
            .frame(minHeight: Theme.hitTarget)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("Planning time \(text)\(source.isEdited ? ", edited" : "")")
        .accessibilityHint("Change time")
    }
}
