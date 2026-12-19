package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.tanh

/** Where the currents meet: backward FTLE from daily currents, and its ridges. */
class ConvergenceTest {

    private val day = 86_400_000L
    private val hour = 3_600_000L
    /** Today, 03:00 UTC. */
    private val now = java.time.Instant.parse("2026-12-18T03:00:00Z").toEpochMilli()
    private val today = CopernicusTiles.dayOf(now)

    // Off Sydney, in the Tasman Sea: the area the particles cover, and its middle.
    private val south = -34.5
    private val north = -33.5
    private val west = 152.0
    private val east = 153.0
    private val lat0 = (south + north) / 2
    private val lng0 = (west + east) / 2
    private val kmPerLng = 111.195 * cos(Math.toRadians(lat0))

    /** α of the saddle, per day, and in m/s per km. */
    private val alpha = 0.5
    private val perKm = alpha / 86.4

    /**
     * Model currents from three days back to a week ahead (noon-stamped from today - 3), on the
     * model's 1/12° points [pad] degrees past the area, from [flow] (x, y in km on the area's
     * plane, the day index) giving east and north in m/s; NaN for land.
     */
    private fun model(pad: Double = 1.5, days: Int = 11, flow: (Double, Double, Int) -> Pair<Double, Double>): Pair<SatelliteGrid, SatelliteGrid> {
        val grid = CopernicusTiles.gridOver(south - pad, west - pad, north + pad, east + pad, 1.0 / 12, 200)
        val u = FloatArray(grid.size * days)
        val v = FloatArray(grid.size * days)
        for (k in 0 until days) for (r in 0 until grid.rows) for (c in 0 until grid.cols) {
            val x = (grid.lngs[c] - lng0) * kmPerLng
            val y = (grid.lats[r] - lat0) * 111.195
            val (e, n) = flow(x, y, k)
            u[k * grid.size + grid.index(r, c)] = e.toFloat()
            v[k * grid.size + grid.index(r, c)] = n.toFloat()
        }
        val start = today - 3 * day + day / 2
        return SatelliteGrid(SatelliteKind.MODEL_CURRENT_U, grid, start, u, SatelliteGrid.COPERNICUS, days) to
            SatelliteGrid(SatelliteKind.MODEL_CURRENT_V, grid, start, v, SatelliteGrid.COPERNICUS, days)
    }

    private fun currents(m: Pair<SatelliteGrid, SatelliteGrid>) = Convergence.DailyCurrents.of(m.first, m.second)!!

    private fun field(m: Pair<SatelliteGrid, SatelliteGrid>, maxSide: Int = Convergence.MAX_SIDE) =
        Convergence.ftle(currents(m), south, west, north, east, Convergence.noonOf(now), maxSide = maxSide)!!

    private fun finite(f: Convergence.Field) = f.ftle.filter { it.isFinite() }

    /** A saddle whose pull towards y = 0 fades away from it (L km): the water gathers along y = 0. */
    private fun fadingSaddle(l: Double = 40.0) = model { x, y, _ -> (perKm * x) to (-perKm * l * tanh(y / l)) }

    @Test
    fun `a uniform flow stretches nothing and draws no lines`() {
        val f = field(model { _, _, _ -> 0.3 to -0.1 })
        val values = finite(f)
        assertTrue(values.size > 100)
        assertTrue("max ${values.max()}", values.all { abs(it) < 0.01 })
        assertTrue(Convergence.lines(f).isEmpty())
    }

    @Test
    fun `a steady saddle gives its own rate, and one line along where it gathers the water`() {
        // A plain saddle u = αx, v = -αy: the water is pulled apart at α everywhere, followed back.
        val plain = field(model(pad = 3.0) { x, y, _ -> (perKm * x) to (-perKm * y) })
        val inside = finite(plain)
        assertTrue(inside.size > 100)
        val median = inside.sorted()[inside.size / 2]
        assertEquals(alpha, median, alpha * 0.05)

        // Fading away from y = 0: strongest along it, so one line there, west to east.
        val f = field(fadingSaddle())
        assertEquals(alpha, finite(f).max(), alpha * 0.05)
        val lines = Convergence.lines(f)
        assertEquals(1, lines.size)
        val line = lines.single()
        val lats = (0 until line.points.size / 2).map { line.points[2 * it + 1] }
        val lngs = (0 until line.points.size / 2).map { line.points[2 * it] }
        assertTrue("lats $lats", lats.all { abs(it - lat0) < 0.06 })
        assertTrue("from ${lngs.min()} to ${lngs.max()}", lngs.max() - lngs.min() > 0.6)
        assertTrue(line.strong)
        assertEquals("meet1", line.kind)
    }

    @Test
    fun `an eddy turning as a whole stretches nothing, so no line runs through its middle`() {
        val f = field(model { x, y, _ -> (-perKm * y) to (perKm * x) })
        val values = finite(f)
        assertTrue(values.size > 100)
        assertTrue("max ${values.max()}", values.all { it < 0.05 })
        assertTrue(Convergence.lines(f).isEmpty())
    }

    @Test
    fun `land on one side leaves no line on or along it, and no crash`() {
        val landFrom = lng0 + 0.2
        val m = model { x, y, _ ->
            if (lng0 + x / kmPerLng >= landFrom) Double.NaN to Double.NaN
            else (perKm * x) to (-perKm * 40.0 * tanh(y / 40.0))
        }
        val f = field(m)
        // Nothing worked out over the land, nor where the water came from off the currents' edge.
        for (r in 0 until f.grid.rows) for (c in 0 until f.grid.cols) {
            if (f.grid.lngs[c] >= landFrom) assertTrue(f.ftle[f.grid.index(r, c)].isNaN())
        }
        val lines = Convergence.lines(f)
        // Still the line along y = 0 west of the land, kept a model cell clear of it.
        assertTrue(lines.isNotEmpty())
        for (line in lines) for (p in 0 until line.points.size / 2) {
            assertTrue("${line.points[2 * p]}", line.points[2 * p] < landFrom - 1.0 / 12)
        }
        // All land: nothing at all.
        val none = Convergence.ftle(currents(model { _, _, _ -> Double.NaN to Double.NaN }), south, west, north, east, Convergence.noonOf(now))!!
        assertTrue(finite(none).isEmpty())
        assertTrue(Convergence.lines(none).isEmpty())
    }

    @Test
    fun `fast water that came from off the grid still gives values and its line`() {
        // A strong current east (0.6 m/s, 52 km a day) over water gathering along y = 0, the grid only
        // 0.3 degrees past the area: followed back three days, every particle leaves the grid to the west.
        val m = model(pad = 0.3) { _, y, _ -> 0.6 to (-perKm * 40.0 * tanh(y / 40.0)) }
        val f = field(m)
        val values = finite(f)
        assertTrue("${values.size} values", values.size > 300)
        // The rate along y = 0 is still the pull's own, not more.
        assertEquals(alpha, values.max(), alpha * 0.05)
        // Water on the grid itself for under a day (the area's west strip) gives none.
        val westKm = 0.3 * kmPerLng
        for (r in 0 until f.grid.rows) for (c in 0 until f.grid.cols) {
            val fromEdgeKm = westKm + (f.grid.lngs[c] - west) * kmPerLng
            if (fromEdgeKm < 0.6 * 86.4 * 0.9) assertTrue("${f.grid.lngs[c]}", f.ftle[f.grid.index(r, c)].isNaN())
        }
        val line = Convergence.lines(f).first()
        val lats = (0 until line.points.size / 2).map { line.points[2 * it + 1] }
        assertTrue("lats $lats", lats.all { abs(it - lat0) < 0.06 })
    }

    @Test
    fun `currents between two days are blended in a straight line, each day at its noon`() {
        val m = model(days = 2) { _, _, k -> if (k == 0) 0.2 to -0.1 else 0.6 to 0.3 }
        val c = currents(m)
        val out = DoubleArray(2)
        val noon0 = m.first.dateMillis
        assertTrue(c.at(lat0, lng0, noon0 + 12 * hour, out))
        assertEquals(0.4, out[0], 1e-6)
        assertEquals(0.1, out[1], 1e-6)
        assertTrue(c.at(lat0, lng0, noon0 + 6 * hour, out))
        assertEquals(0.3, out[0], 1e-6)
        assertTrue(c.at(lat0, lng0, noon0, out))
        assertEquals(0.2, out[0], 1e-6)
        // Before the first noon and after the last: none.
        assertFalse(c.at(lat0, lng0, noon0 - hour, out))
        assertFalse(c.at(lat0, lng0, noon0 + day + hour, out))
        // East and north of different days, or other points, aren't a pair.
        assertNull(Convergence.DailyCurrents.of(m.first, model(days = 3) { _, _, _ -> 0.0 to 0.0 }.second))
        assertNull(Convergence.DailyCurrents.of(m.first, null))
    }

    @Test
    fun `the model's days give lines from today to the end of its week, not before its three days`() {
        val c = currents(fadingSaddle())
        assertTrue(Convergence.covers(c, now))
        assertTrue(Convergence.covers(c, now + 7 * day))
        assertFalse(Convergence.covers(c, now + 8 * day))
        assertFalse(Convergence.covers(c, now - day))
        val d = Convergence.day(c, null, now + 2 * day, south, west, north, east)
        assertNotNull(d)
        assertTrue(d!!.fromModel)
        assertEquals(today + 2 * day + 12 * hour, d.noonMillis)
        assertTrue(d.lines.isNotEmpty())
        assertNull(Convergence.day(c, null, now - day, south, west, north, east))
    }

    @Test
    fun `without the model the forecast's currents stand in from 48 hours after its start`() {
        // The forecast's hourly currents: the same fading saddle, from 3 hours ago for 8 days.
        val grid = GeoGrid(DoubleArray(41) { south - 1.5 + it * 0.1 }, DoubleArray(41) { west - 1.5 + it * 0.1 })
        val times = LongArray(8 * 24) { now - 3 * hour + it * hour }
        val u = FloatArray(times.size * grid.size)
        val v = FloatArray(times.size * grid.size)
        for (h in times.indices) for (r in 0 until grid.rows) for (c in 0 until grid.cols) {
            val x = (grid.lngs[c] - lng0) * kmPerLng
            val y = (grid.lats[r] - lat0) * 111.195
            u[h * grid.size + grid.index(r, c)] = (perKm * x).toFloat()
            v[h * grid.size + grid.index(r, c)] = (-perKm * 40.0 * tanh(y / 40.0)).toFloat()
        }
        val f = ForecastGrid(grid, times, mapOf(ForecastField.CURRENT_U to u, ForecastField.CURRENT_V to v))
        // Today's and tomorrow's noons are too soon after the start; the day after's has 60 hours, the next the whole 3 days.
        assertNull(Convergence.forecastWindow(f, now))
        assertNull(Convergence.forecastWindow(f, now + day))
        assertEquals(60 * hour, Convergence.forecastWindow(f, now + 2 * day))
        assertEquals(72 * hour, Convergence.forecastWindow(f, now + 3 * day))
        assertNull(Convergence.forecastWindow(f, now + 9 * day))
        val d = Convergence.day(null, f, now + 3 * day, south, west, north, east)
        assertNotNull(d)
        assertFalse(d!!.fromModel)
        assertTrue(d.lines.isNotEmpty())
        assertNull(Convergence.day(null, f, now, south, west, north, east))
        // A forecast with no currents: none.
        assertNull(Convergence.forecastWindow(ForecastGrid(grid, times, emptyMap()), now + 3 * day))
    }

    @Test
    fun `the map's features name the kind, the day and where they came from, with no label`() {
        val d = Convergence.Day(listOf(Convergence.Line(doubleArrayOf(152.1, -34.0, 152.3, -34.05), true),
            Convergence.Line(doubleArrayOf(152.5, -33.9, 152.6, -33.8), false)), today + day / 2, true)
        val f = Convergence.features(d, "18 \"Dec")
        assertEquals(2, f.size)
        assertTrue(f[0], "\"kind\":\"meet1\"" in f[0] && "\"label\":\"\"" in f[0] && "\"day\":\"18 Dec\"" in f[0] && "\"from\":\"model\"" in f[0])
        assertTrue(f[1], "\"kind\":\"meet2\"" in f[1] && "[152.5000,-33.9000]" in f[1])
        // Drawn only by their own layer.
        for (k in ContourKinds.MEET) {
            assertTrue(k !in ContourKinds.LINES && k !in ContourKinds.COLD && k !in ContourKinds.FRONTS && k !in ContourKinds.EDDY_PATHS)
        }
        val json = Contours.geoJson(emptyList(), extra = f)
        assertTrue(json, json.contains("meet2"))
    }

    @Test
    fun `days worked out are kept, at most eleven, and a cancelled one isn't`() {
        val cache = Convergence.Cache()
        var made = 0
        repeat(14) { k -> cache.getOrPut("k$k") { made++; null } }
        assertEquals(14, made)
        assertEquals(11, cache.size())
        cache.getOrPut("k13") { made++; null }
        assertEquals(14, made)
        runCatching { cache.getOrPut("stop") { throw java.util.concurrent.CancellationException() } }
        // Not kept: asked again, it's worked out.
        cache.getOrPut("stop") { made++; null }
        assertEquals(15, made)
        val a = Convergence.cacheKey("spot", south, west, north, east, 1L, 9L, true, now)
        assertEquals(a, Convergence.cacheKey("spot", south, west, north, east, 1L, 9L, true, now + 20 * hour))
        assertFalse(a == Convergence.cacheKey("spot", south, west, north, east, 1L, 9L, true, now + 21 * hour + day))
        assertFalse(a == Convergence.cacheKey("spot", south - 1, west, north, east, 1L, 9L, true, now))
        assertFalse(a == Convergence.cacheKey("spot", south, west, north, east, 1L, 9L, false, now))
        // More days of the same model (a day it hadn't had came later): worked out again.
        assertFalse(a == Convergence.cacheKey("spot", south, west, north, east, 1L, 10L, true, now))
    }

    @Test
    fun `cancelled work stops`() {
        val r = runCatching {
            Convergence.ftle(currents(fadingSaddle()), south, west, north, east, Convergence.noonOf(now)) { true }
        }.exceptionOrNull()
        assertTrue("$r", r is java.util.concurrent.CancellationException)
    }

    @Test
    fun `a 180 by 180 net of particles is followed in good time`() {
        // A big saved area (about 670 km) of eddies side by side, none fast enough to carry the water off
        // the grid in 3 days: the net is capped at 180 a side, and nearly every particle is followed all the way.
        val big = Triple(-37.0, 150.5, -31.0)
        val grid = CopernicusTiles.gridOver(big.first - 1, big.second - 1, big.third + 1, 156.0, 1.0 / 12, 200)
        val days = 11
        val u = FloatArray(grid.size * days)
        val v = FloatArray(grid.size * days)
        for (k in 0 until days) for (r in 0 until grid.rows) for (c in 0 until grid.cols) {
            val x = (grid.lngs[c] - 152.75) * 92.0
            val y = (grid.lats[r] + 34.0) * 111.195
            u[k * grid.size + grid.index(r, c)] = (0.3 * kotlin.math.sin(y / 50.0) + 0.02 * k).toFloat()
            v[k * grid.size + grid.index(r, c)] = (0.3 * kotlin.math.sin(x / 50.0)).toFloat()
        }
        val start = today - 3 * day + day / 2
        val c = Convergence.DailyCurrents.of(
            SatelliteGrid(SatelliteKind.MODEL_CURRENT_U, grid, start, u, days = days),
            SatelliteGrid(SatelliteKind.MODEL_CURRENT_V, grid, start, v, days = days)
        )!!
        val t0 = System.nanoTime()
        val f = Convergence.ftle(c, big.first, big.second, big.third, 155.0, Convergence.noonOf(now))!!
        Convergence.lines(f)
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals(180, maxOf(f.grid.rows, f.grid.cols))
        assertTrue(finite(f).size > 0.9 * f.grid.size)
        println("180 a side: $ms ms")
        assertTrue("$ms ms", ms < 30_000)
    }

    @Test
    fun `the model's currents are saved and read back, a grid a day`() {
        val m = fadingSaddle()
        val area = ConditionsArea("a", "Off Sydney", south, west, north, east, now, null,
            mapOf(SatelliteKind.MODEL_CURRENT_U to m.first, SatelliteKind.MODEL_CURRENT_V to m.second))
        val bytes = ByteArrayOutputStream().also { ConditionsStore.write(area, it) }.toByteArray()
        val back = ConditionsStore.read(ByteArrayInputStream(bytes))
        for (kind in listOf(SatelliteKind.MODEL_CURRENT_U, SatelliteKind.MODEL_CURRENT_V)) {
            val g = back.satellites[kind]
            assertNotNull(g)
            assertEquals(11, g!!.days)
            assertEquals(m.first.dateMillis, g.dateMillis)
        }
        assertTrue(m.second.values.contentEquals(back.satellites.getValue(SatelliteKind.MODEL_CURRENT_V).values))
        assertNotNull(Convergence.DailyCurrents.of(back.satellites[SatelliteKind.MODEL_CURRENT_U], back.satellites[SatelliteKind.MODEL_CURRENT_V]))
        // Models, so not counted or credited as satellite maps.
        assertTrue(SatelliteKind.MODEL_CURRENT_U.isModel && SatelliteKind.MODEL_CURRENT_V.isModel)
        assertFalse(SatelliteKind.MODEL_CURRENT_U in SatelliteKind.observed)
        assertTrue(SatelliteCredits.of(back.satellites).isEmpty())
    }
}
