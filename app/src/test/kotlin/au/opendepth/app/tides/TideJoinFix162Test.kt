package au.opendepth.app.tides

import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos

/**
 * Forecast and saved tides joined into one curve: the hours before the forecast starts
 * (yesterday) used to take the difference measured where it ends, two weeks ahead, and
 * jump where it started.
 */
class TideJoinFix162Test {

    private val hour = TideCurve.HOUR_MS
    private val day = 24 * hour

    /** The saved prediction: a plain 12-hour tide. */
    private fun predicted(t: Long): Double = cos(2 * PI * t / (12.0 * hour))

    @Test
    fun `hours before the forecast ease into its first level`() {
        // The forecast runs from day 2 to day 5: 0.2 m above the prediction at its start, 0.1 m at its end.
        val rawTimes = LongArray(3 * 24 + 1) { 2 * day + it * hour }
        val raw = TideCurve(rawTimes, DoubleArray(rawTimes.size) { predicted(rawTimes[it]) + 0.2 - 0.1 * it / (rawTimes.size - 1) })
        val times = LongArray(7 * 24 + 1) { it * hour }
        val heights = joinedHeights(times, DoubleArray(times.size) { predicted(times[it]) }, raw, { predicted(it) }, day)

        // Over the forecast: the forecast.
        val atStart = times.indexOf(2 * day)
        assertEquals(raw.heightAt(2 * day)!!, heights[atStart], 1e-9)
        // An hour before it: nearly its first offset, so no jump.
        assertEquals(predicted(2 * day - hour) + 0.2 * 23 / 24, heights[atStart - 1], 1e-9)
        // A day or more before: the prediction as it is (it was 0.1 m off, the end's offset).
        for (i in 0..24) assertEquals(predicted(times[i]), heights[i], 1e-9)

        // After the forecast ends: eased out from its last offset, as before.
        val atEnd = times.indexOf(5 * day)
        assertEquals(raw.heightAt(5 * day)!!, heights[atEnd], 1e-9)
        assertEquals(predicted(5 * day + hour) + 0.1 * 23 / 24, heights[atEnd + 1], 1e-9)
        assertEquals(predicted(times.last()), heights.last(), 1e-9)
    }

    @Test
    fun `without a forecast the prediction is used as it is`() {
        val times = LongArray(48) { it * hour }
        val prediction = DoubleArray(times.size) { predicted(times[it]) }
        val heights = joinedHeights(times, prediction, null, { predicted(it) }, day)
        for (i in times.indices) assertEquals(prediction[i], heights[i], 0.0)
    }
}
