import OdysseyKit
import SwiftUI

/// Step 2. The list never goes away before there is a new one: while something is looked for, and
/// when that fails, the old one stays below, and what is picked stays in any case.
struct PickView: View {
    let planner: PlannerModel

    @Environment(\.windowFrame) private var window

    private var searching: Bool { planner.searching }
    private var isEmpty: Bool { planner.current?.state == .empty }
    /// A list is on screen: the one asked for, or an older one under a search or a failure.
    private var listed: Bool { !isEmpty && !planner.rows.isEmpty }
    private var problem: Problem? { searching ? nil : planner.problem }
    /// A failure without anything to fall back on.
    private var lost: Bool { problem?.boxed == false }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            SearchField(planner: planner, words: planner.wordsOnScreen)
            SettingCells(planner: planner).padding(.top, 9)
            result.padding(.top, 14)
            if searching {
                BusyLine().padding(.top, 12).padding(.bottom, 12)
                if !listed { bones }
            }
            if listed, !lost {
                if !searching, let closed = planner.closedPicks {
                    SentenceWithLink(text: closed, link: "Choose another time", color: Theme.warning, size: 14) { planner.openSheet(.when) }.padding(.top, 12)
                }
                if !searching, !planner.earlierRows.isEmpty { earlier(planner.earlierRows).padding(.top, 10) }
                VStack(spacing: 8) {
                    ForEach(planner.rows) { row($0) }
                }
                .padding(.top, searching ? 0 : 10)
                // Not to be pressed while it is about to be replaced.
                .opacity(searching ? 0.4 : 1)
                .disabled(searching)
                .accessibilityHidden(searching)
                if !searching { more.padding(.top, 22) }
            }
        }
        .onChange(of: planner.openVenueID) { _, id in
            // Opened from its pin: it has to be there to be seen.
            if let id, planner.earlierPicks.contains(where: { $0.id == id }) { planner.earlierOpen = true }
        }
    }

    private func row(_ row: PlaceRow) -> some View {
        PlaceRowView(row: row, glows: row.open && row.canAdd && problem == nil, planner: planner)
    }

    private func earlier(_ rows: [PlaceRow]) -> some View {
        EarlierPlaces(planner: planner, rows: rows, line: rows.count == 1
            ? Text(rows[0].venue.name).fontWeight(.medium) + Text(" is in your day")
            : Text("\(rows.count) earlier places").fontWeight(.medium) + Text(" are in your day"))
    }

    // MARK: What became of the search

    @ViewBuilder
    private var result: some View {
        if let problem, problem.boxed {
            ProblemBox {
                Text(problem.title).odyFont(15, .medium).foregroundStyle(Theme.warning).fixedSize(horizontal: false, vertical: true).stepHeading()
                Text(problem.text).odyFont(14).lineSpacing(2).foregroundStyle(Theme.textSecondary).fixedSize(horizontal: false, vertical: true)
                Button(planner.retryIn > 0 ? "Try again in \(planner.retryIn) s" : "Try again") { planner.retry() }
                    .buttonStyle(OdyButtonStyle(.glow, minHeight: 46))
                    .disabled(planner.retryIn > 0)
                    .padding(.top, 8)
            }
        } else {
            VStack(alignment: .leading, spacing: 3) {
                // On a phone held sideways the number of places is only said.
                if window.sideways, listed, !searching {
                    Color.clear.frame(height: 1).accessibilityElement().accessibilityLabel(title).stepHeading()
                } else {
                    Text(title).odyHeading(listed ? 16.5 : 23).stepHeading()
                }
                if let line {
                    if !searching, problem == nil, !isEmpty, let link = planner.pickNote?.link {
                        SentenceWithLink(text: line, link: link) { planner.openSheet(.when) }
                    } else if problem != nil || !listed {
                        Text(line).odyLine()
                    } else {
                        Text(line).odyQuiet()
                    }
                }
            }
        }
    }

    private var title: String {
        if searching { return listed ? "Looking for \"\(planner.wordsOnScreen)\"" : "Looking \(planner.nearText)" }
        if let problem { return problem.title }
        if isEmpty, let current = planner.current { return "Nothing for \"\(current.words)\" within a \(current.reach.text)" }
        return "\(Format.plural(planner.rows.count, "place")) \(planner.nearText)"
    }

    private func yourPlaces(_ one: String, _ many: String) -> String? {
        let count = planner.picks.count
        if count == 0 { return nil }
        return count == 1 ? "Your place \(one)" : "Your \(count) places \(many)"
    }

    private var line: String? {
        if searching {
            if planner.slow { return "Still looking. This can take up to 20 seconds." }
            if !listed { return "Finding places for \"\(planner.wordsOnScreen)\", then checking their hours." }
            return [yourPlaces("stays.", "stay."), "The old list stays until the new one is here."].compactMap { $0 }.joined(separator: " ")
        }
        if let problem { return problem.text }
        if isEmpty {
            // With nothing further out there is no button, and this says what else to try.
            let further = planner.wider == nil ? "Try other words above, or another place." : "It may be further away."
            return [further, yourPlaces("is still in your day.", "are still in your day.")].compactMap { $0 }.joined(separator: " ")
        }
        return planner.pickNote?.text
    }

    private var bones: some View {
        VStack(spacing: 8) {
            ForEach(0..<3, id: \.self) { _ in
                RoundedRectangle(cornerRadius: 14, style: .continuous).fill(Theme.text.opacity(0.06)).frame(height: 76)
            }
        }
        .accessibilityHidden(true)
    }

    // MARK: And then?

    private var more: some View {
        VStack(alignment: .leading, spacing: 0) {
            Text("Something else too?").odyHeading(16.5).accessibilityAddTraits(.isHeader)
            if let stays = yourPlaces("stays in your day.", "stay in your day.") { Text(stays).odyQuiet().padding(.top, 2) }
            IdeaTiles(ideas: planner.ideas) { planner.say($0) }.padding(.top, 10)
        }
    }
}

/// What is picked and in no list on screen: one line, and behind "Show" the places, to look at or to
/// take out. "Undo" in the message brings one back.
struct EarlierPlaces: View {
    let planner: PlannerModel
    let rows: [PlaceRow]
    let line: Text

    var body: some View {
        VStack(spacing: 8) {
            Button { planner.earlierOpen.toggle() } label: {
                HStack(spacing: 10) {
                    Image(systemName: "checkmark").odyFont(12, .semibold).foregroundStyle(Theme.accentTextStrong).accessibilityHidden(true)
                    line.odyFont(14).foregroundStyle(Theme.text).multilineTextAlignment(.leading)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Text(planner.earlierOpen ? "Hide" : "Show").odyFont(14, .medium).foregroundStyle(Theme.accentTextStrong)
                }
                .padding(.horizontal, 13)
                .padding(.vertical, 8)
                .frame(minHeight: Theme.hitTarget)
                .background { RoundedRectangle(cornerRadius: 12, style: .continuous).fill(Theme.accent(0.1)) }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isButton)
            if planner.earlierOpen { ForEach(rows) { PlaceRowView(row: $0, earlier: true, planner: planner) } }
        }
    }
}
