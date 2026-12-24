import OdysseyKit
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

/// Only when somebody has asked for something and no place is known yet. Once one is, the search
/// starts by itself, and Back never comes here again.
struct WhereView: View {
    let planner: PlannerModel

    @Environment(\.windowFrame) private var window

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            Button { planner.back() } label: { Label("Back", systemImage: "chevron.left").labelStyle(TightLabelStyle()) }
                .buttonStyle(LinkButtonStyle())
                .padding(.top, -10)
            Text(WhereForm.title(planner)).odyHeading(window.wide && !window.sideways ? 28 : 23).stepHeading()
            Text(line).odyLine().padding(.top, 2)
            WhereForm(planner: planner).padding(.top, 16)
        }
    }

    private var line: String {
        let words = planner.pendingWords ?? ""
        if planner.choices != nil { return "There is more than one." }
        if WhereForm.isBlocked(planner) {
            return "Your \(DeviceName.current) isn't sharing your location. That's fine: a place works just as well. I'll look for \"\(words)\" there."
        }
        return "I'll look for \"\(words)\" around there."
    }
}

/// From the phone, or typed. The same form on the page "Where" and in the sheet of the Where cell.
/// One button glows: "Use my location", until something is typed or it cannot help.
struct WhereForm: View {
    let planner: PlannerModel

    @Environment(\.openURL) private var openURL
    @State private var text = ""
    @State private var showsHelp = false
    @FocusState private var isFocused: Bool

    static func isBlocked(_ planner: PlannerModel) -> Bool { planner.locationBlocked || planner.permission == .denied }

    static func title(_ planner: PlannerModel) -> String {
        if planner.choices != nil { return "Which \"\(planner.typed)\"?" }
        return isBlocked(planner) && planner.sheet == nil ? "Type a place to look around" : "Where should I look?"
    }

    private var blocked: Bool { Self.isBlocked(planner) }
    private var noFix: Bool { planner.placeError?.kind == .noFix }
    /// The field comes first when the phone cannot tell where it is, or is where the search is already.
    /// A place kept since before Odyssey was closed can be somewhere else by now.
    private var fieldOnly: Bool { blocked || noFix || (planner.placeSource == .device && planner.here != nil) }
    private var fieldGlows: Bool { fieldOnly || !text.trimmingCharacters(in: .whitespaces).isEmpty }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if let choices = planner.choices {
                several(choices)
            } else if planner.locating != .no {
                VStack(alignment: .leading, spacing: 10) {
                    Text("Finding you. If your \(DeviceName.current) asks, choose Allow.").odyLine()
                    BusyLine()
                    Button("Type a place instead") { planner.stopFinding() }.buttonStyle(LinkButtonStyle())
                }
            } else {
                form
            }
        }
        // The question is on this page and nowhere else, so its field may bring the keyboard with it.
        .task(id: blocked || planner.placeError != nil) {
            guard planner.choices == nil, planner.locating == .no, blocked || planner.placeError != nil else { return }
            try? await Task.sleep(for: .milliseconds(350))
            isFocused = true
        }
    }

    private var form: some View {
        VStack(alignment: .leading, spacing: 0) {
            if !fieldOnly {
                Button { planner.useDevice() } label: { Label("Use my location", systemImage: "scope") }
                    .buttonStyle(OdyButtonStyle(fieldGlows ? .plain : .glow))
                Text("Your \(DeviceName.current) asks first. I use it to search. If you make a day, its start stays only on this \(DeviceName.current).").odyQuiet().padding(.top, 9).padding(.bottom, 18)
            }
            Text(fieldOnly ? "City, area or address" : "Or type a place").odyLabel().padding(.bottom, 6).accessibilityHidden(true)
            AskField(
                label: "City, area or address", placeholder: fieldOnly ? "For example: Lisbon" : "City, area or address", button: "Look here",
                text: $text, glows: fieldGlows, submitLabel: .go, isFocused: $isFocused
            ) { planner.typePlace(text) }
            if planner.placeBusy { BusyLine().padding(.top, 10) }
            if let wrong = planner.placeErrorText {
                if noFix || planner.placeError?.kind == .failed {
                    SentenceWithLink(
                        text: wrong, link: planner.retryIn > 0 ? "Try again in \(planner.retryIn) s" : "Try again", color: Theme.warning, size: 14, isEnabled: planner.retryIn == 0
                    ) { planner.retry() }
                    .padding(.top, 10)
                } else {
                    WrongText(wrong).padding(.top, 10)
                }
            }
            if blocked { help.padding(.top, 6) }
        }
    }

    /// Folded: a place works just as well.
    private var help: some View {
        VStack(alignment: .leading, spacing: 4) {
            Button { showsHelp.toggle() } label: {
                HStack(spacing: 6) {
                    Text("I'd rather share my location")
                    Image(systemName: showsHelp ? "chevron.up" : "chevron.down").imageScale(.small).accessibilityHidden(true)
                }
            }
            .buttonStyle(LinkButtonStyle())
            .accessibilityHint(showsHelp ? "Hides how" : "Shows how")
            if showsHelp {
                Text("Open Settings, choose Odyssey, then Location, then While Using the App.").odyLine()
                #if canImport(UIKit)
                Button("Open Settings") {
                    if let settings = URL(string: UIApplication.openSettingsURLString) { openURL(settings) }
                }
                .buttonStyle(OdyButtonStyle())
                .padding(.top, 6)
                #endif
            }
        }
    }

    // MARK: Several with the same name

    private func several(_ choices: [LocationResult]) -> some View {
        VStack(alignment: .leading, spacing: 0) {
            ForEach(Array(choices.enumerated()), id: \.offset) { index, place in
                if index > 0 { Divider1() }
                let (name, region) = Self.nameAndRegion(place)
                ListRow(symbol: "mappin.and.ellipse", title: name, detail: region) { planner.setPlace(place) }
            }
            Button("Type another place") {
                text = ""
                planner.typeAnother()
                isFocused = true
            }
            .buttonStyle(LinkButtonStyle())
            .padding(.top, 4)
        }
    }

    /// "Springfield, Illinois" over "United States".
    static func nameAndRegion(_ place: LocationResult) -> (String, String?) {
        var parts = place.detail?.components(separatedBy: ", ") ?? []
        let region = parts.isEmpty ? nil : parts.removeLast()
        return (([place.longName ?? place.label] + parts).joined(separator: ", "), region)
    }
}
