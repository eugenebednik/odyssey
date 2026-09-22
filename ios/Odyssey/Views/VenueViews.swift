import OdysseyKit
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

extension HoursStatus {
    /// open #b5abfc · closing soon #e4c78a · closed / unknown #9397ab
    var textColor: Color {
        switch self {
        case .open: return Theme.accentTextStrong
        case .closingSoon: return Theme.warning
        case .closed, .unknown: return Theme.muted
        }
    }

    var dotColor: Color {
        switch self {
        case .open: return Theme.accent
        case .closingSoon: return Theme.warning
        case .closed, .unknown: return Theme.mutedDeep
        }
    }
}

/// Mobile result row: 30px mono index badge, name, status line, walk time. 60pt tall.
struct VenueRow: View {
    let item: VenuePresentation
    /// False once 8 stops are ticked (unticking still works).
    let canTick: Bool
    let onTick: () -> Void
    let action: () -> Void

    var body: some View {
        // The checkbox is a sibling of the row button, not inside it: ticking never focuses the
        // row, and focusing never ticks.
        HStack(spacing: 0) {
            DayCheckbox(isOn: item.isInDay, isEnabled: canTick, name: item.venue.name, action: onTick)
                .padding(.leading, -6)
            rowButton
        }
    }

    private var rowButton: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.Radius.row, style: .continuous)
        return Button(action: action) {
            HStack(spacing: 12) {
                Text(item.indexText)
                    .font(.system(size: 11, design: .monospaced))
                    .foregroundStyle(item.isSelected ? Theme.panel : Theme.textSecondary)
                    .frame(width: 30, height: 30)
                    .background(RoundedRectangle(cornerRadius: 9, style: .continuous).fill(item.isSelected ? Theme.accent : Theme.badgeFill))
                    .overlay(RoundedRectangle(cornerRadius: 9, style: .continuous).strokeBorder(Theme.hairline(item.isSelected ? 0 : 0.08), lineWidth: 1))
                    .shadow(color: item.isSelected ? Theme.accent(0.6) : .clear, radius: 6)

                VStack(alignment: .leading, spacing: 2) {
                    Text(item.venue.name)
                        .odyFont(14, .medium)
                        .foregroundStyle(Theme.text)
                        .lineLimit(1)
                    HStack(spacing: 6) {
                        StatusDot(color: item.hours.status.dotColor, size: 5)
                        Text(statusLine)
                            .odyFont(12, relativeTo: .caption)
                            .foregroundStyle(Theme.muted)
                            .lineLimit(1)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)

                HStack(spacing: 4) {
                    Text(item.travelText).odyMono(tracking: 0.4).textCase(nil)
                    Image(systemName: item.travelMode.symbolName)
                        .font(.system(size: 9, weight: .medium))
                        .foregroundStyle(Theme.mutedDim)
                }
                .fixedSize()
            }
            .padding(.horizontal, 12)
            .padding(.vertical, 10)
            .frame(minHeight: 60)
            .background(shape.fill(item.isSelected ? Theme.accent(0.10) : .clear))
            .overlay(shape.strokeBorder(item.isSelected ? Theme.accent : Theme.hairline(0.05), lineWidth: 1))
            .shadow(color: item.isSelected ? Theme.accent(0.15) : .clear, radius: 10)
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("\(item.indexText). \(item.venue.name). \(statusLine). \(VenueRow.spoken(item))")
        .accessibilityAddTraits(item.isSelected ? [.isButton, .isSelected] : .isButton)
    }

    private var statusLine: String {
        item.hours.hoursText.isEmpty ? item.hours.statusText : "\(item.hours.statusText) · \(item.hours.hoursText)"
    }

    /// "about 6 min on foot" / "7 min by car" / "travel time loading".
    static func spoken(_ item: VenuePresentation) -> String {
        guard item.travelText != "…" else { return "travel time loading" }
        return "\(item.travelText.replacingOccurrences(of: "≈", with: "about ")) \(item.travelMode.caption)"
    }
}

/// In-sheet detail card for the selected venue, above the list. The body scrolls if it outgrows
/// the sheet; the kicker row and the buttons stay pinned.
struct VenueDetailCard: View {
    let model: PlannerModel
    let item: VenuePresentation
    let nowMarker: Double

    @Environment(\.openURL) private var openURL

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous)
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .center, spacing: 8) {
                Text(kicker).odyMono(Theme.accent).lineLimit(1)
                Spacer(minLength: 4)
                TravelModeControl(model: model, showsLabels: false)
                    .padding(.vertical, -10) // 44pt hit area without growing the card
            }

            ScrollView {
                VStack(alignment: .leading, spacing: 0) {
                    Text(item.venue.name)
                        .odyFont(19, .medium, relativeTo: .title3)
                        .tracking(-0.19)
                        .foregroundStyle(Theme.text)
                        .lineLimit(2)
                        .padding(.top, 3)
                        .padding(.bottom, 5)

                    HStack(spacing: 6) {
                        StatusDot(color: item.hours.status.dotColor)
                        Text(item.hours.statusText).foregroundStyle(item.hours.status.textColor)
                        Text(detailLine).foregroundStyle(Theme.mutedDim)
                    }
                    .odyFont(12, relativeTo: .caption)
                    .lineLimit(1)

                    if let address = item.venue.address, !address.isEmpty {
                        AddressRow(address: address) {
                            Clipboard.copy(address)
                            model.showToast("Address copied")
                        }
                            .padding(.top, 8)
                    }

                    HoursBar(segments: item.barSegments, nowMarker: nowMarker, isSelected: true, isClosed: item.hours.isClosed)
                        .padding(.top, 9)

                    if !item.venue.blurb.isEmpty {
                        Text(item.venue.blurb)
                            .odyFont(13)
                            .lineSpacing(3)
                            .foregroundStyle(Theme.textTertiary)
                            .fixedSize(horizontal: false, vertical: true)
                            .padding(.top, 9)
                    }

                    if let knownFor = item.venue.knownFor, !knownFor.isEmpty {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("Known for").odyMono(Theme.accent)
                            Text(knownFor)
                                .odyFont(13)
                                .lineSpacing(3)
                                .foregroundStyle(Theme.textSecondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .padding(.top, 10)
                        .accessibilityElement(children: .combine)
                    }

                    if !item.venue.tryThis.isEmpty {
                        TryThisBlock(items: item.venue.tryThis).padding(.top, 10)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .scrollIndicators(.hidden)
            .scrollBounceBehavior(.basedOnSize)

            HStack(spacing: 6) {
                Button {
                    // From the user's real position, in the chosen mode.
                    if let url = model.directionsURL(for: item.venue) { openURL(url) }
                } label: {
                    Text("Directions").frame(maxWidth: .infinity, minHeight: 26)
                }
                .buttonStyle(GlowButtonStyle())
                .frame(minHeight: Theme.hitTarget)

                Button {
                    model.toggleDaySelection(item.id)
                } label: {
                    Text(item.isInDay ? "In your day ✓" : "Add to day")
                        .foregroundStyle(item.isInDay ? Theme.accentText : Theme.text)
                        .frame(minHeight: 26)
                }
                .buttonStyle(SecondaryButtonStyle(cornerRadius: 10))
                .frame(minHeight: Theme.hitTarget)
                .disabled(!item.isInDay && model.dayLimitReached)
                .accessibilityAddTraits(item.isInDay ? .isSelected : [])
            }
            .padding(.top, 10)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 14)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(shape.fill(Theme.accent(0.08)))
        .overlay(shape.strokeBorder(Theme.accent(0.45), lineWidth: 1))
        .shadow(color: Theme.accent(0.12), radius: 12)
    }

    private var kicker: String {
        guard let rating = item.venue.rating else { return item.venue.kind }
        let count = item.venue.ratingCount.map { " (\(Self.compact($0)))" } ?? ""
        return "\(item.venue.kind) · ★ \(String(format: "%.1f", rating))\(count)"
    }

    private var detailLine: String {
        let hours = item.hours.hoursText.isEmpty ? "" : "· \(item.hours.hoursText) "
        return "\(hours)· \(item.distanceText) · \(item.travelText) \(item.travelMode.caption)"
    }

    static func compact(_ count: Int) -> String {
        count < 1_000 ? "\(count)" : String(format: "%.1fk", Double(count) / 1_000)
    }
}

/// The system pasteboard. UIKit-only, so the macOS type-check compiles the no-op branch.
enum Clipboard {
    static func copy(_ text: String) {
        #if canImport(UIKit)
        UIPasteboard.general.string = text
        #endif
    }
}

/// Address with a copy button (the row itself copies too).
private struct AddressRow: View {
    let address: String
    let onCopy: () -> Void

    var body: some View {
        HStack(alignment: .top, spacing: 6) {
            Text(address)
                .odyFont(12.5, relativeTo: .caption)
                .lineSpacing(2)
                .foregroundStyle(Theme.muted)
                .fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            Button(action: onCopy) {
                Image(systemName: "doc.on.doc")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(Theme.accentText)
                    .frame(width: Theme.hitTarget, height: 30)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .padding(.trailing, -12)
            .padding(.vertical, -7)
            .accessibilityLabel("Copy address")
        }
        .contentShape(Rectangle())
        .onTapGesture(perform: onCopy)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Address: \(address)")
        .accessibilityAddTraits(.isButton)
        .accessibilityHint("Copies the address")
    }
}

/// Verified things worth trying, as non-interactive chips with their provenance.
private struct TryThisBlock: View {
    let items: [TryThis]

    var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            Text("Try").odyMono(Theme.accent)
            FlowLayout(spacing: 6) {
                ForEach(items) { item in
                    Text(item.name)
                        .odyFont(12)
                        .foregroundStyle(Theme.accentText)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background(Capsule().fill(Theme.accent(0.06)))
                        .overlay(Capsule().strokeBorder(Theme.accent(0.35), lineWidth: 1))
                }
            }
            if let provenance = items.provenanceText {
                Text(provenance).odyMono(Theme.mutedDim)
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Try: \(items.map(\.name).joined(separator: ", ")). \(items.provenanceText ?? "")")
    }
}

/// Wrapping row of chips — the block is decorative, so a plain layout beats a ScrollView here.
struct FlowLayout: Layout {
    var spacing: CGFloat = 6

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.replacingUnspecifiedDimensions().width
        let rows = self.rows(subviews: subviews, width: width)
        let height = rows.map(\.height).reduce(0, +) + spacing * CGFloat(max(0, rows.count - 1))
        return CGSize(width: width, height: height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for row in rows(subviews: subviews, width: bounds.width) {
            var x = bounds.minX
            for index in row.indices {
                let size = subviews[index].sizeThatFits(.unspecified)
                subviews[index].place(at: CGPoint(x: x, y: y), proposal: ProposedViewSize(size))
                x += size.width + spacing
            }
            y += row.height + spacing
        }
    }

    private func rows(subviews: Subviews, width: CGFloat) -> [(indices: [Int], height: CGFloat)] {
        var rows: [(indices: [Int], height: CGFloat)] = []
        var current: [Int] = []
        var x: CGFloat = 0
        var height: CGFloat = 0

        for index in subviews.indices {
            let size = subviews[index].sizeThatFits(.unspecified)
            if !current.isEmpty, x + size.width > width {
                rows.append((current, height))
                current = []
                x = 0
                height = 0
            }
            current.append(index)
            x += size.width + spacing
            height = max(height, size.height)
        }
        if !current.isEmpty { rows.append((current, height)) }
        return rows
    }
}

/// 3px hours track on the 08:00–24:00 scale with a 1px white "now" marker.
struct HoursBar: View {
    let segments: [HoursBarSegment]
    let nowMarker: Double
    var isSelected = false
    var isClosed = false

    private var fill: Color { isSelected ? Theme.accent : (isClosed ? Theme.closedFill : Theme.accentDeep) }

    var body: some View {
        GeometryReader { proxy in
            ZStack(alignment: .leading) {
                Capsule().fill(Theme.text.opacity(0.06))
                ForEach(Array(segments.enumerated()), id: \.offset) { _, segment in
                    Capsule()
                        .fill(fill)
                        .shadow(color: fill, radius: 3)
                        .frame(width: max(2, proxy.size.width * segment.width / 100))
                        .offset(x: proxy.size.width * segment.start / 100)
                }
                Rectangle()
                    .fill(Theme.text)
                    .frame(width: 1, height: 7)
                    .offset(x: proxy.size.width * nowMarker / 100)
            }
        }
        .frame(height: 3)
        .accessibilityHidden(true)
    }
}
