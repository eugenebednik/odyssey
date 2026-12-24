import OdysseyKit
import SwiftUI

/// Step 3: the day as one line from top to bottom, from leaving to being back. Every change is made
/// at once and can be undone; until the server has answered, the times it would move are dim.
struct DayView: View {
    let planner: PlannerModel

    @Environment(\.windowFrame) private var window
    @Environment(\.openURL) private var openURL

    /// Two stops that have just become neighbours.
    private static let unknownWay = "Checking the way"

    private var making: Bool { planner.dayWork == .making }

    var body: some View {
        if let day = planner.day, let texts = planner.dayTexts { ready(day, texts) } else { first }
    }

    // MARK: The first time

    private var first: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("Putting your \(Format.plural(planner.picks.count, "place")) in order").odyHeading().stepHeading()
            Text(planner.slow ? "Still working it out. This can take up to 20 seconds." : "Checking the way between them, and when they're open.").odyLine().padding(.top, 3)
            BusyLine().padding(.vertical, 14)
            ForEach(planner.picks) { venue in
                Text(venue.name).odyFont(15).foregroundStyle(Theme.textSecondary)
                    .fixedSize(horizontal: false, vertical: true)
                    .padding(.vertical, 8)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        .padding(.top, 6)
    }

    // MARK: The day

    private func ready(_ day: Day, _ texts: DayTexts) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            head(texts)
            SettingCells(planner: planner, day: true).padding(.top, 11)
            notes(texts)
            VStack(alignment: .leading, spacing: 0) {
                TimelineEnd(text: texts.leave, isFirst: true, dim: false).padding(.top, 12)
                if let note = texts.leaveNote { Text(note).odyQuiet().padding(.bottom, 6).onThread() }
                ForEach(planner.stopRows) { row in
                    LegLine(
                        mode: day.response.mode, text: row.leg?.text ?? Self.unknownWay, url: isNext(row.number) ? nil : row.directions, to: row.stop.name
                    ) { go($0) }
                    DayStopView(planner: planner, row: row)
                }
                wayBack(day, texts)
                TimelineEnd(text: texts.back, isFirst: false, dim: planner.draft != nil)
            }
            .opacity(making ? 0.4 : 1)
            .disabled(making)

            // Opened again there is no list to go back to, so it starts with what they feel like.
            Button { planner.goTo(planner.canOpen(.pick) ? .pick : .say) } label: { Label("Add another place", systemImage: "plus").labelStyle(TightLabelStyle()) }
                .buttonStyle(LinkButtonStyle())
                .padding(.top, 8)
            KeptLine(planner: planner).padding(.top, 8)
        }
    }

    @ViewBuilder
    private func head(_ texts: DayTexts) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            // Sideways the times are the heading: there is no room for both.
            if window.sideways {
                HStack(alignment: .firstTextBaseline) {
                    whenText(texts).accessibilityLabel("Your day. \(texts.when)").stepHeading().frame(maxWidth: .infinity, alignment: .leading)
                    if canShare { shareButton }
                }
            } else {
                HStack(alignment: .firstTextBaseline) {
                    Text("Your day").odyHeading().stepHeading().frame(maxWidth: .infinity, alignment: .leading)
                    if canShare { shareButton }
                }
                whenText(texts)
                Text(texts.summary).odyQuiet()
            }
        }
    }

    private func whenText(_ texts: DayTexts) -> some View {
        Text(texts.when).odyLine().opacity(planner.draft == nil ? 1 : 0.55)
    }

    /// "Share this day" glows at the bottom, or "Share" stands at the top. Never both.
    private var canShare: Bool {
        switch planner.mainAction {
        case .directions, .directionsBack, .sendToGroup, .newDay: true
        default: false
        }
    }

    private var shareButton: some View {
        Button { planner.openSheet(.share) } label: { Label("Share", systemImage: Symbols.share).labelStyle(TightLabelStyle()) }
            .buttonStyle(LinkButtonStyle())
            .fixedSize()
            .padding(.vertical, -10)
    }

    /// What is shown is not what was asked for: said in words.
    @ViewBuilder
    private func notes(_ texts: DayTexts) -> some View {
        if let late = texts.late, planner.problem == nil {
            SentenceWithLink(text: late, link: "Start from now", color: Theme.textTertiary, size: 14) { planner.startFromNow() }.padding(.top, 12)
        }
        if let problem = planner.problem {
            ProblemBox {
                Text(problem.title).odyFont(15, .medium).foregroundStyle(Theme.warning).fixedSize(horizontal: false, vertical: true)
                Text(problem.text + (planner.dayChanged ? " This is still the old day." : "")).odyFont(14).lineSpacing(2).foregroundStyle(Theme.textSecondary).fixedSize(horizontal: false, vertical: true)
            }
            .padding(.top, 12)
        }
        if making {
            Strip(text: planner.slow ? "Still working it out. This can take up to 20 seconds." : "Working out the new times. This is still the old day.").padding(.top, 12)
            BusyLine().padding(.top, 8)
        } else if planner.dayChanged, planner.problem == nil {
            Strip(text: "This is still the old day.").padding(.top, 12)
        }
    }

    /// The glowing button leads to this stop already.
    private func isNext(_ number: Int) -> Bool {
        if case .directions(_, number, _, _) = planner.mainAction { true } else { false }
    }

    private func wayBack(_ day: Day, _ texts: DayTexts) -> some View {
        var url: URL?
        if case .directionsBack = planner.mainAction {} else if let last = planner.stopRows.last?.stop, let start = planner.dayPlace {
            url = Format.directionsURL(to: MapPlace(start.coordinate), mode: day.response.mode, from: MapPlace(last.location, id: last.id))
        }
        return LegLine(mode: day.response.mode, text: texts.backLeg?.text ?? Self.unknownWay, url: url, to: "the start") { go($0) }
    }

    private func go(_ url: URL) {
        planner.setOff()
        openURL(url)
    }
}

// MARK: - The line from stop to stop

/// How far the words stand from the line, and where the line is.
enum Timeline {
    static let indent: CGFloat = 43
    static let line: CGFloat = 14.5
}

private struct OnThread: ViewModifier {
    enum Part { case all, upper, lower }
    let part: Part

    func body(content: Content) -> some View {
        content
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.leading, Timeline.indent)
            .background(alignment: .topLeading) {
                GeometryReader { proxy in
                    Rectangle().fill(Theme.accent(0.55))
                        .frame(width: 1.5, height: part == .all ? proxy.size.height : proxy.size.height / 2)
                        .offset(x: Timeline.line - 0.75, y: part == .lower ? proxy.size.height / 2 : 0)
                }
                .accessibilityHidden(true)
            }
    }
}

extension View {
    /// Beside the line that goes from the first stop to the last.
    func onThread() -> some View { modifier(OnThread(part: .all)) }
    fileprivate func onThread(_ part: OnThread.Part) -> some View { modifier(OnThread(part: part)) }
}

/// "Leave SoHo at 12:40 PM", "Back in SoHo at 5:45 PM".
private struct TimelineEnd: View {
    let text: String
    let isFirst: Bool
    let dim: Bool

    var body: some View {
        let at = text.range(of: " at ", options: .backwards)?.upperBound ?? text.endIndex
        (Text(text[..<at]) + Text(text[at...]).fontWeight(.semibold).foregroundStyle(dim ? Theme.muted : Theme.text))
            .odyFont(14.5)
            .foregroundStyle(Theme.textSecondary)
            .fixedSize(horizontal: false, vertical: true)
            .padding(.vertical, 6)
            .frame(minHeight: 34)
            .onThread(isFirst ? .lower : .upper)
            .background(alignment: .leading) {
                Circle().fill(Theme.text).frame(width: 13, height: 13)
                    .overlay { Circle().stroke(Theme.accent(0.45), lineWidth: 4).padding(-3) }
                    .padding(.leading, Timeline.line - 6.5)
                    .accessibilityHidden(true)
            }
    }
}

/// The way from one stop to the next: how long, how far, and Google's directions for just this part.
struct LegLine: View {
    let mode: TravelMode
    let text: String
    /// Left out where the glowing button leads there already.
    var url: URL?
    /// Where it leads, for whoever hears "Directions" five times in a row.
    let to: String
    let go: (URL) -> Void

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        let layout = typeSize.stacksButtons ? AnyLayout(VStackLayout(alignment: .leading, spacing: 0)) : AnyLayout(HStackLayout(spacing: 8))
        layout {
            HStack(spacing: 7) {
                Image(systemName: mode.symbolName).odyFont(13).accessibilityHidden(true)
                Text(text).odyFont(13.5).fixedSize(horizontal: false, vertical: true)
            }
            .foregroundStyle(Theme.textTertiary)
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.vertical, 6)
            if let url {
                Button("Directions") { go(url) }
                    .buttonStyle(LinkButtonStyle(color: Theme.textSecondary, size: 13.5))
                    .accessibilityLabel("Directions to \(to)")
                    .fixedSize()
            }
        }
        .frame(minHeight: Theme.hitTarget)
        .onThread()
    }
}
