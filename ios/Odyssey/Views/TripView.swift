import OdysseyKit
import SwiftUI

/// The page behind a trip's link. Whoever is in the trip sees it at once, everybody else the
/// invitation, and a link that leads nowhere says so before anybody types a name for it.
struct TripPage: View {
    let app: AppModel

    @Environment(\.windowFrame) private var window
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.openURL) private var openURL
    @State private var camera = MapCameraModel()
    @State private var size = PanelSize.half
    /// Pressed on the map: it is brought into view in the panel.
    @State private var open: String?
    /// "Show" beside a name: the map is about this person until something else is asked for.
    @State private var person: String?
    /// "Show everyone": also somebody who is far from the group's day.
    @State private var everyone = false
    /// They were in it a moment ago: for them it is no invite that does not work.
    @State private var wasIn = false

    private var planner: PlannerModel { app.planner }
    private var trips: TripModel { app.trips }

    private var page: TripScreen { trips.screen }

    var body: some View {
        Group {
            if page == .trip, let trip = trips.trip { inside(trip) } else { outside }
        }
        .onChange(of: page, initial: true) { _, now in
            switch now {
            case .opening: wasIn = false
            case .trip:
                wasIn = true
                // It has been done, whichever way. What the trip itself has to say came with it, and stays.
                if planner.message?.action?.label == TripModel.joinAgain { planner.dismissMessage() }
            // The page says it itself.
            case .dead: if wasIn { planner.dismissMessage() }
            // Left, ended or signed out of.
            case .gone: trips.leaveView()
            case .invite, .failed: break
            }
        }
    }

    // MARK: In it

    private func inside(_ trip: Trip) -> some View {
        PanelFrame(
            message: app.message, shape: .sheet, scene: scene, camera: camera, step: "trip \(trip.code)", share: (0.62, 0.66), size: $size, open: open,
            hasBar: trips.next != nil, onPress: press
        ) {
            StepBar(planner: planner, title: trip.name, ownDay: planner.day != nil || !planner.picks.isEmpty ? { myDay() } : nil)
        } content: {
            TripView(app: app, trip: trip, showPerson: show, showEveryone: showEveryone, showStop: showStop)
        } bar: {
            switch trips.next {
            case .ownDay: BottomBar(text: app.hasOwnDay ? "Back to my day" : "Plan a day of my own") { app.planAnotherDay() }
            case .firstDay: BottomBar(text: "Plan a day") { app.planAnotherDay() }
            case .nextDay: BottomBar(text: "Plan the next day") { app.planAnotherDay() }
            case .invite:
                InviteLink(trip: trip) { BarLabel(text: "Send the invite", symbol: Symbols.share) }
                    .buttonStyle(OdyButtonStyle(.glow, minHeight: window.sideways ? 46 : 50))
            case .directions(let card):
                BottomBar(
                    text: card.isNext ? "Directions to the group" : "Directions to stop \(card.number)", detail: card.stop.name, symbol: Symbols.directions
                ) { if let url = card.directions { openURL(url) } }
            case nil: EmptyView()
            }
        }
        // "Look": the day may be further down than what is on screen.
        .onChange(of: app.looksAtDay, initial: true) { _, looks in
            guard looks else { return }
            // From nothing, so that it is brought into view a second time as well.
            open = nil
            Task { open = TripView.reportedDay }
            app.dayWasShown()
        }
        .onChange(of: trip.sharedPlan?.setAt) {
            person = nil
            everyone = false
        }
        // Where this phone is comes in a moment after the stops, and belongs in view like the others.
        .onChange(of: scene?.marks.isEmpty) {
            guard !camera.hasPannedAway else { return }
            camera.show(scene)
            camera.showAll()
        }
        // Gone from the map, so there is nobody to show.
        .onChange(of: trips.pins.map(\.id)) { _, ids in if let person, !ids.contains(person) { self.person = nil } }
    }

    private var scene: MapScene? {
        guard var scene = app.mapScene(compact: !window.wide) else { return nil }
        if let person, let at = trips.pins.first(where: { $0.id == person })?.position?.coordinate {
            scene.focus = MapScene.focus(on: person)
            scene.fit = [at]
        } else if everyone {
            scene.fit = scene.pins.map(\.at) + scene.people.map(\.at) + scene.marks.map(\.at)
        }
        return scene
    }

    private func myDay() {
        leave()
        OwnDay.open(planner)
    }

    /// The trip goes on; only its page is closed.
    private func leave() { trips.leaveView() }

    /// Out from under a sheet that covers all of the map.
    private func showMap() {
        if size == .full { size = typeSize.fillsScreen ? .map : .half }
    }

    private func show(_ id: String) {
        person = id
        everyone = false
        showMap()
        // Also when it is the one that is shown already, and the map was moved since.
        camera.show(scene)
        camera.showAll()
    }

    private func showEveryone() {
        person = nil
        everyone = true
        showMap()
        camera.show(scene)
        camera.showAll()
    }

    private func showStop(_ index: Int) {
        person = nil
        everyone = false
        open = TripView.card(index)
        Task { await trips.showStop(index) }
    }

    private func press(_ id: String) {
        if let index = trips.stopRows.first(where: { "stop-\($0.index)" == id })?.index { return showStop(index) }
        guard trips.pins.contains(where: { $0.id == id }) else { return }
        open = id
        show(id)
    }

    // MARK: Not in it

    private var outside: some View {
        PanelFrame(message: app.message, shape: .middle, camera: camera, step: "\(page)", size: $size, hasBar: false) {
            EmptyView()
        } content: {
            switch page {
            case .invite(let code): InviteView(trips: trips, code: code) { app.back() }
            case .failed:
                Notice(title: "I couldn't open this trip", text: trips.error, button: "Try again", out: (OwnDay.title(planner), leave)) { Task { await trips.retry() } }
            case .dead where wasIn && trips.removed:
                Notice(title: "You're not in this trip any more", text: "Your name and your place on the map are deleted.", button: OwnDay.title(planner), action: leave)
            case .dead where wasIn && trips.trip == nil:
                Notice(title: trips.endedByHost ? "The host ended this trip" : "This trip has ended", text: "Everyone's place on the map is deleted, and the link doesn't work any more.", button: OwnDay.title(planner), action: leave)
            case .dead:
                Notice(
                    title: "This invite doesn't work any more", text: "The trip has ended, or part of the link is missing. Ask your friend to send it again.",
                    button: OwnDay.title(planner), action: leave
                )
            case .opening, .trip, .gone: Notice(title: "Opening the trip")
            }
        } bar: {
            EmptyView()
        }
    }
}

/// The way from somebody else's day or trip to this person's own. Whoever has one goes back to it,
/// rather than being asked to make one.
@MainActor
enum OwnDay {
    static func title(_ planner: PlannerModel) -> String { planner.day != nil ? "Back to my day" : "Plan a day of my own" }

    static func open(_ planner: PlannerModel) {
        if planner.day != nil, planner.canOpen(.day) { planner.goTo(.day) }
    }
}

/// A page with one thing to say and one thing to do; without the button, something is on its way.
struct Notice: View {
    let title: String
    var text: String?
    var button: String?
    /// The quiet way out, where the button only tries again: an app has no Back of a browser.
    var out: (title: String, action: () -> Void)?
    var action: () -> Void = {}

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            BrandLine().padding(.bottom, 14)
            Text(title).odyHeading().stepHeading()
            if let text { Text(text).odyLine().padding(.top, 4) }
            if let button {
                Button(button, action: action).buttonStyle(OdyButtonStyle(.glow)).padding(.top, 18)
                if let out { Button(out.title, action: out.action).buttonStyle(LinkButtonStyle()).padding(.top, 6) }
            } else {
                BusyLine().padding(.top, 16)
            }
        }
    }
}

/// The phone's own menu with the link of the trip.
struct InviteLink<Label: View>: View {
    let trip: Trip
    @ViewBuilder let label: Label

    var body: some View {
        if let url = trip.shareURL {
            ShareLink(item: url, subject: Text(trip.name), message: Text("Join \(trip.name) on Odyssey")) { label }
        }
    }
}

/// A group trip, from the most to the least urgent: where the group is next, whether the others see
/// this person, who is in it, the rest of the day, and the ways out.
struct TripView: View {
    let app: AppModel
    let trip: Trip
    let showPerson: (String) -> Void
    let showEveryone: () -> Void
    let showStop: (Int) -> Void

    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.openURL) private var openURL

    private var planner: PlannerModel { app.planner }
    private var trips: TripModel { app.trips }
    private var ownDay: Bool { planner.day != nil || !planner.picks.isEmpty }

    static func card(_ index: Int) -> String { "card-\(index)" }
    static let reportedDay = "reported-day"

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if trips.over {
                card {
                    name("The trip is over")
                    Text("Nobody is on the map any more.").odyLine()
                    if trip.youAreHost {
                        SentenceWithLink(text: "Going on?", link: "Change the last day.", color: Theme.textTertiary, size: 14) { planner.openSheet(.lastDay) }.padding(.top, 4)
                    }
                }
            } else {
                nextStop
                if let clock = trips.clockThere { Text(clock).odyQuiet().padding(.top, 8).padding(.horizontal, 14) }
                SharingSwitch(trips: trips).padding(.top, 10)
            }
            lastDay.padding(.top, 10)
            if let error = trips.error, planner.sheet == nil {
                ProblemBox {
                    Text("That didn't work. \(error)").odyFont(14).lineSpacing(2).foregroundStyle(Theme.textSecondary).fixedSize(horizontal: false, vertical: true)
                    if trips.canRetry { Button("Try again") { Task { await trips.retry() } }.buttonStyle(LinkButtonStyle()) }
                }
                .padding(.top, 10)
            }
            people.padding(.top, 20)
            if !trips.stopRows.isEmpty { day.padding(.top, 20) }
            waysOut.padding(.top, 18)
        }
    }

    // MARK: The card

    private var nextStop: some View {
        let looked = trips.dayDone ? trips.card : nil
        return card {
            if trips.awaitsNextDay {
                name("This day is over")
                Text("The next one shows here once it is added.").odyLine()
            } else if trips.next == .firstDay {
                name("No plan yet")
                Text("Plan a day and send it to the group.").odyLine()
            } else if trips.alone, trips.dayDone || trips.card?.isNext != false {
                name("Your trip is ready")
                Text("Send the link to the people coming with you. They only type a name.").odyLine()
            } else if trips.dayDone {
                name("The day is done")
            } else if let card = trips.card {
                Text(card.isNext ? "Next stop for everyone" : "Stop \(card.number)").odyQuiet()
                name(card.stop.name)
                if let range = range(card) { range.odyLine() }
                if card.far, trips.mode == .drive, let way = card.way {
                    // Further than a car goes in three hours is no way on foot.
                    Text(way).odyFont(14).foregroundStyle(Theme.textTertiary)
                } else if card.way != nil || trips.routing {
                    let other: TravelMode = trips.mode == .walk ? .drive : .walk
                    SentenceWithLink(text: card.way ?? "Working out your way.", link: other == .drive ? "Go by car" : "Go on foot", color: Theme.textTertiary, size: 14) {
                        Task { await trips.setMode(other) }
                    }
                }
            } else {
                name("No plan yet")
                Text("It shows here by itself when someone adds one.").odyLine()
            }
            if let looked { lookedAt(looked) }
        }
        .scrollRow(Self.card(trips.card?.index ?? -1))
        .focusTarget(.item(Self.card(trips.card?.index ?? -1)))
    }

    /// A stop of a day that is over, to look back at: what is to be done next stays the same.
    @ViewBuilder
    private func lookedAt(_ card: TripCard) -> some View {
        Divider1().padding(.vertical, 8)
        Text("Stop \(card.number)").odyQuiet()
        Text(card.stop.name).odyFont(16.5, .medium).foregroundStyle(Theme.text).fixedSize(horizontal: false, vertical: true).accessibilityAddTraits(.isHeader)
        if let range = range(card) { range.odyLine() }
        if let url = card.directions {
            Button { openURL(url) } label: { Label("Directions", systemImage: Symbols.directions).labelStyle(TightLabelStyle()) }
                .buttonStyle(LinkButtonStyle())
                .padding(.bottom, -8)
        }
    }

    private func card(@ViewBuilder _ content: () -> some View) -> some View {
        let shape = RoundedRectangle(cornerRadius: 16, style: .continuous)
        return VStack(alignment: .leading, spacing: 3, content: content)
            .padding(EdgeInsets(top: 12, leading: 14, bottom: 13, trailing: 14))
            .frame(maxWidth: .infinity, alignment: .leading)
            .background { shape.fill(Theme.accent(0.07)) }
            .overlay { shape.strokeBorder(Theme.accent(0.55), lineWidth: 1) }
    }

    /// The same date for everybody, in every country. Only the host can move it.
    @ViewBuilder
    private var lastDay: some View {
        let text = "Last day: \(trip.lastDay.map(CalendarDay.text) ?? "not set")"
        if trip.youAreHost {
            SentenceWithLink(text: text, link: "Change", color: Theme.textTertiary, size: 14) { planner.openSheet(.lastDay) }
        } else if trip.lastDay != nil {
            Text(text).odyFont(14).foregroundStyle(Theme.textTertiary)
        }
    }

    private func name(_ text: String) -> some View {
        Text(text).odyHeading(19).stepHeading()
    }

    private func range(_ stop: TripStop) -> String? {
        guard let arrive = stop.arrive, let depart = stop.depart else { return nil }
        return Format.clockRange(arrive, depart, planner.timeFormat)
    }

    private func range(_ card: TripCard) -> Text? {
        guard let range = range(card.stop) else { return nil }
        let done = trips.stopRows.first { $0.index == card.index }?.state == .done
        // Without the day, somebody would set out for tomorrow's stop now.
        let day = trips.plan?.date.flatMap { $0 == trips.today ? nil : "\(CalendarDay.text($0)), " } ?? ""
        return Text(done ? "The group was there " : "The group is there ") + Text(day + range).fontWeight(.semibold).foregroundStyle(Theme.text) + Text(".")
    }

    // MARK: Who is in it

    private var people: some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack {
                Text(Format.plural(trip.members.count, "person", "people")).odyHeading(16.5).accessibilityAddTraits(.isHeader).frame(maxWidth: .infinity, alignment: .leading)
                if trips.pins.count >= 2 { Button("Show everyone", action: showEveryone).buttonStyle(LinkButtonStyle()).fixedSize() }
            }
            .frame(minHeight: Theme.hitTarget)
            ForEach(trips.members) { member in
                if member.id != trips.members.first?.id { Divider1() }
                row(member).scrollRow(member.id)
            }
            // Alone, it is what the bar is for.
            if !trips.over, trips.next != .invite {
                if trips.inviteOpen {
                    InviteLink(trip: trip) { Label("Invite more people", systemImage: "plus").labelStyle(TightLabelStyle()) }.buttonStyle(LinkButtonStyle())
                } else if trip.youAreHost {
                    SentenceWithLink(text: "The link lets nobody new in.", link: "Let people join again", color: Theme.textTertiary, size: 14, isEnabled: !trips.busy) {
                        Task { await trips.openInvite() }
                    }
                    .padding(.top, 8)
                }
            }
        }
    }

    private func row(_ member: TripMember) -> some View {
        HStack(spacing: 0) {
            shown(member)
            if !trips.over {
                if !member.isYou {
                    Button { app.openPerson(member.id) } label: {
                        Image(systemName: "ellipsis").odyFont(16).foregroundStyle(Theme.textTertiary)
                            .frame(minWidth: Theme.hitTarget, minHeight: Theme.hitTarget)
                            .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("More about \(member.displayName)")
                    .padding(.trailing, -10)
                } else if trips.members.count > 1 {
                    // "Show" stands under the others all the same.
                    Color.clear.frame(width: Theme.hitTarget - 10, height: 1).accessibilityHidden(true)
                }
            }
        }
    }

    /// Somebody who is not on the map cannot be shown there, so they are no button.
    @ViewBuilder
    private func shown(_ member: TripMember) -> some View {
        if member.position != nil {
            Button { showPerson(member.id) } label: { face(member, "Show") }
                .buttonStyle(.plain)
                .accessibilityLabel([member.title, member.status, reported(member)].compactMap { $0 }.joined(separator: ", "))
                .accessibilityHint("Shows this person on the map")
                .focusTarget(.item(member.id))
        } else {
            face(member, nil).accessibilityElement(children: .combine)
        }
    }

    private func reported(_ member: TripMember) -> String? { ReportReason.reported(member.reports).map { "Reported: \($0)" } }

    private func face(_ member: TripMember, _ action: String?) -> some View {
        HStack(spacing: 12) {
            Text(member.displayName.trimmingCharacters(in: .whitespaces).first.map { String($0).uppercased() } ?? "?")
                .font(.system(size: 14, weight: .medium))
                .foregroundStyle(action == nil ? Theme.textTertiary : Theme.accentText)
                .frame(width: 32, height: 32)
                .background { Circle().fill(Theme.badgeFill) }
                .overlay { Circle().strokeBorder(action == nil ? Theme.off : Theme.accent, lineWidth: 1.3) }
                .accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 1) {
                Text(member.title).odyFont(15, .medium).foregroundStyle(Theme.text)
                Text(member.status).odyQuiet()
                if let reported = reported(member) { Text(reported).odyFont(13).foregroundStyle(Theme.warning) }
            }
            .multilineTextAlignment(.leading)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: .leading)
            if let action { Text(action).odyFont(14, .medium).foregroundStyle(Theme.accentTextStrong).fixedSize() }
        }
        .padding(.vertical, 7)
        .frame(minHeight: 50)
        .contentShape(Rectangle())
    }

    // MARK: The day

    private var day: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text(trips.plan?.date.map { "The day, \(CalendarDay.text($0))" } ?? "The day").odyHeading(16.5).accessibilityAddTraits(.isHeader).padding(.bottom, 6)
            if let reported = ReportReason.reported(trip.sharedPlan?.reports) {
                ProblemBox {
                    Text("This day was reported: \(reported).").odyFont(14).lineSpacing(2).foregroundStyle(Theme.textSecondary).fixedSize(horizontal: false, vertical: true)
                        .focusTarget(.item(Self.reportedDay))
                    Button("Take this day off the trip") { planner.openSheet(.removePlan) }.buttonStyle(LinkButtonStyle())
                    Button("Keep it") { Task { await trips.dismissReports(nil) } }.buttonStyle(LinkButtonStyle()).disabled(trips.busy)
                }
                .padding(.bottom, 6)
                .scrollRow(Self.reportedDay)
            }
            ForEach(trips.stopRows) { row in
                let shape = RoundedRectangle(cornerRadius: 12, style: .continuous)
                let when = [range(row.stop), row.state == .done ? "done" : row.state == .next ? "next" : nil].compactMap { $0 }.joined(separator: ", ")
                Button { showStop(row.index) } label: {
                    HStack(spacing: 12) {
                        NumberBadge(text: "\(row.number)", lit: row.shown)
                        VStack(alignment: .leading, spacing: 1) {
                            Text(row.stop.name).odyFont(15, .medium).foregroundStyle(row.state == .done ? Theme.textTertiary : Theme.text)
                            if !when.isEmpty { Text(when).odyQuiet() }
                        }
                        .multilineTextAlignment(.leading)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    .padding(8)
                    .frame(minHeight: 50)
                    .background { shape.fill(row.shown ? Theme.accent(0.1) : .clear) }
                    .contentShape(shape)
                }
                .buttonStyle(.plain)
                .accessibilityLabel("Stop \(row.number), \(row.stop.name). \(when)")
                .accessibilityHint(trips.over ? "Shows it on the map" : "Shows it at the top")
                .accessibilityAddTraits(row.shown ? .isSelected : [])
            }
            .padding(.horizontal, -8)
        }
    }

    // MARK: The ways out

    private var waysOut: some View {
        VStack(alignment: .leading, spacing: 0) {
            if !trip.youAreHost, !ownDay, !trips.over { Button(OwnDay.title(planner)) { trips.leaveView() } }
            if trips.canTakeOff { Button("Take this day off the trip") { planner.openSheet(.removePlan) } }
            if trips.canReportDay { Button("Report this day") { planner.openSheet(.reportDay) } }
            if trip.youAreHost {
                Button("End the trip for everyone") { planner.openSheet(.endTrip) }
            } else {
                Button("Leave the trip") { planner.openSheet(.leaveTrip) }
            }
        }
        .buttonStyle(LinkButtonStyle(color: Theme.textTertiary))
    }
}

/// "Show me on the map". It shows what the others see, not what was pressed: "You're on the map"
/// only once the server says so, and until it says otherwise.
struct SharingSwitch: View {
    let trips: TripModel

    @Environment(\.openURL) private var openURL
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    private struct Look {
        let title: String
        let line: String
        let isOn: Bool
        var waits = false
        var warns = false
    }

    private var now: Look {
        switch trips.switchState {
        case .off: Look(title: "Show me on the map", line: "Off. The others see only your name.", isOn: false)
        case .waiting: Look(title: "Show me on the map", line: "Finding you. Nobody sees you yet.", isOn: false, waits: true)
        case .on: Look(title: "You're on the map", line: "The others see you while Odyssey is open, until the trip is over.", isOn: true)
        case .paused: Look(title: "You're on the map", line: "Paused: no signal. The others don't see you right now.", isOn: true, waits: true)
        case .old:
            Look(title: "Show me on the map", line: "Off since Odyssey was closed. The others see your last place until \(trips.seenUntil ?? "it is 5 minutes old").", isOn: false)
        case .blocked: Look(title: "Show me on the map", line: "Off. Your \(DeviceName.current) is blocking your location. Allow it in Settings, then switch this on again.", isOn: false, warns: true)
        case .stuck: Look(title: "You're still on the map", line: "I couldn't take you off. Trying again.", isOn: true, warns: true)
        }
    }

    var body: some View {
        let now = now
        VStack(alignment: .leading, spacing: 0) {
            Toggle(isOn: Binding(get: { now.isOn }, set: { _ in press(now) })) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(now.title).odyFont(15.5, .medium).foregroundStyle(Theme.text)
                    Text(now.line).odyFont(13.5).foregroundStyle(now.warns ? Theme.warning : Theme.textTertiary)
                }
                .fixedSize(horizontal: false, vertical: true)
            }
            .toggleStyle(.switch)
            .tint(Theme.accent)
            .modifier(Pulse(isOn: (now.waits || trips.switching) && !reduceMotion))
            if trips.switchState == .blocked {
                #if canImport(UIKit)
                Button("Open Settings") { if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) } }.buttonStyle(LinkButtonStyle())
                #endif
            }
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 10)
        .frame(minHeight: 56)
        .overlay { RoundedRectangle(cornerRadius: 14, style: .continuous).strokeBorder(Theme.hairline(0.14), lineWidth: 1) }
        // It changes a while after the press, and when nobody pressed anything.
        .onChange(of: trips.switchState) { AccessibilityNotification.Announcement("\(self.now.title). \(self.now.line)").post() }
    }

    private func press(_ now: Look) {
        // While it is still looking, a second press takes back the first.
        if now.isOn || trips.wanted { Task { await trips.stopSharing() } } else { trips.startSharing() }
    }
}

private struct Pulse: ViewModifier {
    let isOn: Bool

    func body(content: Content) -> some View {
        if isOn {
            content.phaseAnimator([1.0, 0.55]) { view, opacity in view.opacity(opacity) } animation: { _ in .easeInOut(duration: 0.8) }
        } else {
            content
        }
    }
}

/// Asked once, before something that cannot be taken back or that the others notice. What goes wrong
/// is said here, and nowhere else.
struct TripQuestionSheet: View {
    let app: AppModel
    let sheet: Sheet

    private var trips: TripModel { app.trips }
    private var name: String { app.person?.displayName ?? "this person" }

    private var asked: (title: String, text: String?, no: String, yes: String) {
        switch sheet {
        case .endTrip:
            ("End the trip for everyone?", "The link stops working, and everyone's place on the map is deleted. This can't be undone.", "Keep the trip", "End it for everyone")
        case .removePlan: ("Take the day off for everyone?", nil, "Keep it", "Take it off")
        case .removePerson: (
            "Remove \(name) from the trip?", "\(name)'s name and place on the map are deleted. The link lets nobody new in until you open it again.",
            "Keep \(name)", "Remove \(name)"
        )
        default: ("Leave this trip?", trips.leaveQuestion, "Stay", "Leave the trip")
        }
    }

    var body: some View {
        let asked = asked
        SheetFrame(planner: app.planner, title: asked.title) {
            if let text = asked.text { Text(text).odyLine() }
            if let error = trips.error { WrongText("That didn't work. \(error)").padding(.top, 10) }
        } foot: {
            Button(asked.no) { app.planner.closeSheet() }.buttonStyle(OdyButtonStyle())
            Button(asked.yes, action: yes).buttonStyle(OdyButtonStyle(.danger)).disabled(trips.busy)
        }
        .onAppear { trips.dismissError() }
        .onDisappear { trips.dismissError() }
    }

    private func yes() {
        Task {
            switch sheet {
            case .endTrip: await trips.end()
            case .removePlan: await trips.unsharePlan()
            case .removePerson: if let person = app.person { await trips.removeMember(person) }
            default: await trips.leave()
            }
            if trips.error == nil { app.planner.closeSheet() }
        }
    }
}
