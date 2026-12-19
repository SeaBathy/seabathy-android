package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What's drawn over the sea conditions colours: the second layer. */
class OverLayerTest {

    private val none = ArrowChoice.NONE
    private val current = ArrowChoice.CURRENT
    private val wind = ArrowChoice.WIND
    private val waves = ArrowChoice.WAVES
    private val swell = ArrowChoice.SWELL
    private val sst = SatelliteKind.SEA_TEMP
    private val below = SatelliteKind.TEMP_BELOW

    /** Each colour: the moving lines and temperature lines for each choice over it, in [OverChoice] order. */
    private val table: Map<ColourChoice, List<Pair<ArrowChoice, SatelliteKind?>>> = mapOf(
        ColourChoice.CURRENT to listOf(current to null, current to null, wind to null, waves to null, swell to null, none to sst, none to null),
        ColourChoice.WAVES to listOf(waves to null, current to null, wind to null, waves to null, swell to null, none to sst, none to null),
        ColourChoice.SWELL to listOf(swell to null, current to null, wind to null, waves to null, swell to null, none to sst, none to null),
        ColourChoice.WIND to listOf(wind to null, current to null, wind to null, waves to null, swell to null, none to sst, none to null),
        ColourChoice.SEA_TEMP_FORECAST to listOf(current to null, current to null, wind to null, waves to null, swell to null, none to sst, none to null),
        // A temperature map keeps its own lines under another forecast's moving lines.
        ColourChoice.SEA_TEMP_SATELLITE to listOf(none to sst, current to sst, wind to sst, waves to sst, swell to sst, none to sst, none to null),
        ColourChoice.SEA_TEMP_BREAKS to listOf(none to sst, current to sst, wind to sst, waves to sst, swell to sst, none to sst, none to null),
        // Temperature lines picked over the model's temperature at depth: the satellite's surface ones.
        ColourChoice.TEMP_BELOW to listOf(none to below, current to below, wind to below, waves to below, swell to below, none to sst, none to null),
        ColourChoice.CHLOROPHYLL to listOf(none to null, current to null, wind to null, waves to null, swell to null, none to sst, none to null),
        ColourChoice.SEA_LEVEL to listOf(none to null, current to null, wind to null, waves to null, swell to null, none to sst, none to null),
        ColourChoice.SALINITY to listOf(none to null, current to null, wind to null, waves to null, swell to null, none to sst, none to null),
        ColourChoice.WATER_CLARITY to listOf(none to null, current to null, wind to null, waves to null, swell to null, none to sst, none to null),
        // The day and night blend and the hourly passes have no lines of their own: the satellite's surface ones when picked.
        ColourChoice.SEA_TEMP_BLEND to listOf(none to null, current to null, wind to null, waves to null, swell to null, none to sst, none to null),
        ColourChoice.SEA_TEMP_HOURLY to listOf(none to null, current to null, wind to null, waves to null, swell to null, none to sst, none to null),
        ColourChoice.NONE to listOf(current to null, current to null, wind to null, waves to null, swell to null, none to sst, none to null)
    )

    @Test
    fun `every colour with every choice over it gives the expected lines`() {
        assertEquals(ColourChoice.entries.toSet(), table.keys)
        for ((colour, row) in table) {
            assertEquals(OverChoice.entries.size, row.size)
            OverChoice.entries.forEachIndexed { i, over ->
                assertEquals("$colour + $over moving lines", row[i].first, over.flow(colour))
                assertEquals("$colour + $over temperature lines", row[i].second, over.tempLinesFrom(colour))
            }
        }
    }

    @Test
    fun `matching lines are the lines before 1_6_4`() {
        for (colour in ColourChoice.entries) assertEquals(ArrowChoice.SAME.resolve(colour), OverChoice.MATCHING.flow(colour))
        assertEquals(OverChoice.MATCHING, OverChoice.of(null))
        assertEquals(OverChoice.MATCHING, OverChoice.of("SOMETHING_ELSE"))
        assertEquals(OverChoice.SWELL, OverChoice.of("SWELL"))
    }

    @Test
    fun `temperature lines picked come on even with their own setting off`() {
        assertEquals(-1.0, OverChoice.TEMP_LINES.contourStep(0.0), 0.0)
        assertEquals(0.5, OverChoice.TEMP_LINES.contourStep(0.5), 0.0)
        assertEquals(0.0, OverChoice.MATCHING.contourStep(0.0), 0.0)
        assertEquals(-1.0, OverChoice.CURRENT.contourStep(-1.0), 0.0)
    }

    @Test
    fun `the band's edges only over the temperature map it is for`() {
        assertTrue(OverChoice.MATCHING.bandEdges(ColourChoice.SEA_TEMP_SATELLITE))
        assertTrue(OverChoice.TEMP_LINES.bandEdges(ColourChoice.SEA_TEMP_SATELLITE))
        assertTrue(OverChoice.CURRENT.bandEdges(ColourChoice.TEMP_BELOW))
        assertFalse(OverChoice.TEMP_LINES.bandEdges(ColourChoice.WAVES))
        assertFalse(OverChoice.TEMP_LINES.bandEdges(ColourChoice.TEMP_BELOW))
        assertFalse(OverChoice.NONE.bandEdges(ColourChoice.SEA_TEMP_SATELLITE))
    }

    @Test
    fun `the lines are worked out again when the choice over the colours changes`() {
        val keys = OverChoice.entries.map { OverLayer.linesKey("spot", 1_000L, ColourChoice.WAVES, it, "-1.0:null") }
        assertEquals(keys.size, keys.toSet().size)
        assertNotEquals(
            OverLayer.linesKey("spot", 1_000L, ColourChoice.SEA_TEMP_SATELLITE, OverChoice.MATCHING, "a"),
            OverLayer.linesKey("spot", 1_000L, ColourChoice.SEA_TEMP_SATELLITE, OverChoice.NONE, "a")
        )
        assertEquals(
            OverLayer.linesKey("spot", 1_000L, ColourChoice.WAVES, OverChoice.TEMP_LINES, "a"),
            OverLayer.linesKey("spot", 1_000L, ColourChoice.WAVES, OverChoice.TEMP_LINES, "a")
        )
        assertNotEquals(
            OverLayer.linesKey("spot", 1_000L, ColourChoice.WAVES, OverChoice.TEMP_LINES, "a"),
            OverLayer.linesKey("spot", 2_000L, ColourChoice.WAVES, OverChoice.TEMP_LINES, "a")
        )
    }

    @Test
    fun `the card names both dates for forecast lines over a satellite picture`() {
        assertEquals(
            "Sea temperature, satellite 16 Dec · current flow Tue 14:00",
            OverLayer.bothDates(ColourChoice.SEA_TEMP_SATELLITE.label, "satellite", "16 Dec", ArrowChoice.CURRENT.short, "Tue 14:00")
        )
        assertEquals(
            "Temperature 50 m down, model 18 Dec · wind flow Fri 06:00 (hindcast)",
            OverLayer.bothDates("Temperature 50 m down (model)", "model", "18 Dec", ArrowChoice.WIND.short, "Fri 06:00 (hindcast)")
        )
        assertEquals(" · temperature lines: satellite 16 Dec", OverLayer.tempLinesNote(OverChoice.TEMP_LINES, ColourChoice.WAVES, "16 Dec"))
        // Over the satellite temperature map they're its own lines: nothing more to say.
        assertEquals("", OverLayer.tempLinesNote(OverChoice.TEMP_LINES, ColourChoice.SEA_TEMP_SATELLITE, "16 Dec"))
        assertEquals("", OverLayer.tempLinesNote(OverChoice.MATCHING, ColourChoice.WAVES, "16 Dec"))
        assertEquals("", OverLayer.tempLinesNote(OverChoice.TEMP_LINES, ColourChoice.WAVES, null))
    }

    @Test
    fun `a long press on a box line picks its lines`() {
        assertEquals(OverChoice.CURRENT, OverChoice.ofRow("Current", hasSeaTemp = false))
        assertEquals(OverChoice.WIND, OverChoice.ofRow("Wind", hasSeaTemp = false))
        assertEquals(OverChoice.WAVES, OverChoice.ofRow("Waves", hasSeaTemp = false))
        assertEquals(OverChoice.SWELL, OverChoice.ofRow("Swell", hasSeaTemp = false))
        assertEquals(OverChoice.TEMP_LINES, OverChoice.ofRow("Sea", hasSeaTemp = true))
        assertNull(OverChoice.ofRow("Sea", hasSeaTemp = false))
        for (row in listOf("Depth", "Water", "Tide", "Sun", "Moon")) assertNull(row, OverChoice.ofRow(row, hasSeaTemp = true))
    }

    @Test
    fun `the box marks the line of what is over the colours`() {
        assertEquals("Current", OverLayer.overRow(OverChoice.CURRENT, ColourChoice.WAVES, linesDrawn = true, colourRow = "Waves", hasSeaTemp = true))
        // Lines not drawn (direction off, no forecast): nothing marked.
        assertNull(OverLayer.overRow(OverChoice.CURRENT, ColourChoice.WAVES, linesDrawn = false, colourRow = "Waves", hasSeaTemp = true))
        // The colours' own lines: their line is marked already.
        assertNull(OverLayer.overRow(OverChoice.MATCHING, ColourChoice.WIND, linesDrawn = true, colourRow = "Wind", hasSeaTemp = true))
        assertNull(OverLayer.overRow(OverChoice.WIND, ColourChoice.WIND, linesDrawn = true, colourRow = "Wind", hasSeaTemp = true))
        // The current under the forecast sea temperature.
        assertEquals("Current", OverLayer.overRow(OverChoice.MATCHING, ColourChoice.SEA_TEMP_FORECAST, linesDrawn = true, colourRow = "Sea", hasSeaTemp = false))
        assertEquals("Sea", OverLayer.overRow(OverChoice.TEMP_LINES, ColourChoice.WAVES, linesDrawn = true, colourRow = "Waves", hasSeaTemp = true))
        assertNull(OverLayer.overRow(OverChoice.TEMP_LINES, ColourChoice.WAVES, linesDrawn = true, colourRow = "Waves", hasSeaTemp = false))
        assertNull(OverLayer.overRow(OverChoice.TEMP_LINES, ColourChoice.SEA_TEMP_SATELLITE, linesDrawn = true, colourRow = "Sea", hasSeaTemp = true))
        assertNull(OverLayer.overRow(OverChoice.NONE, ColourChoice.WAVES, linesDrawn = true, colourRow = "Waves", hasSeaTemp = true))
        assertEquals("Wind", OverLayer.overRow(OverChoice.WIND, ColourChoice.CHLOROPHYLL, linesDrawn = true, colourRow = "Sea", hasSeaTemp = true))
    }
}
