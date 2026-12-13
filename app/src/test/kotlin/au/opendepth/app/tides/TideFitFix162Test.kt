package au.opendepth.app.tides

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * A short tide history (two months) can't tell the seasonal constituents (SA, a year; SSA, half
 * a year) from the mean level. Fitted anyway they swung by tens of metres, and so did the tides
 * saved offline and the lowest tide worked out from them.
 */
class TideFitFix162Test {

    private val hour = 3_600_000L

    /** 2024-01-01 UTC: a real date, so the nodal cycle is where it really is. */
    private val start = 1_704_067_200_000L

    /** Longitude of the moon's node, radians (Meeus). */
    private fun node(t: Long): Double {
        val centuries = (t / 86_400_000.0 + 2440587.5 - 2451545.0) / 36525.0
        return Math.toRadians(125.0445479 - 1934.1362891 * centuries)
    }

    /** M2 1.2 m, S2 0.4 m, K1 0.35 m, O1 0.2 m, mean 0.05 m, lunar ones following the nodal cycle. */
    private fun truth(t: Long): Double {
        val h = (t - start) / 3_600_000.0
        val n = node(t)
        fun c(speed: Double, amp: Double, phaseDeg: Double, f: Double = 1.0, uDeg: Double = 0.0) =
            f * amp * cos(Math.toRadians(speed * h - phaseDeg + uDeg))
        return 0.05 +
            c(28.9841042, 1.2, 40.0, 1.0004 - 0.0373 * cos(n), -2.14 * sin(n)) +
            c(30.0, 0.4, 75.0) +
            c(15.0410686, 0.35, 200.0, 1.0060 + 0.1150 * cos(n), -8.86 * sin(n)) +
            c(13.9430356, 0.2, 10.0, 1.0089 + 0.1871 * cos(n), 10.80 * sin(n))
    }

    /** The same tide as harmonics, for its true lowest tide. */
    private fun exact(): TideHarmonics {
        val n = TideHarmonics.CONSTITUENTS.size
        val cosines = DoubleArray(n)
        val sines = DoubleArray(n)
        fun set(name: String, amp: Double, phaseDeg: Double) {
            val i = TideHarmonics.CONSTITUENTS.indexOfFirst { it.name == name }
            cosines[i] = amp * cos(Math.toRadians(phaseDeg))
            sines[i] = amp * sin(Math.toRadians(phaseDeg))
        }
        set("M2", 1.2, 40.0); set("S2", 0.4, 75.0); set("K1", 0.35, 200.0); set("O1", 0.2, 10.0)
        return TideHarmonics(0.05, cosines, sines, epochMillis = start)
    }

    /** Weather on top of the tide, as a model's sea level has: surges over days and weeks. */
    private fun weather(i: Int): Double {
        val h = i.toDouble()
        return 0.15 * sin(2 * PI * h / (9.3 * 24)) + 0.1 * sin(2 * PI * h / (23.7 * 24) + 1.0) + 0.02 * sin(i * 1.7)
    }

    private fun twoMonths(): Pair<LongArray, TideHarmonics> {
        val times = LongArray(24 * 60) { start + it * hour }
        return times to TideHarmonics.fit(times, DoubleArray(times.size) { truth(times[it]) + weather(it) })
    }

    @Test
    fun `two months of tides leave out the seasonal constituents and still predict two years on`() {
        val (times, fit) = twoMonths()
        assertEquals(0.0, fit.amplitude("SA"), 0.0)
        assertEquals(0.0, fit.amplitude("SSA"), 0.0)
        assertEquals(0.05, fit.mean, 0.05)
        // Fitted with SA and SSA, this was off by about 2 m (SA came out near 30 m).
        val from = times.last() + 24L * 365 * 2 * hour
        val predicted = fit.heights(from, 24 * 30)
        var worst = 0.0
        for (k in predicted.indices) worst = maxOf(worst, abs(predicted[k] - truth(from + k * hour)))
        assertTrue("worst error $worst", worst < 0.3)
    }

    @Test
    fun `two months of tides give a believable lowest tide`() {
        val (_, fit) = twoMonths()
        val truthLat = exact().lowestAstronomical(start)
        val fitLat = fit.lowestAstronomical(start)
        assertEquals(truthLat, fitLat, 0.3)
        assertTrue(validChartDatum(-fitLat))
    }

    @Test
    fun `a year of tides still fits the seasonal ones`() {
        val times = LongArray(24 * 365) { start + it * hour }
        val sa = 0.15
        val heights = DoubleArray(times.size) { truth(times[it]) + sa * cos(Math.toRadians(0.0410686 * it - 30.0)) }
        val fit = TideHarmonics.fit(times, heights)
        assertEquals(sa, fit.amplitude("SA"), 0.02)
    }

    @Test
    fun `two months at each end of a year count as four months, not a year`() {
        // A year with its middle missing: the span is a year, but SA is seen at the same few phases twice.
        val hours = (0 until 24 * 60) + (24 * 305 until 24 * 365)
        val times = LongArray(hours.size) { start + hours[it] * hour }
        val fit = TideHarmonics.fit(times, DoubleArray(times.size) { truth(times[it]) + weather(hours[it]) })
        assertEquals(0.0, fit.amplitude("SA"), 0.0)
        assertEquals(0.0, fit.amplitude("SSA"), 0.0)
        assertEquals(exact().lowestAstronomical(start), fit.lowestAstronomical(start), 0.3)
    }

    @Test
    fun `only the seasonal constituents need more than two months`() {
        val unresolved = TideHarmonics.CONSTITUENTS.filterNot { TideHarmonics.resolvable(it, 24.0 * 60) }.map { it.name }
        assertEquals(setOf("SA", "SSA"), unresolved.toSet())
        // A year download a few weeks short still fits them all.
        assertTrue(TideHarmonics.CONSTITUENTS.all { TideHarmonics.resolvable(it, 24.0 * 330) })
        // Half a year: SSA, not SA.
        val ssa = TideHarmonics.CONSTITUENTS.first { it.name == "SSA" }
        val sa = TideHarmonics.CONSTITUENTS.first { it.name == "SA" }
        assertTrue(TideHarmonics.resolvable(ssa, 24.0 * 183))
        assertFalse(TideHarmonics.resolvable(sa, 24.0 * 183))
    }

    @Test
    fun `a worked-out lowest tide no sea has is taken as unknown`() {
        val curve = TideCurve(LongArray(48) { it * hour }, DoubleArray(48) { 0.5 })
        fun forecast(lowest: Double) = TideForecast(-21.1, 149.25, -21.1, 149.25, 0L, curve, lowestTideM = lowest)
        val chartDatumSurvey = TideSettings(datum = TideDatum.CHART_DATUM)
        // 50 m below mean sea level would read 50 m more water than charted.
        assertNull(chartDatumSurvey.chartDatumBelowMsl(forecast(-50.0)))
        assertNull(chartDatumSurvey.heightAboveDatum(forecast(-50.0), 0))
        assertNull(chartDatumSurvey.chartDatumBelowMsl(forecast(Double.NaN)))
        // A real one is used as before.
        assertEquals(3.5, chartDatumSurvey.chartDatumBelowMsl(forecast(-3.5))!!, 1e-9)
        assertEquals(0.5 + 3.5, chartDatumSurvey.heightAboveDatum(forecast(-3.5), 0)!!, 1e-9)
    }
}
