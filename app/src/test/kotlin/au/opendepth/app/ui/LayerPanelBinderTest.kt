package au.opendepth.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LayerPanelBinderTest {

    @Test
    fun formatsSliderStepsAsWholePercent() {
        for (step in 0..LayerPanelBinder.OPACITY_STEPS) {
            val fraction = step.toFloat() / LayerPanelBinder.OPACITY_STEPS
            assertEquals("$step%", LayerPanelBinder.formatOpacity(fraction))
        }
    }

    @Test
    fun clampsOutOfRangeOpacity() {
        assertEquals("0%", LayerPanelBinder.formatOpacity(-0.2f))
        assertEquals("100%", LayerPanelBinder.formatOpacity(1.7f))
    }

    @Test
    fun `ABOUT sits before rename and remove, on the right`() {
        assertEquals(listOf("ABOUT", "RENAME", "REMOVE"), LayerPanelBinder.topRowLabels(stackSize = 1, about = true))
        assertEquals(
            listOf(LayerPanelBinder.UP, LayerPanelBinder.DOWN, "ABOUT", "RENAME", "REMOVE"),
            LayerPanelBinder.topRowLabels(stackSize = 3, about = true)
        )
    }

    @Test
    fun `no ABOUT chip without somewhere to show it`() {
        assertEquals(listOf("RENAME", "REMOVE"), LayerPanelBinder.topRowLabels(stackSize = 1, about = false))
        assertEquals(listOf(LayerPanelBinder.UP, LayerPanelBinder.DOWN, "RENAME", "REMOVE"), LayerPanelBinder.topRowLabels(stackSize = 2, about = false))
    }
}
