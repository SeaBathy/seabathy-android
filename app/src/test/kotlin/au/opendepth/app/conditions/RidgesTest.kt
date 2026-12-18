package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.exp

class RidgesTest {

    // Off the Gold Coast, 0.01 degree cells.
    private val size = 41
    private val grid = GeoGrid(DoubleArray(size) { -28.2 + it * 0.01 }, DoubleArray(size) { 153.6 + it * 0.01 })
    private val east = DoubleArray(size * size) { 1.0 }
    private val north = DoubleArray(size * size) { 0.0 }

    /** A ridge running north-south along each of [cols], peaking at 1. */
    private fun ridgeAlong(vararg cols: Int) = DoubleArray(size * size) { i ->
        val c = i % size
        cols.maxOf { exp(-(c - it) * (c - it) / 4.0) }
    }

    @Test
    fun `a straight ridge is found as one line along its peak`() {
        val lines = Ridges.ridges(grid, ridgeAlong(20), east, north, high = 0.5, low = 0.25, minCells = 5)
        assertEquals(1, lines.size)
        val line = lines.single()
        // Every row but the grid's edges, within a cell of column 20.
        assertEquals(size - 2, line.size / 2)
        for (k in 0 until line.size / 2) assertTrue(abs(line[2 * k] - grid.lngs[20]) <= 0.01 + 1e-9)
        val lats = (0 until line.size / 2).map { line[2 * it + 1] }
        assertEquals(grid.lats[1], lats.min(), 1e-9)
        assertEquals(grid.lats[size - 2], lats.max(), 1e-9)
    }

    @Test
    fun `two parallel ridges are two lines`() {
        val lines = Ridges.ridges(grid, ridgeAlong(10, 30), east, north, high = 0.5, low = 0.25, minCells = 5)
        assertEquals(2, lines.size)
        val middles = lines.map { it[0] }.sorted()
        assertEquals(grid.lngs[10], middles[0], 0.0101)
        assertEquals(grid.lngs[30], middles[1], 0.0101)
    }

    @Test
    fun `a short ridge is dropped`() {
        val magnitude = ridgeAlong(20)
        for (i in magnitude.indices) if (i / size !in 15..20) magnitude[i] = 0.0
        assertTrue(Ridges.ridges(grid, magnitude, east, north, high = 0.5, low = 0.25, minCells = 10).isEmpty())
        // Long enough when fewer cells are asked for.
        assertEquals(1, Ridges.ridges(grid, magnitude, east, north, high = 0.5, low = 0.25, minCells = 5).size)
    }

    @Test
    fun `no ridge right beside a blank`() {
        val magnitude = ridgeAlong(20)
        for (r in 0 until size) magnitude[grid.index(r, 21)] = Double.NaN
        assertTrue(Ridges.ridges(grid, magnitude, east, north, high = 0.5, low = 0.25, minCells = 5).isEmpty())
    }

    @Test
    fun `weak ridges with no strong part are left out`() {
        val magnitude = ridgeAlong(20).map { it * 0.4 }.toDoubleArray()
        assertTrue(Ridges.ridges(grid, magnitude, east, north, high = 0.5, low = 0.25, minCells = 5).isEmpty())
    }
}
