import AuthenticationServices
import OdysseyKit
import SwiftUI

/// Everything that is needed once or never, so that it is on no other screen.
struct MenuView: View {
    let app: AppModel
    let signIn: SignInFlow

    @Environment(\.openPage) private var openPage
    @Environment(\.dynamicTypeSize) private var typeSize

    private var planner: PlannerModel { app.planner }
    private var trips: TripModel { app.trips }

    /// Not the one that is on screen under the menu: its line would lead nowhere.
    private var others: [Trip] { trips.trips.filter { !(trips.viewing && trips.screen == .trip && $0.code == trips.trip?.code) } }
    private var left: KnownTrip? { trips.left.flatMap { left in trips.trips.contains { $0.code == left.code } ? nil : left } }

    var body: some View {
        SheetFrame(planner: planner, title: "Menu") {
            VStack(alignment: .leading, spacing: 26) {
                if !others.isEmpty || !trips.alsoIn.isEmpty || left != nil { groupTrips }
                if planner.keptUntil != nil {
                    section("Your day") { KeptLine(planner: planner).padding(.vertical, 4) }
                }
                if trips.isSignedIn {
                    section("Your account") { yours(trips.account) }
                } else {
                    section("Sign in") {
                        Text("Only needed to start a group trip.").odyLine().padding(.bottom, 10)
                        SignInButtons(trips: trips, signIn: signIn)
                    }
                }
                section("Units and clock") {
                    setting("Distance", [UnitSystem.imperial, .metric], planner.units, \.label, \.accessibilityName) { planner.setUnits($0) }
                    Divider1()
                    setting("Temperature", [TemperatureUnit.fahrenheit, .celsius], planner.temperatureUnit, \.label, \.accessibilityName) { planner.setTemperatureUnit($0) }
                    Divider1()
                    setting("Clock", [TimeFormat.h12, .h24], planner.timeFormat, \.label, \.accessibilityName) { planner.setTimeFormat($0) }
                }
                section("About Odyssey") {
                    ForEach(InfoPage.allCases) { page in
                        if page != InfoPage.allCases.first { Divider1() }
                        ListRow(title: page.title) { openPage(page) }
                    }
                }
            }
            .padding(.top, 8)
        }
        .task { await trips.menuOpened() }
    }

    private func section(_ title: String, @ViewBuilder _ content: () -> some View) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(title).odyFont(14).foregroundStyle(Theme.textTertiary).accessibilityAddTraits(.isHeader).padding(.bottom, 6)
            content()
        }
    }

    // MARK: Trips

    private var groupTrips: some View {
        section("Your group trips") {
            ForEach(others) { trip in
                if trip.code != others.first?.code { Divider1() }
                ListRow(symbol: "person.2", title: trip.name, detail: trips.line(of: trip)) { open(trip.code) }
            }
            ForEach(trips.alsoIn, id: \.code) { trip in
                if !others.isEmpty || trip.code != trips.alsoIn.first?.code { Divider1() }
                ListRow(symbol: "person.2", title: trip.name, detail: trips.line(of: trip)) { open(trip.code) }
            }
            if let left {
                if !others.isEmpty || !trips.alsoIn.isEmpty { Divider1() }
                ListRow(symbol: "person.2", title: left.name, detail: "You left this trip. You can join again.") { open(left.code) }
            }
        }
    }

    private func open(_ code: String) {
        planner.closeSheet()
        app.links.close()
        Task { await trips.open(code: code) }
    }

    // MARK: Account

    /// Nil = there is a sign-in on this phone, and nobody could be asked yet whose it is.
    private func yours(_ account: Account?) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(account.map { "\($0.displayName), signed in with \($0.provider == "apple" ? "Apple" : "Google")" } ?? "You are signed in.").odyLine()
            Button("Sign out", action: signOut).buttonStyle(LinkButtonStyle())
            if planner.keptUntil != nil {
                Text("This also clears the day kept on this \(DeviceName.current).").odyQuiet().padding(.top, -6).padding(.bottom, 6)
            }
            Button("Delete my account") { planner.openSheet(.deleteAccount) }.buttonStyle(LinkButtonStyle(color: Theme.warning))
        }
    }

    private func signOut() {
        let inTrip = trips.trip != nil || trips.opened != nil
        Task {
            await trips.signOut()
            planner.tell(Message(text: inTrip ? "You are signed out. Your group trip is closed on this \(DeviceName.current)." : "You are signed out.", seconds: 6))
        }
    }

    // MARK: Units

    private func setting<Value: Hashable>(
        _ name: String, _ choices: [Value], _ now: Value, _ label: KeyPath<Value, String>, _ spoken: KeyPath<Value, String>, _ set: @escaping (Value) -> Void
    ) -> some View {
        let layout = typeSize.stacksButtons ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            Text(name).odyFont(15).foregroundStyle(Theme.text).frame(maxWidth: .infinity, alignment: .leading).accessibilityHidden(true)
            HStack(spacing: 0) {
                ForEach(choices, id: \.self) { value in
                    let shape = RoundedRectangle(cornerRadius: Theme.Radius.small, style: .continuous)
                    let isNow = value == now
                    Button { set(value) } label: {
                        Text(value[keyPath: label]).odyFont(14, .medium).foregroundStyle(isNow ? Theme.accentText : Theme.textTertiary)
                            .lineLimit(1).fixedSize()
                            .padding(.horizontal, 12)
                            .frame(minWidth: 62, minHeight: Theme.hitTarget)
                            .background { shape.fill(isNow ? Theme.accent(0.2) : .clear) }
                            .overlay { shape.strokeBorder(isNow ? Theme.accent : .clear, lineWidth: 1) }
                            .contentShape(shape)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("\(name): \(value[keyPath: spoken])")
                    .accessibilityAddTraits(isNow ? .isSelected : [])
                }
            }
            .background { RoundedRectangle(cornerRadius: Theme.Radius.small, style: .continuous).strokeBorder(Theme.hairline(0.14), lineWidth: 1) }
        }
        .padding(.vertical, 3)
    }
}

/// Behind "Delete my account".
struct DeleteAccountSheet: View {
    let app: AppModel

    @Environment(\.authorizationController) private var authorizationController
    @Environment(\.openURL) private var openURL

    var body: some View {
        SheetFrame(planner: app.planner, title: "Delete your account?") {
            Text("Your account and the trips you started are deleted at once, and you leave the trips you joined. This can't be undone.").odyLine()
            if app.planner.keptUntil != nil {
                Text("This also clears the day kept on this \(DeviceName.current).").odyLine().padding(.top, 8)
            }
            if app.trips.confirmsWithApple { Text("Apple asks you first whether it's you.").odyLine().padding(.top, 8) }
            if let error = app.trips.error { WrongText("Your account is still there. \(error)").padding(.top, 10) }
        } foot: {
            Button("Keep my account") { app.planner.closeSheet() }.buttonStyle(OdyButtonStyle())
            Button(app.isAskingApple ? "Waiting for Apple" : "Delete it", action: delete).buttonStyle(OdyButtonStyle(.danger)).disabled(app.trips.busy || app.isAskingApple)
        }
        .onAppear { app.trips.dismissError() }
        .onDisappear { app.trips.dismissError() }
    }

    private func delete() {
        Task {
            await app.deleteAccount { await AppleSignIn.confirm(with: authorizationController) } open: { openURL($0) }
        }
    }
}
