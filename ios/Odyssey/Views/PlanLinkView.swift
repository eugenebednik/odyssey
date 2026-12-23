import OdysseyKit
import SwiftUI

/// A day somebody sent as a link. It is "Your day" to look at: the stops and their times, without
/// anything to change, and without where it started, which a link never says.
struct PlanLinkView: View {
    let app: AppModel

    @Environment(\.windowFrame) private var window
    @Environment(\.openURL) private var openURL
    @State private var camera = MapCameraModel()
    @State private var size = PanelSize.half
    @State private var open: String?

    private var planner: PlannerModel { app.planner }
    private var links: PlanLinkModel { app.links }

    private var own: String { OwnDay.title(planner) }

    var body: some View {
        if let link = links.link {
            PanelFrame(
                planner: planner, shape: .sheet, scene: app.mapScene(), camera: camera, step: "link \(link.id)", share: (0.67, 0.72), size: $size, open: open,
                onPress: { open = $0 }
            ) {
                StepBar(planner: planner, title: "Odyssey")
            } content: {
                day(link)
            } bar: {
                if case .directions(let text, let name, let url) = links.mainAction {
                    BottomBar(text: text, detail: name, symbol: Symbols.directions) { if let url { openURL(url) } }
                } else {
                    BottomBar(text: own, action: toOwn)
                }
            }
        } else {
            PanelFrame(planner: planner, shape: .middle, camera: camera, step: "\(links.state)", size: $size, hasBar: false) {
                EmptyView()
            } content: {
                switch links.state {
                case .gone:
                    Notice(title: "This link doesn't work any more", text: "Shared days are deleted after 30 days. Ask your friend to send it again.", button: own, action: toOwn)
                case .failed(let why): Notice(title: "I couldn't open this day", text: why, button: "Try again", out: (own, toOwn)) { Task { await links.retry() } }
                case .loading, .ready: Notice(title: "Opening the day")
                }
            } bar: {
                EmptyView()
            }
        }
    }

    private func toOwn() {
        links.close()
        OwnDay.open(planner)
    }

    // MARK: The day

    private func day(_ link: PlanLink) -> some View {
        let mode = link.plan.mode ?? .walk
        return VStack(alignment: .leading, spacing: 0) {
            Text(link.title).odyHeading().stepHeading()
            if let when = when(link.plan) { Text(when).odyLine().padding(.top, 2) }
            Text("\(Format.plural(link.plan.stops.count, "stop")), \(mode.label.lowercased()).").odyQuiet().padding(.top, 2)
            VStack(alignment: .leading, spacing: 0) {
                ForEach(links.rows(planner.timeFormat)) { row in stop(row, mode) }
            }
            .padding(.top, 10)
            VStack(alignment: .leading, spacing: 0) {
                Button("Start a group trip with this day") { planner.openSheet(app.trips.isSignedIn ? .tripName : .signIn) }
                if isToday { Button(own, action: toOwn) }
            }
            .buttonStyle(LinkButtonStyle())
            .padding(.top, 10)
        }
    }

    private var isToday: Bool { if case .directions = links.mainAction { true } else { false } }

    private func when(_ plan: TripPlan) -> String? {
        var parts = plan.date.map { [CalendarDay.text($0)] } ?? []
        if let first = plan.stops.first?.arrive, let last = plan.stops.last?.depart { parts.append(Format.clockRange(first, last, planner.timeFormat)) }
        return parts.isEmpty ? nil : parts.joined(separator: ", ")
    }

    @ViewBuilder
    private func stop(_ row: SharedStopRow, _ mode: TravelMode) -> some View {
        // The glowing button leads there already.
        let url = isToday && links.nextIndex == row.index ? nil : row.directions
        if row.index > 0 || url != nil {
            LegLine(mode: mode, text: row.index > 0 ? mode.label : "Getting there", url: url, to: row.stop.name) { openURL($0) }
        }
        StopHead(number: row.number, name: row.stop.name, time: row.time, detail: row.stop.kind)
            .focusTarget(.item("stop-\(row.index)"))
            .background(alignment: .topLeading) {
                if row.index < (links.link?.plan.stops.count ?? 0) - 1 {
                    Rectangle().fill(Theme.accent(0.55)).frame(width: 1.5).frame(maxHeight: .infinity).padding(.top, 10).padding(.leading, Timeline.line - 0.75).accessibilityHidden(true)
                }
            }
            .scrollRow("stop-\(row.index)")
    }
}
