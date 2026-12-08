package au.opendepth.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartSoundingsTest {

    @Test
    fun `each patch gets its shallowest water`() {
        // Two 2 x 2 patches side by side.
        val values = floatArrayOf(
            -5f, -3f, -8f, -9f,
            -6f, -4f, -7f, -2.5f
        )
        val soundings = ChartSoundings.pick(values, 4, 2, block = 2)
        assertEquals(2, soundings.size)
        assertEquals(3.0, soundings[0].depthMetres, 1e-6)
        assertEquals(1.0, soundings[0].x, 0.0)
        assertEquals(0.0, soundings[0].y, 0.0)
        assertEquals(2.5, soundings[1].depthMetres, 1e-6)
        assertEquals(3.0, soundings[1].x, 0.0)
        assertEquals(1.0, soundings[1].y, 0.0)
    }

    @Test
    fun `ground above the surface and cells with no depth get none`() {
        val values = floatArrayOf(
            2f, Float.NaN, -12f, -11f,
            0f, 1f, Float.NaN, -15f
        )
        val soundings = ChartSoundings.pick(values, 4, 2, block = 2)
        // The first patch is all ground or gaps: nothing there.
        assertEquals(1, soundings.size)
        assertEquals(11.0, soundings[0].depthMetres, 1e-6)
    }

    @Test
    fun `water deeper than asked for is left out`() {
        val values = floatArrayOf(-5f, -50f)
        assertEquals(1, ChartSoundings.pick(values, 2, 1, block = 1, deepestMetres = 20.0).size)
    }

    @Test
    fun `patches are sized to keep the number of soundings in hand`() {
        val block = ChartSoundings.blockFor(1400, 1400)
        assertTrue((1400 / block) * (1400 / block) <= ChartSoundings.MAX_SOUNDINGS)
        assertEquals(4, ChartSoundings.blockFor(40, 40))
    }
}
