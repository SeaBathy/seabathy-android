package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** The time bar: its range, hour snapping, ends, wrap, speeds and marks. */
class TimeLineTest {
    private val hour = 3_600_000L
    private val sydney = ZoneId.of("Australia/Sydney")
    /** 14:00 on 15 December 2026 in Sydney. */
    private val now = ZonedDateTime.of(2026, 12, 15, 14, 0, 0, 0, sydney).toInstant().toEpochMilli()

    /** A forecast downloaded [hoursAgo] hours ago with [past] hours before then and [ahead] after now. */
    private fun hours(past: Int, ahead: Int, hoursAgo: Int = 0): LongArray {
        val first = now - (hoursAgo + past) * hour
        val count = ((now + ahead * hour - first) / hour).toInt() + 1
        return LongArray(count) { first + it * hour }
    }

    @Test
    fun `the bar runs from 48 hours ago to the forecast's end`() {
        // Downloaded 6 hours ago with 48 hours before then: the 6 oldest are left off.
        val line = TimeLine(hours(48, 100, hoursAgo = 6), now, null)
        assertEquals(now - 48 * hour, line.startMillis)
        assertEquals(now + 100 * hour, line.endMillis)
        assertEquals(149, line.times.size)
        // An area saved before the hindcast (3 hours back): it starts where its hours start.
        val old = TimeLine(hours(3, 100), now, null)
        assertEquals(now - 3 * hour, old.startMillis)
        // Mid-hour, the 48 hours count from the start of this hour.
        assertEquals(now - 48 * hour, TimeLine(hours(60, 10), now + 20 * 60_000L, null).startMillis)
    }

    @Test
    fun `live follows the clock`() {
        val times = hours(48, 100)
        val line = TimeLine(times, now, null)
        assertTrue(line.live)
        assertEquals(TimeLine.Phase.NOW, line.phase)
        assertEquals(48, line.index)
        assertEquals(now, line.shownMillis)
        // Three hours on, the same bar's thumb is three places on.
        val later = TimeLine(times, now + 3 * hour, null)
        assertEquals(48, later.index)
        assertEquals(now + 3 * hour, later.shownMillis)
        assertEquals(later.nowIndex, later.index)
    }

    @Test
    fun `a time between hours snaps to the nearest`() {
        val line = TimeLine(hours(48, 100), now, null)
        assertEquals(48, line.indexOf(now + 20 * 60_000L))
        assertEquals(49, line.indexOf(now + 40 * 60_000L))
        assertEquals(47, line.indexOf(now - 40 * 60_000L))
        // Past the end: the last.
        assertEquals(line.times.size - 1, line.indexOf(now + 500 * hour))
        // Before the start: the first.
        assertEquals(0, line.indexOf(now - 500 * hour))
    }

    @Test
    fun `stepping stops at the ends`() {
        val times = hours(48, 10)
        val first = TimeLine(times, now, times.first())
        assertEquals(times.first(), first.step(-1))
        assertEquals(times[1], first.step(1))
        val last = TimeLine(times, now, times.last())
        assertEquals(times.last(), last.step(1))
        assertEquals(times[times.size - 2], last.step(-1))
        assertNull(TimeLine(LongArray(0), now, null).step(1))
    }

    @Test
    fun `playing past the end goes back to now, not to the start`() {
        val times = hours(48, 10)
        val last = TimeLine(times, now, times.last())
        assertEquals(now, last.step(1, wrap = true))
        // At 4x, two places a step: one short of the end wraps too.
        val nearEnd = TimeLine(times, now, times[times.size - 2], speed = 4)
        assertEquals(now, nearEnd.playStep())
        assertEquals(times.last(), TimeLine(times, now, times[times.size - 3], speed = 4).playStep())
    }

    @Test
    fun `speeds go 1x 2x 4x and round, never more than about 3 pictures a second`() {
        assertEquals(2, TimeLine.nextSpeed(1))
        assertEquals(4, TimeLine.nextSpeed(2))
        assertEquals(1, TimeLine.nextSpeed(4))
        assertEquals(1, TimeLine.speedOf(3))
        assertEquals(650L, TimeLine.delayMillis(1))
        assertEquals(325L, TimeLine.delayMillis(2))
        assertEquals(325L, TimeLine.delayMillis(4))
        assertEquals(1, TimeLine.stepsPerTick(1))
        assertEquals(1, TimeLine.stepsPerTick(2))
        assertEquals(2, TimeLine.stepsPerTick(4))
        for (s in TimeLine.SPEEDS) assertTrue(1000.0 / TimeLine.delayMillis(s) <= 3.1)
        // Hours a second: 1x about 1.5, 2x about 3, 4x about 6.
        val perSecond = TimeLine.SPEEDS.map { TimeLine.stepsPerTick(it) * 1000.0 / TimeLine.delayMillis(it) }
        assertTrue(perSecond[0] < perSecond[1] && perSecond[1] < perSecond[2])
        // A speed saved by mistake plays at 1x.
        assertEquals(1, TimeLine(hours(3, 3), now, null, speed = 7).speed)
    }

    @Test
    fun `phase says now, hindcast or forecast`() {
        val times = hours(48, 10)
        assertEquals(TimeLine.Phase.HINDCAST, TimeLine(times, now, now - 5 * hour).phase)
        assertEquals(TimeLine.Phase.FORECAST, TimeLine(times, now, now + 5 * hour).phase)
        assertEquals(TimeLine.Phase.NOW, TimeLine(times, now + 10 * 60_000L, now).phase)
    }

    @Test
    fun `marks show the hindcast's start, now, midnights, the forecast's end`() {
        val times = hours(48, 30)
        val marks = TimeLine(times, now, null).marks(sydney, locale = Locale.US)
        assertEquals(now - 48 * hour, marks.single { it.kind == TimeLine.MarkKind.HINDCAST_START }.millis)
        assertEquals(now, marks.single { it.kind == TimeLine.MarkKind.NOW }.millis)
        assertEquals(times.last(), marks.single { it.kind == TimeLine.MarkKind.FORECAST_END }.millis)
        val midnights = marks.filter { it.kind == TimeLine.MarkKind.MIDNIGHT }
        // Sunday 13 Dec 14:00 to Wednesday 16 Dec 20:00: midnights starting the 14th, 15th and 16th.
        assertEquals(listOf("Mon", "Tue", "Wed"), midnights.map { it.label })
        assertEquals(ZonedDateTime.of(2026, 12, 14, 0, 0, 0, 0, sydney).toInstant().toEpochMilli(), midnights.first().millis)
        // No hindcast on a bar that starts now.
        assertTrue(TimeLine(hours(0, 30), now, null).marks(sydney).none { it.kind == TimeLine.MarkKind.HINDCAST_START })
    }

    @Test
    fun `midnights fall at midnight either side of the clocks going forward in Sydney`() {
        // Clocks went forward at 2 am on Sunday 4 October 2026: that day is 23 hours.
        val noon = ZonedDateTime.of(2026, 10, 4, 12, 0, 0, 0, sydney).toInstant().toEpochMilli()
        val times = LongArray(97) { noon - 48 * hour + it * hour }
        val marks = TimeLine(times, noon, null).marks(sydney, locale = Locale.US).filter { it.kind == TimeLine.MarkKind.MIDNIGHT }
        val expected = (3..6).map { LocalDate.of(2026, 10, it).atStartOfDay(sydney).toInstant().toEpochMilli() }
        assertEquals(expected, marks.map { it.millis })
        assertEquals(listOf("Sat", "Sun", "Mon", "Tue"), marks.map { it.label })
        assertEquals(23 * hour, marks[2].millis - marks[1].millis)
        // Each midnight sits on the bar between two hours, a whole hour where the hours fall on it.
        val line = TimeLine(times, noon, null)
        for (m in marks) assertEquals(line.indexOf(m.millis).toDouble(), line.position(m.millis)!!, 1e-9)
    }

    @Test
    fun `satellite marks fall on their day's midday, only when on the bar`() {
        val times = hours(48, 30)
        val day16 = LocalDate.of(2026, 12, 16).atStartOfDay(sydney).toInstant().toEpochMilli()
        val day10 = LocalDate.of(2026, 12, 10).atStartOfDay(sydney).toInstant().toEpochMilli()
        val marks = TimeLine(times, now, null).marks(
            sydney, mapOf(SatelliteKind.SEA_TEMP to day16, SatelliteKind.CHLOROPHYLL to day10), Locale.US
        ).filter { it.kind == TimeLine.MarkKind.SATELLITE }
        val sst = marks.single()
        assertEquals(SatelliteKind.SEA_TEMP, sst.satellite)
        assertEquals("16 Dec", sst.label)
        assertEquals(day16 + 12 * hour, sst.millis)
    }

    @Test
    fun `positions follow the bar's places, the outlook's 3-hour steps included`() {
        // An hour each for the forecast, then 3-hour steps (the wind outlook).
        val forecast = hours(48, 4)
        val outlook = LongArray(3) { forecast.last() + (it + 1) * 3 * hour }
        val line = TimeLine(forecast + outlook, now, null, forecastEndMillis = forecast.last())
        val end = forecast.size - 1
        assertEquals(end.toDouble(), line.position(forecast.last())!!, 1e-9)
        assertEquals(end + 0.5, line.position(forecast.last() + 90 * 60_000L)!!, 1e-9)
        assertEquals(end + 1.0, line.position(outlook[0])!!, 1e-9)
        assertNull(line.position(outlook.last() + hour))
        // The forecast's end is marked inside the bar.
        assertEquals(forecast.last(), line.marks(sydney).single { it.kind == TimeLine.MarkKind.FORECAST_END }.millis)
        // Stepping in the outlook goes 3 hours a place.
        assertEquals(outlook[1], TimeLine(forecast + outlook, now, outlook[0]).step(1))
        assertFalse(line.times.isEmpty())
    }
}
