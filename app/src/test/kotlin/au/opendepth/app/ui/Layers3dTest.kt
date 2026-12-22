package au.opendepth.app.ui

import au.opendepth.app.model.GeoBounds
import org.junit.Assert.assertEquals
import org.junit.Test

class Layers3dTest {

    private val screen = GeoBounds(west = 150.6, south = -35.2, east = 150.9, north = -35.0)
    private val bay = GeoBounds(150.7, -35.1, 150.8, -35.05)
    private val wide = GeoBounds(150.0, -36.0, 151.0, -34.0)
    private val elsewhere = GeoBounds(115.0, -32.0, 116.0, -31.0)

    private fun names(layers: List<Pair<String, GeoBounds?>>, crosshair: Pair<Double, Double>?, on: GeoBounds? = screen) =
        Layers3d.choices(layers, on, crosshair).map { it.layer to it.underCrosshair }

    @Test
    fun `one depth layer on screen is the only choice`() {
        assertEquals(listOf("bay" to true), names(listOf("perth" to elsewhere, "bay" to bay), -35.07 to 150.75))
    }

    @Test
    fun `none on screen, or no chart yet, gives nothing to open`() {
        assertEquals(emptyList<Pair<String, Boolean>>(), names(listOf("perth" to elsewhere), -35.07 to 150.75))
        assertEquals(emptyList<Pair<String, Boolean>>(), names(listOf("bay" to bay), null, on = null))
    }

    @Test
    fun `the layer under the crosshair comes first, the rest keep their order`() {
        val west = GeoBounds(150.61, -35.15, 150.65, -35.1)
        assertEquals(
            listOf("bay" to true, "top" to false, "unknown" to false),
            names(listOf("top" to west, "unknown" to null, "bay" to bay), -35.07 to 150.75)
        )
    }

    @Test
    fun `two under the crosshair stay in stack order`() {
        assertEquals(listOf("wide" to true, "bay" to true), names(listOf("wide" to wide, "bay" to bay), -35.07 to 150.75))
    }
}
