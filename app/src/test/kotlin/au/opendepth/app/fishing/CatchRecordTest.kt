package au.opendepth.app.fishing

import au.opendepth.app.conditions.Astro
import au.opendepth.app.conditions.PointSeries
import au.opendepth.app.conditions.SatelliteCredits
import au.opendepth.app.conditions.SatelliteGrid
import au.opendepth.app.conditions.SeaReading
import au.opendepth.app.model.Catch
import au.opendepth.app.model.CatchRecord
import au.opendepth.app.nav.DepthUnit
import au.opendepth.app.nav.HeightUnit
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.nav.SeaSpeedUnit
import au.opendepth.app.nav.TemperatureUnit
import au.opendepth.app.tides.BiteTimes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.TimeZone

class CatchRecordTest {

    private val utc = TimeZone.getTimeZone("UTC")
    private val metric = NavFormat(NavUnits(), utc)
    private val imperial = NavFormat(
        NavUnits(
            depth = DepthUnit.FEET, temperature = TemperatureUnit.FAHRENHEIT, tide = HeightUnit.FEET,
            waves = HeightUnit.FEET, wind = SeaSpeedUnit.MPH, current = SeaSpeedUnit.MPH
        ),
        utc
    )
    private val clock = { t: Long -> String.format("%02d:%02d", (t / 3_600_000L) % 24, (t / 60_000L) % 60) }
    private val day = LocalDate.of(2026, 12, 16).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    private fun reading(
        seaTempC: Double? = 22.1, satellite: Boolean = true, currentKn: Double? = 0.8, currentTo: Double? = 45.0,
        windKn: Double? = 12.0, windFrom: Double? = 135.0, gustKn: Double? = 18.0, waveM: Double? = 1.2
    ) = SeaReading(
        seaTempC = seaTempC, seaTempIsSatellite = satellite, seaTempDateMillis = if (satellite) day else null,
        currentKn = currentKn, currentTowardsDeg = currentTo, windKn = windKn, windFromDeg = windFrom,
        gustKn = gustKn, waveM = waveM, wavePeriodS = null, swellM = null
    )

    private fun sky(illumination: Double = 0.63, waxing: Boolean = true) = Astro.Day(
        sunrise = null, sunset = null, firstLight = null, lastLight = null, moonrise = null, moonset = null,
        majors = emptyList(), minors = emptyList(), illumination = illumination, waxing = waxing
    )

    private fun record(
        sea: SeaReading? = reading(),
        seaFrom: String? = CatchRecords.SEA_OPEN_METEO,
        tideM: Double? = 1.32,
        trend: String? = CatchRecords.RISING,
        tideSource: String? = "Tide gauge: TICON-4",
        bite: BiteTimes.Window? = null,
        time: Long = day + 5 * 3_600_000L,
        depthM: Double? = -14.0,
        layer: String? = "Australia high detail",
        layerCredit: String? = "Depths: AusSeabed, CC BY 4.0"
    ) = CatchRecords.build(
        reading = sea, seaFrom = seaFrom, tideM = tideM, tideTrend = trend, tideSource = tideSource,
        sky = sky(), bite = bite, time = time, clock = clock, depthM = depthM, depthLayer = layer, depthCredit = layerCredit
    )

    @Test
    fun `metric lines`() {
        val lines = CatchRecords.lines(record(), metric)
        assertEquals(
            listOf(
                "Sea temp 22.1 °C (satellite, 16 Dec)",
                "Current 0.8 kn to NE",
                "Wind 12.0 kn from SE, gusts 18.0 kn",
                "Waves 1.2 m",
                "Tide 1.32 m, rising (tide gauge)",
                "Moon 63%, waxing gibbous",
                "Charted depth 14.0 m, tide not added (Australia high detail)"
            ),
            lines
        )
    }

    @Test
    fun `feet, mph and fahrenheit`() {
        val lines = CatchRecords.lines(record(), imperial)
        assertTrue(lines.contains("Sea temp 71.8 °F (satellite, 16 Dec)"))
        assertTrue(lines.contains("Current 0.9 mph to NE"))
        assertTrue(lines.contains("Wind 13.8 mph from SE, gusts 20.7 mph"))
        assertTrue(lines.contains("Waves 3.9 ft"))
        assertTrue(lines.contains("Tide 4.3 ft, rising (tide gauge)"))
        assertTrue(lines.contains("Charted depth 45.9 ft, tide not added (Australia high detail)"))
    }

    @Test
    fun `a gust close to the wind is left out`() {
        val lines = CatchRecords.lines(record(sea = reading(gustKn = 13.0)), metric)
        assertTrue(lines.contains("Wind 12.0 kn from SE"))
    }

    @Test
    fun `the forecast's sea temperature says so`() {
        val r = record(sea = reading(satellite = false))
        assertEquals(CatchRecords.FORECAST, r.seaTempFrom)
        assertTrue(CatchRecords.lines(r, metric).contains("Sea temp 22.1 °C (forecast)"))
    }

    @Test
    fun `missing parts are left out`() {
        val r = record(sea = null, seaFrom = null, tideM = null, depthM = null)
        assertNull(r.seaTempC)
        assertNull(r.seaFrom)
        assertNull(r.tideTrend)
        assertNull(r.tideSource)
        assertNull(r.depthLayer)
        assertNull(r.depthCredit)
        assertEquals(listOf(CatchRecords.NO_SEA, "Moon 63%, waxing gibbous"), CatchRecords.lines(r, metric))
        assertEquals(emptyList<String>(), CatchRecords.lines(null, metric))
        assertEquals(emptyList<String>(), CatchRecords.credits(r))
    }

    @Test
    fun `a satellite temperature alone uses no forecast`() {
        val r = record(sea = reading(currentKn = null, windKn = null, gustKn = null, waveM = null))
        assertNull(r.seaFrom)
        assertEquals(listOf(CatchRecords.SATELLITE_SST_CREDIT, CatchRecords.GAUGE_CREDIT, "Depth: AusSeabed, CC BY 4.0, not for navigation"), CatchRecords.credits(r))
    }

    @Test
    fun `charted depth above the datum dries`() {
        val r = record(depthM = 0.4)
        assertTrue(CatchRecords.lines(r, metric).contains("Charted depth +0.4 m dries, tide not added (Australia high detail)"))
        assertEquals("14.0 m", CatchRecords.depthWords(-14.0, metric))
    }

    @Test
    fun `a starred bite time with its reason`() {
        val start = day + 5 * 3_600_000L
        val window = BiteTimes.Window(start, start + 2 * 3_600_000L, start + 3_600_000L, major = true, star = true, reasons = listOf(BiteTimes.Reason.Sunrise))
        val inside = record(bite = window, time = start + 30 * 60_000L)
        assertEquals("in a major bite time ★, sunrise", inside.biteText)
        assertEquals(true, inside.biteStar)
        assertTrue(CatchRecords.lines(inside, metric).contains("In a major bite time ★, sunrise"))

        val minor = BiteTimes.Window(start, start + 3_600_000L, start + 1_800_000L, major = false, star = false, reasons = emptyList())
        val before = record(bite = minor, time = start - 3_600_000L)
        assertEquals("next minor bite time 05:00", before.biteText)
        assertEquals(false, before.biteStar)
        assertNull(record(bite = null).biteText)
    }

    @Test
    fun `tide trend and extremes from heights`() {
        val rising = { t: Long -> t / 3_600_000.0 * 0.5 }
        assertEquals(CatchRecords.RISING, CatchRecords.tideTrend(rising, 10 * 3_600_000L))
        assertEquals(CatchRecords.FALLING, CatchRecords.tideTrend({ t: Long -> -t / 3_600_000.0 }, 10 * 3_600_000L))
        assertEquals(CatchRecords.TURNING, CatchRecords.tideTrend({ 1.0 }, 10 * 3_600_000L))
        assertNull(CatchRecords.tideTrend({ null }, 10 * 3_600_000L))

        // A 12.4 hour tide of 1 m either side: a high and a low over a day.
        val period = 12.42 * 3_600_000.0
        val tide = { t: Long -> 1.0 + Math.sin(2 * Math.PI * t / period) }
        val extremes = CatchRecords.tideExtremes(tide, 0L, 24 * 3_600_000L)
        assertTrue(extremes.any { it.isHigh })
        assertTrue(extremes.any { !it.isHigh })
    }

    @Test
    fun `sea sources as the credit line names them`() {
        assertEquals("open-meteo", CatchRecords.seaSources(isBackup = false, hasGust = true, windFromBackup = false))
        assertEquals("open-meteo,noaa-gfs-wind", CatchRecords.seaSources(isBackup = false, hasGust = false, windFromBackup = true))
        assertEquals("noaa-gfs-ww3", CatchRecords.seaSources(isBackup = true, hasGust = false, windFromBackup = false))
        val r = record(seaFrom = "open-meteo,noaa-gfs-wind")
        val credits = CatchRecords.credits(r)
        assertTrue(credits.contains(PointSeries.OPEN_METEO_CREDIT))
        assertTrue(credits.contains(PointSeries.BACKUP_WIND_CREDIT))
    }

    @Test
    fun `depth credits name the layer and say not for navigation`() {
        assertEquals(CatchRecords.GMRT_CREDIT, CatchRecords.depthCredit("Depths: GMRT, Ryan et al. 2009 (CC BY 4.0)"))
        val chs = "Contains information licensed under the Open Government Licence - Canada (CHS NONNA, not for navigation)"
        assertEquals(chs, CatchRecords.depthCredit(chs))
        assertEquals(CatchRecords.OWN_DEPTH_CREDIT, CatchRecords.depthCredit(""))
        assertEquals(CatchRecords.OWN_DEPTH_CREDIT, CatchRecords.depthCredit(null))
    }

    @Test
    fun `tide sources in short`() {
        assertEquals("official prediction", CatchRecords.tideSourceShort("Maritime Safety Queensland, Gold Coast Seaway"))
        assertEquals("tide gauge", CatchRecords.tideSourceShort("TICON-4 gauge"))
        assertEquals("modelled", CatchRecords.tideSourceShort("Open-Meteo tide model"))
        assertNull(CatchRecords.tideSourceShort(null))
    }

    @Test
    fun `list line`() {
        val c = Catch(id = "a", takenMillis = day, lat = -33.85, lng = 151.25, species = "Snapper", kept = true, record = record())
        assertEquals("Snapper · kept · Tue 16 Dec 05:41 · 22.1 °C · 14.0 m", CatchRecords.listLine(c, metric) { "Tue 16 Dec 05:41" })
        val unnamed = Catch(id = "b", takenMillis = day, lat = -33.85, lng = 151.25, kept = false)
        assertEquals("Catch · released · Wed", CatchRecords.listLine(unnamed, metric) { "Wed" })
        assertEquals(listOf("Released"), CatchRecords.aboutWords(unnamed))
    }

    @Test
    fun `gpx credit names only the sources used`() {
        val sea = Catch(id = "a", takenMillis = day, lat = -33.85, lng = 151.25, record = record(tideM = null, depthM = null))
        val text = CatchRecords.gpxCredit(listOf(sea))!!
        assertTrue(text.startsWith("Sea and weather values: Weather data by Open-Meteo.com (https://open-meteo.com), CC BY 4.0 (https://creativecommons.org/licenses/by/4.0/), with E.U. Copernicus Marine Service Information; sea temperature: NASA JPL MUR SST via NOAA CoastWatch."))
        assertTrue(text.contains("changed from the original"))
        assertTrue(text.endsWith("Not for navigation."))
        assertFalse(text.contains("TICON"))
        assertFalse(text.contains("Depth"))

        val depthOnly = Catch(id = "b", takenMillis = day, lat = -33.85, lng = 151.25,
            record = record(sea = null, seaFrom = null, tideM = null, layerCredit = "Depths: GMRT, Ryan et al. 2009 (CC BY 4.0)"))
        val d = CatchRecords.gpxCredit(listOf(depthOnly))!!
        assertTrue(d.contains("Depth: GMRT (Ryan et al. 2009, doi:10.1029/2008GC002332), CC BY 4.0, not for navigation."))
        assertFalse(d.contains("Open-Meteo"))

        assertNull(CatchRecords.gpxCredit(listOf(Catch(id = "c", takenMillis = day, lat = -33.85, lng = 151.25))))
    }

    @Test
    fun `the tide screen's line kept beside the record is credited`() {
        val r = record(tideM = null).copy(tideSource = "Modelled tides (Open-Meteo), not an official prediction")
        assertTrue(CatchRecords.credits(r).contains(CatchRecords.TIDE_MODEL_CREDIT))
        assertFalse(CatchRecords.lines(r, metric).any { it.startsWith("Tide ") })
        val c = Catch(id = "a", takenMillis = day, lat = -33.85, lng = 151.25, record = record(sea = null, seaFrom = null, tideM = null, depthM = null)
            .copy(tideSource = "Official prediction: Gold Coast Seaway (Maritime Safety Queensland)"), conditions = listOf("Tide at Gold Coast Seaway 1.10 m, rising"))
        val text = CatchRecords.gpxCredit(listOf(c))!!
        assertTrue(text.contains("Tide: Maritime Safety Queensland predictions"))
        assertTrue(text.endsWith("Not for navigation."))
    }

    @Test
    fun `a tide height that isn't a number keeps no source`() {
        val r = record(tideM = Double.NaN)
        assertNull(r.tideM)
        assertNull(r.tideSource)
        assertFalse(CatchRecords.credits(r).contains(CatchRecords.GAUGE_CREDIT))
    }

    @Test
    fun `a nudged catch keeps the sea and tide that can no longer be read`() {
        val old = CatchRecords.Read(record(), emptyList())
        // Read again days later: the forecast and tides of then are gone, the depth is the new place's.
        val later = CatchRecords.Read(record(sea = null, seaFrom = null, tideM = null, depthM = -15.5), emptyList())
        val kept = CatchRecords.carryOver(old, later).record
        assertEquals(22.1, kept.seaTempC!!, 0.0)
        assertEquals(12.0, kept.windKn!!, 0.0)
        assertEquals(CatchRecords.SEA_OPEN_METEO, kept.seaFrom)
        assertEquals(1.32, kept.tideM!!, 0.0)
        assertEquals(CatchRecords.RISING, kept.tideTrend)
        assertEquals(-15.5, kept.chartDepthM!!, 0.0)

        // What can be read now wins.
        val now = CatchRecords.Read(record(sea = reading(seaTempC = 23.4, satellite = false), tideM = 0.9), emptyList())
        val fresh = CatchRecords.carryOver(old, now).record
        assertEquals(23.4, fresh.seaTempC!!, 0.0)
        assertEquals(0.9, fresh.tideM!!, 0.0)

        // Nothing kept to carry: the new read as it is.
        assertEquals(later, CatchRecords.carryOver(null, later))

        // The tide screen's line kept before goes on with its source.
        val line = listOf("Tide at Gold Coast Seaway 1.10 m, rising")
        val withLine = CatchRecords.Read(record(tideM = null).copy(tideSource = "Modelled tides (Open-Meteo), not an official prediction"), line)
        val carried = CatchRecords.carryOver(withLine, later)
        assertEquals(line, carried.conditions)
        assertEquals("Modelled tides (Open-Meteo), not an official prediction", carried.record.tideSource)
        assertNull(carried.record.tideM)
    }

    @Test
    fun `a fresh fix logs at the boat, else the crosshair`() {
        val boat = -33.80 to 151.30
        val crosshair = -33.85 to 151.25
        val atBoat = CatchPlacement.choose(boat, 5_000L, crosshair, atCrosshair = false)!!
        assertEquals(Catch.AT_BOAT, atBoat.at)
        assertEquals(-33.80, atBoat.lat, 0.0)

        val stale = CatchPlacement.choose(boat, 31_000L, crosshair, atCrosshair = false)!!
        assertEquals(Catch.AT_CROSSHAIR, stale.at)
        assertEquals(151.25, stale.lng, 0.0)

        assertEquals(Catch.AT_CROSSHAIR, CatchPlacement.choose(null, 0L, crosshair, atCrosshair = false)!!.at)
        assertEquals(Catch.AT_CROSSHAIR, CatchPlacement.choose(boat, 1_000L, crosshair, atCrosshair = true)!!.at)
        assertNull(CatchPlacement.choose(null, 0L, null, atCrosshair = false))
        assertEquals(Catch.AT_BOAT, CatchPlacement.choose(boat, 30_000L, null, atCrosshair = false)!!.at)
    }

    @Test
    fun `a catch logged lately whose record was never read is read again`() {
        val hour = 3_600_000L
        val now = day + 10 * hour
        val unread = Catch(id = "u", takenMillis = now - hour, lat = -33.85, lng = 151.27, created = now - hour)
        val read = unread.copy(id = "r", record = record())
        val old = unread.copy(id = "o", created = now - 72 * hour)
        val typed = unread.copy(id = "t", conditions = listOf("High 1.9 m at 06:10"))
        assertEquals(listOf("u"), CatchRecords.needingRead(listOf(unread, read, old, typed), now).map { it.id })
    }

    @Test
    fun `a satellite temperature from a backup is credited to the backup`() {
        val coral = record(sea = reading().copy(seaTempSource = SatelliteGrid.CORAL_TEMP), tideM = null, depthM = null)
        assertEquals("satellite 2026-12-16 coraltemp", coral.seaTempFrom)
        // The day still reads.
        assertEquals("16 Dec", CatchRecords.satelliteDay(coral.seaTempFrom))
        assertEquals(SatelliteGrid.CORAL_TEMP, CatchRecords.satelliteSource(coral.seaTempFrom))
        assertTrue(SatelliteCredits.CORAL_TEMP_SST in CatchRecords.credits(coral))
        assertFalse(CatchRecords.credits(coral).any { "MUR" in it })
        val text = CatchRecords.gpxCredit(listOf(Catch(id = "a", takenMillis = day, lat = -33.85, lng = 151.25, record = coral)))!!
        assertTrue(text.contains("sea temperature: NOAA Coral Reef Watch CoralTemp"))
        assertFalse(text.contains("MUR"))

        val geo = record(sea = reading().copy(seaTempSource = SatelliteGrid.GEO_POLAR))
        assertTrue(SatelliteCredits.GEO_POLAR_SST in CatchRecords.credits(geo))
        // MUR's, or a record from before the source was kept: MUR, as then.
        assertTrue(CatchRecords.SATELLITE_SST_CREDIT in CatchRecords.credits(record(sea = reading().copy(seaTempSource = SatelliteGrid.MUR))))
        assertTrue(CatchRecords.SATELLITE_SST_CREDIT in CatchRecords.credits(CatchRecord(seaTempC = 22.0, seaTempFrom = "satellite 2026-12-16")))
        assertNull(CatchRecords.satelliteSource("satellite 2026-12-16"))
        assertNull(CatchRecords.satelliteSource(CatchRecords.FORECAST))
    }
}
