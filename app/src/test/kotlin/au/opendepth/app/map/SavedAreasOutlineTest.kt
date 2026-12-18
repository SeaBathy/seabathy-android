package au.opendepth.app.map

import au.opendepth.app.map.SavedAreasOutline.Area
import au.opendepth.app.map.SavedAreasOutline.Kind
import au.opendepth.app.map.SavedAreasOutline.TideSpot
import au.opendepth.app.model.LayerKind
import au.opendepth.app.nav.NavGeo
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedAreasOutlineTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val fmt: (Long) -> String = { if (it == now + 2 * day) "Sat 20 Dec" else "3 Mar 2027" }

    // Gold Coast: a map pack to zoom 12 and a depth layer; Sydney: sea conditions and a tide place.
    private val pack = Area(Kind.PACK, "Gold Coast", SavedAreasOutline.layerDetail(Kind.PACK, 8, 12, true), 153.3, -28.1, 153.6, -27.8, maxZoom = 12)
    private val depths = Area(Kind.DEPTH, "Seaway survey", SavedAreasOutline.layerDetail(Kind.DEPTH, null, null, false), 153.4, -28.0, 153.5, -27.9)
    private val sea = Area(Kind.SEA, "Off Sydney", SavedAreasOutline.seaDetail(now + 2 * day, now, fmt), 151.0, -34.3, 151.9, -33.6, untilMillis = now + 2 * day)
    private val tide = TideSpot("Sydney Heads", -33.84, 151.29, now + 90 * day)
    private val saved = SavedAreasOutline.Saved(listOf(pack, depths, sea), listOf(tide))

    @Test
    fun `labels say what each saved thing is`() {
        assertEquals("Gold Coast: map pack, zoom 8-12", pack.label)
        assertEquals("Seaway survey: depths (hidden)", depths.label)
        assertEquals("Off Sydney: sea conditions to Sat 20 Dec", sea.label)
        assertEquals("sea conditions, satellite only", SavedAreasOutline.seaDetail(null, now, fmt))
        assertTrue(SavedAreasOutline.seaDetail(now - day, now, fmt).startsWith("sea conditions, forecast ran out"))
        assertEquals("Sydney Heads: tides to 3 Mar 2027", SavedAreasOutline.tideLabel(tide, fmt))
        assertEquals("chart", SavedAreasOutline.layerDetail(Kind.CHART, null, null, true))
    }

    @Test
    fun `online layers are not saved`() {
        assertNull(SavedAreasOutline.kindOf(LayerKind.XYZ))
        assertEquals(Kind.PACK, SavedAreasOutline.kindOf(LayerKind.MBTILES))
        assertEquals(Kind.DEPTH, SavedAreasOutline.kindOf(LayerKind.GEOTIFF))
        assertEquals(Kind.CHART, SavedAreasOutline.kindOf(LayerKind.CHART))
    }

    @Test
    fun `the GeoJSON outlines each area and circles each tide place`() {
        val root = JsonParser.parseString(SavedAreasOutline.geoJson(saved, fmt)).asJsonObject
        val features = root.getAsJsonArray("features").map { it.asJsonObject }
        assertEquals(5, features.size)
        val kinds = features.map { it.getAsJsonObject("properties").get("k").asString }
        assertEquals(listOf("m", "m", "s", "t", "tp"), kinds)

        val ring = features[0].getAsJsonObject("geometry").getAsJsonArray("coordinates")
        assertEquals("LineString", features[0].getAsJsonObject("geometry").get("type").asString)
        assertEquals(5, ring.size())
        assertEquals(ring[0], ring[4])
        assertEquals(153.3, ring[0].asJsonArray[0].asDouble, 1e-9)
        assertEquals(-28.1, ring[0].asJsonArray[1].asDouble, 1e-9)
        assertEquals("Gold Coast: map pack, zoom 8-12", features[0].getAsJsonObject("properties").get("t").asString)

        // The tide circle is the tides' reach (50 km) round the place, and closed.
        val circle = features[3].getAsJsonObject("geometry").getAsJsonArray("coordinates").map { it.asJsonArray }
        assertEquals(circle.first(), circle.last())
        for (p in circle) {
            assertEquals(tide.reachM, NavGeo.distanceM(tide.lat, tide.lng, p[1].asDouble, p[0].asDouble), 200.0)
        }
        assertEquals("Point", features[4].getAsJsonObject("geometry").get("type").asString)
    }

    @Test
    fun `names the user typed can't break the JSON`() {
        val odd = Area(Kind.PACK, "Reef \"north\" \\ end", "map pack", 148.8, -20.4, 149.0, -20.2, maxZoom = 14)
        val root = JsonParser.parseString(SavedAreasOutline.geoJson(SavedAreasOutline.Saved(listOf(odd), emptyList()), fmt)).asJsonObject
        assertEquals("Reef \"north\" \\ end: map pack", root.getAsJsonArray("features")[0].asJsonObject.getAsJsonObject("properties").get("t").asString)
    }

    @Test
    fun `what is missing at a place`() {
        // Inside the Gold Coast pack and survey: map tiles only to zoom 12, no sea conditions or tides.
        val gc = SavedAreasOutline.here(-27.95, 153.45, saved, now)
        assertEquals(12, gc.mapMaxZoom)
        assertEquals(listOf("Seaway survey"), gc.depthNames)
        assertEquals(listOf("no saved map tiles above zoom 12", "no sea conditions", "no saved tides"), SavedAreasOutline.gaps(gc))
        assertEquals("At the crosshair: no saved map tiles above zoom 12, no sea conditions, no saved tides.",
            SavedAreasOutline.gapSentence("At the crosshair", SavedAreasOutline.gaps(gc)))

        // Off Sydney: sea conditions and tides, but no maps or depths.
        val syd = SavedAreasOutline.here(-34.0, 151.6, saved, now)
        assertEquals(now + 2 * day, syd.seaUntil)
        assertEquals(tide.untilMillis, syd.tideUntil)
        assertEquals(listOf("no saved map tiles", "no depth layer"), SavedAreasOutline.gaps(syd))

        // Once the forecast and tides have run out they don't count.
        val later = SavedAreasOutline.here(-34.0, 151.6, saved, now + 100 * day)
        assertNull(later.seaUntil)
        assertNull(later.tideUntil)

        // Everything saved.
        val full = SavedAreasOutline.Here(14, listOf("x"), now + day, now + day)
        assertTrue(SavedAreasOutline.gaps(full).isEmpty())
        assertTrue(SavedAreasOutline.gapSentence("At the boat", emptyList()).startsWith("At the boat: map tiles, depths"))
    }

    @Test
    fun `a pack whose deepest zoom isn't read yet doesn't hide a deeper one`() {
        val unread = Area(Kind.PACK, "Gold Coast detail", "map pack", 153.3, -28.1, 153.6, -27.8)
        val here = SavedAreasOutline.here(-27.95, 153.45, SavedAreasOutline.Saved(listOf(pack, unread), emptyList()), now)
        assertEquals(SavedAreasOutline.DETAIL_ZOOM, here.mapMaxZoom)
    }

    @Test
    fun `an area across the date line contains both sides`() {
        val pacific = Area(Kind.SEA, "Pacific", "sea conditions", 179.0, -31.0, -179.0, -29.0)
        assertTrue(pacific.contains(-30.0, 179.5))
        assertTrue(pacific.contains(-30.0, -179.5))
        assertTrue(!pacific.contains(-30.0, 178.0))
    }
}
