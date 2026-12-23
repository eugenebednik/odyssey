import CoreGraphics
import Foundation
import Testing
@testable import OdysseyKit

private let free = CGRect(x: 0, y: 0, width: 1000, height: 800)

private func pin(_ id: String, _ x: Double, _ y: Double, _ rank: PinRank = .other, width: Double = 100) -> PinToPlace {
    PinToPlace(id: id, at: CGPoint(x: x, y: y), rank: rank, nameWidth: width)
}

@Suite("Names on pins")
struct PinNamesTests {
    @Test func showsThemWhereThereIsRoom() {
        let placed = PinLabels.place([pin("a", 300, 300), pin("b", 600, 300)], free: free, names: true)
        #expect(placed == ["a": PlacedPin(dot: false, nameShift: 0), "b": PlacedPin(dot: false, nameShift: 0)])
    }

    @Test func andNoneOnASmallScreen() {
        #expect(PinLabels.place([pin("a", 300, 300)], free: free, names: false) == ["a": PlacedPin(dot: false)])
    }

    @Test func movesOneAsideBeforeLeavingItOutAndNeverOverAnotherPin() throws {
        let placed = PinLabels.place([pin("a", 300, 300), pin("b", 360, 300)], free: free, names: true)
        // "a" goes left, away from "b"; "b" then has the right to itself.
        let left = try #require(placed["a"]?.nameShift), right = try #require(placed["b"]?.nameShift)
        #expect(left < 0)
        #expect(right > 0)
        let crowd = PinLabels.place([pin("left", 245, 300), pin("middle", 300, 300), pin("right", 355, 300)], free: free, names: true)
        #expect(crowd["middle"] == PlacedPin(dot: false))
    }

    @Test func theImportantOneGetsItsNameFirst() {
        let pins = [pin("plain", 300, 300), pin("open", 330, 345, .open)]
        #expect(PinLabels.place(pins, free: free, names: true)["open"]?.nameShift == 0)
    }

    @Test func staysInsideThePartOfTheMapThatIsFree() throws {
        let shift = try #require(PinLabels.place([pin("a", 40, 300)], free: free, names: true)["a"]?.nameShift)
        #expect(shift > 0)
        let narrow = CGRect(x: 0, y: 0, width: 150, height: 800)
        #expect(PinLabels.place([pin("a", 40, 300)], free: narrow, names: true)["a"] == PlacedPin(dot: false))
    }

    @Test func aLongNameTakesNoMoreRoomThanItIsDrawnIn() {
        func near(_ width: Double) -> [String: PlacedPin] { PinLabels.place([pin("a", 200, 300, width: width)], free: free, names: true) }
        #expect(near(900) == near(PinLabels.nameMaxWidth))
    }
}

@Suite("Pins that shrink to a dot")
struct PinDotsTests {
    private func dots(_ pins: PinToPlace..., you: CGPoint? = nil) -> [String: Bool] {
        PinLabels.place(pins, free: free, names: false, you: you).mapValues(\.dot)
    }

    @Test func oneThatWouldHideAMoreImportantOneAndNeverThoseOpenOrPicked() {
        #expect(dots(pin("a", 300, 300), pin("b", 305, 303)) == ["a": false, "b": true])
        #expect(dots(pin("shut", 300, 300, .closed), pin("b", 305, 303)) == ["shut": true, "b": false])
        #expect(dots(pin("a", 300, 300, .picked), pin("b", 305, 303, .picked)) == ["a": false, "b": false])
    }

    @Test func thePersonsOwnMarkStaysInSight() {
        #expect(dots(pin("a", 300, 325), you: CGPoint(x: 300, y: 300)) == ["a": true])
        #expect(dots(pin("a", 300, 325)) == ["a": false])
    }
}
