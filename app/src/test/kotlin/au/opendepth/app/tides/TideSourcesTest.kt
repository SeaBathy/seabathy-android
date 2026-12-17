package au.opendepth.app.tides

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.PI
import kotlin.math.cos

/**
 * Which tides a spot gets, best first: Maritime Safety Queensland's official predictions,
 * then the nearest built-in tide gauge's (TICON-4), then the tide model's; what each adds to
 * depths on a mean-sea-level and a chart-datum survey; and the 1, 3, 5 and 7 day charts on a
 * gauge's tides. Real station handling (fixture files), the real gauge list, no network.
 */
class TideSourcesTest {

    @get:Rule
    val folder = TemporaryFolder()

    private val hour = TideCurve.HOUR_MS
    private val day = 24 * hour

    private val msqIndex = MsqStationIndex.parse(MsqFixtures.INDEX)
    private val station = msqIndex.byId("060010A")!!
    private val served = mutableMapOf<String, String>()
    private fun fetch(url: String): String = served[url] ?: throw OfficialTides.NotFound(url)
    private fun official() = OfficialTides(folder.root, msqIndex, ::fetch)

    private val gauges = GaugeForecasts(GaugeTides(gaugeIndex))

    private val now = LocalDateTime.of(2026, 11, 22, 12, 0).toInstant(ZoneOffset.ofHours(10)).toEpochMilli()

    // Near Half Tide Tug Harbour (an MSQ station) and the Hay Point tide gauge.
    private val qldLat = -21.27
    private val qldLng = 149.31
    // Sydney Harbour, near the Fort Denison gauge; no Queensland station anywhere near.
    private val sydLat = -33.855
    private val sydLng = 151.215
    // The Tasman Sea, far from any gauge.
    private val seaLat = -30.0
    private val seaLng = 160.0

    /** The model's own mean level, and its lowest tide below that. */
    private val modelMean = 0.4
    private val modelLat = 1.9

    /** The model's tides at a spot: a 1.5 m tide round its own mean, from local mean sea level once [modelTides] has them. */
    private fun modelAt(lat: Double, lng: Double): TideForecast {
        val first = now - 2 * day - Math.floorMod(now, hour) + MODEL_TIME_SHIFT_MS
        val times = LongArray(240) { first + it * hour }
        val raw = TideForecast(lat, lng, lat, lng, first, TideCurve(times, DoubleArray(times.size) { rawModel(times[it]) }))
        return modelTides(raw, null, LowestTide(modelMean - modelLat, lat, lng, modelMean), now)!!
    }

    private fun rawModel(t: Long): Double = modelMean + 1.5 * cos(2 * PI * t / (12.42 * hour))

    private fun downloadOfficial(t: OfficialTides) {
        served[station.years.getValue(2026)] = MsqFixtures.csv(MsqFixtures.yearRows(2026))
        served[station.years.getValue(2027)] = MsqFixtures.csv(MsqFixtures.yearRows(2027))
        t.download(station, now)
    }

    // Which tides --------------------------------------------------------------------------

    @Test
    fun `near a Queensland station its official tides come first, a gauge's until they are saved`() {
        val official = official()
        assertEquals(station, official.choose("place", qldLat, qldLng))
        val gauge = gauges.choose("place", qldLat, qldLng, now)
        assertNotNull("a TICON gauge near Hay Point", gauge)
        val model = modelAt(qldLat, qldLng)
        // Not downloaded yet (offline, say): the gauge's tides fill in, not the model's.
        val before = placeTides("place", now, official, gauges) { model }!!
        assertSame(gauge, before.gauge)
        assertNull(before.station)
        downloadOfficial(official)
        val after = placeTides("place", now, official, gauges) { model }!!
        assertEquals(station, after.station)
        assertNull(after.gauge)
    }

    @Test
    fun `near a tide gauge elsewhere its tides are used, worked out with no download`() {
        val official = official()
        assertNull(official.choose("place", sydLat, sydLng))
        val gauge = gauges.choose("place", sydLat, sydLng, now)!!
        assertEquals("Sydney Fort Denison", gauge.name)
        val f = placeTides("place", now, official, gauges) { modelAt(sydLat, sydLng) }!!
        assertSame(gauge, f.gauge)
        assertNull(f.station)
        // Where the gauge is, how far from the spot, and its lowest tide (LAT 0.92 m below mean sea level on the charts).
        assertEquals(gauge.lat, f.modelLat, 1e-9)
        assertTrue(f.modelDistanceM in 100.0..gauge.reachM)
        assertEquals(-0.94, f.lowestTideM!!, 0.06)
        // Nothing was downloaded.
        assertTrue(served.isEmpty())
    }

    @Test
    fun `out at sea, far from any gauge or station, the model's tides are used`() {
        val official = official()
        assertNull(official.choose("place", seaLat, seaLng))
        assertNull(gauges.choose("place", seaLat, seaLng, now))
        val model = modelAt(seaLat, seaLng)
        assertSame(model, placeTides("place", now, official, gauges) { model })
        // With no model tides either, none.
        assertNull(placeTides("place", now, official, gauges) { null })
    }

    @Test
    fun `following the boat past a gauge's reach, its tides go when dropped and a new gauge takes over`() {
        val first = gauges.choose("follow", sydLat, sydLng, now)!!
        // Port Jackson's gauge, 4 km away, is the nearer one there.
        val second = gauges.choose("follow", -33.83, 151.255, now)!!
        assertNotEquals(first.id, second.id)
        assertSame(second, gauges.forecast("follow", now)!!.gauge)
        // Out of every gauge's reach the choice is let go, and the model takes over.
        assertNull(gauges.choose("follow", seaLat, seaLng, now))
        assertNull(gauges.forecast("follow", now))
    }

    @Test
    fun `after a restart out past the gauge's reach, its tides stay until the model's come`() {
        val dir = folder.newFolder("tides")
        val first = GaugeForecasts(GaugeTides(gaugeIndex), dir)
        val gauge = first.choose("follow", sydLat, sydLng, now)!!
        // Restarted 20 km off the coast, with no model tides downloaded (none is near a gauge).
        val off = -33.85 to 151.43
        assertNull(first.gaugeAt(off.first, off.second))
        val restarted = GaugeForecasts(GaugeTides(gaugeIndex), dir)
        assertEquals(gauge.id, restarted.choose("follow", off.first, off.second, now + hour)?.id)
        val f = restarted.forecast("follow", now + hour)!!
        assertEquals(gauge.id, f.gauge!!.id)
        assertTrue(f.addsTideAt(off.first, off.second))
        // Choosing it again there keeps it too ("follow me" tapped again).
        assertEquals(gauge.id, restarted.choose("follow", off.first, off.second, now + hour)?.id)
        // Far away (past where its tides are added to depths): let go.
        val again = GaugeForecasts(GaugeTides(gaugeIndex), dir)
        assertNull(again.choose("follow", seaLat, seaLng, now + hour))
        assertNull(again.forecast("follow", now + hour))
        assertNull(GaugeForecasts(GaugeTides(gaugeIndex), dir).choose("follow", off.first, off.second, now + hour))
        // Once dropped (the model's tides came), not brought back.
        val dropped = GaugeForecasts(GaugeTides(gaugeIndex), dir)
        dropped.choose("follow", sydLat, sydLng, now)
        dropped.forget("follow")
        assertNull(GaugeForecasts(GaugeTides(gaugeIndex), dir).choose("follow", off.first, off.second, now + hour))
        // Without a folder, nothing is kept.
        assertNull(gauges.choose("follow", off.first, off.second, now))
    }

    @Test
    fun `a gauge's tides are worked out again after a day, and a year ahead`() {
        val gauge = gauges.choose("place", sydLat, sydLng, now)!!
        assertTrue(gauges.isChosen("place", gauge, sydLat, sydLng, 1_000.0, now + hour))
        // Moved on a few km: chosen again from there.
        assertFalse(gauges.isChosen("place", gauge, sydLat + 0.03, sydLng, 1_000.0, now + hour))
        // A day on: worked out again.
        assertFalse(gauges.isChosen("place", gauge, sydLat, sydLng, 1_000.0, now + day + hour))
        val f = gauges.forecast("place", now)!!
        assertTrue(f.curve.covers(now - 2 * day))
        assertTrue(f.curve.covers(now + 365 * day))
    }

    // Depths -----------------------------------------------------------------------------

    @Test
    fun `official tides add their height on a mean sea level survey and the published height on a chart datum survey`() {
        val official = official()
        official.choose("place", qldLat, qldLng)
        downloadOfficial(official)
        val f = official.forecast("place", now)!!
        val msl = TideSettings(datum = TideDatum.MEAN_SEA_LEVEL)
        val cd = TideSettings(datum = TideDatum.CHART_DATUM)
        val t = now + 5 * hour + 17 * 60_000L
        assertEquals(f.curve.heightAt(t)!!, msl.heightAboveDatum(f, t)!!, 1e-9)
        assertEquals(f.curve.heightAt(t)!! - f.lowestTideM!!, cd.heightAboveDatum(f, t)!!, 1e-9)
        // At the next published high or low, the chart datum survey gets the table's own height.
        val next = f.curve.nextExtremes(now, 1).single()
        val published = MsqFixtures.yearRows(2026).first {
            it.local.toInstant(ZoneOffset.ofHours(10)).toEpochMilli() == next.timeMillis
        }
        // (The file gives heights to the millimetre.)
        assertEquals(published.height, cd.heightAboveDatum(f, next.timeMillis)!!, 1e-3)
        // A typed chart datum doesn't count against the station's own.
        val typed = cd.copy(chartDatumAuto = false, chartDatumBelowMslM = 9.0)
        assertEquals(cd.heightAboveDatum(f, t)!!, typed.heightAboveDatum(f, t)!!, 1e-9)
    }

    @Test
    fun `a gauge's tides add its height from mean sea level, or from its lowest tide on a chart datum survey`() {
        val gauge = gauges.choose("place", sydLat, sydLng, now)!!
        val f = gauges.forecast("place", now)!!
        val constants = gauges.tides.constants(gauge)
        val below = -gauges.tides.lowestAstronomical(gauge)
        val msl = TideSettings(datum = TideDatum.MEAN_SEA_LEVEL)
        val cd = TideSettings(datum = TideDatum.CHART_DATUM)
        for (k in 0 until 48 step 5) {
            val t = now + k * hour + 7 * 60_000L
            val exact = AstroTide.heightAt(constants, t)
            assertEquals(exact, msl.heightAboveDatum(f, t)!!, 0.005)
            assertEquals(exact + below, cd.heightAboveDatum(f, t)!!, 0.005)
            assertEquals(exact + below, msl.shownHeight(f, t)!!, 0.005)
        }
        assertEquals(below, msl.chartDatumBelowMsl(f)!!, 1e-9)
        // Unlike official tides, a typed chart datum counts: the gauge's lowest tide can be tens of cm off a tide
        // table's chart datum, and a chart's datum may be another (MLLW in the USA).
        val typed = cd.copy(chartDatumAuto = false, chartDatumBelowMslM = 0.7)
        val t = now + 3 * hour
        assertEquals(AstroTide.heightAt(constants, t) + 0.7, typed.heightAboveDatum(f, t)!!, 0.005)
        assertEquals(0.7, typed.shownOffset(f), 1e-9)
        assertEquals(0.7, typed.copy(mode = TideMode.MANUAL).chartDatumBelowMsl(f)!!, 1e-9)
        // Shown above the lowest tide, a month of lows never reads below zero.
        val lows = f.curve.extremes(now, now + 30 * day).filter { !it.isHigh }
        assertTrue(lows.size > 50)
        lows.forEach { assertTrue("${it.heightM + below} m at ${it.timeMillis}", it.heightM + below >= -0.01) }
    }

    @Test
    fun `the model's tides add their height less the model's mean, and a typed chart datum counts`() {
        val f = modelAt(seaLat, seaLng)
        val t = now + 4 * hour + 20 * 60_000L
        val raw = f.curve.heightAt(t)!! + modelMean
        assertEquals(raw - modelMean, TideSettings(datum = TideDatum.MEAN_SEA_LEVEL).heightAboveDatum(f, t)!!, 0.01)
        val cd = TideSettings(datum = TideDatum.CHART_DATUM)
        assertEquals(raw - modelMean + modelLat, cd.heightAboveDatum(f, t)!!, 1e-9)
        val typed = cd.copy(chartDatumAuto = false, chartDatumBelowMslM = 2.5)
        assertEquals(raw - modelMean + 2.5, typed.heightAboveDatum(f, t)!!, 1e-9)
        assertEquals(rawModel(t), raw, 0.01)
    }

    // Route tide windows -------------------------------------------------------------------

    @Test
    fun `a gauge's tides hold within its own reach, like a station's`() {
        gauges.choose("place", sydLat, sydLng, now)
        val f = gauges.forecast("place", now)!!
        val model = modelAt(sydLat, sydLng)
        // Another spot where Fort Denison is the gauge: they hold.
        val near = -33.857 to 151.23
        assertSame(f.gauge, gauges.gaugeAt(near.first, near.second))
        assertTrue(f.holdsAt(near.first, near.second, null, gauges.gaugeAt(near.first, near.second)))
        // At Port Jackson's gauge, its own tides are the ones that hold.
        val pj = -33.83 to 151.255
        assertFalse(f.holdsAt(pj.first, pj.second, null, gauges.gaugeAt(pj.first, pj.second)))
        // Off the coast, past every gauge's reach: not a gauge's, but still added to depths (within 50 km), as the model's.
        val off = -33.85 to 151.45
        assertNull(gauges.gaugeAt(off.first, off.second))
        assertFalse(f.holdsAt(off.first, off.second, null, null))
        assertTrue(f.addsTideAt(off.first, off.second))
        assertTrue(model.holdsAt(off.first, off.second, null, null))
    }

    @Test
    fun `a route point near another gauge gets that gauge's tides for the days ahead`() {
        gauges.choose("place", sydLat, sydLng, now)
        val chosen = gauges.forecast("place", now)!!
        val pj = gauges.forecastAt(-33.83, 151.255, now)!!
        assertEquals("Sydney Port Jackson", pj.gauge!!.name)
        assertEquals(-33.83, pj.requestLat, 1e-9)
        assertTrue(pj.curve.covers(now + GaugeForecasts.ROUTE_DAYS * day))
        assertNotNull(pj.lowestTideM)
        // The place's own gauge: its year of tides, not worked out again.
        val again = gauges.forecastAt(sydLat, sydLng, now)!!
        assertSame(chosen.curve, again.curve)
        // Far from any gauge: none.
        assertNull(gauges.forecastAt(seaLat, seaLng, now))
    }

    @Test
    fun `only a few gauges' tides are kept besides the ones in use`() {
        gauges.choose("place", sydLat, sydLng, now)
        listOf(-33.83 to 151.255, -32.05 to 115.74, -12.4718 to 130.8459, -18.0008 to 122.2186, -26.6833 to 153.1333, -36.84 to 174.77)
            .forEach { (lat, lng) -> assertNotNull("gauge at $lat,$lng", gauges.forecastAt(lat, lng, now)) }
        assertTrue(gauges.builtCount <= GaugeForecasts.MAX_CURVES + 1)
        assertNotNull(gauges.forecast("place", now))
    }

    @Test
    fun `places chosen one after another keep only a few gauges' tides`() {
        val spots = listOf(sydLat to sydLng, -33.83 to 151.255, -32.05 to 115.74, -12.4718 to 130.8459, -18.0008 to 122.2186, -26.6833 to 153.1333, -36.84 to 174.77)
        spots.forEachIndexed { i, (lat, lng) -> assertNotNull("gauge at $lat,$lng", gauges.choose("place$i", lat, lng, now)) }
        assertTrue("${gauges.builtCount}", gauges.builtCount <= GaugeForecasts.MAX_CURVES)
        // The last two places chosen still have theirs; the first is worked out again when chosen again.
        assertNotNull(gauges.forecast("place${spots.size - 1}", now))
        assertNotNull(gauges.forecast("place${spots.size - 2}", now))
        assertNull(gauges.forecast("place0", now))
        gauges.choose("place0", sydLat, sydLng, now)
        assertNotNull(gauges.forecast("place0", now))
        assertTrue("${gauges.builtCount}", gauges.builtCount <= GaugeForecasts.MAX_CURVES)
    }

    // The chart ------------------------------------------------------------------------------

    @Test
    fun `the 1, 3, 5 and 7 day charts work on a gauge's tides, from yesterday to a year ahead`() {
        val sydney = ZoneId.of("Australia/Sydney")
        gauges.choose("place", sydLat, sydLng, now)
        val curve = gauges.forecast("place", now)!!.curve
        val lastDay = TideChartSpan.lastDay(curve.endMillis, now, sydney)
        assertTrue("last day $lastDay", lastDay >= 360)
        for (days in TideChartSpan.DAYS) {
            for (offset in listOf(TideChartSpan.FIRST_DAY, 0, 1, 30, 180, lastDay - days)) {
                val (from, to) = TideChartSpan.window(now, offset, days, sydney)
                val label = "$days days from day $offset"
                assertNull(label, TideChartSpan.endsInside(curve.endMillis, to))
                assertNotNull(label, curve.heightAt(from))
                assertNotNull(label, curve.heightAt(to))
                // Sydney's tide is semidiurnal: three or four highs and lows a day, high and low in turn.
                val spanDays = (to - from).toDouble() / day
                val extremes = curve.extremes(from, to)
                assertTrue("$label: ${extremes.size}", extremes.size >= (3 * spanDays).toInt() && extremes.size <= (4 * spanDays).toInt() + 1)
                assertTrue(label, extremes.zipWithNext().all { (a, b) -> a.isHigh != b.isHigh })
                // Points along the chart all have a height.
                val n = TideChartSpan.samples(to - from)
                for (i in 0 until n) assertNotNull(label, curve.heightAt(from + (to - from) * i / (n - 1)))
            }
            // The arrows stop at the last day, inside the year.
            assertEquals(lastDay, TideChartSpan.next(lastDay - 1, days, lastDay))
        }
        val caption = TideChartSpan.endCaption(curve.endMillis!!, now, official = false, zone = sydney, gauge = true)
        assertTrue(caption, caption.startsWith("Tide gauge tides are worked out a year ahead, to Tue 23 Nov 2027 13:"))
    }

    @Test
    fun `a gauge's tides are worked out quickly enough`() {
        // A year of tides at 10 minutes, highs and lows to the minute, and 19 years for the lowest tide.
        val start = System.nanoTime()
        gauges.choose("place", -32.05, 115.74, now)
        val ms = (System.nanoTime() - start) / 1e6
        println("Fremantle: a year ahead and its lowest tide in ${"%.0f".format(ms)} ms")
        assertTrue("$ms ms", ms < 20_000)
    }

    companion object {
        private val gaugeIndex: GaugeIndex by lazy {
            val file = listOf(File("src/main/assets/${GaugeIndex.ASSET}"), File("app/src/main/assets/${GaugeIndex.ASSET}")).first { it.isFile }
            GaugeIndex.read(file.inputStream())
        }
    }
}
