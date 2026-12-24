import OdysseyKit
import SwiftUI

/// The next thing to do, always in the same place.
struct BottomBar: View {
    let text: String
    /// Under it: where "Directions to stop 2" leads.
    var detail: String?
    var symbol: String?
    var glows = true
    /// What it does, where its words can change and it still does the same.
    var kind: String?
    let action: () -> Void

    @Environment(\.windowFrame) private var window
    @Environment(\.presses) private var presses

    var body: some View {
        Button { if presses?.hears(kind ?? text) != false { action() } } label: { BarLabel(text: text, detail: detail, symbol: symbol) }
            .buttonStyle(OdyButtonStyle(glows ? .glow : .plain, minHeight: window.sideways ? 46 : 50))
    }
}

private struct PressesKey: EnvironmentKey {
    static let defaultValue: PressGuard? = nil
}

extension EnvironmentValues {
    /// One for all bottom bars: "Plan my day" and "Stop" are two of them at the same place.
    var presses: PressGuard? {
        get { self[PressesKey.self] }
        set { self[PressesKey.self] = newValue }
    }
}

struct BarLabel: View {
    let text: String
    var detail: String?
    var symbol: String?

    var body: some View {
        HStack(spacing: 11) {
            if let symbol { Image(systemName: symbol).odyFont(16).accessibilityHidden(true) }
            VStack(spacing: 1) {
                Text(text)
                if let detail { Text(detail).odyFont(12.5).foregroundStyle(Theme.textTertiary) }
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .accessibilityElement(children: .combine)
    }
}

// MARK: - Step 2

/// From "Add 2 or more places" to "Plan my day". The planner says what is next; here it gets its button.
struct PickBar: View {
    let planner: PlannerModel

    var body: some View {
        let bar = planner.bar
        let wait = bar.kind == .retry ? planner.retryIn : 0
        if bar.kind == .none {
            HintThread(text: bar.text, picked: planner.picks.count)
        } else {
            BottomBar(text: wait > 0 ? "Try again in \(wait) s" : bar.text, glows: bar.glows && bar.kind != .stop, kind: "\(bar.kind)", action: press).disabled(wait > 0)
        }
    }

    private func press() {
        switch planner.bar.kind {
        case .none: break
        case .stop: planner.stop()
        case .retry: planner.retry()
        case .widen: planner.widen()
        case .anotherDay: planner.seeAnotherDay()
        case .plan, .update, .back: planner.openDay()
        }
    }
}

/// Words with a line of empty circles: what is still missing for a day.
private struct HintThread: View {
    let text: String
    let picked: Int

    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        HStack(spacing: 14) {
            if !typeSize.stacksButtons { thread }
            words.odyFont(14.5).lineSpacing(2).foregroundStyle(Theme.textSecondary)
                .fixedSize(horizontal: false, vertical: true)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .padding(.horizontal, 4)
        .frame(minHeight: 50)
        .accessibilityElement(children: .combine)
    }

    /// What to do stands out from what it is for: "Add 2 or more places" to plan your day.
    private var words: Text {
        guard let what = text.range(of: " to plan") else { return Text(text) }
        return Text(text[..<what.lowerBound]).fontWeight(.semibold).foregroundStyle(Theme.text) + Text(text[what.lowerBound...])
    }

    private var thread: some View {
        HStack(spacing: 0) {
            end
            ForEach(0..<2, id: \.self) { index in
                line
                if index < picked {
                    Image(systemName: "checkmark").font(.system(size: 8, weight: .bold)).foregroundStyle(Theme.accentText)
                        .frame(width: 16, height: 16).overlay { Circle().strokeBorder(Theme.accent, lineWidth: 1.4) }
                } else {
                    Circle().strokeBorder(Theme.accent, style: StrokeStyle(lineWidth: 1.4, dash: [2.6, 2.6])).frame(width: 16, height: 16)
                }
            }
            line
            end
        }
        .accessibilityHidden(true)
    }

    private var end: some View { Circle().fill(Theme.accentText).frame(width: 5, height: 5) }
    private var line: some View { Rectangle().fill(Theme.accent(0.7)).frame(width: 8, height: 1) }
}

// MARK: - Step 3

/// The one next thing on "Your day", as the planner sees it.
struct DayBar: View {
    let planner: PlannerModel
    let trips: TripModel

    @Environment(\.openURL) private var openURL

    var body: some View {
        if let action = planner.mainAction {
            let wait = isRetry(action) ? planner.retryIn : 0
            BottomBar(
                text: wait > 0 ? "Try again in \(wait) s" : action.text, detail: detail(action), symbol: symbol(action), glows: !isStop(action), kind: kind(action)
            ) { press(action) }
            .disabled(wait > 0 || (isGroup(action) && trips.busy))
        }
    }

    private func kind(_ action: MainAction) -> String {
        switch action {
        case .stop: "stop"
        case .retry: "retry"
        case .update: "update"
        case .newDay: "newDay"
        case .share: "share"
        case .sendToGroup: "sendToGroup"
        case .directions, .directionsBack: "directions"
        }
    }

    private func isRetry(_ action: MainAction) -> Bool { if case .retry = action { true } else { false } }
    private func isStop(_ action: MainAction) -> Bool { if case .stop = action { true } else { false } }
    private func isGroup(_ action: MainAction) -> Bool { if case .sendToGroup = action { true } else { false } }

    private func detail(_ action: MainAction) -> String? {
        if case .directions(_, _, let name, _) = action { name } else { nil }
    }

    private func symbol(_ action: MainAction) -> String? {
        switch action {
        case .directions, .directionsBack: Symbols.directions
        case .share: Symbols.share
        case .sendToGroup: "person.2"
        case .stop, .retry, .update, .newDay: nil
        }
    }

    private func press(_ action: MainAction) {
        switch action {
        case .stop: planner.stop()
        case .retry: planner.retry()
        case .update: planner.makeDay()
        case .newDay: planner.clearDay()
        case .share: planner.openSheet(.share)
        case .sendToGroup: tellGroup()
        case .directions(_, _, _, let url), .directionsBack(_, let url):
            planner.setOff()
            if let url { openURL(url) }
        }
    }

    /// The trip has a screen of its own, so when it did not work that has to be said here.
    private func tellGroup() {
        guard let day = planner.day, let title = planner.dayTexts?.title, !trips.busy else { return }
        planner.dismissMessage()
        // The trip itself says it when one day takes the place of another.
        let first = trips.hosted?.sharedPlan == nil
        Task {
            await trips.sharePlan(title: title, plan: TripPlan(day.response, timeZone: day.basis.zone ?? planner.zone))
            if let error = trips.error {
                trips.dismissError()
                planner.tell(Message(text: error, retry: tellGroup))
            } else if first, trips.trip?.sharedPlan != nil {
                planner.tell(Message(text: "The group sees this day now.", seconds: 6))
            }
        }
    }
}

enum Symbols {
    static let directions = "location"
    static let share = "square.and.arrow.up"
}

// MARK: - The message

/// The one message, above the bar: what was just done, with the way back; or what went wrong, with
/// "Try again". The frame reads it out, so it is not said here a second time.
struct MessageStrip: View {
    let message: Message
    /// The person took it back, or tries again.
    let answered: () -> Void

    var body: some View {
        Strip(text: message.text) {
            if let undo = message.undo {
                Button("Undo") {
                    answered()
                    undo()
                }
            } else if let retry = message.retry {
                Button("Try again") {
                    answered()
                    retry()
                }
            } else if let action = message.action {
                Button(action.label) { action.run() }
            }
        }
    }
}
