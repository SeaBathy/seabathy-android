package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.util.zip.CRC32
import java.util.zip.Deflater

/** The shared Copernicus Marine tile reader, and the ocean model's sea level read through it. */
class CopernicusTilesTest {

    private val now = java.time.Instant.parse("2026-12-18T03:00:00Z").toEpochMilli()

    /** An 8-bit grey-and-alpha PNG of [la] pixels (grey shl 8 or alpha), rows unfiltered. */
    private fun greyPng(width: Int, height: Int, la: (Int, Int) -> Int): ByteArray {
        val raw = ByteArrayOutputStream()
        for (y in 0 until height) {
            raw.write(0)
            for (x in 0 until width) {
                val p = la(x, y)
                raw.write((p shr 8) and 0xFF)
                raw.write(p and 0xFF)
            }
        }
        val deflater = Deflater()
        deflater.setInput(raw.toByteArray())
        deflater.finish()
        val packed = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!deflater.finished()) packed.write(buf, 0, deflater.deflate(buf))
        deflater.end()
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
        fun chunk(name: String, body: ByteArray) {
            data.writeInt(body.size)
            val named = name.toByteArray(Charsets.US_ASCII) + body
            data.write(named)
            data.writeInt(CRC32().also { it.update(named) }.value.toInt())
        }
        val header = ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(width); writeInt(height); write(byteArrayOf(8, 4, 0, 0, 0)) } }
        chunk("IHDR", header.toByteArray())
        chunk("IDAT", packed.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    /** A tile all of [grey], clear (land) left of [landBefore]. */
    private fun tile(grey: Int, landBefore: Int = 0) = greyPng(256, 256) { x, _ -> if (x < landBefore) 0 else (grey shl 8) or 0xFF }

    @Test
    fun `a grey PNG is read as grey pixels, clear ones clear`() {
        val png = CopernicusTiles.Png.decode(greyPng(4, 3) { x, y -> if (x == 0) (50 shl 8) else ((x * 40 + y) shl 8) or 0xFF })
        assertEquals(4, png.width)
        assertEquals(3, png.height)
        assertEquals(null, CopernicusTiles.grey(png.pixels[0]))
        assertEquals(81.0, CopernicusTiles.grey(png.pixels[1 * 4 + 2])!!, 1e-9)
        assertTrue(CopernicusModel.centimetres(png.pixels[0]).isNaN())
    }

    @Test
    fun `the model's grey levels are its fitted sea level`() {
        // Fitted to the service's own values: grey 111 is about 0 m, grey 192 about +0.92 m.
        assertEquals(0.0f, CopernicusModel.centimetres((0xFF shl 24) or (111 * 0x010101)), 1.5f)
        assertEquals(92.4f, CopernicusModel.centimetres((0xFF shl 24) or (192 * 0x010101)), 1.5f)
    }

    @Test
    fun `tiles are stitched in their places`() {
        // Two zoom-1 tiles side by side either side of 0° longitude: one grey 40, the other 200.
        val span = CopernicusTiles.Span(1, 0, 1, 1, 1)
        val tiles = CopernicusTiles.fetchTiles("L", "S", span, now, { url ->
            if ("TILECOL=0" in url) tile(40) else tile(200)
        }, pause = {})
        val grid = GeoGrid(doubleArrayOf(-30.0, -20.0), doubleArrayOf(-60.0, -10.0, 10.0, 60.0))
        val values = FloatArray(grid.size) { Float.NaN }
        assertTrue(CopernicusTiles.sample(tiles, span.z, grid, { CopernicusTiles.grey(it)?.toFloat() ?: Float.NaN }, values))
        for (r in 0 until grid.rows) {
            assertEquals(40f, values[grid.index(r, 0)])
            assertEquals(40f, values[grid.index(r, 1)])
            assertEquals(200f, values[grid.index(r, 2)])
            assertEquals(200f, values[grid.index(r, 3)])
        }
    }

    @Test
    fun `read gives NaN on land and null with no sea at all`() {
        val grid = CopernicusTiles.gridOver(-34.0, 151.0, -33.0, 152.0, 1.0 / 12, 120)
        val some = CopernicusTiles.read("L", "S", now, grid, 5, 4, ::decodeGrey, { tile(90, landBefore = 128) }, pause = {})!!
        assertTrue(some.any { it.isNaN() })
        assertTrue(some.any { it == 90f })
        val none = CopernicusTiles.read("L", "S", now, grid, 5, 4, ::decodeGrey, { tile(90, landBefore = 256) }, pause = {})
        assertEquals(null, none)
    }

    private fun decodeGrey(argb: Int): Float = CopernicusTiles.grey(argb)?.toFloat() ?: Float.NaN

    @Test
    fun `the tile address names the layer, style, place and day`() {
        val url = CopernicusTiles.tileUrl("A/B/zos", "cmap:gray,range:-1.5/1.5", 5, 29, 19, now)
        assertTrue(url.startsWith("https://wmts.marine.copernicus.eu/teroWmts?SERVICE=WMTS"))
        assertTrue("LAYER=A/B/zos&" in url)
        assertTrue("STYLE=cmap%3Agray%2Crange%3A-1.5%2F1.5&" in url)
        assertTrue("TILEMATRIX=5&TILEROW=19&TILECOL=29&TIME=2026-12-18T00:00:00.000Z" in url)
    }

    @Test
    fun `a week of the model off Sydney is at most 40 tiles and a grid a day`() {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        // The spot's area off Sydney (about 400 km across), padded a degree as the sea level is.
        val model = CopernicusModel.forecast(-35.8, 149.4, -32.2, 153.6, now, 1.0, pause = {}) { url ->
            asked += url
            tile(120)
        }
        assertTrue("${asked.size} tiles", asked.size <= 40)
        assertEquals(CopernicusModel.DAYS_BEFORE + CopernicusModel.DAYS_AHEAD + 1, model.days)
        assertEquals(model.grid.size * model.days, model.values.size)
        assertEquals(SatelliteKind.MODEL_SEA_LEVEL, model.kind)
        assertEquals(SatelliteGrid.COPERNICUS, model.source)
        assertEquals(java.time.Instant.parse("2026-12-16T12:00:00Z").toEpochMilli(), model.dateMillis)
        assertTrue(model.grid.south <= -36.8 && model.grid.north >= -32.2)
        assertTrue(asked.all { "zos" in it && "STYLE=cmap%3Agray%2Crange%3A-1.5%2F1.5" in it })
    }

    @Test
    fun `days the model hasn't got are passed over at the start and end the run after`() {
        val days = java.util.Collections.synchronizedSet(sortedSetOf<String>())
        val model = CopernicusModel.forecast(-34.0, 151.0, -33.5, 151.5, now, 1.0, pause = {}) { url ->
            val d = url.substringAfter("TIME=").take(10)
            // Not kept any more, and not out yet.
            if (d == "2026-12-16" || d >= "2026-12-23") throw ConditionsClient.ServiceRefusedException("400 time")
            days += d
            // Each day a little higher, so the days are told apart.
            tile(100 + d.takeLast(2).toInt())
        }
        assertEquals(listOf("2026-12-17", "2026-12-18", "2026-12-19", "2026-12-20", "2026-12-21", "2026-12-22"), days.toList())
        assertEquals(6, model.days)
        assertEquals(java.time.Instant.parse("2026-12-17T12:00:00Z").toEpochMilli(), model.dateMillis)
        val lat = (model.grid.south + model.grid.north) / 2
        val lng = (model.grid.west + model.grid.east) / 2
        assertEquals(CopernicusModel.centimetres((0xFF shl 24) or (117 * 0x010101)), model.sampleDay(0, lat, lng), 0.01f)
        assertEquals(CopernicusModel.centimetres((0xFF shl 24) or (122 * 0x010101)), model.sampleDay(5, lat, lng), 0.01f)
        assertTrue(model.sampleDay(6, lat, lng).isNaN())
    }

    @Test
    fun `fewer than two days, or none at all, is a failure`() {
        val one = runCatching {
            CopernicusModel.forecast(-34.0, 151.0, -33.5, 151.5, now, 1.0, pause = {}) { url ->
                if (!url.contains("TIME=2026-12-16")) throw ConditionsClient.ServiceRefusedException("400 time")
                tile(120)
            }
        }.exceptionOrNull()
        assertTrue("$one", one is java.io.IOException)
        val land = runCatching {
            CopernicusModel.forecast(-34.0, 151.0, -33.5, 151.5, now, 1.0, pause = {}) { tile(120, landBefore = 256) }
        }.exceptionOrNull()
        assertTrue("$land", land is ConditionsClient.NoDataException)
    }

    @Test
    fun `the client leaves a swamped server alone for a while`() {
        var asked = 0
        val client = ConditionsClient(pause = {}, clock = { now },
            satelliteBytes = { asked++; throw java.net.SocketTimeoutException("slow") })
        repeat(3) { runCatching { client.satellite(SatelliteKind.MODEL_SEA_LEVEL, -34.0, 151.0, -33.5, 151.5) } }
        assertEquals(1, asked)
    }

    @Test
    fun `water clarity reads the same through the shared reader`() {
        val picture = CopernicusClarity.picture(-28.1, 153.4, -27.9, 153.6, now, pause = {}) { tile(90, landBefore = 128) }
        val expected = (WaterClarity.SECCHI_FACTOR / (90 * CopernicusClarity.METRES_PER_LEVEL + CopernicusClarity.METRES_AT_ZERO)).toFloat()
        val values = picture.values.filter { !it.isNaN() }
        assertTrue(values.isNotEmpty())
        assertTrue(values.all { kotlin.math.abs(it - expected) < 1e-6f })
        assertEquals(1, picture.days)
    }
}
