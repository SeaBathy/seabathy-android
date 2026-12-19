package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

class ConditionsTilesTest {
    /** Off Sydney. */
    private val area = ConditionsArea("sydney", "Off Sydney", -34.6, 151.0, -33.4, 152.2, 0L, null, emptyMap())
    private val scale = ColourScale.forChoice(ColourChoice.CURRENT)

    private fun tileX(lng: Double, z: Int) = floor((lng + 180) / 360 * (1 shl z)).toInt()
    private fun tileY(lat: Double, z: Int): Int {
        val r = Math.toRadians(lat)
        return floor((1 - ln(tan(r) + 1 / kotlin.math.cos(r)) / PI) / 2 * (1 shl z)).toInt()
    }

    @Test
    fun `tile bounds are the web Mercator tile's`() {
        val world = ConditionsTiles.tileBounds(0, 0, 0)
        assertEquals(-85.0511, world[0], 1e-4)
        assertEquals(-180.0, world[1], 1e-9)
        assertEquals(85.0511, world[2], 1e-4)
        assertEquals(180.0, world[3], 1e-9)
        val southEast = ConditionsTiles.tileBounds(1, 1, 1)
        assertEquals(-85.0511, southEast[0], 1e-4)
        assertEquals(0.0, southEast[1], 1e-9)
        assertEquals(0.0, southEast[2], 1e-9)
        assertEquals(180.0, southEast[3], 1e-9)
        // The tile the usual formula puts Sydney in holds it.
        val z = 10
        val b = ConditionsTiles.tileBounds(z, tileX(151.3, z), tileY(-33.85, z))
        assertTrue(-33.85 in b[0]..b[2])
        assertTrue(151.3 in b[1]..b[3])
        assertEquals(360.0 / 1024, b[3] - b[1], 1e-9)
    }

    @Test
    fun `the window is the part of a tile the area covers`() {
        val z = 5
        val x = tileX(151.6, z)
        val y = tileY(-34.0, z)
        val win = ConditionsTiles.window(area, z, x, y)!!
        assertTrue(win.width in 1 until ConditionsTiles.SIZE)
        assertTrue(win.height in 1 until ConditionsTiles.SIZE)
        // Its edges are whole pixels just outside the area's.
        assertTrue(win.west <= area.west && win.east >= area.east)
        assertTrue(win.south <= area.south && win.north >= area.north)
        assertTrue(win.east - win.west < 1.2 + 2 * 360.0 / 32 / 256)
        // Inside the area, the whole tile.
        val inner = ConditionsTiles.window(area, 12, tileX(151.6, 12), tileY(-34.0, 12))!!
        assertEquals(0, inner.left)
        assertEquals(0, inner.top)
        assertEquals(ConditionsTiles.SIZE, inner.right)
        assertEquals(ConditionsTiles.SIZE, inner.bottom)
        // Perth's tile misses it.
        assertNull(ConditionsTiles.window(area, 8, tileX(115.5, 8), tileY(-32.0, 8)))
    }

    @Test
    fun `a uniform field is one colour over the area and clear outside it`() {
        val z = 7
        val x = tileX(151.6, z)
        val y = tileY(-34.0, z)
        val pixels = ConditionsTiles.render(area, z, x, y, scale, { _, _ -> 1.5f })!!
        assertEquals(ConditionsTiles.SIZE, pixels.width)
        assertEquals(ConditionsTiles.SIZE, pixels.height)
        val expected = scale.colour(1.5)
        val b = ConditionsTiles.tileBounds(z, x, y)
        val yTop = ConditionsPicture.mercatorY(b[2])
        val mapHeight = yTop - ConditionsPicture.mercatorY(b[0])
        var inside = 0
        for (py in 0 until pixels.height) for (px in 0 until pixels.width) {
            val lat = ConditionsPicture.latitudeOf(yTop - (py + 0.5) / pixels.height * mapHeight)
            val lng = b[1] + (px + 0.5) / pixels.width * (b[3] - b[1])
            val argb = pixels.argb[py * pixels.width + px]
            if (lat in area.south..area.north && lng in area.west..area.east) {
                assertEquals(expected, argb)
                inside++
            } else {
                assertEquals(0, argb)
            }
        }
        assertTrue(inside > 100)
        assertTrue(inside < pixels.width * pixels.height)
    }

    @Test
    fun `nothing to draw off the area or where there are no values`() {
        assertNull(ConditionsTiles.render(area, 8, tileX(115.5, 8), tileY(-32.0, 8), scale, { _, _ -> 1f }))
        assertNull(ConditionsTiles.render(area, 10, tileX(151.6, 10), tileY(-34.0, 10), scale, { _, _ -> Float.NaN }))
    }

    @Test
    fun `land in the sea mask is left clear, a shore pixel soft`() {
        val z = 10
        val x = tileX(151.6, z)
        val y = tileY(-34.0, z)
        val win = ConditionsTiles.window(area, z, x, y)!!
        // Land on the west half of the tile, a half-sea pixel row along the middle.
        val mask = ByteArray(win.width * win.height) { i ->
            val px = i % win.width
            when {
                px < win.width / 2 -> 0
                px == win.width / 2 -> 128.toByte()
                else -> 255.toByte()
            }
        }
        val pixels = ConditionsTiles.render(area, z, x, y, scale, { _, _ -> 2f }, seaMask = mask)!!
        val full = scale.colour(2.0)
        for (py in 0 until pixels.height) {
            assertEquals(0, pixels.argb[py * pixels.width + 10])
            assertEquals(full, pixels.argb[py * pixels.width + pixels.width - 10])
            val shore = pixels.argb[py * pixels.width + win.width / 2]
            assertEquals(full and 0xFFFFFF, shore and 0xFFFFFF)
            assertEquals(128, shore ushr 24)
        }
        // A mask that doesn't fit the window draws nothing rather than reading past it.
        assertNull(ConditionsTiles.render(area, z, x, y, scale, { _, _ -> 2f }, seaMask = ByteArray(3)))
    }

    @Test
    fun `values outside a target band are dimmed as on the map`() {
        val tScale = ColourScale.temperatureRange(15.0, 25.0)
        val z = 10
        val x = tileX(151.6, z)
        val y = tileY(-34.0, z)
        val inBand = ConditionsTiles.render(area, z, x, y, tScale, { _, _ -> 20f }, band = 19.0..21.0)!!
        val outBand = ConditionsTiles.render(area, z, x, y, tScale, { _, _ -> 23f }, band = 19.0..21.0)!!
        assertEquals(tScale.colour(20.0), inBand.argb[0])
        assertEquals(ConditionsPicture.dim(tScale.colour(23.0)), outBand.argb[0])
    }

    @Test
    fun `the drape is named by the hour for a forecast, by the day for a satellite map`() {
        val time = 1_766_000_000_000L
        val hour = ConditionsTiles.hourKey(ColourChoice.CURRENT, time, null)
        assertEquals(hour, ConditionsTiles.hourKey(ColourChoice.CURRENT, time + 60_000L, null))
        assertNotEquals(hour, ConditionsTiles.hourKey(ColourChoice.CURRENT, time + 3_600_000L, null))
        val day = ConditionsTiles.hourKey(ColourChoice.SEA_TEMP_SATELLITE, time, time - 86_400_000L)
        assertEquals(day, ConditionsTiles.hourKey(ColourChoice.SEA_TEMP_SATELLITE, time + 3_600_000L, time - 86_400_000L))
        // The hourly passes: a newer look the same day is a new map in 3D, not the old one's tiles.
        val passes = ConditionsTiles.hourKey(ColourChoice.SEA_TEMP_HOURLY, time, time - 3_600_000L)
        assertNotEquals(passes, ConditionsTiles.hourKey(ColourChoice.SEA_TEMP_HOURLY, time, time))
        assertEquals(passes, ConditionsTiles.hourKey(ColourChoice.SEA_TEMP_HOURLY, time + 3_600_000L, time - 3_600_000L))
        assertTrue(ConditionsTiles.drapeId(ColourChoice.CURRENT, hour).startsWith("sea-CURRENT-h"))
        assertEquals("Current speed, Tue 14:00", ConditionsTiles.label(ColourChoice.CURRENT, "Tue 14:00"))
        assertFalse(ConditionsTiles.drapeId(ColourChoice.WAVES, hour) == ConditionsTiles.drapeId(ColourChoice.CURRENT, hour))
        assertNotNull(hour)
    }
}
