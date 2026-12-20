package au.opendepth.app.ui

import au.opendepth.app.conditions.ColourChoice
import au.opendepth.app.conditions.PointSeries
import au.opendepth.app.conditions.SatelliteCredits
import au.opendepth.app.map.DetailMap
import au.opendepth.app.map.FishingInfo
import au.opendepth.app.map.MarineZonesController
import au.opendepth.app.map.NavMarksController
import au.opendepth.app.model.ChartInfo
import au.opendepth.app.model.LayerKind
import au.opendepth.app.model.MapCredits
import au.opendepth.app.model.OverlayLayer
import au.opendepth.app.settings.XyzTilePresets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class LayerExplainersTest {

    @Test
    fun `every sea map but None has an explainer`() {
        for (c in ColourChoice.entries) {
            if (c == ColourChoice.NONE) assertNull(LayerExplainers.forColour(c))
            else assertNotNull("no explainer for $c", LayerExplainers.forColour(c))
        }
    }

    @Test
    fun `every built-in online map has an explainer with its own credit`() {
        for (p in XyzTilePresets.ALL) {
            val e = LayerExplainers.forPreset(p.id)
            assertNotNull("no explainer for ${p.id}", e)
            assertEquals(p.attribution, e!!.credit)
            assertEquals(p.label, e.title)
        }
        assertNull(LayerExplainers.forPreset("not-a-preset"))
        assertNull(LayerExplainers.forPreset(null))
    }

    @Test
    fun `every fishing layer has an explainer and together they carry every fishing credit`() {
        val credits = LayerExplainers.FISHING_IDS.map { id ->
            val e = LayerExplainers.forFishing(id)
            assertNotNull("no explainer for $id", e)
            e!!.credit
        }
        assertEquals(FishingInfo.ALL_CREDITS.toSet(), credits.toSet())
        assertEquals(FishingInfo.ALL_CREDITS.size, credits.size)
        assertNull(LayerExplainers.forFishing("fads"))
    }

    @Test
    fun `seagrass says its one service is sometimes down`() {
        // IMAS serves it alone (checked 2026-12-20: no other official service has the layer), and it times out at times.
        val fresh = LayerExplainers.forFishing(LayerExplainers.SEAGRASS)!!.fresh
        assertTrue(fresh, fresh.contains("sometimes down"))
        assertTrue(fresh, fresh.contains("isn't answering"))
    }

    @Test
    fun `credits are the ones the chart shows`() {
        assertEquals(MarineZonesController.CREDIT, LayerExplainers.ZONES.credit)
        assertEquals(MarineZonesController.NAMES_CREDIT, LayerExplainers.NAMES.credit)
        assertEquals(MarineZonesController.RAMPS_CREDIT, LayerExplainers.RAMPS.credit)
        assertEquals(NavMarksController.CREDIT, LayerExplainers.NAV_MARKS.credit)
        assertEquals(DetailMap.CREDIT, LayerExplainers.DETAIL_MAP.credit)
        assertEquals(PointSeries.OPEN_METEO_CREDIT, LayerExplainers.forColour(ColourChoice.WIND)!!.credit)
        assertEquals(SatelliteCredits.GEO_POLAR_BLEND, LayerExplainers.forColour(ColourChoice.SEA_TEMP_BLEND)!!.credit)
        assertEquals(SatelliteCredits.COPERNICUS_OCEAN_COLOUR, LayerExplainers.forColour(ColourChoice.CHLOROPHYLL)!!.credit)
        assertEquals(SatelliteCredits.COPERNICUS_OCEAN_COLOUR, LayerExplainers.forColour(ColourChoice.WATER_CLARITY)!!.credit)
    }

    @Test
    fun `every explainer says what it is and where it comes from`() {
        val all = LayerExplainers.all()
        assertTrue(all.size >= ColourChoice.entries.size - 1 + XyzTilePresets.ALL.size + LayerExplainers.FISHING_IDS.size + 6)
        for ((what, e) in all) {
            assertTrue("$what: title", e.title.isNotBlank())
            assertTrue("$what: what", e.what.isNotBlank())
            assertTrue("$what: source", e.source.isNotBlank())
            assertTrue("$what: fresh", e.fresh.isNotBlank())
            assertTrue("$what: limits", e.limits.isNotBlank())
        }
    }

    @Test
    fun `no explainer names a map or app the project keeps out`() {
        val texts = LayerExplainers.all().flatMap { (_, e) -> listOf(e.title, e.what, e.source, e.fresh, e.limits, e.credit) } +
            GuidedTour.STEPS.flatMap { listOf(it.title, it.text) }
        for (text in texts) {
            for (word in text.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }) {
                assertFalse("a kept-out name in: $text", sha256(word.lowercase()) in KEPT_OUT)
            }
        }
    }

    @Test
    fun `the card's rows come in order and the fine print adds not for navigation where it applies`() {
        val e = LayerExplainers.ZONES
        assertEquals(listOf("What", "From", "How fresh", "Good to know"), LayerExplainers.rows(e).map { it.first })
        assertEquals("${MarineZonesController.CREDIT}\n${MapCredits.NOT_FOR_NAVIGATION_NOTE}", LayerExplainers.finePrint(e))
        assertEquals(MarineZonesController.RAMPS_CREDIT, LayerExplainers.finePrint(LayerExplainers.RAMPS))
        assertNull(LayerExplainers.finePrint(LayerExplainers.CATCHES))
    }

    @Test
    fun `layers in the drawer explain by what they are`() {
        val eox = XyzTilePresets.DEFAULT_SATELLITE
        val online = OverlayLayer("1", LayerKind.XYZ, "My satellite", eox.urlTemplate, attribution = eox.attribution)
        LayerExplainers.forLayer(online, isDepth = false).let {
            assertEquals("My satellite", it.title)
            assertEquals(eox.attribution, it.credit)
            assertEquals(LayerExplainers.forPreset(eox.id)!!.what, it.what)
        }
        // A saved copy of a built-in map: the same map, saved.
        val pack = OverlayLayer("2", LayerKind.MBTILES, "Saved satellite", "/files/a.mbtiles", attribution = eox.attribution)
        LayerExplainers.forLayer(pack, isDepth = false).let {
            assertEquals(LayerExplainers.forPreset(eox.id)!!.what, it.what)
            assertTrue(it.fresh.contains("offline"))
        }
        // Two maps share one credit (low and high tide): a pack is the one its name says, else a plain pack.
        val low = XyzTilePresets.byId("dea_tidal_low")!!
        val high = XyzTilePresets.byId("dea_tidal_high")!!
        assertEquals(low.attribution, high.attribution)
        val highPack = OverlayLayer("2h", LayerKind.MBTILES, "${high.label} saved", "/files/h.mbtiles", attribution = high.attribution)
        assertEquals(LayerExplainers.forPreset(high.id)!!.what, LayerExplainers.forLayer(highPack, isDepth = false).what)
        val unnamed = highPack.copy(name = "Coast")
        LayerExplainers.forLayer(unnamed, isDepth = false).let {
            assertTrue(it.what.contains("map pack"))
            assertEquals(high.attribution, it.credit)
        }
        val own = OverlayLayer("3", LayerKind.XYZ, "Club map", "https://example.com/{z}/{x}/{y}.png", attribution = "Club")
        LayerExplainers.forLayer(own, isDepth = false).let {
            assertEquals("Club", it.credit)
            assertTrue(it.what.contains("link"))
        }
        val depth = OverlayLayer("4", LayerKind.GEOTIFF, "Moreton Bay", "/files/m.tif", attribution = "© Commonwealth of Australia (Geoscience Australia), AusSeabed, CC BY 4.0")
        LayerExplainers.forLayer(depth, isDepth = true).let {
            assertTrue(it.what.startsWith("Depths"))
            assertTrue(it.source.contains("Australian surveys"))
            assertTrue(it.notForNavigation)
        }
        val gmrt = depth.copy(attribution = "GMRT, Global Multi-Resolution Topography (Ryan et al. 2009)")
        assertTrue(LayerExplainers.forLayer(gmrt, isDepth = true).source.contains("GMRT"))
        val picture = depth.copy(attribution = "")
        LayerExplainers.forLayer(picture, isDepth = false).let {
            assertTrue(it.what.contains("picture"))
            assertEquals("A file you loaded.", it.source)
        }
        val chart = OverlayLayer("5", LayerKind.CHART, "Chart", "/files/c.geojson", chart = ChartInfo(fromLayerName = "Moreton Bay"))
        assertTrue(LayerExplainers.forLayer(chart, isDepth = false).source.contains("Moreton Bay"))
        // Every kind has an explainer.
        for (kind in LayerKind.entries) {
            val e = LayerExplainers.forLayer(OverlayLayer("k", kind, "Layer", "/x"), isDepth = kind == LayerKind.GEOTIFF)
            assertTrue(e.what.isNotBlank() && e.source.isNotBlank())
        }
    }

    private fun sha256(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    private companion object {
        /** SHA-256 of names kept out of the app (two excluded map providers and other apps), so the test doesn't name them. */
        val KEPT_OUT = setOf(
            "0e6582c691e4dcfef8173c6338640a7bf1b1d98b7ae83e2e5647094769e8eed6",
            "bbdefa2950f49882f295b1285d4fa9dec45fc4144bfb07ee6acc68762d12c2e3",
            "b2aeabfdb682697e65c14a34579e5382e531f9a6ccf33eb09d0206a1eb214e46",
            "a324c9ace73362ba6be2d499fdc471894e8ea4ce254dc80c28a65e539d5b9062",
            "8e40c2bbb4c5e2df226aa259486457bb386cc2cffaa17b96e9188ca1b0ea8655",
            "126e57af9c77daec1e3d6e048649c8fa4a9e399384220037e53e78ad3af42929",
            "47a5a4a6a9122ed5298cdf3ca385659fb2ecf9e7e0893a98c8f717da9321ccb7",
            "32275d4050db5ae6f1000d7713350b9b09e0a2eff2c4523c49042a4447541b01"
        )
    }

    @Test
    fun `a satellite map is credited to who made the saved picture`() {
        val grid = au.opendepth.app.conditions.GeoGrid(doubleArrayOf(-34.0, -33.9), doubleArrayOf(151.3, 151.4))
        fun picture(kind: au.opendepth.app.conditions.SatelliteKind, source: String?) =
            au.opendepth.app.conditions.SatelliteGrid(kind, grid, 0L, FloatArray(4) { 1f }, source)
        val noaaChl = LayerExplainers.forColour(ColourChoice.CHLOROPHYLL, picture(au.opendepth.app.conditions.SatelliteKind.CHLOROPHYLL, null))!!
        assertFalse(noaaChl.credit.contains("moi-00279"))
        assertTrue(noaaChl.credit.contains("NOAA CoastWatch"))
        val copernicus = LayerExplainers.forColour(ColourChoice.CHLOROPHYLL, picture(au.opendepth.app.conditions.SatelliteKind.CHLOROPHYLL, "copernicus"))!!
        assertEquals(SatelliteCredits.COPERNICUS_OCEAN_COLOUR, copernicus.credit)
        val nasa = LayerExplainers.forColour(ColourChoice.WATER_CLARITY, picture(au.opendepth.app.conditions.SatelliteKind.WATER_CLARITY, "nasa"))!!
        assertTrue(nasa.credit.contains("NASA Ocean Biology"))
        assertFalse(nasa.credit.contains("moi-00279"))
        val coral = picture(au.opendepth.app.conditions.SatelliteKind.SEA_TEMP, "coraltemp")
        assertEquals(SatelliteCredits.CORAL_TEMP_SST, LayerExplainers.forColour(ColourChoice.SEA_TEMP_SATELLITE, coral)!!.credit)
        assertEquals(SatelliteCredits.CORAL_TEMP_SST, LayerExplainers.forColour(ColourChoice.SEA_TEMP_BREAKS, coral)!!.credit)
        // A picture of another kind, or none, leaves the usual credit.
        assertEquals(SatelliteCredits.COPERNICUS_OCEAN_COLOUR, LayerExplainers.forColour(ColourChoice.CHLOROPHYLL, coral)!!.credit)
        assertEquals(SatelliteCredits.MUR_SST, LayerExplainers.forColour(ColourChoice.SEA_TEMP_SATELLITE)!!.credit)
    }
}
