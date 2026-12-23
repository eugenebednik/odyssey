import OdysseyKit
import SwiftUI

/// Every sheet of the app: the system's own, as high as what is in it. The planner says which; when
/// one leads to the next, it changes where it stands.
struct ChoiceSheets: View {
    let app: AppModel
    let signIn: SignInFlow
    let sheet: Sheet

    private var planner: PlannerModel { app.planner }

    var body: some View {
        Group {
            switch sheet {
            case .where: WhereSheet(planner: planner)
            case .when: WhenSheet(planner: planner)
            case .reach: ReachSheet(planner: planner)
            case .mode: ModeSheet(planner: planner)
            case .newDay: NewDaySheet(planner: planner)
            // A phone hands the link to its own menu, so there is no "The link is copied" to show.
            case .share, .sent: ShareSheet(app: app)
            case .signIn: SignInSheet(app: app, signIn: signIn)
            case .tripName: TripNameSheet(app: app)
            case .menu: MenuView(app: app, signIn: signIn)
            case .deleteAccount: DeleteAccountSheet(app: app)
            case .leaveTrip, .endTrip, .removePlan: TripQuestionSheet(app: app, sheet: sheet)
            }
        }
        .id(sheet)
    }
}

/// A title with a cross, what there is to choose, and under it the one button when there is one.
struct SheetFrame<Content: View, Foot: View>: View {
    let planner: PlannerModel
    let title: String
    /// What has just been opened further down, by its id.
    var opened: String?
    @ViewBuilder let content: Content
    @ViewBuilder let foot: Foot

    @Environment(\.windowFrame) private var window
    @State private var heights = (head: CGFloat(0), body: CGFloat(0), foot: CGFloat(0))

    var body: some View {
        VStack(spacing: 0) {
            HStack(alignment: .top, spacing: 8) {
                Text(title).odyHeading(20).accessibilityAddTraits(.isHeader).padding(.top, 11).frame(maxWidth: .infinity, alignment: .leading)
                Button { planner.closeSheet() } label: {
                    Image(systemName: "xmark").odyFont(16).foregroundStyle(Theme.textTertiary)
                        .frame(minWidth: Theme.hitTarget, minHeight: Theme.hitTarget)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Close")
            }
            .padding(EdgeInsets(top: 14, leading: 20, bottom: 6, trailing: 10))
            .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { heights.head = $0 }

            ScrollViewReader { reader in
                ScrollView {
                    VStack(alignment: .leading, spacing: 0) { content }
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .padding(EdgeInsets(top: 2, leading: 20, bottom: 16, trailing: 20))
                        .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { heights.body = $0 }
                }
                .onChange(of: opened) {
                    guard let opened else { return }
                    Task {
                        // Once the sheet has its new height.
                        try? await Task.sleep(for: .milliseconds(80))
                        reader.scrollTo(opened)
                    }
                }
            }
            .scrollBounceBehavior(.basedOnSize)
            .scrollDismissesKeyboard(.interactively)

            VStack(spacing: 6) { foot }
                .padding(.horizontal, 20)
                .onGeometryChange(for: CGFloat.self) { $0.size.height } action: { heights.foot = $0 }
        }
        .padding(.bottom, 10)
        .background { Theme.panelSolid.ignoresSafeArea() }
        .overlay(alignment: .top) { AccentHairline().padding(.horizontal, 24) }
        .fitsSheet(to: heights.head + heights.body + heights.foot + 10, of: window)
    }
}

extension SheetFrame where Foot == EmptyView {
    init(planner: PlannerModel, title: String, @ViewBuilder content: () -> Content) {
        self.init(planner: planner, title: title, opened: nil, content: content) { EmptyView() }
    }
}

private extension View {
    func fitsSheet(to height: CGFloat, of window: WindowFrame) -> some View {
        #if os(iOS)
        // Never quite all of the screen while it fits: what it is about stays in sight behind it.
        let most = window.size.height - window.insets.top - 10
        return presentationDetents([height > 0 && height + window.insets.bottom < most ? .height(height) : .large])
            .presentationCornerRadius(Theme.Radius.sheet)
            .presentationDragIndicator(.hidden)
            .presentationBackground(Theme.panelSolid)
            .fitsDialog()
        #else
        return self
        #endif
    }

    /// On an iPad a sheet is a dialog in the middle: as high as what is in it there too.
    @ViewBuilder
    func fitsDialog() -> some View {
        #if os(iOS)
        if #available(iOS 18, *) { presentationSizing(.form.fitted(horizontal: false, vertical: true)) } else { self }
        #else
        self
        #endif
    }
}

// MARK: - Where

/// Another place for the same words.
struct WhereSheet: View {
    let planner: PlannerModel

    var body: some View {
        SheetFrame(planner: planner, title: WhereForm.title(planner)) {
            Text(line).odyLine().padding(.bottom, 16)
            WhereForm(planner: planner)
        }
    }

    private var line: String {
        if planner.choices != nil { return "There is more than one." }
        let now = planner.place?.longName.map { "Now: \($0)." } ?? "Now: where you are."
        let words = planner.screen == .pick ? planner.wordsOnScreen : ""
        return words.isEmpty ? now : "\(now) I'll look for \"\(words)\" at the new place."
    }
}

// MARK: - When

/// Always the clock of the place. Three answers are one tap; any other day or time has the system's
/// own fields, and one button.
struct WhenSheet: View {
    let planner: PlannerModel

    @Environment(\.windowFrame) private var window
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var own = false
    @State private var moment = Date()
    @State private var wrong: String?

    private var zone: TimeZone { planner.zone.flatMap(TimeZone.init(identifier:)) ?? .autoupdatingCurrent }
    private func text(_ time: WallClock) -> String { time.clockText(planner.timeFormat) }

    var body: some View {
        let now = planner.localNow
        let chosen: WallClock? = if case .at(let time) = planner.when { time } else { nil }
        let evening = now.thisEvening, morning = now.tomorrowMorning
        SheetFrame(planner: planner, title: "When do you want to go?", opened: own ? "own" : nil) {
            if planner.zoneDiffers {
                Text("Times are \(planner.placeName.map { "\($0) time" } ?? "the time there"). It's \(text(now)) there now.").odyLine().padding(.bottom, 12)
            }
            VStack(spacing: 7) {
                OptionButton(label: "Now", detail: text(now), chosen: chosen == nil && !own) { choose(.now) }
                if let evening {
                    OptionButton(label: "This evening", detail: text(evening), chosen: chosen == evening && !own) { choose(.at(evening)) }
                }
                OptionButton(label: "Tomorrow morning", detail: text(morning), chosen: chosen == morning && !own) { choose(.at(morning)) }
                if own {
                    fields.padding(.top, 8).id("own")
                } else {
                    OptionButton(label: "Another day or time", detail: "Choose from the calendar") { own = true }
                }
            }
        } foot: {
            // Below what scrolls: sideways there is not room for all of it at once.
            if own {
                if let wrong { WrongText(wrong).frame(maxWidth: .infinity, alignment: .leading) }
                Button("Use this time") { choose(.at(WallClock(date: moment, in: zone))) }.buttonStyle(OdyButtonStyle(.glow))
            }
        }
        .onAppear {
            // Neither of the ones with a name: then the fields show it.
            own = chosen != nil && chosen != evening && chosen != morning
            moment = ((own ? chosen : nil) ?? now.anotherTime).date(in: zone) ?? .now
        }
    }

    private var fields: some View {
        let row = window.sideways && !typeSize.stacksButtons ? AnyLayout(HStackLayout(spacing: 28)) : AnyLayout(VStackLayout(spacing: 10))
        return row {
            let first = WallClock(dateKey: planner.today, minutes: 0).date(in: zone) ?? .now
            DatePicker("Day", selection: $moment, in: first...first.addingTimeInterval(365 * 86_400), displayedComponents: .date)
            DatePicker("Time", selection: $moment, displayedComponents: .hourAndMinute)
        }
        .datePickerStyle(.compact)
        .odyFont(16)
        .foregroundStyle(Theme.text)
        .environment(\.timeZone, zone)
        .environment(\.locale, planner.timeFormat.locale(basedOn: .autoupdatingCurrent))
        .onChange(of: moment) { wrong = nil }
    }

    private func choose(_ next: When) {
        let onList = planner.screen == .pick
        guard planner.setWhen(next) else {
            wrong = "That time has passed. Choose a later one."
            AccessibilityNotification.Announcement(wrong ?? "").post()
            return
        }
        // On the list only the hours change, which nobody hears.
        if onList {
            let text = if case .at(let time) = next { Format.whenInSentence(time, now: planner.localNow, planner.timeFormat) } else { "this moment" }
            AccessibilityNotification.Announcement("Hours are now for \(text).").post()
        }
    }
}

// MARK: - How far

/// In minutes: people know how long they want to walk, not how many miles. One tap says both the
/// distance and how to get there, and looks for the same words again.
struct ReachSheet: View {
    let planner: PlannerModel

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        SheetFrame(planner: planner, title: "How far can it be?") {
            ForEach(TravelMode.allCases, id: \.self) { mode in
                HStack(spacing: 8) {
                    Image(systemName: mode.symbolName).odyFont(14).foregroundStyle(Theme.accentTextStrong).accessibilityHidden(true)
                    Text(mode.label).odyFont(14.5).foregroundStyle(Theme.textSecondary)
                }
                .accessibilityElement(children: .combine)
                .accessibilityAddTraits(.isHeader)
                .padding(.top, mode == .walk ? 6 : 18)
                .padding(.bottom, 8)
                LazyVGrid(columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: typeSize.fillsScreen ? 1 : typeSize.stacksCells ? 2 : 4), spacing: 8) {
                    ForEach(Reach.all.filter { $0.mode == mode }, id: \.self) { reach in
                        OptionButton(
                            label: "\(reach.minutes) min", detail: Format.distance(meters: reach.meters, unit: planner.units.distanceUnit), chosen: reach == planner.reach, centered: true
                        ) { planner.setReach(reach) }
                    }
                }
            }
            if !planner.picks.isEmpty {
                Text(planner.picks.count == 1 ? "Your place stays in your day." : "Your \(planner.picks.count) places stay in your day.").odyQuiet().padding(.top, 14)
            }
        }
    }
}

// MARK: - Getting around

/// On foot or by car, for the day on screen. It gets new times at once.
struct ModeSheet: View {
    let planner: PlannerModel

    var body: some View {
        SheetFrame(planner: planner, title: "How do you get around?") {
            VStack(spacing: 8) {
                ForEach(TravelMode.allCases, id: \.self) { mode in
                    OptionButton(label: mode.label, symbol: mode.symbolName, chosen: planner.mode == mode) { planner.setDayMode(mode) }
                }
            }
        }
    }
}

// MARK: - A new day

/// A day can only be in one area. What somebody picked is never thrown away without asking.
struct NewDaySheet: View {
    let planner: PlannerModel
    /// As it was asked: the answer clears them while the sheet is still sliding away.
    @State private var asked: (there: String?, old: String, count: Int)

    init(planner: PlannerModel) {
        self.planner = planner
        let city = planner.place?.city?.trimmingCharacters(in: .whitespaces)
        _asked = State(initialValue: (
            planner.pendingPlace?.shortName, city.flatMap { $0.isEmpty ? nil : $0 } ?? planner.placeName ?? "the first area", planner.picks.count
        ))
    }

    var body: some View {
        SheetFrame(planner: planner, title: asked.there.map { "Start a new day in \($0)?" } ?? "Start a new day where you are?") {
            Text("\(asked.there.map { "\($0) is" } ?? "You are") far from the \(asked.count == 1 ? "place" : "\(asked.count) places") you picked in \(asked.old). A day can only be in one area.").odyLine()
        } foot: {
            Button(asked.there.map { "Start a new day in \($0)" } ?? "Start a new day here") { planner.startNewDay() }.buttonStyle(OdyButtonStyle(.glow))
            Button("Keep my day in \(asked.old)") { planner.keepDay() }.buttonStyle(OdyButtonStyle(.quiet))
        }
    }
}
