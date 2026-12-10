package au.opendepth.app.map

import au.opendepth.app.model.ChartFineLines
import au.opendepth.app.model.ChartSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartTilesTest {

    private class Seg(val level: Int, val x1: Float, val y1: Float, val x2: Float, val y2: Float)

    private fun traced(grid: FloatArray, w: Int, h: Int, heights: DoubleArray): List<Seg> {
        val out = ArrayList<Seg>()
        ChartTiles.trace(grid, w, h, heights) { k, x1, y1, x2, y2 -> out += Seg(k, x1, y1, x2, y2) }
        return out
    }

    @Test
    fun `a slope gives a straight line where the level falls`() {
        // Heights fall from -1 (west) to -5 (east), the same in every row: a 3 m line runs north to south at x = 0.5.
        val w = 3
        val h = 3
        val grid = FloatArray(w * h) { i -> floatArrayOf(-1f, -5f, -9f)[i % w] }
        val segs = traced(grid, w, h, doubleArrayOf(-3.0))
        assertEquals(2, segs.size)
        segs.forEach {
            assertEquals(0.5f, it.x1, 1e-5f)
            assertEquals(0.5f, it.x2, 1e-5f)
        }
    }

    @Test
    fun `only the levels that cross a cell are drawn in it`() {
        val grid = floatArrayOf(-1f, -2f, -1f, -2f)
        // Of many levels only -1.5 lies between the corners.
        val heights = doubleArrayOf(-50.0, -20.0, -10.0, -1.5, -0.5, 10.0)
        val segs = traced(grid, 2, 2, heights)
        assertEquals(1, segs.size)
        assertEquals(3, segs[0].level)
    }

    @Test
    fun `cells with a missing corner draw nothing`() {
        val grid = floatArrayOf(-1f, Float.NaN, -5f, -5f)
        assertTrue(traced(grid, 2, 2, doubleArrayOf(-3.0)).isEmpty())
    }

    @Test
    fun `a saddle joins the corners its middle belongs with`() {
        // Shallow top left and bottom right, deep in the other two.
        fun pieces(shallow: Float, deep: Float) = traced(floatArrayOf(shallow, deep, deep, shallow), 2, 2, doubleArrayOf(-3.0))
        // Whether a line passes between the top left corner and the cell's middle.
        fun topLeftCutOff(segs: List<Seg>) = segs.any { (it.x1 + it.x2) / 2 < 0.5f && (it.y1 + it.y2) / 2 < 0.5f }
        // The middle is shallow (-2.5 m): the shallow corners join across it, and the deep ones are cut off.
        val bank = pieces(-1f, -4f)
        assertEquals(2, bank.size)
        assertFalse(topLeftCutOff(bank))
        // The middle is deep (-3.5 m): the shallow corners are cut off.
        val channel = pieces(-2f, -5f)
        assertEquals(2, channel.size)
        assertTrue(topLeftCutOff(channel))
    }

    @Test
    fun `a level exactly on a corner still joins up`() {
        val grid = floatArrayOf(-3f, -5f, -3f, -5f)
        val segs = traced(grid, 2, 2, doubleArrayOf(-3.0))
        // Counted as above the level: the line runs along the west edge.
        assertEquals(1, segs.size)
    }

    @Test
    fun `firstAbove finds the first level above a value`() {
        val sorted = doubleArrayOf(-10.0, -5.0, -1.0)
        assertEquals(0, ChartTiles.firstAbove(sorted, -20.0))
        assertEquals(1, ChartTiles.firstAbove(sorted, -10.0))
        assertEquals(2, ChartTiles.firstAbove(sorted, -3.0))
        assertEquals(3, ChartTiles.firstAbove(sorted, 0.0))
    }

    @Test
    fun `blur averages and keeps missing values missing`() {
        val w = 3
        val values = floatArrayOf(
            0f, 0f, 0f,
            0f, 9f, Float.NaN,
            0f, 0f, 0f
        )
        val out = ChartTiles.blur(values, w, 3, 1)
        assertTrue(out[5].isNaN())
        // Across the middle row 0 and 9 (the missing value left out), then down the column with two rows of 0.
        assertEquals(1.5f, out[4], 1e-5f)
        assertEquals(values.size, out.size)
        // Radius 0 changes nothing.
        assertTrue(ChartTiles.blur(values, w, 3, 0) === values)
    }

    @Test
    fun `soundings take the shallowest water and skip the shore`() {
        val size = 4
        val margin = 1
        val w = size + 2 * margin
        val grid = FloatArray(w * w) { -10f }
        fun put(x: Int, y: Int, v: Float) { grid[(y + margin) * w + x + margin] = v }
        put(1, 1, -2f)   // shallowest in the top-left square
        put(3, 3, 0.5f)  // dry ground in the bottom-right square
        val found = ChartTiles.soundings(grid, w, margin, size, 2)
        assertEquals(3, found.size)
        val topLeft = found.first { it.x < 2 && it.y < 2 }
        assertEquals(-2f, topLeft.height, 0f)
        assertFalse(found.any { it.x >= 2 && it.y >= 2 })
    }

    @Test
    fun `squares that don't divide the tile leave no sliver of soundings at its edge`() {
        // The phone's own sizes: five squares of 102 pixels across 512 leave 2 over.
        val w = 512 + 2
        val found = ChartTiles.soundings(FloatArray(w * w) { -10f }, w, 1, 512, 512 / 5)
        assertEquals(25, found.size)
        assertTrue(found.all { it.x < 510 && it.y < 510 })
    }

    /** Whether a point is inside the ring [p]: odd crossings to its left. */
    private fun inside(p: ChartTiles.Points, x: Double, y: Double): Boolean {
        var odd = false
        var j = p.count - 1
        for (i in 0 until p.count) {
            if ((p.y(i) > y) != (p.y(j) > y) && x < (p.x(j) - p.x(i)) * (y - p.y(i)) / (p.y(j) - p.y(i)) + p.x(i)) odd = !odd
            j = i
        }
        return odd
    }

    @Test
    fun `a shore that crosses the tile between two far points stays where it is`() {
        // Land below a line from 1000 pixels left of the tile to 3000 right of it, at a slant.
        val xs = doubleArrayOf(-1000.0, 3512.0, 3512.0, -1000.0)
        val ys = doubleArrayOf(0.0, 600.0, 9000.0, 9000.0)
        val ring = ChartTiles.ringOnTile(xs, ys, 1.0, 0.0, 0.0, -4.0, 516.0)
        for (i in 0 until ring.count) {
            assertTrue(ring.x(i) in -4.0..516.0)
            assertTrue(ring.y(i) in -4.0..516.0)
        }
        fun shore(x: Double) = (x + 1000) / 4512 * 600
        for (x in listOf(1.0, 200.0, 511.0)) {
            assertFalse(inside(ring, x, shore(x) - 0.5))
            assertTrue(inside(ring, x, shore(x) + 0.5))
        }
    }

    @Test
    fun `a tile wholly on land is all land, and one beside it has none`() {
        val xs = doubleArrayOf(-900.0, 900.0, 900.0, -900.0)
        val ys = doubleArrayOf(-900.0, -900.0, 900.0, 900.0)
        assertTrue(inside(ChartTiles.ringOnTile(xs, ys, 1.0, 0.0, 0.0, -4.0, 516.0), 256.0, 256.0))
        assertEquals(0, ChartTiles.ringOnTile(xs, ys, 1.0, 2000.0, 0.0, -4.0, 516.0).count)
    }

    @Test
    fun `land on zoomed-in tiles matches the real coastline`() {
        val coast = Coastline.parse(java.io.File("src/main/assets/${Coastline.ASSET}").readBytes())
        val random = java.util.Random(7)
        val pool = coast.rings.filter { it.x.size in 30..6000 }
        assertTrue(pool.size > 100)
        repeat(200) {
            val r = pool[random.nextInt(pool.size)]
            val i = random.nextInt(r.x.size)
            val tiles = (1 shl (14 + it % 6)).toDouble()
            val ox = Math.floor(r.x[i] * tiles) * 512
            val oy = Math.floor(r.y[i] * tiles) * 512
            val scale = tiles * 512
            val ring = ChartTiles.ringOnTile(r.x, r.y, scale, ox, oy, -4.0, 516.0)
            repeat(60) {
                val x = random.nextDouble() * 512
                val y = random.nextDouble() * 512
                assertEquals(coast.isLand((x + ox) / scale, (y + oy) / scale, listOf(r)), inside(ring, x, y))
            }
        }
    }

    @Test
    fun `colour bands look up by depth`() {
        val bands = ChartTiles.Bands.of(
            listOf(
                ChartLevels.ColourBand(Double.NEGATIVE_INFINITY, 0xFFEF73),
                ChartLevels.ColourBand(0.0, 0x9CCD00),
                ChartLevels.ColourBand(1.5, null),
                ChartLevels.ColourBand(5.0, 0x20B4FC)
            )
        )
        assertEquals(0xFFFFEF73.toInt(), bands.colourAt(-3.0))
        assertEquals(0xFF9CCD00.toInt(), bands.colourAt(0.0))
        assertEquals(0, bands.colourAt(2.0))
        assertEquals(0xFF20B4FC.toInt(), bands.colourAt(40.0))
    }

    @Test
    fun `a look has every line, deepest first`() {
        val look = ChartTiles.lookFor(ChartSpec(lines = "0.5", widerInDeep = false), shallowestMetres = 2.0, deepestMetres = -47.0)
        assertTrue(look.levels.size >= 94)
        for (i in 1 until look.heights.size) assertTrue(look.heights[i] > look.heights[i - 1])
        assertTrue(look.levels.any { it.bold })
        assertTrue(look.levels.any { !it.bold })
    }

    @Test(expected = ChartLevels.SpecError::class)
    fun `no water makes no chart`() {
        ChartTiles.lookFor(ChartSpec(), shallowestMetres = 30.0, deepestMetres = 2.0)
    }

    @Test
    fun `fine lines wait for their zoom only when asked`() {
        assertEquals(0, ChartTiles.fineFromZoom(ChartFineLines.ALWAYS))
        assertTrue(ChartTiles.fineFromZoom(ChartFineLines.CLOSE) > ChartTiles.fineFromZoom(ChartFineLines.MEDIUM))
        assertEquals(ChartFineLines.ALWAYS, ChartSpec().fineLines)
    }
}
