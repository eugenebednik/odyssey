import OdysseyKit
import SwiftUI

/// One place: what it is, whether it is open then, how far it is, and "Add". A tap on the rest of the
/// row opens it where it stands, with everything one needs to decide.
struct PlaceRowView: View {
    let row: PlaceRow
    /// Picked from another list: a tick stands for the number.
    var earlier = false
    /// The next thing to do is to add it.
    var glows = false
    let planner: PlannerModel

    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.openURL) private var openURL
    @ScaledMetric(relativeTo: .body) private var addWidth: CGFloat = 80

    private var hasAdd: Bool { row.canAdd || row.picked }

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: 14, style: .continuous)
        VStack(alignment: .leading, spacing: 0) {
            HStack(alignment: .center, spacing: 8) {
                main
                if hasAdd, !typeSize.stacksButtons { add.frame(width: addWidth).fixedSize(horizontal: false, vertical: true) }
            }
            if hasAdd, typeSize.stacksButtons { add.padding(.top, 10) }
            if row.open { details.padding(.leading, typeSize.stacksButtons ? 0 : 41).padding(.top, 9) }
        }
        .padding(EdgeInsets(top: 11, leading: 10, bottom: 11, trailing: 9))
        .background { shape.fill(row.open ? Theme.accent(0.1) : Theme.text.opacity(0.02)) }
        .overlay { shape.strokeBorder(row.picked || row.open ? Theme.accent(0.75) : Theme.hairline(0.11), lineWidth: 1) }
        .scrollRow(row.id)
    }

    // MARK: Closed

    private var main: some View {
        Button { planner.openRow(row.id) } label: {
            HStack(alignment: .top, spacing: 11) {
                NumberBadge(text: earlier ? nil : "\(row.number)", lit: row.picked)
                VStack(alignment: .leading, spacing: 2) {
                    // The arrow stays with the last word when the name takes two lines.
                    (Text("\(row.venue.name)\u{00a0}") + Text(Image(systemName: row.open ? "chevron.up" : "chevron.down")).font(.caption2.weight(.semibold)).foregroundStyle(Theme.accentTextStrong))
                        .odyFont(15.5, .medium).foregroundStyle(Theme.text)
                    Text(row.statusText).odyFont(13.5).foregroundStyle(statusColor)
                    Text("\(row.way) · \(row.venue.kind)").odyFont(13).foregroundStyle(Theme.muted)
                }
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .frame(minHeight: Theme.hitTarget, alignment: .top)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(earlier ? "" : "\(row.number). ")\(row.venue.name). \(row.statusText). \(row.way), \(row.venue.kind)\(row.picked ? ". Added" : "")")
        .accessibilityHint(row.open ? "Closes the details" : "Shows the details")
        .focusTarget(.item(row.id))
    }

    /// Amber always comes with words: "Closes soon".
    private var statusColor: Color {
        switch row.status.kind {
        case .open: Theme.accentTextStrong
        case .soon: Theme.warning
        case .later: Theme.textSecondary
        case .closed, .unknown: Theme.muted
        }
    }

    /// Answers at once: no request is behind it.
    private var add: some View {
        let shape = RoundedRectangle(cornerRadius: Theme.Radius.small, style: .continuous)
        let lit = glows && !row.picked
        return Button { planner.togglePick(row.venue) } label: {
            HStack(spacing: 5) {
                Image(systemName: row.picked ? "checkmark" : "plus").odyFont(12, .semibold)
                Text(row.picked ? "Added" : "Add").odyFont(14.5, .medium).lineLimit(1)
            }
            .foregroundStyle(Theme.accentText)
            .frame(maxWidth: .infinity, minHeight: Theme.hitTarget)
            .background { shape.fill(row.picked ? Theme.accent(0.2) : lit ? Theme.accent(0.12) : Theme.text.opacity(0.02)) }
            .overlay { shape.strokeBorder(row.picked ? .clear : Theme.accent(lit ? 1 : 0.45), lineWidth: 1) }
            .shadow(color: lit ? Theme.accent(0.4) : .clear, radius: 8)
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .accessibilityLabel("\(row.picked ? "Added" : "Add"): \(row.venue.name)")
        .accessibilityAddTraits(row.picked ? .isSelected : [])
        .accessibilityHint(row.picked ? "Takes it out of your day" : "")
    }

    // MARK: Open

    private var details: some View {
        VStack(alignment: .leading, spacing: 6) {
            if !row.venue.blurb.isEmpty { fact(row.venue.blurb) }
            if let known = row.venue.knownFor, !known.isEmpty { fact("Known for: \(known)") }
            ForEach(Array(row.venue.tryThis.prefix(3).enumerated()), id: \.offset) { _, item in fact(Format.tryText(item)) }
            if let rating = row.rating { Text(rating).odyQuiet() }
            if let address = row.venue.address, !address.isEmpty {
                AddressLine(address: address, rest: "\(row.distance) away") { planner.tell(Message(text: "Address copied.", seconds: 4)) }
            } else {
                Text("\(row.distance) away").odyQuiet()
            }
            HStack(spacing: 20) {
                if let directions = row.directions {
                    Button("Directions") { openURL(directions) }.accessibilityLabel("Directions to \(row.venue.name)")
                }
                if let website {
                    Button("Website") { openURL(website) }.accessibilityLabel("Website of \(row.venue.name)")
                }
            }
            .buttonStyle(LinkButtonStyle())
        }
        .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func fact(_ text: String) -> some View {
        Text(text).odyFont(14).lineSpacing(2.5).foregroundStyle(Theme.textSecondary).fixedSize(horizontal: false, vertical: true)
    }

    /// It comes from the place's own entry, so it is a web address only if it looks like one.
    private var website: URL? {
        guard let url = row.venue.websiteUrl.flatMap(URL.init(string:)), ["http", "https"].contains(url.scheme?.lowercased()) else { return nil }
        return url
    }
}
