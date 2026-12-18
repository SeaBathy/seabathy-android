package au.opendepth.app.geotiff

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReliefShadingTest {

    private fun grid(cols: Int, rows: Int, depth: (c: Int, r: Int) -> Float) =
        FloatArray(cols * rows) { i -> depth(i % cols, i / cols) }

    @Test
    fun `a flat seabed is evenly lit`() {
        val shade = ReliefShading.shade(grid(5, 5) { _, _ -> -20f }, 5, 5, 10.0, 10.0, 0.6)!!
        assertTrue(shade.all { kotlin.math.abs(it - shade[0]) < 1e-6 })
    }

    @Test
    fun `slopes facing the north-west light are brighter than those facing away`() {
        // A ridge running north-south: its west face looks towards the light, its east face away.
        val values = grid(9, 5) { c, _ -> -20f + 6f - kotlin.math.abs(c - 4) * 1.5f }
        val shade = ReliefShading.shade(values, 9, 5, 10.0, 10.0, 0.6)!!
        val westFace = shade[2 * 9 + 2]
        val eastFace = shade[2 * 9 + 6]
        assertTrue("west=$westFace east=$eastFace", westFace > eastFace)
    }

    @Test
    fun `a stronger setting gives more contrast`() {
        val values = grid(9, 5) { c, _ -> -20f - c * 0.5f }
        val weak = ReliefShading.shade(values, 9, 5, 10.0, 10.0, 0.2)!![2 * 9 + 4]
        val strong = ReliefShading.shade(values, 9, 5, 10.0, 10.0, 2.0)!![2 * 9 + 4]
        val flat = ReliefShading.shade(grid(9, 5) { _, _ -> -20f }, 9, 5, 10.0, 10.0, 2.0)!![0]
        assertTrue(kotlin.math.abs(strong - flat) > kotlin.math.abs(weak - flat))
    }

    @Test
    fun `no-data cells stay unshaded and zero strength turns shading off`() {
        val values = grid(4, 4) { c, r -> if (c == 1 && r == 1) Float.NaN else -10f - c }
        val shade = ReliefShading.shade(values, 4, 4, 10.0, 10.0, 1.0)!!
        assertEquals(1f, shade[1 * 4 + 1], 0f)
        assertNull(ReliefShading.shade(values, 4, 4, 10.0, 10.0, 0.0))
        // Whatever the light.
        assertNull(ReliefShading.shade(values, 4, 4, 10.0, 10.0, 0.0, lightFromDegrees = 90.0))
    }

    /** A rough seabed: bumps, a channel, a hole with no data, and a drop at the edge. */
    private val rough = grid(23, 17) { c, r ->
        when {
            c == 7 && r == 9 -> Float.NaN
            else -> (-30.0 + 4 * kotlin.math.sin(c * 0.7) * kotlin.math.cos(r * 0.45) - (if (c in 11..13) 3.0 else 0.0) - r * 0.3).toFloat()
        }
    }

    @Test
    fun `the usual light shades exactly as before, cell for cell`() {
        for (strength in listOf(0.3, 0.6, 2.5, 5.0)) {
            val before = shadedAsBefore(rough, 23, 17, 12.0, 9.0, strength)
            val now = ReliefShading.shade(rough, 23, 17, 12.0, 9.0, strength)!!
            val named = ReliefShading.shade(rough, 23, 17, 12.0, 9.0, strength, lightFromDegrees = 315.0, altitudeDegrees = 45.0)!!
            for (i in before.indices) {
                assertEquals("cell $i at $strength", before[i].toRawBits(), now[i].toRawBits())
                assertEquals("cell $i at $strength", before[i].toRawBits(), named[i].toRawBits())
            }
        }
    }

    @Test
    fun `the light's direction is a compass bearing, north-west as before`() {
        // Worked out from the bearing rather than written down, a hair off 315 shades the same to the eye.
        val usual = ReliefShading.shade(rough, 23, 17, 12.0, 9.0, 1.0)!!
        val worked = ReliefShading.shade(rough, 23, 17, 12.0, 9.0, 1.0, lightFromDegrees = 315.0 + 1e-9)!!
        for (i in usual.indices) assertEquals("cell $i", usual[i], worked[i], 1e-5f)
    }

    @Test
    fun `a slope facing east is brighter lit from the east than from the west`() {
        // Deepening to the east: the slope faces east.
        val values = grid(9, 5) { c, _ -> -20f - c * 2f }
        val fromEast = ReliefShading.shade(values, 9, 5, 10.0, 10.0, 0.6, lightFromDegrees = 90.0)!![2 * 9 + 4]
        val fromWest = ReliefShading.shade(values, 9, 5, 10.0, 10.0, 0.6, lightFromDegrees = 270.0)!![2 * 9 + 4]
        assertTrue("east=$fromEast west=$fromWest", fromEast > fromWest)
        // And a slope facing north is brightest lit from the north.
        val north = grid(5, 9) { _, r -> -20f - (8 - r) * 2f }
        val fromNorth = ReliefShading.shade(north, 5, 9, 10.0, 10.0, 0.6, lightFromDegrees = 360.0)!![4 * 5 + 2]
        val fromSouth = ReliefShading.shade(north, 5, 9, 10.0, 10.0, 0.6, lightFromDegrees = 180.0)!![4 * 5 + 2]
        assertTrue("north=$fromNorth south=$fromSouth", fromNorth > fromSouth)
    }

    @Test
    fun `flat seabed is lit the same from any direction`() {
        val flat = grid(6, 6) { _, _ -> -15f }
        val usual = ReliefShading.shade(flat, 6, 6, 10.0, 10.0, 1.0)!![0]
        for (from in listOf(45.0, 90.0, 135.0, 180.0, 225.0, 270.0, 360.0)) {
            val shade = ReliefShading.shade(flat, 6, 6, 10.0, 10.0, 1.0, lightFromDegrees = from)!!
            assertTrue(shade.all { kotlin.math.abs(it - usual) < 1e-6 })
        }
    }

    /** The shading as written before its light could be turned: north-west, 45 degrees up. */
    private fun shadedAsBefore(values: FloatArray, cols: Int, rows: Int, cellX: Double, cellY: Double, strength: Double): FloatArray {
        val lightX = -0.5
        val lightY = 0.5
        val lightZ = 0.70710678
        val z = strength * ReliefShading.EXAGGERATION_PER_STRENGTH
        val out = FloatArray(cols * rows) { 1f }
        fun Float.orElse(f: Float) = if (isNaN()) f else this
        for (r in 0 until rows) {
            val up = kotlin.math.max(0, r - 1) * cols
            val down = kotlin.math.min(rows - 1, r + 1) * cols
            val here = r * cols
            for (c in 0 until cols) {
                val v = values[here + c]
                if (v.isNaN()) continue
                val left = values[here + kotlin.math.max(0, c - 1)].orElse(v)
                val right = values[here + kotlin.math.min(cols - 1, c + 1)].orElse(v)
                val north = values[up + c].orElse(v)
                val south = values[down + c].orElse(v)
                val dzdx = (right - left) / (2 * cellX) * z
                val dzdy = (north - south) / (2 * cellY) * z
                val lambert = (-dzdx * lightX - dzdy * lightY + lightZ) / kotlin.math.sqrt(dzdx * dzdx + dzdy * dzdy + 1.0)
                out[here + c] = kotlin.math.min(1.15, 0.45 + 0.75 * kotlin.math.max(0.0, lambert)).toFloat()
            }
        }
        return out
    }
}
