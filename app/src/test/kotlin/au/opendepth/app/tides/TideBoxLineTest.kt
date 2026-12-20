package au.opendepth.app.tides

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.ZoneId
import java.time.ZonedDateTime

/** The values box's Tide line at the time on the time bar. */
class TideBoxLineTest {
    private val sydney = ZoneId.of("Australia/Sydney")
    private fun at(day: Int, hour: Int, minute: Int = 0) = ZonedDateTime.of(2026, 12, day, hour, minute, 0, 0, sydney).toInstant().toEpochMilli()

    @Test
    fun `the line reads the height, the trend and the next high or low`() {
        val high = TideExtreme(at(16, 14, 56), 1.8, isHigh = true)
        val line = TideBoxLine.line("1.26 m", 0.3, high, "14:56", "Sydney Heads")
        assertEquals("Tide 1.26 m rising · high 14:56", line.text)
        assertEquals("Tide at Sydney Heads 1.26 m, rising · high 14:56", line.spoken)
        val low = TideExtreme(at(16, 21, 5), 0.3, isHigh = false)
        assertEquals("Tide 1.70 m falling · low 21:05", TideBoxLine.line("1.70 m", -0.25, low, "21:05", null).text)
        assertEquals("Tide 1.80 m turning", TideBoxLine.line("1.80 m", 0.01, null, null, "").text)
        assertEquals("Tide 4.1 ft", TideBoxLine.line("4.1 ft", null, null, null, null).text)
    }

    @Test
    fun `the line is read off the curve at the time picked`() {
        // A tide rising from 0.4 m at 08:00 to 1.6 m at 14:00, falling to 0.4 m at 20:00.
        val times = longArrayOf(at(16, 8), at(16, 11), at(16, 14), at(16, 17), at(16, 20))
        val curve = TideCurve(times, doubleArrayOf(0.4, 1.0, 1.6, 1.0, 0.4))
        fun lineAt(t: Long): String {
            val next = curve.nextExtremes(t, 1).firstOrNull()
            return TideBoxLine.line(String.format(java.util.Locale.US, "%.1f m", curve.heightAt(t)!!), curve.rateMPerHour(t), next, next?.let { "next" }, null).text
        }
        assertTrue(lineAt(at(16, 11)), lineAt(at(16, 11)).startsWith("Tide 1.0 m rising · high"))
        assertTrue(lineAt(at(16, 17)), lineAt(at(16, 17)).startsWith("Tide 1.0 m falling"))
    }

    @Test
    fun `the box line is for show only and needs the tides' credit on the chart`() {
        val source = File("src/main/kotlin/au/opendepth/app/tides/TideFeature.kt").readText().replace("\r\n", "\n")
        val start = source.indexOf("fun boxLine(")
        assertTrue(start >= 0)
        val body = source.substring(start, source.indexOf("\n    }\n", start))
        assertTrue("needs the credit on the chart", "credits().isEmpty()" in body)
        assertFalse("never the clock's tide added to depths", "tideNow" in body)
        // The tide added to depths still keeps to the clock.
        val now = source.substring(source.indexOf("fun tideNow("), source.indexOf("fun tideNear("))
        assertTrue("System.currentTimeMillis()" in now)
        assertFalse("displayTime" in now)
    }
}
