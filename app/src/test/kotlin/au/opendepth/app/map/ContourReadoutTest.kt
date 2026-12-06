package au.opendepth.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale
import kotlin.math.abs

class ContourReadoutTest {

    private val format: (Double) -> String = { String.format(Locale.US, "%.1f m", abs(it)) }

    @Test
    fun `shoreward of the 5 m line with the 10 m line also near never claims more than 5 m`() {
        val found = listOf(-10.0, -5.0)
        val label = ContourReadout.label(ContourReadout.shallowest(found), format)
        assertEquals("near 5.0 m contour", label)
        assertFalse(label.contains(">"))
        assertFalse(label.contains("10"))
    }

    @Test
    fun `the coastline counts as the shallow side`() {
        assertEquals(0.0, ContourReadout.shallowest(listOf(-5.0, 0.0))!!, 0.0)
        assertEquals(0.0, ContourReadout.metresOf("Contour", 0.0)!!, 0.0)
    }

    @Test
    fun `depth properties are positive down and contour heights negative down`() {
        assertEquals(-5.0, ContourReadout.metresOf("depth", 5.0)!!, 0.0)
        assertEquals(-2.5, ContourReadout.metresOf("DEPTH", 2.5)!!, 0.0)
        assertEquals(-5.0, ContourReadout.metresOf("Contour", -5.0)!!, 0.0)
        assertEquals(-2.5, ContourReadout.metresOf("contour", -2.5)!!, 0.0)
    }

    @Test
    fun `land heights are not read as depths`() {
        assertNull(ContourReadout.metresOf("Contour", 20.0))
        assertNull(ContourReadout.metresOf("depth", -3.0))
        assertNull(ContourReadout.metresOf("depth", Double.NaN))
    }

    @Test
    fun `nothing near gives no readout`() {
        assertNull(ContourReadout.shallowest(emptyList()))
        assertEquals("", ContourReadout.label(null, format))
    }
}
