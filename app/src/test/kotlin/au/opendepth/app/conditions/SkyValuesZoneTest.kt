package au.opendepth.app.conditions

import au.opendepth.app.util.DisplayTime
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** The values box's Sun and Moon lines: the whole day in the zone shown, and in time order. */
class SkyValuesZoneTest {
    private val lat = -33.86
    private val lng = 151.21

    @After
    fun restore() {
        DisplayTime.chosen = DisplayTime.PHONE
    }

    private fun hhmm(t: Long) = DisplayTime.format("HH:mm", t, Locale.getDefault())

    @Test
    fun `a day of 23 or 25 hours has all its moon times`() {
        DisplayTime.chosen = "Australia/Sydney"
        val zone = ZoneId.of("Australia/Sydney")
        var longer = 0
        // The days clocks change in Sydney, ten years of them.
        for (year in 2026..2035) {
            for (date in listOf(LocalDate.of(year, 4, 1), LocalDate.of(year, 10, 1))) {
                // The first Sunday of the month.
                val day = (0..6).map { date.plusDays(it.toLong()) }.first { it.dayOfWeek == java.time.DayOfWeek.SUNDAY }
                val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
                val full = Astro.day(start, lat, lng, end - start)
                val moon = ConditionsFeature.skyValues(lat, lng, start + 3_600_000L * 12)[1].text
                val expected = buildList {
                    if (full.majors.isNotEmpty()) add("major " + full.majors.joinToString(", ") { hhmm(it) })
                    if (full.minors.isNotEmpty()) add("minor " + full.minors.joinToString(", ") { hhmm(it) })
                }
                expected.forEach { assertTrue("$day: $moon", moon.contains(it)) }
                val day24 = Astro.day(start, lat, lng)
                if (day24.majors.size + day24.minors.size != full.majors.size + full.minors.size) longer++
            }
        }
        // At least one of them has a moon time the 24-hour day would have missed or taken from the next day.
        assertTrue(longer > 0)
    }

    @Test
    fun `the sun line reads in time order in a zone far from the place`() {
        DisplayTime.chosen = DisplayTime.UTC
        val noon = LocalDate.of(2026, 12, 17).atStartOfDay(ZoneId.of("UTC")).toInstant().toEpochMilli() + 12 * 3_600_000L
        val sun = ConditionsFeature.skyValues(lat, lng, noon)[0]
        // Sydney's evening sunset falls in UTC's morning, its next sunrise in UTC's evening.
        assertTrue(sun.text, sun.text.startsWith("sets 0"))
        assertTrue(sun.text, sun.text.contains(" · rises 18:") || sun.text.contains(" · rises 19:"))
        // In Sydney's own zone: up, then down.
        DisplayTime.chosen = "Australia/Sydney"
        val local = ConditionsFeature.skyValues(lat, lng, noon)[0]
        assertTrue(local.text, Regex("^0\\d:\\d\\d – (19|20):\\d\\d").containsMatchIn(local.text))
    }
}
