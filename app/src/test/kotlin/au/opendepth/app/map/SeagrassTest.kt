package au.opendepth.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import kotlin.math.PI
import kotlin.math.ln
import kotlin.math.tan

class SeagrassTest {

    @Test
    fun `the map tiles are the IMAS seagrass pictures, boxed by MapLibre`() {
        val url = Seagrass.TILES
        assertTrue(url.startsWith("https://geoserver.imas.utas.edu.au/geoserver/seamap/wms?"))
        assertTrue(url.contains("layers=seamap:SeamapAus_NBHL_seagrass"))
        assertTrue(url.contains("bbox={bbox-epsg-3857}"))
        assertTrue(url.contains("srs=EPSG:3857"))
        assertTrue(url.contains("transparent=true"))
        assertEquals(8f, Seagrass.MIN_ZOOM)
        assertEquals(14f, Seagrass.MAX_ZOOM)
    }

    @Test
    fun `a tap asks for the middle pixel of a small box round it`() {
        val lat = -27.95
        val lng = 153.45
        val url = Seagrass.featureInfoUrl(lat, lng, 12.0)
        assertTrue(url.contains("request=GetFeatureInfo"))
        assertTrue(url.contains("query_layers=seamap:SeamapAus_NBHL_seagrass"))
        assertTrue(url.contains("info_format=application/json"))
        assertTrue(url.contains("&x=50&y=50"))
        val box = url.substringAfter("&bbox=").substringBefore('&').split(',').map { it.toDouble() }
        val half = 20037508.342789244
        val x = lng / 180 * half
        val y = ln(tan(PI / 4 + Math.toRadians(lat) / 2)) / PI * half
        assertEquals(x, (box[0] + box[2]) / 2, 0.05)
        assertEquals(y, (box[1] + box[3]) / 2, 0.05)
        // 101 chart pixels at zoom 12: about 38 m each on the Mercator grid.
        assertEquals(101 * 2 * half / (512 * 4096.0), box[2] - box[0], 0.1)
        // Twice as far in, half the box.
        val closer = Seagrass.featureInfoUrl(lat, lng, 13.0).substringAfter("&bbox=").substringBefore('&').split(',').map { it.toDouble() }
        assertEquals((box[2] - box[0]) / 2, closer[2] - closer[0], 0.1)
    }

    @Test
    fun `reads the beds under the tap`() {
        val text = """{"type":"FeatureCollection","features":[{"type":"Feature","id":"SeamapAus_NBHL_seagrass.1","geometry":null,
            "properties":{"Data_BC":"Moreton Bay Seagrass 2004","Source_BC":"QLD Government / The University of Queensland","Date_BC":"2004",
            "Info_BC":"https://metadata.imas.utas.edu.au/geonetwork/srv/eng/catalog.search#/metadata/abc","Location":"Central Bay (Moreton Bay)",
            "State":"QLD","AS_BDepth":"Littoral","BC_Species":"Halophila ovalis, Zostera muelleri"}},
            {"type":"Feature","id":"SeamapAus_NBHL_seagrass.2","geometry":null,"properties":{"Data_BC":"Moreton Bay Seagrass 2004",
            "AS_BDepth":"Infralittoral","BC_Species":"Halophila ovalis, Halophila spinulosa","Info_BC":null}}],"totalFeatures":"unknown"}"""
        val patches = Seagrass.parseFeatureInfo(text)
        assertEquals(2, patches.size)
        assertEquals("Central Bay (Moreton Bay)", patches[0].location)
        assertEquals("2004", patches[0].year)
        assertNull(patches[1].link)
        val card = Seagrass.card(patches)
        assertEquals("Seagrass bed", card.title)
        assertEquals("Central Bay (Moreton Bay)", card.subtitle)
        fun row(label: String) = card.rows.firstOrNull { it.label == label }?.value
        assertEquals("Halophila ovalis, Zostera muelleri, Halophila spinulosa", row("Species"))
        assertEquals("Between the tides", row("Where"))
        assertEquals("Moreton Bay Seagrass 2004", row("Mapped by"))
        assertEquals("2004", row("Year"))
        assertEquals(FishingInfo.SEAGRASS_CREDIT, card.fine)
        assertEquals("Survey", card.link?.label)
    }

    @Test
    fun `no bed is an empty list, a broken answer an error`() {
        assertTrue(Seagrass.parseFeatureInfo("""{"type":"FeatureCollection","features":[],"totalFeatures":"unknown","numberReturned":0}""").isEmpty())
        var thrown = 0
        listOf("<html>Service unavailable</html>", """{"error":"x"}""").forEach {
            try { Seagrass.parseFeatureInfo(it) } catch (e: IOException) { thrown++ }
        }
        assertEquals(2, thrown)
    }

    @Test
    fun `offline and not answering cards say so and keep the credit`() {
        assertTrue(Seagrass.offlineCard().title.contains("online only"))
        assertTrue(Seagrass.notAnsweringCard().title.contains("not answering"))
        assertEquals(FishingInfo.SEAGRASS_CREDIT, Seagrass.offlineCard().fine)
        assertTrue(Seagrass.covers(-27.4, 153.3))
        assertFalse(Seagrass.covers(-41.3, 174.8))
    }
}
