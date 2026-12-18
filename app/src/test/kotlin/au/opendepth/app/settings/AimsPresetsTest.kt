package au.opendepth.app.settings

import au.opendepth.app.download.OfflineTileDownloadController
import au.opendepth.app.download.TileSampler
import au.opendepth.app.model.MapCredit
import au.opendepth.app.model.MapCredits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** AIMS's water-tuned Sentinel-2 pictures (eAtlas map cache), offered as layers and saved offline. */
class AimsPresetsTest {

    private val clear = XyzTilePresets.byId("aims_s2_clear")!!
    private val lowTide = XyzTilePresets.byId("aims_s2_lowtide")!!

    @Test
    fun `both are satellite layers that can be saved offline, to zoom 14`() {
        listOf(clear, lowTide).forEach { p ->
            assertEquals(p.label, XyzTilePreset.Category.SATELLITE, p.category)
            assertTrue(p.label, p.offline)
            assertTrue(p.label, p.overlayOnly)
            assertEquals(p.label, 14, p.maxZoom)
            assertNull(p.label, OfflineTileDownloadController.noOfflineReason(p.urlTemplate))
            assertNull(p.label, XyzTilePresets.onlineOnly(p.urlTemplate))
        }
    }

    @Test
    fun `they cover only part of the world, so are never offered as a basemap`() {
        assertFalse(clear in XyzTilePresets.BASEMAPS)
        assertFalse(lowTide in XyzTilePresets.BASEMAPS)
        assertTrue(clear in XyzTilePresets.SATELLITE)
        assertTrue(lowTide in XyzTilePresets.SATELLITE)
    }

    @Test
    fun `labels and coverage say what and where`() {
        assertEquals("Reefs and shallows, clear water (AIMS)", clear.label)
        assertEquals("Reefs and flats at low tide (AIMS)", lowTide.label)
        assertEquals(
            "Sentinel-2 at 10 m, processed to see into clear water: reefs, sand and channels. " +
                "Northern Australia and the Great Barrier Reef. Can be saved offline",
            clear.description
        )
        assertEquals("Northern Australia and the GBR", clear.coverage)
        assertEquals("Northern Australia and the GBR", lowTide.coverage)
    }

    @Test
    fun `each carries the exact credit its eAtlas record asks for`() {
        assertEquals(
            "Contains modified Copernicus Sentinel data [2015-2024] processed by AIMS (https://doi.org/10.26274/HD2Z-KM55)",
            clear.attribution
        )
        assertEquals(
            "Contains modified Copernicus Sentinel data [2015-2024] processed by AIMS (Hammerton and Lawrey, 2024)",
            lowTide.attribution
        )
    }

    @Test
    fun `the credit stays in the short credit line on the chart`() {
        listOf(clear, lowTide).forEach { p ->
            val line = MapCredits.compactLine(listOf(MapCredit(MapCredit.Group.LAYER, p.label, p.attribution)))
            assertTrue(line, line.contains(p.attribution))
            assertFalse(line, line.contains("more"))
        }
    }

    @Test
    fun `the links are eAtlas map cache tiles with the tile numbers in`() {
        assertEquals(
            "https://maps.eatlas.org.au/maps/gwc/service/wmts/rest/nesp-mac-3:AU_NESP-MaC-3-17_AIMS_S2-comp_p15-trueColour_v2" +
                "/raster/EPSG:900913/EPSG:900913:{z}/{y}/{x}?format=image/jpeg",
            clear.urlTemplate
        )
        assertEquals(
            "https://maps.eatlas.org.au/maps/gwc/service/wmts/rest/nesp-mac-3:AU_NESP-MaC-3-17_AIMS_S2-comp_low-tide_p30-trueColour" +
                "/raster/EPSG:900913/EPSG:900913:{z}/{y}/{x}?format=image/jpeg",
            lowTide.urlTemplate
        )
        listOf(clear, lowTide).forEach { p ->
            assertTrue(XyzTilePresets.hasTileTokens(p.urlTemplate))
            assertNull(XyzTilePresets.validationError(p.urlTemplate))
        }
        // Off the Whitsundays at zoom 12: row (y) before column (x), as the WMTS REST link wants.
        assertTrue(TileSampler.urlFor(clear.urlTemplate, 12, 3742, 2284).endsWith("EPSG:900913:12/2284/3742?format=image/jpeg"))
    }
}
