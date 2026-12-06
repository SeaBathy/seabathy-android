package au.opendepth.app.tides

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chart datum must be known, and known for here, before a tide is added to depths. */
class TideDatumSafetyTest {
    private val hour = TideCurve.HOUR_MS
    private val curve = TideCurve(LongArray(48) { it * hour }, DoubleArray(48) { 0.5 })

    // Off Mackay.
    private val lat = -21.10
    private val lng = 149.25

    private fun forecast(atLat: Double = lat, atLng: Double = lng, lowest: Double? = null) =
        TideForecast(atLat, atLng, atLat, atLng, 0L, curve, lowestTideM = lowest)

    /** A 0.5 m tide-table height on a mean-sea-level survey, chart datum on Auto (the defaults). */
    private val manualMsl = TideSettings(mode = TideMode.MANUAL, datum = TideDatum.MEAN_SEA_LEVEL, manualHeightM = 0.5)

    @Test
    fun `a manual tide on a mean-sea-level survey adds nothing while chart datum is unknown`() {
        // Never the whole tide-table height: that would read about 3.5 m too much water at Mackay.
        assertNull(manualMsl.heightAboveDatum(null, 0))
        assertNull(manualMsl.heightAboveDatum(forecast(), 0))
        assertFalse(manualMsl.manualTideAppliesAt(null, lat, lng))
        assertFalse(manualMsl.manualTideAppliesAt(forecast(), lat, lng))
    }

    @Test
    fun `a manual tide with chart datum worked out far away is not added here`() {
        // Worked out about 110 km away (a follow-me forecast left from somewhere else).
        val far = forecast(atLat = lat + 1.0, lowest = -1.2)
        assertFalse(manualMsl.manualTideAppliesAt(far, lat, lng))
        // Worked out here: the tide-table height less chart datum.
        val near = forecast(lowest = -3.5)
        assertTrue(manualMsl.manualTideAppliesAt(near, lat, lng))
        assertEquals(0.5 - 3.5, manualMsl.heightAboveDatum(near, 0)!!, 1e-9)
    }

    @Test
    fun `a manual tide with a typed chart datum takes it off`() {
        val typed = manualMsl.copy(chartDatumAuto = false, chartDatumBelowMslM = 3.5)
        assertEquals(0.5 - 3.5, typed.heightAboveDatum(null, 0)!!, 1e-9)
        assertTrue(typed.manualTideAppliesAt(null, lat, lng))
        // On a chart-datum survey the tide-table height is added as it is.
        val chartDatum = manualMsl.copy(datum = TideDatum.CHART_DATUM)
        assertEquals(0.5, chartDatum.heightAboveDatum(null, 0)!!, 1e-9)
        assertTrue(chartDatum.manualTideAppliesAt(null, lat, lng))
    }

    @Test
    fun `a lowest tide is only used near where it was worked out`() {
        // About 11 km: the same place. About 22 km: another place's.
        assertTrue(lowestTideHolds(lat, lng, lat + 0.1, lng))
        assertFalse(lowestTideHolds(lat, lng, lat + 0.2, lng))
    }

    @Test
    fun `a chart-datum survey adds nothing without this place's lowest tide`() {
        val s = TideSettings(datum = TideDatum.CHART_DATUM)
        assertNull(s.heightAboveDatum(forecast(lowest = null), 0))
        assertEquals(0.5 + 3.5, s.heightAboveDatum(forecast(lowest = -3.5), 0)!!, 1e-9)
    }

    @Test
    fun `tide downloads are counted as the calls the forecast service counts`() {
        // A year at one point is 27 calls, the 17-day forecast 2, the inland search a call a point.
        assertEquals(27, openMeteoCalls(1, 366))
        assertEquals(2, openMeteoCalls(1, 17))
        assertEquals(1, openMeteoCalls(1, 14))
        assertEquals(32, openMeteoCalls(32, 1))
    }
}
