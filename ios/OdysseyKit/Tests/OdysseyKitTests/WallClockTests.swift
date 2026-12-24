import Foundation
import Testing
@testable import OdysseyKit

private func clock(_ text: String) -> WallClock { WallClock(string: text)! }

@Suite("Local time: the wall clock at the place")
struct WallClockTests {
    @Test func readsTheSameMomentOnTheClockOfAZone() throws {
        let moment = Fixtures.moment("2026-12-23T15:06:00Z")
        func read(_ zone: String, _ date: Date) throws -> String {
            WallClock(date: date, in: try #require(TimeZone(identifier: zone))).localTimeString
        }
        #expect(try read("Europe/Lisbon", moment) == "2026-12-23T15:06")
        #expect(try read("America/Los_Angeles", moment) == "2026-12-23T07:06")
        #expect(try read("Asia/Tokyo", moment) == "2026-12-24T00:06") // tomorrow, and midnight is 00
        #expect(try read("Europe/Lisbon", Fixtures.moment("2026-07-01T15:06:00Z")) == "2026-07-01T16:06") // summer time
        #expect(try read("Asia/Kathmandu", moment) == "2026-12-23T20:51")
    }

    @Test func zeroPadsEveryField() {
        #expect(WallClock(year: 2026, month: 1, day: 5, hour: 7, minute: 3).localTimeString == "2026-01-05T07:03")
    }

    @Test func parsesAndSplits() {
        let time = clock("2026-09-20T14:20")
        #expect(time.dateKey == "2026-09-20")
        #expect(time.clockText == "14:20")
        #expect(time.minutesOfDay == 860)
        #expect(time.clockText(.h12) == "2:20\(nb)PM")
        #expect(WallClock(string: time.localTimeString) == time)
        #expect(WallClock(string: "2028-02-29T00:00") != nil)
        #expect(WallClock(dateKey: "2026-09-21", minutes: 540).localTimeString == "2026-09-21T09:00")
    }

    @Test(arguments: [
        "", "2026-09-20", "2026-09-20 14:20", "2026-09-20T14:20:00", "2026-09-20T14:20:00Z", "2026-9-20T14:20", "2026-13-01T10:00",
        "2026-02-30T10:00", "2027-02-29T10:00", "2026-09-20T24:00", "2026-09-20T14:60", "abcd-ef-ghTij:kl",
    ])
    func rejectsWhatIsNoLocalTime(text: String) {
        #expect(WallClock(string: text) == nil)
    }

    @Test func isStoredTheWayTheApiWritesIt() throws {
        let data = try JSONEncoder().encode([clock("2026-09-20T14:20")])
        #expect(String(decoding: data, as: UTF8.self) == #"["2026-09-20T14:20"]"#)
        #expect(try JSONDecoder().decode([WallClock].self, from: data) == [clock("2026-09-20T14:20")])
        #expect(throws: DecodingError.self) { try JSONDecoder().decode([WallClock].self, from: Data(#"["soon"]"#.utf8)) }
    }

    @Test func turnsBackIntoTheMoment() {
        #expect(clock("2026-12-23T12:40").date(in: Fixtures.newYork) == Fixtures.now)
    }

    @Test func comesInOrder() {
        #expect(clock("2026-09-20T09:00") < clock("2026-09-20T14:20"))
        #expect(clock("2026-09-20T14:20") < clock("2026-09-21T00:00"))
    }

    @Test func countsMinutesOnTheWallClockAcrossMidnight() {
        #expect(clock("2026-12-23T23:30").minutes(to: clock("2026-12-24T00:15")) == 45)
        #expect(clock("2026-12-23T12:40").minutes(to: clock("2026-12-23T12:20")) == -20)
    }
}

@Suite("Counting days")
struct CalendarDayTests {
    @Test func goesOverTheEndOfAMonthAYearAndAFebruary() {
        #expect(CalendarDay.adding(1, to: "2026-12-31") == "2027-01-01")
        #expect(CalendarDay.adding(-1, to: "2027-03-01") == "2027-02-28")
        #expect(CalendarDay.adding(1, to: "2028-02-28") == "2028-02-29")
        // Two nights the clocks change in New York: still one day each.
        #expect(CalendarDay.adding(2, to: "2026-03-07") == "2026-03-09")
        #expect(CalendarDay.adding(2, to: "2026-10-31") == "2026-11-02")
    }

    @Test func namesThem() {
        #expect(["2026-12-21", "2026-12-23", "2026-12-27"].map(CalendarDay.weekday(of:)) == [1, 3, 7])
        #expect(CalendarDay.weekday(of: "1969-12-31") == 3)
        #expect(CalendarDay.weekdayName("2026-12-24") == "Thursday")
        #expect(CalendarDay.monthDay("2027-01-04") == "Jan 4")
        #expect(CalendarDay.text("2026-12-23") == "Wed, Dec 23")
    }

    // A day made on the web is read on the phone, so one that is no date is passed through rather
    // than guessed at.
    @Test(arguments: ["", "tomorrow", "2026-13-01"])
    func whatIsNoDateIsLeftAlone(text: String) {
        #expect(CalendarDay.text(text) == text)
        #expect(CalendarDay.monthDay(text) == text)
    }
}

@Suite("The choices behind \"When\"")
struct WhenChoicesTests {
    @Test func thisEveningIsSixThenHalfPastEightThenThereIsNone() {
        #expect(clock("2026-12-23T12:40").thisEvening == clock("2026-12-23T18:00"))
        #expect(clock("2026-12-23T16:59").thisEvening == clock("2026-12-23T18:00"))
        #expect(clock("2026-12-23T17:00").thisEvening == clock("2026-12-23T20:30"))
        #expect(clock("2026-12-23T20:00").thisEvening == nil)
    }

    @Test func tomorrowOverTheEndOfAYearToo() {
        #expect(clock("2026-12-31T23:59").tomorrowMorning == clock("2027-01-01T10:00"))
        #expect(clock("2026-12-23T12:40").anotherTime == clock("2026-12-24T11:00"))
    }

    @Test func thisVeryMinuteHasNotPassed() {
        let now = clock("2026-12-23T12:40")
        #expect(clock("2026-12-23T12:39").hasPassed(at: now))
        #expect(!now.hasPassed(at: now))
        #expect(clock("2026-12-22T23:00").hasPassed(at: clock("2026-12-23T00:10")))
    }
}
