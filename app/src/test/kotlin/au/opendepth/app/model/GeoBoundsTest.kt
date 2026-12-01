package au.opendepth.app.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoBoundsTest {

    private val reef = GeoBounds(west = 149.0, south = -21.0, east = 150.0, north = -20.0)

    @Test
    fun `a well formed box is valid`() {
        assertTrue(reef.isValid)
    }

    @Test
    fun `inverted or degenerate boxes are rejected`() {
        assertFalse(GeoBounds(150.0, -21.0, 149.0, -20.0).isValid)
        assertFalse(GeoBounds(149.0, -20.0, 150.0, -21.0).isValid)
        assertFalse(GeoBounds(149.0, -20.0, 149.0, -20.0).isValid)
    }

    @Test
    fun `boxes outside the world are rejected`() {
        assertFalse(GeoBounds(-181.0, -21.0, 150.0, -20.0).isValid)
        assertFalse(GeoBounds(149.0, -21.0, 181.0, -20.0).isValid)
        assertFalse(GeoBounds(149.0, -91.0, 150.0, -20.0).isValid)
        assertFalse(GeoBounds(149.0, -21.0, 150.0, 91.0).isValid)
    }

    @Test
    fun `containment includes the edges and excludes the outside`() {
        assertTrue(reef.contains(-20.5, 149.5))
        assertTrue(reef.contains(-20.0, 149.0))
        assertTrue(reef.contains(-21.0, 150.0))
        assertFalse(reef.contains(-19.9, 149.5))
        assertFalse(reef.contains(-20.5, 148.9))
    }
}
