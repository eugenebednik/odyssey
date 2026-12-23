import OdysseyKit
import SwiftUI

/// The three steps, and the menu. A step that can be opened is a button; one that cannot is words,
/// so that nobody presses something dead. In a trip its name stands here instead.
struct StepBar: View {
    let planner: PlannerModel
    /// The name of the trip on screen, or of a page that is not one of the steps.
    var title: String?
    /// The way back to this person's own day.
    var ownDay: (() -> Void)?

    @Environment(\.windowFrame) private var window
    @Environment(\.dynamicTypeSize) private var typeSize

    private static let steps: [(screen: Screen, label: String)] = [(.say, "Say it"), (.pick, "Pick places"), (.day, "Your day")]

    private var now: Int { planner.screen == .pick ? 1 : planner.screen == .day ? 2 : 0 }
    private func opens(_ index: Int) -> Bool { index != now && planner.canOpen(Self.steps[index].screen) }

    var body: some View {
        HStack(spacing: 0) {
            Group {
                if let title {
                    named(title)
                } else if typeSize.stacksButtons {
                    one
                } else {
                    ViewThatFits(in: .horizontal) {
                        all(tight: false)
                        all(tight: true)
                        one
                    }
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)

            Rectangle().fill(Theme.hairline()).frame(width: 1).padding(.vertical, 1)
            Button("Menu") { planner.openSheet(.menu) }
                .buttonStyle(LinkButtonStyle(color: Theme.text, size: 14.5))
                .padding(.horizontal, 10)
                .fixedSize()
        }
        .frame(minHeight: window.sideways ? 44 : 50)
        .fixedSize(horizontal: false, vertical: true)
        .padding(.vertical, 1)
        .odyPanel(radius: window.sideways ? 14 : Theme.Radius.rail)
    }

    // MARK: All three

    /// `tight` is for the phones that are 375 points wide: smaller gaps, and nothing left out.
    private func all(tight: Bool) -> some View {
        HStack(spacing: 0) {
            ForEach(Self.steps.indices, id: \.self) { index in
                if index > 0 {
                    Rectangle().fill(index <= now ? Theme.accent(0.7) : Theme.off).frame(minWidth: 5, maxWidth: 16, minHeight: 1, maxHeight: 1).accessibilityHidden(true)
                }
                if opens(index) {
                    Button { planner.goTo(Self.steps[index].screen) } label: { step(index, tight: tight) }.buttonStyle(.plain)
                } else {
                    step(index, tight: tight)
                }
            }
        }
        .frame(maxWidth: .infinity)
        .padding(.leading, tight ? 4 : 6)
    }

    private func step(_ index: Int, tight: Bool) -> some View {
        HStack(spacing: tight ? 4 : 5) {
            if index < now {
                Image(systemName: "checkmark").odyFont(11, .semibold).foregroundStyle(Theme.accentTextStrong)
            } else {
                Text("\(index + 1)")
                    .odyFont(12, .medium)
                    .foregroundStyle(index == now ? Theme.accentText : Theme.muted)
                    .padding(4)
                    .frame(minWidth: 21, minHeight: 21)
                    .overlay { Circle().strokeBorder(index == now ? Theme.accent : Theme.off, lineWidth: 1.3) }
                    .shadow(color: index == now ? Theme.accent(0.8) : .clear, radius: 5)
            }
            Text(Self.steps[index].label)
                .odyFont(tight ? 13.5 : 14, index == now ? .medium : .regular)
                .foregroundStyle(index == now ? Theme.accentText : opens(index) ? Theme.textSecondary : Theme.muted)
                .lineLimit(1)
                .fixedSize()
        }
        .padding(.horizontal, tight ? 2 : 5)
        .frame(minHeight: Theme.hitTarget)
        .contentShape(Rectangle())
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Step \(index + 1) of 3: \(Self.steps[index].label)\(index < now ? ", done" : "")")
        .accessibilityAddTraits(index == now ? .isSelected : [])
        .accessibilityAddTraits(opens(index) ? .isButton : [])
    }

    // MARK: One of them, when the text is large

    private var one: some View {
        // The nearest one that opens: a day that came back from the last time has no list before it.
        let back = (0..<now).last(where: opens)
        return HStack(spacing: 0) {
            if let back { arrow(back, "chevron.left", "Back to") }
            Text("\(now + 1) of 3: \(Self.steps[now].label)")
                .odyFont(14.5, .medium)
                .foregroundStyle(Theme.accentText)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.leading, back == nil ? 12 : 0)
                .padding(.vertical, 6)
                .accessibilityAddTraits(.isSelected)
            if now + 1 < Self.steps.count, opens(now + 1) { arrow(now + 1, "chevron.right", "On to") }
        }
    }

    private func arrow(_ index: Int, _ symbol: String, _ way: String) -> some View {
        arrow(symbol, "\(way) \(Self.steps[index].label)") { planner.goTo(Self.steps[index].screen) }
    }

    private func arrow(_ symbol: String, _ label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol).odyFont(14, .medium).foregroundStyle(Theme.accentTextStrong)
                .frame(minWidth: Theme.hitTarget, minHeight: Theme.hitTarget)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
    }

    // MARK: A trip

    private func named(_ title: String) -> some View {
        // With large text the name needs the room, so the way back is the arrow alone, as in the steps.
        let large = typeSize.stacksButtons
        return HStack(spacing: large ? 0 : 10) {
            if large {
                if let ownDay { arrow("chevron.left", "My day", action: ownDay) }
            } else if let ownDay {
                Button(action: ownDay) { Label("My day", systemImage: "chevron.left").labelStyle(TightLabelStyle()) }
                    .buttonStyle(LinkButtonStyle())
                    .fixedSize()
            } else {
                LogoMark(size: 18)
            }
            Text(title).odyFont(15, .medium).foregroundStyle(Theme.text).fixedSize(horizontal: false, vertical: true).padding(.vertical, 6)
        }
        .padding(.leading, large && ownDay != nil ? 0 : 12)
    }
}

/// An arrow close to its word.
struct TightLabelStyle: LabelStyle {
    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 5) {
            configuration.icon
            configuration.title
        }
    }
}
