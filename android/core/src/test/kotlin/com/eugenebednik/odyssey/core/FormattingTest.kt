package com.eugenebednik.odyssey.core

import java.net.URI
import java.net.URLDecoder
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull

// Twin of web/tests/unit/format.test.ts.
class FormattingTest {
    private fun plain(text: String?) = text?.replace(NBSP, " ")

    @Test
    fun metric() {
        val expected = mapOf(450.0 to "450 m", 454.0 to "450 m", 3.0 to "10 m", 994.0 to "990 m", 996.0 to "1 km", 1000.0 to "1 km", 1240.0 to "1.2 km")
        for ((meters, text) in expected) assertEquals(text, Format.distance(meters, DistanceUnit.Km))
    }

    @Test
    fun imperial() {
        // Under 0.1 mi it is feet, to the nearest 10.
        val expected = mapOf(1609.344 to "1 mi", 800.0 to "0.5 mi", 161.0 to "0.1 mi", 160.0 to "520 ft", 100.0 to "330 ft", 1.0 to "10 ft")
        for ((meters, text) in expected) assertEquals(text, Format.distance(meters, DistanceUnit.Mi))
    }

    @Test
    fun `how far away somebody is, roughly`() {
        val metric = mapOf(5_570_400.0 to "5,570 km", 215_000.0 to "220 km", 99_600.0 to "100 km", 17_300.0 to "17 km", 9_640.0 to "9.6 km", 850.0 to "850 m")
        for ((meters, text) in metric) assertEquals(text, Format.roughDistance(meters, DistanceUnit.Km))
        assertEquals("3,460 mi", Format.roughDistance(5_570_400.0, DistanceUnit.Mi))
    }

    @Test
    fun `miles where people think in miles`() {
        assertEquals(DistanceUnit.Km to DistanceUnit.Mi, UnitSystem.Metric.distanceUnit to UnitSystem.Imperial.distanceUnit)
        for (tag in listOf("en-US", "en-GB", "en-LR", "my-MM", "es-US")) assertEquals(UnitSystem.Imperial, UnitSystem.default(Locale.forLanguageTag(tag)), tag)
        for (tag in listOf("pt-PT", "en-CA", "fr", "", "en-AU")) assertEquals(UnitSystem.Metric, UnitSystem.default(Locale.forLanguageTag(tag)), tag)
    }

    @Test
    fun `minutes and hours`() {
        assertEquals(listOf("0 min", "45 min", "1 h", "1 h 15 min", "5 h 35 min"), listOf(0, 45, 60, 75, 335).map(Format::minutes))
        assertEquals("30 min walk" to "1 h 15 min drive", Format.travel(30, TravelMode.Walk) to Format.travel(75, TravelMode.Drive))
    }

    @Test
    fun `one place, two places`() {
        assertEquals(listOf("1 place", "2 places", "0 stops"), listOf(Format.plural(1, "place"), Format.plural(2, "place"), Format.plural(0, "stop")))
    }

    // region When

    /** A Wednesday. */
    private val now = WallClock.parse("2026-12-23T12:40")!!

    @Test
    fun `a time by the nearest name its day has`() {
        val expected = mapOf(
            null to "Now, 12:40 PM", "2026-12-23T18:00" to "Today, 6 PM", "2026-12-24T10:00" to "Tomorrow, 10 AM", "2026-12-25T11:00" to "Fri, 11 AM",
            "2026-12-29T11:00" to "Tue, 11 AM",
            // The next Wednesday is not "Wed", which could be today.
            "2026-12-30T11:00" to "Dec 30, 11 AM", "2027-01-04T11:00" to "Jan 4, 11 AM",
        )
        for ((chosen, text) in expected) assertEquals(text, plain(Format.whenText(chosen?.let(WallClock::parse), now, TimeFormat.H12)))
    }

    @Test
    fun `when a day starts, which can be over`() {
        val now = WallClock.parse("2026-12-23T12:40")!!
        val expected = mapOf(
            "2026-12-23T15:25" to "Today, 3:25 PM", "2026-12-24T09:00" to "Tomorrow, 9 AM", "2026-12-22T12:10" to "Yesterday, 12:10 PM",
            "2026-12-26T09:00" to "Sat, Dec 26, 9 AM", "2026-12-20T09:00" to "Sun, Dec 20, 9 AM",
        )
        for ((start, text) in expected) assertEquals(text, plain(Format.dayStart(WallClock.parse(start)!!, now, TimeFormat.H12)))
    }

    @Test
    fun `when inside a sentence`() {
        fun said(local: String, format: TimeFormat) = plain(Format.whenInSentence(WallClock.parse(local)!!, now, format))
        assertEquals("today, 6 PM", said("2026-12-23T18:00", TimeFormat.H12))
        assertEquals("tomorrow, 10 AM", said("2026-12-24T10:00", TimeFormat.H12))
        assertEquals("Fri, Dec 25, 11:00", said("2026-12-25T11:00", TimeFormat.H24))
    }

    // endregion

    // region What is known about a place

    @Test
    fun `rating and price in one line, as much of it as there is`() {
        fun rating(stars: Double?, count: Int?, price: Int?) = Format.rating(ART.copy(rating = stars, ratingCount = count, priceLevel = price))
        assertEquals("★ 4.8 from 5,210 reviews · medium prices", Format.rating(ART))
        assertEquals("★ 5.0 from 1 review", rating(5.0, 1, null))
        assertEquals("★ 4.6 · low prices", rating(4.6, null, 1))
        assertEquals("very high prices", rating(null, null, 4))
        assertNull(Format.rating(PARK))
    }

    // The API gives a level and no currency, so no currency sign can be right everywhere.
    @Test
    fun `a price level is words`() {
        assertEquals(
            listOf(null, null, "low prices", "medium prices", "high prices", "very high prices", null),
            listOf(null, 0, 1, 2, 3, 4, 9).map(Format::price),
        )
    }

    @Test
    fun `says where a tip comes from`() {
        assertEquals("Try: Water Lilies room (praised in reviews)", Format.tryText(TryThis("Water Lilies room", TryThis.Source.Reviews)))
        assertEquals("Try: Pastel de nata (widely known)", Format.tryText(TryThis("Pastel de nata", TryThis.Source.WellKnown)))
    }

    // endregion

    // region The weather

    @Test
    fun `weather in a sentence and short`() {
        assertEquals("46°F and clear. Dark from 4:32 PM.", plain(Format.weather(makeContext(), TemperatureUnit.Fahrenheit, TimeFormat.H12)))
        assertEquals("8°C, dark from 16:32.", Format.weather(makeContext(), TemperatureUnit.Celsius, TimeFormat.H24, short = true))
    }

    @Test
    fun `weather without the parts nobody knows`() {
        fun said(sky: ContextResponse?, short: Boolean) = Format.weather(sky, TemperatureUnit.Celsius, TimeFormat.H24, short)
        val dark = makeContext().copy(weather = null)
        val warm = makeContext().copy(daylight = null)
        assertEquals("Dark from 16:32." to "Dark from 16:32.", said(dark, false) to said(dark, true))
        assertEquals("8°C and clear." to "8°C.", said(warm, false) to said(warm, true))
        for (short in listOf(true, false)) {
            assertNull(said(dark.copy(daylight = null), short))
            assertNull(said(null, short))
        }
    }

    @Test
    fun `Fahrenheit only where people use it`() {
        val warm = listOf("en-US", "en-BS", "es-BZ", "en-KY", "en-PW", "en-LR", "en-FM", "en-MH")
        for (tag in warm) assertEquals(TemperatureUnit.Fahrenheit, TemperatureUnit.default(Locale.forLanguageTag(tag)), tag)
        for (tag in listOf("en-GB", "de-DE", "ja-JP", "my-MM", "en", "")) assertEquals(TemperatureUnit.Celsius, TemperatureUnit.default(Locale.forLanguageTag(tag)), tag)
    }

    // endregion

    // region Directions

    private val to = MapPlace(Coordinate(38.7139, -9.1334), "ChIJabc")

    private fun query(url: String) = URI(url).rawQuery.split("&").associate {
        it.substringBefore("=") to URLDecoder.decode(it.substringAfter("="), "UTF-8")
    }

    @Test
    fun `start where the phone is so that no position is in the link`() {
        val url = Format.directionsUrl(to, TravelMode.Walk)
        assertEquals("https://www.google.com/maps/dir/", url.substringBefore("?"))
        assertEquals(
            mapOf("api" to "1", "destination" to "38.7139,-9.1334", "destination_place_id" to "ChIJabc", "travelmode" to "walking"),
            query(url),
        )
    }

    @Test
    fun `without a way of getting there Google Maps chooses one`() {
        assertEquals(setOf("api", "destination", "destination_place_id"), query(Format.directionsUrl(to, null)).keys)
    }

    @Test
    fun `from one stop to the next, by car`() {
        val query = query(Format.directionsUrl(to, TravelMode.Drive, MapPlace(Coordinate(38.7118, -9.13), "ChIJdef")))
        assertEquals(listOf("38.7118,-9.13", "ChIJdef", "driving"), listOf(query["origin"], query["origin_place_id"], query["travelmode"]))
    }

    @Test
    fun `leaves out made-up place ids`() {
        val url = Format.directionsUrl(to.copy(id = "mock-museum-1"), TravelMode.Walk, MapPlace(Coordinate(1.0, 2.0), "mock-2"))
        assertFalse("place_id" in url)
    }

    @Test
    fun `an id is escaped, and cannot add to the link`() {
        val odd = "a&b=c d#e/é"
        assertEquals(odd, query(Format.directionsUrl(to.copy(id = odd), TravelMode.Walk))["destination_place_id"])
        assertEquals("a%2Fb%3Fc", Url.pathSegment("a/b?c"))
    }

    // endregion
}
