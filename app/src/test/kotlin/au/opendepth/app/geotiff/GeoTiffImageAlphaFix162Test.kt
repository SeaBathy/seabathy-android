package au.opendepth.app.geotiff

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A picture's opacity: a 16-bit or 32-bit RGB picture without an alpha band
 * must come out opaque. Its "opaque" default used to be scaled like a
 * 16-bit sample, which gave alpha 1 (0 at 32 bits): an invisible layer.
 */
class GeoTiffImageAlphaFix162Test {

    private val eightBit = 1.0
    private val sixteenBit = 255.0 / 65535.0
    private val thirtyTwoBit = 255.0 / 4294967295.0

    @Test
    fun `a picture without an alpha band is opaque whatever its bit depth`() {
        assertEquals(255, GeoTiffReader.alphaByte(null, eightBit))
        assertEquals(255, GeoTiffReader.alphaByte(null, sixteenBit))
        assertEquals(255, GeoTiffReader.alphaByte(null, thirtyTwoBit))
    }

    @Test
    fun `a real alpha sample is scaled like the colours`() {
        assertEquals(255, GeoTiffReader.alphaByte(65535.0, sixteenBit))
        assertEquals(0, GeoTiffReader.alphaByte(0.0, sixteenBit))
        assertEquals(128, GeoTiffReader.alphaByte(32896.0, sixteenBit))
        assertEquals(128, GeoTiffReader.alphaByte(128.0, eightBit))
        assertEquals(255, GeoTiffReader.alphaByte(4294967295.0, thirtyTwoBit))
    }
}
