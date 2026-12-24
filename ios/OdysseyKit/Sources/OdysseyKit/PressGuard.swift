import Foundation

/// The bottom button becomes another one under the finger: the second tap of a double tap on "Plan my
/// day" must not land on "Stop". Only a press on the button itself starts this. Whoever taps "Add" and
/// then the button means both.
@MainActor
public final class PressGuard {
    public nonisolated static let pause: Duration = .milliseconds(700)

    private var last: (kind: String, at: ContinuousClock.Instant)?

    public init() {}

    /// A press on the button while it does `kind`. False = it was meant for what was there a moment
    /// ago.
    public func hears(_ kind: String, at now: ContinuousClock.Instant = .now) -> Bool {
        if let last, last.kind != kind, now - last.at < Self.pause { return false }
        last = (kind, now)
        return true
    }
}
