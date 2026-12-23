import OdysseyKit
import SwiftUI

/// What it is all about: where, when, how far. Each cell says it, and opens one short list. On "Your
/// day" the distance no longer matters, so there are two: when, and how to get around.
struct SettingCells: View {
    let planner: PlannerModel
    var day = false

    @Environment(\.dynamicTypeSize) private var typeSize

    private struct Cell: Identifiable {
        let sheet: Sheet
        let name: String
        let value: String
        var isPlanned = false
        /// Never narrower than its words: the place gives way, over two lines.
        var keepsWidth = true
        var id: Sheet { sheet }
    }

    private var cells: [Cell] {
        let when = Cell(sheet: .when, name: "When", value: planner.whenText, isPlanned: planner.isPlanned)
        if day { return [when, Cell(sheet: .mode, name: "Getting around", value: planner.mode.label)] }
        return [
            // Still being found.
            Cell(sheet: .where, name: "Where", value: planner.whereText.isEmpty ? "Near you" : planner.whereText, keepsWidth: false), when,
            Cell(sheet: .reach, name: "How far", value: planner.howFarText),
        ]
    }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.Radius.button, style: .continuous)
        let stacked = typeSize.stacksCells
        let layout = stacked ? AnyLayout(VStackLayout(spacing: 0)) : AnyLayout(HStackLayout(spacing: 0))
        layout {
            ForEach(cells) { cell in
                if cell.sheet != cells.first?.sheet {
                    Rectangle().fill(Theme.hairline(0.12)).frame(maxWidth: stacked ? .infinity : 1, maxHeight: stacked ? 1 : .infinity)
                }
                Button { planner.openSheet(cell.sheet) } label: { label(cell, stacked) }
                    .buttonStyle(.plain)
                    .layoutPriority(!stacked && cell.keepsWidth && !day ? 1 : 0)
                    .accessibilityLabel("\(cell.name): \(cell.value)")
                    .accessibilityHint("Opens the choices")
            }
        }
        .fixedSize(horizontal: false, vertical: true)
        .background { shape.fill(Theme.text.opacity(0.02)) }
        .overlay { shape.strokeBorder(Theme.hairline(0.14), lineWidth: 1) }
    }

    @ViewBuilder
    private func label(_ cell: Cell, _ stacked: Bool) -> some View {
        let name = Text(cell.name).odyFont(12.5).foregroundStyle(Theme.muted)
        let value = Text(cell.value).odyFont(13.5, .medium).foregroundStyle(cell.isPlanned ? Theme.warning : Theme.accentText)
        Group {
            if stacked {
                ViewThatFits(in: .horizontal) {
                    HStack(spacing: 12) {
                        name.fixedSize()
                        Spacer(minLength: 0)
                        value.fixedSize()
                    }
                    VStack(alignment: .leading, spacing: 2) {
                        name
                        value
                    }
                    .frame(maxWidth: .infinity, alignment: .leading)
                }
            } else {
                VStack(alignment: .leading, spacing: 1) {
                    name.lineLimit(1)
                    value.fixedSize(horizontal: cell.keepsWidth, vertical: true).multilineTextAlignment(.leading)
                }
                .frame(maxWidth: cell.keepsWidth && !day ? nil : .infinity, alignment: .leading)
            }
        }
        .padding(.horizontal, 11)
        .padding(.vertical, 7)
        .frame(minHeight: 48)
        .contentShape(Rectangle())
    }
}
