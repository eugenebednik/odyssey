import AuthenticationServices
import OdysseyKit
import SwiftUI

/// Group trips on the phone.
///
/// Same shape as the web panel and in the same order, because it is the same job: invite
/// people, put yourself on the map, see where everyone is — and, kept apart at the bottom, the
/// one thing that cannot be undone.
struct GroupTripView: View {
    @Bindable var trips: TripModel
    var onSignIn: (SignInChoice) -> Void

    @State private var tripName = ""
    @State private var joinName = ""
    @State private var confirming: Destructive?
    @State private var rejoinName = ""
    @State private var copied = false

    enum Destructive { case end, leave }

    var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            header

            // An ended trip is news, not a warning: the accent as a line, never the amber an
            // error wears, and it stays until it is dismissed because it is read after the map
            // has emptied rather than before.
            if let notice = trips.notice {
                HStack(alignment: .firstTextBaseline, spacing: 10) {
                    Text(notice)
                        .odyFont(12)
                        .foregroundStyle(Theme.accentText)
                        .fixedSize(horizontal: false, vertical: true)
                    Spacer(minLength: 0)
                    Button("Dismiss") { trips.dismissNotice() }
                        .odyFont(11)
                        .foregroundStyle(Theme.textTertiary)
                        .buttonStyle(.plain)
                }
                .padding(.vertical, 8)
                .padding(.horizontal, 10)
                .background(
                    RoundedRectangle(cornerRadius: 8)
                        .stroke(Theme.accent.opacity(0.40), lineWidth: 1)
                )
            }

            if let error = trips.error {
                Text(error)
                    .odyFont(12)
                    .foregroundStyle(Theme.warning)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.vertical, 6)
                    .padding(.horizontal, 10)
                    .background(
                        RoundedRectangle(cornerRadius: 8)
                            .stroke(Theme.warning.opacity(0.35), lineWidth: 1)
                    )
            }

            // Offered before anything else when there is no trip open: somebody who just left
            // is the likeliest person to want back in, and without this the only way back is
            // whoever still has the link.
            if trips.trip == nil, trips.joiningCode == nil, let left = trips.left {
                rejoin(left)
            }

            if let code = trips.joiningCode, trips.trip == nil {
                joining(code: code)
            } else if let trip = trips.trip, trips.panelHidden {
                collapsed(trip)
            } else if let trip = trips.trip {
                live(trip)
            } else if trips.account != nil {
                creating
            } else {
                signedOut
            }
        }
        .padding(.horizontal, 20)
        .padding(.vertical, 12)
    }

    // MARK: Header

    private var header: some View {
        HStack {
            Text("Group trip").odyMono(Theme.mutedDeep)
            Spacer()
            // Hiding the panel is not leaving the trip, so it does not say "Close".
            if trips.trip != nil {
                Button(trips.panelHidden ? "Show" : "Hide") {
                    trips.panelHidden ? trips.showPanel() : trips.hidePanel()
                }
                .odyMono(Theme.textTertiary)
                .buttonStyle(.plain)
            } else if let account = trips.account {
                // Signing out is deliberately far from "End trip": one forgets this phone, the
                // other deletes a trip for everyone.
                Menu {
                    Text(account.displayName)
                    Button("Sign out", role: .destructive) { Task { await trips.signOut() } }
                } label: {
                    Text("Signed in").odyMono(Theme.textTertiary)
                }
                .menuStyle(.borderlessButton)
            }
        }
    }

    // MARK: A link was opened

    private func joining(code: String) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("You have been invited to a trip.")
                .odyFont(12.5)
                .foregroundStyle(Theme.textSecondary)

            HStack(spacing: 8) {
                TextField("What should we call you?", text: $joinName)
                    .textFieldStyle(.plain)
                    .odyFont(13)
                    .padding(.horizontal, 10)
                    .padding(.vertical, 9)
                    .background(RoundedRectangle(cornerRadius: 9).stroke(Theme.hairline(), lineWidth: 1))
                    .submitLabel(.join)
                    .onSubmit { join(code: code) }

                Button("Join") { join(code: code) }
                    .buttonStyle(GlowButtonStyle())
                    .disabled(trips.busy || joinName.trimmingCharacters(in: .whitespaces).isEmpty)
            }

            note("Joining shares nothing. Putting yourself on the map is a separate switch.")
        }
    }

    /// Collapsed: still says the trip is live, so hiding never reads as leaving.
    private func collapsed(_ trip: Trip) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(alignment: .firstTextBaseline) {
                Text(trip.name).odyFont(14, .medium)
                Spacer()
                Text("\(trips.pins.count) of \(trips.members.count) on the map").odyMono(Theme.mutedDeep)
            }
            note("Still running. The pins keep moving while this is collapsed.")
        }
    }

    // MARK: In a trip

    private func live(_ trip: Trip) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(alignment: .firstTextBaseline) {
                Text(trip.name).odyFont(14, .medium)
                Spacer()
                Text(expiry(trip)).odyMono(Theme.mutedDeep)
            }

            // The code is what gets read aloud; the link is what gets sent.
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text("Invite code").odyMono(Theme.mutedDeep)
                    Text(trip.code)
                        .font(.system(size: 15, design: .monospaced))
                        .tracking(2.6)
                        .foregroundStyle(Theme.accentText)
                }
                Spacer()
                if let url = trip.shareURL {
                    ShareLink(item: url) {
                        Text("Share invite").odyMono(Theme.textSecondary)
                            .padding(.horizontal, 12).padding(.vertical, 7)
                            .background(RoundedRectangle(cornerRadius: 9).stroke(Theme.hairline(), lineWidth: 1))
                    }
                }
            }
            .padding(.horizontal, 12).padding(.vertical, 9)
            .background(RoundedRectangle(cornerRadius: 10).stroke(Theme.hairline(), lineWidth: 1))

            note("Anyone with the link can join and see the map, until the trip ends.")

            shareToggle

            // What the group agreed to do, if anyone has said. Above the roster because the plan
            // is the reason to open the panel; the roster is who is coming.
            if let shared = trip.sharedPlan {
                VStack(alignment: .leading, spacing: 6) {
                    HStack(alignment: .firstTextBaseline) {
                        Text(shared.title).odyFont(12.5).foregroundStyle(Theme.accentText)
                        Spacer(minLength: 8)
                        Text("\(shared.plan.stops.count) \(shared.plan.stops.count == 1 ? "stop" : "stops")")
                            .odyMono(Theme.mutedDeep)
                    }
                    ForEach(Array(shared.plan.stops.enumerated()), id: \.offset) { index, stop in
                        HStack(spacing: 8) {
                            Text(String(format: "%02d", index + 1)).odyMono(Theme.mutedDeep)
                            Text(stop.name).odyFont(12).foregroundStyle(Theme.textSecondary).lineLimit(1)
                            Spacer(minLength: 0)
                        }
                    }
                    HStack {
                        Text("Added by \(shared.setBy)").odyFont(11).foregroundStyle(Theme.textTertiary)
                        Spacer()
                        Button("Remove") { Task { await trips.unsharePlan() } }
                            .odyFont(11)
                            .foregroundStyle(Theme.textTertiary)
                            .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal, 11).padding(.vertical, 9)
                .background(RoundedRectangle(cornerRadius: 10).stroke(Theme.accent.opacity(0.28), lineWidth: 1))
            }

            HStack {
                Text("Who's here").odyMono(Theme.mutedDeep)
                Spacer()
                Text("\(trips.pins.count) of \(trips.members.count) on the map").odyMono(Theme.mutedDeep)
            }
            .padding(.top, 2)

            ForEach(ordered(trip)) { member in
                HStack {
                    Text(member.displayName)
                        .odyFont(12.5)
                        .foregroundStyle(member.position != nil ? Theme.text : Theme.textTertiary)
                    if member.isYou {
                        Text("you").odyMono(Theme.mutedDeep)
                    } else if member.isHost {
                        Text("host").odyMono(Theme.mutedDeep)
                    }
                    Spacer()
                    Text(member.status)
                        .odyMono(member.position != nil ? Theme.accent : Theme.mutedDeep)
                }
                .padding(.vertical, 5)
                .overlay(alignment: .top) { Rectangle().fill(Theme.hairline()).frame(height: 1) }
            }

            destructive(trip)
        }
    }

    /// The label follows what has actually reached the server. Permission can be granted and
    /// still produce no position, and a switch claiming you are on the map when you are not is
    /// worse than one that admits it failed.
    private var shareToggle: some View {
        VStack(alignment: .leading, spacing: 8) {
            Button {
                if trips.sharing {
                    Task { await trips.stopSharing() }
                } else {
                    trips.startSharing()
                }
            } label: {
                HStack(spacing: 9) {
                    Circle()
                        .fill(dotColour)
                        .frame(width: 7, height: 7)
                    Text(shareLabel).odyFont(12.5)
                    Spacer()
                }
                .padding(.horizontal, 12).padding(.vertical, 10)
                .background(
                    RoundedRectangle(cornerRadius: 10)
                        .fill(trips.sharing && !trips.awaitingFix ? Theme.accent(0.10) : .clear)
                )
                .background(
                    RoundedRectangle(cornerRadius: 10)
                        .stroke(trips.sharing ? Theme.accent(0.75) : Theme.hairline(), lineWidth: 1)
                )
            }
            .buttonStyle(.plain)
            .disabled(trips.busy)

            note(trips.awaitingFix
                ? "Waiting for your device. Nothing has been shared yet."
                : "Only while Odyssey is open. Switch it off and your position is erased.")
        }
    }

    private var shareLabel: String {
        if !trips.sharing { return "Put me on the map" }
        return trips.awaitingFix ? "Finding your position…" : "You are on the map"
    }

    private var dotColour: Color {
        if trips.awaitingFix { return Theme.warning }
        return trips.sharing ? Theme.accent : Theme.mutedDeep
    }

    /// Ending deletes the trip for everyone and cannot be undone, so it asks again and says
    /// what is about to happen while it asks.
    private func destructive(_ trip: Trip) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            Rectangle().fill(Theme.hairline()).frame(height: 1).padding(.top, 4)

            Button(destructiveLabel(trip)) {
                let action: Destructive = trip.youAreHost ? .end : .leave
                if confirming != action {
                    confirming = action
                    return
                }
                confirming = nil
                Task { trip.youAreHost ? await trips.end() : await trips.leave() }
            }
            .odyFont(12)
            .foregroundStyle(confirming == nil ? Theme.mutedDeep : Theme.warning)
            .buttonStyle(.plain)

            if confirming == .end {
                note("Deletes the trip, everyone in it and their positions, and tells them it has ended. This cannot be undone.")
            } else if confirming == .leave {
                note("Removes you and your last position from this trip.")
            }
        }
        .onChange(of: trip.code) { confirming = nil }
    }

    private func destructiveLabel(_ trip: Trip) -> String {
        if trip.youAreHost {
            return confirming == .end ? "Tap again to end it for everyone" : "End trip"
        }
        return confirming == .leave ? "Tap again to leave" : "Leave trip"
    }

    // MARK: Signed in, no trip

    /// The way back into a trip this device left.
    private func rejoin(_ left: LeftTrip) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            Text("You left this trip").odyMono(Theme.mutedDeep)
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text(left.name).odyFont(13).foregroundStyle(Theme.text).lineLimit(1)
                Spacer(minLength: 0)
                Button("Rejoin") {
                    Task { await trips.rejoin(displayName: trips.account?.displayName ?? rejoinName) }
                }
                .buttonStyle(SecondaryButtonStyle(cornerRadius: 9))
                .frame(minHeight: Theme.hitTarget)
                Button("Forget") { trips.forgetLeftTrip() }
                    .odyFont(11)
                    .foregroundStyle(Theme.textTertiary)
                    .buttonStyle(.plain)
                    .frame(minHeight: Theme.hitTarget)
            }
            // A guest has no account to take a name from, so they give one again.
            if trips.account == nil {
                OdyTextField(placeholder: "What should we call you?", text: $rejoinName) {
                    Task { await trips.rejoin(displayName: rejoinName) }
                }
            }
        }
        .padding(.horizontal, 11).padding(.vertical, 9)
        .background(RoundedRectangle(cornerRadius: 10).stroke(Theme.accent.opacity(0.28), lineWidth: 1))
    }

    private var creating: some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                TextField("Name a new trip", text: $tripName)
                    .textFieldStyle(.plain)
                    .odyFont(13)
                    .padding(.horizontal, 10).padding(.vertical, 9)
                    .background(RoundedRectangle(cornerRadius: 9).stroke(Theme.hairline(), lineWidth: 1))
                    .onSubmit(create)

                Button("Start", action: create)
                    .buttonStyle(GlowButtonStyle())
                    .disabled(trips.busy || tripName.trimmingCharacters(in: .whitespaces).isEmpty)
            }

            note("You get a link to share. It works for 30 days, then deletes itself.")

            if !trips.myTrips.isEmpty {
                Text("Your trips").odyMono(Theme.mutedDeep).padding(.top, 2)
                ForEach(trips.myTrips) { trip in
                    Button {
                        Task { await trips.open(code: trip.code) }
                    } label: {
                        HStack {
                            Text(trip.name).odyFont(12.5).foregroundStyle(Theme.textSecondary)
                            Spacer()
                            Text(trip.code).odyMono(Theme.mutedDeep)
                        }
                        .padding(.vertical, 5)
                    }
                    .buttonStyle(.plain)
                    .overlay(alignment: .top) { Rectangle().fill(Theme.hairline()).frame(height: 1) }
                }
            }
        }
    }

    // MARK: Signed out

    private var signedOut: some View {
        VStack(alignment: .leading, spacing: 10) {
            Text("Planning works without an account. Sign in to start a group trip and see where everyone is.")
                .odyFont(12.5)
                .foregroundStyle(Theme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)

            // Only what this deployment can actually use: a button that can only fail is not
            // offered at all. Apple comes first and no smaller than Google, as App Review expects.
            if trips.providers.contains("apple") {
                SignInWithAppleButton(.signIn, onRequest: AppleSignIn.configure) { result in
                    onSignIn(.apple(AppleSignIn.outcome(of: result)))
                }
                // Black with the same hairline as the Google button, so the two read as a pair on
                // the dark sheet rather than one bright slab beside a quiet one.
                .signInWithAppleButtonStyle(.black)
                .frame(height: 36) // the Google button's height: 16pt mark + 10pt padding each side
                .clipShape(RoundedRectangle(cornerRadius: 10))
                .overlay(RoundedRectangle(cornerRadius: 10).stroke(Color(white: 0.4), lineWidth: 1))
                .disabled(trips.busy)
            }

            if trips.providers.contains("google") {
                Button { onSignIn(.google) } label: {
                    HStack(spacing: 9) {
                        GoogleMark()
                        Text("Sign in with Google").odyFont(12.5)
                        Spacer()
                    }
                    .padding(.horizontal, 14).padding(.vertical, 10)
                    .background(RoundedRectangle(cornerRadius: 10).fill(Color(red: 0.07, green: 0.07, blue: 0.08)))
                    .background(RoundedRectangle(cornerRadius: 10).stroke(Color(white: 0.4), lineWidth: 1))
                }
                .buttonStyle(.plain)
                .disabled(trips.busy)
            }

            if trips.providers.contains("apple") || trips.providers.contains("google") {
                note("No password. We keep your name, and your email if the provider gives us one.")
            } else {
                note("Signing in is not set up in this build yet, so group trips are unavailable. Everything else works as usual.")
            }
        }
    }

    // MARK: Helpers

    private func note(_ text: String) -> some View {
        Text(text)
            .odyFont(11)
            .foregroundStyle(Theme.mutedDeep)
            .fixedSize(horizontal: false, vertical: true)
    }

    private func ordered(_ trip: Trip) -> [TripMember] {
        trip.members.sorted { ($0.position != nil ? 1 : 0) > ($1.position != nil ? 1 : 0) }
    }

    private func expiry(_ trip: Trip) -> String {
        guard let ends = ISO8601DateFormatter().date(from: trip.expiresAt) else { return "" }
        let days = max(0, Int(ceil(ends.timeIntervalSinceNow / 86_400)))
        return days <= 1 ? "Ends tomorrow" : "Ends in \(days) days"
    }

    private func create() {
        let name = tripName.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { return }
        tripName = ""
        Task { await trips.create(name: name) }
    }

    private func join(code: String) {
        let name = joinName.trimmingCharacters(in: .whitespaces)
        guard !name.isEmpty else { return }
        Task { await trips.join(code: code, displayName: name) }
    }
}

/// Google's mark, unaltered, as their branding requires — shipped as their own vector rather
/// than approximated with shapes, because an inexact logo is a branding violation and a letter
/// "G" is not their mark at all.
private struct GoogleMark: View {
    var body: some View {
        Image("GoogleMark")
            .resizable()
            .renderingMode(.original)
            .frame(width: 16, height: 16)
            .accessibilityHidden(true)
    }
}
