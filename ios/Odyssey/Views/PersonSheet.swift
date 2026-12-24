import OdysseyKit
import SwiftUI

/// One person in a group trip, and what can be done when they should not be there. Every line says what
/// it does before it is pressed.
struct PersonSheet: View {
    let app: AppModel

    @Environment(\.contactForm) private var contactForm
    @Environment(\.openURL) private var openURL

    private var trips: TripModel { app.trips }

    var body: some View {
        if let person = app.person { sheet(person) }
    }

    private func sheet(_ person: TripMember) -> some View {
        let name = person.displayName, isMine = trips.trip?.youAreHost == true, reports = ReportReason.reported(person.reports)
        return SheetFrame(planner: app.planner, title: name) {
            if let reports { WrongText("Reported: \(reports).").padding(.bottom, 2) }
            if let error = trips.error { WrongText("That didn't work. \(error)").padding(.top, 8) }
            VStack(spacing: 8) {
                if isMine {
                    OptionButton(label: "Remove \(name) from the trip", detail: "\(name) is out at once, and the link lets nobody new in.") { app.planner.openSheet(.removePerson) }
                }
                if reports != nil {
                    OptionButton(label: "Keep \(name) in the trip", detail: "Everything is fine. The report is deleted.") { act { await trips.dismissReports(person) } }
                }
                if trips.canReport(person) {
                    OptionButton(label: "Report \(name)", detail: "\(trips.host?.displayName ?? "Whoever") started the trip and reads it. \(name) isn't told.") { app.planner.openSheet(.report) }
                }
                if person.blocked == true {
                    OptionButton(label: "Unblock \(name)", detail: "You see each other on the map again.") { act { await trips.setBlocked(person, false) } }
                } else {
                    OptionButton(label: "Block \(name)", detail: "You don't see each other on the map any more. \(name) isn't told.") { act { await trips.setBlocked(person, true) } }
                }
                if person.isHost, let contactForm {
                    OptionButton(label: "Something wrong with \(name)?", detail: "\(name) started the trip and would read a report. Write to us instead.") { openURL(contactForm) }
                }
            }
            .padding(.top, 8)
        }
        .onAppear { trips.dismissError() }
        .onDisappear { trips.dismissError() }
    }

    private func act(_ what: @escaping @MainActor () async -> Bool) {
        guard !trips.busy else { return }
        Task { if await what() { app.planner.closeSheet() } }
    }
}

/// Reporting a person or the day to whoever started the trip. One tap sends it.
struct ReportSheet: View {
    let app: AppModel
    let aboutDay: Bool

    @Environment(\.contactForm) private var contactForm
    @Environment(\.openURL) private var openURL

    private var trips: TripModel { app.trips }

    var body: some View {
        SheetFrame(planner: app.planner, title: aboutDay ? "What is wrong with this day?" : "What is wrong with \(app.person?.displayName ?? "this person")?") {
            Text("\(trips.host?.displayName ?? "Whoever started the trip") sees this, but not who sent it.").odyLine()
            if let error = trips.error { WrongText("That didn't work. \(error)").padding(.top, 8) }
            VStack(spacing: 8) {
                ForEach(ReportReason.reasonsFor(day: aboutDay), id: \.self) { reason in OptionButton(label: reason.label) { send(reason) } }
            }
            .disabled(trips.busy)
            .padding(.top, 10)
            if let contactForm {
                LinkInSentence(before: "Is it serious? ", link: "Write to us", after: " as well.") { openURL(contactForm) }.padding(.top, 6)
            }
        }
        .onAppear { trips.dismissError() }
        .onDisappear { trips.dismissError() }
    }

    private func send(_ reason: ReportReason) {
        guard !trips.busy else { return }
        let member = aboutDay ? nil : app.person
        guard aboutDay || member != nil else { return }
        Task { if await trips.report(member, reason) { app.planner.closeSheet() } }
    }
}

/// Under the button that is the yes to it. Not a box to tick: one thing less to miss, and it cannot be
/// passed over. The privacy policy is nothing anybody has to agree to, so it is not in here. The Terms
/// open over what is on screen, so that a name that was typed is still there afterwards.
struct AgreeLine: View {
    let by: String

    @Environment(\.legalTexts) private var legal
    @State private var reads = false

    var body: some View {
        LinkInSentence(before: "By \(by) you agree to the ", link: "Terms", after: ": be kind, and use a name the others know.", centered: true) { reads = true }
            .sheet(isPresented: $reads) {
                LegalPanelView(content: legal?.content ?? .bundled, page: .terms) { reads = false }
                    .task { await legal?.refreshOnce() }
                    .preferredColorScheme(.dark)
                    .tint(Theme.accentTextStrong)
            }
    }
}

extension EnvironmentValues {
    @MainActor var contactForm: URL? { (legalTexts?.content ?? .bundled).contactForm }
}
