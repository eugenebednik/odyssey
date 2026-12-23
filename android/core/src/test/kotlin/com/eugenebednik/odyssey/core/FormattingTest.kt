package com.eugenebednik.odyssey.core

import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

// Twin of FormattingTests.swift: distance, walk, radius and wall-clock formatting.
class FormattingTest {
    // region Distance

    @Test
    fun `distance in kilometres`() {
        val cases = listOf(
            0.0 to "0 m", 42.4 to "42 m", 350.0 to "350 m", 454.0 to "450 m", 996.0 to "1 km",
            1000.0 to "1 km", 1200.0 to "1.2 km", 1549.0 to "1.5 km", 12_340.0 to "12.3 km", -5.0 to "0 m",
        )
        for ((meters, expected) in cases) assertEquals(expected, Format.distance(meters, DistanceUnit.Km), "$meters m")
    }

    @Test
    fun `distance in miles`() {
        val cases = listOf(
            100.0 to "330 ft", 150.0 to "490 ft", 161.0 to "0.1 mi", 804.672 to "0.5 mi",
            1609.344 to "1 mi", 2000.0 to "1.2 mi", 16_093.44 to "10 mi",
        )
        for ((meters, expected) in cases) assertEquals(expected, Format.distance(meters, DistanceUnit.Mi), "$meters m")
    }

    // endregion

    // region Walk

    @Test
    fun `walk text`() {
        val cases = listOf(0 to "1 min", 6 to "6 min", 59 to "59 min", 60 to "1 h", 65 to "1 h 5 min", 135 to "2 h 15 min")
        for ((minutes, expected) in cases) assertEquals(expected, Format.walk(minutes), "$minutes min")
    }

    @Test
    fun `walk minutes fallback is eighty metres a minute`() {
        assertEquals(6, Format.walkMinutes(450.0))
        assertEquals(1, Format.walkMinutes(80.0))
        assertEquals(2, Format.walkMinutes(81.0))
        assertEquals(1, Format.walkMinutes(0.0))
    }

    @Test
    fun `small formatters`() {
        assertEquals("01", Format.index(1))
        assertEquals("12", Format.index(12))
        assertEquals("5h 28m", Format.daylight(328))
        assertEquals("1h 05m", Format.daylight(65))
        assertEquals("—", Format.daylight(0))
        assertEquals("38.7118, -9.1300", Format.coordinateLabel(Coordinate(38.7118, -9.13)))
    }

    // endregion

    // region Radius

    @Test
    fun `radius to metres`() {
        assertEquals(2000.0, Radius(2.0, DistanceUnit.Km).meters)
        assertTrue(abs(Radius(1.0, DistanceUnit.Mi).meters - 1609.344) < 0.0001)
        assertEquals(5.0, Radius.fromMeters(5000.0, DistanceUnit.Km).value)
        assertEquals(Radius(2.0, DistanceUnit.Km), Radius.Default)
    }

    @Test
    fun `radius validity follows the api limits`() {
        assertTrue(Radius(0.1, DistanceUnit.Km).isValid)
        assertTrue(Radius(50.0, DistanceUnit.Km).isValid)
        assertFalse(Radius(0.09, DistanceUnit.Km).isValid)
        assertTrue(Radius(160.0, DistanceUnit.Km).isValid)
        assertFalse(Radius(161.0, DistanceUnit.Km).isValid)
        assertTrue(Radius(100.0, DistanceUnit.Mi).isValid)
        assertFalse(Radius(100.1, DistanceUnit.Mi).isValid)
        assertFalse(Radius(Double.NaN, DistanceUnit.Km).isValid)
        assertFalse(Radius(-1.0, DistanceUnit.Km).isValid)
    }

    @Test
    fun `clamping always lands inside the limits`() {
        assertEquals(Radius(0.5, DistanceUnit.Km), Radius(0.0, DistanceUnit.Km).clamped())
        assertEquals(Radius(0.3, DistanceUnit.Mi), Radius(0.0, DistanceUnit.Mi).clamped())
        assertEquals(Radius(100.0, DistanceUnit.Mi), Radius(900.0, DistanceUnit.Mi).clamped())
        assertEquals(Radius(160.0, DistanceUnit.Km), Radius(900.0, DistanceUnit.Km).clamped())
        assertEquals(Radius(2.3, DistanceUnit.Km), Radius(2.26, DistanceUnit.Km).clamped())
        assertTrue(Radius(Double.POSITIVE_INFINITY, DistanceUnit.Km).clamped().isValid)

        for (unit in DistanceUnit.entries) {
            for (value in listOf(-3.0, 0.0, 0.01, 0.05, 0.1, 1.0, 31.06, 31.1, 49.99, 50.0, 1e9)) {
                assertTrue(Radius(value, unit).clamped().isValid, "value $value $unit")
            }
        }
    }

    @Test
    fun `unit conversion keeps the distance`() {
        assertEquals(Radius(1.2, DistanceUnit.Mi), Radius(2.0, DistanceUnit.Km).converted(DistanceUnit.Mi))
        assertEquals(Radius(8.0, DistanceUnit.Km), Radius(5.0, DistanceUnit.Mi).converted(DistanceUnit.Km))
        assertTrue(Radius(50.0, DistanceUnit.Km).converted(DistanceUnit.Mi).isValid)
        assertEquals(Radius(3.0, DistanceUnit.Km), Radius(3.0, DistanceUnit.Km).converted(DistanceUnit.Km))
    }

    @Test
    fun `slider range and display`() {
        assertEquals(0.5..160.0, Radius(2.0, DistanceUnit.Km).sliderRange)
        assertEquals(0.3..100.0, Radius(1.0, DistanceUnit.Mi).sliderRange)
        assertEquals("2 km", Radius(2.0, DistanceUnit.Km).displayText)
        assertEquals("0.5 mi", Radius(0.5, DistanceUnit.Mi).displayText)
    }

    @Test
    fun `snaps to tenths below five and halves above`() {
        fun snap(value: Double, unit: DistanceUnit) = Radius(value, unit).snapped().value
        assertEquals(2.3, snap(2.26, DistanceUnit.Km))
        assertEquals(0.3, snap(0.34, DistanceUnit.Mi))
        assertEquals(5.0, snap(4.96, DistanceUnit.Km))
        assertEquals(5.0, snap(5.2, DistanceUnit.Km))
        assertEquals(5.5, snap(5.3, DistanceUnit.Km))
        assertEquals(12.5, snap(12.74, DistanceUnit.Mi))
        assertEquals(50.0, snap(49.9, DistanceUnit.Km))
        // 1 between 20 and 50, 5 above.
        assertEquals(20.0, snap(20.4, DistanceUnit.Km))
        assertEquals(34.0, snap(33.6, DistanceUnit.Km))
        assertEquals(50.0, snap(52.0, DistanceUnit.Km))
        assertEquals(55.0, snap(53.0, DistanceUnit.Km))
        assertEquals(160.0, snap(158.0, DistanceUnit.Km))
        assertEquals(95.0, snap(97.4, DistanceUnit.Mi))
        // No binary noise leaks into the value that is sent to the API.
        assertEquals(0.5, snap(0.1 + 0.2, DistanceUnit.Km))
        assertEquals(3.3, snap(1.1 * 3, DistanceUnit.Km))
        assertEquals(0.1, Radius.step(4.9))
        assertEquals(0.5, Radius.step(5.0))
        assertEquals(1.0, Radius.step(20.0))
        assertEquals(5.0, Radius.step(50.0))
    }

    @Test
    fun `accessibility steps follow the same grid`() {
        fun step(value: Double, direction: Int, unit: DistanceUnit = DistanceUnit.Km) = Radius(value, unit).stepped(direction).value
        assertEquals(2.1, step(2.0, 1))
        assertEquals(1.9, step(2.0, -1))
        assertEquals(5.5, step(5.0, 1))
        assertEquals(4.9, step(5.0, -1))
        assertEquals(5.0, step(5.5, -1))
        assertEquals(55.0, step(50.0, 1))
        assertEquals(49.0, step(50.0, -1))
        assertEquals(19.5, step(20.0, -1))
        assertEquals(160.0, step(160.0, 1))
        assertEquals(0.3, step(0.3, -1, DistanceUnit.Mi))
    }

    @Test
    fun `radius scale is non linear and round trips`() {
        for (unit in DistanceUnit.entries) {
            val stops = RadiusScale.stops(unit)
            assertEquals(unit.radiusRange.start, stops.first())
            assertEquals(unit.radiusRange.endInclusive, stops.last())
            assertEquals(stops.sorted(), stops)
            assertEquals(stops.size, stops.toSet().size)
            // Steps: 0.1 below 5, 0.5 to 20, 1 to 50, 5 above.
            for ((a, b) in stops.zipWithNext()) {
                assertTrue(abs((b - a) - RadiusScale.step(a)) < 1e-9, "$a → $b")
            }
            // Every stop survives position → value → position.
            for (stop in stops) {
                val position = RadiusScale.position(stop, unit)
                assertTrue(position in 0.0..1.0, "position of $stop")
                assertEquals(stop, RadiusScale.value(position, unit), "round trip of $stop $unit")
            }
        }
        assertEquals(0.5, RadiusScale.value(0.0, DistanceUnit.Km))
        assertEquals(160.0, RadiusScale.value(1.0, DistanceUnit.Km))
        assertEquals(100.0, RadiusScale.value(1.0, DistanceUnit.Mi))
        assertEquals(0.5, RadiusScale.value(-3.0, DistanceUnit.Km))
        assertEquals(0.5, RadiusScale.value(Double.NaN, DistanceUnit.Km))
        // Walkable distances get more than a third of the slider's travel.
        assertTrue(RadiusScale.position(5.0, DistanceUnit.Km) > 0.35)
        assertTrue(RadiusScale.position(50.0, DistanceUnit.Km) < 0.85)
        assertTrue(RadiusScale.stops(DistanceUnit.Km).contains(4.9))
        assertFalse(RadiusScale.stops(DistanceUnit.Km).contains(5.1))
    }

    @Test
    fun `radius hint depends on the travel mode`() {
        assertEquals("≈ 25 min on foot", Radius(2.0, DistanceUnit.Km).travelHint(TravelMode.Walk))
        assertEquals("≈ 1 h 3 min on foot", Radius(5.0, DistanceUnit.Km).travelHint(TravelMode.Walk))
        assertNull(Radius(5.5, DistanceUnit.Km).travelHint(TravelMode.Walk))
        assertNotNull(Radius(3.0, DistanceUnit.Mi).travelHint(TravelMode.Walk))
        assertNull(Radius(3.1, DistanceUnit.Mi).travelHint(TravelMode.Walk))
        // Driving at 50 km/h.
        assertEquals("≈ 1 h by car", Radius(50.0, DistanceUnit.Km).travelHint(TravelMode.Drive))
        assertEquals("≈ 3 min by car", Radius(2.0, DistanceUnit.Km).travelHint(TravelMode.Drive))
        assertEquals("≈ 3 h 14 min by car", Radius(100.0, DistanceUnit.Mi).travelHint(TravelMode.Drive))
    }

    @Test
    fun `unit system basics`() {
        assertEquals(DistanceUnit.Km, UnitSystem.Metric.distanceUnit)
        assertEquals(DistanceUnit.Mi, UnitSystem.Imperial.distanceUnit)
        assertEquals(UnitSystem.Imperial, UnitSystem.of(DistanceUnit.Mi))
        assertEquals(UnitSystem.Metric, UnitSystem.of(DistanceUnit.Km))
        assertEquals(listOf("KM", "MI"), UnitSystem.entries.map { it.label })
        assertEquals(Radius(2.0, DistanceUnit.Km), UnitSystem.Metric.defaultRadius)
        assertEquals(Radius(1.2, DistanceUnit.Mi), UnitSystem.Imperial.defaultRadius)
        assertEquals(0.5..160.0, DistanceUnit.Km.radiusRange)
        assertEquals(0.3..100.0, DistanceUnit.Mi.radiusRange)
        // Both ranges sit inside what the API accepts.
        for (unit in DistanceUnit.entries) {
            assertTrue(Radius(unit.radiusRange.start, unit).isValid, "$unit lower bound")
            assertTrue(Radius(unit.radiusRange.endInclusive, unit).isValid, "$unit upper bound")
        }
    }

    @Test
    fun `first run units follow the locale`() {
        val cases = listOf(
            "en-US" to UnitSystem.Imperial, "en-GB" to UnitSystem.Imperial, "pt-PT" to UnitSystem.Metric,
            "de-DE" to UnitSystem.Metric, "en-CA" to UnitSystem.Metric, "ja-JP" to UnitSystem.Metric,
        )
        for ((tag, expected) in cases) assertEquals(expected, UnitSystem.default(Locale.forLanguageTag(tag)), tag)
    }

    @Test
    fun `temperature follows the units`() {
        val weather = Weather(21.6, 70.9, "Clear")
        assertEquals("22°", Format.temperature(weather, TemperatureUnit.Celsius))
        assertEquals("71°", Format.temperature(weather, TemperatureUnit.Fahrenheit))
        assertEquals("—", Format.temperature(null, TemperatureUnit.Celsius))
    }

    @Test
    fun `radius codable matches the contract`() {
        val text = OdysseyJson.encodeToString(Radius.serializer(), Radius(2.5, DistanceUnit.Mi))
        val obj = OdysseyJson.parseToJsonElement(text).jsonObject
        assertEquals(2.5, obj["value"]!!.jsonPrimitive.double)
        assertEquals("mi", obj["unit"]!!.jsonPrimitive.content)
        assertEquals(Radius(2.5, DistanceUnit.Mi), OdysseyJson.decodeFromString(Radius.serializer(), text))
    }

    // endregion

    // region WallClock

    private val lisbon = ZoneId.of("Europe/Lisbon")

    @Test
    fun `local time string from a moment uses the zone`() {
        // 2026-09-20T13:20:00Z is 14:20 in Lisbon (WEST, UTC+1).
        val moment = Instant.ofEpochSecond(1_789_910_400)
        val clock = WallClock.of(moment, lisbon)
        assertEquals("2026-09-20T14:20", clock.localTimeString)
        assertEquals("2026-09-20", clock.dateKey)
        assertEquals("14:20", clock.clockText)
        assertEquals(860, clock.minutesOfDay)

        assertEquals("2026-09-20T22:20", WallClock.of(moment, ZoneId.of("Asia/Tokyo")).localTimeString)
    }

    @Test
    fun `zero pads every field`() {
        assertEquals("2026-01-05T07:03", WallClock(2026, 1, 5, 7, 3).localTimeString)
    }

    @Test
    fun `parses and round trips`() {
        val clock = assertNotNull(WallClock.parse("2026-09-20T14:20"))
        assertEquals(Fixtures.afternoon, clock)
        assertEquals(clock, WallClock.parse(clock.localTimeString))
        assertNotNull(WallClock.parse("2028-02-29T00:00"))
    }

    @Test
    fun `rejects invalid local time`() {
        val cases = listOf(
            "", "2026-09-20", "2026-09-20 14:20", "2026-09-20T14:20:00", "2026-9-20T14:20", "2026-13-01T10:00",
            "2026-02-30T10:00", "2027-02-29T10:00", "2026-09-20T24:00", "2026-09-20T14:60", "abcd-ef-ghTij:kl",
        )
        for (text in cases) assertNull(WallClock.parse(text), "'$text'")
    }

    @Test
    fun `converts back to a moment`() {
        assertEquals(Instant.ofEpochSecond(1_789_910_400), Fixtures.afternoon.toInstant(lisbon))
    }

    @Test
    fun ordering() {
        val earlier = WallClock(2026, 9, 20, 9, 0)
        assertTrue(earlier < Fixtures.afternoon)
        assertTrue(Fixtures.afternoon < WallClock(2026, 9, 21, 0, 0))
    }

    // endregion

    // region A plan's date, worded the same as the web

    @Test
    fun `plan date reads as a day and a month`() {
        assertEquals("Mon 5 Oct", Format.planDate("2026-10-05"))
        assertEquals("Thu 1 Jan", Format.planDate("2026-01-01"))
    }

    // A plan shared from the phone is read on the web and the other way round, so a date that
    // cannot be parsed is passed through rather than guessed at.
    @Test
    fun `plan date leaves anything unparseable alone`() {
        assertEquals("", Format.planDate(""))
        assertEquals("tomorrow", Format.planDate("tomorrow"))
        assertEquals("2026-13-01", Format.planDate("2026-13-01"))
    }

    // endregion
}
