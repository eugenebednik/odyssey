import OdysseyKit
import SwiftUI

/// What the app is for somebody who joined a trip rather than made one.
///
/// No prompt, no results, no "Plan my day": they are on a day somebody else planned, and a
/// second planner would only invite them to make a plan nobody is following. What replaces it
/// is the question they actually have — where am I supposed to be, and how do I get there from
/// where I am standing.
struct MemberTripView: View {
    let model: PlannerModel
    @Bindable var trips: TripModel
    /// The trip sheet: who is here, the invite to pass on.
    let onOpenTrip: () -> Void

    /// Leaving is not a thing to do by brushing a button, and not a thing to hide either: it is
    /// how somebody gets their own app back. It asks first, and says what happens.
    @State private var confirmingLeave = false

    private var hostName: String {
        trips.members.first(where: { $0.isHost })?.displayName ?? trips.trip?.name ?? "the host"
    }

    private var title: String {
        trips.trip?.sharedPlan?.title ?? trips.trip?.name ?? ""
    }

    /// Everything a member's route is measured from: which plan, from where, and by what means.
    private var routeKey: String {
        let plan = trips.trip?.sharedPlan?.setAt ?? "none"
        let here = model.location.map { "\($0.coordinate.lat),\($0.coordinate.lng)" } ?? "nowhere"
        return "\(plan)|\(here)|\(model.travelMode.rawValue)"
    }

    private var eta: String? {
        guard let route = trips.route else { return nil }
        let prefix = route.estimated ? "≈" : ""
        let distance = Format.distance(meters: route.distanceMeters, unit: model.radius.unit)
        return "\(prefix)\(Format.walk(minutes: route.minutes)) · \(distance)"
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("On \(hostName)’s trip").odyMono()

            if let route = trips.route {
                // The one thing a member wants: where to go now, and how long it takes them.
                VStack(alignment: .leading, spacing: 7) {
                    Text("Head for").odyMono()
                    Text(route.stop.name).odyFont(16).foregroundStyle(Theme.text)
                    HStack(spacing: 10) {
                        if let eta { Text(eta).odyMono(Theme.accentText) }
                        if let arrive = route.stop.arrive {
                            Text("group there \(arrive)").odyMono()
                        }
                        Spacer(minLength: 0)
                    }
                    // Changing walk/drive asks for the same route the other way round: the
                    // mode is part of routeKey, so the task above re-runs on its own.
                    TravelModeControl(model: model)
                }
                .padding(.horizontal, 13).padding(.vertical, 11)
                .background(
                    RoundedRectangle(cornerRadius: 12).stroke(Theme.accent.opacity(0.40), lineWidth: 1)
                )
            } else if let error = trips.error {
                // Members never see the group panel, which is where errors used to surface. A
                // failed route that says nothing leaves the card claiming the device does not
                // know where it is, which is a different problem entirely.
                Text(error)
                    .odyFont(12)
                    .foregroundStyle(Theme.warning)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.vertical, 6).padding(.horizontal, 10)
                    .background(RoundedRectangle(cornerRadius: 8).stroke(Theme.warning.opacity(0.35), lineWidth: 1))
            } else if trips.routing {
                Text("Working out your way there…").odyFont(12).foregroundStyle(Theme.muted)
            } else if trips.sharedStops.isEmpty {
                Text("\(hostName) has not shared a plan yet. You will see it here, and everyone's pins on the map.")
                    .odyFont(12.5).foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
            } else {
                Text(model.location == nil
                    ? "Odyssey needs to know where you are before it can show you the way there."
                    : "Could not work out your way there. It will try again in a moment.")
                    .odyFont(12).foregroundStyle(Theme.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }

            // Joining shared nothing; this is where a member chooses to be seen. Without it the
            // host's map shows a name with no pin and nobody on this phone can say why.
            TripShareToggle(trips: trips)

            if !trips.sharedStops.isEmpty {
                HStack {
                    Text(title).odyMono()
                    Spacer()
                    Text("\(trips.sharedStops.count) \(trips.sharedStops.count == 1 ? "stop" : "stops")")
                        .odyMono()
                }
                .padding(.top, 2)

                // Tappable, because "next by the clock" is a good default and a bad rule:
                // people double back, skip ahead, and arrive out of order.
                ForEach(Array(trips.sharedStops.enumerated()), id: \.offset) { index, stop in
                    Button {
                        Task { await head(to: index) }
                    } label: {
                        HStack(spacing: 10) {
                            Text(String(format: "%02d", index + 1))
                                .odyMono(trips.route?.stop.index == index ? Theme.accent : Theme.mutedDim)
                            Text(stop.name)
                                .odyFont(12.5)
                                .foregroundStyle(trips.route?.stop.index == index ? Theme.text : Theme.textTertiary)
                                .lineLimit(1)
                            Spacer(minLength: 0)
                            if let arrive = stop.arrive { Text(arrive).odyMono() }
                        }
                        .padding(.vertical, 6)
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .frame(minHeight: Theme.hitTarget)
                    .overlay(alignment: .top) { Rectangle().fill(Theme.hairline()).frame(height: 1) }
                }
            }

            // Who else is here and the invite to pass on live in the trip sheet.
            TripEntryRow(trips: trips, action: onOpenTrip)
                .padding(.top, 4)

            Button {
                confirmingLeave = true
            } label: {
                Text("Leave trip")
                    .odyFont(14)
                    .foregroundStyle(Theme.warning)
                    .frame(maxWidth: .infinity, minHeight: Theme.hitTarget, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(trips.busy)
            .confirmationDialog("Leave this trip?", isPresented: $confirmingLeave, titleVisibility: .visible) {
                Button("Leave trip", role: .destructive) { Task { await trips.leave() } }
                Button("Cancel", role: .cancel) {}
            } message: {
                Text("Your pin and your name go. The trip carries on without you, and you can rejoin from this phone.")
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
        .task(id: routeKey) {
            // Opening the trip, the host changing the plan under us, or a first GPS fix
            // arriving: the question is "where am I supposed to be?", answered without waiting
            // for a tap. The fix matters — opening an invite link before the device knows where
            // it is, is the ordinary case, and the card would otherwise sit on "Odyssey needs
            // to know where you are" long after it did.
            await head(to: trips.route?.stop.index)
        }
    }

    private func head(to index: Int?) async {
        await trips.routeToStop(index, from: model.location?.coordinate, mode: model.travelMode, localTime: model.planningTime.localTimeString)
    }
}
