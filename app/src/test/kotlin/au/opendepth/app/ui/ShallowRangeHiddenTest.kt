package au.opendepth.app.ui

import au.opendepth.app.geotiff.DepthHistogram
import au.opendepth.app.map.OverlayLayerController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShallowRangeHiddenTest {

    /** 20-40 m seabed with a few bommies rising to -1 m (well under 1% of cells). */
    private fun seabedWithBommies(): FloatArray {
        val seabed = FloatArray(10_000) { i -> -20f - 20f * i / 9_999f }
        return seabed + floatArrayOf(-1f, -1.5f, -3f, -6f)
    }

    @Test
    fun `fit keeps the shallowest bommies in range`() {
        val values = seabedWithBommies()
        val h = DepthHistogram.of(values)!!
        val (shallow, deep) = OverlayLayerController.fitRange(-1.0, -40.0, h)
        assertTrue("shallow $shallow", shallow >= -1.0)
        assertTrue("deep $deep", deep in -41.0..-38.0)
        assertFalse(shallowWaterHidden(h, shallow, deep, showOutside = false))
    }

    @Test
    fun `a range starting below the bommies says shallow water is hidden`() {
        val h = DepthHistogram.of(seabedWithBommies())!!
        assertTrue(shallowWaterHidden(h, -19.0, -40.0, showOutside = false))
        // Shown in the end colours: nothing is hidden.
        assertFalse(shallowWaterHidden(h, -19.0, -40.0, showOutside = true))
    }

    @Test
    fun `land above sea level is not counted as hidden water`() {
        val values = FloatArray(1_000) { i -> -5f - 10f * i / 999f } + floatArrayOf(30f)
        val h = DepthHistogram.of(values)!!
        assertFalse(shallowWaterHidden(h, 0.0, -15.0, showOutside = false))
        assertTrue(shallowWaterHidden(h, -8.0, -15.0, showOutside = false))
    }

    @Test
    fun `the old fit tests still hold with an island in the survey`() {
        val shelf = FloatArray(10_000) { i -> -1f - 69f * i / 9_999f } + floatArrayOf(-890f, 154f)
        val h = DepthHistogram.of(shelf)!!
        val (shallow, deep) = OverlayLayerController.fitRange(154.0, -890.0, h)
        assertEquals(0.0, shallow, 0.0)
        assertTrue("deep $deep", deep in -71.0..-67.0)
    }
}
