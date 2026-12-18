package au.opendepth.app.conditions

import au.opendepth.app.conditions.PointSeries.Series
import au.opendepth.app.conditions.PointSeries.Track
import au.opendepth.app.nav.HeightUnit
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.nav.SeaSpeedUnit
import au.opendepth.app.nav.TemperatureUnit
import au.opendepth.app.util.DisplayTime
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

/** Off the Gold Coast: an hourly forecast from 3 hours before t0 to 48 hours after, on a 2 x 2 grid. */
class PointSeriesTest {

    private val hour = ForecastGrid.HOUR_MS
    private val t0 = 1_798_761_600_000L // Fri 1 Jan 2027 00:00 UTC
    private val grid = GeoGrid(doubleArrayOf(-28.0, -27.9), doubleArrayOf(153.4, 153.5))
    private val times = LongArray(52) { t0 + (it - 3) * hour }
    private val lat = -27.95
    private val lng = 153.45

    /** Each hour's value (from [perHour] of its index), the same at all four points. */
    private fun field(perHour: (Int) -> Float) = FloatArray(times.size * grid.size) { perHour(it / grid.size) }

    private fun forecast(backup: Boolean = false): ForecastGrid {
        val fields = HashMap<ForecastField, FloatArray>()
        fields[ForecastField.WIND_U] = field { h -> 3f + 0.1f * h }
        fields[ForecastField.WIND_V] = field { h -> -4f + 0.15f * h }
        fields[ForecastField.WAVE_HEIGHT] = field { h -> 1f + 0.01f * h }
        fields[ForecastField.WAVE_PERIOD] = field { 9f }
        fields[ForecastField.WAVE_U] = field { 0f }
        fields[ForecastField.WAVE_V] = field { 1f }
        fields[ForecastField.SWELL_HEIGHT] = field { 0.8f }
        if (!backup) {
            fields[ForecastField.CURRENT_U] = field { h -> 0.3f - 0.02f * h }
            fields[ForecastField.CURRENT_V] = field { h -> 0.2f }
            fields[ForecastField.SEA_TEMP] = field { h -> 22f + 0.05f * h }
            fields[ForecastField.GUST] = field { h -> 9f + 0.2f * h }
        }
        return ForecastGrid(grid, times, fields)
    }

    private fun area(backup: Boolean = false, satellite: Boolean = false) = ConditionsArea(
        "gc", "Gold Coast", -28.0, 153.4, -27.9, 153.5, t0, forecast(backup),
        if (satellite) mapOf(SatelliteKind.SEA_TEMP to SatelliteGrid(SatelliteKind.SEA_TEMP, grid, t0 - 24 * hour, floatArrayOf(23f, 23f, 23f, 23f))) else emptyMap(),
        source = if (backup) ConditionsArea.SOURCE_BACKUP else ConditionsArea.SOURCE_MAIN
    )

    @Test
    fun `wind is hourly, in knots, named by where it comes from, with its gusts`() {
        val a = area()
        val wind = PointSeries.build(a, null, lat, lng, times.first(), times.last()).getValue(Series.WIND)
        assertArrayEquals(times, wind.times)
        val f = a.forecast!!
        for (i in times.indices) {
            val flow = f.vector(ForecastField.WIND_U, ForecastField.WIND_V, lat, lng, times[i])!!
            assertEquals(flow.speed * SeaReadings.KNOTS_PER_MS, wind.values[i], 1e-9)
            assertEquals(flow.fromDegrees, wind.directions!![i], 1e-9)
            assertEquals(f.sample(ForecastField.GUST, lat, lng, times[i]) * SeaReadings.KNOTS_PER_MS, wind.faint!![i], 1e-6)
        }
    }

    @Test
    fun `the current is named by where it runs to`() {
        val a = area()
        val current = PointSeries.build(a, null, lat, lng, times.first(), times.last()).getValue(Series.CURRENT)
        for (i in times.indices) {
            val flow = a.forecast!!.vector(ForecastField.CURRENT_U, ForecastField.CURRENT_V, lat, lng, times[i])!!
            assertEquals(flow.speed * SeaReadings.KNOTS_PER_MS, current.values[i], 1e-9)
            assertEquals(flow.towardsDegrees, current.directions!![i], 1e-9)
        }
        // First hour: 0.36 m/s east, 0.2 north, so towards the east-north-east.
        assertTrue(current.directions!![0] in 45.0..90.0)
    }

    @Test
    fun `every series agrees with the values box's readings at each hour`() {
        for (a in listOf(area(), area(satellite = true))) for (sea in listOf(null, true)) {
            val tracks = PointSeries.build(a, null, lat, lng, times.first(), times.last(), sea = sea)
            for (i in times.indices) {
                val r = SeaReadings.at(a, lat, lng, times[i], sea)
                assertEquals(r.windKn!!, tracks.getValue(Series.WIND).values[i], 1e-9)
                assertEquals(r.gustKn!!, tracks.getValue(Series.WIND).faint!![i], 1e-6)
                assertEquals(r.currentKn!!, tracks.getValue(Series.CURRENT).values[i], 1e-9)
                assertEquals(r.waveM!!, tracks.getValue(Series.WAVES).values[i], 1e-6)
                assertEquals(r.wavePeriodS!!, tracks.getValue(Series.WAVES).periods!![i], 1e-6)
                // The model's sea temperature, even where the satellite's is saved (that is one picture a day).
                assertEquals(a.forecast!!.sample(ForecastField.SEA_TEMP, lat, lng, times[i], sea != null || a.satellites.isNotEmpty()).toDouble(),
                    tracks.getValue(Series.SEA_TEMP).values[i], 1e-6)
            }
        }
    }

    @Test
    fun `the backup forecast has no current, sea temperature or gusts`() {
        val a = area(backup = true)
        val tracks = PointSeries.build(a, null, lat, lng, times.first(), times.last())
        assertEquals(setOf(Series.WIND, Series.WAVES), tracks.keys)
        assertNull(tracks.getValue(Series.WIND).faint)
        assertEquals(listOf(Series.WIND, Series.WAVES), PointSeries.available(a, tidesKnown = false))
        assertEquals(listOf(Series.WIND, Series.TIDE, Series.WAVES), PointSeries.available(a, tidesKnown = true))
        assertEquals("Not in the backup forecast", PointSeries.missingReason(Series.CURRENT, a, onLand = false, tideReason = null))
        assertEquals("Not in the backup forecast", PointSeries.missingReason(Series.SEA_TEMP, a, onLand = false, tideReason = null))
        assertEquals(PointSeries.ORDER, PointSeries.available(area(), tidesKnown = true))
    }

    @Test
    fun `outside the area nothing but the tide`() {
        val a = area()
        assertTrue(PointSeries.build(a, null, -33.85, 151.3, times.first(), times.last()).isEmpty())
        assertTrue(PointSeries.build(null, null, lat, lng, times.first(), times.last()).isEmpty())
        val tideOnly = PointSeries.build(a, { 1.0 }, -33.85, 151.3, t0, t0 + hour)
        assertEquals(setOf(Series.TIDE), tideOnly.keys)
        assertEquals("No sea conditions saved here", PointSeries.missingReason(Series.WIND, null, onLand = false, tideReason = null))
    }

    @Test
    fun `on land by the coastline there are no sea readings`() {
        val a = area()
        assertTrue(PointSeries.build(a, null, lat, lng, times.first(), times.last(), sea = false).isEmpty())
        assertEquals("On land by the coastline", PointSeries.missingReason(Series.WIND, a, onLand = true, tideReason = null))
        assertEquals("Tides are off", PointSeries.missingReason(Series.TIDE, a, onLand = true, tideReason = "Tides are off"))
    }

    @Test
    fun `the tide is read every quarter hour, with gaps where it isn't known`() {
        val tracks = PointSeries.build(null, { t -> if (t < t0) null else 1.0 + (t - t0).toDouble() / hour }, lat, lng, t0 - hour, t0 + hour)
        val tide = tracks.getValue(Series.TIDE)
        assertEquals(9, tide.times.size)
        assertEquals(t0 - hour, tide.times.first())
        assertEquals(PointSeries.TIDE_STEP_MS, tide.times[1] - tide.times[0])
        for (i in 0 until 4) assertTrue(tide.values[i].isNaN())
        assertEquals(1.0, tide.values[4], 1e-9)
        assertEquals(2.0, tide.values[8], 1e-9)
        // Unknown all through: left out.
        assertFalse(PointSeries.build(null, { null }, lat, lng, t0, t0 + hour).containsKey(Series.TIDE))
    }

    @Test
    fun `the forecast is clipped to the hours saved`() {
        val wide = PointSeries.build(area(), null, lat, lng, t0 - 10 * hour, t0 + 60 * hour).getValue(Series.WIND)
        assertEquals(times.first(), wide.times.first())
        assertEquals(times.last(), wide.times.last())
        assertEquals(times.size, wide.times.size)
        // Inside: on the hour, from the first after [from] to the last before [to].
        val inside = PointSeries.build(area(), null, lat, lng, t0 + hour / 2, t0 + 5 * hour + hour / 2).getValue(Series.WIND)
        assertArrayEquals(longArrayOf(t0 + hour, t0 + 2 * hour, t0 + 3 * hour, t0 + 4 * hour, t0 + 5 * hour), inside.times)
        assertEquals(0, PointSeries.steps(t0 + 1, t0 + hour - 1, hour).size)
    }

    @Test
    fun `the window is a quarter of the span back and the span ahead, within the data`() {
        val tracks = PointSeries.build(area(), null, lat, lng, times.first(), times.last()).values
        assertEquals(t0 - 3 * hour to t0 + 24 * hour, PointSeries.window(tracks, t0, 24 * hour))
        assertEquals(t0 - 3 * hour to t0 + 48 * hour, PointSeries.window(tracks, t0, 7 * 24 * hour))
        // Two days on, a day's window starts six hours back.
        assertEquals(t0 + 42 * hour to t0 + 48 * hour, PointSeries.window(tracks, t0 + 48 * hour, 24 * hour))
        // Run out: nothing to draw.
        assertNull(PointSeries.window(tracks, t0 + 80 * hour, 24 * hour))
        val empty = Track(Series.WIND, longArrayOf(t0, t0 + hour), doubleArrayOf(Double.NaN, Double.NaN))
        assertNull(PointSeries.window(listOf(empty), t0, 24 * hour))
    }

    @Test
    fun `the readout says the time and each line's reading`() {
        val before = DisplayTime.chosen
        try {
            DisplayTime.chosen = DisplayTime.UTC
            val format = NavFormat(NavUnits(), TimeZone.getTimeZone("UTC"))
            val t = t0 + 14 * hour
            val two = longArrayOf(t, t + hour)
            val wind = Track(Series.WIND, two, doubleArrayOf(14.0, 14.0), doubleArrayOf(135.0, 135.0), faint = doubleArrayOf(19.0, 19.0))
            val tide = Track(Series.TIDE, two, doubleArrayOf(1.32, 1.32))
            assertEquals("Fri 14:00 · wind 14 kn SE, gusts 19 · tide 1.32 m", PointSeries.readout(t, listOf(wind, tide), format))
            // Gusts barely above the wind aren't named, as in the values box.
            val steady = Track(Series.WIND, two, doubleArrayOf(14.0, 14.0), doubleArrayOf(135.0, 135.0), faint = doubleArrayOf(15.0, 15.0))
            assertEquals("Fri 14:00 · wind 14 kn SE", PointSeries.readout(t, listOf(steady), format))
            val current = Track(Series.CURRENT, two, doubleArrayOf(0.8, 0.8), doubleArrayOf(45.0, 45.0))
            val waves = Track(Series.WAVES, two, doubleArrayOf(1.2, 1.2), doubleArrayOf(90.0, 90.0), periods = doubleArrayOf(9.0, 9.0))
            val temp = Track(Series.SEA_TEMP, two, doubleArrayOf(24.1, 24.1))
            assertEquals("Fri 14:00 · current 0.8 kn to NE · waves 1.2 m, 9 s from E · sea 24.1 °C", PointSeries.readout(t, listOf(current, waves, temp), format))
            assertEquals("Fri 16:00 · nothing saved for this time", PointSeries.readout(t + 2 * hour, listOf(wind), format))
        } finally {
            DisplayTime.chosen = before
        }
    }

    @Test
    fun `values are drawn in the units chosen`() {
        val u = NavUnits(wind = SeaSpeedUnit.BEAUFORT, current = SeaSpeedUnit.KMH, waves = HeightUnit.FEET, tide = HeightUnit.FEET, temperature = TemperatureUnit.FAHRENHEIT)
        assertEquals(4.0, PointSeries.shown(Series.WIND, 14.0, u), 1e-9)
        assertEquals(1.852, PointSeries.shown(Series.CURRENT, 1.0, u), 1e-9)
        assertEquals(3.28084, PointSeries.shown(Series.WAVES, 1.0, u), 1e-5)
        assertEquals(3.28084, PointSeries.shown(Series.TIDE, 1.0, u), 1e-5)
        assertEquals(68.0, PointSeries.shown(Series.SEA_TEMP, 20.0, u), 1e-9)
        assertTrue(PointSeries.shown(Series.WIND, Double.NaN, u).isNaN())
        assertEquals("Bft", PointSeries.unitLabel(Series.WIND, u))
        assertEquals("km/h", PointSeries.unitLabel(Series.CURRENT, u))
        assertEquals("kn", PointSeries.unitLabel(Series.WIND, NavUnits()))
    }

    @Test
    fun `the credit names the forecast actually saved`() {
        assertEquals(PointSeries.OPEN_METEO_CREDIT, PointSeries.forecastCredit(area()))
        assertEquals(PointSeries.BACKUP_CREDIT, PointSeries.forecastCredit(area(backup = true)))
        val mixed = ConditionsArea("gc", "Gold Coast", -28.0, 153.4, -27.9, 153.5, t0, forecast(), emptyMap(), source = ConditionsArea.SOURCE_BACKUP_WIND)
        assertEquals("${PointSeries.OPEN_METEO_CREDIT}; ${PointSeries.BACKUP_WIND_CREDIT}", PointSeries.forecastCredit(mixed))
        assertNull(PointSeries.forecastCredit(ConditionsArea("gc", "Gold Coast", -28.0, 153.4, -27.9, 153.5, t0, null, emptyMap())))
        assertNotNull(PointSeries.OPEN_METEO_CREDIT.takeIf { it.contains("Open-Meteo.com (CC BY 4.0)") })
    }
}
