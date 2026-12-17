package au.opendepth.app.tides

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos

/**
 * Open-Meteo's sea level is from the global mean sea level: its own long-term mean is above
 * zero round Australia. It is taken off at the source, so heights and the lowest tide are from
 * local mean sea level, and depths surveyed from mean sea level no longer read that much deeper.
 */
class TideModelMeanTest {

    private val hour = TideCurve.HOUR_MS
    private val day = 24 * hour
    private val half = 30 * 60_000L

    // Off Mackay.
    private val lat = -21.10
    private val lng = 149.25

    /** The model's own mean level here, from its zero. */
    private val mean = 0.4

    /** A 1.5 m semidiurnal tide round the model's mean. */
    private fun tide(t: Long, level: Double = mean): Double = level + 1.5 * cos(2 * PI * t / (12.42 * hour))

    /** The model's lowest tide here, from its zero. */
    private val lowestOnModel = mean - 1.9

    /** Ten days of forecast, at half past as read, from the model's zero. */
    private val first = 1_765_000_000_000L - Math.floorMod(1_765_000_000_000L, hour) + half
    private fun raw(level: Double = mean): TideForecast {
        val times = LongArray(240) { first + it * hour }
        return TideForecast(lat, lng, lat, lng, first, TideCurve(times, DoubleArray(times.size) { tide(times[it], level) }))
    }
    private val now = first + day

    private fun lowest(withMean: Boolean = true, atLat: Double = lat) =
        LowestTide(lowestOnModel, atLat, lng, if (withMean) mean else null)

    private fun harmonics(): TideHarmonics {
        val n = TideHarmonics.CONSTITUENTS.size
        val cosines = DoubleArray(n)
        cosines[TideHarmonics.CONSTITUENTS.indexOfFirst { it.name == "M2" }] = 1.5
        return TideHarmonics(mean, cosines, DoubleArray(n), epochMillis = first)
    }

    private fun saved() = SavedTides(harmonics(), now + 60 * day, lat, lng, lat, lng, first, MODEL_TIME_SHIFT_MS)

    @Test
    fun `model heights and the lowest tide are from local mean sea level`() {
        val f = modelTides(raw(), null, lowest(), now)!!
        for (k in 0 until 200 step 7) {
            val t = first + k * hour + 11 * 60_000L
            assertEquals(raw().curve.heightAt(t)!! - mean, f.curve.heightAt(t)!!, 1e-9)
        }
        assertEquals(-1.9, f.lowestTideM!!, 1e-9)
        // The Auto chart datum, as shown in Settings.
        assertEquals(1.9, TideSettings().chartDatumBelowMsl(f)!!, 1e-9)
    }

    @Test
    fun `depths surveyed from mean sea level no longer get the model's mean added`() {
        val f = modelTides(raw(), null, lowest(), now)!!
        val t = first + 30 * hour
        val modelled = raw().curve.heightAt(t)!!
        val msl = TideSettings(datum = TideDatum.MEAN_SEA_LEVEL)
        // Before, the model's height as it came: 0.4 m more water than there is.
        assertEquals(modelled - mean, msl.heightAboveDatum(f, t)!!, 1e-9)
        // A chart-datum survey, and heights shown above chart datum, were right and stay so.
        assertEquals(modelled - lowestOnModel, TideSettings(datum = TideDatum.CHART_DATUM).heightAboveDatum(f, t)!!, 1e-9)
        assertEquals(modelled - lowestOnModel, msl.shownHeight(f, t)!!, 1e-9)
        // A tide-table height on a mean-sea-level survey: less chart datum, now the full 1.9 m.
        assertEquals(0.5 - 1.9, msl.copy(mode = TideMode.MANUAL, manualHeightM = 0.5).heightAboveDatum(f, t)!!, 1e-9)
        // A typed chart datum on a chart-datum survey is added to heights from local mean sea level.
        val typed = TideSettings(datum = TideDatum.CHART_DATUM, chartDatumAuto = false, chartDatumBelowMslM = 2.0)
        assertEquals(modelled - mean + 2.0, typed.heightAboveDatum(f, t)!!, 1e-9)
    }

    @Test
    fun `saved tides joined on are lowered by the same mean`() {
        val f = modelTides(raw(), saved(), lowest(), now)!!
        assertEquals(now + 60 * day, f.savedUntilMillis)
        // Well past the forecast's end and its seam: the saved prediction less the mean.
        val t = first + 20 * day + 7 * 60_000L
        assertEquals(harmonics().heightAt(t) - mean, f.curve.heightAt(t)!!, 0.02)
        assertEquals(-1.9, f.lowestTideM!!, 1e-9)
        // Saved tides alone, no forecast: the same.
        val alone = modelTides(null, saved(), lowest(), now)!!
        assertEquals(harmonics().heightAt(t) - mean, alone.curve.heightAt(t)!!, 0.02)
    }

    @Test
    fun `a lowest tide from an older build takes the mean from saved tides here`() {
        val old = lowest(withMean = false)
        assertFalse(lowestNeedsFit(old, saved(), lat, lng))
        val f = modelTides(raw(), saved(), old, now)!!
        assertEquals(-1.9, f.lowestTideM!!, 1e-9)
        val t = first + 30 * hour
        assertEquals(raw().curve.heightAt(t)!! - mean, f.curve.heightAt(t)!!, 1e-9)
    }

    @Test
    fun `a lowest tide from an older build with nothing to take the mean from is worked out again`() {
        val old = lowest(withMean = false)
        assertTrue(lowestNeedsFit(old, null, lat, lng))
        // Saved tides somewhere else don't count.
        val elsewhere = SavedTides(harmonics(), now + 60 * day, lat + 1.0, lng, lat + 1.0, lng, first, MODEL_TIME_SHIFT_MS)
        assertTrue(lowestNeedsFit(old, elsewhere, lat, lng))
        // Until then the forecast's own mean over its whole days stands in.
        val stopGap = forecastMeanLevel(raw().curve)
        assertEquals(mean, stopGap, 0.05)
        val f = modelTides(raw(), null, old, now)!!
        assertEquals(lowestOnModel - stopGap, f.lowestTideM!!, 1e-9)
        val t = first + 30 * hour
        val modelled = raw().curve.heightAt(t)!!
        assertEquals(modelled - stopGap, f.curve.heightAt(t)!!, 1e-9)
        // A chart-datum survey is right whichever mean is used.
        assertEquals(modelled - lowestOnModel, TideSettings(datum = TideDatum.CHART_DATUM).heightAboveDatum(f, t)!!, 1e-9)
        // Worked out again, with the mean kept: nothing more to do.
        assertFalse(lowestNeedsFit(lowest(), null, lat, lng))
        // None yet, or one from somewhere else: as before.
        assertTrue(lowestNeedsFit(null, saved(), lat, lng))
        assertTrue(lowestNeedsFit(lowest(atLat = lat + 0.5), null, lat, lng))
    }

    @Test
    fun `the stop-gap mean never reads depths deeper than before`() {
        val msl = TideSettings(datum = TideDatum.MEAN_SEA_LEVEL)
        // A week of weather pulling the sea down below the model's zero: nothing is taken off.
        val low = raw(level = -0.2)
        assertEquals(0.0, forecastMeanLevel(low.curve), 0.0)
        val f = modelTides(low, null, null, now)!!
        for (k in 0 until 200 step 5) {
            val t = first + k * hour
            assertEquals(low.curve.heightAt(t)!!, msl.heightAboveDatum(f, t)!!, 1e-9)
        }
        // Above zero: less water than the model's height as it came, never more.
        val f2 = modelTides(raw(), null, null, now)!!
        for (k in 0 until 200 step 5) {
            val t = first + k * hour
            assertTrue(msl.heightAboveDatum(f2, t)!! <= raw().curve.heightAt(t)!!)
        }
        // Less than a whole day: nothing to go on.
        val short = TideCurve(LongArray(12) { first + it * hour }, DoubleArray(12) { 0.6 })
        assertEquals(0.0, forecastMeanLevel(short), 0.0)
        assertEquals(0.0, forecastMeanLevel(null), 0.0)
    }

    @Test
    fun `the lowest tide file keeps the mean, and older ones read without it`() {
        val back = readLowestTide(lowestTideJson(lowest()))
        assertEquals(lowestOnModel, back.metres, 0.0)
        assertEquals(mean, back.mean!!, 0.0)
        assertEquals(lat, back.requestLat, 0.0)
        val older = readLowestTide("""{"lowest":-1.5,"requestLat":-21.1,"requestLng":149.25}""")
        assertEquals(-1.5, older.metres, 0.0)
        assertNull(older.mean)
    }

    @Test
    fun `lowering a curve keeps its times and known highs and lows`() {
        val times = LongArray(5) { it * hour }
        val known = listOf(TideExtreme(2 * hour, 1.0, true))
        val curve = TideCurve(times, DoubleArray(5) { 1.0 }, known).lowered(0.25)
        assertEquals(0.75, curve.heightAt(hour + 1234)!!, 1e-12)
        assertEquals(0.75, curve.extremes(0, 4 * hour).single().heightM, 1e-12)
        assertEquals(4 * hour, curve.endMillis)
    }

    @Test
    fun `without a forecast or saved tides there are none`() {
        assertNull(modelTides(null, null, lowest(), now))
        // Saved tides that have run out are left for the user to renew.
        val ran = SavedTides(harmonics(), now - 1, lat, lng, lat, lng, first, MODEL_TIME_SHIFT_MS)
        assertNull(modelTides(null, ran, lowest(), now))
        assertNull(modelTides(raw(), ran, lowest(), now)!!.savedUntilMillis)
    }
}
