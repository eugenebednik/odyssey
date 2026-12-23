import OdysseyKit
import SwiftUI

/// "Plan my day" in the sheet: headline, four summary tiles, a vertical timeline (mono leg
/// lines between numbered stop cards, ending with the return leg), and the export footer.
struct PlanSheetContent: View {
    let model: PlannerModel
    let plan: PlanPresentation
    /// Here so a finished plan can be handed to the group, which is most of what a plan is for
    /// when there are other people on the map.
    let trips: TripModel
    let onShare: () -> Void
    /// Starting or adding to a trip opens it, so the invite to pass on (or what went wrong) is
    /// on screen at once rather than somewhere behind "New request".
    let onOpenTrip: () -> Void

    /// The stops as the trip stores them: order, names and where they are, which is all a group
    /// needs. Taken from the plan itself rather than its presentation, which holds formatted
    /// text and no coordinates.
    private var sharedStops: [SharedPlanStop] {
        guard let stops = model.plan?.stops else { return [] }
        return stops.map { SharedPlanStop(name: $0.name, lat: $0.location.lat, lng: $0.location.lng) }
    }

    /// This very plan is the one the trip is sharing — compared by the stops, not by identity.
    private var isSharedWithTrip: Bool {
        guard let shared = trips.trip?.sharedPlan?.plan.stops, shared.count == sharedStops.count else { return false }
        return zip(shared, sharedStops).allSatisfy { $0.name == $1.name }
    }

    private var groupButtonTitle: String {
        if isSharedWithTrip { return "Shared" }
        return trips.trip == nil ? "Start a group trip" : "Add to trip"
    }

    private var groupButtonAccessibilityLabel: String {
        guard let trip = trips.trip else { return "Start a group trip around this plan" }
        return isSharedWithTrip
            ? "This plan is shared with \(trip.name)"
            : "Add this plan to \(trip.name)"
    }

    /// What the group sees it called: what was asked for and which day — "Museums · Mon 5 Oct"
    /// rather than "a plan", which is what anyone deciding whether to follow it needs.
    private var sharedTitle: String { model.planTitle }

    var body: some View {
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    // Back sits where iOS puts back: top left. It used to be the third of four
                    // buttons crowded into the footer.
                    Button(action: model.backToResults) {
                        Label("Results", systemImage: "chevron.left")
                            .labelStyle(.titleAndIcon)
                    }
                    .buttonStyle(GhostButtonStyle())
                    .frame(minHeight: Theme.hitTarget)
                    .padding(.leading, -6)
                    .padding(.top, -6)
                    .accessibilityLabel("Back to results")

                    HStack(spacing: 8) {
                        Text("Your day").odyMono(Theme.accent)
                        AccentHairline(opacity: 0.5)
                        Text("\(plan.stops.count) stops").odyMono()
                    }

                    Text(plan.headline)
                        .odyFont(15, .medium)
                        .lineSpacing(3)
                        .foregroundStyle(Theme.text)
                        .fixedSize(horizontal: false, vertical: true)
                        .padding(.top, 8)
                        .accessibilityAddTraits(.isHeader)

                    if model.isPlanStale {
                        HStack(spacing: 8) {
                            Text("● Plan is out of date").odyMono(Theme.warning)
                            Spacer(minLength: 4)
                            Button("Re-plan") { Task { await model.planDay() } }
                                .buttonStyle(GhostButtonStyle())
                                .frame(minHeight: Theme.hitTarget)
                        }
                        .padding(.top, 4)
                        .transition(.opacity)
                    }

                    LazyVGrid(columns: [GridItem(.flexible(), spacing: 8), GridItem(.flexible())], spacing: 8) {
                        ForEach(plan.tiles) { tile in
                            StatTile(label: tile.label, value: tile.value, caption: tile.caption)
                        }
                    }
                    .padding(.top, 12)

                    VStack(alignment: .leading, spacing: 0) {
                        ForEach(Array(plan.stops.enumerated()), id: \.element.id) { index, stop in
                            LegLine(text: stop.legText, symbol: plan.mode.symbolName)
                            PlanStopCard(stop: stop) { model.focusPlanStop(stop.id) }
                                .fadeUp(index: index)
                        }
                        LegLine(text: plan.returnText, symbol: plan.mode.symbolName, isReturn: true)
                    }
                    .padding(.top, 10)
                }
                .padding(.horizontal, 16)
                .padding(.bottom, 12)
            }
            .scrollIndicators(.hidden)

            footer
        }
        .animation(.easeOut(duration: 0.2), value: model.isPlanStale)
    }

    /// Two actions, one of them primary: send the plan, or hand it to the group. "New request"
    /// is one step back, on the results, where starting over belongs.
    ///
    /// Sending is a link, not a file: it opens in Odyssey for anyone who has it, and on the
    /// website for anyone who does not. The PDF is the website's.
    private var footer: some View {
        HStack(spacing: 8) {
            // Makes the link, then hands it to the system share sheet — Messages, Mail,
            // AirDrop, Copy. The icon is the platform's own share glyph.
            Button(action: onShare) {
                HStack(spacing: 6) {
                    if model.isSharingPlan {
                        PulsingDots()
                        Text("Making link…")
                    } else {
                        Image(systemName: "square.and.arrow.up").font(.system(size: 14, weight: .medium))
                        Text("Share plan")
                    }
                }
                .frame(maxWidth: .infinity, minHeight: 26)
            }
            .buttonStyle(GlowButtonStyle())
            .frame(minHeight: Theme.hitTarget)
            .disabled(model.isSharingPlan)
            .accessibilityLabel(model.isSharingPlan ? "Making a link to the plan" : "Share a link to this day plan")

            // A plan is worth more to a group than to one person, so handing it over sits
            // beside sharing the link rather than behind it.
            //
            // Shown whenever there is a plan, not only inside a trip: most people plan the day
            // first and think about who is coming second, and a button that is simply absent
            // until you happen to have started a trip teaches nobody that this exists.
            if trips.trip != nil || trips.isSignedIn {
                Button {
                    Task {
                        if trips.trip != nil {
                            await trips.sharePlan(title: sharedTitle, stops: sharedStops)
                        } else {
                            await trips.createAround(title: sharedTitle, stops: sharedStops)
                        }
                        onOpenTrip()
                    }
                } label: {
                    Text(trips.busy ? "Starting…" : groupButtonTitle).frame(maxWidth: .infinity, minHeight: 26)
                }
                .buttonStyle(SecondaryButtonStyle(cornerRadius: 10))
                .frame(minHeight: Theme.hitTarget)
                .disabled(trips.busy || isSharedWithTrip)
                .accessibilityLabel(groupButtonAccessibilityLabel)
            }
        }
        .padding(.horizontal, 12)
        .padding(.top, 8)
        .padding(.bottom, 10)
        .overlay(alignment: .top) { Theme.hairline(0.08).frame(height: 1) }
    }
}

/// Muted mono line on the timeline's spine: `↓ 12 min · 950 m`.
private struct LegLine: View {
    let text: String
    let symbol: String
    var isReturn = false

    var body: some View {
        HStack(spacing: 10) {
            Rectangle()
                .fill(LinearGradient(colors: [Theme.accent(0.5), Theme.accent(0.15)], startPoint: .top, endPoint: .bottom))
                .frame(width: 1, height: 26)
                .frame(width: 30)
            Image(systemName: isReturn ? "house" : symbol)
                .font(.system(size: 9, weight: .medium))
                .foregroundStyle(Theme.mutedDim)
            Text(text).odyMono(isReturn ? Theme.textTertiary : Theme.mutedDim, tracking: 0.6).textCase(nil)
            Spacer(minLength: 0)
        }
        .padding(.leading, 12)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(isReturn ? "Then back: \(text)" : "Then \(text)")
    }
}

private struct PlanStopCard: View {
    let stop: PlanPresentation.Stop
    let action: () -> Void

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.Radius.row, style: .continuous)
        Button(action: action) {
            HStack(alignment: .top, spacing: 12) {
                Text(stop.indexText)
                    .font(.system(size: 11, design: .monospaced))
                    .foregroundStyle(stop.isFocused ? Theme.panel : Theme.accentText)
                    .frame(width: 30, height: 30)
                    .background(RoundedRectangle(cornerRadius: 9, style: .continuous).fill(stop.isFocused ? Theme.accent : Theme.accent(0.10)))
                    .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).strokeBorder(Theme.accent(0.55), lineWidth: 1))

                VStack(alignment: .leading, spacing: 3) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text(stop.name).odyFont(14.5, .medium).foregroundStyle(Theme.text).lineLimit(2)
                        Spacer(minLength: 4)
                        Text(stop.timesText).odyMono(Theme.accentTextStrong, size: 10.5, tracking: 0.4).textCase(nil).fixedSize()
                    }
                    Text("\(stop.kind) · \(stop.dwellText)")
                        .odyFont(12, relativeTo: .caption)
                        .foregroundStyle(Theme.muted)
                        .lineLimit(1)
                    if let address = stop.address {
                        Text(address)
                            .odyFont(12, relativeTo: .caption)
                            .foregroundStyle(Theme.mutedDim)
                            .lineLimit(2)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if let knownFor = stop.knownForText {
                        Text(knownFor)
                            .odyFont(12, relativeTo: .caption)
                            .foregroundStyle(Theme.textTertiary)
                            .fixedSize(horizontal: false, vertical: true)
                            .padding(.top, 2)
                    }
                    if let tryText = stop.tryText {
                        Text(tryText)
                            .odyFont(12, relativeTo: .caption)
                            .foregroundStyle(Theme.accentText)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    if !stop.note.isEmpty {
                        Text(stop.note)
                            .odyFont(13)
                            .lineSpacing(2.5)
                            .foregroundStyle(Theme.textTertiary)
                            .fixedSize(horizontal: false, vertical: true)
                            .padding(.top, 2)
                    }
                    if let warning = stop.warning {
                        Text("● \(warning)")
                            .odyFont(12, relativeTo: .caption)
                            .foregroundStyle(Theme.warning)
                            .fixedSize(horizontal: false, vertical: true)
                            .padding(.top, 2)
                    }
                }
                .multilineTextAlignment(.leading)
            }
            .padding(12)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(shape.fill(stop.isFocused ? Theme.accent(0.10) : Theme.text.opacity(0.03)))
            .overlay(shape.strokeBorder(stop.isFocused ? Theme.accent : Theme.hairline(0.08), lineWidth: 1))
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityHint("Shows this stop on the map")
        .accessibilityAddTraits(stop.isFocused ? [.isButton, .isSelected] : .isButton)
    }
}

/// Nocturne checkbox: rounded square with an accent hairline; checked = accent fill + dark tick.
struct DayCheckbox: View {
    let isOn: Bool
    let isEnabled: Bool
    let name: String
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            RoundedRectangle(cornerRadius: 6, style: .continuous)
                .fill(isOn ? Theme.accent : Theme.accent(0.05))
                .frame(width: 20, height: 20)
                .overlay(RoundedRectangle(cornerRadius: 6, style: .continuous).strokeBorder(Theme.accent(isOn ? 1 : 0.55), lineWidth: 1))
                .overlay {
                    if isOn {
                        Image(systemName: "checkmark").font(.system(size: 11, weight: .bold)).foregroundStyle(Theme.panel)
                    }
                }
                .shadow(color: Theme.accent(isOn ? 0.45 : 0), radius: 5)
                .opacity(isEnabled || isOn ? 1 : 0.35)
                .frame(width: Theme.hitTarget, height: Theme.hitTarget)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!isEnabled && !isOn)
        .accessibilityLabel(isOn ? "Remove \(name) from your day" : "Add \(name) to your day")
        .accessibilityAddTraits(isOn ? [.isButton, .isSelected] : .isButton)
    }
}

/// Quiet toast: amber for plan / sharing errors and a failed device retry, plain text for a
/// confirmation. Dismisses itself.
struct ToastView: View {
    let toast: Toast
    let onDismiss: () -> Void

    var body: some View {
        Text("● \(toast.message)")
            .odyFont(12.5)
            .foregroundStyle(toast.isProblem ? Theme.warning : Theme.text)
            .multilineTextAlignment(.leading)
            .padding(.horizontal, 14)
            .padding(.vertical, 10)
            .glass(cornerRadius: 12)
            .padding(.horizontal, 24)
            .onTapGesture(perform: onDismiss)
            .task(id: toast) {
                try? await Task.sleep(for: .seconds(4))
                if !Task.isCancelled { onDismiss() }
            }
            .accessibilityAddTraits(.isStaticText)
            .transition(.opacity.combined(with: .move(edge: .top)))
    }
}
