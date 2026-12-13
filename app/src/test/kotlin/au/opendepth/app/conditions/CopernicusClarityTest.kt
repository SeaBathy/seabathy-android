package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.Deflater

class CopernicusClarityTest {

    private val day = 86_400_000L
    private val now = java.time.Instant.parse("2026-12-12T01:30:00Z").toEpochMilli()

    /** An RGBA PNG of [argb] pixels, each row with the "Sub" filter. */
    private fun png(width: Int, height: Int, argb: (Int, Int) -> Int): ByteArray {
        val raw = ByteArrayOutputStream()
        for (y in 0 until height) {
            raw.write(1)
            var prev = IntArray(4)
            for (x in 0 until width) {
                val p = argb(x, y)
                val px = intArrayOf((p shr 16) and 0xFF, (p shr 8) and 0xFF, p and 0xFF, p ushr 24)
                for (k in 0 until 4) raw.write((px[k] - prev[k]) and 0xFF)
                prev = px
            }
        }
        val deflater = Deflater()
        deflater.setInput(raw.toByteArray())
        deflater.finish()
        val packed = ByteArrayOutputStream()
        val buf = ByteArray(4096)
        while (!deflater.finished()) packed.write(buf, 0, deflater.deflate(buf))
        val out = ByteArrayOutputStream()
        val data = DataOutputStream(out)
        data.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10))
        fun chunk(name: String, body: ByteArray) {
            data.writeInt(body.size)
            val named = name.toByteArray(Charsets.US_ASCII) + body
            data.write(named)
            data.writeInt(CRC32().also { it.update(named) }.value.toInt())
        }
        val header = ByteArrayOutputStream().also { DataOutputStream(it).apply { writeInt(width); writeInt(height); write(byteArrayOf(8, 6, 0, 0, 0)) } }
        chunk("IHDR", header.toByteArray())
        chunk("IDAT", packed.toByteArray())
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    /** A 256-pixel tile in the service's grey, clear (land) left of [landBefore]. */
    private fun tile(grey: Int, landBefore: Int = 0): ByteArray =
        png(256, 256) { x, _ -> if (x < landBefore) 0 else (0xFF shl 24) or (grey * 0x010101) }

    @Test
    fun `a PNG is read back pixel for pixel`() {
        val argb = { x: Int, y: Int -> ((x * 30) shl 24) or ((y * 40) shl 16) or ((x * y * 5) shl 8) or (x + y) }
        val png = CopernicusClarity.Png.decode(png(7, 5, argb))
        assertEquals(7, png.width)
        assertEquals(5, png.height)
        for (y in 0 until 5) for (x in 0 until 7) assertEquals(argb(x, y), png.pixels[y * 7 + x])
    }

    @Test
    fun `a real tile from the service is read as it is`() {
        // Off the Gold Coast, 10 December 2026, zoom 6: pixels as an image library reads them.
        val bytes = javaClass.classLoader!!.getResourceAsStream("copernicus_zsd_tile.png")!!.readBytes()
        val png = CopernicusClarity.Png.decode(bytes)
        assertEquals(256, png.width)
        val expected = mapOf((0 to 0) to 0x00000000, (255 to 0) to 0xFF9B9A9A.toInt(), (128 to 128) to 0xFF9C9B9B.toInt(),
            (10 to 200) to 0x00000000, (250 to 250) to 0xFFA2A2A1.toInt(), (77 to 33) to 0xFF424241.toInt())
        for ((at, argb) in expected) assertEquals("$at", argb, png.pixels[at.second * 256 + at.first])
    }

    @Test
    fun `a grey level is a visibility, and clear is land`() {
        // Fitted to the service's own values: grey 100 is about 22.2 m.
        assertEquals(22.166f, CopernicusClarity.metres((0xFF shl 24) or (100 * 0x010101)), 0.01f)
        assertTrue(CopernicusClarity.metres(0).isNaN())
    }

    @Test
    fun `the newest day there is, over the whole area, with land left blank`() {
        val asked = mutableListOf<String>()
        val picture = CopernicusClarity.picture(-20.3, 148.9, -20.0, 149.2, now) { url ->
            asked += url
            // Yesterday's isn't out yet (the service answers 400 InvalidParameterValue time).
            if ("TIME=2026-12-11" in url) throw ConditionsClient.ServiceRefusedException("400 InvalidParameterValue time")
            tile(90, landBefore = 128)
        }
        assertEquals(java.time.Instant.parse("2026-12-10T12:00:00Z").toEpochMilli(), picture.dateMillis)
        // Today's is never out yet, so it isn't asked for.
        assertTrue(asked.none { "TIME=2026-12-12" in it })
        assertTrue(asked.drop(1).all { "TIME=2026-12-10" in it })
        assertEquals(SatelliteGrid.COPERNICUS, picture.source)
        val metres = 90 * CopernicusClarity.METRES_PER_LEVEL + CopernicusClarity.METRES_AT_ZERO
        val values = picture.values.filter { !it.isNaN() }
        assertTrue(values.isNotEmpty() && values.size < picture.values.size)
        assertEquals(metres.toFloat(), WaterClarity.visibilityMetres(values.first()), 0.01f)
        // The area and a cell beyond it.
        assertTrue(picture.grid.south <= -20.3 && picture.grid.north >= -20.0 && picture.grid.west <= 148.9 && picture.grid.east >= 149.2)
    }

    @Test
    fun `a server that doesn't answer isn't asked about every day`() {
        var asked = 0
        val failed = runCatching {
            CopernicusClarity.picture(-20.3, 148.9, -20.0, 149.2, now) { asked++; throw java.net.SocketTimeoutException("slow") }
        }
        assertTrue(failed.isFailure)
        assertEquals(1, asked)
    }

    @Test
    fun `the app asks Copernicus first and NASA only when it fails`() {
        val nasa = mutableListOf<String>()
        val client = ConditionsClient(pause = {}, clock = { now },
            satelliteHttp = { url -> nasa += url; throw IOException("not wanted") },
            satelliteBytes = { url -> if ("TIME=2026-12-1" in url && "TIME=2026-12-10" !in url) throw ConditionsClient.ServiceRefusedException("400") else tile(120) })
        val picture = client.satellite(SatelliteKind.WATER_CLARITY, -20.3, 148.9, -20.0, 149.2)
        assertTrue(nasa.isEmpty())
        assertTrue(picture.values.all { !it.isNaN() })
    }

    // An area the size the app asks for (200 km round the boat): four tiles at zoom 7.
    private val wide = doubleArrayOf(-35.8, 149.1, -32.0, 153.6)

    @Test
    fun `a wide area's tiles are asked for together, not one after another`() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        // The tiles after the first each wait for another to be asked for at the same time.
        val together = java.util.concurrent.CountDownLatch(2)
        val overlapped = java.util.concurrent.atomic.AtomicBoolean(true)
        val picture = CopernicusClarity.picture(wide[0], wide[1], wide[2], wide[3], now) { _ ->
            if (asked.incrementAndGet() > 1) {
                together.countDown()
                if (!together.await(5, java.util.concurrent.TimeUnit.SECONDS)) overlapped.set(false)
            }
            tile(120)
        }
        assertTrue(asked.get() >= 4)
        assertTrue("tiles were asked for one at a time", overlapped.get())
        assertTrue(picture.values.all { !it.isNaN() })
    }

    @Test
    fun `a tile that fails fails the picture with its own error, so NASA's is asked for`() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val e = runCatching {
            CopernicusClarity.picture(wide[0], wide[1], wide[2], wide[3], now) { _ ->
                if (asked.incrementAndGet() == 3) throw java.net.SocketTimeoutException("slow tile")
                tile(120)
            }
        }.exceptionOrNull()
        assertTrue("$e", e is java.net.SocketTimeoutException)
    }

    @Test
    fun `a tile whose server is busy for a moment is asked for again after a pause`() {
        val busy = java.util.concurrent.ConcurrentHashMap<String, Int>()
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val pauses = java.util.Collections.synchronizedList(mutableListOf<Long>())
        // Each tile after the first is busy twice, then comes.
        val picture = CopernicusClarity.picture(wide[0], wide[1], wide[2], wide[3], now, pause = { pauses += it }) { url ->
            if (asked.incrementAndGet() > 1 && busy.merge(url, 1, Int::plus)!! <= 2) {
                throw ConditionsClient.ServiceBusyException("Copernicus Marine isn't answering just now (503)")
            }
            tile(120)
        }
        assertTrue(picture.values.all { !it.isNaN() })
        assertTrue(busy.size >= 3)
        // 3 s, then 6 s, for each.
        assertEquals(busy.size * 2, pauses.size)
        assertEquals(busy.size, pauses.count { it == CopernicusClarity.BUSY_PAUSE_MS })
        assertEquals(busy.size, pauses.count { it == 2 * CopernicusClarity.BUSY_PAUSE_MS })
    }

    @Test
    fun `a tile still busy after every try fails the picture, so NASA's is asked for`() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val e = runCatching {
            CopernicusClarity.picture(wide[0], wide[1], wide[2], wide[3], now, pause = {}) { _ ->
                if (asked.incrementAndGet() > 1) throw ConditionsClient.ServiceBusyException("Copernicus Marine isn't answering just now (503)")
                tile(120)
            }
        }.exceptionOrNull()
        assertTrue("$e", e is ConditionsClient.ServiceBusyException)
    }
}
