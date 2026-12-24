import Foundation
import Testing
@testable import OdysseyKit

private func at(_ hour: Int, _ minute: Int = 0) -> Int { hour * 60 + minute }

/// What a row says about a place with these hours. 23 December 2026 is a Wednesday, and today.
private func says(_ hours: Hours, _ minutes: Int, on date: String = Fixtures.date) -> String {
    HoursLogic.status(hours, on: date, at: minutes).text(today: Fixtures.date, .h12).replacingOccurrences(of: nb, with: " ")
}

private func kind(_ hours: Hours, _ minutes: Int, on date: String = Fixtures.date) -> StatusKind {
    HoursLogic.status(hours, on: date, at: minutes).kind
}

@Suite("Hours: whether a place is open, worked out on the device")
struct HoursLogicTests {
    private let museum = Fixtures.hours()

    @Test func openWellBeforeClosingAndFromTheOpeningMinuteOn() {
        #expect(HoursLogic.status(museum, on: Fixtures.date, at: at(12, 40)) == PlaceStatus(kind: .open, date: Fixtures.date, closes: "18:00"))
        #expect(says(museum, at(12, 40)) == "Open until 6 PM")
        #expect(kind(museum, at(10)) == .open)
    }

    @Test func closesSoonInTheLastNinetyMinutesBothEndsIncluded() {
        #expect(kind(museum, at(16, 29)) == .open)
        #expect(kind(museum, at(16, 30)) == .soon)
        #expect(says(museum, at(17, 59)) == "Closes soon, at 6 PM")
    }

    @Test func opensLaterSaysUntilWhenSoThatAVisitCanBeThoughtOf() {
        #expect(says(museum, at(9)) == "Opens at 10 AM, closes 6 PM")
        #expect(HoursLogic.status(museum, on: Fixtures.date, at: at(9)) == PlaceStatus(kind: .later, date: Fixtures.date, opens: "10:00", closes: "18:00"))
    }

    @Test func closedSinceClosedTodayAndClosedOnAnotherDay() {
        #expect(says(museum, at(18)) == "Closed since 6 PM")
        #expect(says(Fixtures.hours([]), at(12)) == "Closed today")
        #expect(says(Fixtures.hours([]), at(12), on: "2026-12-24") == "Closed on Thursday")
    }

    @Test func aMidnightCloseIsTheEndOfTheDay() {
        let kitchen = Fixtures.kitchen.hours
        #expect(says(kitchen, at(12, 40)) == "Opens at 5 PM, closes 12 AM")
        #expect(HoursLogic.status(kitchen, on: Fixtures.date, at: at(20)).text(today: Fixtures.date, .h24) == "Open until 24:00")
        #expect(kind(kitchen, at(22, 30)) == .soon)
    }

    @Test func alwaysOpenAndOpenAroundTheClockFromOneDayToTheNext() {
        #expect(says(Hours(status: .open, statusText: "", alwaysOpen: true, today: []), at(3)) == "Open 24 hours")
        #expect(says(Fixtures.hours([("00:00", "24:00")]), at(23, 30)) == "Open 24 hours")
    }

    /// Open around the clock on every other day: the date's own hours count all the same.
    @Test func shutOnAHolidayAlsoWhenItNeverClosesOtherwise() throws {
        var hours = Fixtures.hours([("00:00", "24:00")], onDates: ["2026-12-25": []])
        hours.alwaysOpen = true
        #expect(says(hours, at(12)) == "Open past midnight")
        let christmas = try #require(WallClock(string: "2026-12-25T12:00"))
        #expect(HoursLogic.status(hours, at: christmas).kind == .closed)
        let stop = PlanRequestStop(venue: Fixtures.venue(hours: hours), at: christmas)
        #expect(!stop.hours.alwaysOpen)
        #expect(stop.hours.status == .closed)
    }

    @Test func openPastMidnightIsNotOpen24Hours() {
        // Around the clock today and tomorrow, and shut the day after.
        let kiosk = Fixtures.hours([("00:00", "24:00")], onDates: ["2026-12-25": []])
        #expect(says(kiosk, at(12)) == "Open past midnight")
        #expect(says(kiosk, at(12), on: "2026-12-24") == "Open until 12 AM")
        // The day after the last dated one is the ordinary week's.
        #expect(says(kiosk, at(12), on: "2026-12-29") == "Open past midnight")
        // Shut every Sunday, and nothing in the dated week says so.
        var weekly = Fixtures.hours([("00:00", "24:00")], onWeekdays: [7: []])
        weekly.week = weekly.week?.filter { !$0.windows.isEmpty }
        #expect(says(weekly, at(12)) == "Open past midnight")
    }

    @Test func aDayInTwoHalves() {
        let bistro = Fixtures.hours([("19:00", "23:00"), ("12:00", "15:00")])
        #expect(says(bistro, at(12, 30)) == "Open until 3 PM")
        #expect(says(bistro, at(16)) == "Opens at 7 PM, closes 11 PM")
        #expect(says(bistro, at(23, 10)) == "Closed since 11 PM")
    }

    @Test func noHoursAtAllIsNotClosed() {
        #expect(says(Fixtures.unknownHours, at(12)) == "Hours unknown")
        // Nor is a list without that day.
        var dated = museum
        dated.usual = nil
        #expect(says(dated, at(12), on: "2027-02-01") == "Hours unknown")
    }

    @Test func goesByTheWindowsNotByWhatWasTrueWhenTheListWasMade() {
        var stale = museum
        stale.status = .closed
        stale.statusText = "Closed for today"
        #expect(kind(stale, at(12)) == .open)
    }

    @Test func malformedWindowsAreLeftOut() {
        #expect(says(Fixtures.hours([("soon", "18:00"), ("10:00", "18:00")]), at(12)) == "Open until 6 PM")
        #expect(says(Fixtures.hours([("10:00", "25:00")]), at(12)) == "Closed today")
    }

    @Test func hoursAfterMidnightBelongToYesterday() {
        // Shut on Wednesdays; on Tuesday it was open until 2 in the morning.
        var weekly = Fixtures.hours([("18:00", "02:00")], onWeekdays: [3: []])
        weekly.week = nil
        let early = HoursLogic.status(weekly, on: Fixtures.date, at: at(0, 15))
        #expect(early.kind == .open)
        #expect(early.closes == "02:00")
        #expect(kind(weekly, at(1)) == .soon)
        #expect(says(weekly, at(1)) == "Closes soon, at 2 AM")
        // Not "closed since 2 AM": today it does not open.
        #expect(says(weekly, at(2)) == "Closed today")
        #expect(says(weekly, at(23, 30)) == "Closed today")
        // The evening before, the same window is one piece.
        #expect(says(weekly, at(23), on: "2026-12-22") == "Open until 2 AM")
        #expect(says(weekly, at(17), on: "2026-12-22") == "Opens at 6 PM, closes 2 AM")

        // The dated week knows about last night's holiday; the ordinary week must not contradict it.
        let holiday = Fixtures.hours([("18:00", "02:00")], onDates: ["2026-12-24": []])
        #expect(kind(holiday, at(1), on: "2026-12-25") == .later)
        #expect(kind(holiday, at(1), on: "2026-12-24") == .soon)
    }

    @Test func takesTheHoursOfTheDateItselfThenOfItsWeekday() {
        let hours = Fixtures.hours(onDates: ["2026-12-25": [("12:00", "16:00")]], onWeekdays: [1: []])
        #expect(HoursLogic.windows(hours, on: "2026-12-25") == [HoursWindow(open: "12:00", close: "16:00")])
        #expect(HoursLogic.windows(hours, on: "2027-01-04") == [])
        #expect(HoursLogic.windows(hours, on: "2027-01-05") == [HoursWindow(open: "10:00", close: "18:00")])
        #expect(HoursLogic.windows(Fixtures.unknownHours, on: Fixtures.date) == nil)
    }

    @Test func daylightSavingNight() {
        // New York, Sunday 8 March 2026: after 1:59 comes 3:00. And 1 November: 1 AM comes twice.
        var bar = Fixtures.hours([("18:00", "04:00")])
        bar.week = nil
        func status(_ instant: String) -> [String] {
            let local = WallClock(date: Fixtures.moment(instant), in: Fixtures.newYork)
            return [local.localTimeString, HoursLogic.status(bar, at: local).kind.rawValue]
        }
        #expect(status("2026-03-08T06:59:00Z") == ["2026-03-08T01:59", "open"])
        #expect(status("2026-03-08T07:00:00Z") == ["2026-03-08T03:00", "soon"])
        #expect(status("2026-03-08T08:00:00Z") == ["2026-03-08T04:00", "later"])
        #expect(status("2026-11-01T05:30:00Z") == ["2026-11-01T01:30", "open"])
        #expect(status("2026-11-01T06:30:00Z") == ["2026-11-01T01:30", "open"])
        #expect(status("2026-11-01T09:00:00Z") == ["2026-11-01T04:00", "later"])
    }

    @Test func openFirstThenLaterThenUnknownThenClosedInTheServersOrder() {
        let venues = [
            Fixtures.venue("closed", hours: Fixtures.hours([])), Fixtures.venue("unknown", hours: Fixtures.unknownHours),
            Fixtures.venue("later", hours: Fixtures.kitchen.hours), Fixtures.venue("soon", hours: Fixtures.hours([("09:00", "13:00")])),
            Fixtures.venue("open"), Fixtures.venue("closed too", hours: Fixtures.hours([("08:00", "09:00")])), Fixtures.venue("open too"),
        ]
        let sorted = HoursLogic.sorted(venues, at: WallClock(string: "\(Fixtures.date)T12:40")!)
        #expect(sorted.map(\.id) == ["soon", "open", "open too", "later", "unknown", "closed", "closed too"])
    }

    // MARK: HH:mm

    @Test(arguments: [("00:00", 0), ("08:00", 480), ("14:20", 860), ("23:59", 1439), ("24:00", 1440)])
    func minutesOfAClockTime(text: String, minutes: Int) {
        #expect(HoursLogic.minutes(text) == minutes)
    }

    @Test(arguments: ["", "8:00", "08:0", "25:00", "24:01", "12:60", "ab:cd", "12-30", "12:30:00"])
    func whatIsNoClockTime(text: String) {
        #expect(HoursLogic.minutes(text) == nil)
    }

    @Test(arguments: [(0, "00:00"), (605, "10:05"), (1440, "24:00"), (1560, "02:00"), (1439, "23:59")])
    func andBackWrappingPastMidnight(minutes: Int, text: String) {
        #expect(HoursLogic.clockText(minutes) == text)
    }
}
