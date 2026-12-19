package au.opendepth.app.conditions

import au.opendepth.app.conditions.HourlySeaTemp.Source
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.time.ZoneId
import java.util.Locale

/** The hourly satellite sea temperature: where it reaches, what's asked for, and how the hours are put together. */
class HourlySeaTempTest {
    private val hour = 3_600_000L

    // Where the GOES satellites see ------------------------------------------------------

    @Test
    fun `off California and Hawaii are covered, off New South Wales and Western Australia are not`() {
        // Monterey Bay: both satellites see it, GOES-West (overhead nearer) first.
        assertEquals(listOf(Source.GOES_WEST, Source.GOES_EAST), HourlySeaTemp.goesCoverage(36.6, -122.2))
        // Oahu: GOES-West only.
        assertEquals(listOf(Source.GOES_WEST), HourlySeaTemp.goesCoverage(21.2, -158.2))
        // Off Florida: GOES-East only.
        assertEquals(listOf(Source.GOES_EAST), HourlySeaTemp.goesCoverage(25.6, -79.9))
        // Off Sydney, off Perth, off Hobart: nothing hourly.
        assertTrue(HourlySeaTemp.goesCoverage(-34.0, 151.6).isEmpty())
        assertTrue(HourlySeaTemp.goesCoverage(-32.0, 115.5).isEmpty())
        assertTrue(HourlySeaTemp.goesCoverage(-43.0, 147.5).isEmpty())
        // Beyond 60 degrees: neither.
        assertTrue(HourlySeaTemp.goesCoverage(62.0, -150.0).isEmpty())
        assertTrue(HourlySeaTemp.goesCoverage(-61.0, -60.0).isEmpty())
    }

    @Test
    fun `GOES-West reaches across the date line`() {
        assertEquals(listOf(Source.GOES_WEST), HourlySeaTemp.goesCoverage(-18.0, 178.5))
        assertEquals(listOf(Source.GOES_WEST), HourlySeaTemp.goesCoverage(-14.0, -171.5))
        assertEquals(listOf(Source.GOES_WEST), HourlySeaTemp.goesCoverage(0.0, 180.0))
        assertEquals(listOf(Source.GOES_WEST), HourlySeaTemp.goesCoverage(0.0, -180.0))
        // Counted on past 180 (190 east is 170 west): the same.
        assertEquals(listOf(Source.GOES_WEST), HourlySeaTemp.goesCoverage(0.0, 190.0))
        // West of 165 east: no.
        assertTrue(HourlySeaTemp.goesCoverage(-9.0, 160.0).isEmpty())
        // Between the two: the Gulf of Mexico is GOES-East's, the far east Atlantic beyond 16 west no one's.
        assertEquals(listOf(Source.GOES_EAST), HourlySeaTemp.goesCoverage(27.0, -90.0))
        assertTrue(HourlySeaTemp.goesCoverage(40.0, -10.0).isEmpty())
    }

    @Test
    fun `an area is covered by its middle`() {
        val monterey = ConditionsArea("m", "Monterey", 34.8, -124.4, 38.4, -120.0, 0L, null, emptyMap())
        val sydney = ConditionsArea("s", "Sydney", -35.8, 149.4, -32.2, 153.8, 0L, null, emptyMap())
        assertTrue(HourlySeaTemp.covers(monterey))
        assertFalse(HourlySeaTemp.covers(sydney))
    }

    // Show on the map ----------------------------------------------------------------------

    private val base = listOf(
        ColourChoice.WIND, ColourChoice.CURRENT, ColourChoice.SEA_TEMP_SATELLITE, ColourChoice.SEA_TEMP_BLEND,
        ColourChoice.SEA_TEMP_BREAKS, ColourChoice.CHLOROPHYLL
    )

    @Test
    fun `the hourly map is offered only where the passes reach`() {
        val monterey = HourlySeaTemp.mapChoices(base, 36.6 to -122.2)
        assertEquals(
            listOf(
                ColourChoice.WIND, ColourChoice.CURRENT, ColourChoice.SEA_TEMP_SATELLITE, ColourChoice.SEA_TEMP_BLEND,
                ColourChoice.SEA_TEMP_BREAKS, ColourChoice.SEA_TEMP_HOURLY, ColourChoice.CHLOROPHYLL
            ),
            monterey
        )
        // Off Sydney (and with no area at all): never an empty choice.
        assertEquals(base, HourlySeaTemp.mapChoices(base, -34.0 to 151.6))
        assertEquals(base, HourlySeaTemp.mapChoices(base, null))
        assertFalse(ColourChoice.SEA_TEMP_HOURLY in HourlySeaTemp.mapChoices(base + ColourChoice.SEA_TEMP_HOURLY, -27.95 to 153.45))
        // Offered once, even when the list had it.
        assertEquals(1, HourlySeaTemp.mapChoices(base + ColourChoice.SEA_TEMP_HOURLY, 21.2 to -158.2).count { it == ColourChoice.SEA_TEMP_HOURLY })
        // The day and night blend covers Australia: it's always in the list.
        assertTrue(ColourChoice.SEA_TEMP_BLEND in HourlySeaTemp.mapChoices(base, -34.0 to 151.6))
    }

    // The requests --------------------------------------------------------------------------

    @Test
    fun `the request asks for the last six hours, thinned to 120 cells a side`() {
        val url = HourlySeaTemp.url(Source.GOES_WEST, 34.8, -124.4, 38.4, -120.0)!!
        assertTrue(url, url.startsWith("https://coastwatch.pfeg.noaa.gov/erddap/griddap/goes_west.nc?sea_surface_temperature%5B"))
        assertTrue(url, url.contains("%5Blast-5:1:last%5D"))
        // Latitudes north first on this server, and the quality with the temperature, over the same cells.
        assertTrue(url, url.contains("%5B(38.400):2:(34.800)%5D%5B(-124.400):2:(-120.000)%5D"))
        assertTrue(url, url.contains(",quality_level%5Blast-5:1:last%5D%5B(38.400):2:(34.800)%5D"))
        val east = HourlySeaTemp.url(Source.GOES_EAST, 24.0, -82.0, 27.6, -78.4)!!
        assertTrue(east, east.startsWith("https://cwcgom.aoml.noaa.gov/erddap/griddap/goes19SSThourly.nc?sst%5Blast-5:1:last%5D"))
        assertTrue(east, east.contains("%5B(24.000):2:(27.600)%5D%5B(-82.000):2:(-78.400)%5D"))
        assertFalse("no quality on this server", east.contains("quality"))
        // Every size stays within 120 cells a side.
        for (side in listOf(0.5, 2.0, 2.4, 2.41, 3.6, 7.2, 10.0)) {
            val u = HourlySeaTemp.url(Source.GOES_WEST, 30.0, -125.0, 30.0 + side, -125.0 + side)!!
            val stride = Regex("""\):(\d+):\(""").find(u)!!.groupValues[1].toInt()
            assertTrue("$side° gives ${side / 0.02 / stride} cells", side / 0.02 / stride <= 120.0 + 1e-6)
            assertTrue(stride == 1 || side / 0.02 / (stride - 1) > 120.0)
        }
    }

    @Test
    fun `requests stay inside each server and handle the date line`() {
        // Past GOES-East's western edge (134 west) and its 60 degrees: cut to what it has.
        val east = HourlySeaTemp.url(Source.GOES_EAST, 57.0, -136.0, 61.0, -132.0)!!
        assertTrue(east, east.contains("(57.000):1:(59.990)") || east.contains("(57.000):2:(59.990)"))
        assertTrue(east, east.contains("(-133.990):"))
        // Nothing of it on the server: no request.
        assertNull(HourlySeaTemp.url(Source.GOES_EAST, 20.0, -150.0, 22.0, -140.0))
        // An area against the date line: the edge is the server's last column, never past it.
        val fiji = HourlySeaTemp.url(Source.GOES_WEST, -19.0, 178.0, -17.0, 180.0)!!
        assertTrue(fiji, fiji.contains(":(179.990)%5D"))
        // Longitudes counted past 180 are brought back to degrees west.
        val samoa = HourlySeaTemp.url(Source.GOES_WEST, -15.0, 187.0, -13.0, 189.0)!!
        assertTrue(samoa, samoa.contains("(-173.000):1:(-171.000)"))
        // The area's requests: the nearer satellite first; Australia none.
        assertEquals(listOf(Source.GOES_WEST, Source.GOES_EAST), HourlySeaTemp.urls(34.8, -124.4, 38.4, -120.0).map { it.first })
        assertTrue(HourlySeaTemp.urls(-35.8, 149.4, -32.2, 153.8).isEmpty())
    }

    // Putting the hours together ---------------------------------------------------------------

    private fun fixture(name: String): ByteArray = javaClass.classLoader!!.getResourceAsStream("goes/$name")!!.readBytes()

    @Test
    fun `a real GOES-West answer gives each cell its newest clear value`() {
        // Six hours off Monterey, ending 2026-12-19 04:00 UTC; the last three were all cloud.
        val last = 1_797_652_800_000L
        val picture = HourlySeaTemp.composite(fixture("goes_west_monterey.nc"), Source.GOES_WEST, last + hour)
        assertEquals(SatelliteKind.SEA_TEMP_HOURLY, picture.kind)
        assertEquals("goes18", picture.source)
        // Dated by the newest hour that gave a value (01:00), not the newest the server had.
        assertEquals(last - 3 * hour, picture.dateMillis)
        // Latitudes come north first: the grid runs south to north.
        assertEquals(36.51, picture.grid.south, 1e-4)
        assertEquals(36.71, picture.grid.north, 1e-4)
        assertEquals(-122.31, picture.grid.west, 1e-4)
        fun at(lat: Double, lng: Double) = picture.values[picture.grid.index(picture.grid.lats.indexOfFirst { kotlin.math.abs(it - lat) < 1e-3 }, picture.grid.lngs.indexOfFirst { kotlin.math.abs(it - lng) < 1e-3 })]
        assertEquals(18.11f, at(36.71, -122.11), 0.005f) // the 01:00 pass
        assertEquals(18.05f, at(36.51, -122.11), 0.005f) // 00:00
        assertEquals(18.20f, at(36.71, -122.31), 0.005f) // 23:00 the day before
        assertEquals(18.23f, at(36.61, -122.21), 0.005f)
        // Quality 0 in its only hour: left out.
        assertTrue(at(36.51, -122.31).isNaN())
    }

    @Test
    fun `passes older than 12 hours are left out`() {
        val first = 1_797_634_800_000L
        // The first hour is now 12 h and a bit old: its cells go, the later ones stay.
        val picture = HourlySeaTemp.composite(fixture("goes_west_monterey.nc"), Source.GOES_WEST, first + 12 * hour + 1)
        assertEquals(2, picture.values.count { !it.isNaN() })
        // All of it that old: nothing.
        try {
            HourlySeaTemp.composite(fixture("goes_west_monterey.nc"), Source.GOES_WEST, first + 20 * hour)
            fail("expected no data")
        } catch (e: ConditionsClient.NoDataException) {
            assertTrue(e.message!!.contains("cloud"))
        }
    }

    @Test
    fun `a GOES-East answer all cloud is no data`() {
        try {
            HourlySeaTemp.composite(fixture("goes19_miami.nc"), Source.GOES_EAST, 1_797_645_600_000L + hour)
            fail("expected no data")
        } catch (e: ConditionsClient.NoDataException) {
            // Fine: the engine leaves what's saved and asks again in an hour.
        }
    }

    @Test
    fun `newest valid value wins, low quality and fill values are dropped`() {
        val now = 1_800_000_000_000L
        val t0 = now / 1000 - 3 * 3600 // three hours ago
        val times = doubleArrayOf(t0.toDouble(), (t0 + 3600).toDouble(), (t0 + 7200).toDouble())
        // Two latitudes (north first) by two longitudes, counted past 180 (190 east is 170 west).
        val lats = doubleArrayOf(21.04, 21.02)
        val lngs = doubleArrayOf(189.98, 190.0)
        val fill = -327.68
        val sst = doubleArrayOf(
            // hour 0
            20.0, 20.1, 20.2, 20.3,
            // hour 1
            21.0, fill, 21.2, 21.3,
            // hour 2 (newest)
            22.0, 22.1, Double.NaN, 99.0
        )
        val quality = doubleArrayOf(
            5.0, 5.0, 5.0, 5.0,
            5.0, 5.0, 4.0, 5.0,
            3.0, 5.0, 5.0, 5.0
        )
        val bytes = NetCdfWriter.write(
            listOf("time" to 3, "latitude" to 2, "longitude" to 2),
            listOf(
                NetCdfWriter.Variable("time", listOf(0), NetCdfWriter.DOUBLE, times),
                NetCdfWriter.Variable("latitude", listOf(1), NetCdfWriter.FLOAT, lats),
                NetCdfWriter.Variable("longitude", listOf(2), NetCdfWriter.FLOAT, lngs),
                NetCdfWriter.Variable("sea_surface_temperature", listOf(0, 1, 2), NetCdfWriter.FLOAT, sst, mapOf("_FillValue" to fill)),
                NetCdfWriter.Variable("quality_level", listOf(0, 1, 2), NetCdfWriter.BYTE, quality, mapOf("_FillValue" to -128.0))
            )
        )
        val picture = HourlySeaTemp.composite(bytes, Source.GOES_WEST, now)
        assertEquals(now - hour, picture.dateMillis)
        val g = picture.grid
        // Longitudes back in degrees west, the grid south to north.
        assertEquals(-170.02, g.west, 1e-3)
        assertEquals(-170.0, g.east, 1e-3)
        assertEquals(21.02, g.south, 1e-3)
        // North-west cell: the newest is quality 3, so the hour before.
        assertEquals(21.0f, picture.values[g.index(1, 0)], 1e-4f)
        // North-east: the newest, quality 5.
        assertEquals(22.1f, picture.values[g.index(1, 1)], 1e-4f)
        // South-west: newest NaN, then quality 4 (good enough).
        assertEquals(21.2f, picture.values[g.index(0, 0)], 1e-4f)
        // South-east: 99 °C isn't the sea; the hour before is.
        assertEquals(21.3f, picture.values[g.index(0, 1)], 1e-4f)
    }

    @Test
    fun `the newest hour that gave anything dates the picture`() {
        val now = 1_800_000_000_000L
        val t = now / 1000 - 3600
        val bytes = NetCdfWriter.write(
            listOf("time" to 2, "latitude" to 1, "longitude" to 2),
            listOf(
                NetCdfWriter.Variable("time", listOf(0), NetCdfWriter.DOUBLE, doubleArrayOf((t - 3600).toDouble(), t.toDouble())),
                NetCdfWriter.Variable("latitude", listOf(1), NetCdfWriter.FLOAT, doubleArrayOf(25.0)),
                NetCdfWriter.Variable("longitude", listOf(2), NetCdfWriter.FLOAT, doubleArrayOf(-80.0, -79.98)),
                NetCdfWriter.Variable("sst", listOf(0, 1, 2), NetCdfWriter.FLOAT, doubleArrayOf(25.0, 25.1, Double.NaN, Double.NaN), mapOf("_FillValue" to Double.NaN))
            )
        )
        val picture = HourlySeaTemp.composite(bytes, Source.GOES_EAST, now)
        assertEquals((t - 3600) * 1000, picture.dateMillis)
        assertEquals("goes19", picture.source)
        assertEquals(2, picture.values.count { !it.isNaN() })
    }

    // When, the card and the credits -----------------------------------------------------------

    @Test
    fun `a fresh look at most once an hour`() {
        val now = 1_800_000_000_000L
        assertTrue(HourlySeaTemp.due(null, now))
        assertFalse(HourlySeaTemp.due(now - 59 * 60_000L, now))
        assertTrue(HourlySeaTemp.due(now - hour, now))
        // A clock that went back a long way doesn't hold it off for good.
        assertTrue(HourlySeaTemp.due(now + 3 * hour, now))
    }

    @Test
    fun `the card says when the passes run to`() {
        val zone = ZoneId.of("Australia/Perth")
        val now = java.time.ZonedDateTime.of(2026, 12, 19, 16, 30, 0, 0, zone).toInstant().toEpochMilli()
        assertEquals("14:00", HourlySeaTemp.passTime(now - 150 * 60_000L, now, zone, Locale.US))
        assertEquals("Fri 23:00", HourlySeaTemp.passTime(now - 17 * hour - 30 * 60_000L, now, zone, Locale.US))
        // A picture kept for weeks offline says its date, not just a weekday.
        assertEquals("28 Nov 14:00", HourlySeaTemp.passTime(now - 21 * 24 * hour - 150 * 60_000L, now, zone, Locale.US))
    }

    @Test
    fun `each satellite's own credit, both when not noted`() {
        val grid = GeoGrid(doubleArrayOf(1.0, 2.0), doubleArrayOf(1.0, 2.0))
        fun picture(source: String?) = SatelliteGrid(SatelliteKind.SEA_TEMP_HOURLY, grid, 0L, FloatArray(4), source)
        assertEquals(listOf(Source.GOES_WEST.credit), HourlySeaTemp.credits(picture("goes18")))
        assertEquals(listOf(Source.GOES_EAST.credit), HourlySeaTemp.credits(picture("goes19")))
        assertEquals(2, HourlySeaTemp.credits(picture(null)).size)
        assertTrue(Source.GOES_WEST.credit.contains("GHRSST") && Source.GOES_WEST.credit.contains("NOAA"))
        assertTrue(Source.GOES_EAST.credit.contains("NOAA AOML"))
        // In the attribution line with the other satellite maps; the blend has its own.
        val credits = SatelliteCredits.of(mapOf(
            SatelliteKind.SEA_TEMP_HOURLY to picture("goes18"),
            SatelliteKind.SEA_TEMP_BLEND to SatelliteGrid(SatelliteKind.SEA_TEMP_BLEND, grid, 0L, FloatArray(4))
        ))
        assertEquals(listOf(SatelliteCredits.GEO_POLAR_BLEND, Source.GOES_WEST.credit), credits)
    }

    // The kinds ------------------------------------------------------------------------------------

    @Test
    fun `the hourly passes stay out of the daily round, the blend is in it`() {
        assertFalse(SatelliteKind.SEA_TEMP_HOURLY in SatelliteKind.observed)
        assertTrue(SatelliteKind.SEA_TEMP_BLEND in SatelliteKind.observed)
        assertFalse(SatelliteKind.SEA_TEMP_BLEND.required)
        assertEquals(SatelliteKind.SEA_TEMP_HOURLY, ColourChoice.SEA_TEMP_HOURLY.satellite)
        assertEquals(SatelliteKind.SEA_TEMP_BLEND, ColourChoice.SEA_TEMP_BLEND.satellite)
        assertTrue(ColourChoice.SEA_TEMP_HOURLY.isTemperature && ColourChoice.SEA_TEMP_BLEND.isTemperature)
        // No forecast slider over either: they're satellite pictures.
        assertEquals(ArrowChoice.NONE, ArrowChoice.SAME.resolve(ColourChoice.SEA_TEMP_HOURLY))
        assertEquals(ArrowChoice.NONE, ArrowChoice.SAME.resolve(ColourChoice.SEA_TEMP_BLEND))
        // Never fronts, breaks or temperature lines from the hourly passes.
        assertTrue(FrontMode.WITH_MAPS.kindsOver(ColourChoice.SEA_TEMP_HOURLY).isEmpty())
        assertNull(OverChoice.matchingTempLines(ColourChoice.SEA_TEMP_HOURLY))
        assertNull(OverChoice.MATCHING.tempLinesFrom(ColourChoice.SEA_TEMP_HOURLY))
        assertEquals(SatelliteKind.SEA_TEMP, OverChoice.TEMP_LINES.tempLinesFrom(ColourChoice.SEA_TEMP_HOURLY))
    }

    @Test
    fun `the day and night blend comes from NOAA CoastWatch, PolarWatch as its backup`() {
        val urls = ConditionsClient.satelliteUrls(SatelliteKind.SEA_TEMP_BLEND, -35.8, 149.4, -32.2, 153.8)
        assertEquals(2, urls.size)
        assertTrue(urls[0], urls[0].startsWith("https://coastwatch.noaa.gov/erddap/griddap/noaacwBLENDEDsstDLDaily.csv?analysed_sst%5Blast%5D"))
        assertTrue(urls[1], urls[1].startsWith("https://polarwatch.noaa.gov/erddap/griddap/noaacwBLENDEDsstDLDaily.csv?"))
        // Read as the other daily pictures are.
        val csv = "time,latitude,longitude,analysed_sst\nUTC,degrees_north,degrees_east,degree_C\n" +
            "2026-12-17T12:00:00Z,-34.075,151.525,23.359993\n2026-12-17T12:00:00Z,-34.075,151.575,23.379993\n" +
            "2026-12-17T12:00:00Z,-34.025,151.525,23.549994\n2026-12-17T12:00:00Z,-34.025,151.575,NaN\n"
        val picture = ConditionsClient.parseErddapCsv(csv, SatelliteKind.SEA_TEMP_BLEND)
        assertEquals(java.time.Instant.parse("2026-12-17T12:00:00Z").toEpochMilli(), picture.dateMillis)
        assertEquals(23.36f, picture.values[0], 0.001f)
        assertTrue(picture.values[3].isNaN())
        // The hourly passes aren't ERDDAP tables of that kind.
        assertTrue(ConditionsClient.satelliteUrls(SatelliteKind.SEA_TEMP_HOURLY, 34.8, -124.4, 38.4, -120.0).isEmpty())
    }

    @Test
    fun `the client asks the nearer satellite first and moves on when its server is down`() {
        val asked = mutableListOf<String>()
        val now = 1_800_000_000_000L
        val t = now / 1000 - 3600
        val east = NetCdfWriter.write(
            listOf("time" to 1, "latitude" to 1, "longitude" to 2),
            listOf(
                NetCdfWriter.Variable("time", listOf(0), NetCdfWriter.DOUBLE, doubleArrayOf(t.toDouble())),
                NetCdfWriter.Variable("latitude", listOf(1), NetCdfWriter.FLOAT, doubleArrayOf(36.6)),
                NetCdfWriter.Variable("longitude", listOf(2), NetCdfWriter.FLOAT, doubleArrayOf(-122.2, -122.18)),
                NetCdfWriter.Variable("sst", listOf(0, 1, 2), NetCdfWriter.FLOAT, doubleArrayOf(14.5, 14.6), mapOf("_FillValue" to Double.NaN))
            )
        )
        val client = ConditionsClient(
            httpBytes = { url ->
                asked += url
                if ("goes_west" in url) throw ConditionsClient.ServiceBusyException("down")
                east
            },
            clock = { now }
        )
        val picture = client.satellite(SatelliteKind.SEA_TEMP_HOURLY, 34.8, -124.4, 38.4, -120.0)
        assertEquals(2, asked.size)
        assertTrue(asked[0].contains("goes_west"))
        assertTrue(asked[1].contains("goes19SSThourly"))
        assertEquals("goes19", picture.source)
        assertEquals(14.5f, picture.values[0], 1e-4f)
        // The west server is now left alone a while: the next look goes straight to the east's.
        asked.clear()
        client.satellite(SatelliteKind.SEA_TEMP_HOURLY, 34.8, -124.4, 38.4, -120.0)
        assertEquals(1, asked.size)
        assertTrue(asked[0].contains("goes19SSThourly"))
        // Off Sydney: nothing asked at all.
        asked.clear()
        val sydney = runCatching { client.satellite(SatelliteKind.SEA_TEMP_HOURLY, -35.8, 149.4, -32.2, 153.8) }
        assertTrue(asked.isEmpty())
        assertTrue(sydney.exceptionOrNull() is ConditionsClient.NoDataException)
        assertNotNull(sydney.exceptionOrNull()!!.message)
    }
}

/** Writes a small NetCDF-3 "classic" file, for test answers. */
object NetCdfWriter {
    const val BYTE = 1
    const val FLOAT = 5
    const val DOUBLE = 6

    class Variable(val name: String, val dims: List<Int>, val type: Int, val values: DoubleArray, val attributes: Map<String, Double> = emptyMap())

    fun write(dims: List<Pair<String, Int>>, variables: List<Variable>): ByteArray {
        fun size(type: Int) = when (type) { BYTE -> 1; FLOAT -> 4; else -> 8 }
        fun padded(n: Int) = (n + 3) / 4 * 4
        fun header(begins: IntArray): ByteArray {
            val bytes = ByteArrayOutputStream()
            val out = DataOutputStream(bytes)
            fun name(text: String) {
                val b = text.toByteArray()
                out.writeInt(b.size)
                out.write(b)
                repeat(padded(b.size) - b.size) { out.write(0) }
            }
            fun value(type: Int, v: Double) = when (type) {
                BYTE -> out.writeByte(v.toInt())
                FLOAT -> out.writeFloat(v.toFloat())
                else -> out.writeDouble(v)
            }
            out.write("CDF".toByteArray())
            out.writeByte(1)
            out.writeInt(0)
            out.writeInt(0x0A)
            out.writeInt(dims.size)
            for ((n, length) in dims) {
                name(n)
                out.writeInt(length)
            }
            out.writeInt(0)
            out.writeInt(0)
            out.writeInt(0x0B)
            out.writeInt(variables.size)
            variables.forEachIndexed { i, v ->
                name(v.name)
                out.writeInt(v.dims.size)
                v.dims.forEach { out.writeInt(it) }
                if (v.attributes.isEmpty()) {
                    out.writeInt(0)
                    out.writeInt(0)
                } else {
                    out.writeInt(0x0C)
                    out.writeInt(v.attributes.size)
                    for ((key, a) in v.attributes) {
                        name(key)
                        out.writeInt(v.type)
                        out.writeInt(1)
                        value(v.type, a)
                        repeat(padded(size(v.type)) - size(v.type)) { out.write(0) }
                    }
                }
                out.writeInt(v.type)
                out.writeInt(padded(v.values.size * size(v.type)))
                out.writeInt(begins[i])
            }
            out.flush()
            return bytes.toByteArray()
        }
        val headerSize = header(IntArray(variables.size)).size
        val begins = IntArray(variables.size)
        var at = headerSize
        variables.forEachIndexed { i, v ->
            begins[i] = at
            at += padded(v.values.size * size(v.type))
        }
        val bytes = ByteArrayOutputStream()
        bytes.write(header(begins))
        val out = DataOutputStream(bytes)
        for (v in variables) {
            for (x in v.values) when (v.type) {
                BYTE -> out.writeByte(x.toInt())
                FLOAT -> out.writeFloat(x.toFloat())
                else -> out.writeDouble(x)
            }
            val n = v.values.size * size(v.type)
            repeat(padded(n) - n) { out.write(0) }
        }
        out.flush()
        return bytes.toByteArray()
    }
}
