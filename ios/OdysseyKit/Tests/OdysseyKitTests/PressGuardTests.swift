import Testing
@testable import OdysseyKit

@Suite("Two presses on the bottom button")
@MainActor
struct PressGuardTests {
    private let start = ContinuousClock.now

    @Test func theSecondTapOfADoubleTapDoesNotLandOnWhatTheButtonHasBecome() {
        let presses = PressGuard()
        #expect(presses.hears("plan", at: start))
        #expect(!presses.hears("stop", at: start + .milliseconds(200)))
        // A press that is not heard does not make it wait any longer.
        #expect(!presses.hears("stop", at: start + .milliseconds(699)))
        #expect(presses.hears("stop", at: start + .milliseconds(700)))
    }

    /// "Back to my day" becomes "Update my day" by a tap on "Add", and then it is pressed at once.
    @Test func aChangeByATapElsewhereIsNoReasonToWait() {
        let presses = PressGuard()
        #expect(presses.hears("update", at: start))
        #expect(presses.hears("back", at: start + .seconds(5)))
        #expect(presses.hears("update", at: start + .seconds(8)))
    }

    @Test func theSameButtonHearsEveryPress() {
        let presses = PressGuard()
        #expect(presses.hears("directions", at: start))
        #expect(presses.hears("directions", at: start + .milliseconds(100)))
    }
}
