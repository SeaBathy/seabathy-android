package au.opendepth.app.gdal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GdalNoDataAndSourceTest {

    @Test
    fun `float32 fill values are no data even when the file does not declare them`() {
        assertTrue(GdalDepthImporter.isNoData(-3.4028235e38f, null))
        assertTrue(GdalDepthImporter.isNoData(3.4028235e38f, null))
        assertTrue(GdalDepthImporter.isNoData(Float.NaN, null))
        assertTrue(GdalDepthImporter.isNoData(Float.NEGATIVE_INFINITY, null))
        assertFalse(GdalDepthImporter.isNoData(-12.5f, null))
        assertFalse(GdalDepthImporter.isNoData(0f, null))
    }

    @Test
    fun `the declared no data value is still honoured`() {
        assertTrue(GdalDepthImporter.isNoData(-9999f, -9999.0))
        assertFalse(GdalDepthImporter.isNoData(-9998f, -9999.0))
    }

    @Test
    fun `a picked document path gives its descriptor`() {
        assertEquals(42, GdalTileSource.descriptorOf("/vsiseabathyfd/42/survey.tif"))
        assertNull(GdalTileSource.descriptorOf("/storage/emulated/0/Download/survey.tif"))
        assertNull(GdalTileSource.descriptorOf("/vsiseabathyfd/x/survey.tif"))
    }

    @Test
    fun `a replaced file changes the source fingerprint`() {
        val transform = doubleArrayOf(148.5, 0.0001, -20.0, -0.0001)
        val before = GdalTileSource.sourceFingerprint("fd|1|2|1000|50", 4000, 3000, transform, -60.0, 2.0)
        val same = GdalTileSource.sourceFingerprint("fd|1|2|1000|50", 4000, 3000, transform.copyOf(), -60.0, 2.0)
        assertEquals(before, same)
        // Same place, new version: size and time differ.
        assertNotEquals(before, GdalTileSource.sourceFingerprint("fd|1|2|1200|90", 4000, 3000, transform, -60.0, 2.0))
        // Version unknown, but the depths differ.
        val unknownBefore = GdalTileSource.sourceFingerprint(null, 4000, 3000, transform, -60.0, 2.0)
        assertNotEquals(unknownBefore, GdalTileSource.sourceFingerprint(null, 4000, 3000, transform, -61.0, 2.0))
    }
}
