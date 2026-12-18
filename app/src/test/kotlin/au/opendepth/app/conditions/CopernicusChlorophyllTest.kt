package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.Deflater

class CopernicusChlorophyllTest {

    private val day = 86_400_000L
    private val now = java.time.Instant.parse("2026-12-16T01:30:00Z").toEpochMilli()

    // Off Sydney.
    private val area = doubleArrayOf(-34.2, 151.2, -33.9, 151.5)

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

    private fun greyPixel(grey: Int) = (0xFF shl 24) or (grey * 0x010101)

    @Test
    fun `grey levels give the service's own values back within 6 percent, and clear is land`() {
        // Grey level and the service's point value (mg/m³) at the same pixel, December 2026.
        val measured = listOf(
            0 to 0.01132, 2 to 0.01273, 6 to 0.01517, 10 to 0.01724, 48 to 0.0582, 53 to 0.0676, 70 to 0.1268,
            75 to 0.1506, 85 to 0.2093, 92 to 0.2711, 99 to 0.3505, 101 to 0.3698, 108 to 0.4695, 121 to 0.7100,
            124 to 0.7896, 138 to 1.2708, 160 to 2.449, 168 to 3.061, 193 to 6.103, 207 to 8.917, 225 to 14.54
        )
        for ((grey, value) in measured) {
            val got = CopernicusChlorophyll.mgPerM3(greyPixel(grey))
            assertEquals("grey $grey", 1.0, got / value, 0.06)
        }
        // The top of the range asked for, and no further.
        assertEquals(30f, CopernicusChlorophyll.mgPerM3(greyPixel(255)), 0.1f)
        assertTrue(CopernicusChlorophyll.mgPerM3(0).isNaN())
        // Darker is less: the scale runs one way.
        assertTrue(CopernicusChlorophyll.mgPerM3(greyPixel(40)) < CopernicusChlorophyll.mgPerM3(greyPixel(41)))
    }

    @Test
    fun `the newest day there is, gap-filled over the whole area, with land left blank`() {
        val asked = mutableListOf<String>()
        val picture = CopernicusChlorophyll.picture(area[0], area[1], area[2], area[3], now) { url ->
            asked += url
            // Yesterday's isn't out yet.
            if ("TIME=2026-12-15" in url) throw ConditionsClient.ServiceRefusedException("400 InvalidParameterValue time")
            tile(100, landBefore = 128)
        }
        assertEquals(java.time.Instant.parse("2026-12-14T12:00:00Z").toEpochMilli(), picture.dateMillis)
        assertTrue(asked.all { "gapfree-multi-4km_P1D_202311/CHL&" in it })
        assertTrue(asked.all { "logScale" in it })
        assertTrue(asked.none { "TIME=2026-12-16" in it })
        assertEquals(SatelliteKind.CHLOROPHYLL, picture.kind)
        assertEquals(SatelliteGrid.COPERNICUS, picture.source)
        val values = picture.values.filter { !it.isNaN() }
        assertTrue(values.isNotEmpty())
        assertEquals(CopernicusChlorophyll.mgPerM3(greyPixel(100)), values.first(), 1e-6f)
        assertTrue(picture.grid.south <= area[0] && picture.grid.north >= area[2] && picture.grid.west <= area[1] && picture.grid.east >= area[3])
    }

    @Test
    fun `no day in the last week is a refusal, not a picture`() {
        var asked = 0
        val e = runCatching {
            CopernicusChlorophyll.picture(area[0], area[1], area[2], area[3], now) { asked++; throw ConditionsClient.ServiceRefusedException("400") }
        }.exceptionOrNull()
        assertTrue("$e", e is ConditionsClient.ServiceRefusedException)
        assertEquals(CopernicusChlorophyll.DAYS_BACK, asked)
    }

    @Test
    fun `the app asks Copernicus first, and NOAA not at all when it answers`() {
        val noaa = mutableListOf<String>()
        val client = ConditionsClient(pause = {}, clock = { now },
            satelliteHttp = { url -> noaa += url; throw IOException("not wanted") },
            satelliteBytes = { url -> if ("TIME=2026-12-15" in url) throw ConditionsClient.ServiceRefusedException("400") else tile(90) })
        val picture = client.satellite(SatelliteKind.CHLOROPHYLL, area[0], area[1], area[2], area[3])
        assertTrue(noaa.isEmpty())
        assertEquals(SatelliteGrid.COPERNICUS, picture.source)
        // No cloud holes.
        assertTrue(picture.values.all { !it.isNaN() })
    }

    private fun noaaChlorophyll(url: String, dayText: String): String =
        if ("erdMH1" in url) "time,latitude,longitude,chlorophyll\nUTC,degrees_north,degrees_east,mg\n${dayText}T12:00:00Z,-34.0,151.3,0.4\n"
        else "time,altitude,latitude,longitude,chlor_a\nUTC,m,degrees_north,degrees_east,mg\n${dayText}T12:00:00Z,0.0,-34.0,151.3,0.4\n"

    @Test
    fun `NOAA's blend stands in when Copernicus fails, and Copernicus's server down is left alone a while`() {
        val noaa = mutableListOf<String>()
        var copernicus = 0
        val client = ConditionsClient(pause = {}, clock = { now },
            satelliteHttp = { url -> noaa += url; noaaChlorophyll(url, "2026-12-14") },
            satelliteBytes = { copernicus++; throw java.net.UnknownHostException(CopernicusTiles.HOST) })
        val first = client.satellite(SatelliteKind.CHLOROPHYLL, area[0], area[1], area[2], area[3])
        assertNotEquals(SatelliteGrid.COPERNICUS, first.source)
        assertTrue(noaa.first(), "noaacwN20VIIRSchlaDaily" in noaa.first())
        assertEquals(0.4f, first.values.first { !it.isNaN() }, 0.001f)
        assertEquals(1, copernicus)
        // The same server serves water clarity: neither asks it again just now.
        client.satellite(SatelliteKind.CHLOROPHYLL, area[0], area[1], area[2], area[3])
        runCatching { client.satellite(SatelliteKind.WATER_CLARITY, area[0], area[1], area[2], area[3]) }
        assertEquals(1, copernicus)
    }

    @Test
    fun `a broken answer from Copernicus falls through to NOAA's blend`() {
        val client = ConditionsClient(pause = {}, clock = { now },
            satelliteHttp = { url -> noaaChlorophyll(url, "2026-12-14") },
            satelliteBytes = { "not a picture".toByteArray() })
        val picture = client.satellite(SatelliteKind.CHLOROPHYLL, area[0], area[1], area[2], area[3])
        assertNotEquals(SatelliteGrid.COPERNICUS, picture.source)
        assertEquals(java.time.Instant.parse("2026-12-14T12:00:00Z").toEpochMilli(), picture.dateMillis)
    }

    // Credits and the card ----------------------------------------------------------

    private val grid = GeoGrid(doubleArrayOf(-34.0, -33.9), doubleArrayOf(151.3, 151.4))
    private fun sat(kind: SatelliteKind, source: String? = null) = SatelliteGrid(kind, grid, 5L, floatArrayOf(0.1f, 0.2f, 0.3f, 0.4f), source)

    @Test
    fun `Copernicus chlorophyll is credited to Copernicus Marine alone`() {
        val credits = SatelliteCredits.of(mapOf(SatelliteKind.CHLOROPHYLL to sat(SatelliteKind.CHLOROPHYLL, SatelliteGrid.COPERNICUS)))
        assertEquals(listOf(SatelliteCredits.COPERNICUS_OCEAN_COLOUR), credits)
        assertTrue("moi-00279" in credits.single())
    }

    @Test
    fun `NOAA's chlorophyll keeps its credits, Sentinel's included`() {
        val credits = SatelliteCredits.of(mapOf(SatelliteKind.CHLOROPHYLL to sat(SatelliteKind.CHLOROPHYLL)))
        assertEquals(listOf("NOAA CoastWatch", "NASA Ocean Biology (Aqua MODIS)", "contains modified Copernicus Sentinel data"), credits)
    }

    @Test
    fun `clarity and chlorophyll both from Copernicus name it once`() {
        val credits = SatelliteCredits.of(mapOf(
            SatelliteKind.CHLOROPHYLL to sat(SatelliteKind.CHLOROPHYLL, SatelliteGrid.COPERNICUS),
            SatelliteKind.WATER_CLARITY to sat(SatelliteKind.WATER_CLARITY, SatelliteGrid.COPERNICUS),
            SatelliteKind.SEA_TEMP to sat(SatelliteKind.SEA_TEMP)
        ))
        assertEquals(listOf("NOAA CoastWatch", "NASA JPL MUR", SatelliteCredits.COPERNICUS_OCEAN_COLOUR), credits)
    }

    @Test
    fun `the other maps are credited as before`() {
        val credits = SatelliteCredits.of(mapOf(
            SatelliteKind.SEA_LEVEL to sat(SatelliteKind.SEA_LEVEL),
            SatelliteKind.WATER_CLARITY to sat(SatelliteKind.WATER_CLARITY, SatelliteGrid.NASA),
            SatelliteKind.TEMP_BELOW to sat(SatelliteKind.TEMP_BELOW)
        ))
        assertEquals(listOf("NOAA CoastWatch", "NASA Ocean Biology (Aqua MODIS)", "contains modified Copernicus Sentinel data", "AVISO+", "HYCOM"), credits)
        // The ocean model alone needs no satellite credit.
        assertTrue(SatelliteCredits.of(mapOf(SatelliteKind.MODEL_SEA_LEVEL to sat(SatelliteKind.MODEL_SEA_LEVEL, SatelliteGrid.COPERNICUS))).isEmpty())
    }

    @Test
    fun `the card says which kind of chlorophyll map it is`() {
        assertEquals("Satellite map for 14 Dec (gaps filled)",
            SatelliteCredits.chlorophyllCardLine(sat(SatelliteKind.CHLOROPHYLL, SatelliteGrid.COPERNICUS), "14 Dec"))
        assertEquals("Satellite map of the 5 days to 14 Dec", SatelliteCredits.chlorophyllCardLine(sat(SatelliteKind.CHLOROPHYLL), "14 Dec"))
    }

    @Test
    fun `who made the chlorophyll survives saving`() {
        val area = ConditionsArea("a", "Sydney", -34.0, 151.3, -33.9, 151.4, 1L, null,
            mapOf(SatelliteKind.CHLOROPHYLL to sat(SatelliteKind.CHLOROPHYLL, SatelliteGrid.COPERNICUS)))
        val back = ConditionsStore.read(ByteArrayInputStream(ByteArrayOutputStream().also { ConditionsStore.write(area, it) }.toByteArray()))
        val saved = back.satellites.getValue(SatelliteKind.CHLOROPHYLL)
        assertEquals(SatelliteGrid.COPERNICUS, saved.source)
        assertEquals(0.4f, saved.values[3], 0f)
        assertFalse(SatelliteCredits.of(back.satellites).contains("NOAA CoastWatch"))
    }
}
