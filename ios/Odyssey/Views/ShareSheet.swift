import AuthenticationServices
import OdysseyKit
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

/// What can become of the day: a link, a group trip, a file. A link and a file are handed to the
/// phone's own menu.
struct ShareSheet: View {
    let app: AppModel

    private var planner: PlannerModel { app.planner }
    /// A change made a moment ago is still being worked out: what would be sent is the day before it.
    private var waits: Bool { planner.dayWork != .none }
    /// Whoever has started a trip goes together already.
    private var hosted: Trip? { app.groupTrip }
    /// The one that was over a few days ago can go on with this day.
    private var before: Trip? { app.tripToGoOn }

    var body: some View {
        SheetFrame(planner: planner, title: "Share this day") {
            Text("A link shows the stops and times for 30 days. It never shows where you start.").odyLine()
            // The message strip would say it under the sheet, where nobody can press "Try again".
            if let message = planner.message, message.retry != nil, message.trip == nil {
                WrongText(message.text).padding(.top, 12)
            } else if let problem = app.sendProblem {
                WrongText(problem).padding(.top, 12)
            }
            Button {
                app.dismissSendProblem()
                planner.makeLink()
            } label: { BarLabel(text: waits ? "Working out the new times" : planner.linking ? "Making the link" : "Send a link", symbol: "link") }
                .buttonStyle(OdyButtonStyle(.glow))
                .disabled(waits || planner.linking)
                .background { ShareMenu(handOver: planner.handOver, done: sent) }
                .padding(.vertical, 14)
            Group {
                if let hosted {
                    ListRow(symbol: "person.2", title: "Open your group trip", detail: hosted.name) {
                        planner.closeSheet()
                        Task { await app.trips.open(code: hosted.code) }
                    }
                } else {
                    if let before {
                        ListRow(
                            symbol: "person.2", title: "Send it to \(before.name)", detail: app.isSending ? "Sending the new day." : "The trip goes on with the same people."
                        ) { Task { if await app.sendDay(), planner.sheet == .share { planner.closeSheet() } } }
                        .disabled(app.isSending)
                        Divider1()
                    }
                    ListRow(
                        symbol: "person.2", title: "Go together as a group",
                        detail: before != nil ? "Starts a new trip with a new link."
                            : "Everyone sees this day and, if they want, each other on the map.\(app.trips.isSignedIn ? "" : " You sign in, they don't.")"
                    ) { planner.openSheet(app.trips.isSignedIn ? .tripName : .signIn) }
                    .disabled(app.isSending)
                }
                Divider1()
                ListRow(
                    symbol: "doc.text", title: "Save as PDF", detail: planner.exporting ? "Making it. This takes a few seconds." : "To print, or to read without a signal."
                ) {
                    app.dismissSendProblem()
                    planner.savePdf()
                }
                .disabled(planner.exporting)
            }
            .disabled(waits)
        }
        .onAppear { app.dismissSendProblem() }
        .onDisappear { app.dismissSendProblem() }
    }

    private func sent(_ sent: Bool) {
        planner.handedOver(sent: sent)
        if sent { planner.closeSheet() }
    }
}

#if canImport(UIKit)
/// The phone's own share menu, from where the button is. `ShareLink` has to know the link before it
/// is pressed and does not tell whether something was sent; both are needed here.
struct ShareMenu: UIViewControllerRepresentable {
    let handOver: HandOver?
    let done: (Bool) -> Void

    func makeUIViewController(context: Context) -> UIViewController {
        let anchor = UIViewController()
        anchor.view.backgroundColor = .clear
        anchor.view.isUserInteractionEnabled = false
        anchor.view.accessibilityElementsHidden = true
        return anchor
    }

    func updateUIViewController(_ anchor: UIViewController, context: Context) {
        guard let handOver, anchor.presentedViewController == nil, let item = Self.item(handOver) else { return }
        let menu = UIActivityViewController(activityItems: [item], applicationActivities: nil)
        menu.popoverPresentationController?.sourceView = anchor.view
        menu.popoverPresentationController?.sourceRect = anchor.view.bounds
        menu.completionWithItemsHandler = { _, completed, _, _ in
            if case .pdf = handOver, let file = item as? URL { try? FileManager.default.removeItem(at: file) }
            done(completed)
        }
        // Not from within the update of a view.
        DispatchQueue.main.async {
            guard anchor.presentedViewController == nil, anchor.view.window != nil else { return }
            anchor.present(menu, animated: true)
        }
    }

    /// A file under its own name; it goes when the menu is closed.
    private static func item(_ handOver: HandOver) -> Any? {
        switch handOver {
        case .link(let link): return link.url
        case .pdf(let data, let filename):
            let file = FileManager.default.temporaryDirectory.appending(path: filename)
            do { try data.write(to: file, options: [.atomic, .completeFileProtection]) } catch { return nil }
            return file
        }
    }
}
#else
struct ShareMenu: View {
    let handOver: HandOver?
    let done: (Bool) -> Void
    var body: some View { EmptyView() }
}
#endif

// MARK: - Going together

/// "Go together as a group", signed out. Once it is known who this is, the next question comes by
/// itself: what the trip is called.
struct SignInSheet: View {
    let app: AppModel
    let signIn: SignInFlow

    var body: some View {
        SheetFrame(planner: app.planner, title: "Sign in to start the trip") {
            Text("Only the person who starts a trip signs in. Your day stays right here.").odyLine().padding(.bottom, 16)
            SignInButtons(trips: app.trips, signIn: signIn)
            Text("I keep your name and email for the account.").odyQuiet().padding(.top, 14)
        }
        .onChange(of: app.trips.isSignedIn, initial: true) { _, signedIn in
            if signedIn { app.planner.openSheet(.tripName) }
        }
    }
}

/// The only two ways to sign in: Apple first, Google second, the same size, and both always there.
struct SignInButtons: View {
    let trips: TripModel
    let signIn: SignInFlow

    @ScaledMetric(relativeTo: .body) private var height: CGFloat = 50

    var body: some View {
        VStack(alignment: .leading, spacing: 9) {
            Group {
                // White is the style Apple's guidelines give for a dark background.
                SignInWithAppleButton(.signIn, onRequest: AppleSignIn.configure) { signIn.choose(.apple(AppleSignIn.outcome(of: $0))) }
                    .signInWithAppleButtonStyle(.white)
                    .frame(maxWidth: .infinity)
                    .frame(height: min(height, 64))
                    .clipShape(shape)
                Button { signIn.choose(.google) } label: { google }.buttonStyle(.plain)
            }
            .disabled(trips.busy || signIn.waiting)
            .opacity(trips.busy || signIn.waiting ? 0.6 : 1)
            if let wrong = signIn.problem ?? trips.error { WrongText(wrong) }
        }
        .onAppear { signIn.forget() }
        .onDisappear { signIn.forget() }
    }

    private var shape: RoundedRectangle { RoundedRectangle(cornerRadius: Theme.Radius.button, style: .continuous) }

    /// Google's dark button: #131314, a #8E918F line and #E3E3E3 words, with their mark as they ship
    /// it. Beside Apple's white one it stays quiet.
    private var google: some View {
        HStack(spacing: 10) {
            Image("GoogleMark").resizable().frame(width: 18, height: 18).accessibilityHidden(true)
            // As large as Apple draws its own words in a button of this height.
            Text("Sign in with Google").font(.system(size: min(height, 64) * 0.4, weight: .medium)).foregroundStyle(Color(hex: 0xE3E3E3))
                .lineLimit(1).minimumScaleFactor(0.6)
        }
        .padding(.horizontal, 12)
        .frame(maxWidth: .infinity)
        .frame(height: min(height, 64))
        .background { shape.fill(Color(hex: 0x131314)) }
        .overlay { shape.strokeBorder(Color(hex: 0x8E918F), lineWidth: 1) }
        .contentShape(shape)
    }
}

/// The last question before a group trip. It is filled in, so one tap is enough, and an emptied field
/// means the name that was suggested.
struct TripNameSheet: View {
    let app: AppModel

    @State private var name = ""
    @State private var lastDay = ""
    @FocusState private var isFocused: Bool

    private static let longest = 60

    private var start: (title: String, plan: TripPlan)? { app.groupDay }

    var body: some View {
        SheetFrame(planner: app.planner, title: "What should we call the trip?") {
            Text("Your friends see this name.").odyLine().padding(.bottom, 12)
            OdyTextField(label: "Name of the trip", placeholder: start.map { String($0.title.prefix(Self.longest)) } ?? "", text: $name, isFocused: $isFocused, submit: begin)
                .padding(.trailing, 12)
                .odyField(isFocused: isFocused)
            if let start {
                LastDayField(days: app.trips.lastDays(for: start.plan), timeZone: start.plan.timeZone, day: $lastDay).padding(.top, 14)
                Text("Going for several days? Choose the last one. After it, nobody is shown on the map.").odyQuiet().padding(.top, 6)
            }
            if let error = app.trips.error { WrongText("I couldn't start the trip. \(error)").padding(.top, 10) }
        } foot: {
            Button(app.isSending ? "Starting the trip" : "Agree and start the trip", action: begin).buttonStyle(OdyButtonStyle(.glow)).disabled(app.isSending)
            AgreeLine(by: "starting it")
        }
        .onAppear {
            app.trips.dismissError()
            name = start.map { String($0.title.prefix(Self.longest)) } ?? ""
            lastDay = app.trips.lastDays(for: start?.plan).lowerBound
        }
        .onChange(of: name) { if name.count > Self.longest { name = String(name.prefix(Self.longest)) } }
    }

    private func begin() {
        guard let start else { return }
        let typed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        Task {
            if await app.startTrip(name: typed.isEmpty ? String(start.title.prefix(Self.longest)) : typed, lastDay: lastDay) { app.planner.closeSheet() }
        }
    }
}

/// Dates at the place, whatever calendar day it is where this phone is.
struct LastDayField: View {
    let days: ClosedRange<String>
    let timeZone: String?
    @Binding var day: String

    private var zone: TimeZone { timeZone.flatMap(TimeZone.init(identifier:)) ?? .autoupdatingCurrent }

    var body: some View {
        DatePicker(
            "Last day", selection: Binding { noon(day) } set: { day = WallClock(date: $0, in: zone).dateKey },
            in: noon(days.lowerBound)...noon(days.upperBound), displayedComponents: .date
        )
        .datePickerStyle(.compact)
        .odyFont(16)
        .foregroundStyle(Theme.text)
        .environment(\.timeZone, zone)
    }

    private func noon(_ day: String) -> Date { WallClock(dateKey: day, minutes: 12 * 60).date(in: zone) ?? .now }
}

/// "Change", for the host: beside the last day on the trip's screen.
struct LastDaySheet: View {
    let app: AppModel

    @State private var day = ""

    private var trips: TripModel { app.trips }
    private var zone: String? { trips.trip?.timeZone ?? trips.plan?.timeZone }
    private var days: ClosedRange<String> { trips.lastDays(for: trips.plan, in: zone) }

    var body: some View {
        SheetFrame(planner: app.planner, title: "What is the last day?") {
            Text("After it, nobody is shown on the map.").odyLine().padding(.bottom, 12)
            LastDayField(days: days, timeZone: zone, day: $day)
            if let error = trips.error { WrongText("That didn't work. \(error)").padding(.top, 10) }
        } foot: {
            Button(trips.busy ? "Saving" : "Save", action: save).buttonStyle(OdyButtonStyle(.glow)).disabled(trips.busy)
        }
        .onAppear {
            trips.dismissError()
            let days = days
            day = min(max(trips.trip?.lastDay ?? "", days.lowerBound), days.upperBound)
        }
        .onDisappear { trips.dismissError() }
    }

    private func save() {
        let day = max(day, days.lowerBound)
        Task {
            await trips.changeLastDay(to: day)
            if trips.error == nil { app.planner.closeSheet() }
        }
    }
}
