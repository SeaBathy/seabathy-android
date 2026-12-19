package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.DeflaterOutputStream

class ConditionsFix162Test {

    private val now = java.time.Instant.parse("2026-12-12T01:30:00Z").toEpochMilli()

    /** An RGBA PNG all of [argb]; [idat] in place of its real data, when given (then none is made). */
    private fun png(width: Int, height: Int, argb: Int = (0xFF shl 24) or (90 * 0x010101), idat: ByteArray? = null): ByteArray {
        val packed = idat ?: run {
            val raw = ByteArrayOutputStream()
            val px = byteArrayOf(((argb shr 16) and 0xFF).toByte(), ((argb shr 8) and 0xFF).toByte(), (argb and 0xFF).toByte(), (argb ushr 24).toByte())
            for (y in 0 until height) {
                raw.write(0)
                repeat(width) { raw.write(px) }
            }
            ByteArrayOutputStream().also { out -> DeflaterOutputStream(out).use { it.write(raw.toByteArray()) } }.toByteArray()
        }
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
        chunk("IDAT", packed)
        chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }

    private val head = "time,latitude,longitude,Kd_490\nUTC,degrees_north,degrees_east,m-1\n"

    /** NASA's ten days, with every point. */
    private val daily = head + "2026-12-09T12:00:00Z,-27.0,153.2,0.1\n2026-12-09T12:00:00Z,-27.0,153.24,0.1\n" +
        "2026-12-09T12:00:00Z,-27.04,153.2,0.1\n2026-12-09T12:00:00Z,-27.04,153.24,0.1\n"

    /** NASA's 8-day picture, with a hole. */
    private val eight = head + "2026-12-07T00:00:00Z,-27.0,153.2,0.5\n2026-12-07T00:00:00Z,-27.0,153.24,0.2\n" +
        "2026-12-07T00:00:00Z,-27.04,153.2,0.3\n2026-12-07T00:00:00Z,-27.04,153.24,NaN\n"

    @Test
    fun `a corrupt picture is an IOException, not a zip error`() {
        val bad = png(4, 4, idat = ByteArray(64) { -1 })
        val e = runCatching { CopernicusClarity.Png.decode(bad) }.exceptionOrNull()
        assertTrue("$e", e is IOException)
    }

    @Test
    fun `a picture claiming to be enormous is refused before the memory is taken`() {
        val e = runCatching { CopernicusClarity.Png.decode(png(16_000, 16_000, idat = ByteArray(8))) }.exceptionOrNull()
        assertTrue("$e", e is IOException)
    }

    @Test
    fun `a chunk said to run far past the end is a cut-off picture`() {
        // The data chunk's length, after the 8-byte signature and the 25-byte header chunk.
        val bad = png(2, 2).also { java.nio.ByteBuffer.wrap(it).putInt(33, 0x7FFFFFF0) }
        val e = runCatching { CopernicusClarity.Png.decode(bad) }.exceptionOrNull()
        assertTrue("$e", e is IOException)
    }

    @Test
    fun `only a refusal is taken for a day not out yet`() {
        // Each failure, and how many times it is asked: a busy server once more, the rest once.
        val failures = listOf<Pair<() -> ByteArray, Int>>(
            Pair({ throw ConditionsClient.ServiceBusyException("Copernicus isn't answering just now (503)") }, 4),
            Pair({ throw java.net.UnknownHostException("wmts.marine.copernicus.eu") }, 1),
            Pair({ "<html>Service unavailable</html>".toByteArray() }, 1)
        )
        for ((failure, asks) in failures) {
            var asked = 0
            val e = runCatching { CopernicusClarity.picture(-20.3, 148.9, -20.0, 149.2, now, pause = {}) { asked++; failure() } }.exceptionOrNull()
            assertTrue("$e", e is IOException)
            assertEquals("$e", asks, asked)
        }
    }

    @Test
    fun `a server busy for a moment still gives yesterday's picture`() {
        val days = mutableListOf<String>()
        var busy = true
        val picture = CopernicusClarity.picture(-20.3, 148.9, -20.0, 149.2, now, pause = {}) { url ->
            days += url.substringAfter("TIME=").take(10)
            if (busy) {
                busy = false
                throw ConditionsClient.ServiceBusyException("Copernicus isn't answering just now (502)")
            }
            png(256, 256)
        }
        assertTrue("$days", days.all { it == "2026-12-11" })
        assertEquals(java.time.Instant.parse("2026-12-11T12:00:00Z").toEpochMilli(), picture.dateMillis)
    }

    @Test
    fun `days not out yet are passed over, starting from yesterday`() {
        val days = mutableListOf<String>()
        val picture = CopernicusClarity.picture(-20.3, 148.9, -20.0, 149.2, now) { url ->
            val day = url.substringAfter("TIME=").take(10)
            if (days.lastOrNull() != day) days += day
            if (day >= "2026-12-10") throw ConditionsClient.ServiceRefusedException("400 InvalidParameterValue time")
            png(256, 256)
        }
        assertEquals(listOf("2026-12-11", "2026-12-10", "2026-12-09"), days)
        assertEquals(java.time.Instant.parse("2026-12-09T12:00:00Z").toEpochMilli(), picture.dateMillis)
    }

    @Test
    fun `a Copernicus name that can't be looked up leaves it alone for a while`() {
        var copernicus = 0
        val client = ConditionsClient(pause = {}, clock = { now }, satelliteHttp = { daily },
            satelliteBytes = { copernicus++; throw java.net.UnknownHostException("wmts.marine.copernicus.eu") })
        val first = client.satellite(SatelliteKind.WATER_CLARITY, -27.04, 153.2, -27.0, 153.24)
        assertEquals(SatelliteGrid.NASA, first.source)
        client.satellite(SatelliteKind.WATER_CLARITY, -27.04, 153.2, -27.0, 153.24)
        assertEquals(1, copernicus)
        // The connection came back: it was the phone's signal, so the server is asked again.
        client.connectionBack()
        client.satellite(SatelliteKind.WATER_CLARITY, -27.04, 153.2, -27.0, 153.24)
        assertEquals(2, copernicus)
    }

    @Test
    fun `a server that timed out stays left alone when the connection comes back`() {
        var copernicus = 0
        val client = ConditionsClient(pause = {}, clock = { now }, satelliteHttp = { daily },
            satelliteBytes = { copernicus++; throw java.net.SocketTimeoutException("Read timed out") })
        client.satellite(SatelliteKind.WATER_CLARITY, -27.04, 153.2, -27.0, 153.24)
        val asked = copernicus
        client.connectionBack()
        client.satellite(SatelliteKind.WATER_CLARITY, -27.04, 153.2, -27.0, 153.24)
        assertEquals(asked, copernicus)
    }

    @Test
    fun `the offline test doesn't leave Copernicus alone once it ends`() {
        var copernicus = 0
        val client = ConditionsClient(pause = {}, clock = { now }, satelliteHttp = { daily },
            satelliteBytes = { copernicus++; throw au.opendepth.app.util.NetworkGate.OfflineTestException(CopernicusTiles.HOST) })
        client.satellite(SatelliteKind.WATER_CLARITY, -27.04, 153.2, -27.0, 153.24)
        client.satellite(SatelliteKind.WATER_CLARITY, -27.04, 153.2, -27.0, 153.24)
        assertEquals(2, copernicus)
    }

    @Test
    fun `a Copernicus picture that can't be read falls back to NASA's`() {
        val client = ConditionsClient(pause = {}, clock = { now }, satelliteHttp = { daily },
            satelliteBytes = { png(256, 256, idat = ByteArray(64) { -1 }) })
        val picture = client.satellite(SatelliteKind.WATER_CLARITY, -27.04, 153.2, -27.0, 153.24)
        assertEquals(SatelliteGrid.NASA, picture.source)
        assertTrue(picture.values.none { it.isNaN() })
    }

    @Test
    fun `NASA's 8-day picture isn't downloaded a second time to fill its own holes`() {
        var eightDay = 0
        val client = ConditionsClient(pause = {}, clock = { now },
            satelliteHttp = { url ->
                if ("8day" in url) {
                    eightDay++
                    eight
                } else {
                    throw ConditionsClient.NoDataException("NOAA has no water clarity here today (land, or no data)")
                }
            },
            satelliteBytes = { throw IOException("Copernicus down") })
        val picture = client.satellite(SatelliteKind.WATER_CLARITY, -27.04, 153.2, -27.0, 153.24)
        assertEquals(1, eightDay)
        assertEquals(SatelliteGrid.NASA, picture.source)
        assertEquals(1, picture.values.count { it.isNaN() })
    }

    @Test
    fun `NASA's days still have their holes filled from the 8-day picture, and stay NASA's`() {
        val holes = head + "2026-12-09T12:00:00Z,-27.0,153.2,0.1\n2026-12-09T12:00:00Z,-27.0,153.24,NaN\n" +
            "2026-12-09T12:00:00Z,-27.04,153.2,NaN\n2026-12-09T12:00:00Z,-27.04,153.24,NaN\n"
        var eightDay = 0
        val client = ConditionsClient(pause = {}, clock = { now },
            satelliteHttp = { url -> if ("8day" in url) eight.also { eightDay++ } else holes },
            satelliteBytes = { throw IOException("Copernicus down") })
        val picture = client.satellite(SatelliteKind.WATER_CLARITY, -27.04, 153.2, -27.0, 153.24)
        assertEquals(1, eightDay)
        assertEquals(SatelliteGrid.NASA, picture.source)
        assertEquals(1, picture.values.count { it.isNaN() })
    }

    private fun roundTrip(a: ConditionsArea): ConditionsArea =
        ConditionsStore.read(ByteArrayInputStream(ByteArrayOutputStream().also { ConditionsStore.write(a, it) }.toByteArray()))

    @Test
    fun `who made the clarity picture survives saving, and is credited alone`() {
        val grid = GeoGrid(doubleArrayOf(-20.0, -19.9), doubleArrayOf(149.0, 149.1))
        val clarity = SatelliteGrid(SatelliteKind.WATER_CLARITY, grid, 5L, floatArrayOf(0.1f, 0.2f, Float.NaN, 0.4f), SatelliteGrid.COPERNICUS)
        val chlorophyll = SatelliteGrid(SatelliteKind.CHLOROPHYLL, grid, 6L, floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f))
        val back = roundTrip(ConditionsArea("a", "Reef", -20.0, 149.0, -19.9, 149.1, 1L, null,
            mapOf(SatelliteKind.WATER_CLARITY to clarity, SatelliteKind.CHLOROPHYLL to chlorophyll)))
        val saved = back.satellites.getValue(SatelliteKind.WATER_CLARITY)
        assertEquals(SatelliteGrid.COPERNICUS, saved.source)
        assertTrue(saved.maybeCopernicus)
        assertFalse(saved.maybeNasa)
        assertEquals(0.4f, saved.values[3], 0f)
        assertEquals(5L, saved.dateMillis)
        assertNull(back.satellites.getValue(SatelliteKind.CHLOROPHYLL).source)
        // Drawn to the shore, it is still Copernicus's.
        assertEquals(SatelliteGrid.COPERNICUS, back.toShore(SatelliteKind.WATER_CLARITY)!!.source)

        val nasa = roundTrip(ConditionsArea("a", "Reef", -20.0, 149.0, -19.9, 149.1, 1L, null,
            mapOf(SatelliteKind.WATER_CLARITY to clarity.from(SatelliteGrid.NASA)))).satellites.getValue(SatelliteKind.WATER_CLARITY)
        assertTrue(nasa.maybeNasa)
        assertFalse(nasa.maybeCopernicus)
    }

    @Test
    fun `a clarity picture saved before its maker was kept credits both`() {
        val grid = GeoGrid(doubleArrayOf(-20.0, -19.9), doubleArrayOf(149.0, 149.1))
        val clarity = SatelliteGrid(SatelliteKind.WATER_CLARITY, grid, 5L, floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f))
        val back = roundTrip(ConditionsArea("a", "Reef", -20.0, 149.0, -19.9, 149.1, 1L, null, mapOf(SatelliteKind.WATER_CLARITY to clarity)))
        val saved = back.satellites.getValue(SatelliteKind.WATER_CLARITY)
        assertNull(saved.source)
        assertTrue(saved.maybeCopernicus && saved.maybeNasa)
    }
}
