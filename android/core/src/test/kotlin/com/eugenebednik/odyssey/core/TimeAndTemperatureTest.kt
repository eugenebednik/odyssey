package com.eugenebednik.odyssey.core

import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// The Kotlin twin of TimeAndTemperatureTests.swift. Skipped, iOS-only:
// - pickerLocaleForcesTheHourCycleWhateverTheDeviceUses: TimeFormat.locale(basedOn:) exists to
//   force a SwiftUI DatePicker's hour cycle; Android's time picker takes is24Hour directly.
// - userDefaultsRoundTripAndMigration: UserDefaultsPreferences; the SharedPreferences store
//   lives in :app.

/** Clock formatter: one place, both formats. */
class ClockFormatTest {
    @Test
    fun table() {
        val cases = listOf(
            Triple("00:05", "00:05", "12:05 AM"), Triple("09:30", "09:30", "9:30 AM"), Triple("12:00", "12:00", "12:00 PM"),
            Triple("12:30", "12:30", "12:30 PM"), Triple("14:05", "14:05", "2:05 PM"), Triple("23:59", "23:59", "11:59 PM"),
            Triple("24:00", "24:00", "12:00 AM"), Triple("00:00", "00:00", "12:00 AM"),
        )
        for ((input, h24, h12) in cases) {
            assertEquals(h24, Format.clock(input, TimeFormat.H24), "$input in 24h")
            assertEquals(h12, Format.clock(input, TimeFormat.H12), "$input in 12h")
        }
    }

    @Test
    fun `minutes past midnight wrap`() {
        assertEquals("2:00 AM", Format.clock(1560, TimeFormat.H12)) // an 02:00 close
        assertEquals("02:00", Format.clock(1560, TimeFormat.H24))
        assertEquals("24:00", Format.clock(1440, TimeFormat.H24))
        assertEquals("12:00 AM", Format.clock(1440, TimeFormat.H12))
    }

    @Test
    fun `anything else comes back unchanged`() {
        for (junk in listOf("", "soon", "7:5", "25:00", "12:60")) {
            assertEquals(junk, Format.clock(junk, TimeFormat.H12), "\"$junk\"")
        }
    }

    @Test
    fun `wall clock text`() {
        assertEquals("14:20", Fixtures.afternoon.clockText(TimeFormat.H24))
        assertEquals("2:20 PM", Fixtures.afternoon.clockText(TimeFormat.H12))
        assertEquals("2026-09-20T14:20", Fixtures.afternoon.localTimeString) // the wire stays 24-hour
    }

    @Test
    fun `status and hours text in 12 hour`() {
        val day = Fixtures.hours(listOf("10:00" to "18:00"))
        val h12 = TimeFormat.H12
        assertEquals(
            DerivedHours(HoursStatus.Open, "Open until 6:00 PM", "10:00 AM–6:00 PM"),
            HoursLogic.derive(day, 14 * 60, h12),
        )
        assertEquals("Closing soon · 6:00 PM", HoursLogic.derive(day, 17 * 60, h12).statusText)
        assertEquals("Opens 5:00 PM", HoursLogic.derive(Fixtures.hours(listOf("17:00" to "24:00")), 14 * 60, h12).statusText)
        assertEquals("Open until 12:00 AM", HoursLogic.derive(Fixtures.hours(listOf("17:00" to "24:00")), 20 * 60, h12).statusText)
        assertEquals("Open until 2:00 AM", HoursLogic.derive(Fixtures.hours(listOf("18:00" to "02:00")), 23 * 60, h12).statusText)
        assertEquals(
            "12:00 PM–3:00 PM, 7:00 PM–11:00 PM",
            HoursLogic.derive(Fixtures.hours(listOf("12:00" to "15:00", "19:00" to "23:00")), 13 * 60, h12).hoursText,
        )
        // Unchanged strings stay unchanged; 24-hour is still the default.
        assertEquals("Always open", HoursLogic.derive(Fixtures.hours(emptyList(), alwaysOpen = true), 0, h12).statusText)
        assertEquals("Closed for today", HoursLogic.derive(day, 20 * 60, h12).statusText)
        assertEquals("Open until 18:00", HoursLogic.derive(day, 14 * 60).statusText)
    }

    @Test
    fun `device default`() {
        val cases = listOf(
            "en-US" to TimeFormat.H12, "en-GB" to TimeFormat.H24, "pt-PT" to TimeFormat.H24,
            "de-DE" to TimeFormat.H24, "en-AU" to TimeFormat.H12, "ja-JP" to TimeFormat.H24,
        )
        for ((tag, expected) in cases) {
            assertEquals(expected, TimeFormat.default(Locale.forLanguageTag(tag)), tag)
        }
    }

    @Test
    fun `wire values`() {
        assertEquals(listOf("24h", "12h"), TimeFormat.entries.map { it.wire })
        assertEquals(listOf("24H", "12H"), TimeFormat.entries.map { it.label })
    }
}

/** Temperature unit: its own preference. */
class TemperatureUnitTest {
    @Test
    fun `locale default`() {
        val cases = listOf(
            "en-US" to TemperatureUnit.Fahrenheit, "en-BS" to TemperatureUnit.Fahrenheit,
            "en-BZ" to TemperatureUnit.Fahrenheit, "en-KY" to TemperatureUnit.Fahrenheit,
            "en-PW" to TemperatureUnit.Fahrenheit, "en-LR" to TemperatureUnit.Fahrenheit,
            "en-FM" to TemperatureUnit.Fahrenheit, "en-MH" to TemperatureUnit.Fahrenheit,
            // Miles, but Celsius:
            "en-GB" to TemperatureUnit.Celsius, "en-CA" to TemperatureUnit.Celsius,
            "pt-PT" to TemperatureUnit.Celsius, "ja-JP" to TemperatureUnit.Celsius,
        )
        for ((tag, expected) in cases) {
            assertEquals(expected, TemperatureUnit.default(Locale.forLanguageTag(tag)), tag)
        }
    }

    @Test
    fun `no region means celsius`() {
        assertEquals(TemperatureUnit.Celsius, TemperatureUnit.default(Locale.forLanguageTag("en")))
        assertEquals(listOf("°C", "°F"), TemperatureUnit.entries.map { it.label })
    }
}

/** PlannerModel: time format and temperature preferences. */
class PlannerDisplayPreferenceTest {
    @Test
    fun `first run defaults and saved choices`() {
        val fresh = testPlanner(time = TimeFormat.H12, temperature = TemperatureUnit.Fahrenheit)
        assertEquals(TimeFormat.H12, fresh.timeFormat)
        assertEquals(TemperatureUnit.Fahrenheit, fresh.temperatureUnit)

        val saved = testPlanner(
            preferences = MemoryPreferences(timeFormat = TimeFormat.H24, temperature = TemperatureUnit.Celsius),
            time = TimeFormat.H12, temperature = TemperatureUnit.Fahrenheit,
        )
        assertEquals(TimeFormat.H24, saved.timeFormat)
        assertEquals(TemperatureUnit.Celsius, saved.temperatureUnit)
    }

    @Test
    fun `a store from before these keys falls back to the locale never to the distance unit`() {
        // An existing user who chose miles, in a Celsius country with a 24-hour clock.
        val old = MemoryPreferences(Radius(3.0, DistanceUnit.Mi), mode = TravelMode.Drive)
        val model = testPlanner(preferences = old, units = UnitSystem.Metric, time = TimeFormat.H24, temperature = TemperatureUnit.Celsius)

        assertEquals(UnitSystem.Imperial, model.unitSystem)
        assertEquals(TemperatureUnit.Celsius, model.temperatureUnit) // not °F just because of "mi"
        assertEquals(TimeFormat.H24, model.timeFormat)
        assertNull(old.savedTemperature) // nothing is written until the user chooses
    }

    @Test
    fun `temperature is independent of distance units`() = runTest {
        val preferences = MemoryPreferences()
        val model = testPlanner(preferences = preferences)
        model.useDeviceLocation()
        assertEquals("22°", model.temperatureText)
        assertEquals("22° · Clear", model.weatherChipText)

        model.setUnitSystem(UnitSystem.Imperial)
        assertEquals("22°", model.temperatureText)
        assertEquals(TemperatureUnit.Celsius, model.temperatureUnit)

        model.setTemperatureUnit(TemperatureUnit.Fahrenheit)
        assertEquals("72°", model.temperatureText)
        assertEquals("72° · Clear", model.weatherChipText)
        assertEquals(TemperatureUnit.Fahrenheit, preferences.savedTemperature)
        assertEquals(UnitSystem.Imperial, model.unitSystem)

        model.setUnitSystem(UnitSystem.Metric)
        assertEquals("72°", model.temperatureText)
    }

    @Test
    fun `no weather no chip`() {
        val model = testPlanner()
        assertNull(model.weatherChipText)
        assertEquals("—", model.temperatureText)
        assertNull(model.sunsetText)
    }

    @Test
    fun `time format reformats everything without any request`() = runTest {
        val api = FakeApi()
        val preferences = MemoryPreferences()
        val model = testPlanner(api, preferences = preferences)
        model.useDeviceLocation()
        model.runQuick("museums")
        val requests = Triple(api.searchRequests.size, api.travelRequests.size, api.contextCalls.size)

        assertEquals("14:20", model.planningClockText)
        assertEquals("Open until 18:00", model.venues[0].hours.statusText)
        assertEquals("19:48", model.sunsetText)

        model.setTimeFormat(TimeFormat.H12)

        assertEquals("2:20 PM", model.planningClockText)
        assertEquals("Open until 6:00 PM", model.venues[0].hours.statusText)
        assertEquals("10:00 AM–6:00 PM", model.venues[0].hours.hoursText)
        assertEquals("7:48 PM", model.sunsetText)
        assertEquals(TimeFormat.H12, preferences.savedTimeFormat)
        assertEquals(requests, Triple(api.searchRequests.size, api.travelRequests.size, api.contextCalls.size))
        // The wire never changes.
        model.runQuick("museums")
        assertEquals("2026-09-20T14:20", api.searchRequests.last().localTime)
    }

    @Test
    fun `plan and pdf payloads carry the time format`() = runTest {
        val api = FakeApi()
        api.searchResult = Result.success(Fixtures.response(Fixtures.manyVenues(3)))
        val model = testPlanner(api, time = TimeFormat.H12)
        model.useDeviceLocation()
        model.runQuick("museums")
        model.toggleDaySelection("v1")
        model.toggleDaySelection("v2")

        model.planDay()
        assertEquals(TimeFormat.H12, api.planRequests.first().timeFormat)
        val sent = api.planRequests.first()
        val wire = OdysseyJson.parseToJsonElement(OdysseyJson.encodeToString(PlanRequest.serializer(), sent)).jsonObject
        assertEquals("12h", wire["timeFormat"]?.jsonPrimitive?.content)
        assertEquals("2026-09-20T14:20", wire["localTime"]?.jsonPrimitive?.content)

        // A display change does not make the plan stale.
        model.setTimeFormat(TimeFormat.H24)
        assertFalse(model.isPlanStale)
        assertEquals("10:12–11:42", model.planPresentation?.stops?.get(0)?.timesText)
        model.setTimeFormat(TimeFormat.H12)
        assertEquals("10:12 AM–11:42 AM", model.planPresentation?.stops?.get(0)?.timesText)
        assertEquals(true, model.planPresentation?.returnText?.endsWith("home by 7:55 PM"))
        assertEquals("2:20 PM → 7:55 PM", model.planPresentation?.tiles?.get(0)?.value)
    }

    @Test
    fun `long waits get a client built warning in the users format`() {
        val stops = listOf(
            PlanStop(
                id = "a", order = 1, name = "A", kind = "K", location = Coordinate(1.0, 2.0), travelMinutes = 5, distanceMeters = 300.0,
                arrive = "09:20", depart = "11:00", waitMinutes = 40, dwellMinutes = 60, warning = "Opens at 10:00 — 40 min wait.",
            ),
            PlanStop(
                id = "b", order = 2, name = "B", kind = "K", location = Coordinate(1.0, 2.0), travelMinutes = 5, distanceMeters = 300.0,
                arrive = "11:10", depart = "12:00", waitMinutes = 19, dwellMinutes = 31, warning = "Likely closed when you get there.",
            ),
        )
        val plan = DayPlan(
            headline = "h", mode = TravelMode.Walk, date = "2026-09-20", startTime = "09:15", endTime = "12:10", totalMinutes = 175,
            travelMinutes = 15, visitMinutes = 91, waitMinutes = 59, distanceMeters = 900.0, stops = stops,
            returnLeg = PlanReturnLeg(5, 300.0, "12:10"),
        )

        assertEquals("Opens at 10:00 AM — about 40 min to wait.", PlanPresentation(plan, DistanceUnit.Km, TimeFormat.H12).stops[0].warning)
        assertEquals("Opens at 10:00 — about 40 min to wait.", PlanPresentation(plan, DistanceUnit.Km, TimeFormat.H24).stops[0].warning)
        // Under 20 minutes the API's own warning is shown as is.
        assertEquals("Likely closed when you get there.", PlanPresentation(plan, DistanceUnit.Km, TimeFormat.H12).stops[1].warning)
        assertEquals(20, PlanPresentation.LONG_WAIT_MINUTES)
    }
}
