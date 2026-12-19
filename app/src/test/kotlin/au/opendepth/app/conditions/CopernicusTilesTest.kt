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
    fun `the model's current grey shades give back the service's own values`() {
        // Grey levels against the service's point values (GetFeatureInfo), Tasman Sea, December 2026.
        val measured = listOf(12 to -1.701, 45 to -1.168, 66 to -0.785, 89 to -0.405, 99 to -0.225,
            113 to 0.011, 128 to 0.259, 144 to 0.512, 160 to 0.739, 195 to 1.284, 220 to 1.574)
        for ((grey, value) in measured) {
            assertEquals("grey $grey", value, CopernicusModel.metresPerSecond((0xFF shl 24) or (grey * 0x010101)).toDouble(), 0.05)
        }
        // Clear (land) is none; the ends stay within the -2..+2 m/s asked for.
        assertTrue(CopernicusModel.metresPerSecond(0).isNaN())
        assertTrue(CopernicusModel.metresPerSecond((0xFF shl 24) or (255 * 0x010101)) <= 2f)
        assertTrue(CopernicusModel.metresPerSecond(0xFF shl 24) >= -2f)
    }

    @Test
    fun `the model's currents off Sydney are both parts, three days back to a week ahead`() {
        val asked = java.util.Collections.synchronizedList(mutableListOf<String>())
        for (kind in listOf(SatelliteKind.MODEL_CURRENT_U, SatelliteKind.MODEL_CURRENT_V)) {
            val part = if (kind == SatelliteKind.MODEL_CURRENT_U) "uo" else "vo"
            val model = CopernicusModel.currents(kind, -35.8, 149.4, -32.2, 153.6, now, CopernicusModel.CURRENT_PAD, pause = {}) { url ->
                asked += url
                assertTrue(url, "cmems_mod_glo_phy-cur_anfc_0.083deg_P1D-m_202406/$part&" in url)
                assertTrue(url, "STYLE=cmap%3Agray%2Crange%3A-2%2F2&" in url)
                tile(if (part == "uo") 160 else 90)
            }
            assertEquals(kind, model.kind)
            assertEquals(SatelliteGrid.COPERNICUS, model.source)
            assertEquals(CopernicusModel.CURRENT_DAYS_BEFORE + CopernicusModel.CURRENT_DAYS_AHEAD + 1, model.days)
            assertEquals(java.time.Instant.parse("2026-12-15T12:00:00Z").toEpochMilli(), model.dateMillis)
            assertTrue(model.grid.south <= -36.8 && model.grid.north >= -31.3 && model.grid.west <= 148.4 && model.grid.east >= 154.5)
            val v = model.sampleDay(10, -34.0, 151.5)
            assertEquals(if (part == "uo") 0.739 else -0.405, v.toDouble(), 0.05)
        }
        // 11 days of at most 4 tiles each, for each part.
        assertTrue("${asked.size} tiles", asked.size <= 2 * 11 * CopernicusModel.MAX_TILES_PER_DAY)
        assertTrue(runCatching { CopernicusModel.currents(SatelliteKind.SEA_TEMP, -34.0, 151.0, -33.5, 151.5, now, 1.0, pause = {}) { tile(1) } }
            .exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun `the client asks the model for currents and leaves a swamped server alone`() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val client = ConditionsClient(pause = {}, clock = { now },
            satelliteBytes = { asked.incrementAndGet(); throw java.net.SocketTimeoutException("slow") })
        runCatching { client.satellite(SatelliteKind.MODEL_CURRENT_U, -34.0, 151.0, -33.5, 151.5) }
        // The first day's few tiles, asked for side by side; nothing after.
        val first = asked.get()
        assertTrue("$first", first in 1..CopernicusTiles.TILES_AT_ONCE)
        runCatching { client.satellite(SatelliteKind.MODEL_CURRENT_U, -34.0, 151.0, -33.5, 151.5) }
        runCatching { client.satellite(SatelliteKind.MODEL_CURRENT_V, -34.0, 151.0, -33.5, 151.5) }
        assertEquals(first, asked.get())
        val ok = ConditionsClient(pause = {}, clock = { now }, satelliteBytes = { tile(113) })
        val u = ok.satellite(SatelliteKind.MODEL_CURRENT_V, -34.0, 151.0, -33.5, 151.5)
        assertEquals(SatelliteKind.MODEL_CURRENT_V, u.kind)
        assertEquals(11, u.days)
    }

    @Test
    fun `the model's kinds fetched side by side, by two clients, ask for three tiles at once at most`() {
        val busy = java.util.concurrent.atomic.AtomicInteger()
        val most = java.util.concurrent.atomic.AtomicInteger()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val png = tile(113)
        val fetch: (String) -> ByteArray = {
            val n = busy.incrementAndGet()
            most.accumulateAndGet(n) { a, b -> maxOf(a, b) }
            asked.incrementAndGet()
            Thread.sleep(3)
            busy.decrementAndGet()
            png
        }
        val a = ConditionsClient(pause = {}, clock = { now }, satelliteBytes = fetch)
        val b = ConditionsClient(pause = {}, clock = { now }, satelliteBytes = fetch)
        val kinds = listOf(a to SatelliteKind.MODEL_SEA_LEVEL, a to SatelliteKind.MODEL_CURRENT_U, a to SatelliteKind.MODEL_CURRENT_V,
            b to SatelliteKind.MODEL_CURRENT_U, b to SatelliteKind.MODEL_CURRENT_V)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(kinds.size)
        try {
            val jobs = kinds.map { (client, kind) -> pool.submit<SatelliteGrid> { client.satellite(kind, -35.8, 149.4, -32.2, 153.6) } }
            jobs.forEach { it.get() }
        } finally {
            pool.shutdownNow()
        }
        assertTrue("${asked.get()} tiles", asked.get() > 5 * CopernicusTiles.TILES_AT_ONCE)
        assertTrue("${most.get()} at once", most.get() <= CopernicusTiles.TILES_AT_ONCE)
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

    @Test
    fun `the offline test isn't counted against the server`() {
        assertTrue(!CopernicusTiles.isHostTrouble(au.opendepth.app.util.NetworkGate.OfflineTestException(null)))
        assertTrue(CopernicusTiles.isHostTrouble(java.net.UnknownHostException(CopernicusTiles.HOST)))
        assertTrue(CopernicusTiles.isHostTrouble(java.net.SocketTimeoutException()))
        assertTrue(CopernicusTiles.isHostTrouble(java.net.ConnectException()))
    }
}
