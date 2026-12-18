package au.opendepth.app.gdal

import au.opendepth.app.model.DepthRampSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A tile's shading kept in memory must never be served for another light. */
class GdalShadeKeyTest {

    @Test
    fun `the shading key carries the light's direction`() {
        val usual = DepthRampSettings()
        val east = usual.copy(lightFrom = 90)
        val key = GdalTileSource.shadeKey("512/11/1885/1180", east)

        assertTrue(key, key.endsWith("/90"))
        assertNotEquals(GdalTileSource.shadeKey("512/11/1885/1180", usual), key)
        // The usual light, however it is written, is the one shading.
        assertEquals(
            GdalTileSource.shadeKey("512/11/1885/1180", usual),
            GdalTileSource.shadeKey("512/11/1885/1180", usual.copy(lightFrom = 315))
        )
        // And still the strength.
        assertNotEquals(key, GdalTileSource.shadeKey("512/11/1885/1180", east.copy(hillshadeExaggeration = 2.0)))
        // Following the screen alone draws no differently.
        assertEquals(key, GdalTileSource.shadeKey("512/11/1885/1180", east.copy(lightAuto = true, fitToScreen = true)))
    }
}
