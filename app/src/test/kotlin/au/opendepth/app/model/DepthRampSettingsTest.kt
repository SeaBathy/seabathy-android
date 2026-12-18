package au.opendepth.app.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DepthRampSettingsTest {

    @Test
    fun `a range entered the wrong way round is normalised`() {
        val normalised = DepthRampSettings(shallowMetres = -100.0, deepMetres = -6.0)
            .normalised()

        assertEquals(-6.0, normalised.shallowMetres, 0.0)
        assertEquals(-100.0, normalised.deepMetres, 0.0)
    }

    @Test
    fun `an already ordered range is left alone`() {
        val settings = DepthRampSettings(shallowMetres = -10.0, deepMetres = -30.0)
        assertEquals(settings, settings.normalised())
    }

    @Test
    fun `span is the distance between the ends`() {
        assertEquals(
            94.0,
            DepthRampSettings(shallowMetres = -6.0, deepMetres = -100.0).spanMetres,
            1e-9
        )
    }

    @Test
    fun `defaults describe a usable coastal range`() {
        val defaults = DepthRampSettings()
        assertEquals("rainbow", defaults.paletteId)
        assertTrue(defaults.spanMetres > 0)
        assertFalse(defaults.invert)
        assertEquals(defaults, defaults.normalised())
    }

    @Test
    fun `default hillshade exaggeration matches the value this app used before it was adjustable`() {
        assertEquals(0.6, DepthRampSettings().hillshadeExaggeration, 0.0)
    }

    @Test
    fun `hillshade exaggeration within range is not altered`() {
        assertEquals(2.3, DepthRampSettings.coerceHillshadeExaggeration(2.3), 0.0)
    }

    @Test
    fun `hillshade exaggeration below zero is clamped to zero`() {
        assertEquals(0.0, DepthRampSettings.coerceHillshadeExaggeration(-1.0), 0.0)
    }

    @Test
    fun `hillshade exaggeration above the max is clamped to the max`() {
        assertEquals(
            DepthRampSettings.MAX_HILLSHADE_EXAGGERATION,
            DepthRampSettings.coerceHillshadeExaggeration(999.0),
            0.0
        )
    }

    @Test
    fun `the usual light is the north-west, however it is written`() {
        assertEquals(315, DepthRampSettings().lightDegrees)
        assertEquals(315, DepthRampSettings(lightFrom = 315).lightDegrees)
        assertEquals(360, DepthRampSettings(lightFrom = 360).lightDegrees)
        assertEquals(90, DepthRampSettings(lightFrom = 90).lightDegrees)
        // Out of range (a damaged save): the usual.
        assertEquals(315, DepthRampSettings(lightFrom = 400).lightDegrees)
        assertEquals(315, DepthRampSettings(lightFrom = -45).lightDegrees)
    }

    @Test
    fun `colours that only differ in following the screen are drawn alike`() {
        val ramp = DepthRampSettings(shallowMetres = -2.0, deepMetres = -40.0)
        assertTrue(ramp.drawsLike(ramp.copy(fitToScreen = true)))
        assertTrue(ramp.drawsLike(ramp.copy(lightAuto = true)))
        assertTrue(ramp.drawsLike(ramp.copy(lightFrom = 315)))
        assertTrue(ramp.drawsLike(ramp.copy(shallowMetres = -40.0, deepMetres = -2.0)))
        assertFalse(ramp.drawsLike(ramp.copy(lightFrom = 90)))
        assertFalse(ramp.drawsLike(ramp.copy(deepMetres = -41.0)))
        assertFalse(ramp.drawsLike(ramp.copy(paletteId = "ocean")))
        // But they are told apart where it matters (saved, and in the tile address).
        assertFalse(ramp == ramp.copy(fitToScreen = true))
        assertTrue(ramp.copy(fitToScreen = true).followsScreen)
        assertTrue(ramp.copy(lightAuto = true).followsScreen)
        assertFalse(ramp.followsScreen)
    }

    @Test
    fun `light directions have plain names`() {
        assertEquals("North-west", DepthRampSettings.lightName(0))
        assertEquals("North-west", DepthRampSettings.lightName(315))
        assertEquals("North", DepthRampSettings.lightName(360))
        assertEquals("South-east", DepthRampSettings.lightName(135))
        assertEquals(8, DepthRampSettings.LIGHT_CHOICES.size)
        assertTrue(DepthRampSettings.lightFromBelow(180))
        assertTrue(DepthRampSettings.lightFromBelow(135))
        assertTrue(DepthRampSettings.lightFromBelow(225))
        assertFalse(DepthRampSettings.lightFromBelow(270))
        assertFalse(DepthRampSettings.lightFromBelow(315))
    }
}
