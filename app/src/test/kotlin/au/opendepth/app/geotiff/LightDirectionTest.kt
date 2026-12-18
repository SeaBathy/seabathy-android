package au.opendepth.app.geotiff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LightDirectionTest {

    private val cols = 40
    private val rows = 30
    private val cell = 10.0

    /** Depths [cols] to a row, north row first; [depth] in metres (negative below sea level). */
    private fun grid(depth: (c: Int, r: Int) -> Float) = FloatArray(cols * rows) { i -> depth(i % cols, i / cols) }

    /** Deepening [perKm] metres in a kilometre to the east ([east] = 1) or west (-1), north (1) or south (-1). */
    private fun plane(perKm: Double, east: Int, north: Int) = grid { c, r ->
        val eastM = c * cell
        val northM = (rows - 1 - r) * cell
        (-20.0 - perKm / 1000.0 * (east * eastM + north * northM)).toFloat()
    }

    @Test
    fun `water deepening to the east is lit from the east`() {
        assertEquals(90, LightDirection.fromScreen(plane(10.0, 1, 0), cols, rows, cell, cell))
        assertEquals(90.0, LightDirection.deepeningBearing(plane(10.0, 1, 0), cols, rows, cell, cell)!!, 1e-6)
    }

    @Test
    fun `water deepening to the north is lit from the north, kept as 360`() {
        assertEquals(360, LightDirection.fromScreen(plane(10.0, 0, 1), cols, rows, cell, cell))
    }

    @Test
    fun `water deepening to the south-west is lit from the south-west`() {
        assertEquals(225, LightDirection.fromScreen(plane(10.0, -1, -1), cols, rows, cell, cell))
        assertEquals(225.0, LightDirection.deepeningBearing(plane(10.0, -1, -1), cols, rows, cell, cell)!!, 1e-6)
    }

    @Test
    fun `cells that are not square still give the true bearing`() {
        // 20 m wide, 10 m tall, deepening to the north-east as much each way on the ground.
        val values = grid { c, r -> (-20.0 - 0.01 * (c * 20.0 + (rows - 1 - r) * 10.0)).toFloat() }
        assertEquals(45.0, LightDirection.deepeningBearing(values, cols, rows, 20.0, 10.0)!!, 1e-6)
    }

    @Test
    fun `a seabed flatter than 2 m in a kilometre has no deep side`() {
        assertNull(LightDirection.fromScreen(plane(1.0, 1, 0), cols, rows, cell, cell))
        assertNull(LightDirection.fromScreen(grid { _, _ -> -12f }, cols, rows, cell, cell))
        // 2.5 m in a kilometre is enough.
        assertEquals(90, LightDirection.fromScreen(plane(2.5, 1, 0), cols, rows, cell, cell))
    }

    @Test
    fun `too little water on screen says nothing`() {
        // 49 water cells; the rest land or no data.
        val values = grid { c, r -> if (r == 0 && c < 40 || r == 1 && c < 9) -20f - c else if (c % 2 == 0) Float.NaN else 3f }
        assertNull(LightDirection.fromScreen(values, cols, rows, cell, cell))
        assertNull(LightDirection.fromScreen(FloatArray(4) { -5f }, 2, 2, cell, cell))
    }

    @Test
    fun `no data and land are left out`() {
        val east = plane(10.0, 1, 0)
        // High land along the east side (as if the shore were there) and holes: left out, the water still deepens east.
        val values = FloatArray(east.size) { i ->
            val c = i % cols
            val r = i / cols
            when {
                c >= 34 -> 60f
                (c + r) % 7 == 0 -> Float.NaN
                else -> east[i]
            }
        }
        assertEquals(90, LightDirection.fromScreen(values, cols, rows, cell, cell))
    }

    @Test
    fun `a big screen grid is looked at in steps and still reads true`() {
        val big = 900
        val values = FloatArray(big * big) { i -> (-30.0 - 0.01 * (big - 1 - i / big) * 5.0).toFloat() }
        assertEquals(360, LightDirection.fromScreen(values, big, big, 5.0, 5.0))
    }

    @Test
    fun `bearings snap to the nearest compass point`() {
        assertEquals(360, LightDirection.snap(22.0))
        assertEquals(45, LightDirection.snap(23.0))
        assertEquals(360, LightDirection.snap(350.0))
        assertEquals(360, LightDirection.snap(0.5))
        assertEquals(315, LightDirection.snap(330.0))
        assertEquals(180, LightDirection.snap(190.0))
    }

    @Test
    fun `the light turns only when the seabed has turned well away`() {
        // Same compass point: kept.
        assertEquals(90, LightDirection.next(90, 110.0))
        // The next point, but only 28 degrees round: kept.
        assertEquals(90, LightDirection.next(90, 118.0))
        // 35 degrees round: taken.
        assertEquals(135, LightDirection.next(90, 125.0))
        // Round past north the short way.
        assertEquals(45, LightDirection.next(315, 40.0))
        assertEquals(315, LightDirection.next(360, 330.0 - 5.0))
        // Nothing to go by: as it was, the usual north-west when none was set.
        assertEquals(90, LightDirection.next(90, null))
        assertEquals(315, LightDirection.next(0, null))
        assertEquals(315, LightDirection.next(0, 300.0))
    }

    @Test
    fun `angles between bearings go the short way round`() {
        assertEquals(20.0, LightDirection.angleBetween(350.0, 10.0), 1e-9)
        assertEquals(180.0, LightDirection.angleBetween(90.0, 270.0), 1e-9)
        assertEquals(35.0, LightDirection.angleBetween(125.0, 90.0), 1e-9)
    }
}
