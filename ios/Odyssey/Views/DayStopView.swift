import OdysseyKit
import SwiftUI

/// One stop of the day: when, how long, and what is in the way of it, with the one press that puts it
/// right. "Change" opens it where it stands.
struct DayStopView: View {
    let planner: PlannerModel
    let row: StopRow

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            StopHead(
                number: row.number, name: row.stop.name, time: row.time, dim: row.dim, done: row.done, detail: row.stayText,
                change: planner.canEdit ? (row.open ? "Done" : "Change") : nil
            ) { planner.openStop(row.id) }
            .focusTarget(.item(row.id))
            if let warning = row.warning { warns(warning) }
            if planner.canEdit, row.open { edit.padding(.top, 8).padding(.bottom, 4) }
        }
        .padding(row.open ? 10 : 0)
        .background {
            if row.open {
                let shape = RoundedRectangle(cornerRadius: 14, style: .continuous)
                // Solid, so that the line from stop to stop ends at its edge.
                shape.fill(Theme.panelSolid)
                shape.fill(Theme.accent(0.1))
                shape.strokeBorder(Theme.accent(0.75), lineWidth: 1)
            }
        }
        .padding(.horizontal, row.open ? -2 : 0)
        .background(alignment: .topLeading) { if !row.open { thread } }
        .scrollRow(row.id)
    }

    private var thread: some View {
        Rectangle().fill(Theme.accent(0.55)).frame(width: 1.5).frame(maxHeight: .infinity).padding(.leading, Timeline.line - 0.75).accessibilityHidden(true)
    }

    // MARK: What is in the way

    private func warns(_ text: String) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .firstTextBaseline, spacing: 6) {
                Image(systemName: "clock").odyFont(12.5).accessibilityHidden(true)
                Text(text).odyFont(13.5).lineSpacing(2).fixedSize(horizontal: false, vertical: true)
            }
            .foregroundStyle(Theme.warning)
            .padding(.top, 4)
            if planner.canEdit, let fix = row.warningFix {
                switch fix {
                case .goFirst: Button("Go here first") { planner.goFirst(row.id) }.buttonStyle(LinkButtonStyle()).accessibilityLabel("Go to \(row.stop.name) first")
                case .anotherTime: Button("Choose another time") { planner.openSheet(.when) }.buttonStyle(LinkButtonStyle())
                // Open, the stop has a "Remove" of its own.
                case .remove:
                    if !row.open { Button("Remove it") { planner.removeStop(row.id) }.buttonStyle(LinkButtonStyle()).accessibilityLabel("Remove \(row.stop.name)") }
                }
            }
        }
        .padding(.leading, typeSize.stacksButtons ? 0 : Timeline.indent)
    }

    // MARK: Changing it

    private var edit: some View {
        VStack(alignment: .leading, spacing: 8) {
            if !row.stop.note.isEmpty {
                Text(row.stop.note).odyQuiet().padding(.leading, typeSize.stacksButtons ? 0 : Timeline.indent)
            }
            HStack(spacing: 0) {
                stay("minus", "Stay 15 minutes less", -15, row.canStayShorter)
                Text("Stay \(Format.minutes(row.stay))").odyFont(15, .medium).foregroundStyle(Theme.text)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                    .frame(maxWidth: .infinity)
                    .padding(.vertical, 6)
                stay("plus", "Stay 15 minutes longer", 15, row.canStayLonger)
            }
            .overlay { RoundedRectangle(cornerRadius: Theme.Radius.button, style: .continuous).strokeBorder(Theme.hairline(0.16), lineWidth: 1) }
            SideBySide(stacked: typeSize.stacksButtons) {
                Button("Go earlier") { planner.moveStop(row.id, by: -1) }.disabled(!row.canGoEarlier)
                Button("Go later") { planner.moveStop(row.id, by: 1) }.disabled(!row.canGoLater)
                Button("Remove") { planner.removeStop(row.id) }
            }
            .buttonStyle(OdyButtonStyle(minHeight: 46))
        }
    }

    private func stay(_ symbol: String, _ label: String, _ by: Int, _ isEnabled: Bool) -> some View {
        Button { planner.changeStay(row.id, by: by) } label: {
            Image(systemName: symbol).odyFont(16, .medium)
                .foregroundStyle(isEnabled ? Theme.accentText : Theme.off)
                .frame(minWidth: 52, minHeight: 46)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(!isEnabled)
        .accessibilityLabel(label)
    }
}

/// Number, name, when and how long: of a stop of one's own, and of a day somebody sent.
struct StopHead: View {
    let number: Int
    let name: String
    let time: String?
    var dim = false
    var done = false
    var detail: String?
    /// "Change" or "Done"; nil = there is nothing to change.
    var change: String?
    var action: () -> Void = {}

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        if change != nil {
            Button(action: action) { head }.buttonStyle(.plain).accessibilityLabel("\(spoken). \(change ?? "")").accessibilityAddTraits(.isButton)
        } else {
            head.accessibilityElement(children: .ignore).accessibilityLabel(spoken)
        }
    }

    private var spoken: String { ["Stop \(number), \(name)", time, detail].compactMap { $0 }.filter { !$0.isEmpty }.joined(separator: ". ") }

    private var head: some View {
        HStack(alignment: .top, spacing: 13) {
            NumberBadge(text: "\(number)", lit: true)
            let layout = typeSize.stacksButtons ? AnyLayout(VStackLayout(alignment: .leading, spacing: 4)) : AnyLayout(HStackLayout(alignment: .top, spacing: 10))
            layout {
                VStack(alignment: .leading, spacing: 2) {
                    Text(name).odyFont(15.5, .medium).foregroundStyle(Theme.text)
                    if let time { Text(time).odyFont(14, .medium).foregroundStyle(dim || done ? Theme.muted : Theme.accentTextStrong).opacity(dim ? 0.6 : 1) }
                    if let detail, !detail.isEmpty { Text(detail).odyFont(13).foregroundStyle(Theme.muted) }
                }
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
                if let change { Text(change).odyFont(14, .medium).foregroundStyle(Theme.accentTextStrong).fixedSize().padding(.top, 1) }
            }
        }
        .padding(.vertical, 5)
        .frame(minHeight: Theme.hitTarget, alignment: .top)
        .contentShape(Rectangle())
    }
}
