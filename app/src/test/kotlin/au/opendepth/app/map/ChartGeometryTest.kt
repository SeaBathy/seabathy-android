package au.opendepth.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

class ChartGeometryTest {

    /** A [cols] by [rows] grid of heights from [f] (x, y in cells). */
    private fun grid(cols: Int, rows: Int, f: (Int, Int) -> Double): FloatArray =
        FloatArray(cols * rows) { f(it % cols, it / cols).toFloat() }

    private fun area(polygon: ChartGeometry.Polygon): Double =
        ChartGeometry.areaUp(polygon.outer) + polygon.holes.sumOf { ChartGeometry.areaUp(it) }

    private fun bandAreas(bands: List<List<ChartGeometry.Polygon>>): List<Double> = bands.map { b -> b.sumOf { area(it) } }

    private fun shapes(values: FloatArray, cols: Int, rows: Int, levels: DoubleArray, minDip: Double = 1.0): Pair<ChartGeometry.Traced, List<List<ChartGeometry.Polygon>>> {
        val surface = ChartGeometry.Surface(values, cols, rows, levels)
        val traced = ChartGeometry.trace(surface, minDip)
        return traced to ChartGeometry.bands(traced, IntArray(levels.size) { it })
    }

    // ---------------------------------------------------------------- holes and islands

    @Test
    fun `a hole in a flat seabed is a band of its own, and a hole in the band round it`() {
        // 10 m deep in the middle of a 2 m flat.
        val values = grid(9, 9) { x, y -> -2.0 - 8.0 * maxOf(0.0, 1 - hypot(x - 4.0, y - 4.0) / 3.0) }
        val (_, bands) = shapes(values, 9, 9, doubleArrayOf(-5.0))
        assertEquals(2, bands.size)
        // Deeper than 5 m: one shape with no hole.
        assertEquals(1, bands[0].size)
        assertEquals(0, bands[0][0].holes.size)
        // Shallower: the whole grid with the deep part cut out.
        assertEquals(1, bands[1].size)
        assertEquals(1, bands[1][0].holes.size)
        val areas = bandAreas(bands)
        assertEquals(64.0, areas.sum(), 1e-9)
        assertTrue(areas[0] > 1.0 && areas[0] < 30.0)
    }

    @Test
    fun `a reef ring round a lagoon gives an island inside a hole`() {
        // Deep outside and in the lagoon; a ring of reef 1 m deep between.
        val values = grid(21, 21) { x, y ->
            val r = hypot(x - 10.0, y - 10.0)
            if (r in 4.0..7.0) -1.0 else -12.0
        }
        val (_, bands) = shapes(values, 21, 21, doubleArrayOf(-5.0))
        // Deep water: the sea outside (with the reef cut out) and the lagoon, an island in that hole.
        assertEquals(2, bands[0].size)
        assertEquals(1, bands[0].count { it.holes.size == 1 })
        assertEquals(1, bands[0].count { it.holes.isEmpty() })
        // The reef: a ring, so one shape with the lagoon as its hole.
        assertEquals(1, bands[1].size)
        assertEquals(1, bands[1][0].holes.size)
        assertEquals(400.0, bandAreas(bands).sum(), 1e-9)
    }

    @Test
    fun `outlines run anticlockwise and holes clockwise on the map`() {
        val values = grid(9, 9) { x, y -> -2.0 - 8.0 * maxOf(0.0, 1 - hypot(x - 4.0, y - 4.0) / 3.0) }
        val (_, bands) = shapes(values, 9, 9, doubleArrayOf(-5.0))
        for (band in bands) for (p in band) {
            assertTrue(ChartGeometry.areaUp(p.outer) > 0)
            for (h in p.holes) assertTrue(ChartGeometry.areaUp(h) < 0)
        }
    }

    @Test
    fun `the bands fill the grid exactly, with no gaps or overlaps, over rough seabed`() {
        val random = Random(7)
        val cols = 40
        val rows = 30
        val values = grid(cols, rows) { x, y -> -20.0 + 8 * sin(x / 4.0) + 6 * sin(y / 3.0 + x / 7.0) + random.nextGaussian() }
        val levels = doubleArrayOf(-30.0, -25.0, -20.0, -15.0, -10.0, -5.0)
        val (traced, bands) = shapes(values, cols, rows, levels)
        val areas = bandAreas(bands)
        assertEquals(((cols - 1) * (rows - 1)).toDouble(), areas.sum(), 1e-6)
        areas.forEach { assertTrue(it >= -1e-9) }
        // Simplified lines still give bands that fill the grid: both sides use the same simplified line.
        val simple = ChartGeometry.simplified(traced, 0.5)
        val simpleBands = ChartGeometry.bands(simple, IntArray(levels.size) { it })
        assertEquals(((cols - 1) * (rows - 1)).toDouble(), bandAreas(simpleBands).sum(), 1e-6)
    }

    @Test
    fun `every colour edge lies on a contour line or the edge of the depths`() {
        val cols = 30
        val rows = 25
        val values = grid(cols, rows) { x, y -> -10.0 + 7 * sin(x / 5.0) * sin(y / 4.0) }
        val levels = doubleArrayOf(-12.0, -8.0, -4.0)
        val (traced, bands) = shapes(values, cols, rows, levels)
        val onLines = HashSet<Pair<Double, Double>>()
        for (level in traced.chains) for (chain in level) for (i in 0 until chain.points) onLines += chain.xy[2 * i] to chain.xy[2 * i + 1]
        for (band in bands) for (p in band) for (ring in listOf(p.outer) + p.holes) {
            for (i in ring.indices step 2) {
                val x = ring[i]
                val y = ring[i + 1]
                val onBorder = x == 0.0 || y == 0.0 || x == cols - 1.0 || y == rows - 1.0
                assertTrue("($x, $y) is neither on a line nor the border", onBorder || (x to y) in onLines)
            }
        }
    }

    // ---------------------------------------------------------------- no depths

    @Test
    fun `cells with no depths are left out, even where two meet corner to corner`() {
        val cols = 14
        val rows = 12
        val values = grid(cols, rows) { x, y -> -3.0 - x * 0.7 - y * 0.3 }
        // A block with no depths, and two lone gaps whose cells touch only at a corner.
        for (y in 4..6) for (x in 4..6) values[y * cols + x] = Float.NaN
        values[2 * cols + 9] = Float.NaN
        values[4 * cols + 11] = Float.NaN
        val surface = ChartGeometry.Surface(values, cols, rows, doubleArrayOf(-8.0, -5.0))
        var validCells = 0
        for (r in 0 until rows - 1) for (c in 0 until cols - 1) if (surface.cellValid(r, c)) validCells++
        val traced = ChartGeometry.trace(surface)
        val bands = ChartGeometry.bands(traced, intArrayOf(0, 1))
        assertEquals(validCells.toDouble(), bandAreas(bands).sum(), 1e-9)
    }

    @Test
    fun `a depth exactly on a level does not break the shapes`() {
        val values = grid(6, 6) { x, _ -> -2.0 - x.toDouble() }
        val (_, bands) = shapes(values, 6, 6, doubleArrayOf(-5.0, -4.0))
        assertEquals(25.0, bandAreas(bands).sum(), 1e-9)
    }

    @Test
    fun `a level that crosses nothing leaves one band over everything`() {
        val values = grid(5, 5) { _, _ -> -3.0 }
        val (traced, bands) = shapes(values, 5, 5, doubleArrayOf(-10.0))
        assertTrue(traced.chains[0].isEmpty())
        assertTrue(bands[0].isEmpty())
        assertEquals(1, bands[1].size)
        assertEquals(16.0, area(bands[1][0]), 1e-9)
    }

    // ---------------------------------------------------------------- small shapes

    @Test
    fun `small dips are left out but small shoals are always kept`() {
        val cols = 30
        val rows = 15
        // A 10 m flat with a one-cell hole to 20 m and a one-cell shoal to 2 m.
        val values = grid(cols, rows) { x, y ->
            when {
                x == 7 && y == 7 -> -20.0
                x == 22 && y == 7 -> -2.0
                else -> -10.0
            }
        }
        val levels = doubleArrayOf(-15.0, -5.0)
        val kept = ChartGeometry.trace(ChartGeometry.Surface(values, cols, rows, levels), minDipCells = 4.0)
        assertEquals(0, kept.chains[0].size)
        assertEquals(1, kept.chains[1].size)
        val all = ChartGeometry.trace(ChartGeometry.Surface(values, cols, rows, levels), minDipCells = 0.0)
        assertEquals(1, all.chains[0].size)
        // With the dip gone the bands still fill the grid.
        val bands = ChartGeometry.bands(kept, intArrayOf(0, 1))
        assertEquals(((cols - 1) * (rows - 1)).toDouble(), bandAreas(bands).sum(), 1e-9)
        assertTrue(bands[0].isEmpty())
    }

    @Test
    fun `a line that leaves the grid ends on its edge`() {
        val values = grid(10, 6) { x, _ -> -x.toDouble() * 2 }
        val (traced, _) = shapes(values, 10, 6, doubleArrayOf(-7.0))
        val line = traced.chains[0].single()
        assertTrue(!line.closed)
        val ys = listOf(line.xy[1], line.xy[line.xy.size - 1])
        assertTrue(ys.contains(0.0) && ys.contains(5.0))
        // On the line, the depths either side are 6 and 8 m: the cut is halfway.
        for (i in line.xy.indices step 2) assertEquals(3.5, line.xy[i], 1e-5)
    }

    @Test
    fun `simplifying keeps a line's ends and drops points on a straight run`() {
        val values = grid(20, 4) { x, _ -> -x.toDouble() }
        val (traced, _) = shapes(values, 20, 4, doubleArrayOf(-9.5))
        val before = traced.chains[0].single()
        val after = ChartGeometry.simplified(traced, 0.2).chains[0].single()
        assertTrue(after.points <= before.points)
        assertEquals(2, after.points)
        assertEquals(before.xy[0], after.xy[0], 0.0)
        assertEquals(before.xy[before.xy.size - 1], after.xy[after.xy.size - 1], 0.0)
        assertTrue(abs(after.xy[0] - 9.5) < 1e-9)
    }
}
