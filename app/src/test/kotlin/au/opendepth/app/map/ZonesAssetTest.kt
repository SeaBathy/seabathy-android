package au.opendepth.app.map

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The bundled marine zones: places the zone build once got wrong, checked with the app's own ray casting. */
class ZonesAssetTest {

    private val features: List<JsonObject> by lazy {
        val file = listOf(File("src/main/assets/zones/zones.geojson"), File("app/src/main/assets/zones/zones.geojson")).first { it.exists() }
        JsonParser.parseString(file.readText()).asJsonObject.getAsJsonArray("features").map { it.asJsonObject }
    }

    private fun rings(poly: JsonArray): List<DoubleArray> = poly.map { ring ->
        val pts = ring.asJsonArray
        DoubleArray(pts.size() * 2).also { a ->
            for (k in 0 until pts.size()) {
                val c = pts[k].asJsonArray
                a[k * 2] = c[0].asDouble
                a[k * 2 + 1] = c[1].asDouble
            }
        }
    }

    private fun polygons(f: JsonObject): List<List<DoubleArray>> {
        val g = f.getAsJsonObject("geometry")
        val coords = g.getAsJsonArray("coordinates")
        return when (g.get("type").asString) {
            "Polygon" -> listOf(rings(coords))
            "MultiPolygon" -> coords.map { rings(it.asJsonArray) }
            else -> emptyList()
        }
    }

    /** The strictest class among the zones containing the point, as the tap card picks it. */
    private fun strictestAt(lat: Double, lng: Double): String {
        val rank = mapOf("gen" to 1, "lim" to 2, "nt" to 3)
        return features
            .filter { f -> polygons(f).any { NoTakeZones.inside(it, lng, lat) } }
            .map { it.getAsJsonObject("properties").get("c").asString }
            .maxByOrNull { rank[it] ?: 0 } ?: "none"
    }

    @Test
    fun `Rottnest protected areas are no-take except West End Demersal`() {
        assertEquals("nt", strictestAt(-31.9887, 115.555))     // Kingston Reef
        assertEquals("nt", strictestAt(-32.0268, 115.5235))    // Parker Point
        assertEquals("nt", strictestAt(-32.0218, 115.4955))    // Green Island
        assertEquals("lim", strictestAt(-32.0254, 115.447))    // West End Demersal
    }

    @Test
    fun `Tasmanian marine reserves are zoned from the state's own data`() {
        assertEquals("nt", strictestAt(-43.0454, 147.3442))    // Tinderbox
        assertEquals("nt", strictestAt(-41.8725, 148.3156))    // Governor Island
        assertEquals("nt", strictestAt(-42.5953, 148.0446))    // Maria Island no-take zone
        assertEquals("lim", strictestAt(-39.4726, 147.3921))   // Kent Group restricted take zone
    }

    @Test
    fun `small sanctuaries are kept and fishing zones inside them are not painted no-take`() {
        assertEquals("nt", strictestAt(-33.6296, 115.3385))    // Busselton Jetty
        assertEquals("nt", strictestAt(-34.06916, 151.13006))  // Shiprock
        assertEquals("nt", strictestAt(-20.75849, 115.32349))  // Barrow Island Marine Park
        assertEquals("lim", strictestAt(-32.7038915, 151.996758)) // Port Stephens special purpose zone
    }

    @Test
    fun `seasonal zones carry their months`() {
        val seasonal = features.map { it.getAsJsonObject("properties") }.filter { it.has("from") }
        assertTrue(seasonal.isNotEmpty())
        for (p in seasonal) {
            assertTrue(Regex("\\d\\d-\\d\\d").matches(p.get("from").asString))
            assertTrue(Regex("\\d\\d-\\d\\d").matches(p.get("to").asString))
        }
    }
}
