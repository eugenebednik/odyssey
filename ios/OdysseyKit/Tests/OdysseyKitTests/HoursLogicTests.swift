import Testing
@testable import OdysseyKit

@Suite("Hours status, copy and bar geometry")
struct HoursLogicTests {
    private func at(_ hour: Int, _ minute: Int = 0) -> Int { hour * 60 + minute }

    // MARK: Parsing

    @Test(arguments: [("00:00", 0), ("08:00", 480), ("14:20", 860), ("23:59", 1439), ("24:00", 1440)])
    func parsesClockText(text: String, expected: Int) {
        #expect(HoursLogic.minutes(text) == expected)
    }

    @Test(arguments: ["", "8:00", "08:0", "25:00", "24:01", "12:60", "ab:cd", "12-30", "12:30:00"])
    func rejectsMalformedClockText(text: String) {
        #expect(HoursLogic.minutes(text) == nil)
    }

    @Test(arguments: [(0, "00:00"), (605, "10:05"), (1440, "24:00"), (1560, "02:00"), (1439, "23:59")])
    func rendersClockText(minutes: Int, expected: String) {
        #expect(HoursLogic.clockText(minutes) == expected)
    }

    // MARK: Status — strings must match the prototype exactly

    @Test func openWellBeforeClosing() {
        let derived = HoursLogic.derive(Fixtures.hours([("10:00", "18:00")]), at: at(14, 20))
        #expect(derived == DerivedHours(status: .open, statusText: "Open until 18:00", hoursText: "10:00–18:00"))
        #expect(!derived.isClosed)
    }

    @Test func closingSoonAtExactlyNinetyMinutes() {
        let hours = Fixtures.hours([("10:00", "18:00")])
        #expect(HoursLogic.derive(hours, at: at(16, 30)).status == .closingSoon)
        #expect(HoursLogic.derive(hours, at: at(16, 30)).statusText == "Closing soon · 18:00")
        #expect(HoursLogic.derive(hours, at: at(16, 29)).status == .open)
        #expect(HoursLogic.derive(hours, at: at(17, 59)).status == .closingSoon)
    }

    @Test func opensLaterToday() {
        let derived = HoursLogic.derive(Fixtures.hours([("17:00", "24:00")]), at: at(14, 20))
        #expect(derived.status == .closed)
        #expect(derived.statusText == "Opens 17:00")
        #expect(derived.hoursText == "17:00–24:00")
        #expect(derived.isClosed)
    }

    @Test func closedForTodayAfterLastWindow() {
        let hours = Fixtures.hours([("10:00", "17:00")])
        #expect(HoursLogic.derive(hours, at: at(17, 0)).statusText == "Closed for today")
        #expect(HoursLogic.derive(hours, at: at(17, 0)).status == .closed)
        #expect(HoursLogic.derive(hours, at: at(22, 0)).status == .closed)
    }

    @Test func opensExactlyAtOpeningMinute() {
        let hours = Fixtures.hours([("10:00", "18:00")])
        #expect(HoursLogic.derive(hours, at: at(9, 59)).statusText == "Opens 10:00")
        #expect(HoursLogic.derive(hours, at: at(10, 0)).statusText == "Open until 18:00")
    }

    @Test func alwaysOpen() {
        let derived = HoursLogic.derive(Fixtures.hours([], alwaysOpen: true), at: at(3, 0))
        #expect(derived == DerivedHours(status: .open, statusText: "Always open", hoursText: "Open 24h"))
    }

    @Test func closesAtMidnightRendersAs2400() {
        let derived = HoursLogic.derive(Fixtures.hours([("12:00", "24:00")]), at: at(20, 0))
        #expect(derived.statusText == "Open until 24:00")
        let zero = HoursLogic.derive(Fixtures.hours([("12:00", "00:00")]), at: at(23, 0))
        #expect(zero.status == .closingSoon)
        #expect(zero.statusText == "Closing soon · 24:00")
    }

    @Test func afterMidnightClose() {
        let hours = Fixtures.hours([("18:00", "02:00")])
        #expect(HoursLogic.derive(hours, at: at(23, 0)).statusText == "Open until 02:00")
        #expect(HoursLogic.derive(hours, at: at(14, 0)).statusText == "Opens 18:00")
        // Small hours: still inside last night's window.
        #expect(HoursLogic.derive(hours, at: at(0, 15)).status == .open)
        #expect(HoursLogic.derive(hours, at: at(1, 0)).statusText == "Closing soon · 02:00")
        #expect(HoursLogic.derive(hours, at: at(2, 0)).statusText == "Opens 18:00")
    }

    @Test func splitServicePicksTheRightWindow() {
        let hours = Fixtures.hours([("19:00", "23:00"), ("12:00", "15:00")])
        #expect(HoursLogic.derive(hours, at: at(11, 0)).statusText == "Opens 12:00")
        #expect(HoursLogic.derive(hours, at: at(13, 0)).statusText == "Open until 15:00")
        #expect(HoursLogic.derive(hours, at: at(16, 0)).statusText == "Opens 19:00")
        #expect(HoursLogic.derive(hours, at: at(22, 0)).statusText == "Closing soon · 23:00")
        #expect(HoursLogic.derive(hours, at: at(23, 30)).statusText == "Closed for today")
        #expect(HoursLogic.derive(hours, at: at(13, 0)).hoursText == "12:00–15:00, 19:00–23:00")
    }

    @Test func noWindowsMeansClosedAllDayOrUnknown() {
        let closed = HoursLogic.derive(Fixtures.hours([], status: .closed), at: at(12))
        #expect(closed == DerivedHours(status: .closed, statusText: "Closed for today", hoursText: ""))

        let unknown = HoursLogic.derive(Fixtures.hours([], status: .unknown), at: at(12))
        #expect(unknown == DerivedHours(status: .unknown, statusText: "Hours unknown", hoursText: ""))
        #expect(!unknown.isClosed)
    }

    @Test func malformedWindowsAreIgnored() {
        let hours = Fixtures.hours([("nope", "18:00"), ("10:00", "18:00")])
        #expect(HoursLogic.derive(hours, at: at(12)).statusText == "Open until 18:00")
        #expect(HoursLogic.derive(Fixtures.hours([("nope", "x")], status: .unknown), at: at(12)).status == .unknown)
    }

    @Test func derivesFromWallClock() {
        let derived = HoursLogic.derive(Fixtures.hours([("10:00", "18:00")]), at: Fixtures.afternoon)
        #expect(derived.statusText == "Open until 18:00")
    }

    @Test func serverStatusIsIgnoredWhenWindowsAreKnown() {
        // The user moved the time setter: the stale server status must not win.
        let hours = Fixtures.hours([("10:00", "18:00")], status: .open)
        #expect(HoursLogic.derive(hours, at: at(20)).status == .closed)
    }

    // MARK: Bar geometry (08:00–24:00 scale)

    @Test func barSegmentMatchesThePrototype() {
        // Prototype: barL = (open-8)/16*100, barW = (close-open)/16*100
        let segments = HoursLogic.barSegments(Fixtures.hours([("10:00", "18:00")]))
        #expect(segments == [HoursBarSegment(start: 12.5, width: 50)])
    }

    @Test func barClipsBeforeEightAndAfterMidnight() {
        #expect(HoursLogic.barSegments(Fixtures.hours([("06:00", "12:00")])) == [HoursBarSegment(start: 0, width: 25)])
        #expect(HoursLogic.barSegments(Fixtures.hours([("20:00", "02:00")])) == [HoursBarSegment(start: 75, width: 25)])
        #expect(HoursLogic.barSegments(Fixtures.hours([("05:00", "07:30")])).isEmpty)
    }

    @Test func barForAlwaysOpenSplitAndEmpty() {
        #expect(HoursLogic.barSegments(Fixtures.hours([], alwaysOpen: true)) == [HoursBarSegment(start: 0, width: 100)])
        #expect(HoursLogic.barSegments(Fixtures.hours([])).isEmpty)
        let split = HoursLogic.barSegments(Fixtures.hours([("12:00", "16:00"), ("20:00", "24:00")]))
        #expect(split == [HoursBarSegment(start: 25, width: 25), HoursBarSegment(start: 75, width: 25)])
    }

    @Test func nowMarkerPositionAndClamping() {
        #expect(HoursLogic.nowMarker(at: at(16)) == 50)
        #expect(HoursLogic.nowMarker(at: at(8)) == 0)
        #expect(HoursLogic.nowMarker(at: at(3)) == 0)
        #expect(HoursLogic.nowMarker(at: 1440) == 100)
        #expect(abs(HoursLogic.nowMarker(at: at(14, 20)) - 39.5833) < 0.001)
    }
}
