package au.opendepth.app.tides

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Calendar
import java.util.TimeZone

/** The tide chart's 1, 3, 5 and 7 day windows, ticks and labels, on the days the clocks change too. */
class TideChartSpanTest {
    private val sydney = ZoneId.of("Australia/Sydney")
    private val hour = 3_600_000L

    private fun at(text: String, zone: ZoneId = sydney): Long =
        LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `only 1, 3, 5 and 7 days are offered`() {
        assertEquals(listOf(1, 3, 5, 7), TideChartSpan.DAYS)
        assertEquals(3, TideChartSpan.validDays(3))
        assertEquals(7, TideChartSpan.validDays(7))
        assertEquals(1, TideChartSpan.validDays(2))
        assertEquals(1, TideChartSpan.validDays(0))
        assertEquals(1, TideChartSpan.validDays(14))
    }

    @Test
    fun `one day is the 36 hours it always was`() {
        val now = at("2026-12-17T14:20")
        assertEquals(now - 3 * hour to now + 33 * hour, TideChartSpan.window(now, 0, 1, sydney))
        assertEquals(at("2026-12-19T00:00") to at("2026-12-19T00:00") + 36 * hour, TideChartSpan.window(now, 2, 1, sydney))
        assertEquals(at("2026-12-16T00:00") to at("2026-12-16T00:00") + 36 * hour, TideChartSpan.window(now, -1, 1, sydney))
        assertEquals(240, TideChartSpan.samples(36 * hour))
    }

    @Test
    fun `midnights match the old calendar sum across both clock changes`() {
        val zone = TimeZone.getTimeZone(sydney)
        for (start in listOf("2026-09-28T10:00", "2027-03-29T23:30", "2026-12-17T00:00")) {
            val now = at(start)
            for (offset in -1..12) {
                val old = Calendar.getInstance(zone).apply {
                    timeInMillis = now
                    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                    add(Calendar.DAY_OF_MONTH, offset)
                }.timeInMillis
                assertEquals("$start + $offset", old, TideChartSpan.startOfDay(now, offset, sydney))
            }
        }
    }

    @Test
    fun `several days run midnight to midnight, 71 or 73 hours over a clock change`() {
        val now = at("2026-12-17T14:20")
        assertEquals(at("2026-12-17T00:00") to at("2026-12-20T00:00"), TideChartSpan.window(now, 0, 3, sydney))
        assertEquals(at("2026-12-24T00:00") to at("2026-12-31T00:00"), TideChartSpan.window(now, 7, 7, sydney))

        // Clocks go forward at 2 am on Sunday 4 October 2026.
        val (fromSpring, toSpring) = TideChartSpan.window(at("2026-10-02T09:00"), 1, 3, sydney)
        assertEquals(at("2026-10-03T00:00"), fromSpring)
        assertEquals(at("2026-10-06T00:00"), toSpring)
        assertEquals(71 * hour, toSpring - fromSpring)
        // And back at 3 am on Sunday 4 April 2027.
        val (fromAutumn, toAutumn) = TideChartSpan.window(at("2027-04-02T09:00"), 1, 3, sydney)
        assertEquals(at("2027-04-03T00:00"), fromAutumn)
        assertEquals(73 * hour, toAutumn - fromAutumn)
        assertEquals(1120, TideChartSpan.samples(7 * 24 * hour))
        assertEquals(473, TideChartSpan.samples(71 * hour))
    }

    @Test
    fun `the last day is the last whole day with tides`() {
        val now = at("2026-12-17T14:20")
        // Model forecast to 23:00 on the 26th: the 25th is the last whole day.
        assertEquals(8, TideChartSpan.lastDay(at("2026-12-26T23:00"), now, sydney))
        // Ending at midnight, the day before it is whole.
        assertEquals(9, TideChartSpan.lastDay(at("2026-12-27T00:00"), now, sydney))
        // Ending later today, or nothing known: today only.
        assertEquals(0, TideChartSpan.lastDay(at("2026-12-17T20:00"), now, sydney))
        assertEquals(0, TideChartSpan.lastDay(null, now, sydney))
        // Saved tides on the hour up to the end of the 23rd stop at 23:00: the 22nd is the last whole day.
        assertEquals(5, TideChartSpan.lastDay(at("2026-12-23T23:00"), now, sydney))
    }

    @Test
    fun `the last day counts calendar days over the 25-hour day`() {
        val now = at("2027-04-01T12:00")
        // 4 April has 25 hours: tides to 23:30 that day don't cover it, so the 3rd is the last whole day.
        assertEquals(2, TideChartSpan.lastDay(at("2027-04-04T23:30"), now, sydney))
        assertEquals(3, TideChartSpan.lastDay(at("2027-04-05T00:30"), now, sydney))
    }

    @Test
    fun `the arrows step by the days shown and stop at the ends`() {
        assertEquals(-1, TideChartSpan.previous(0, 1))
        assertEquals(-1, TideChartSpan.previous(0, 3))
        assertEquals(2, TideChartSpan.previous(5, 3))
        assertEquals(-1, TideChartSpan.previous(-1, 7))
        assertEquals(1, TideChartSpan.next(0, 1, 8))
        assertEquals(3, TideChartSpan.next(0, 3, 8))
        assertEquals(7, TideChartSpan.next(0, 7, 8))
        // Not past the last day with tides.
        assertEquals(8, TideChartSpan.next(7, 7, 8))
        assertEquals(8, TideChartSpan.next(8, 7, 8))
        assertEquals(0, TideChartSpan.next(0, 3, 0))
        // One day at a time is as before.
        var day = -1
        val visited = mutableListOf(day)
        while (TideChartSpan.next(day, 1, 4) != day) { day = TideChartSpan.next(day, 1, 4); visited += day }
        assertEquals(listOf(-1, 0, 1, 2, 3, 4), visited)
    }

    @Test
    fun `the curve stops where the tides end, and no chart starts after that`() {
        val now = at("2026-12-17T14:20")
        val end = at("2026-12-26T09:30")
        val lastDay = TideChartSpan.lastDay(end, now, sydney)
        // Seven days from next week: the tides stop inside the window.
        val offset = TideChartSpan.next(0, 7, lastDay)
        assertEquals(7, offset)
        val (from, to) = TideChartSpan.window(now, offset, 7, sydney)
        assertEquals(end, TideChartSpan.endsInside(end, to))
        assertTrue(end > from)
        // This week has tides to its end.
        assertNull(TideChartSpan.endsInside(end, TideChartSpan.window(now, 0, 7, sydney).second))
        assertNull(TideChartSpan.endsInside(null, to))
        // Whatever the span and wherever the arrows lead, a chart starts while there are still tides.
        for (days in TideChartSpan.DAYS) {
            for (day in TideChartSpan.FIRST_DAY..lastDay) {
                assertTrue("$days days from day $day", TideChartSpan.window(now, day, days, sydney).first < end)
            }
        }
    }

    @Test
    fun `one day's ticks are every 6 hours with midnights, as before`() {
        val now = at("2026-12-17T14:20")
        val (from, to) = TideChartSpan.window(now, 0, 1, sydney)
        assertEquals(
            listOf(
                TideChartSpan.Tick(at("2026-12-17T12:00"), false, 12),
                TideChartSpan.Tick(at("2026-12-17T18:00"), false, 18),
                TideChartSpan.Tick(at("2026-12-18T00:00"), true, 0),
                TideChartSpan.Tick(at("2026-12-18T06:00"), false, 6),
                TideChartSpan.Tick(at("2026-12-18T12:00"), false, 12),
                TideChartSpan.Tick(at("2026-12-18T18:00"), false, 18)
            ),
            TideChartSpan.ticks(from, to, 1, sydney)
        )
    }

    @Test
    fun `one day's ticks match the old hour-by-hour loop over both clock changes`() {
        val zone = TimeZone.getTimeZone(sydney)
        for (first in listOf("2026-10-01T00:00", "2027-04-01T00:00")) {
            var now = at(first)
            while (now < at(first) + 7 * 24 * hour) {
                for (offset in listOf(-1, 0, 1, 2)) {
                    val (from, to) = TideChartSpan.window(now, offset, 1, sydney)
                    val old = mutableListOf<TideChartSpan.Tick>()
                    val cal = Calendar.getInstance(zone).apply {
                        timeInMillis = from
                        set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                        add(Calendar.HOUR_OF_DAY, 1)
                    }
                    while (cal.timeInMillis < to) {
                        val h = cal.get(Calendar.HOUR_OF_DAY)
                        if (h == 0) old += TideChartSpan.Tick(cal.timeInMillis, true, 0)
                        else if (h % 6 == 0) old += TideChartSpan.Tick(cal.timeInMillis, false, h)
                        cal.add(Calendar.HOUR_OF_DAY, 1)
                    }
                    assertEquals("${Instant.ofEpochMilli(now)} + $offset", old, TideChartSpan.ticks(from, to, 1, sydney))
                }
                now += 5 * hour + 17 * 60_000L
            }
        }
    }

    @Test
    fun `longer charts tick at noon for 3 days and only at midnight for 5 and 7`() {
        val now = at("2026-12-17T14:20")
        val (from3, to3) = TideChartSpan.window(now, 0, 3, sydney)
        assertEquals(
            listOf(
                TideChartSpan.Tick(at("2026-12-17T12:00"), false, 12),
                TideChartSpan.Tick(at("2026-12-18T00:00"), true, 0),
                TideChartSpan.Tick(at("2026-12-18T12:00"), false, 12),
                TideChartSpan.Tick(at("2026-12-19T00:00"), true, 0),
                TideChartSpan.Tick(at("2026-12-19T12:00"), false, 12)
            ),
            TideChartSpan.ticks(from3, to3, 3, sydney)
        )
        val (from7, to7) = TideChartSpan.window(now, 0, 7, sydney)
        val ticks7 = TideChartSpan.ticks(from7, to7, 7, sydney)
        assertEquals((18..23).map { TideChartSpan.Tick(at("2026-12-${it}T00:00"), true, 0) }, ticks7)
        val (from5, to5) = TideChartSpan.window(now, 0, 5, sydney)
        assertTrue(TideChartSpan.ticks(from5, to5, 5, sydney).all { it.midnight })
        assertEquals(4, TideChartSpan.ticks(from5, to5, 5, sydney).size)
    }

    @Test
    fun `ticks stay on the clock hours when the clocks go forward`() {
        val (from, to) = TideChartSpan.window(at("2026-10-03T09:00"), 0, 3, sydney)
        val ticks = TideChartSpan.ticks(from, to, 3, sydney)
        val midnights = ticks.filter { it.midnight }.map { it.timeMillis }
        assertEquals(listOf(at("2026-10-04T00:00"), at("2026-10-05T00:00")), midnights)
        // Sunday 4 October has 23 hours.
        assertEquals(23 * hour, midnights[1] - midnights[0])
        assertTrue(TideChartSpan.Tick(at("2026-10-04T12:00"), false, 12) in ticks)
        assertEquals(Instant.parse("2026-10-04T01:00:00Z").toEpochMilli(), at("2026-10-04T12:00"))
    }

    @Test
    fun `a day that starts at 1 am still gets its midnight line`() {
        // Chile puts its clocks forward at midnight, so that day starts at 01:00.
        val santiago = ZoneId.of("America/Santiago")
        val change = santiago.rules.nextTransition(Instant.parse("2026-08-01T00:00:00Z"))
        assumeTrue(change.isGap && change.dateTimeBefore.toLocalTime().hour == 0)
        val dayStart = change.instant.toEpochMilli()
        val (from, to) = TideChartSpan.window(dayStart - 30 * hour, 0, 3, santiago)
        val tick = TideChartSpan.ticks(from, to, 3, santiago).single { it.timeMillis == dayStart }
        assertTrue(tick.midnight)
        assertEquals(1, tick.hour)
        assertEquals(dayStart, TideChartSpan.startOfDay(dayStart + 5 * hour, 0, santiago))
    }

    @Test
    fun `each day's name sits over its own day`() {
        val now = at("2026-12-17T14:20")
        val (from3, to3) = TideChartSpan.window(now, 0, 3, sydney)
        assertEquals(
            listOf(
                TideChartSpan.DayLabel("Thu 17", at("2026-12-17T00:00"), at("2026-12-18T00:00")),
                TideChartSpan.DayLabel("Fri 18", at("2026-12-18T00:00"), at("2026-12-19T00:00")),
                TideChartSpan.DayLabel("Sat 19", at("2026-12-19T00:00"), at("2026-12-20T00:00"))
            ),
            TideChartSpan.dayLabels(from3, to3, 3, sydney)
        )
        val (from7, to7) = TideChartSpan.window(now, 0, 7, sydney)
        assertEquals(listOf("Thu", "Fri", "Sat", "Sun", "Mon", "Tue", "Wed"), TideChartSpan.dayLabels(from7, to7, 7, sydney).map { it.text })
        assertEquals(listOf("Thu", "Fri", "Sat", "Sun", "Mon"), TideChartSpan.dayLabels(from7, TideChartSpan.window(now, 0, 5, sydney).second, 5, sydney).map { it.text })
        // The 23-hour day's column is 23 hours wide.
        val (fromDst, toDst) = TideChartSpan.window(at("2026-10-03T09:00"), 0, 3, sydney)
        val sunday = TideChartSpan.dayLabels(fromDst, toDst, 3, sydney)[1]
        assertEquals("Sun 4", sunday.text)
        assertEquals(23 * hour, sunday.endMillis - sunday.startMillis)
    }

    @Test
    fun `high and low labels thin out as the days grow`() {
        assertEquals(TideChartSpan.Marks.TIME_AND_HEIGHT, TideChartSpan.marks(1))
        assertEquals(TideChartSpan.Marks.TIME, TideChartSpan.marks(3))
        assertEquals(TideChartSpan.Marks.NONE, TideChartSpan.marks(5))
        assertEquals(TideChartSpan.Marks.NONE, TideChartSpan.marks(7))
    }

    @Test
    fun `labels that would overlap the last one kept are left out`() {
        val keep = TideChartSpan.thin(floatArrayOf(0f, 10f, 30f, 35f, 70f), floatArrayOf(20f, 30f, 50f, 55f, 90f), 4f)
        assertArrayEquals(booleanArrayOf(true, false, true, false, true), keep)
        // Just touching the gap is clear.
        assertArrayEquals(booleanArrayOf(true, true), TideChartSpan.thin(floatArrayOf(0f, 24f), floatArrayOf(20f, 44f), 4f))
        assertEquals(0, TideChartSpan.thin(FloatArray(0), FloatArray(0), 4f).size)
    }

    @Test
    fun `a day's name moves aside for NOW, or is left out`() {
        // Centred when clear.
        assertEquals(30f, TideChartSpan.placeLabel(40f, 0f, 100f, null, null, 6f)!!, 1e-4f)
        assertEquals(30f, TideChartSpan.placeLabel(40f, 0f, 100f, 80f, 95f, 6f)!!, 1e-4f)
        // NOW on the right half: moved left of it.
        assertEquals(14f, TideChartSpan.placeLabel(40f, 0f, 100f, 60f, 75f, 6f)!!, 1e-4f)
        // NOW on the left half: moved right of it.
        assertEquals(41f, TideChartSpan.placeLabel(40f, 0f, 100f, 20f, 35f, 6f)!!, 1e-4f)
        // No room either side, or wider than its day.
        assertNull(TideChartSpan.placeLabel(40f, 0f, 100f, 45f, 60f, 6f))
        assertNull(TideChartSpan.placeLabel(120f, 0f, 100f, null, null, 6f))
    }

    @Test
    fun `the date row shows the days' range`() {
        val now = at("2026-12-17T14:20")
        fun label(offset: Int, days: Int, today: Long = now): String {
            val (from, to) = TideChartSpan.window(today, offset, days, sydney)
            return TideChartSpan.rangeLabel(from, to, today, sydney)
        }
        assertEquals("Thu 17 – Sat 19 Dec", label(0, 3))
        assertEquals("Wed 30 Dec – Sun 3 Jan 2027", label(13, 5))
        assertEquals("Sun 29 Nov – Tue 1 Dec", label(0, 3, at("2026-11-29T08:00")))
        assertEquals("Thu 30 Dec 2027 – Sat 1 Jan 2028", label(378, 3))
        // Over the 25-hour day, still three calendar days.
        assertEquals("Sat 3 – Mon 5 Apr", label(0, 3, at("2027-04-03T08:00")))
    }

    @Test
    fun `the caption says when the tides end`() {
        val now = at("2026-12-17T14:20")
        assertEquals("Tides end Sat 26 Dec 09:30. Save offline for longer.", TideChartSpan.endCaption(at("2026-12-26T09:30"), now, false, sydney))
        assertEquals("Official tides end Thu 31 Dec 23:50.", TideChartSpan.endCaption(at("2026-12-31T23:50"), now, true, sydney))
        assertEquals("Tides end Sat 2 Jan 2027 10:00. Save offline for longer.", TideChartSpan.endCaption(at("2027-01-02T10:00"), now, false, sydney))
    }

    @Test
    fun `a zone chosen for times shown gives that zone's midnights, whatever the phone's`() {
        val phone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("Australia/Sydney"))
            au.opendepth.app.util.DisplayTime.chosen = "Australia/Perth"
            val perth = au.opendepth.app.util.DisplayTime.zoneId
            assertEquals(ZoneId.of("Australia/Perth"), perth)
            // 07:00 in Sydney is 04:00 the same day in Perth.
            val now = at("2026-12-17T07:00")
            val (from, to) = TideChartSpan.window(now, 0, 3, perth)
            assertEquals(at("2026-12-17T00:00", perth) to at("2026-12-20T00:00", perth), from to to)
            assertEquals(at("2026-12-18T00:00", perth), TideChartSpan.startOfDay(now, 1, perth))
            val midnights = TideChartSpan.ticks(from, to, 3, perth).filter { it.midnight }.map { it.timeMillis }
            assertEquals(listOf(at("2026-12-18T00:00", perth), at("2026-12-19T00:00", perth)), midnights)
            // Ticks on Perth's clock hours: noon there, which is 15:00 in Sydney.
            assertTrue(TideChartSpan.ticks(from, to, 3, perth).any { !it.midnight && it.timeMillis == at("2026-12-17T12:00", perth) })
            assertEquals(listOf("Thu 17", "Fri 18", "Sat 19"), TideChartSpan.dayLabels(from, to, 3, perth).map { it.text })
            // UTC: 07:00 in Sydney is still the 16th there.
            au.opendepth.app.util.DisplayTime.chosen = "UTC"
            val utc = au.opendepth.app.util.DisplayTime.zoneId
            assertEquals(at("2026-12-16T00:00", utc), TideChartSpan.startOfDay(now, 0, utc))
            assertEquals("Wed 16 – Fri 18 Dec", TideChartSpan.rangeLabel(TideChartSpan.startOfDay(now, 0, utc), TideChartSpan.startOfDay(now, 3, utc), now, utc))
        } finally {
            TimeZone.setDefault(phone)
            au.opendepth.app.util.DisplayTime.chosen = au.opendepth.app.util.DisplayTime.PHONE
        }
    }
}
