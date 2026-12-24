import OdysseyKit
import SwiftUI

/// Step 1. The first visit has one question and nothing else: no map, no location, no settings.
/// Later, when a place is known, the three settings stand under it.
struct SayView: View {
    let planner: PlannerModel

    @Environment(\.windowFrame) private var window
    @Environment(\.openPage) private var openPage

    private var first: Bool { planner.place == nil }

    var body: some View {
        VStack(alignment: .leading, spacing: 0) {
            if first, !window.sideways { BrandLine().padding(.bottom, 14) }
            Text(planner.picks.isEmpty ? "What do you feel like doing?" : "What else do you feel like?")
                .odyHeading(window.sideways ? 19 : window.wide && first ? 28 : 23)
                .stepHeading()
            if !planner.picks.isEmpty {
                EarlierPlaces(planner: planner, rows: planner.pickedRows, line: Text(
                    planner.picks.count == 1 ? "Your place stays in your day." : "Your \(planner.picks.count) places stay in your day."
                )).padding(.top, 10)
            } else if first {
                Text("Say it in your own words. I'll show what's open nearby, you pick what you like, and I'll put it in order for your day.").odyLine().padding(.top, 4)
            }
            SearchField(planner: planner, words: planner.fieldWords, glows: !planner.bar.glows, typed: planner.typeWords).padding(.top, 14)
            Text("Or tap one:").odyQuiet().padding(.top, 14).padding(.bottom, 8)
            IdeaTiles(ideas: PlannerModel.allIdeas) { planner.say($0) }
            if first {
                SentenceWithLink(text: "No account needed. Your searches aren't kept.", link: "Privacy") { openPage(.privacy) }.padding(.top, 14)
            } else {
                SettingCells(planner: planner).padding(.top, 14)
                if let sky = planner.weatherLine, !window.sideways { Text(sky).odyQuiet().padding(.top, 12) }
            }
        }
    }
}

/// "What do you feel like doing?", with its button. It holds the words of last time.
struct SearchField: View {
    let planner: PlannerModel
    let words: String
    var glows = false
    /// Told what is typed, where that is to stay.
    var typed: (String) -> Void = { _ in }

    @State private var text = ""
    @State private var blank = false
    @FocusState private var isFocused: Bool

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            AskField(label: "What do you feel like doing?", placeholder: "Museums, lunch, a park", button: "Search", text: $text, glows: glows, isFocused: $isFocused, submit: submit)
            if blank { WrongText("Type a few words, or tap one of the ideas.") }
        }
        .onChange(of: words, initial: true) {
            text = words
            blank = false
        }
        .onChange(of: text) {
            if !text.isEmpty { blank = false }
            if text != words { typed(text) }
        }
    }

    private func submit() {
        blank = !planner.say(text)
        isFocused = blank
        if blank { AccessibilityNotification.Announcement("Type a few words, or tap one of the ideas.").post() }
    }
}

/// One tap instead of typing: each looks for exactly the words on it.
struct IdeaTiles: View {
    let ideas: [String]
    let choose: (String) -> Void

    @Environment(\.windowFrame) private var window
    @Environment(\.dynamicTypeSize) private var typeSize

    private static let symbols = ["Museums": "building.columns", "Food": "fork.knife", "A bike ride": "bicycle", "Just explore": "safari"]

    var body: some View {
        if window.sideways, !typeSize.stacksCells {
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 8) { tiles }
                pairs
            }
        } else if typeSize.stacksButtons {
            VStack(spacing: 8) { tiles }
        } else {
            pairs
        }
    }

    private var pairs: some View {
        LazyVGrid(columns: [GridItem(.flexible(), spacing: 8), GridItem(.flexible())], spacing: 8) { tiles }
    }

    private var tiles: some View {
        ForEach(ideas, id: \.self) { idea in
            let shape = RoundedRectangle(cornerRadius: Theme.Radius.button, style: .continuous)
            Button { choose(idea) } label: {
                HStack(spacing: 8) {
                    // As wide as the widest of them, so the words stand in line.
                    Image(systemName: Self.symbols[idea] ?? "sparkles").odyFont(16).foregroundStyle(Theme.accentTextStrong).frame(minWidth: 26).accessibilityHidden(true)
                    Text(idea).odyFont(15, .medium).foregroundStyle(Theme.text)
                }
                .padding(.horizontal, window.sideways ? 8 : 12)
                .frame(maxWidth: .infinity, minHeight: window.sideways ? 44 : 52, alignment: .leading)
                .background { shape.fill(Theme.accent(0.05)) }
                .overlay { shape.strokeBorder(Theme.accent(0.35), lineWidth: 1) }
                .contentShape(shape)
            }
            .buttonStyle(.plain)
        }
    }
}
