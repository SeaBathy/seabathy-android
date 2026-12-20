package au.opendepth.app.tides

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/** The tide chip follows the sea conditions time bar; the tide added to depths never does. */
class TideChipTimeTest {
    private val perth = ZoneId.of("Australia/Perth")
    private val now = ZonedDateTime.of(2026, 12, 15, 9, 30, 0, 0, perth).toInstant().toEpochMilli()

    @Test
    fun `the chip shows the bar's time when one is picked, else now`() {
        assertEquals(now, TideChipTime.shownAt(null, now))
        val picked = now + 5 * 3_600_000L
        assertEquals(picked, TideChipTime.shownAt(picked, now))
    }

    @Test
    fun `the chip says when, with the day when it's another day`() {
        assertNull(TideChipTime.atText(null, now, perth, Locale.US))
        assertEquals("at 14:00", TideChipTime.atText(ZonedDateTime.of(2026, 12, 15, 14, 0, 0, 0, perth).toInstant().toEpochMilli(), now, perth, Locale.US))
        assertEquals("at Wed 02:00", TideChipTime.atText(ZonedDateTime.of(2026, 12, 16, 2, 0, 0, 0, perth).toInstant().toEpochMilli(), now, perth, Locale.US))
        assertEquals("at Sun 14:00", TideChipTime.atText(ZonedDateTime.of(2026, 12, 13, 14, 0, 0, 0, perth).toInstant().toEpochMilli(), now, perth, Locale.US))
    }

    @Test
    fun `the chip's words say when and in which zone`() {
        // Following the clock, in the phone's zone: as before.
        assertEquals("Tide ▲ 1.2 m • H 14:56", TideChipTime.text("", null, "▲ 1.2 m", "H 14:56", null))
        assertEquals("Manly ▼ 0.4 m • L 09:10", TideChipTime.text("Manly ", null, "▼ 0.4 m", "L 09:10", null))
        assertEquals("Manly Tide —", TideChipTime.text("Manly ", null, null, null, null))
        // Times in another zone: said after them.
        assertEquals("Tide ▲ 1.2 m • H 03:56 UTC", TideChipTime.text("", null, "▲ 1.2 m", "H 03:56", "UTC"))
        assertEquals("Tide at Tue 14:00 ▲ 1.2 m • H 14:56 UTC+8", TideChipTime.text("", "at Tue 14:00", "▲ 1.2 m", "H 14:56", "UTC+8"))
        // A time on the bar the tides don't reach still says when, not just "Tide —".
        assertEquals("Tide at Tue 14:00 —", TideChipTime.text("", "at Tue 14:00", null, null, null))
        assertEquals("Manly Tide at Tue 14:00 — UTC", TideChipTime.text("Manly ", "at Tue 14:00", null, null, "UTC"))
    }

    @Test
    fun `a bar time outside the saved tides says why, not just a dash`() {
        val start = now - 24 * 3_600_000L
        val end = now + 16 * 24 * 3_600_000L
        assertEquals("none saved that far back", TideChipTime.gap(start, end, now - 48 * 3_600_000L))
        assertEquals("none saved that far ahead", TideChipTime.gap(start, end, end + 3_600_000L))
        assertNull(TideChipTime.gap(start, end, now))
        assertEquals("Tide at Fri 14:00 — none saved that far back", TideChipTime.text("", "at Fri 14:00", null, null, null, "none saved that far back"))
        assertEquals("Manly Tide at Fri 14:00 UTC — none saved that far back", TideChipTime.text("Manly ", "at Fri 14:00", null, null, "UTC", "none saved that far back"))
    }

    @Test
    fun `the model's tides reach back over the time bar's 48 hours at any hour`() {
        val url = modelForecastUrl(-34.0, 151.6)
        assertTrue(url, "past_days=$MODEL_PAST_DAYS&" in url)
        // No more calls than the one day back cost before.
        assertEquals(openMeteoCalls(1, 1L + 16), openMeteoCalls(1, MODEL_PAST_DAYS + MODEL_AHEAD_DAYS))
        val hour = 3_600_000L
        val day = 24 * hour
        // The service starts past_days before today's midnight (UTC); the app moves its times on half an hour.
        var t = java.time.Instant.parse("2026-12-20T00:00:00Z").toEpochMilli()
        repeat(48) {
            val first = Math.floorDiv(t, day) * day - MODEL_PAST_DAYS * day + MODEL_TIME_SHIFT_MS
            val barStart = t / hour * hour - au.opendepth.app.conditions.TimeLine.HINDCAST_HOURS * hour
            assertTrue("at ${java.time.Instant.ofEpochMilli(t)}", first <= barStart)
            t += 30 * 60_000L
        }
    }

    /** The body of [name] in TideFeature.kt, from its declaration to the next blank line. */
    private fun body(source: String, name: String): String {
        val start = source.indexOf("fun $name(")
        assertTrue("$name not found", start >= 0)
        val end = source.indexOf("\n\n", start).let { if (it < 0) source.length else it }
        return source.substring(start, end)
    }

    @Test
    fun `the tide added to depths, routes and alarms ignores the bar's time`() {
        val file = listOf("src/main/kotlin/au/opendepth/app/tides/TideFeature.kt", "app/src/main/kotlin/au/opendepth/app/tides/TideFeature.kt")
            .map(::File).first { it.exists() }
        val source = file.readText().replace("\r\n", "\n")
        for (name in listOf("tideNow", "tideShown", "manualTideNotAdded")) {
            val b = body(source, name)
            assertTrue(b, "System.currentTimeMillis()" in b)
            assertFalse(b, "displayTime" in b || "TideChipTime" in b)
        }
        // tideNear (depth readouts, route checks and the shallow alarm) goes through tideNow.
        assertTrue("tideNow()" in body(source, "tideNear"))
        // The chip alone reads the bar's time.
        val uses = Regex("displayTime\\(\\)").findAll(source).count()
        assertEquals(1, uses)
        assertTrue("displayTime()" in body(source, "fillChip"))
    }
}
