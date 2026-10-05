import Foundation
import Testing
@testable import OdysseyKit

@Suite("Distance, walk, radius and wall-clock formatting")
struct FormattingTests {
    // MARK: Distance

    @Test(arguments: [
        (0.0, "0 m"), (42.4, "42 m"), (350.0, "350 m"), (454.0, "450 m"), (996.0, "1 km"),
        (1000.0, "1 km"), (1200.0, "1.2 km"), (1549.0, "1.5 km"), (12_340.0, "12.3 km"), (-5.0, "0 m"),
    ])
    func distanceInKilometres(meters: Double, expected: String) {
        #expect(Format.distance(meters: meters, unit: .km) == expected)
    }

    @Test(arguments: [
        (100.0, "330 ft"), (150.0, "490 ft"), (161.0, "0.1 mi"), (804.672, "0.5 mi"),
        (1609.344, "1 mi"), (2000.0, "1.2 mi"), (16_093.44, "10 mi"),
    ])
    func distanceInMiles(meters: Double, expected: String) {
        #expect(Format.distance(meters: meters, unit: .mi) == expected)
    }

    // MARK: Walk

    @Test(arguments: [(0, "1 min"), (6, "6 min"), (59, "59 min"), (60, "1 h"), (65, "1 h 5 min"), (135, "2 h 15 min")])
    func walkText(minutes: Int, expected: String) {
        #expect(Format.walk(minutes: minutes) == expected)
    }

    @Test func walkMinutesFallbackIsEightyMetresAMinute() {
        #expect(Format.walkMinutes(forMeters: 450) == 6)
        #expect(Format.walkMinutes(forMeters: 80) == 1)
        #expect(Format.walkMinutes(forMeters: 81) == 2)
        #expect(Format.walkMinutes(forMeters: 0) == 1)
    }

    @Test func smallFormatters() {
        #expect(Format.index(1) == "01")
        #expect(Format.index(12) == "12")
        #expect(Format.daylight(remainingMinutes: 328) == "5h 28m")
        #expect(Format.daylight(remainingMinutes: 65) == "1h 05m")
        #expect(Format.daylight(remainingMinutes: 0) == "—")
        #expect(Format.coordinateLabel(Coordinate(lat: 38.7118, lng: -9.13)) == "38.7118, -9.1300")
    }

    // MARK: Radius

    @Test func radiusToMetres() {
        #expect(Radius(value: 2, unit: .km).meters == 2000)
        #expect(abs(Radius(value: 1, unit: .mi).meters - 1609.344) < 0.0001)
        #expect(Radius(meters: 5000, unit: .km).value == 5)
        #expect(Radius.default == Radius(value: 2, unit: .km))
    }

    @Test func radiusValidityFollowsTheApiLimits() {
        #expect(Radius(value: 0.1, unit: .km).isValid)
        #expect(Radius(value: 50, unit: .km).isValid)
        #expect(!Radius(value: 0.09, unit: .km).isValid)
        #expect(Radius(value: 160, unit: .km).isValid)
        #expect(!Radius(value: 161, unit: .km).isValid)
        #expect(Radius(value: 100, unit: .mi).isValid)
        #expect(!Radius(value: 100.1, unit: .mi).isValid)
        #expect(!Radius(value: .nan, unit: .km).isValid)
        #expect(!Radius(value: -1, unit: .km).isValid)
    }

    @Test func clampingAlwaysLandsInsideTheLimits() {
        #expect(Radius(value: 0, unit: .km).clamped() == Radius(value: 0.5, unit: .km))
        #expect(Radius(value: 0, unit: .mi).clamped() == Radius(value: 0.3, unit: .mi))
        #expect(Radius(value: 900, unit: .mi).clamped() == Radius(value: 100, unit: .mi))
        #expect(Radius(value: 900, unit: .km).clamped() == Radius(value: 160, unit: .km))
        #expect(Radius(value: 2.26, unit: .km).clamped() == Radius(value: 2.3, unit: .km))
        #expect(Radius(value: .infinity, unit: .km).clamped().isValid)

        for unit in DistanceUnit.allCases {
            for value in [-3.0, 0, 0.01, 0.05, 0.1, 1, 31.06, 31.1, 49.99, 50, 1e9] {
                #expect(Radius(value: value, unit: unit).clamped().isValid, "value \(value) \(unit)")
            }
        }
    }

    @Test func unitConversionKeepsTheDistance() {
        let miles = Radius(value: 2, unit: .km).converted(to: .mi)
        #expect(miles == Radius(value: 1.2, unit: .mi))
        #expect(Radius(value: 5, unit: .mi).converted(to: .km) == Radius(value: 8, unit: .km))
        #expect(Radius(value: 50, unit: .km).converted(to: .mi).isValid)
        #expect(Radius(value: 3, unit: .km).converted(to: .km) == Radius(value: 3, unit: .km))
    }

    @Test func sliderRangeAndDisplay() {
        #expect(Radius(value: 2, unit: .km).sliderRange == 0.5...160)
        #expect(Radius(value: 1, unit: .mi).sliderRange == 0.3...100)
        #expect(Radius(value: 2, unit: .km).displayText == "2 km")
        #expect(Radius(value: 0.5, unit: .mi).displayText == "0.5 mi")
    }

    @Test func snapsToTenthsBelowFiveAndHalvesAbove() {
        #expect(Radius(value: 2.26, unit: .km).snapped().value == 2.3)
        #expect(Radius(value: 0.34, unit: .mi).snapped().value == 0.3)
        #expect(Radius(value: 4.96, unit: .km).snapped().value == 5)
        #expect(Radius(value: 5.2, unit: .km).snapped().value == 5)
        #expect(Radius(value: 5.3, unit: .km).snapped().value == 5.5)
        #expect(Radius(value: 12.74, unit: .mi).snapped().value == 12.5)
        #expect(Radius(value: 49.9, unit: .km).snapped().value == 50)
        // 1 between 20 and 50, 5 above.
        #expect(Radius(value: 20.4, unit: .km).snapped().value == 20)
        #expect(Radius(value: 33.6, unit: .km).snapped().value == 34)
        #expect(Radius(value: 52, unit: .km).snapped().value == 50)
        #expect(Radius(value: 53, unit: .km).snapped().value == 55)
        #expect(Radius(value: 158, unit: .km).snapped().value == 160)
        #expect(Radius(value: 97.4, unit: .mi).snapped().value == 95)
        // No binary noise leaks into the value that is sent to the API.
        #expect(Radius(value: 0.1 + 0.2, unit: .km).snapped().value == 0.5)
        #expect(Radius(value: 1.1 * 3, unit: .km).snapped().value == 3.3)
        #expect(Radius.step(at: 4.9) == 0.1)
        #expect(Radius.step(at: 5) == 0.5)
        #expect(Radius.step(at: 20) == 1)
        #expect(Radius.step(at: 50) == 5)
    }

    @Test func accessibilityStepsFollowTheSameGrid() {
        #expect(Radius(value: 2, unit: .km).stepped(by: 1).value == 2.1)
        #expect(Radius(value: 2, unit: .km).stepped(by: -1).value == 1.9)
        #expect(Radius(value: 5, unit: .km).stepped(by: 1).value == 5.5)
        #expect(Radius(value: 5, unit: .km).stepped(by: -1).value == 4.9)
        #expect(Radius(value: 5.5, unit: .km).stepped(by: -1).value == 5)
        #expect(Radius(value: 50, unit: .km).stepped(by: 1).value == 55)
        #expect(Radius(value: 50, unit: .km).stepped(by: -1).value == 49)
        #expect(Radius(value: 20, unit: .km).stepped(by: -1).value == 19.5)
        #expect(Radius(value: 160, unit: .km).stepped(by: 1).value == 160)
        #expect(Radius(value: 0.3, unit: .mi).stepped(by: -1).value == 0.3)
    }

    @Test func radiusScaleIsNonLinearAndRoundTrips() {
        for unit in DistanceUnit.allCases {
            let stops = RadiusScale.stops(for: unit)
            #expect(stops.first == unit.radiusRange.lowerBound)
            #expect(stops.last == unit.radiusRange.upperBound)
            #expect(stops == stops.sorted())
            #expect(Set(stops).count == stops.count)
            // Steps: 0.1 below 5, 0.5 to 20, 1 to 50, 5 above.
            for (a, b) in zip(stops, stops.dropFirst()) {
                #expect(abs((b - a) - RadiusScale.step(at: a)) < 1e-9, "\(a) → \(b)")
            }
            // Every stop survives position → value → position.
            for stop in stops {
                let position = RadiusScale.position(for: stop, unit: unit)
                #expect((0...1).contains(position))
                #expect(RadiusScale.value(at: position, unit: unit) == stop)
            }
        }
        #expect(RadiusScale.value(at: 0, unit: .km) == 0.5)
        #expect(RadiusScale.value(at: 1, unit: .km) == 160)
        #expect(RadiusScale.value(at: 1, unit: .mi) == 100)
        #expect(RadiusScale.value(at: -3, unit: .km) == 0.5)
        #expect(RadiusScale.value(at: .nan, unit: .km) == 0.5)
        // Walkable distances get more than a third of the slider's travel.
        #expect(RadiusScale.position(for: 5, unit: .km) > 0.35)
        #expect(RadiusScale.position(for: 50, unit: .km) < 0.85)
        #expect(RadiusScale.stops(for: .km).contains(4.9))
        #expect(!RadiusScale.stops(for: .km).contains(5.1))
    }

    @Test func radiusHintDependsOnTheTravelMode() {
        #expect(Radius(value: 2, unit: .km).travelHint(mode: .walk) == "≈ 25 min on foot")
        #expect(Radius(value: 5, unit: .km).travelHint(mode: .walk) == "≈ 1 h 3 min on foot")
        #expect(Radius(value: 5.5, unit: .km).travelHint(mode: .walk) == nil)
        #expect(Radius(value: 3, unit: .mi).travelHint(mode: .walk) != nil)
        #expect(Radius(value: 3.1, unit: .mi).travelHint(mode: .walk) == nil)
        // Driving at 50 km/h.
        #expect(Radius(value: 50, unit: .km).travelHint(mode: .drive) == "≈ 1 h by car")
        #expect(Radius(value: 2, unit: .km).travelHint(mode: .drive) == "≈ 3 min by car")
        #expect(Radius(value: 100, unit: .mi).travelHint(mode: .drive) == "≈ 3 h 14 min by car")
    }

    @Test func unitSystemBasics() {
        #expect(UnitSystem.metric.distanceUnit == .km)
        #expect(UnitSystem.imperial.distanceUnit == .mi)
        #expect(UnitSystem(.mi) == .imperial)
        #expect(UnitSystem(.km) == .metric)
        #expect(UnitSystem.allCases.map(\.label) == ["KM", "MI"])
        #expect(UnitSystem.metric.defaultRadius == Radius(value: 2, unit: .km))
        #expect(UnitSystem.imperial.defaultRadius == Radius(value: 1.2, unit: .mi))
        #expect(DistanceUnit.km.radiusRange == 0.5...160)
        #expect(DistanceUnit.mi.radiusRange == 0.3...100)
        // Both ranges sit inside what the API accepts (100 m – 50 km).
        for unit in DistanceUnit.allCases {
            #expect(Radius(value: unit.radiusRange.lowerBound, unit: unit).isValid)
            #expect(Radius(value: unit.radiusRange.upperBound, unit: unit).isValid)
        }
    }

    @Test(arguments: [
        ("en_US", UnitSystem.imperial), ("en_GB", .imperial), ("pt_PT", .metric),
        ("de_DE", .metric), ("en_CA", .metric), ("ja_JP", .metric),
    ])
    func firstRunUnitsFollowTheLocale(identifier: String, expected: UnitSystem) {
        #expect(UnitSystem.default(for: Locale(identifier: identifier)) == expected)
    }

    @Test func temperatureFollowsTheUnits() {
        let weather = Weather(temperatureC: 21.6, temperatureF: 70.9, condition: "Clear")
        #expect(Format.temperature(weather, unit: .celsius) == "22°")
        #expect(Format.temperature(weather, unit: .fahrenheit) == "71°")
        #expect(Format.temperature(nil, unit: .celsius) == "—")
    }

    @Test func radiusCodableMatchesTheContract() throws {
        let data = try JSONEncoder().encode(Radius(value: 2.5, unit: .mi))
        let object = try #require(JSONSerialization.jsonObject(with: data) as? [String: Any])
        #expect(object["value"] as? Double == 2.5)
        #expect(object["unit"] as? String == "mi")
        #expect(try JSONDecoder().decode(Radius.self, from: data) == Radius(value: 2.5, unit: .mi))
    }

    // MARK: WallClock

    private var lisbon: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Europe/Lisbon")!
        return calendar
    }

    @Test func localTimeStringFromDateUsesTheCalendarsZone() {
        // 2026-09-20T13:20:00Z is 14:20 in Lisbon (WEST, UTC+1).
        let date = Date(timeIntervalSince1970: 1_789_910_400)
        let clock = WallClock(date: date, calendar: lisbon)
        #expect(clock.localTimeString == "2026-09-20T14:20")
        #expect(clock.dateKey == "2026-09-20")
        #expect(clock.clockText == "14:20")
        #expect(clock.minutesOfDay == 860)

        var tokyo = Calendar(identifier: .gregorian)
        tokyo.timeZone = TimeZone(identifier: "Asia/Tokyo")!
        #expect(WallClock(date: date, calendar: tokyo).localTimeString == "2026-09-20T22:20")
    }

    @Test func zeroPadsEveryField() {
        #expect(WallClock(year: 2026, month: 1, day: 5, hour: 7, minute: 3).localTimeString == "2026-01-05T07:03")
    }

    @Test func parsesAndRoundTrips() throws {
        let clock = try #require(WallClock(string: "2026-09-20T14:20"))
        #expect(clock == Fixtures.afternoon)
        #expect(WallClock(string: clock.localTimeString) == clock)
        #expect(WallClock(string: "2028-02-29T00:00") != nil)
    }

    @Test(arguments: [
        "", "2026-09-20", "2026-09-20 14:20", "2026-09-20T14:20:00", "2026-9-20T14:20", "2026-13-01T10:00",
        "2026-02-30T10:00", "2027-02-29T10:00", "2026-09-20T24:00", "2026-09-20T14:60", "abcd-ef-ghTij:kl",
    ])
    func rejectsInvalidLocalTime(text: String) {
        #expect(WallClock(string: text) == nil)
    }

    @Test func convertsBackToADate() throws {
        let date = try #require(Fixtures.afternoon.date(in: lisbon))
        #expect(date == Date(timeIntervalSince1970: 1_789_910_400))
    }

    @Test func ordering() {
        let earlier = WallClock(year: 2026, month: 9, day: 20, hour: 9, minute: 0)
        #expect(earlier < Fixtures.afternoon)
        #expect(Fixtures.afternoon < WallClock(year: 2026, month: 9, day: 21, hour: 0, minute: 0))
    }
}

@Suite("A plan's date, worded the same as the web")
struct PlanDateTests {
    @Test func readsAsADayAndAMonth() {
        #expect(Format.planDate("2026-10-05") == "Mon 5 Oct")
        #expect(Format.planDate("2026-01-01") == "Thu 1 Jan")
    }

    // A plan shared from the phone is read on the web and the other way round, so a date that
    // cannot be parsed is passed through rather than guessed at.
    @Test func anythingUnparseableIsLeftAlone() {
        #expect(Format.planDate("") == "")
        #expect(Format.planDate("tomorrow") == "tomorrow")
        #expect(Format.planDate("2026-13-01") == "2026-13-01")
    }
}
