package au.opendepth.app.tides

import au.opendepth.app.conditions.Astro
import au.opendepth.app.util.DisplayTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** Bite windows from solunar centres, and the stars for sunrise, sunset and a turn of the tide. */
class BiteTimesTest {

    private fun at(hhmm: String): Long = Instant.parse("2026-03-02T$hhmm:00Z").toEpochMilli()

    private val utcClock = { t: Long -> DisplayTime.format("HH:mm", t, ZoneOffset.UTC, java.util.Locale.US) }

    /** A day with majors at 06:00 and 18:20 and minors at 00:30 and 12:10 (UTC). */
    private fun day(sunrise: Long? = null, sunset: Long? = null) = Astro.Day(
        sunrise = sunrise, sunset = sunset, firstLight = null, lastLight = null,
        moonrise = at("00:30"), moonset = at("12:10"),
        majors = listOf(at("06:00"), at("18:20")),
        minors = listOf(at("00:30"), at("12:10")),
        illumination = 0.5, waxing = true
    )

    @Test
    fun `four windows, two hours for a major and one for a minor, in time order`() {
        val windows = BiteTimes.forDay(day(), emptyList())
        assertEquals(4, windows.size)
        assertEquals(listOf(false, true, false, true), windows.map { it.major })
        assertEquals(listOf(at("00:00"), at("05:00"), at("11:40"), at("17:20")), windows.map { it.startMillis })
        assertEquals(listOf(at("01:00"), at("07:00"), at("12:40"), at("19:20")), windows.map { it.endMillis })
        assertEquals(listOf(at("00:30"), at("06:00"), at("12:10"), at("18:20")), windows.map { it.centreMillis })
        windows.forEach { w ->
            assertEquals(if (w.major) 2 * 3_600_000L else 3_600_000L, w.endMillis - w.startMillis)
            assertFalse(w.star)
            assertTrue(w.reasons.isEmpty())
        }
    }

    @Test
    fun `a major meeting sunrise is starred, one 31 minutes clear of it is not`() {
        // The 05:00-07:00 major; sunrise within half an hour of its end.
        val near = BiteTimes.forDay(day(sunrise = at("07:20")), emptyList()).first { it.major }
        assertTrue(near.star)
        assertEquals(listOf(BiteTimes.Reason.Sunrise), near.reasons)
        val touching = BiteTimes.forDay(day(sunrise = at("07:30")), emptyList()).first { it.major }
        assertTrue(touching.star)
        val clear = BiteTimes.forDay(day(sunrise = at("07:31")), emptyList()).first { it.major }
        assertFalse(clear.star)
        assertTrue(clear.reasons.isEmpty())
        // Before the window too.
        assertTrue(BiteTimes.forDay(day(sunrise = at("04:30")), emptyList()).first { it.major }.star)
        assertFalse(BiteTimes.forDay(day(sunrise = at("04:29")), emptyList()).first { it.major }.star)
    }

    @Test
    fun `a minor within half an hour of a low is starred with the low`() {
        // The 11:40-12:40 minor.
        val low = TideExtreme(at("13:05"), 0.4, isHigh = false)
        val minor = BiteTimes.forDay(day(), listOf(low)).first { it.centreMillis == at("12:10") }
        assertTrue(minor.star)
        assertEquals(listOf<BiteTimes.Reason>(BiteTimes.Reason.Low(at("13:05"))), minor.reasons)
        // Inside it, too.
        val inside = BiteTimes.forDay(day(), listOf(low.copy(timeMillis = at("12:00")))).first { it.centreMillis == at("12:10") }
        assertEquals(listOf<BiteTimes.Reason>(BiteTimes.Reason.Low(at("12:00"))), inside.reasons)
        // 31 minutes after it ends: no star.
        val late = BiteTimes.forDay(day(), listOf(low.copy(timeMillis = at("13:11")))).first { it.centreMillis == at("12:10") }
        assertFalse(late.star)
    }

    @Test
    fun `sunset and a high in one window give both reasons and one star`() {
        val high = TideExtreme(at("18:05"), 2.1, isHigh = true)
        val windows = BiteTimes.forDay(day(sunset = at("18:40")), listOf(high))
        val evening = windows.single { it.centreMillis == at("18:20") }
        assertTrue(evening.star)
        assertEquals(listOf(BiteTimes.Reason.Sunset, BiteTimes.Reason.High(at("18:05"))), evening.reasons)
        assertEquals(1, windows.count { it.star })
        assertEquals(
            "00:00–01:00 minor · 05:00–07:00 major · 11:40–12:40 minor · ★ 17:20–19:20 major (sunset, high 18:05)",
            BiteTimes.text(windows, utcClock)
        )
        val spoken = BiteTimes.spoken(windows, utcClock)
        assertTrue(spoken, spoken.contains("major 17:20 to 19:20, starred: sunset, high 18:05"))
        assertFalse(spoken.contains("★"))
    }

    @Test
    fun `with no tides (manual or off) only the sun stars`() {
        val windows = BiteTimes.forDay(day(sunrise = at("06:10"), sunset = at("21:00")), emptyList())
        assertEquals(listOf(at("06:00")), windows.filter { it.star }.map { it.centreMillis })
        windows.flatMap { it.reasons }.forEach { assertTrue(it is BiteTimes.Reason.Sunrise || it is BiteTimes.Reason.Sunset) }
    }

    @Test
    fun `a polar day has no sun stars and no crash`() {
        // Midnight sun in Svalbard: the sun doesn't set or rise.
        val zone = ZoneId.of("Arctic/Longyearbyen")
        val start = ZonedDateTime.of(2026, 6, 21, 0, 0, 0, 0, zone).toInstant().toEpochMilli()
        val end = DisplayTime.startOfDay(start, 1, zone)
        val polar = Astro.day(start, 78.22, 15.65, end - start)
        assertNull(polar.sunrise)
        assertNull(polar.sunset)
        val windows = BiteTimes.forDay(polar, emptyList(), fromMillis = start, untilMillis = end)
        assertTrue(windows.isNotEmpty())
        assertTrue(windows.none { it.star })
        // With a tide turn, stars come from the tide alone.
        val high = TideExtreme(windows.first().centreMillis, 1.0, isHigh = true)
        assertEquals(listOf<BiteTimes.Reason>(BiteTimes.Reason.High(high.timeMillis)), BiteTimes.forDay(polar, listOf(high)).first().reasons)
    }

    @Test
    fun `the 23 hour day the clocks go forward in Sydney keeps its windows inside it`() {
        val zone = ZoneId.of("Australia/Sydney")
        val noon = ZonedDateTime.of(2026, 10, 4, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val start = DisplayTime.startOfDay(noon, 0, zone)
        val end = DisplayTime.startOfDay(noon, 1, zone)
        assertEquals(23 * 3_600_000L, end - start)
        val sky = BiteTimes.Days().astro(start, end, -33.85, 151.3)
        val windows = BiteTimes.forDay(sky, emptyList(), fromMillis = start, untilMillis = end)
        assertTrue(windows.isNotEmpty())
        windows.forEach { assertTrue("${Instant.ofEpochMilli(it.centreMillis)}", it.centreMillis >= start && it.centreMillis < end) }
        // A 24-hour scan reaches an hour into the next day: those are left to it.
        val long = Astro.day(start, -33.85, 151.3)
        BiteTimes.forDay(long, emptyList(), fromMillis = start, untilMillis = end)
            .forEach { assertTrue(it.centreMillis < end) }
    }

    @Test
    fun `across both Sydney clock changes no major is lost or doubled`() {
        val zone = ZoneId.of("Australia/Sydney")
        val days = BiteTimes.Days()
        for ((month, day) in listOf(4 to 3, 10 to 2)) {
            val from = ZonedDateTime.of(2026, month, day, 0, 0, 0, 0, zone).toInstant().toEpochMilli()
            val to = DisplayTime.startOfDay(from, 5, zone)
            val majors = days.windows(from, to, -33.85, 151.3, zone, emptyList()).filter { it.major }.map { it.centreMillis }
            assertTrue(majors.size >= 8)
            // The moon is overhead or underfoot about every 12 h 25 min.
            majors.zipWithNext { a, b -> b - a }.forEach { gap ->
                assertTrue("gap ${gap / 60_000} min", gap in 11 * 3_600_000L..14 * 3_600_000L)
            }
        }
    }

    @Test
    fun `a window just after midnight is starred by the day before's sunrise`() {
        // Perth with times in UTC: winter sunrise is about 23:15 UTC, so a window just after
        // midnight meets the sunrise of the day before its own.
        val zone = ZoneOffset.UTC
        val lat = -31.95
        val lng = 115.86
        val from = ZonedDateTime.of(2026, 6, 1, 0, 0, 0, 0, zone).toInstant().toEpochMilli()
        val to = DisplayTime.startOfDay(from, 60, zone)
        val windows = BiteTimes.Days().windows(from, to, lat, lng, zone, emptyList())
        val skies = (-1..61).map { k ->
            val start = DisplayTime.startOfDay(from, k, zone)
            Astro.day(start, lat, lng, DisplayTime.startOfDay(from, k + 1, zone) - start)
        }
        val sunrises = skies.mapNotNull { it.sunrise }
        val sunsets = skies.mapNotNull { it.sunset }
        val pad = BiteTimes.LIGHT_PAD_MS
        fun meets(w: BiteTimes.Window, t: Long) = w.startMillis <= t + pad && w.endMillis >= t - pad
        var fromOtherDay = 0
        for (w in windows) {
            val rise = sunrises.filter { meets(w, it) }
            assertEquals(Instant.ofEpochMilli(w.centreMillis).toString(), rise.isNotEmpty(), BiteTimes.Reason.Sunrise in w.reasons)
            assertEquals(sunsets.any { meets(w, it) }, BiteTimes.Reason.Sunset in w.reasons)
            val ownDay = DisplayTime.startOfDay(w.centreMillis, 0, zone)
            if (rise.any { it < ownDay }) fromOtherDay++
        }
        assertTrue("no window met the day before's sunrise", fromOtherDay > 0)
    }

    @Test
    fun `windows over a stretch are sorted, touch it and are starred by its tides`() {
        val zone = ZoneId.of("Australia/Brisbane")
        val from = ZonedDateTime.of(2026, 3, 10, 0, 0, 0, 0, zone).toInstant().toEpochMilli()
        val to = DisplayTime.startOfDay(from, 3, zone)
        val days = BiteTimes.Days()
        // Gold Coast.
        val plain = days.windows(from, to, -27.95, 153.45, zone, emptyList())
        assertTrue(plain.size >= 9)
        assertEquals(plain.sortedBy { it.startMillis }, plain)
        plain.forEach { assertTrue(it.endMillis > from && it.startMillis < to) }
        val turn = TideExtreme(plain[3].centreMillis + 20 * 60_000L, 1.5, isHigh = false)
        val starred = days.windows(from, to, -27.95, 153.45, zone, listOf(turn))
        assertTrue(BiteTimes.Reason.Low(turn.timeMillis) in starred[3].reasons)
        // The day's sun and moon are worked out once.
        val end = DisplayTime.startOfDay(from, 1, zone)
        assertSame(days.astro(from, end, -27.95, 153.45), days.astro(from, end, -27.951, 153.449))
        assertTrue(days.windows(to, from, -27.95, 153.45, zone, emptyList()).isEmpty())
    }

    @Test
    fun `at gives the window a time is in, else the next, else none`() {
        val windows = BiteTimes.forDay(day(), emptyList())
        assertEquals(at("06:00"), BiteTimes.at(windows, at("06:45"))!!.centreMillis)
        assertEquals(at("12:10"), BiteTimes.at(windows, at("09:00"))!!.centreMillis)
        assertEquals(at("00:30"), BiteTimes.at(windows, at("00:00") - 3_600_000L)!!.centreMillis)
        assertNull(BiteTimes.at(windows, at("19:21")))
        assertNull(BiteTimes.at(emptyList(), at("09:00")))
        assertNotNull(BiteTimes.inside(windows, at("19:20")))
        assertNull(BiteTimes.inside(windows, at("09:00")))
        assertEquals("major bite time", BiteTimes.label(windows[1]))
        assertEquals("minor bite time", BiteTimes.label(windows[0]))
    }

    @Test
    fun `only windows centred in the day are its own`() {
        val windows = BiteTimes.forDay(day(), emptyList(), fromMillis = at("01:00"), untilMillis = at("18:00"))
        assertEquals(listOf(at("06:00"), at("12:10")), windows.map { it.centreMillis })
        assertEquals(listOf(at("12:10")), BiteTimes.ofDay(windows, at("07:00"), at("13:00")).map { it.centreMillis })
    }
}
