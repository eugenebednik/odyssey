import OdysseyKit
import SwiftUI

/// A plan someone sent, opened from its link.
///
/// Read-only, and about one thing: going. Each stop opens directions from wherever the phone is,
/// and the one button turns the plan into a group trip, so the people it was sent to can follow
/// it together. Nobody owns a shared plan, so nothing here can change it.
struct PlanLinkView: View {
    let links: PlanLinkModel
    let trips: TripModel
    let timeFormat: TimeFormat
    /// Start a group trip with this plan on it (or add it to the trip already open).
    let onStartTrip: (PlanLink) -> Void
    let onDone: () -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            HStack {
                Text("Shared plan")
                    .odyFont(17, .medium)
                    .foregroundStyle(Theme.text)
                    .accessibilityAddTraits(.isHeader)
                Spacer()
                Button("Done", action: onDone)
                    .buttonStyle(GhostButtonStyle())
                    .frame(minWidth: Theme.hitTarget, minHeight: Theme.hitTarget)
            }

            switch links.state {
            case .loading:
                HStack(spacing: 10) {
                    PulsingDots()
                    Text("Opening the plan…").odyFont(14).foregroundStyle(Theme.textTertiary)
                }
                .frame(maxWidth: .infinity, minHeight: 120)
                .accessibilityElement(children: .combine)

            case .gone:
                problem(
                    title: "This plan link has stopped working",
                    detail: "Plan links last 30 days, so this one has expired or was copied wrong. Ask whoever sent it for a new one.",
                    action: ("Done", onDone)
                )

            case .offline:
                problem(
                    title: "Couldn't open the plan",
                    detail: "Odyssey didn't answer. Check your connection, then try again.",
                    action: ("Try again", { Task { await links.retry() } })
                )

            case .ready(let link):
                plan(link)
            }
        }
        .padding(.horizontal, 20)
        .padding(.top, 18)
        .padding(.bottom, 20)
    }

    private func problem(title: String, detail: String, action: (String, () -> Void)) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).odyFont(19, .medium).foregroundStyle(Theme.text)
            Text(detail).odyFont(14).foregroundStyle(Theme.textTertiary).fixedSize(horizontal: false, vertical: true)
            Button(action: action.1) {
                Text(action.0).frame(maxWidth: .infinity, minHeight: 32)
            }
            .buttonStyle(GlowButtonStyle())
            .frame(minHeight: Theme.hitTarget)
            .padding(.top, 6)
        }
    }

    private func plan(_ link: PlanLink) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            VStack(alignment: .leading, spacing: 4) {
                Text(link.title).odyFont(20, .medium).foregroundStyle(Theme.text)
                Text(link.summary).odyFont(14).foregroundStyle(Theme.textTertiary)
            }
            AccentHairline(opacity: 0.8).accessibilityHidden(true)

            VStack(spacing: 0) {
                ForEach(Array(link.plan.stops.enumerated()), id: \.offset) { index, stop in
                    if index > 0 { Theme.hairline(0.07).frame(height: 1) }
                    StopRow(number: index + 1, stop: stop, mode: link.plan.mode, timeFormat: timeFormat)
                }
            }

            Button { onStartTrip(link) } label: {
                Text(trips.trip == nil ? "Start a group trip from this" : "Add to my trip")
                    .frame(maxWidth: .infinity, minHeight: 32)
            }
            .buttonStyle(GlowButtonStyle())
            .frame(minHeight: Theme.hitTarget)
            .disabled(trips.busy)

            TripNote(trips.isSignedIn || trips.trip != nil
                ? "Everyone in the trip sees this plan and where the others are on the map."
                : "You'll sign in first. Then everyone you invite sees this plan and where the others are.")
            TripNote("This link works until \(link.expiresText). It shows the stops only, not where the plan was made.")
        }
    }
}

private struct StopRow: View {
    let number: Int
    let stop: PlanLinkStop
    let mode: TravelMode?
    let timeFormat: TimeFormat
    @Environment(\.openURL) private var openURL

    var body: some View {
        Button {
            if let url = stop.directionsURL(mode: mode) { openURL(url) }
        } label: {
            HStack(spacing: 14) {
                Text("\(number)")
                    .odyMono(Theme.accentText, size: 12, tracking: 0)
                    .frame(width: 28, height: 28)
                    .overlay(Circle().strokeBorder(Theme.accent(0.6), lineWidth: 1))
                VStack(alignment: .leading, spacing: 2) {
                    Text(stop.name).odyFont(15, .medium).foregroundStyle(Theme.text).multilineTextAlignment(.leading)
                    let meta = [stop.timesText(timeFormat), stop.kind ?? ""].filter { !$0.isEmpty }
                    if !meta.isEmpty {
                        Text(meta.joined(separator: "   ")).odyFont(13).foregroundStyle(Theme.muted).monospacedDigit()
                    }
                }
                Spacer(minLength: 8)
                Image(systemName: "arrow.triangle.turn.up.right.diamond")
                    .font(.system(size: 17))
                    .foregroundStyle(Theme.accent)
            }
            .frame(minHeight: 60)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(number). \(stop.name)")
        .accessibilityValue(stop.timesText(timeFormat))
        .accessibilityHint("Opens directions")
    }
}
