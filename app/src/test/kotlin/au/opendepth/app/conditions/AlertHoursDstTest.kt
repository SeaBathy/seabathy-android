package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone

/** The alert's set hours are clock hours, on the days clocks change too. */
class AlertHoursDstTest {
    private val zoneId = ZoneId.of("Australia/Sydney")
    private val zone = TimeZone.getTimeZone("Australia/Sydney")
    private val hour = 3_600_000L
    private val lat = -33.86
    private val lng = 151.21

    private fun at(date: LocalDate, h: Int): Long = ZonedDateTime.of(date, LocalTime.of(h, 0), zoneId).toInstant().toEpochMilli()

    /** The good stretch on [date], calm all day, inside [fromHour] to [toHour]. */
    private fun window(date: LocalDate, fromHour: Int, toHour: Int): GoodWindow {
        val midnight = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val times = LongArray(30) { midnight + it * hour }
        val rules = AlertRules(daysAhead = 0, minHours = 2, fromHour = fromHour, toHour = toHour)
        return ConditionsAlerts.findWindows(times, { 5.0 }, { 0.5 }, rules, midnight, lat, lng, zone).single()
    }

    @Test
    fun `the day clocks go forward`() {
        val day = LocalDate.of(2026, 10, 4)
        val w = window(day, 6, 18)
        assertEquals(at(day, 6), w.from)
        assertEquals(at(day, 18), w.to)
    }

    @Test
    fun `the day clocks go back`() {
        val day = LocalDate.of(2027, 4, 4)
        val w = window(day, 6, 18)
        assertEquals(at(day, 6), w.from)
        assertEquals(at(day, 18), w.to)
        // Until midnight keeps the last hour of the 25-hour day.
        assertEquals(day.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli(), window(day, 6, 24).to)
    }
}
