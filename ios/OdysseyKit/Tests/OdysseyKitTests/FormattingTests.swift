import Foundation
import Testing
@testable import OdysseyKit

private func plain(_ text: String?) -> String? { text?.replacingOccurrences(of: nb, with: " ") }

@Suite("How things are written")
struct FormattingTests {
    // MARK: Distance

    @Test(arguments: [(450.0, "450 m"), (454, "450 m"), (3, "10 m"), (994, "990 m"), (996, "1 km"), (1000, "1 km"), (1240, "1.2 km")])
    func metric(meters: Double, text: String) {
        #expect(Format.distance(meters: meters, unit: .km) == text)
    }

    @Test(arguments: [(3_240.0, "3.2 km"), (9_990, "10 km"), (17_400, "17 km"), (99_600, "100 km"), (123_000, "120 km"), (5_567_400, "5,570 km")])
    func roughlyWhenItIsFar(meters: Double, text: String) {
        #expect(Format.roughDistance(meters: meters, unit: .km) == text)
    }

    // Under 0.1 mi it is feet, to the nearest 10.
    @Test(arguments: [(1609.344, "1 mi"), (800, "0.5 mi"), (161, "0.1 mi"), (160.5, "0.1 mi"), (158, "520 ft"), (100, "330 ft"), (1, "10 ft")])
    func imperial(meters: Double, text: String) {
        #expect(Format.distance(meters: meters, unit: .mi) == text)
    }

    @Test func milesWherePeopleThinkInMiles() {
        #expect([UnitSystem.metric, .imperial].map(\.distanceUnit) == [.km, .mi])
        for locale in ["en_US", "en_GB", "es_US"] { #expect(UnitSystem.default(for: Locale(identifier: locale)) == .imperial, "\(locale)") }
        for locale in ["pt_PT", "en_CA", "fr", "en_AU"] { #expect(UnitSystem.default(for: Locale(identifier: locale)) == .metric, "\(locale)") }
    }

    // MARK: Minutes

    @Test func minutesAndHours() {
        #expect([0, 45, 60, 75, 335].map(Format.minutes(_:)) == ["0 min", "45 min", "1 h", "1 h 15 min", "5 h 35 min"])
        #expect(Format.travel(minutes: 30, mode: .walk) == "30 min walk")
        #expect(Format.travel(minutes: 75, mode: .drive) == "1 h 15 min drive")
    }

    @Test func onePlaceTwoPlaces() {
        #expect([Format.plural(1, "place"), Format.plural(2, "place"), Format.plural(0, "stop")] == ["1 place", "2 places", "0 stops"])
    }

    // MARK: Clock times

    @Test(arguments: [
        ("00:05", "12:05 AM"), ("09:30", "9:30 AM"), ("12:00", "12 PM"), ("12:30", "12:30 PM"), ("18:00", "6 PM"), ("23:59", "11:59 PM"), ("24:00", "12 AM"),
    ])
    func clockTimes(hhmm: String, h12: String) {
        #expect(Format.clock(hhmm, .h24) == hhmm)
        // The number and AM / PM never end up on different lines.
        #expect(Format.clock(hhmm, .h12) == h12.replacingOccurrences(of: " ", with: nb))
    }

    @Test func rangesSayAmOrPmOnceWhenItIsTheSame() {
        #expect(Format.clockRange("12:51", "13:36", .h12) == "12:51 – 1:36\(nb)PM")
        #expect(Format.clockRange("11:00", "13:00", .h12) == "11\(nb)AM – 1\(nb)PM")
        #expect(Format.clockRange("12:51", "13:36", .h24) == "12:51 – 13:36")
    }

    @Test func leavesAloneWhatIsNoTime() {
        #expect(Format.clock("", .h12) == "")
        #expect(Format.clock("soon", .h12) == "soon")
    }

    @Test(arguments: [("en_US", TimeFormat.h12), ("en_GB", .h24), ("pt_PT", .h24), ("de_DE", .h24), ("en_AU", .h12), ("ja_JP", .h24)])
    func theClockAPhoneIsSetTo(locale: String, expected: TimeFormat) {
        #expect(TimeFormat.default(for: Locale(identifier: locale)) == expected)
    }

    // MARK: When

    @Test(arguments: [
        (nil, "Now, 12:40 PM"), ("2026-12-23T18:00", "Today, 6 PM"), ("2026-12-24T10:00", "Tomorrow, 10 AM"),
        ("2026-12-25T11:00", "Fri, 11 AM"), ("2026-12-29T11:00", "Tue, 11 AM"),
        // The next Wednesday is not "Wed", which could be today.
        ("2026-12-30T11:00", "Dec 30, 11 AM"), ("2027-01-04T11:00", "Jan 4, 11 AM"),
    ] as [(String?, String)])
    func whenText(chosen: String?, text: String) throws {
        let now = try #require(WallClock(string: "2026-12-23T12:40"))
        #expect(plain(Format.when(chosen.flatMap(WallClock.init(string:)), now: now, .h12)) == text)
    }

    @Test(arguments: [
        ("2026-12-22T12:10", "Yesterday, 12:10 PM"), ("2026-12-23T15:25", "Today, 3:25 PM"), ("2026-12-24T09:00", "Tomorrow, 9 AM"),
        ("2026-12-26T09:00", "Sat, Dec 26, 9 AM"), ("2026-12-21T09:00", "Mon, Dec 21, 9 AM"),
    ])
    func whenADayStarts(start: String, text: String) throws {
        let now = try #require(WallClock(string: "2026-12-23T12:40"))
        #expect(plain(Format.dayStart(try #require(WallClock(string: start)), now: now, .h12)) == text)
    }

    @Test func whenInsideASentence() throws {
        let now = try #require(WallClock(string: "2026-12-23T12:40"))
        func text(_ chosen: String, _ format: TimeFormat) throws -> String? {
            plain(Format.whenInSentence(try #require(WallClock(string: chosen)), now: now, format))
        }
        #expect(try text("2026-12-23T18:00", .h12) == "today, 6 PM")
        #expect(try text("2026-12-24T10:00", .h12) == "tomorrow, 10 AM")
        #expect(try text("2026-12-25T11:00", .h24) == "Fri, Dec 25, 11:00")
    }

    @Test func theLastDayOfALinkIsByThisPhonesCalendar() {
        #expect(Format.lastDay("2027-01-22T17:40:00Z", in: Fixtures.newYork) == "Jan 22")
        #expect(Format.lastDay("2027-01-22T03:00:00Z", in: Fixtures.newYork) == "Jan 21")
        #expect(Format.lastDay("2027-01-22", in: Fixtures.newYork) == "Jan 22")
    }

    // MARK: What is known about a place

    @Test func ratingAndPriceInOneLineAsMuchOfItAsThereIs() {
        #expect(Format.rating(Fixtures.art) == "★ 4.8 from 5,210 reviews · medium prices")
        func rating(_ stars: Double?, _ count: Int?, _ price: Int?) -> String? {
            var venue = Fixtures.art
            venue.rating = stars
            venue.ratingCount = count
            venue.priceLevel = price
            return Format.rating(venue)
        }
        #expect(rating(5, 1, nil) == "★ 5.0 from 1 review")
        #expect(rating(4.6, nil, 1) == "★ 4.6 · low prices")
        #expect(rating(nil, nil, 4) == "very high prices")
        #expect(Format.rating(Fixtures.park) == nil)
    }

    // The API gives a level and no currency, so no currency sign can be right everywhere.
    @Test func aPriceLevelIsWords() {
        #expect([nil, 0, 1, 2, 3, 4, 9].map(Format.price) == [nil, nil, "low prices", "medium prices", "high prices", "very high prices", nil])
    }

    @Test func saysWhereATipComesFrom() {
        #expect(Format.tryText(TryThis(name: "Water Lilies room", source: .reviews)) == "Try: Water Lilies room (praised in reviews)")
        #expect(Format.tryText(TryThis(name: "Pastel de nata", source: .wellKnown)) == "Try: Pastel de nata (widely known)")
    }

    // MARK: Weather

    @Test func weatherInASentenceAndShort() {
        #expect(plain(Format.weather(Fixtures.context(), unit: .fahrenheit, .h12)) == "46°F and clear. Dark from 4:32 PM.")
        #expect(Format.weather(Fixtures.context(), unit: .celsius, .h24, short: true) == "8°C, dark from 16:32.")
    }

    @Test func weatherWithoutThePartsNobodyKnows() {
        var dark = Fixtures.context(), sky = dark
        dark.weather = nil
        sky.daylight = nil
        #expect(Format.weather(dark, unit: .celsius, .h24) == "Dark from 16:32.")
        #expect(Format.weather(dark, unit: .celsius, .h24, short: true) == "Dark from 16:32.")
        #expect(Format.weather(sky, unit: .celsius, .h24) == "8°C and clear.")
        #expect(Format.weather(sky, unit: .celsius, .h24, short: true) == "8°C.")
        for short in [true, false] {
            #expect(Format.weather(ContextResponse(), unit: .celsius, .h24, short: short) == nil)
            #expect(Format.weather(nil, unit: .celsius, .h24, short: short) == nil)
        }
    }

    @Test func fahrenheitOnlyWherePeopleUseIt() {
        for locale in ["en_US", "en_BS", "es_BZ", "en_KY", "en_PW", "en_LR", "en_FM", "en_MH"] {
            #expect(TemperatureUnit.default(for: Locale(identifier: locale)) == .fahrenheit, "\(locale)")
        }
        for locale in ["en_GB", "de_DE", "ja_JP", "my_MM", "en", ""] {
            #expect(TemperatureUnit.default(for: Locale(identifier: locale)) == .celsius, "\(locale)")
        }
    }

    // MARK: Directions

    private func items(_ url: URL?) throws -> [String: String] {
        let url = try #require(url)
        #expect(url.absoluteString.hasPrefix("https://www.google.com/maps/dir/?api=1&"))
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems ?? []
        return Dictionary(uniqueKeysWithValues: items.map { ($0.name, $0.value ?? "") })
    }

    private let to = Coordinate(lat: 38.7139, lng: -9.1334)

    @Test func startWhereThePhoneIsSoThatNoPositionIsInTheLink() throws {
        // Google Maps offers every way, a flight included.
        #expect(try items(Format.directionsURL(to: MapPlace(to), mode: nil))["travelmode"] == nil)
        let sent = try items(Format.directionsURL(to: MapPlace(to, id: "ChIJabc"), mode: .walk))
        #expect(sent == ["api": "1", "destination": "38.7139,-9.1334", "destination_place_id": "ChIJabc", "travelmode": "walking"])
    }

    @Test func fromOneStopToTheNextByCar() throws {
        let from = MapPlace(Coordinate(lat: 38.7118, lng: -9.13), id: "ChIJdef")
        let sent = try items(Format.directionsURL(to: MapPlace(to, id: "ChIJabc"), mode: .drive, from: from))
        #expect(sent["origin"] == "38.7118,-9.13")
        #expect(sent["origin_place_id"] == "ChIJdef")
        #expect(sent["travelmode"] == "driving")
    }

    @Test func leavesOutMadeUpPlaceIds() throws {
        let from = MapPlace(Coordinate(lat: 1, lng: 2), id: "mock-2")
        let sent = try items(Format.directionsURL(to: MapPlace(to, id: "mock-museum-1"), mode: .walk, from: from))
        #expect(!sent.keys.contains { $0.contains("place_id") })
    }

    @Test func aPairOfNumbersIsNoName() {
        for label in ["38.7118, -9.1300", "1,2", ""] { #expect(Format.isCoordinateLabel(label), "\(label)") }
        for label in ["Alfama · Lisbon", "Springfield, Illinois", "1, 2, 3"] { #expect(!Format.isCoordinateLabel(label), "\(label)") }
    }
}
