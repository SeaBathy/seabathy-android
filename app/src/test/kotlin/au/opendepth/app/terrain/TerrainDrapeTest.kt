package au.opendepth.app.terrain

import au.opendepth.app.conditions.ColourChoice
import au.opendepth.app.conditions.ConditionsArea
import au.opendepth.app.conditions.ConditionsTiles
import au.opendepth.app.model.GeoBounds
import au.opendepth.app.settings.XyzTilePresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerrainDrapeTest {
    @Test
    fun `an online map the downloader would save can be saved offline, an offline pack can't be again`() {
        assertTrue(TerrainDrape("a", "My map", 0, 19, urlTemplate = "https://tiles.example.com/x/{z}/{y}/{x}").isSavable)
        assertTrue(TerrainDrape("b", "S2", 0, 14, urlTemplate = "https://tiles.maps.eox.at/x/{z}/{y}/{x}.jpg").isSavable)
        assertTrue(TerrainDrape("e", "Low tide", 0, 15, urlTemplate = XyzTilePresets.byId("dea_tidal_low")!!.urlTemplate).isSavable)
        assertFalse(TerrainDrape("d", "Pack", 0, 14).isSavable)
    }

    @Test
    fun `a map the downloader refuses isn't offered for saving`() {
        // Their servers forbid offline copies, and the satellite depths are an online-only layer.
        assertFalse(TerrainDrape("c", "OSM", 0, 19, urlTemplate = "https://tile.openstreetmap.org/{z}/{x}/{y}.png").isSavable)
        assertFalse(TerrainDrape("f", "Topo", 0, 17, urlTemplate = "https://a.tile.opentopomap.org/{z}/{x}/{y}.png").isSavable)
        assertFalse(TerrainDrape("g", "Depths", 0, 10, urlTemplate = XyzTilePresets.byId("cmems_sdb_coastal")!!.urlTemplate).isSavable)
    }

    @Test
    fun `the sea layer's drape carries its hour, covers the area and isn't saved offline`() {
        val area = ConditionsArea("gc", "Gold Coast", -28.3, 153.3, -27.6, 154.0, 0L, null, emptyMap())
        val time = 1_766_000_000_000L
        val drape = ConditionsTiles.drape(area, ColourChoice.CURRENT, time, null, "Tue 14:00", "Sea: Open-Meteo") { _, _, _ -> null }
        assertEquals("sea-CURRENT-h${time / 3_600_000L}", drape.id)
        assertEquals("Current speed, Tue 14:00", drape.label)
        assertEquals(GeoBounds(153.3, -28.3, 154.0, -27.6), drape.bounds)
        assertEquals(TerrainDrape.Group.LAYER, drape.group)
        assertEquals(3, drape.minZoom)
        assertEquals(10, drape.maxZoom)
        assertEquals("Sea: Open-Meteo", drape.attribution)
        assertTrue(drape.isOffline)
        assertFalse(drape.isSavable)
        // An hour later it's another map.
        val later = ConditionsTiles.drape(area, ColourChoice.CURRENT, time + 3_600_000L, null, "Tue 15:00", "") { _, _, _ -> null }
        assertFalse(later.id == drape.id)
    }
}
