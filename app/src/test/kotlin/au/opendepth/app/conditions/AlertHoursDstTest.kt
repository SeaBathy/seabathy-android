package au.opendepth.app.conditions

import au.opendepth.app.util.DisplayTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test
    fun `set hours follow the zone times are shown in, quiet hours stay on the phone's clock`() {
        val phone = TimeZone.getDefault()
        try {
            TimeZone.setDefault(zone)
            DisplayTime.chosen = "Australia/Perth"
            val perth = ZoneId.of("Australia/Perth")
            val day = LocalDate.of(2026, 12, 19)
            val midnight = day.atStartOfDay(perth).toInstant().toEpochMilli()
            val times = LongArray(30) { midnight + it * hour }
            val rules = AlertRules(daysAhead = 0, minHours = 2, fromHour = 6, toHour = 18)
            // No zone given: days and set hours are in the zone times are shown in.
            val w = ConditionsAlerts.findWindows(times, { 5.0 }, { 0.5 }, rules, midnight, lat, lng).single()
            assertEquals(midnight, w.day)
            assertEquals(ZonedDateTime.of(day, LocalTime.of(6, 0), perth).toInstant().toEpochMilli(), w.from)
            assertEquals(ZonedDateTime.of(day, LocalTime.of(18, 0), perth).toInstant().toEpochMilli(), w.to)
            assertTrue(ConditionsAlerts.line(w), ConditionsAlerts.line(w).contains("06:00–18:00"))
            // 19:30 in Perth is 22:30 on the phone (Sydney): quiet, though not on Perth's clock.
            assertTrue(ConditionsAlerts.quietHours(ZonedDateTime.of(day, LocalTime.of(19, 30), perth).toInstant().toEpochMilli()))
            // 06:30 in Perth is 09:30 on the phone: not quiet, though it would be on Perth's clock.
            assertFalse(ConditionsAlerts.quietHours(ZonedDateTime.of(day, LocalTime.of(6, 30), perth).toInstant().toEpochMilli()))
        } finally {
            TimeZone.setDefault(phone)
            DisplayTime.chosen = DisplayTime.PHONE
        }
    }

    @Test
    fun `a day in a zone far from the place's still finds its daylight`() {
        // In UTC, Sydney's summer day starts at 11 am there: sunset comes before sunrise in it.
        val utc = TimeZone.getTimeZone("UTC")
        val midnight = LocalDate.of(2026, 12, 19).atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli()
        val times = LongArray(30) { midnight + it * hour }
        val w = ConditionsAlerts.findWindows(times, { 5.0 }, { 0.5 }, AlertRules(daysAhead = 0, minHours = 2), midnight, lat, lng, utc).single()
        // The longer light, from the day's start to about sunset (about 09:00 UTC, 8 pm in Sydney).
        assertEquals(midnight, w.from)
        assertTrue("${(w.to - midnight) / hour} h", w.to - midnight in 9 * hour..10 * hour)
        // Sydney's own day is as it was: sunrise to sunset.
        val local = LocalDate.of(2026, 12, 19).atStartOfDay(zoneId).toInstant().toEpochMilli()
        val sydneyDay = ConditionsAlerts.findWindows(LongArray(30) { local + it * hour }, { 5.0 }, { 0.5 }, AlertRules(daysAhead = 0, minHours = 2), local, lat, lng, zone).single()
        assertEquals(at(LocalDate.of(2026, 12, 19), 6), sydneyDay.from)
        assertTrue(sydneyDay.to in at(LocalDate.of(2026, 12, 19), 20)..at(LocalDate.of(2026, 12, 19), 21))
    }
}
