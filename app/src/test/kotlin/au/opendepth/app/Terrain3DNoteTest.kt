package au.opendepth.app

import au.opendepth.app.nav.DepthUnit
import org.junit.Assert.assertEquals
import org.junit.Test

class Terrain3DNoteTest {

    @Test
    fun belowDatumInMetres() {
        assertEquals("Depth 12.4 m (marked in 3D)", Terrain3DNote.describe(-12.4, DepthUnit.METRES))
    }

    @Test
    fun belowDatumInFeet() {
        assertEquals("Depth 32.8 ft (marked in 3D)", Terrain3DNote.describe(-10.0, DepthUnit.FEET))
    }

    @Test
    fun aDryingBankIsNotWrittenAsWater() {
        assertEquals("Dries 1.5 m above datum (marked in 3D)", Terrain3DNote.describe(1.5, DepthUnit.METRES))
    }

    @Test
    fun atDatum() {
        assertEquals("At datum (marked in 3D)", Terrain3DNote.describe(0.0, DepthUnit.METRES))
        assertEquals("At datum (marked in 3D)", Terrain3DNote.describe(-0.04, DepthUnit.METRES))
    }

    @Test
    fun noLevel() {
        assertEquals("Marked in 3D", Terrain3DNote.describe(Double.NaN, DepthUnit.METRES))
    }
}
