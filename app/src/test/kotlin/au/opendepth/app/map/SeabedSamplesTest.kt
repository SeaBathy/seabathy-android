package au.opendepth.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.UnknownHostException

class SeabedSamplesTest {

    @get:Rule val temp = TemporaryFolder()

    private fun record(
        fid: String, id: String, lng: Double, lat: Double, z: Int? = -82,
        folk: String? = null, mud: Any? = null, sand: Any? = null, gravel: Any? = null, carbonate: Any? = null,
        depth: Any? = -82, date: String? = "1970-11-06Z", survey: String? = "Southern Tasman Sea"
    ): String {
        fun v(x: Any?) = when (x) { null -> "null"; is String -> "\"$x\""; else -> x.toString() }
        val coords = if (z == null) "[$lng,$lat]" else "[$lng,$lat,$z]"
        return """{"type":"Feature","id":"Seabed_Sediments_Collection.$fid","geometry":{"type":"Point","coordinates":$coords},""" +
            """"geometry_name":"SAMPLE_LOCATION","properties":{"SURVEY_NAME":${v(survey)},"SAMPLE_ID":${v(id)},""" +
            """"ACQUIRE_DATE":${v(date)},"WATER_DEPTH_M":${v(depth)},"MUD_PERCENT":${v(mud)},"SAND_PERCENT":${v(sand)},""" +
            """"GRAVEL_PERCENT":${v(gravel)},"CARBONATE_PERCENT":${v(carbonate)},"FOLK_CLASS":${v(folk)}}}"""
    }

    private fun answer(vararg features: String) =
        """{"type":"FeatureCollection","features":[${features.joinToString(",")}],"totalFeatures":${features.size},""" +
            """"crs":{"type":"name","properties":{"name":"urn:ogc:def:crs:EPSG::4283"}}}"""

    @Test
    fun `parses 3D points, nulls and depths given below the surface`() {
        val samples = SeabedSampleTiles.parse(answer(
            record("NA.1", "144/DR1470", 153.725, -27.975, folk = "S"),
            record("Sieve.2", "SS1/16GC15 0-1cm", 152.37, -33.2, z = null, mud = 28, sand = 72, gravel = 0, depth = -631, date = null, survey = null)
        ))
        assertEquals(2, samples.size)
        val gc = samples.first { it.id == "144/DR1470" }
        assertEquals(-27.975, gc.lat, 1e-9)
        assertEquals(153.725, gc.lng, 1e-9)
        assertEquals("S", gc.folk)
        assertEquals(82.0, gc.depthM!!, 1e-9)
        assertNull(gc.mud)
        assertEquals("Southern Tasman Sea", gc.survey)
        val slope = samples.first { it.id.startsWith("SS1") }
        assertEquals(631.0, slope.depthM!!, 1e-9)
        assertEquals(72.0, slope.sand!!, 1e-9)
        assertNull(slope.date)
        assertNull(slope.survey)
    }

    @Test
    fun `samples that say nothing of the seabed are dropped`() {
        val samples = SeabedSampleTiles.parse(answer(
            record("pipette.1", "A", 151.5, -34.0),
            record("NA.2", "B", 151.6, -34.1, folk = "  "),
            record("NA.3", "C", 151.7, -34.2, mud = -999, sand = 140)
        ))
        assertTrue(samples.isEmpty())
        assertTrue(SeabedSampleTiles.parse(answer()).isEmpty())
    }

    @Test
    fun `records at one spot are one sample, the top of a core first`() {
        val samples = SeabedSampleTiles.parse(answer(
            record("pipette.1", "144/DR1470", 153.725, -27.975),
            record("NA.1", "144/DR1470", 153.725, -27.975, folk = "(g)S"),
            record("Sieve.1", "144/DR1470", 153.725, -27.975, carbonate = 41.5),
            record("Sieve.2", "CORE 59-60cm", 152.0, -33.0, mud = 31, sand = 69, gravel = 0),
            record("Sieve.3", "CORE 14-15cm", 152.0, -33.0, mud = 28, sand = 72, gravel = 0)
        ))
        assertEquals(2, samples.size)
        val grab = samples.first { it.lng > 153 }
        assertEquals("(g)S", grab.folk)
        assertEquals(41.5, grab.carbonate!!, 1e-9)
        val core = samples.first { it.lng < 153 }
        assertEquals("CORE 14-15cm", core.id)
        assertEquals(28.0, core.mud!!, 1e-9)
        assertEquals(72.0, core.sand!!, 1e-9)
        assertEquals(59.0, SeabedSampleTiles.sliceDepth("CORE 59-60cm"), 1e-9)
        assertEquals(0.0, SeabedSampleTiles.sliceDepth("144/DR1470"), 1e-9)
    }

    @Test
    fun `an answer that isn't a feature collection is an error`() {
        assertThrows { SeabedSampleTiles.parse("<ServiceExceptionReport/>") }
        assertThrows { SeabedSampleTiles.parse("""{"type":"FeatureCollection"}""") }
    }

    private fun assertThrows(block: () -> Unit) {
        try {
            block()
        } catch (e: IOException) {
            return
        }
        throw AssertionError("expected an IOException")
    }

    @Test
    fun `Folk classes read as words`() {
        assertEquals("Gravelly sand", SeabedSampleTiles.folkWords("gS"))
        assertEquals("Slightly gravelly sand", SeabedSampleTiles.folkWords("(g)S"))
        assertEquals("Muddy sand", SeabedSampleTiles.folkWords("mS"))
        assertEquals("Sandy mud", SeabedSampleTiles.folkWords("sM"))
        assertEquals("Slightly gravelly sandy mud", SeabedSampleTiles.folkWords("(g)sM"))
        assertEquals("Mud", SeabedSampleTiles.folkWords(" M "))
        assertEquals("Sand", SeabedSampleTiles.folkWords("S"))
        assertEquals("Gravel", SeabedSampleTiles.folkWords("G"))
        assertEquals("Sandy gravel", SeabedSampleTiles.folkWords("sG"))
        assertEquals("Muddy sandy gravel", SeabedSampleTiles.folkWords("msG"))
        assertEquals("Calcareous sandy gravel", SeabedSampleTiles.folkWords("CALCAREOUS SANDY GRAVEL"))
        assertEquals("xQ", SeabedSampleTiles.folkWords("xQ"))
        // A one-word class is a word, not a code.
        assertEquals("Sand", SeabedSampleTiles.folkWords("SAND"))
        assertEquals("Silt", SeabedSampleTiles.folkWords("Silt"))
        assertNull(SeabedSampleTiles.folkWords(null))
        assertNull(SeabedSampleTiles.folkWords(" "))
    }

    private fun sample(folk: String? = null, mud: Double? = null, sand: Double? = null, gravel: Double? = null) =
        SeabedSampleTiles.Sample("x", -33.9, 151.4, folk = folk, mud = mud, sand = sand, gravel = gravel)

    @Test
    fun `the colour is the largest share's, else the class's main part`() {
        assertEquals("#FACC15", SeabedSampleTiles.colourOf(sample(mud = 28.0, sand = 72.0, gravel = 0.0)))
        assertEquals("#8B5E3C", SeabedSampleTiles.colourOf(sample(mud = 60.0, sand = 35.0, gravel = 5.0)))
        assertEquals("#9CA3AF", SeabedSampleTiles.colourOf(sample(mud = 10.0, sand = 30.0, gravel = 60.0)))
        // Shares win over the class.
        assertEquals(SeabedSampleTiles.Kind.GRAVEL, sample(folk = "S", gravel = 80.0).kind)
        assertEquals(SeabedSampleTiles.Kind.SAND, sample(folk = "gS").kind)
        assertEquals(SeabedSampleTiles.Kind.SAND, sample(folk = "(g)mS").kind)
        assertEquals(SeabedSampleTiles.Kind.MUD, sample(folk = "(g)sM").kind)
        assertEquals(SeabedSampleTiles.Kind.GRAVEL, sample(folk = "msG").kind)
        assertEquals(SeabedSampleTiles.Kind.MUD, sample(folk = "Z").kind)
        assertEquals(SeabedSampleTiles.Kind.GRAVEL, sample(folk = "Calcareous sandy gravel").kind)
        // One word: "Silt" isn't a sand code (its capital S), and "SAND" or "MUD" in capitals still say what they are.
        assertEquals(SeabedSampleTiles.Kind.MUD, sample(folk = "Silt").kind)
        assertEquals(SeabedSampleTiles.Kind.SAND, sample(folk = "SAND").kind)
        assertEquals(SeabedSampleTiles.Kind.MUD, sample(folk = "MUD").kind)
        assertEquals(SeabedSampleTiles.Kind.GRAVEL, sample(folk = "Gravel").kind)
        assertNull(sample(folk = "xq").kind)
        assertEquals(SeabedSampleTiles.OTHER_COLOUR, SeabedSampleTiles.colourOf(sample(folk = "xq")))
    }

    @Test
    fun `tiles stay where the samples are, nearest the middle first`() {
        val sydney = SeabedSampleTiles.tilesFor(-34.3, 150.9, -33.4, 152.2)
        assertTrue(sydney.isNotEmpty())
        sydney.forEach { t ->
            assertTrue(t.west < 152.2 && t.east > 150.9 && t.south < -33.4 && t.north > -34.3)
            assertEquals(8, t.name.substringBefore('_').toInt())
        }
        val cx = (sydney.minOf { it.x } + sydney.maxOf { it.x }) / 2.0
        val cy = (sydney.minOf { it.y } + sydney.maxOf { it.y }) / 2.0
        val d = sydney.map { (it.x - cx) * (it.x - cx) + (it.y - cy) * (it.y - cy) }
        assertEquals(d.sorted(), d)
        // Off the edges of the data: nothing.
        assertTrue(SeabedSampleTiles.tilesFor(30.0, 140.0, 35.0, 145.0).isEmpty())
        assertTrue(SeabedSampleTiles.tilesFor(-34.0, 20.0, -33.0, 21.0).isEmpty())
        // Clipped to the edge: a box past the west edge gets only tiles reaching into the data.
        SeabedSampleTiles.tilesFor(-33.0, 80.0, -31.0, 93.0).forEach { assertTrue(it.east > SeabedSampleTiles.WEST) }
    }

    @Test
    fun `a request carries only a tile's box`() {
        val tile = SeabedSampleTiles.tilesFor(-28.1, 153.3, -27.9, 153.6).first()
        val url = SeabedSampleTiles.queryUrl(tile)
        assertTrue(url.startsWith("https://warehouse.ausseabed.gov.au/geoserver/ows?service=WFS&version=1.0.0&request=GetFeature"))
        assertTrue(url.contains("typeName=ausseabed:Seabed_Sediments_Collection"))
        assertTrue(url.contains("outputFormat=application/json"))
        assertTrue(url.contains("maxFeatures=5000"))
        val bbox = url.substringAfter("&bbox=").substringBefore('&').split(',').map { it.toDouble() }
        assertEquals(listOf(tile.west, tile.south, tile.east, tile.north).map { Math.round(it * 1e6) }, bbox.map { Math.round(it * 1e6) })
    }

    @Test
    fun `the card names the class, shares, depth, date and survey`() {
        val s = SeabedSampleTiles.Sample("144/DR1473", -28.175, 153.86, folk = "gS", mud = 2.0, sand = 78.5, gravel = 19.5, carbonate = 41.0,
            depthM = 162.0, date = "1970-11-17Z", survey = "Southern Barrier Reef and Northern Tasman Sea")
        val card = SeabedSampleTiles.card(s)
        assertEquals("Gravelly sand", card.title)
        assertEquals("Seabed sample", card.badge)
        assertEquals("Southern Barrier Reef and Northern Tasman Sea", card.subtitle)
        fun row(label: String) = card.rows.firstOrNull { it.label == label }?.value
        assertEquals("19.5%", row("Gravel"))
        assertEquals("78.5%", row("Sand"))
        assertEquals("2%", row("Mud"))
        assertEquals("41%", row("Carbonate"))
        assertEquals("162 m", row("Depth"))
        assertEquals("17 Nov 1970", row("Sampled"))
        assertTrue(card.paragraphs.single().contains("can change within metres"))
        assertEquals(FishingInfo.SEABED_SAMPLES_CREDIT, card.fine)
        assertEquals("Mostly sand", SeabedSampleTiles.card(sample(mud = 20.0, sand = 80.0)).title)
        assertEquals("1985", SeabedSampleTiles.dateText("1985"))
        assertNull(SeabedSampleTiles.dateText(null))
    }

    @Test
    fun `kept tiles round trip through gzip`() {
        var fetched = 0
        val tile = SeabedSampleTiles.tilesFor(-28.1, 153.3, -27.9, 153.6).first()
        val store = SeabedSampleStore(File(temp.root, SeabedSampleStore.DIR)) { url ->
            fetched++
            assertEquals(SeabedSampleTiles.queryUrl(tile), url)
            answer(
                record("NA.1", "144/DR1470", 153.725, -27.975, folk = "(g)S", carbonate = 41.5),
                record("Sieve.2", "S2", 153.5, -28.0, z = null, mud = 5, sand = 90, gravel = 5, depth = 30, date = "1992-03-01Z")
            )
        }
        assertNull(store.cached(tile))
        val got = store.download(tile)
        assertEquals(2, got.size)
        assertTrue(store.keptBytes() > 0)
        // A fresh store (the app started again) reads the same samples from the phone.
        val again = SeabedSampleStore(File(temp.root, SeabedSampleStore.DIR)) { throw AssertionError("fetched again") }
        val kept = again.cached(tile)
        assertNotNull(kept)
        assertEquals(got.sortedBy { it.id }, kept!!.sortedBy { it.id })
        assertEquals(1, fetched)
        assertTrue(again.clear() > 0)
        assertNull(again.cached(tile))
        assertEquals(0L, again.keptBytes())
    }

    @Test
    fun `a tile with no samples is kept too`() {
        val tile = SeabedSampleTiles.Tile(235, 155)
        val store = SeabedSampleStore(temp.newFolder("s")) { answer() }
        assertTrue(store.download(tile).isEmpty())
        assertEquals(emptyList<SeabedSampleTiles.Sample>(), store.cached(tile))
    }

    @Test
    fun `the map collection has each spot once, with its colour`() {
        val a = SeabedSampleTiles.Sample("A", -33.9, 151.4, folk = "M")
        val b = SeabedSampleTiles.Sample("B", -33.8, 151.5, sand = 90.0)
        val json = SeabedSampleTiles.featureCollection(listOf(listOf(a, b), listOf(a)))
        val back = SeabedSampleTiles.parseKept(json)
        assertEquals(2, back.size)
        assertTrue(json.contains("\"col\":\"#8B5E3C\""))
        assertTrue(json.contains("\"col\":\"#FACC15\""))
    }

    @Test
    fun `offline stops the fetching at the first tile`() {
        val tiles = SeabedSampleTiles.tilesFor(-34.3, 150.9, -33.4, 152.2)
        assertTrue(tiles.size >= 2)
        var asked = 0
        val store = SeabedSampleStore(temp.newFolder("o")) { asked++; throw UnknownHostException("warehouse.ausseabed.gov.au") }
        val shown = mutableListOf<Map<String, List<SeabedSampleTiles.Sample>>>()
        val loader = SeabedSampleLoader(store)
        loader.load(tiles, current = { true }, show = { shown += it })
        assertEquals(1, asked)
        assertTrue(shown.isEmpty())
        assertFalse(SeabedSampleTiles.covers(-33.9, 20.0))
        assertTrue(SeabedSampleTiles.covers(-33.9, 151.4))
    }
}
