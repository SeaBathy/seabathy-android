package au.opendepth.app.tides

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.zip.Deflater
import kotlin.math.abs

class GaugeTidesTest {

    private val minute = 60_000L
    private val hour = 3_600_000L

    private val index: GaugeIndex by lazy { GaugeIndex.read(assetFile().inputStream()) }
    private val tides by lazy { GaugeTides(index) }

    private fun assetFile(): File =
        listOf(File("src/main/assets/${GaugeIndex.ASSET}"), File("app/src/main/assets/${GaugeIndex.ASSET}")).first { it.isFile }

    private fun millis(date: String, time: String, utcOffsetHours: Int = 0): Long =
        LocalDateTime.parse("${date}T$time").toInstant(ZoneOffset.ofHours(utcOffsetHours)).toEpochMilli()

    private class Reference(val timeMillis: Long, val heightM: Double, val isHigh: Boolean)

    private fun noaaConstants(station: GaugeTideFixtures.NoaaStation): HarmonicConstants {
        val rows = station.constants.lines().map { it.trim().split(" ") }
        return HarmonicConstants.of(
            rows.map { it[0] },
            rows.map { it[1].toDouble() },
            rows.map { it[2].toDouble() - if (it[0] == "M1") AstroTide.M1_NOAA_SHIFT_DEG else 0.0 }
        )
    }

    private fun noaaHighsLows(station: GaugeTideFixtures.NoaaStation): List<Reference> =
        station.highsLows.lines().map { it.trim().split(" ") }.map { Reference(millis(it[0], it[1]), it[2].toDouble(), it[3] == "H") }

    /** Highs and lows alternate in the tables: each is a high if above both its neighbours. */
    private fun portHighsLows(port: GaugeTideFixtures.Port): List<Reference> {
        val rows = port.rows.lines().map { it.trim().split(" ") }.map { millis(it[0], it[1], port.utcOffsetHours) to it[2].toDouble() }
        return rows.mapIndexed { i, (t, h) ->
            val other = if (i + 1 < rows.size) rows[i + 1].second else rows[i - 1].second
            Reference(t, h, h > other)
        }
    }

    /** For each reference high or low, the predicted one of the same kind nearest in time (within 3 hours). */
    private fun matches(reference: List<Reference>, predicted: List<TideExtreme>): List<Pair<Reference, TideExtreme>> =
        reference.map { r ->
            val p = predicted.filter { it.isHigh == r.isHigh }.minByOrNull { abs(it.timeMillis - r.timeMillis) }
            assertNotNull("no prediction for ${r.timeMillis}", p)
            assertTrue("nothing within 3 hours of ${r.timeMillis}", abs(p!!.timeMillis - r.timeMillis) <= 3 * hour)
            r to p
        }

    private fun median(values: List<Double>): Double = values.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }

    private fun yearOf(millis: Long): Int = java.time.Instant.ofEpochMilli(millis).atZone(ZoneOffset.UTC).year

    /** NOAA's tables take the nodal corrections at the middle of each year. */
    private fun midYear(year: Int): Long = millis("$year-07-02", "00:00")

    private fun checkAgainstNoaa(nodalMidYear: Boolean, minutes: Double, metres: Double, diurnalMinutes: Double) {
        for (station in GaugeTideFixtures.NOAA) {
            val constants = noaaConstants(station)
            for ((year, reference) in noaaHighsLows(station).groupBy { yearOf(it.timeMillis) }) {
                val nodalAt = if (nodalMidYear) midYear(year) else null
                val predicted = AstroTide.extremes(constants, reference.first().timeMillis - 6 * hour, reference.last().timeMillis + 6 * hour, nodalAt)
                // Pensacola's tide is diurnal and flat at the turn: there the time of a turn is loose, the height is not.
                val minutesHere = if (station.id == "8729840") diurnalMinutes else minutes
                for ((r, p) in matches(reference, predicted)) {
                    val dt = abs(p.timeMillis - r.timeMillis) / minute.toDouble()
                    assertTrue("${station.name} $year: ${dt} min out", dt <= minutesHere)
                    assertEquals("${station.name} $year at ${r.timeMillis}", r.heightM, p.heightM, metres)
                }
            }
        }
    }

    @Test
    fun `engine matches NOAA's own predictions from NOAA's constants`() {
        // NOAA's times are to the minute and heights to the mm.
        checkAgainstNoaa(nodalMidYear = true, minutes = 2.0, metres = 0.012, diurnalMinutes = 12.0)
    }

    @Test
    fun `daily nodal corrections stay within minutes and cm of NOAA's yearly ones`() {
        checkAgainstNoaa(nodalMidYear = false, minutes = 4.0, metres = 0.05, diurnalMinutes = 25.0)
    }

    @Test
    fun `engine knows every TICON and NOAA constituent`() {
        val bytes = assetFile().readBytes()
        assertTrue(index.gauges.size > 3000)
        val noaa = GaugeTideFixtures.NOAA.flatMap { s -> s.constants.lines().map { it.trim().substringBefore(" ") } }.toSet()
        for (name in noaa) assertTrue(name, AstroTide.index(name) >= 0)
        val standard37 = listOf(
            "M2", "S2", "N2", "K1", "M4", "O1", "M6", "MK3", "S4", "MN4", "NU2", "S6", "MU2", "2N2", "OO1", "LAM2", "S1", "M1",
            "J1", "MM", "SSA", "SA", "MSF", "MF", "RHO", "Q1", "T2", "R2", "2Q1", "P1", "2SM2", "M3", "L2", "2MK3", "K2", "M8", "MS4"
        )
        for (name in standard37) assertTrue(name, AstroTide.index(name) >= 0)
        // Every gauge decodes, with only known constituents, and the most it has is TICON's 50.
        var most = 0
        for (g in index.gauges) {
            val c = index.constants(g)
            most = maxOf(most, c.size)
            assertTrue(g.name, c.amplitude("M2") >= 0 && c.phasesDeg.all { it in 0.0..360.0 })
        }
        assertEquals(50, most)
        // Small in the app: the APK stores assets deflated.
        val deflater = Deflater(Deflater.BEST_COMPRESSION)
        deflater.setInput(bytes)
        deflater.finish()
        val buffer = ByteArray(bytes.size)
        val packed = deflater.deflate(buffer)
        assertTrue("$packed bytes packed", packed < 1_000_000)
    }

    @Test
    fun `TICON gauges match Maritime Safety Queensland's predictions`() {
        for (port in GaugeTideFixtures.MSQ) {
            val gauge = index.nearest(port.lat, port.lng)
            assertNotNull(port.name, gauge)
            val reference = portHighsLows(port)
            val predicted = tides.extremes(gauge!!, reference.first().timeMillis - 6 * hour, reference.last().timeMillis + 6 * hour)
            val pairs = matches(reference, predicted)
            val minutes = pairs.map { (r, p) -> abs(p.timeMillis - r.timeMillis) / minute.toDouble() }
            // MSQ's heights are above LAT: its mean sea level above LAT brings ours there.
            val heights = pairs.map { (r, p) -> abs(p.heightM + port.mslAboveDatumM!! - r.heightM) }
            val ranges = pairs.zipWithNext { a, b -> abs(abs(a.second.heightM - b.second.heightM) - abs(a.first.heightM - b.first.heightM)) }
            assertTrue("${port.name}: median ${median(minutes)} min", median(minutes) <= 5.0)
            assertTrue("${port.name}: worst ${minutes.max()} min", minutes.max() <= 18.0)
            assertTrue("${port.name}: median ${median(heights)} m", median(heights) <= 0.05)
            assertTrue("${port.name}: median range ${median(ranges)} m", median(ranges) <= 0.07)
        }
    }

    @Test
    fun `TICON gauges match LINZ's predictions for New Zealand`() {
        for (port in GaugeTideFixtures.LINZ) {
            val gauge = index.nearest(port.lat, port.lng)
            assertNotNull(port.name, gauge)
            val reference = portHighsLows(port)
            val predicted = tides.extremes(gauge!!, reference.first().timeMillis - 6 * hour, reference.last().timeMillis + 6 * hour)
            val pairs = matches(reference, predicted)
            val minutes = pairs.map { (r, p) -> abs(p.timeMillis - r.timeMillis) / minute.toDouble() }
            // LINZ gives heights to 0.1 m above chart datum: compare the rise and fall.
            val ranges = pairs.zipWithNext { a, b -> abs(abs(a.second.heightM - b.second.heightM) - abs(a.first.heightM - b.first.heightM)) }
            assertTrue("${port.name}: median ${median(minutes)} min", median(minutes) <= 6.0)
            assertTrue("${port.name}: worst ${minutes.max()} min", minutes.max() <= 13.0)
            assertTrue("${port.name}: median range ${median(ranges)} m", median(ranges) <= 0.06)
        }
    }

    @Test
    fun `nearest gauge is the closest within its reach`() {
        // Fort Denison and Port Jackson are 4 km apart.
        assertEquals("Sydney Fort Denison", index.nearest(-33.8547, 151.2258)?.name)
        assertEquals("Sydney Port Jackson", index.nearest(-33.83, 151.255)?.name)
        // Darwin's gauge, the only one for 400 km: 8 km away yes, 12 km no.
        val darwin = index.nearest(-12.4718 + 8.0 / 111.2, 130.8459)
        assertEquals("Darwin", darwin?.name)
        assertTrue(!darwin!!.isRiver && darwin.reachM == 10_000.0)
        assertNull(index.nearest(-12.4718 + 12.0 / 111.2, 130.8459))
        // A river gauge reaches 5 km.
        val river = index.nearest(29.309137 + 4.0 / 111.2, -96.103848)
        assertNotNull(river)
        assertTrue(river!!.isRiver && river.country == "USA")
        assertNull(index.nearest(29.309137 + 6.0 / 111.2, -96.103848))
        // Open ocean, and nonsense.
        assertNull(index.nearest(0.0, -140.0))
        assertNull(index.nearest(Double.NaN, 151.0))
    }

    @Test
    fun `lowest astronomical tide is where the charts put it`() {
        // Fort Denison: LAT 0.92 m below mean sea level on the charts; Broome about 5.3 m.
        val sydney = -tides.lowestAstronomical(index.nearest(-33.8547, 151.2258)!!)
        assertTrue("Sydney $sydney", sydney in 0.88..1.0)
        val broome = -tides.lowestAstronomical(index.nearest(-18.0008, 122.2186)!!)
        assertTrue("Broome $broome", broome in 4.9..5.5)
        // Mooloolaba: MSQ puts mean sea level 1.02 m above LAT.
        val mooloolaba = -tides.lowestAstronomical(index.nearest(-26.6833, 153.1333)!!)
        assertEquals(1.02, mooloolaba, 0.06)
    }

    @Test
    fun `nineteen years an hour apart is quick`() {
        val gauge = index.nearest(-18.0008, 122.2186)!!
        val constants = tides.constants(gauge)
        AstroTide.heights(constants, AstroTide.LAT_FROM_MILLIS, 24 * 365, hour) // warm up
        val started = System.nanoTime()
        val heights = AstroTide.heights(constants, AstroTide.LAT_FROM_MILLIS, (19 * 365.25 * 24).toInt(), hour)
        val seconds = (System.nanoTime() - started) / 1e9
        assertTrue("$seconds s", seconds < 2.0)
        // Turning the angles step by step (nodal corrections of the day's start) loses under 0.1 mm
        // against working each out at its own time.
        for (k in listOf(0, 17, 5000, heights.size - 1)) {
            assertEquals(AstroTide.heightAt(constants, AstroTide.LAT_FROM_MILLIS + k * hour), heights[k], 1e-4)
        }
    }

    @Test
    fun `curve is relative to mean sea level with its highs and lows`() {
        val gauge = index.nearest(-26.6833, 153.1333)!!
        val from = millis("2026-03-01", "00:00")
        val to = from + 3 * 24 * hour
        val curve = tides.curve(gauge, from, to)
        val constants = tides.constants(gauge)
        for (t in listOf(from, from + 10 * minute, to)) assertEquals(AstroTide.heightAt(constants, t), curve.heightAt(t)!!, 1e-6)
        val extremes = curve.extremes(from, to)
        assertEquals(tides.extremes(gauge, from, to), extremes)
        // Mostly two highs and two lows a day, alternating, around mean sea level.
        assertTrue(extremes.size in 10..13)
        assertTrue(extremes.zipWithNext().all { (a, b) -> a.isHigh != b.isHigh })
        assertTrue(extremes.filter { it.isHigh }.all { it.heightM > 0 } && extremes.filter { !it.isHigh }.all { it.heightM < 0 })
    }

    @Test
    fun `a wobble on a stand is not a high and a low`() {
        val t0 = 1_800_000_000_000L
        val extremes = listOf(
            TideExtreme(t0, 1.0, true),
            TideExtreme(t0 + 6 * hour, -1.0, false),
            TideExtreme(t0 + 7 * hour, -0.98, true),
            TideExtreme(t0 + 7 * hour + 40 * minute, -0.99, false),
            TideExtreme(t0 + 13 * hour, 1.1, true)
        )
        assertEquals(listOf(extremes[0], extremes[1], extremes[4]), AstroTide.withoutWobbles(extremes))
    }
}
