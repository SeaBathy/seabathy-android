package au.opendepth.app.conditions

import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.TimeZone

/** Off the Gold Coast: a 2 x 2 forecast over three hours and a finer satellite temperature. */
class SeaReadingsTest {

    private val hour = ForecastGrid.HOUR_MS
    private val t0 = 1_798_761_600_000L
    private val grid = GeoGrid(doubleArrayOf(-28.0, -27.9), doubleArrayOf(153.4, 153.5))
    private val format = NavFormat(NavUnits(), TimeZone.getTimeZone("UTC"))
    private val satDay = t0 - 2 * 24 * hour

    /** The same value at all four points each hour. */
    private fun hourly(vararg perHour: Float) = FloatArray(perHour.size * grid.size) { perHour[it / grid.size] }

    private fun forecast(backup: Boolean = false): ForecastGrid {
        val fields = HashMap<ForecastField, FloatArray>()
        // Wind towards the south (from the north), 6 then 8 m/s.
        fields[ForecastField.WIND_U] = hourly(0f, 0f, 0f)
        fields[ForecastField.WIND_V] = hourly(-4f, -6f, -8f)
        fields[ForecastField.WAVE_HEIGHT] = hourly(1.0f, 1.2f, 1.6f)
        fields[ForecastField.WAVE_PERIOD] = hourly(8f, 9f, 9f)
        fields[ForecastField.WAVE_U] = hourly(0f, 0f, 0f)
        fields[ForecastField.WAVE_V] = hourly(-1f, -1f, -1f)
        fields[ForecastField.SWELL_HEIGHT] = hourly(0.8f, 0.9f, 1.1f)
        if (!backup) {
            // Current towards the east, 0.2 / 0.4 / 0.6 m/s.
            fields[ForecastField.CURRENT_U] = hourly(0.2f, 0.4f, 0.6f)
            fields[ForecastField.CURRENT_V] = hourly(0f, 0f, 0f)
            fields[ForecastField.SEA_TEMP] = hourly(20f, 20f, 21f)
            fields[ForecastField.GUST] = hourly(8f, 9f, 13f)
        }
        return ForecastGrid(grid, longArrayOf(t0, t0 + hour, t0 + 2 * hour), fields)
    }

    /** Satellite temperature on a finer grid; its west column (153.40) is land. */
    private fun satellite(): SatelliteGrid {
        val g = GeoGrid(doubleArrayOf(-28.0, -27.95, -27.9), doubleArrayOf(153.4, 153.45, 153.5))
        val v = floatArrayOf(
            Float.NaN, 23.0f, 23.4f,
            Float.NaN, 23.6f, 24.0f,
            Float.NaN, 24.2f, 24.6f
        )
        return SatelliteGrid(SatelliteKind.SEA_TEMP, g, satDay, v)
    }

    private fun area(withSatellite: Boolean = true, backup: Boolean = false) = ConditionsArea(
        "gc", "Gold Coast", -28.0, 153.4, -27.9, 153.5, t0, forecast(backup),
        if (withSatellite) mapOf(SatelliteKind.SEA_TEMP to satellite()) else emptyMap(),
        source = if (backup) ConditionsArea.SOURCE_BACKUP else ConditionsArea.SOURCE_MAIN
    )

    @Test
    fun `readings blend between the hours`() {
        val r = SeaReadings.at(area(withSatellite = false), -27.95, 153.45, t0 + hour + hour / 2)
        // 0.5 m/s towards the east.
        assertEquals(0.5 * SeaReadings.KNOTS_PER_MS, r.currentKn!!, 1e-4)
        assertEquals(90.0, r.currentTowardsDeg!!, 1e-6)
        // 7 m/s from the north.
        assertEquals(7 * SeaReadings.KNOTS_PER_MS, r.windKn!!, 1e-4)
        assertEquals(0.0, r.windFromDeg!! % 360, 1e-6)
        assertEquals(11 * SeaReadings.KNOTS_PER_MS, r.gustKn!!, 1e-4)
        assertEquals(1.4, r.waveM!!, 1e-4)
        assertEquals(9.0, r.wavePeriodS!!, 1e-4)
        assertEquals(1.0, r.swellM!!, 1e-4)
        // No satellite: the model's temperature at the time.
        assertEquals(20.5, r.seaTempC!!, 1e-4)
        assertFalse(r.seaTempIsSatellite)
        assertNull(r.seaTempDateMillis)
        // At the first hour exactly.
        val first = SeaReadings.at(area(withSatellite = false), -27.95, 153.45, t0)
        assertEquals(0.2 * SeaReadings.KNOTS_PER_MS, first.currentKn!!, 1e-4)
    }

    @Test
    fun `the satellite temperature is preferred, with its day`() {
        val r = SeaReadings.at(area(), -27.95, 153.45, t0 + hour)
        assertEquals(23.6, r.seaTempC!!, 1e-4)
        assertTrue(r.seaTempIsSatellite)
        assertEquals(satDay, r.seaTempDateMillis)
        // The forecast is still read there: it is sea.
        assertNotNull(r.currentKn)
        assertNotNull(r.windKn)
    }

    @Test
    fun `nothing on land`() {
        // The satellite's land column: no forecast, no temperature.
        val r = SeaReadings.at(area(), -27.95, 153.4, t0 + hour)
        assertTrue(r.isEmpty)
        assertNull(r.seaTempC)
        assertNull(r.currentKn)
        assertNull(r.windKn)
        assertNull(r.waveM)
        // The coastline saying land does the same for the forecast.
        val ashore = SeaReadings.at(area(withSatellite = false), -27.95, 153.45, t0 + hour, sea = false)
        assertNull(ashore.currentKn)
        assertNull(ashore.windKn)
        assertNull(ashore.seaTempC)
    }

    @Test
    fun `the backup forecast has no current, gusts or sea temperature`() {
        val r = SeaReadings.at(area(withSatellite = false, backup = true), -27.95, 153.45, t0 + hour)
        assertNull(r.currentKn)
        assertNull(r.currentTowardsDeg)
        assertNull(r.gustKn)
        assertNull(r.seaTempC)
        assertNotNull(r.windKn)
        assertNotNull(r.waveM)
        assertFalse(r.isEmpty)
    }

    @Test
    fun `outside the forecast's hours or points nothing is read`() {
        assertTrue(SeaReadings.at(area(withSatellite = false), -27.95, 153.45, t0 + 6 * hour).isEmpty)
        assertTrue(SeaReadings.at(area(withSatellite = false), -26.0, 153.45, t0).isEmpty)
    }

    @Test
    fun `readings agree with the values box`() {
        val points = listOf(
            -27.95 to 153.45, -27.92 to 153.48, -27.97 to 153.41, -27.95 to 153.40, -27.99 to 153.43
        )
        val times = listOf(t0, t0 + hour / 3, t0 + hour + hour / 2, t0 + 2 * hour)
        for (a in listOf(area(), area(withSatellite = false), area(withSatellite = false, backup = true))) {
            for ((lat, lng) in points) for (time in times) for (sea in listOf(null, true, false)) {
                val r = SeaReadings.at(a, lat, lng, time, sea)
                val values = ConditionsFeature.values(a, lat, lng, time, format, sea)
                val where = "at $lat,$lng ${time - t0} ms, sea $sea, satellite ${a.satellites.isNotEmpty()}, backup ${a.isBackup}"
                fun line(row: String) = values.firstOrNull { it.row == row }?.text

                val current = line("Current")
                if (r.currentKn == null) assertNull(where, current)
                else assertEquals(where, "Current ${format.current(r.currentKn)} to ${ConditionsFeature.compass(r.currentTowardsDeg!!)}", current)

                val wind = line("Wind")
                if (r.windKn == null) assertNull(where, wind)
                else {
                    val gust = r.gustKn?.takeIf { it > r.windKn!! * 1.15 }?.let { ", gusts ${format.wind(it)}" } ?: ""
                    assertEquals(where, "Wind ${format.wind(r.windKn)} from ${ConditionsFeature.compass(r.windFromDeg!!)}$gust", wind)
                }

                val waves = line("Waves")
                if (r.waveM == null) assertNull(where, waves)
                else assertTrue(where, waves!!.startsWith("Waves ${format.waveHeight(r.waveM)}" +
                    (r.wavePeriodS?.let { String.format(Locale.US, ", %.0f s", it) } ?: "")))

                val swell = line("Swell")
                if (r.swellM == null) assertNull(where, swell) else assertTrue(where, swell!!.startsWith("Swell ${format.waveHeight(r.swellM)}"))

                val seaLine = values.firstOrNull { it.row == "Sea" }
                val tempPart = seaLine?.parts?.firstOrNull { it.first == ColourChoice.SEA_TEMP_SATELLITE || it.first == ColourChoice.SEA_TEMP_FORECAST }
                if (r.seaTempC == null) assertNull(where, tempPart)
                else {
                    assertNotNull(where, tempPart)
                    assertEquals(where, if (r.seaTempIsSatellite) ColourChoice.SEA_TEMP_SATELLITE else ColourChoice.SEA_TEMP_FORECAST, tempPart!!.first)
                    assertTrue(where, tempPart.second.startsWith("Surface temp ${format.temperature(r.seaTempC)}"))
                }
            }
        }
    }

    @Test
    fun `by a shore the coastline calls sea the satellite temperature reaches it`() {
        // Nearest the satellite's land column: its own cells say nothing, the filled ones do.
        val near = SeaReadings.at(area(), -27.95, 153.41, t0 + hour, sea = true)
        assertTrue(near.seaTempIsSatellite)
        assertNotNull(near.seaTempC)
        val unsure = SeaReadings.at(area(), -27.95, 153.41, t0 + hour, sea = null)
        // Without the coastline, the model's temperature (the satellite's cell there is land).
        assertFalse(unsure.seaTempIsSatellite)
        assertEquals(20.0, unsure.seaTempC!!, 1e-4)
    }
}
