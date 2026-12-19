package au.opendepth.app.tides

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class SunMoonTest {

    private fun utc(text: String) = ZonedDateTime.parse(text).toInstant().toEpochMilli()

    @Test
    fun `Sydney sunrise and sunset at midwinter`() {
        // 21 June 2024: sunrise 07:00, sunset 16:54 AEST (published times).
        val (rise, set) = SunMoon.sunTimes(utc("2024-06-21T02:00:00Z"), -33.87, 151.21)!!
        assertEquals(utc("2024-06-20T21:00:00Z").toDouble(), rise.toDouble(), 3 * 60_000.0)
        assertEquals(utc("2024-06-21T06:54:00Z").toDouble(), set.toDouble(), 3 * 60_000.0)
    }

    @Test
    fun `a day's sunrise and sunset are its own, in time order`() {
        val sydney = ZoneId.of("Australia/Sydney")
        val clock = { t: Long -> java.time.format.DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneId.of("UTC")).format(java.time.Instant.ofEpochMilli(t)) }
        // Sydney's own day, 17 Dec 2026: sunrise then sunset.
        val local = java.time.LocalDate.of(2026, 12, 17)
        val own = SunMoon.sunEvents(local.atStartOfDay(sydney).toInstant().toEpochMilli(), local.plusDays(1).atStartOfDay(sydney).toInstant().toEpochMilli(), -33.87, 151.21)
        assertEquals(listOf(true, false), own.map { it.second })
        // The same place on UTC's 17 Dec: the evening sunrise (Thu morning there) comes after the morning sunset.
        val from = utc("2026-12-17T00:00:00Z")
        val events = SunMoon.sunEvents(from, from + 86_400_000L, -33.87, 151.21)
        assertEquals(listOf(false, true), events.map { it.second })
        assertTrue(events.all { it.first in from until from + 86_400_000L })
        val text = SunMoon.sunText(events, clock)
        assertTrue(text, text.startsWith("Sunset 0") && text.contains(" · Sunrise 18:"))
        // Polar night: none, and no words.
        assertEquals("", SunMoon.sunText(SunMoon.sunEvents(utc("2024-12-21T00:00:00Z"), utc("2024-12-22T00:00:00Z"), 78.2, 15.6), clock))
    }

    @Test
    fun `no sunrise in polar night`() {
        assertNull(SunMoon.sunTimes(utc("2024-12-21T12:00:00Z"), 78.2, 15.6))
    }

    @Test
    fun `moon phases match known dates`() {
        assertEquals("Full moon", SunMoon.phaseName(utc("2024-06-22T01:08:00Z")))
        assertEquals("New moon", SunMoon.phaseName(utc("2024-07-05T22:57:00Z")))
        assertEquals("First quarter", SunMoon.phaseName(utc("2024-07-13T22:49:00Z")))
        assertEquals("spring tides", SunMoon.springOrNeap(utc("2024-06-23T12:00:00Z")))
        assertEquals("neap tides", SunMoon.springOrNeap(utc("2024-07-15T12:00:00Z")))
    }

    @Test
    fun `save periods end at the end of the day`() {
        val now = ZonedDateTime.of(2026, 10, 27, 15, 30, 0, 0, ZoneId.of("Australia/Brisbane"))
        assertEquals(ZonedDateTime.of(2026, 11, 3, 23, 59, 59, 0, now.zone), SavePeriod.WEEK.endFrom(now))
        assertEquals(ZonedDateTime.of(2028, 10, 27, 23, 59, 59, 0, now.zone), SavePeriod.TWO_YEARS.endFrom(now))
    }
}
