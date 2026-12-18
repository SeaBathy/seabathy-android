package au.opendepth.app.download

import au.opendepth.app.model.DataSource
import au.opendepth.app.settings.XyzTilePreset
import au.opendepth.app.settings.XyzTilePresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The BUILT-IN list on the Offline maps screen: satellite pictures saved straight from it. */
class BuiltInDownloadsTest {

    private val listed = BuiltInDownloads.builtInDownloadable().map { it.id }

    @Test
    fun `the six satellite maps worth saving are listed`() {
        assertEquals(
            setOf("eox_s2cloudless", "aims_s2_clear", "aims_s2_lowtide", "dea_tidal_low", "dea_tidal_high", "usgs_imagery"),
            listed.toSet()
        )
        assertEquals(listed.size, listed.distinct().size)
    }

    @Test
    fun `coarse daily pictures, online-only maps and street maps are left out`() {
        assertFalse(listed.contains("gibs_true_colour_n20"))
        assertFalse(listed.contains("gibs_true_colour_n21"))
        assertFalse(listed.contains("cmems_sdb_coastal"))
        assertFalse(listed.contains("openstreetmap"))
        assertFalse(listed.contains("opentopomap"))
    }

    @Test
    fun `every listed map can be saved and says where it covers`() {
        BuiltInDownloads.builtInDownloadable().forEach { p ->
            assertNull(p.label, OfflineTileDownloadController.noOfflineReason(p.urlTemplate))
            assertTrue(p.label, p.maxZoom > 9)
            assertTrue(p.label, p.coverage.isNotBlank())
        }
        fun coverage(id: String) = BuiltInDownloads.coverage(XyzTilePresets.byId(id)!!)
        assertEquals("Northern Australia and the GBR", coverage("aims_s2_clear"))
        assertEquals("Australian coast", coverage("dea_tidal_low"))
        assertEquals("USA", coverage("usgs_imagery"))
        assertEquals("World", coverage("eox_s2cloudless"))
    }

    @Test
    fun `a preset with no coverage given is taken as the world`() {
        val bare = XyzTilePreset("x", "X", "", "https://a/{z}/{x}/{y}.jpg", "credit", XyzTilePreset.Category.SATELLITE)
        assertEquals("World", BuiltInDownloads.coverage(bare))
    }

    @Test
    fun `the list follows the presets it is given`() {
        val sat = XyzTilePreset("s", "S", "", "https://a/{z}/{x}/{y}.jpg", "c", XyzTilePreset.Category.SATELLITE, maxZoom = 14)
        val daily = sat.copy(id = "d", maxZoom = 9)
        val online = sat.copy(id = "o", offline = false)
        val street = sat.copy(id = "t", category = XyzTilePreset.Category.STREET)
        assertEquals(listOf(sat), BuiltInDownloads.builtInDownloadable(listOf(sat, daily, online, street)))
    }

    @Test
    fun `a built-in download is made on the fly with the preset's link and credit`() {
        val aims = XyzTilePresets.byId("aims_s2_clear")!!
        val source = BuiltInDownloads.sourceFor(aims)
        assertEquals("preset:aims_s2_clear", source.id)
        assertEquals(aims.label, source.name)
        assertEquals(aims.urlTemplate, source.urlTemplate)
        assertEquals(aims.attribution, source.attribution)
        assertTrue(source.builtIn)
        // The area picker gets the same detail and size cap as the layer's own.
        assertEquals(14, OfflineDetail.topZoom(source.urlTemplate))
        assertEquals(30_000L, OfflineDetail.maxTiles(source.urlTemplate))
    }

    @Test
    fun `the stored built-in source is not listed twice, but a link of your own stays`() {
        val mine = DataSource("source_1", "My map", "https://example.com/{z}/{x}/{y}.png", "© Me")
        val sameAsBuiltIn = DataSource("source_2", "My EOX", DataSource.DEFAULT_PRESET.urlTemplate, "EOX")
        assertEquals(
            listOf(mine, sameAsBuiltIn),
            BuiltInDownloads.yourSources(listOf(DataSource.DEFAULT_PRESET, mine, sameAsBuiltIn))
        )
        assertEquals(emptyList<DataSource>(), BuiltInDownloads.yourSources(listOf(DataSource.DEFAULT_PRESET)))
    }
}
