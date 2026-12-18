package au.opendepth.app.map

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.seabathy.bathypicker.core.World
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot

/** The detail map: reading the lists, the tiers, cutting the boxes into pieces, the map's data and taps. */
class DetailMapTest {

    private val waters = DetailMap.Waters.australia()

    // Off Sydney: a 1 m survey inside a 10 m one, and a 250 m model reaching past Australian waters.
    private val fine = doubleArrayOf(151.30, -33.90, 151.40, -33.80)
    private val wide = doubleArrayOf(151.20, -34.00, 151.50, -33.70)
    private val model = doubleArrayOf(150.0, -45.0, 175.0, -30.0)

    private fun aus(models: String = "", surveys: String = "") = """{"wcs":"x","models":[$models],"surveys":[$surveys]}"""

    private fun entry(name: String?, res: Any?, bbox: String?, cells: String? = null, year: Int? = 2020) = buildString {
        append('{')
        val parts = ArrayList<String>()
        name?.let { parts += "\"name\":\"$it\"" }
        res?.let { parts += "\"res\":$it" }
        bbox?.let { parts += "\"bbox\":$it" }
        cells?.let { parts += "\"cells\":$it" }
        year?.let { parts += "\"year\":$it" }
        append(parts.joinToString(","))
        append('}')
    }

    private fun DoubleArray.json() = joinToString(",", "[", "]")

    private fun catalogue(vararg surveys: String) =
        """{"schema":"bathypicker-surveys/v1","built":"2026-11-13","surveys":[${surveys.joinToString(",")}]}"""

    private fun survey(id: String, res: Double, bbox: DoubleArray, cells: List<DoubleArray>?, defaultOff: Boolean = false) =
        """{"id":"$id","name":"Survey $id","year":2021,"res_m":$res,"bbox":${bbox.json()},"default_off":$defaultOff,""" +
            """"files":[{"url":"https://ausseabed-public-bathymetry.s3.ap-southeast-2.amazonaws.com/L3/$id/a.tif","crs":"EPSG:4326",""" +
            """"bbox":${bbox.json()}${cells?.let { c -> ",\"cells\":" + c.joinToString(",", "[", "]") { it.json() } } ?: ""}}]}"""

    @Test
    fun `tiers break at 2, 5, 15, 50 and 150 m`() {
        assertEquals(0, DetailMap.tierOf(0.5))
        assertEquals(0, DetailMap.tierOf(1.99))
        assertEquals(1, DetailMap.tierOf(2.0))
        assertEquals(1, DetailMap.tierOf(4.99))
        assertEquals(2, DetailMap.tierOf(5.0))
        assertEquals(3, DetailMap.tierOf(15.0))
        assertEquals(3, DetailMap.tierOf(30.0))
        assertEquals(4, DetailMap.tierOf(50.0))
        assertEquals(5, DetailMap.tierOf(150.0))
        assertEquals(5, DetailMap.tierOf(250.0))
        assertEquals(DetailMap.TIERS, DetailMap.TIER_COLOURS.size)
        assertEquals(DetailMap.TIERS, DetailMap.TIER_LABELS.size)
    }

    @Test
    fun `a survey's cells are used where it has them, else its box, and a model is its box`() {
        val cells = "[${doubleArrayOf(151.3, -33.9, 151.35, -33.85).json()},${doubleArrayOf(151.35, -33.85, 151.4, -33.8).json()}]"
        val patches = DetailMap.patches(
            aus(
                models = entry("Model", 250, model.json(), cells = cells),
                surveys = listOf(entry("With cells", 1, fine.json(), cells), entry("Box only", 10, wide.json())).joinToString(",")
            ),
            null, null
        )
        assertEquals(listOf("Model", "With cells", "Box only"), patches.map { it.name })
        assertEquals(DetailMap.Kind.MODEL, patches[0].kind)
        assertEquals(1, patches[0].rects.size)
        assertTrue(patches[0].rects[0].contentEquals(model))
        assertEquals(2, patches[1].rects.size)
        assertTrue(patches[1].rects[1].contentEquals(doubleArrayOf(151.35, -33.85, 151.4, -33.8)))
        assertEquals(1, patches[2].rects.size)
        assertTrue(patches[2].rects[0].contentEquals(wide))
        assertEquals(2020, patches[1].year)
    }

    @Test
    fun `catalogue surveys use their files' cells, and those left off by default are left out`() {
        val cells = listOf(doubleArrayOf(151.3, -33.9, 151.4, -33.8), doubleArrayOf(151.4, -33.8, 151.5, -33.7))
        val patches = DetailMap.patches(
            null,
            catalogue(
                survey("a", 1.0, doubleArrayOf(151.3, -33.9, 151.5, -33.7), cells),
                survey("off", 1.0, fine, null, defaultOff = true),
                // A box-only survey over 2 square degrees: ship lines, it can't be placed.
                survey("loose", 5.0, doubleArrayOf(150.0, -36.0, 152.0, -34.0), null),
                survey("small", 2.0, fine, null)
            ),
            null
        )
        assertEquals(listOf("Survey a", "Survey small"), patches.map { it.name })
        assertEquals(2, patches[0].rects.size)
        assertTrue(patches[0].rects[0].contentEquals(cells[0]))
        assertEquals(2021, patches[0].year)
    }

    @Test
    fun `entries without a name, detail or a usable box are skipped, and bad text gives nothing`() {
        val patches = DetailMap.patches(
            aus(
                surveys = listOf(
                    entry(null, 1, fine.json()),
                    entry("No detail", null, fine.json()),
                    entry("Zero detail", 0, fine.json()),
                    entry("No box", 1, null),
                    entry("Three numbers", 1, "[151.3,-33.9,151.4]"),
                    entry("Upside down", 1, "[151.3,-33.8,151.4,-33.9]"),
                    entry("Off the world", 1, "[151.3,-95,151.4,-33.9]"),
                    entry("Loose and big", 13.6, "[148.0,-26.0,153.0,-21.0]"),
                    entry("Its box as its only cell", 1.7, "[142.0,-41.5,148.0,-38.6]", cells = "[[142.0,-41.5,148.0,-38.6]]"),
                    entry("Good", 1, fine.json(), year = null)
                ).joinToString(",")
            ),
            null, null
        )
        assertEquals(listOf("Good"), patches.map { it.name })
        assertNull(patches[0].year)
        assertTrue(DetailMap.patches("not json", "{", "[]").isEmpty())
        assertTrue(DetailMap.patches(null, null, null).isEmpty())
    }

    @Test
    fun `a box crossing the antimeridian is split in two at it`() {
        val split = DetailMap.normalise(doubleArrayOf(179.5, -40.0, -179.5, -39.5))
        assertEquals(2, split.size)
        assertTrue(split[0].contentEquals(doubleArrayOf(179.5, -40.0, 180.0, -39.5)))
        assertTrue(split[1].contentEquals(doubleArrayOf(-180.0, -40.0, -179.5, -39.5)))
        val past = DetailMap.normalise(doubleArrayOf(179.5, -40.0, 180.5, -39.5))
        assertEquals(2, past.size)
        assertEquals(-179.5, past[1][2], 1e-9)
        assertTrue(DetailMap.normalise(doubleArrayOf(190.0, -40.0, 191.0, -39.5)).isEmpty())
        assertTrue(DetailMap.normalise(doubleArrayOf(150.0, -40.0, 150.0, -39.5)).isEmpty())
        val patches = DetailMap.patches(aus(surveys = entry("Across", 5, "[179.5,-40.0,-179.5,-39.5]")), null, null)
        assertEquals(2, patches.single().rects.size)
        // Cut at web mercator's limit.
        assertEquals(85.0, DetailMap.normalise(doubleArrayOf(-36.0, 15.0, 43.0, 90.0)).single()[3], 1e-9)
    }

    @Test
    fun `the overseas outlines each have their words, and the US islands are NOAA's`() {
        val regions = DetailMap.regions()
        assertEquals(setOf(World.NOAA, World.NONNA, World.EMODNET, World.LINZ, World.DEP), regions.map { it.source }.toSet())
        regions.forEach { r ->
            assertTrue(r.place, r.label.isNotBlank() && r.place.isNotBlank())
            assertTrue(r.place, r.resM > 0)
            assertTrue(r.place, r.box[0] < r.box[2] && r.box[1] < r.box[3] && r.box[3] <= 85.0)
        }
        assertFalse(regions.any { it.source == World.DEP && it.place == "Hawaii" })
        assertTrue(regions.any { it.source == World.NOAA && it.place == "Hawaii" })
        assertEquals("New Zealand: lidar coasts to about 25 m deep, 1 m", regions.first { it.source == World.LINZ }.label)
    }

    // Cutting the boxes -------------------------------------------------------------------------------

    private fun DetailMap.Piece.covers(x: Double, y: Double): Boolean =
        y > y0 && y < y1 && x > waters.x(l, y) && x < waters.x(r, y)

    @Test
    fun `each place is drawn once, in the finest tier over it, and only in Australian waters`() {
        val boxes = listOf(model, wide, fine)
        val tiers = listOf(5, 2, 0)
        val cut = DetailMap.partition(boxes, tiers, waters)
        var inside = 0
        var outside = 0
        var y = -44.937
        while (y < -30.0) {
            var x = 150.013
            while (x < 175.0) {
                val over = cut.pieces.filter { it.covers(x, y) }
                assertTrue("$x,$y drawn twice", over.size <= 1)
                if (waters.contains(x, y)) {
                    inside++
                    assertEquals("$x,$y", 1, over.size)
                    fun inBox(r: DoubleArray) = x > r[0] && x < r[2] && y > r[1] && y < r[3]
                    val finest = if (inBox(fine)) 0 else if (inBox(wide)) 2 else 5
                    assertEquals("$x,$y", finest, over.single().tier)
                } else {
                    outside++
                    assertTrue("$x,$y is outside", over.isEmpty())
                }
                x += 0.23
            }
            y += 0.19
        }
        assertTrue(inside > 1000 && outside > 500)
        // Off Sydney, finer.
        for ((x, y2, tier) in listOf(Triple(151.35, -33.85, 0), Triple(151.25, -33.95, 2), Triple(151.45, -33.75, 2), Triple(151.6, -33.85, 5))) {
            assertEquals("$x,$y2", tier, cut.pieces.single { it.covers(x, y2) }.tier)
        }
        assertFalse(cut.pieces.any { it.covers(174.8, -41.3) })
    }

    @Test
    fun `the finest tier's edges go round its area, not between its pieces`() {
        val a = doubleArrayOf(151.3, -33.9, 151.4, -33.8)
        val b = doubleArrayOf(151.4, -33.9, 151.5, -33.85)
        val cut = DetailMap.partition(listOf(a, b), listOf(0, 0), waters, outlined = setOf(0))
        val edges = cut.outlines[0]!!
        assertEquals(0.6, edges.sumOf { hypot(it[2] - it[0], it[3] - it[1]) }, 1e-9)
        val lines = DetailMap.chain(edges)
        assertEquals(1, lines.size)
        val line = lines.single()
        assertTrue(abs(line.first()[0] - line.last()[0]) < 1e-9 && abs(line.first()[1] - line.last()[1]) < 1e-9)
        // A single box: its four sides.
        val one = DetailMap.partition(listOf(a), listOf(0), waters, outlined = setOf(0)).outlines[0]!!
        assertEquals(0.4, one.sumOf { hypot(it[2] - it[0], it[3] - it[1]) }, 1e-9)
    }

    // The map's data ------------------------------------------------------------------------------------

    private fun features(json: String): List<JsonObject> =
        JsonParser.parseString(json).asJsonObject.getAsJsonArray("features").map { it.asJsonObject }

    private fun JsonObject.k() = getAsJsonObject("properties").get("k").asString
    private fun JsonObject.tier() = getAsJsonObject("properties").get("tier").asInt

    private val sample = listOf(
        DetailMap.Patch("Fine", 2020, 1.0, listOf(fine), DetailMap.Kind.SURVEY),
        DetailMap.Patch("Wide", 2015, 10.0, listOf(wide), DetailMap.Kind.SURVEY),
        DetailMap.Patch("National", 2026, 250.0, listOf(model), DetailMap.Kind.MODEL),
        DetailMap.Patch("Regional", 2017, 30.0, listOf(doubleArrayOf(150.0, -35.0, 153.0, -32.0)), DetailMap.Kind.MODEL)
    )

    @Test
    fun `the map's data has the models under the surveys, coarse tiers first, then edges and overseas outlines`() {
        val all = features(DetailMap.geoJson(sample))
        val kinds = all.map { it.k() }
        assertEquals(listOf("m", "m", "s", "s", "o"), kinds.takeWhile { it != "r" })
        assertTrue(kinds.drop(5).all { it == "r" } && kinds.size > 20)
        for (group in listOf("m", "s")) {
            val tiers = all.filter { it.k() == group }.map { it.tier() }
            assertEquals(tiers.sortedDescending(), tiers)
        }
        assertEquals(listOf(5, 3), all.filter { it.k() == "m" }.map { it.tier() })
        assertEquals(listOf(2, 0), all.filter { it.k() == "s" }.map { it.tier() })
        assertEquals(0, all.first { it.k() == "o" }.tier())
        all.filter { it.k() == "r" }.forEach { r ->
            assertTrue(r.getAsJsonObject("properties").get("t").asString.isNotBlank())
            assertEquals("MultiLineString", r.getAsJsonObject("geometry").get("type").asString)
        }
    }

    @Test
    fun `overseas outlines stay out of Australian waters`() {
        val png = DetailMap.regions().filter { it.place == "Papua New Guinea" }
        assertTrue(png.isNotEmpty())
        val json = DetailMap.geoJson(emptyList(), png)
        features(json).forEach { f ->
            f.getAsJsonObject("geometry").getAsJsonArray("coordinates").forEach { line ->
                val pts = line.asJsonArray.map { p -> p.asJsonArray.let { it[0].asDouble to it[1].asDouble } }
                pts.zipWithNext().forEach { (p, q) ->
                    val mx = (p.first + q.first) / 2
                    val my = (p.second + q.second) / 2
                    assertFalse("$mx,$my", waters.contains(mx, my))
                }
            }
        }
    }

    // Taps -------------------------------------------------------------------------------------------------

    @Test
    fun `a tap finds the finest source there, else an overseas outline`() {
        val index = DetailMap.Index(sample, DetailMap.regions())
        assertEquals("Fine", index.at(-33.85, 151.35)?.patch?.name)
        assertEquals("Wide", index.at(-33.95, 151.25)?.patch?.name)
        assertEquals("Regional", index.at(-33.0, 151.0)?.patch?.name)
        assertEquals("National", index.at(-40.0, 155.0)?.patch?.name)
        // Wellington: New Zealand's lidar, not the national model whose box reaches it.
        val nz = index.at(-41.3, 174.8)
        assertNull(nz?.patch)
        assertEquals(World.LINZ, nz?.region?.source)
        assertNull(index.at(-30.0, -20.0))
    }

    @Test
    fun `the card names the source, its year and detail, with the note and credit`() {
        val card = DetailMap.info(DetailMap.Hit(sample[0], null))!!
        assertEquals("Fine", card.title)
        assertEquals("Survey · 2020", card.subtitle)
        assertEquals("about 1 m", card.rows.single().value)
        assertEquals(listOf(DetailMap.CARD_NOTE), card.paragraphs)
        assertEquals(DetailMap.CREDIT, card.fine)
        assertEquals("Depth model · 2026", DetailMap.info(DetailMap.Hit(sample[2], null))!!.subtitle)
        val region = DetailMap.regions().first { it.source == World.NOAA }
        val overseas = DetailMap.info(DetailMap.Hit(null, region))!!
        assertEquals(region.place, overseas.title)
        assertEquals(region.label, overseas.subtitle)
        assertNull(overseas.fine)
        assertNull(DetailMap.info(DetailMap.Hit(null, null)))
    }

    @Test
    fun `detail is written as people say it`() {
        assertEquals("about 2 m", DetailMap.about(2.0))
        assertEquals("about 1.7 m", DetailMap.about(1.7))
        assertEquals("about 30 m", DetailMap.about(30.0))
        assertEquals("about 14 m", DetailMap.about(13.6))
        assertEquals(0xFF4ADE80.toInt(), DetailMap.colour("#4ADE80"))
    }

    // The lists bundled with the app -------------------------------------------------------------------

    private fun asset(name: String): File =
        listOf(File("src/main/assets/bathypicker/$name"), File("app/src/main/assets/bathypicker/$name")).first { it.exists() }

    @Test
    fun `the bundled lists draw a map of hundreds of sources`() {
        val patches = DetailMap.patches(
            asset("ausseabed.json").readText(), asset("surveys.json").readText(), asset("extra_surveys.json").readText()
        )
        assertTrue("${patches.size}", patches.size > 400)
        assertTrue(patches.all { it.resM > 0 && it.rects.isNotEmpty() && it.name.isNotBlank() })
        assertTrue(patches.any { it.kind == DetailMap.Kind.MODEL && it.resM == 250.0 })
        val started = System.nanoTime()
        val json = DetailMap.geoJson(patches)
        val ms = (System.nanoTime() - started) / 1_000_000
        println("detail map: ${patches.size} sources, ${json.length / 1024} KB, $ms ms")
        assertTrue("${json.length}", json.length < 2_500_000)
        val all = features(json)
        assertTrue(all.any { it.k() == "m" } && all.any { it.k() == "s" } && all.any { it.k() == "o" } && all.any { it.k() == "r" })
        // Gold Coast: a survey finer than the national model; open Tasman Sea, Australian side: the model.
        val index = DetailMap.Index(patches, DetailMap.regions())
        assertNotNull(index.at(-27.95, 153.45)?.patch)
        assertEquals(250.0, index.at(-36.0, 158.0)?.patch?.resM ?: 0.0, 1e-9)
    }
}
