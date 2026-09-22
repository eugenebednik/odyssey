import Foundation
import Testing
@testable import OdysseyKit

@Suite("Clock formatter: one place, both formats")
struct ClockFormatTests {
    @Test(arguments: [
        ("00:05", "00:05", "12:05 AM"), ("09:30", "09:30", "9:30 AM"), ("12:00", "12:00", "12:00 PM"),
        ("12:30", "12:30", "12:30 PM"), ("14:05", "14:05", "2:05 PM"), ("23:59", "23:59", "11:59 PM"),
        ("24:00", "24:00", "12:00 AM"), ("00:00", "00:00", "12:00 AM"),
    ])
    func table(input: String, h24: String, h12: String) {
        #expect(Format.clock(input, .h24) == h24)
        #expect(Format.clock(input, .h12) == h12)
    }

    @Test func minutesPastMidnightWrap() {
        #expect(Format.clock(minutes: 1560, .h12) == "2:00 AM") // an 02:00 close
        #expect(Format.clock(minutes: 1560, .h24) == "02:00")
        #expect(Format.clock(minutes: 1440, .h24) == "24:00")
        #expect(Format.clock(minutes: 1440, .h12) == "12:00 AM")
    }

    @Test func anythingElseComesBackUnchanged() {
        for junk in ["", "soon", "7:5", "25:00", "12:60"] {
            #expect(Format.clock(junk, .h12) == junk)
        }
    }

    @Test func wallClockText() {
        #expect(Fixtures.afternoon.clockText(.h24) == "14:20")
        #expect(Fixtures.afternoon.clockText(.h12) == "2:20 PM")
        #expect(Fixtures.afternoon.localTimeString == "2026-09-20T14:20") // the wire stays 24-hour
    }

    @Test func statusAndHoursTextIn12Hour() {
        let day = Fixtures.hours([("10:00", "18:00")])
        #expect(HoursLogic.derive(day, at: 14 * 60, timeFormat: .h12) == DerivedHours(status: .open, statusText: "Open until 6:00 PM", hoursText: "10:00 AM–6:00 PM"))
        #expect(HoursLogic.derive(day, at: 17 * 60, timeFormat: .h12).statusText == "Closing soon · 6:00 PM")
        #expect(HoursLogic.derive(Fixtures.hours([("17:00", "24:00")]), at: 14 * 60, timeFormat: .h12).statusText == "Opens 5:00 PM")
        #expect(HoursLogic.derive(Fixtures.hours([("17:00", "24:00")]), at: 20 * 60, timeFormat: .h12).statusText == "Open until 12:00 AM")
        #expect(HoursLogic.derive(Fixtures.hours([("18:00", "02:00")]), at: 23 * 60, timeFormat: .h12).statusText == "Open until 2:00 AM")
        #expect(HoursLogic.derive(Fixtures.hours([("12:00", "15:00"), ("19:00", "23:00")]), at: 13 * 60, timeFormat: .h12).hoursText == "12:00 PM–3:00 PM, 7:00 PM–11:00 PM")
        // Unchanged strings stay unchanged; 24-hour is still the default.
        #expect(HoursLogic.derive(Fixtures.hours([], alwaysOpen: true), at: 0, timeFormat: .h12).statusText == "Always open")
        #expect(HoursLogic.derive(day, at: 20 * 60, timeFormat: .h12).statusText == "Closed for today")
        #expect(HoursLogic.derive(day, at: 14 * 60).statusText == "Open until 18:00")
    }

    @Test(arguments: [("en_US", TimeFormat.h12), ("en_GB", .h24), ("pt_PT", .h24), ("de_DE", .h24), ("en_AU", .h12), ("ja_JP", .h24)])
    func deviceDefault(identifier: String, expected: TimeFormat) {
        #expect(TimeFormat.default(for: Locale(identifier: identifier)) == expected)
    }

    @Test func pickerLocaleForcesTheHourCycleWhateverTheDeviceUses() {
        for base in ["en_US", "de_DE", "ja_JP"] {
            let locale = Locale(identifier: base)
            #expect(TimeFormat.h24.locale(basedOn: locale).hourCycle == .zeroToTwentyThree)
            #expect(TimeFormat.h12.locale(basedOn: locale).hourCycle == .oneToTwelve)
            // Language and region are kept — only the clock changes.
            #expect(TimeFormat.h12.locale(basedOn: locale).language.languageCode == locale.language.languageCode)
            #expect(TimeFormat.h24.locale(basedOn: locale).region == locale.region)
            // …and a DatePicker-style formatter follows it.
            #expect(TimeFormat.default(for: TimeFormat.h24.locale(basedOn: locale)) == .h24)
            #expect(TimeFormat.default(for: TimeFormat.h12.locale(basedOn: locale)) == .h12)
        }
    }

    @Test func wireValues() {
        #expect(TimeFormat.allCases.map(\.rawValue) == ["24h", "12h"])
        #expect(TimeFormat.allCases.map(\.label) == ["24H", "12H"])
    }
}

@Suite("Temperature unit: its own preference")
struct TemperatureUnitTests {
    @Test(arguments: [
        ("en_US", TemperatureUnit.fahrenheit), ("en_BS", .fahrenheit), ("en_BZ", .fahrenheit), ("en_KY", .fahrenheit),
        ("en_PW", .fahrenheit), ("en_LR", .fahrenheit), ("en_FM", .fahrenheit), ("en_MH", .fahrenheit),
        // Miles, but Celsius:
        ("en_GB", .celsius), ("en_CA", .celsius), ("pt_PT", .celsius), ("ja_JP", .celsius),
    ])
    func localeDefault(identifier: String, expected: TemperatureUnit) {
        #expect(TemperatureUnit.default(for: Locale(identifier: identifier)) == expected)
    }

    @Test func noRegionMeansCelsius() {
        #expect(TemperatureUnit.default(for: Locale(identifier: "en")) == .celsius)
        #expect(TemperatureUnit.allCases.map(\.label) == ["°C", "°F"])
    }
}

@MainActor
@Suite("PlannerModel: time format and temperature preferences")
struct PlannerDisplayPreferenceTests {
    private func makeModel(
        api: FakeAPI = FakeAPI(), preferences: MemoryPreferences = MemoryPreferences(),
        units: UnitSystem = .metric, time: TimeFormat = .h24, temperature: TemperatureUnit = .celsius
    ) -> PlannerModel {
        PlannerModel(
            api: api, locator: FakeLocator(), preferences: preferences, now: Fixtures.afternoon,
            defaultUnits: units, defaultTimeFormat: time, defaultTemperature: temperature, radiusDebounce: .zero
        )
    }

    @Test func firstRunDefaultsAndSavedChoices() {
        let fresh = makeModel(time: .h12, temperature: .fahrenheit)
        #expect(fresh.timeFormat == .h12)
        #expect(fresh.temperatureUnit == .fahrenheit)

        let saved = makeModel(preferences: MemoryPreferences(timeFormat: .h24, temperature: .celsius), time: .h12, temperature: .fahrenheit)
        #expect(saved.timeFormat == .h24)
        #expect(saved.temperatureUnit == .celsius)
    }

    @Test func aStoreFromBeforeTheseKeysFallsBackToTheLocaleNeverToTheDistanceUnit() {
        // An existing user who chose miles, in a Celsius country with a 24-hour clock.
        let old = MemoryPreferences(Radius(value: 3, unit: .mi), mode: .drive)
        let model = makeModel(preferences: old, units: .metric, time: .h24, temperature: .celsius)

        #expect(model.unitSystem == .imperial)
        #expect(model.temperatureUnit == .celsius) // not °F just because of "mi"
        #expect(model.timeFormat == .h24)
        #expect(old.savedTemperature == nil)       // nothing is written until the user chooses
    }

    @Test func temperatureIsIndependentOfDistanceUnits() async {
        let preferences = MemoryPreferences()
        let model = makeModel(preferences: preferences)
        await model.useDeviceLocation()
        #expect(model.temperatureText == "22°")
        #expect(model.weatherChipText == "22° · Clear")

        model.setUnitSystem(.imperial)
        #expect(model.temperatureText == "22°")
        #expect(model.temperatureUnit == .celsius)

        model.setTemperatureUnit(.fahrenheit)
        #expect(model.temperatureText == "72°")
        #expect(model.weatherChipText == "72° · Clear")
        #expect(preferences.savedTemperature == .fahrenheit)
        #expect(model.unitSystem == .imperial)

        model.setUnitSystem(.metric)
        #expect(model.temperatureText == "72°")
    }

    @Test func noWeatherNoChip() {
        let model = makeModel()
        #expect(model.weatherChipText == nil)
        #expect(model.temperatureText == "—")
        #expect(model.sunsetText == nil)
    }

    @Test func timeFormatReformatsEverythingWithoutAnyRequest() async {
        let api = FakeAPI()
        let preferences = MemoryPreferences()
        let model = makeModel(api: api, preferences: preferences)
        await model.useDeviceLocation()
        await model.runQuick("museums")
        let requests = (api.searchRequests.count, api.travelRequests.count, api.contextCalls.count)

        #expect(model.planningClockText == "14:20")
        #expect(model.venues[0].hours.statusText == "Open until 18:00")
        #expect(model.sunsetText == "19:48")

        model.setTimeFormat(.h12)

        #expect(model.planningClockText == "2:20 PM")
        #expect(model.venues[0].hours.statusText == "Open until 6:00 PM")
        #expect(model.venues[0].hours.hoursText == "10:00 AM–6:00 PM")
        #expect(model.sunsetText == "7:48 PM")
        #expect(preferences.savedTimeFormat == .h12)
        #expect((api.searchRequests.count, api.travelRequests.count, api.contextCalls.count) == requests)
        // The wire never changes.
        await model.runQuick("museums")
        #expect(api.searchRequests.last?.localTime == "2026-09-20T14:20")
    }

    @Test func planAndPdfPayloadsCarryTheTimeFormat() async throws {
        let api = FakeAPI()
        api.searchResult = .success(Fixtures.response(Fixtures.manyVenues(3)))
        let model = makeModel(api: api, time: .h12)
        await model.useDeviceLocation()
        await model.runQuick("museums")
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")

        await model.planDay()
        #expect(api.planRequests.first?.timeFormat == .h12)
        let sent = try #require(api.planRequests.first)
        let wire = try #require(JSONSerialization.jsonObject(with: JSONEncoder().encode(sent)) as? [String: Any])
        #expect(wire["timeFormat"] as? String == "12h")
        #expect(wire["localTime"] as? String == "2026-09-20T14:20")

        // A display change does not make the plan stale.
        model.setTimeFormat(.h24)
        #expect(!model.isPlanStale)
        #expect(model.planPresentation?.stops[0].timesText == "10:12–11:42")
        model.setTimeFormat(.h12)
        #expect(model.planPresentation?.stops[0].timesText == "10:12 AM–11:42 AM")
        #expect(model.planPresentation?.returnText.hasSuffix("home by 7:55 PM") == true)
        #expect(model.planPresentation?.tiles[0].value == "2:20 PM → 7:55 PM")

        let directory = FileManager.default.temporaryDirectory.appendingPathComponent("odyssey-tests-\(UUID().uuidString)")
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: directory) }
        _ = await model.exportPlanPDF(to: directory)
        #expect(api.pdfRequests.first?.timeFormat == .h12)
    }

    @Test func longWaitsGetAClientBuiltWarningInTheUsersFormat() {
        let stops = [
            PlanStop(id: "a", order: 1, name: "A", kind: "K", location: Coordinate(lat: 1, lng: 2), travelMinutes: 5, distanceMeters: 300,
                     arrive: "09:20", depart: "11:00", waitMinutes: 40, dwellMinutes: 60, warning: "Opens at 10:00 — 40 min wait."),
            PlanStop(id: "b", order: 2, name: "B", kind: "K", location: Coordinate(lat: 1, lng: 2), travelMinutes: 5, distanceMeters: 300,
                     arrive: "11:10", depart: "12:00", waitMinutes: 19, dwellMinutes: 31, warning: "Likely closed when you get there."),
        ]
        let plan = DayPlan(headline: "h", mode: .walk, date: "2026-09-20", startTime: "09:15", endTime: "12:10", totalMinutes: 175,
                           travelMinutes: 15, visitMinutes: 91, waitMinutes: 59, distanceMeters: 900, stops: stops,
                           returnLeg: PlanReturnLeg(travelMinutes: 5, distanceMeters: 300, arrive: "12:10"))

        #expect(PlanPresentation(plan: plan, unit: .km, timeFormat: .h12).stops[0].warning == "Opens at 10:00 AM — about 40 min to wait.")
        #expect(PlanPresentation(plan: plan, unit: .km, timeFormat: .h24).stops[0].warning == "Opens at 10:00 — about 40 min to wait.")
        // Under 20 minutes the API's own warning is shown as is.
        #expect(PlanPresentation(plan: plan, unit: .km, timeFormat: .h12).stops[1].warning == "Likely closed when you get there.")
        #expect(PlanPresentation.longWaitMinutes == 20)
    }

    @Test func userDefaultsRoundTripAndMigration() throws {
        let suite = "odyssey.tests.\(UUID().uuidString)"
        let defaults = try #require(UserDefaults(suiteName: suite))
        defer { defaults.removePersistentDomain(forName: suite) }
        let preferences = UserDefaultsPreferences(defaults: defaults)

        // A store written by an older build: radius + mode only.
        preferences.saveRadius(Radius(value: 3, unit: .mi))
        preferences.saveTravelMode(.drive)
        #expect(preferences.loadTimeFormat() == nil)
        #expect(preferences.loadTemperatureUnit() == nil)

        preferences.saveTimeFormat(.h12)
        preferences.saveTemperatureUnit(.fahrenheit)
        #expect(preferences.loadTimeFormat() == .h12)
        #expect(preferences.loadTemperatureUnit() == .fahrenheit)
        #expect(preferences.loadRadius() == Radius(value: 3, unit: .mi)) // untouched

        defaults.set("13h", forKey: "odyssey.time.format")
        defaults.set("kelvin", forKey: "odyssey.temperature.unit")
        #expect(preferences.loadTimeFormat() == nil)
        #expect(preferences.loadTemperatureUnit() == nil)
    }
}
