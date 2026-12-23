import AuthenticationServices
import OdysseyKit
import SwiftUI

/// Group trips on the phone, in a sheet of their own.
///
/// This used to sit at the bottom of the idle sheet, which is a fixed 210pt: on most phones it
/// was cut off at the sign-in note, and the invite form, the sharing switch and "End trip" were
/// never on screen at all. Its own sheet scrolls, rises above the keyboard, and has room for one
/// step at a time: sign in, start or join, invite, put yourself on the map.
///
/// Same order as the web panel, because it is the same job. The one thing that cannot be undone
/// is kept apart at the bottom, and it asks first.
struct GroupTripView: View {
    @Bindable var trips: TripModel
    var onSignIn: (SignInChoice) -> Void
    var onDone: () -> Void

    @State private var tripName = ""
    @State private var joinName = ""
    @State private var rejoinName = ""
    @State private var asking: Question?

    /// Everything here that destroys something asks the system's own question first, which says
    /// what is about to go and cannot be brushed through by a second tap that was meant for
    /// something else.
    enum Question: Identifiable {
        case end, leave, removePlan, deleteAccount
        var id: Self { self }

        var title: String {
            switch self {
            case .end: "End this trip for everyone?"
            case .leave: "Leave this trip?"
            case .removePlan: "Take the plan off this trip?"
            case .deleteAccount: "Delete your Odyssey account?"
            }
        }

        var action: String {
            switch self {
            case .end: "End trip"
            case .leave: "Leave trip"
            case .removePlan: "Take plan off"
            case .deleteAccount: "Delete account"
            }
        }

        var message: String {
            switch self {
            case .end: "This deletes the trip, everyone in it and their positions, and tells them it has ended. It cannot be undone."
            case .leave: "Your pin and your name go. The trip carries on without you, and you can rejoin from this phone."
            case .removePlan: "Nobody in the trip sees it any more. You can add a plan again at any time."
            case .deleteAccount: "This deletes your account, the trips you started with everyone in them, and the plans you kept. It cannot be undone."
            }
        }
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 16) {
            header

            // An ended trip is news, not a warning: the accent as a line, never the amber an
            // error wears, and it stays until it is dismissed because it is read after the map
            // has emptied rather than before.
            if let notice = trips.notice {
                noticeBanner(notice)
            }

            if let error = trips.error {
                problem(error)
            }

            // Offered before anything else when there is no trip open: somebody who just left
            // is the likeliest person to want back in, and without this the only way back is
            // whoever still has the link.
            if trips.trip == nil, trips.joiningCode == nil, let left = trips.left {
                rejoin(left)
            }

            if let code = trips.joiningCode, trips.trip == nil {
                joining(code: code)
            } else if let trip = trips.trip {
                live(trip)
            } else if trips.account != nil {
                creating
            } else {
                signedOut
            }
        }
        .padding(.horizontal, 20)
        .padding(.top, 20)
        .padding(.bottom, 28)
        .confirmationDialog(
            asking?.title ?? "",
            isPresented: Binding(get: { asking != nil }, set: { if !$0 { asking = nil } }),
            titleVisibility: .visible,
            presenting: asking
        ) { question in
            Button(question.action, role: .destructive) { carryOut(question) }
            Button("Cancel", role: .cancel) {}
        } message: { question in
            Text(question.message)
        }
        .onChange(of: trips.error) { _, error in
            if let error { AccessibilityNotification.Announcement(error).post() }
        }
        .onChange(of: trips.notice) { _, notice in
            if let notice { AccessibilityNotification.Announcement(notice).post() }
        }
    }

    // MARK: Header

    private var header: some View {
        HStack(spacing: 4) {
            Text("Group trip")
                .odyFont(17, .medium)
                .foregroundStyle(Theme.text)
                .accessibilityAddTraits(.isHeader)
            Spacer()
            // Account things live up here, as far as they can be from "End trip": one forgets
            // this phone, the other deletes a trip for everyone.
            if let account = trips.account {
                Menu {
                    Section(account.displayName) {
                        Button("Sign out") { Task { await trips.signOut() } }
                        Button("Delete account…", role: .destructive) { asking = .deleteAccount }
                    }
                } label: {
                    Image(systemName: "person.crop.circle")
                        .font(.system(size: 19, weight: .regular))
                        .foregroundStyle(Theme.textTertiary)
                        .frame(width: Theme.hitTarget, height: Theme.hitTarget)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel("Account, signed in as \(account.displayName)")
            }
            // While an invite is open its own "Not now" is the way out: two buttons that both
            // close the sheet, one keeping the invite and one dropping it, is one too many.
            if trips.joiningCode == nil || trips.trip != nil {
                Button("Done", action: onDone)
                    .buttonStyle(GhostButtonStyle())
                    .frame(minWidth: Theme.hitTarget, minHeight: Theme.hitTarget)
            }
        }
        .padding(.trailing, -6)
    }

    private func noticeBanner(_ text: String) -> some View {
        HStack(alignment: .center, spacing: 10) {
            Text(text)
                .odyFont(13)
                .foregroundStyle(Theme.accentText)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            Button("Dismiss") { trips.dismissNotice() }
                .buttonStyle(GhostButtonStyle(color: Theme.textTertiary))
                .frame(minHeight: Theme.hitTarget)
        }
        .padding(.leading, 12).padding(.trailing, 4).padding(.vertical, 4)
        .background(RoundedRectangle(cornerRadius: 10).strokeBorder(Theme.accent(0.40), lineWidth: 1))
    }

    private func problem(_ text: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(text)
                .odyFont(13)
                .foregroundStyle(Theme.warning)
                .fixedSize(horizontal: false, vertical: true)
            // Location refused is fixed in one place only, so the way there is right here.
            if trips.sharingBlocked {
                Button("Open Settings", action: openSettings)
                    .buttonStyle(GhostButtonStyle(color: Theme.warning))
                    .frame(minHeight: Theme.hitTarget)
                    .padding(.leading, -6)
            }
        }
        .padding(.horizontal, 12).padding(.vertical, 9)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(RoundedRectangle(cornerRadius: 10).strokeBorder(Theme.warning.opacity(0.40), lineWidth: 1))
    }

    // MARK: A link was opened

    private func joining(code: String) -> some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text("You’re invited to a trip").odyFont(15, .medium).foregroundStyle(Theme.text)
                Text("Say what to call you. The others see this name next to your pin.")
                    .odyFont(13).foregroundStyle(Theme.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }

            OdyTextField(placeholder: "Your name", text: $joinName, minHeight: 48, trailingInset: 18, submitLabel: .join) {
                join(code: code)
            }
            .textContentType(.givenName)
            .accessibilityLabel("Your name")

            Button { join(code: code) } label: {
                Text(trips.busy ? "Joining…" : "Join trip").frame(maxWidth: .infinity, minHeight: 28)
            }
            .buttonStyle(GlowButtonStyle())
            .disabled(trips.busy || joinName.trimmingCharacters(in: .whitespaces).isEmpty)

            Button("Not now") {
                trips.cancelJoining()
                onDone()
            }
            .buttonStyle(GhostButtonStyle(color: Theme.textTertiary))
            .frame(maxWidth: .infinity, minHeight: Theme.hitTarget)

            TripNote("Joining shares nothing. Putting yourself on the map is a separate switch.")
        }
    }

    // MARK: In a trip

    private func live(_ trip: Trip) -> some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(alignment: .firstTextBaseline) {
                Text(trip.name).odyFont(15, .medium).foregroundStyle(Theme.text)
                Spacer(minLength: 8)
                Text(expiry(trip)).odyMono()
            }

            // Inviting is the first thing a new trip needs, so it is the one glowing button.
            // The code is what gets read aloud; the link is what gets sent.
            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 3) {
                    Text("Invite code").odyMono()
                    Text(trip.code)
                        .font(.system(size: 16, design: .monospaced))
                        .tracking(2.6)
                        .foregroundStyle(Theme.accentText)
                        .textSelection(.enabled)
                }
                .accessibilityElement(children: .combine)
                Spacer(minLength: 8)
                if let url = trip.shareURL {
                    ShareLink(item: url, message: Text("Join my trip on Odyssey")) {
                        Label("Share invite", systemImage: "square.and.arrow.up")
                    }
                    .buttonStyle(GlowButtonStyle(horizontalPadding: 14, verticalPadding: 10))
                }
            }
            .padding(.horizontal, 14).padding(.vertical, 10)
            .background(RoundedRectangle(cornerRadius: 12).strokeBorder(Theme.hairline(0.12), lineWidth: 1))

            TripNote("Anyone with the link can join and see the map until the trip ends.")

            TripShareToggle(trips: trips)

            // What the group agreed to do, if anyone has said. Above the roster because the plan
            // is the reason to open the panel; the roster is who is coming.
            if let shared = trip.sharedPlan {
                VStack(alignment: .leading, spacing: 6) {
                    HStack(alignment: .firstTextBaseline) {
                        Text(shared.title).odyFont(13, .medium).foregroundStyle(Theme.accentText)
                        Spacer(minLength: 8)
                        Text("\(shared.plan.stops.count) \(shared.plan.stops.count == 1 ? "stop" : "stops")").odyMono()
                    }
                    ForEach(Array(shared.plan.stops.enumerated()), id: \.offset) { index, stop in
                        HStack(spacing: 8) {
                            Text(String(format: "%02d", index + 1)).odyMono()
                            Text(stop.name).odyFont(13).foregroundStyle(Theme.textSecondary).lineLimit(1)
                            Spacer(minLength: 0)
                        }
                    }
                    HStack {
                        Text("Added by \(shared.setBy)").odyFont(12).foregroundStyle(Theme.muted)
                        Spacer()
                        Button("Take off trip") { asking = .removePlan }
                            .buttonStyle(GhostButtonStyle(color: Theme.textTertiary))
                            .frame(minHeight: Theme.hitTarget)
                    }
                    .padding(.trailing, -6)
                }
                .padding(.horizontal, 12).padding(.top, 10).padding(.bottom, 2)
                .background(RoundedRectangle(cornerRadius: 12).strokeBorder(Theme.accent(0.28), lineWidth: 1))
            }

            VStack(alignment: .leading, spacing: 0) {
                HStack {
                    Text("Who’s here").odyMono()
                    Spacer()
                    Text("\(trips.pins.count) of \(trips.members.count) on the map").odyMono()
                }
                .padding(.bottom, 6)

                ForEach(ordered(trip)) { member in
                    HStack(spacing: 8) {
                        Text(member.displayName)
                            .odyFont(13.5)
                            .foregroundStyle(member.position != nil ? Theme.text : Theme.textTertiary)
                        if member.isYou {
                            Text("you").odyMono()
                        } else if member.isHost {
                            Text("host").odyMono()
                        }
                        Spacer()
                        Text(member.status)
                            .odyMono(member.position != nil ? Theme.accent : Theme.mutedDim)
                    }
                    .frame(minHeight: 40)
                    .overlay(alignment: .top) { Rectangle().fill(Theme.hairline()).frame(height: 1) }
                    .accessibilityElement(children: .combine)
                }
            }

            Button {
                asking = trip.youAreHost ? .end : .leave
            } label: {
                Text(trip.youAreHost ? "End trip for everyone" : "Leave trip")
                    .odyFont(14)
                    .foregroundStyle(Theme.warning)
                    .frame(maxWidth: .infinity, minHeight: Theme.hitTarget, alignment: .leading)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .padding(.top, 4)
            .overlay(alignment: .top) { Rectangle().fill(Theme.hairline()).frame(height: 1) }
            .disabled(trips.busy)
        }
    }

    // MARK: Signed in, no trip

    /// The way back into a trip this device left.
    private func rejoin(_ left: LeftTrip) -> some View {
        let needsName = trips.account == nil
        let name = trips.account?.displayName ?? rejoinName.trimmingCharacters(in: .whitespaces)
        return VStack(alignment: .leading, spacing: 10) {
            VStack(alignment: .leading, spacing: 3) {
                Text("You left \(left.name)").odyFont(14, .medium).foregroundStyle(Theme.text)
                Text("It is still running. You can go back in.").odyFont(12.5).foregroundStyle(Theme.muted)
            }
            // A guest has no account to take a name from, so they give one again.
            if needsName {
                OdyTextField(placeholder: "Your name", text: $rejoinName, minHeight: 44, trailingInset: 18, submitLabel: .join) {
                    Task { await trips.rejoin(displayName: name) }
                }
                .accessibilityLabel("Your name")
            }
            HStack(spacing: 8) {
                Button { Task { await trips.rejoin(displayName: name) } } label: {
                    Text("Rejoin").frame(maxWidth: .infinity, minHeight: 28)
                }
                .buttonStyle(SecondaryButtonStyle(cornerRadius: 10))
                .disabled(trips.busy || name.isEmpty)
                Button("Forget it") { trips.forgetLeftTrip() }
                    .buttonStyle(GhostButtonStyle(color: Theme.textTertiary))
                    .frame(minHeight: Theme.hitTarget)
            }
        }
        .padding(12)
        .background(RoundedRectangle(cornerRadius: 12).strokeBorder(Theme.accent(0.28), lineWidth: 1))
    }

    private var creating: some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text("Start a trip").odyFont(15, .medium).foregroundStyle(Theme.text)
                Text("Give it a name, then share the link with the people you are with.")
                    .odyFont(13).foregroundStyle(Theme.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }

            OdyTextField(placeholder: "For example, Lisbon weekend", text: $tripName, minHeight: 48, trailingInset: 18, submitLabel: .go, onSubmit: create)
                .accessibilityLabel("Trip name")

            Button(action: create) {
                Text(trips.busy ? "Starting…" : "Start trip").frame(maxWidth: .infinity, minHeight: 28)
            }
            .buttonStyle(GlowButtonStyle())
            .disabled(trips.busy || tripName.trimmingCharacters(in: .whitespaces).isEmpty)

            TripNote("The link works for 30 days, then the trip deletes itself.")

            if !trips.myTrips.isEmpty {
                VStack(alignment: .leading, spacing: 0) {
                    Text("Your trips").odyMono().padding(.bottom, 6)
                    ForEach(trips.myTrips) { trip in
                        Button {
                            Task { await trips.open(code: trip.code) }
                        } label: {
                            HStack(spacing: 8) {
                                Text(trip.name).odyFont(13.5).foregroundStyle(Theme.textSecondary)
                                Spacer()
                                Text(trip.code).odyMono()
                                Image(systemName: "chevron.right")
                                    .font(.system(size: 12, weight: .semibold))
                                    .foregroundStyle(Theme.mutedDim)
                            }
                            .frame(minHeight: Theme.hitTarget)
                            .contentShape(Rectangle())
                        }
                        .buttonStyle(.plain)
                        .overlay(alignment: .top) { Rectangle().fill(Theme.hairline()).frame(height: 1) }
                        .accessibilityLabel("Open \(trip.name)")
                    }
                }
                .padding(.top, 4)
            }
        }
    }

    // MARK: Signed out

    private var signedOut: some View {
        VStack(alignment: .leading, spacing: 12) {
            VStack(alignment: .leading, spacing: 4) {
                Text("See where everyone is").odyFont(15, .medium).foregroundStyle(Theme.text)
                Text("Start a trip, send the link, and each of you shows up on the map. Planning on your own needs no account.")
                    .odyFont(13).foregroundStyle(Theme.muted)
                    .fixedSize(horizontal: false, vertical: true)
            }

            if trips.providersUnavailable {
                // Offline is not the same as "not offered", and saying the second when it is the
                // first sends people looking for a setting that does not exist.
                TripNote("Couldn’t reach Odyssey, so signing in isn’t available right now. Check your connection and try again.")
                Button { Task { await trips.reloadProviders() } } label: {
                    Text("Try again").frame(maxWidth: .infinity, minHeight: 28)
                }
                .buttonStyle(SecondaryButtonStyle(cornerRadius: 10))
            } else if trips.providers.contains("apple") || trips.providers.contains("google") {
                // Only what this deployment can actually use: a button that can only fail is not
                // offered at all. Apple first and the same size as Google, as App Review expects.
                VStack(spacing: 10) {
                    if trips.providers.contains("apple") {
                        // White, because on a dark background white is the style Apple's
                        // guidelines allow; black is for light ones.
                        SignInWithAppleButton(.signIn, onRequest: AppleSignIn.configure) { result in
                            onSignIn(.apple(AppleSignIn.outcome(of: result)))
                        }
                        .signInWithAppleButtonStyle(.white)
                        .frame(height: SignInButton.height)
                        .clipShape(RoundedRectangle(cornerRadius: SignInButton.radius, style: .continuous))
                    }
                    if trips.providers.contains("google") {
                        GoogleSignInButton { onSignIn(.google) }
                    }
                }
                .disabled(trips.busy)
                .opacity(trips.busy ? 0.6 : 1)

                TripNote("No password. We keep your name, and your email if the provider gives us one.")
            } else {
                TripNote("Group trips aren’t available in this version yet. Everything else works as usual.")
            }
        }
    }

    // MARK: Helpers

    private func carryOut(_ question: Question) {
        Task {
            switch question {
            case .end: await trips.end()
            case .leave: await trips.leave()
            case .removePlan: await trips.unsharePlan()
            case .deleteAccount: await trips.deleteAccount()
            }
        }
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

// MARK: - Pieces shared with the member view and the planner

/// Opens the system's page for Odyssey, where location access is switched back on. iOS asks
/// for permission once; after a "Don't Allow", this is the only way back.
@MainActor
func openSettings() {
    #if os(iOS)
    if let url = URL(string: UIApplication.openSettingsURLString) {
        UIApplication.shared.open(url)
    }
    #endif
}

/// Small print that still has to be read: what a choice shares, keeps or deletes. In the muted
/// grey rather than the label grey, which is too faint for a sentence on the glass.
struct TripNote: View {
    let text: String
    init(_ text: String) { self.text = text }

    var body: some View {
        Text(text)
            .odyFont(12)
            .foregroundStyle(Theme.muted)
            .fixedSize(horizontal: false, vertical: true)
    }
}

/// "Put me on the map". The label follows what has actually reached the server: permission
/// can be granted and still produce no position, and a switch claiming you are on the map when
/// you are not is worse than one that admits it failed.
struct TripShareToggle: View {
    @Bindable var trips: TripModel

    private var label: String {
        if !trips.sharing { return "Put me on the map" }
        return trips.awaitingFix ? "Finding your position…" : "You are on the map"
    }

    private var dot: Color {
        if trips.awaitingFix { return Theme.warning }
        return trips.sharing ? Theme.accent : Theme.mutedDeep
    }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Button {
                if trips.sharing {
                    Task { await trips.stopSharing() }
                } else {
                    trips.startSharing()
                }
            } label: {
                HStack(spacing: 10) {
                    Circle()
                        .fill(dot)
                        .frame(width: 8, height: 8)
                        .shadow(color: trips.sharing && !trips.awaitingFix ? Theme.accent(0.7) : .clear, radius: 4)
                    Text(label).odyFont(14).foregroundStyle(Theme.text)
                    Spacer()
                    Text(trips.sharing ? "On" : "Off")
                        .odyMono(trips.sharing ? Theme.accent : Theme.mutedDim)
                }
                .padding(.horizontal, 14)
                .frame(minHeight: 48)
                .background(
                    RoundedRectangle(cornerRadius: 12)
                        .fill(trips.sharing && !trips.awaitingFix ? Theme.accent(0.10) : .clear)
                )
                .background(
                    RoundedRectangle(cornerRadius: 12)
                        .strokeBorder(trips.sharing ? Theme.accent(0.75) : Theme.hairline(0.16), lineWidth: 1)
                )
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .disabled(trips.busy)
            .accessibilityElement(children: .ignore)
            .accessibilityLabel("Put me on the map")
            .accessibilityValue(trips.awaitingFix ? "Finding your position" : (trips.sharing ? "On" : "Off"))
            .accessibilityAddTraits(.isToggle)

            TripNote(trips.awaitingFix
                ? "Waiting for your device. Nothing has been shared yet."
                : "Only while Odyssey is open. Switch it off and your position is erased.")
        }
    }
}

/// The planner's one way into the trip sheet: what the trip is doing, in a line, and a chevron
/// that says there is more behind it.
struct TripEntryRow: View {
    let trips: TripModel
    let action: () -> Void

    /// Nothing to offer means no row: a row that opens onto "not available" is a dead end.
    static func isWorthShowing(_ trips: TripModel) -> Bool {
        trips.trip != nil || trips.joiningCode != nil || trips.account != nil || trips.left != nil
            || trips.notice != nil || trips.providersUnavailable || !trips.providers.isEmpty
    }

    private var title: String {
        if trips.joiningCode != nil, trips.trip == nil { return "You’re invited to a trip" }
        return trips.trip?.name ?? "Group trip"
    }

    private var detail: String {
        if let error = trips.error { return error }
        if trips.joiningCode != nil, trips.trip == nil { return "Open to join, or say not now." }
        if let notice = trips.notice { return notice }
        if trips.trip != nil {
            let onMap = "\(trips.pins.count) of \(trips.members.count) on the map."
            return trips.sharing ? "\(onMap) You are sharing." : onMap
        }
        if let left = trips.left { return "You left \(left.name). Open to rejoin." }
        if trips.account != nil { return "Start one and invite people with a link." }
        return "Sign in to start one and see where everyone is."
    }

    private var highlighted: Bool {
        trips.joiningCode != nil || (trips.trip != nil && trips.sharing)
    }

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                Image(systemName: "person.2")
                    .font(.system(size: 14, weight: .regular))
                    .foregroundStyle(highlighted ? Theme.accent : Theme.textTertiary)
                    .frame(width: 22)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).odyFont(14, .medium).foregroundStyle(Theme.text).lineLimit(1)
                    Text(detail)
                        .odyFont(12)
                        .foregroundStyle(trips.error != nil ? Theme.warning : Theme.muted)
                        .lineLimit(2)
                        .fixedSize(horizontal: false, vertical: true)
                }
                Spacer(minLength: 8)
                Image(systemName: "chevron.right")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(Theme.mutedDim)
            }
            .padding(.horizontal, 14).padding(.vertical, 9)
            .frame(minHeight: 52)
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.row, style: .continuous)
                    .strokeBorder(highlighted ? Theme.accent(0.55) : Theme.hairline(0.12), lineWidth: 1)
            )
            .shadow(color: highlighted ? Theme.accent(0.18) : .clear, radius: 10)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .combine)
        .accessibilityHint("Opens the group trip")
    }
}

/// Apple's button and ours for Google share these, so the pair reads as one choice.
private enum SignInButton {
    static let height: CGFloat = 44
    static let radius: CGFloat = 10
}

/// Google's light theme (white, a #747775 hairline, #1F1F1F title) beside Apple's white button.
/// Their mark is unaltered and their wording kept, as their branding requires.
private struct GoogleSignInButton: View {
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 10) {
                GoogleMark()
                // Apple draws its title at about 18pt in a 44pt button; this matches it.
                Text("Sign in with Google")
                    .font(.system(size: 18, weight: .medium))
                    .foregroundStyle(Color(red: 0x1F / 255, green: 0x1F / 255, blue: 0x1F / 255))
            }
            .frame(maxWidth: .infinity, minHeight: SignInButton.height)
            .background(RoundedRectangle(cornerRadius: SignInButton.radius, style: .continuous).fill(.white))
            .overlay(
                RoundedRectangle(cornerRadius: SignInButton.radius, style: .continuous)
                    .strokeBorder(Color(red: 0x74 / 255, green: 0x77 / 255, blue: 0x75 / 255), lineWidth: 1)
            )
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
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
            .frame(width: 18, height: 18)
            .accessibilityHidden(true)
    }
}
