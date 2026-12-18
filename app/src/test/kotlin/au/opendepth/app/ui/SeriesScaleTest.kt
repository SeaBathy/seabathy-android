package au.opendepth.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeriesScaleTest {

    private val hour = 3_600_000L
    private val t0 = 1_798_761_600_000L
    private val hours = LongArray(6) { t0 + it * hour }

    @Test
    fun `scales have round steps`() {
        assertEquals(SeriesScale.Scale(0.0, 1.5, 0.5), SeriesScale.nice(0.0, 1.4))
        assertEquals(SeriesScale.Scale(10.0, 35.0, 5.0), SeriesScale.nice(12.0, 31.0))
        assertEquals(SeriesScale.Scale(-1.0, 1.0, 0.5), SeriesScale.nice(-0.8, 0.9))
        // Never more than five steps, and always covering the values.
        for ((lo, hi) in listOf(0.03 to 0.41, 18.2 to 26.9, 0.0 to 61.0, -2.3 to 4.1, 1.04 to 1.06)) {
            val s = SeriesScale.nice(lo, hi)
            assertTrue("$lo..$hi: $s", s.min <= lo && s.max >= hi)
            assertTrue("$lo..$hi: $s", (s.max - s.min) / s.step <= SeriesScale.MAX_STEPS + 1e-9)
        }
    }

    @Test
    fun `a flat series still gets a scale`() {
        val warm = SeriesScale.nice(20.0, 20.0)
        assertTrue(warm.max > warm.min)
        assertTrue(warm.min <= 20.0 && warm.max >= 20.0)
        // Calm: from 0 up, not below.
        val calm = SeriesScale.nice(0.0, 0.0)
        assertEquals(0.0, calm.min, 0.0)
        assertTrue(calm.max > 0)
        val small = SeriesScale.nice(0.2, 0.2)
        assertTrue(small.min >= 0.0 && small.max > small.min)
    }

    @Test
    fun `the scale is of the values in the window and the points either side`() {
        val values = doubleArrayOf(100.0, 100.0, 3.0, 4.0, 5.0, 100.0)
        val from = t0 + 2 * hour + hour / 2
        val to = t0 + 3 * hour + hour / 2
        val s = SeriesScale.of(hours, from, to, values)!!
        // 3.0 and 5.0 are the points either side: the line runs to them.
        assertTrue(s.min <= 3.0 && s.max >= 5.0 && s.max < 100.0)
        // A second series (the gusts) widens it.
        val gusts = doubleArrayOf(0.0, 0.0, 9.0, 0.0, 0.0, 0.0)
        assertTrue(SeriesScale.of(hours, from, to, values, gusts)!!.max >= 9.0)
        // A point exactly at the window's start needs none before it.
        assertTrue(SeriesScale.of(hours, t0 + 2 * hour, t0 + 3 * hour, values)!!.max < 100.0)
        assertNull(SeriesScale.of(hours, t0, t0 + 5 * hour, DoubleArray(6) { Double.NaN }))
        assertNull(SeriesScale.of(hours, t0, t0 + 5 * hour, null))
    }

    @Test
    fun `now splits the past from the forecast`() {
        // Between two hours.
        assertEquals(SeriesScale.Split(2, 3), SeriesScale.splitAtNow(hours, t0 + 2 * hour + hour / 2))
        // On an hour: that point ends one and starts the other.
        assertEquals(SeriesScale.Split(3, 3), SeriesScale.splitAtNow(hours, t0 + 3 * hour))
        // Before and after all of them.
        assertEquals(SeriesScale.Split(-1, 0), SeriesScale.splitAtNow(hours, t0 - hour))
        assertEquals(SeriesScale.Split(5, 6), SeriesScale.splitAtNow(hours, t0 + 9 * hour))
        assertEquals(SeriesScale.Split(-1, 0), SeriesScale.splitAtNow(LongArray(0), t0))
    }

    @Test
    fun `values between points are blended, not across gaps`() {
        val values = doubleArrayOf(1.0, 2.0, Double.NaN, 4.0, 5.0, 6.0)
        assertEquals(1.5, SeriesScale.valueAt(hours, values, t0 + hour / 2), 1e-9)
        assertEquals(2.0, SeriesScale.valueAt(hours, values, t0 + hour), 1e-9)
        assertTrue(SeriesScale.valueAt(hours, values, t0 + hour + hour / 2).isNaN())
        assertTrue(SeriesScale.valueAt(hours, values, t0 + 2 * hour).isNaN())
        assertEquals(4.25, SeriesScale.valueAt(hours, values, t0 + 3 * hour + hour / 4), 1e-9)
        assertEquals(6.0, SeriesScale.valueAt(hours, values, t0 + 5 * hour), 1e-9)
        assertTrue(SeriesScale.valueAt(hours, values, t0 - 1).isNaN())
        assertTrue(SeriesScale.valueAt(hours, values, t0 + 5 * hour + 1).isNaN())
    }

    @Test
    fun `labels have the decimals the step needs`() {
        assertEquals("0.5", SeriesScale.label(0.5, 0.5))
        assertEquals("1.0", SeriesScale.label(1.0, 0.5))
        assertEquals("25", SeriesScale.label(25.0, 5.0))
        assertEquals("19.75", SeriesScale.label(19.75, 0.25))
        assertEquals("1.045", SeriesScale.label(1.045, 0.005))
        assertEquals("0", SeriesScale.label(-0.0, 1.0))
        assertEquals("0.0", SeriesScale.label(-0.00001, 0.5))
        assertEquals("-1.5", SeriesScale.label(-1.5, 0.5))
    }

    @Test
    fun `direction arrows every three hours on the clock, also where the zone is a half hour off UTC`() {
        // t0 is midnight UTC: a day of hourly points.
        val day = LongArray(25) { t0 + it * hour }
        val dirs = DoubleArray(25) { 90.0 }
        val every3 = 3 * hour
        // Brisbane (UTC+10): 00:00, 03:00 ... on its clock are 14:00, 17:00 ... UTC, so points 2, 5, 8 ...
        val brisbane = SeriesScale.arrowPlaces(day, dirs, day.first(), day.last(), every3, java.time.ZoneId.of("Australia/Brisbane"))
        assertEquals(listOf(2, 5, 8, 11, 14, 17, 20, 23), brisbane)
        // Darwin (UTC+9:30): the hours fall at :30 on its clock; still one arrow every three hours.
        val darwin = SeriesScale.arrowPlaces(day, dirs, day.first(), day.last(), every3, java.time.ZoneId.of("Australia/Darwin"))
        assertEquals(listOf(0, 3, 6, 9, 12, 15, 18, 21, 24), darwin)
        // None where the direction isn't known, or outside the window.
        dirs[2] = Double.NaN
        assertEquals(listOf(5, 8), SeriesScale.arrowPlaces(day, dirs, day.first(), t0 + 9 * hour, every3, java.time.ZoneId.of("Australia/Brisbane")))
    }

    @Test
    fun `the finger's time goes in quarter hours`() {
        val q = 15 * 60_000L
        assertEquals(t0, SeriesScale.snap(t0 + 7 * 60_000L, q))
        assertEquals(t0 + q, SeriesScale.snap(t0 + 8 * 60_000L, q))
    }
}
