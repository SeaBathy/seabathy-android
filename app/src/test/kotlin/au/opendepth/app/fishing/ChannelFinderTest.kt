package au.opendepth.app.fishing

import au.opendepth.app.map.DepthContours
import au.opendepth.app.nav.DepthUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

class ChannelFinderTest {

    private val cellMetres = 10.0

    /** Column x is at 153.5 + x/10000 degrees east, row y at -28.0 - y/10000 north (off the Gold Coast). */
    private val placement = object : DepthContours.Placement {
        override fun lng(x: Double) = 153.5 + x * 1e-4
        override fun lat(y: Double) = -28.0 - y * 1e-4
        override fun col(lng: Double) = (lng - 153.5) / 1e-4
        override fun row(lat: Double) = (-28.0 - lat) / 1e-4
    }

    private fun grid(cols: Int, rows: Int, depth: (x: Int, y: Int) -> Double): FloatArray =
        FloatArray(cols * rows) { i -> depth(i % cols, i / cols).toFloat() }

    private fun find(values: FloatArray, cols: Int, rows: Int, detail: ChannelFinder.Detail = ChannelFinder.Detail.NORMAL) =
        ChannelFinder.find(values, cols, rows, cellMetres, cellMetres, placement, detail)

    /** A valley down the middle (column 80), 40 m at its top deepening 0.1 m a row; its sides rise 0.2 m a column. */
    private fun valley(x: Int, y: Int) = -(40.0 + 0.1 * y) + 0.2 * abs(x - 80)

    private fun Pair<Double, Double>.x() = placement.col(second)
    private fun Pair<Double, Double>.y() = placement.row(first)

    @Test
    fun `a valley is one line, shallow to deep, with its depths and length`() {
        val result = find(grid(160, 160, ::valley), 160, 160)
        assertEquals(1, result.lines.size)
        val line = result.lines.single()
        val head = line.points.first()
        val end = line.points.last()
        assertEquals(80.0, head.x(), 1.5)
        assertEquals(80.0, end.x(), 1.5)
        assertTrue("runs down the valley", end.y() > head.y() + 100)
        assertEquals(159.0, end.y(), 1.0)
        assertTrue(line.startDepthM < line.endDepthM)
        assertEquals(40.0 + 0.1 * head.y(), line.startDepthM, 0.6)
        assertEquals(40.0 + 0.1 * 159, line.endDepthM, 0.6)
        assertEquals((end.y() - head.y()) * cellMetres, line.lengthM, 15.0)
        assertFalse(line.endsInHole)
        assertTrue(line.order >= 1)
        assertEquals(
            "${Math.round(line.startDepthM)} m deepening to ${Math.round(line.endDepthM)} m",
            ChannelFinder.depths(line, DepthUnit.METRES)
        )
        assertEquals("Old channel 1 (${Math.round(line.startDepthM)}-56 m)", ChannelFinder.name(1, line, DepthUnit.METRES))
        assertEquals(null, ChannelFinder.holeText(line, DepthUnit.METRES))
    }

    @Test
    fun `an even slope has no lines`() {
        assertTrue(find(grid(160, 160) { x, y -> -(20.0 + 0.1 * y + 0.05 * x) }, 160, 160).lines.isEmpty())
        assertTrue(find(grid(160, 160) { _, _ -> -30.0 }, 160, 160).lines.isEmpty())
    }

    @Test
    fun `a slope rounded to whole metres has no lines`() {
        val values = grid(160, 160) { x, y -> -Math.round(20.0 + 0.13 * y + 0.04 * x).toDouble() }
        assertTrue(find(values, 160, 160).lines.isEmpty())
        assertTrue(find(values, 160, 160, ChannelFinder.Detail.MORE).lines.isEmpty())
    }

    @Test
    fun `a hole on the valley is filled over, and the line above it ends in it`() {
        val values = grid(160, 160) { x, y ->
            val d2 = ((x - 80) * (x - 80) + (y - 80) * (y - 80)).toDouble()
            valley(x, y) - 4.0 * exp(-d2 / (2 * 3.0 * 3.0))
        }
        val lines = find(values, 160, 160).lines
        val above = lines.single { it.endsInHole }
        assertTrue(above.points.first().y() < 70)
        assertEquals(80.0, above.points.last().y(), 6.0)
        assertTrue("hole ${above.holeM}", above.holeM in 1.5..4.0)
        assertEquals(String.format(java.util.Locale.US, "Ends in a hole %.1f m deep", above.holeM), ChannelFinder.holeText(above, DepthUnit.METRES))
        // The valley goes on below the hole.
        assertTrue(lines.any { !it.endsInHole && it.points.first().y() > 80 && it.points.last().y() > 150 })
    }

    @Test
    fun `a valley ends at the edge of the depths, or at land`() {
        for (outside in listOf(Float.NaN, 2f)) {
            val values = grid(160, 160) { x, y -> if (y >= 120 && x in 50..110) outside.toDouble() else valley(x, y) }
            val line = find(values, 160, 160).lines.single()
            assertEquals(80.0, line.points.last().x(), 1.5)
            assertEquals(119.0, line.points.last().y(), 1.5)
        }
    }

    /** Valleys that wander and join, with a little noise. */
    private fun rough(cols: Int, rows: Int, seed: Long): FloatArray {
        val random = Random(seed)
        return grid(cols, rows) { x, y ->
            val across = x / 14.0 + 0.8 * sin(y / 23.0)
            -(30.0 + 0.12 * y) + 3.0 * abs(sin(across)) + 1.5 * abs(sin(x / 5.3 + y / 9.1)) + random.nextGaussian() * 0.05
        }
    }

    @Test
    fun `More finds at least as many lines as Fewer`() {
        val values = rough(200, 200, 3)
        val fewer = find(values, 200, 200, ChannelFinder.Detail.FEWER).lines
        val normal = find(values, 200, 200).lines
        val more = find(values, 200, 200, ChannelFinder.Detail.MORE).lines
        assertTrue(fewer.isNotEmpty())
        assertTrue("${fewer.size} <= ${normal.size} <= ${more.size}", fewer.size <= normal.size && normal.size <= more.size)
        assertTrue(more.size > fewer.size)
        // Main channels first.
        assertEquals(more.sortedByDescending { it.order }.map { it.order }, more.map { it.order })
    }

    @Test
    fun `two gullies joining make a second order channel`() {
        // A Y: arms from the top corners meet at the middle and run on down.
        val values = grid(160, 160) { x, y ->
            val dx = if (y >= 80) abs(x - 80.0) else minOf(abs(x - (80 - (80 - y) * 0.6)), abs(x - (80 + (80 - y) * 0.6)))
            -(30.0 + 0.1 * y) + 0.25 * dx
        }
        val lines = find(values, 160, 160, ChannelFinder.Detail.MORE).lines
        assertTrue(lines.size >= 2)
        val stem = lines.first()
        assertEquals(2, stem.order)
        assertEquals(159.0, stem.points.last().y(), 1.0)
    }

    @Test
    fun `a large grid is averaged down first`() {
        val size = 1000
        val values = grid(size, size) { x, y -> -(60.0 + 0.016 * y) + 0.08 * abs(x - 500) }
        val result = ChannelFinder.find(values, size, size, 2.0, 2.0, placement)
        assertTrue(result.cellsWorked <= ChannelFinder.MAX_SIDE * ChannelFinder.MAX_SIDE)
        assertEquals(6.0, result.cellMetres, 1e-6)
        val line = result.lines.single()
        assertEquals(500.0, line.points.first().x(), 4.0)
    }

    @Test
    fun `a search no longer wanted returns nothing`() {
        val result = ChannelFinder.find(grid(160, 160, ::valley), 160, 160, cellMetres, cellMetres, placement, cancelled = { true })
        assertTrue(result.lines.isEmpty())
    }

    @Test
    fun `lines and points are capped`() {
        val values = rough(240, 240, 5)
        val prepared = ChannelFinder.prepare(values, 240, 240, cellMetres, cellMetres, placement)!!
        val all = ChannelFinder.find(prepared, ChannelFinder.Detail.MORE).lines
        assertTrue(all.size > 3)
        assertEquals(3, ChannelFinder.find(prepared, ChannelFinder.Detail.MORE, maxLines = 3).lines.size)
        val few = ChannelFinder.find(prepared, ChannelFinder.Detail.MORE, maxPoints = 40).lines
        assertTrue(few.sumOf { it.points.size } <= 40)
    }

    @Test
    fun `only lines with a point inside the part asked for`() {
        val all = find(grid(160, 160, ::valley), 160, 160).lines
        assertEquals(1, all.size)
        val none = ChannelFinder.find(grid(160, 160, ::valley), 160, 160, cellMetres, cellMetres, placement, within = { _, lng -> lng < 153.5 + 10e-4 })
        assertTrue(none.lines.isEmpty())
    }

    @Test
    fun `a grid without depths has no lines`() {
        assertTrue(find(grid(50, 50) { _, _ -> Double.NaN }, 50, 50).lines.isEmpty())
        assertTrue(find(grid(50, 50) { _, _ -> 1.0 }, 50, 50).lines.isEmpty())
        assertTrue(ChannelFinder.find(FloatArray(1), 1, 1, cellMetres, cellMetres, placement).lines.isEmpty())
    }
}
