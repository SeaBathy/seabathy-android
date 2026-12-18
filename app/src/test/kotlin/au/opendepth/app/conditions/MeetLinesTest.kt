package au.opendepth.app.conditions

import au.opendepth.app.fishing.PlotterLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.tanh

/** Where the currents meet on the sea conditions map: which day, from what, once a day, and in the plotter export. */
class MeetLinesTest {

    private val day = 86_400_000L
    private val hour = 3_600_000L
    private val now = java.time.Instant.parse("2026-12-18T03:00:00Z").toEpochMilli()
    private val today = CopernicusTiles.dayOf(now)

    // Off the Gold Coast.
    private val south = -28.4
    private val north = -27.6
    private val west = 153.6
    private val east = 154.4
    private val lat0 = (south + north) / 2
    private val lng0 = (west + east) / 2
    private val kmPerLng = 111.195 * cos(Math.toRadians(lat0))
    private val perKm = 0.5 / 86.4

    /** A saddle whose pull towards the area's middle latitude fades away from it. */
    private fun flow(lat: Double, lng: Double): Pair<Float, Float> {
        val x = (lng - lng0) * kmPerLng
        val y = (lat - lat0) * 111.195
        return (perKm * x).toFloat() to (-perKm * 40.0 * tanh(y / 40.0)).toFloat()
    }

    private fun modelPair(start: Long = today - 3 * day + day / 2): Map<SatelliteKind, SatelliteGrid> {
        val grid = CopernicusTiles.gridOver(south - 1, west - 1, north + 1, east + 1, 1.0 / 12, 120)
        val days = 11
        val u = FloatArray(grid.size * days)
        val v = FloatArray(grid.size * days)
        for (k in 0 until days) for (r in 0 until grid.rows) for (c in 0 until grid.cols) {
            val (e, n) = flow(grid.lats[r], grid.lngs[c])
            u[k * grid.size + grid.index(r, c)] = e
            v[k * grid.size + grid.index(r, c)] = n
        }
        return mapOf(
            SatelliteKind.MODEL_CURRENT_U to SatelliteGrid(SatelliteKind.MODEL_CURRENT_U, grid, start, u, SatelliteGrid.COPERNICUS, days),
            SatelliteKind.MODEL_CURRENT_V to SatelliteGrid(SatelliteKind.MODEL_CURRENT_V, grid, start, v, SatelliteGrid.COPERNICUS, days)
        )
    }

    private fun forecast(): ForecastGrid {
        val grid = GeoGrid(DoubleArray(21) { south - 1 + it * 0.14 }, DoubleArray(21) { west - 1 + it * 0.14 })
        val times = LongArray(8 * 24) { today + it * hour }
        val u = FloatArray(times.size * grid.size)
        val v = FloatArray(times.size * grid.size)
        for (h in times.indices) for (r in 0 until grid.rows) for (c in 0 until grid.cols) {
            val (e, n) = flow(grid.lats[r], grid.lngs[c])
            u[h * grid.size + grid.index(r, c)] = e
            v[h * grid.size + grid.index(r, c)] = n
        }
        return ForecastGrid(grid, times, mapOf(ForecastField.CURRENT_U to u, ForecastField.CURRENT_V to v))
    }

    private fun area(satellites: Map<SatelliteKind, SatelliteGrid>, forecast: ForecastGrid? = forecast()) =
        ConditionsArea("spot", "Off the Gold Coast", south, west, north, east, now, forecast, satellites)

    @Test
    fun `the lines are the bar's day on forecast maps, today's on the others, and only where chosen`() {
        val m = MeetLines()
        val bar = now + 2 * day + 5 * hour
        assertEquals(bar, m.dayFor(MeetMode.WITH_CURRENT, ColourChoice.CURRENT, bar, now))
        assertNull(m.dayFor(MeetMode.WITH_CURRENT, ColourChoice.WIND, bar, now))
        assertNull(m.dayFor(MeetMode.OFF, ColourChoice.CURRENT, bar, now))
        assertEquals(bar, m.dayFor(MeetMode.ALWAYS, ColourChoice.WIND, bar, now))
        assertEquals(now, m.dayFor(MeetMode.ALWAYS, ColourChoice.SEA_TEMP_SATELLITE, bar, now))
        // The key changes at the day's end (UTC), not at each hour.
        assertEquals(m.dayKey(today + hour), m.dayKey(today + 23 * hour))
        assertFalse(m.dayKey(today + 23 * hour) == m.dayKey(today + 25 * hour))
        assertEquals(-1L, m.dayKey(null))
        assertEquals(MeetMode.OFF, MeetMode.of(null))
        assertEquals(MeetMode.ALWAYS, MeetMode.of("ALWAYS"))
    }

    @Test
    fun `the model's currents give the lines and its credit, worked out once a day`() {
        val m = MeetLines()
        val a = area(modelPair())
        assertEquals(true, m.source(a, now))
        assertNull(m.source(a, now + 9 * day))
        var asked = 0
        val f = m.features(a, now) { asked++; "18 Dec" }
        assertTrue(f.isNotEmpty())
        assertTrue(f.all { "\"from\":\"model\"" in it && "\"day\":\"18 Dec\"" in it })
        assertTrue(MeetLines.fromModel(Contours.geoJson(emptyList(), extra = f)))
        // Hours later the same day: the same lines, from the cache.
        val again = m.features(a, now + 18 * hour) { "18 Dec" }
        assertEquals(f, again)
        assertTrue(m.features(a, null) { "x" }.isEmpty())
    }

    @Test
    fun `without the model the forecast's currents stand in only from two days ahead`() {
        val m = MeetLines()
        val a = area(emptyMap())
        assertNull(m.source(a, now))
        assertNull(m.source(a, now + day))
        assertEquals(false, m.source(a, now + 3 * day))
        val f = m.features(a, now + 3 * day) { "21 Dec" }
        assertTrue(f.isNotEmpty())
        assertTrue(f.all { "\"from\":\"forecast\"" in it })
        assertFalse(MeetLines.fromModel(Contours.geoJson(emptyList(), extra = f)))
        assertTrue(m.features(a, now) { "18 Dec" }.isEmpty())
        // No forecast either: nothing.
        assertNull(m.source(area(emptyMap(), null), now + 3 * day))
        assertTrue(m.features(area(emptyMap(), null), now + 3 * day) { "21 Dec" }.isEmpty())
    }

    @Test
    fun `model currents that don't reach the day leave it to the forecast's`() {
        val m = MeetLines()
        // Saved three weeks ago (the setting off since): they end well before today.
        val a = area(modelPair(today - 21 * day + day / 2))
        assertNull(m.source(a, now))
        assertEquals(false, m.source(a, now + 3 * day))
        val f = m.features(a, now + 3 * day) { "21 Dec" }
        assertTrue(f.isNotEmpty())
        assertTrue(f.all { "\"from\":\"forecast\"" in it })
        // Fresh ones are used wherever they reach.
        assertEquals(true, m.source(area(modelPair()), now + 3 * day))
    }

    @Test
    fun `the plotter export names them as the model's lines of their day`() {
        val d = Convergence.Day(listOf(Convergence.Line(doubleArrayOf(153.7, -28.0, 153.9, -28.05), true),
            Convergence.Line(doubleArrayOf(153.8, -27.9, 154.0, -27.8), false)), today + day / 2, true)
        val json = Contours.geoJson(emptyList(), extra = Convergence.features(d, "18 Dec"))
        val (lines, points) = PlotterLines.seaLines(json, "°C")
        assertEquals(listOf("Currents meet (model, 18 Dec)", "Currents meet (model, 18 Dec)"), lines.map { it.name })
        assertEquals(153.7, lines[0].points[0], 1e-4)
        assertTrue(points.isEmpty())
        // The forecast's standing in: named so.
        val fromForecast = Convergence.Day(d.lines, d.noonMillis, false)
        val (named, _) = PlotterLines.seaLines(Contours.geoJson(emptyList(), extra = Convergence.features(fromForecast, "21 Dec")), "°C")
        assertEquals("Currents meet (forecast, 21 Dec)", named[0].name)
    }
}
