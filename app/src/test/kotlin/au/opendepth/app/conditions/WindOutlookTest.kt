package au.opendepth.app.conditions

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/** The wind outlook past the forecast: what's asked for, when, how the slider steps into it, and how it's saved. */
class WindOutlookTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    /** On the hour, and on a 3-hour step (UTC). */
    private val now = 1_800_000_000_000L / (3 * hour) * (3 * hour)
    /** Off Sydney. */
    private val grid = GeoGrid(doubleArrayOf(-34.0, -33.7), doubleArrayOf(151.3, 151.6))

    private fun forecast(hours: Int, wind: Float = 5f, from: Long = now - 3 * hour): ForecastGrid {
        val times = LongArray(hours) { from + it * hour }
        val n = times.size * grid.size
        return ForecastGrid(grid, times, mapOf(
            ForecastField.WIND_U to FloatArray(n) { wind }, ForecastField.WIND_V to FloatArray(n) { 0f },
            ForecastField.WAVE_HEIGHT to FloatArray(n) { 1f }
        ))
    }

    private fun outlook(from: Long, to: Long, wind: Float = 9f): ForecastGrid {
        val times = LongArray(((to - from) / (3 * hour)).toInt() + 1) { from + it * 3 * hour }
        val n = times.size * grid.size
        return ForecastGrid(grid, times, mapOf(
            ForecastField.WIND_U to FloatArray(n) { wind }, ForecastField.WIND_V to FloatArray(n) { 0f },
            ForecastField.GUST to FloatArray(n) { wind * 1.5f }
        ))
    }

    // What's asked for ----------------------------------------------------------------------

    @Test
    fun `it starts where the forecast ends and stops a step short of 16 days`() {
        val end = now + 8 * day + 12 * hour
        val w = WindOutlook.window(end, now + 17 * 60_000L)!!
        assertEquals(end, w.startMillis)
        assertEquals(now + 16 * day - 3 * hour, w.endMillis)
        assertTrue(w.endMillis - w.startMillis <= WindOutlook.MAX_SPAN_DAYS * day)
    }

    @Test
    fun `a forecast ending between steps is met from the step before`() {
        val end = now + 2 * day + 13 * hour
        val w = WindOutlook.window(end, now)!!
        assertEquals(now + 2 * day + 12 * hour, w.startMillis)
        assertTrue(w.startMillis <= end && w.startMillis % (3 * hour) == 0L && w.endMillis % (3 * hour) == 0L)
    }

    @Test
    fun `a short forecast's outlook is held to two weeks`() {
        // One day of forecast: from day 1.5, 14 days at most (else the service counts more than a call a point).
        val end = now + day + 12 * hour
        val w = WindOutlook.window(end, now)!!
        assertEquals(WindOutlook.MAX_SPAN_DAYS * day, w.endMillis - w.startMillis)
        assertTrue(w.endMillis <= now + 16 * day - 3 * hour)
    }

    @Test
    fun `nothing is asked for when the forecast already reaches as far`() {
        assertNull(WindOutlook.window(now + 16 * day, now))
        assertNull(WindOutlook.window(now + 16 * day - 6 * hour, now))
    }

    @Test
    fun `a forecast that has run out is followed from now, not from hours already past`() {
        val w = WindOutlook.window(now - 20 * day, now + 17 * 60_000L)!!
        assertEquals(now, w.startMillis)
        assertTrue(w.endMillis > now + 13 * day)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `a window over two weeks is refused`() {
        WindOutlook.Window(now, now + 15 * day)
    }

    // When ------------------------------------------------------------------------------------

    @Test
    fun `it is due when missing or half a day old, and a failure waits longer each time`() {
        val end = now + 2 * day
        val o = outlook(end, now + 15 * day)
        assertTrue(WindOutlook.due(null, end, null, null, 0, now))
        assertFalse(WindOutlook.due(o, end, now, now, 0, now + 6 * hour))
        assertTrue(WindOutlook.due(o, end, now, now, 0, now + 12 * hour + 1))
        // A new forecast reaching past it: nothing left to add, due again.
        assertTrue(WindOutlook.due(o, now + 16 * day, now, now, 0, now + 2 * hour))
        // Failed: an hour, then two, then four... never more than half a day.
        assertFalse(WindOutlook.due(null, end, null, now, 1, now + 59 * 60_000L))
        assertTrue(WindOutlook.due(null, end, null, now, 1, now + hour))
        assertFalse(WindOutlook.due(null, end, null, now, 2, now + hour))
        assertTrue(WindOutlook.due(null, end, null, now, 2, now + 2 * hour))
        assertFalse(WindOutlook.due(null, end, null, now, 9, now + 11 * hour))
        assertTrue(WindOutlook.due(null, end, null, now, 9, now + 12 * hour))
    }

    @Test
    fun `a failure's wait holds neither for Update now nor past the setting being turned on again`() {
        val end = now + 2 * day
        // Five failures in a row: half a day's wait.
        assertFalse(WindOutlook.due(null, end, null, now, 5, now + hour))
        // The user's own Update now goes at once.
        assertTrue(WindOutlook.due(null, end, null, now, 5, now + hour, userAsked = true))
        // Turned off and on again since that try: at once too.
        assertTrue(WindOutlook.due(null, end, null, now, 5, now + hour, wantedSince = now + 30 * 60_000L))
        // A try after it was turned on: waits as usual.
        assertFalse(WindOutlook.due(null, end, null, now, 1, now + 30 * 60_000L, wantedSince = now - hour))
        // Update now with a good outlook held: nothing to fetch.
        val o = outlook(end, now + 15 * day)
        assertFalse(WindOutlook.due(o, end, now, now, 0, now + hour, userAsked = true))
        assertEquals(WindOutlook.EVERY_MS, WindOutlook.retryWaitMs(9))
        assertEquals(WindOutlook.RETRY_MS, WindOutlook.retryWaitMs(1))
    }

    @Test
    fun `it is kept with a new forecast only while it still reaches past it`() {
        val o = outlook(now + 2 * day, now + 15 * day)
        assertNotNull(WindOutlook.keep(o, now + 3 * day))
        assertNull(WindOutlook.keep(o, now + 15 * day))
        assertNull(WindOutlook.keep(o, null))
        assertNull(WindOutlook.keep(null, now))
    }

    // The slider and the readings -----------------------------------------------------------

    @Test
    fun `the slider runs hourly through the forecast, then every 3 hours, in order and none twice`() {
        val f = forecast(3 + 2 * 24 + 1 + 12)
        val o = outlook(f.endMillis / (3 * hour) * (3 * hour), now + 16 * day - 3 * hour)
        val times = WindOutlook.sliderTimes(f, o)
        assertTrue((1 until times.size).all { times[it] > times[it - 1] })
        assertEquals(times.size, times.toSet().size)
        assertArrayEquals(f.times, times.copyOf(f.times.size))
        val past = times.drop(f.times.size)
        assertTrue(past.isNotEmpty() && past.first() > f.endMillis)
        assertTrue(past.zipWithNext().all { (a, b) -> b - a == 3 * hour })
        assertEquals(o.endMillis, times.last())
        assertEquals(o.endMillis, WindOutlook.windEnd(f, o))
        // Without one, the forecast's own hours.
        assertArrayEquals(f.times, WindOutlook.sliderTimes(f, null))
        assertEquals(f.endMillis, WindOutlook.windEnd(f, null))
        assertEquals(0, WindOutlook.sliderTimes(null, o).size)
    }

    @Test
    fun `past the forecast the wind comes from the outlook, and from nothing past that`() {
        val f = forecast(3 + 24 + 1)
        val o = outlook(f.endMillis / (3 * hour) * (3 * hour), now + 10 * day)
        val (lat, lng) = -33.85 to 151.45
        // In the forecast: its own wind.
        assertEquals(5f, WindOutlook.windAt(f, o, now + 5 * hour)!!.sample(ForecastField.WIND_U, lat, lng, now + 5 * hour), 0.001f)
        // Past it: the outlook's.
        val later = now + 5 * day + 1 * hour
        assertTrue(WindOutlook.pastForecast(f, later))
        val w = WindOutlook.windAt(f, o, later)
        assertTrue(w === o)
        assertEquals(9f, w!!.sample(ForecastField.WIND_U, lat, lng, later), 0.001f)
        assertEquals(13.5f, w.sample(ForecastField.GUST, lat, lng, later), 0.001f)
        // Past both: nothing to read.
        assertNull(WindOutlook.windAt(f, o, now + 11 * day))
        assertTrue(o.sample(ForecastField.WIND_U, lat, lng, now + 11 * day).isNaN())
        // No outlook: nothing past the forecast.
        assertNull(WindOutlook.windAt(f, null, later))
    }

    @Test
    fun `the values box past the forecast says the wind alone`() {
        val f = forecast(3 + 24 + 1)
        val o = outlook(f.endMillis / (3 * hour) * (3 * hour), now + 10 * day)
        val a = ConditionsArea("a", "Sydney", -34.0, 151.3, -33.7, 151.6, now, f, emptyMap(), outlook = o)
        val format = au.opendepth.app.nav.NavFormat(au.opendepth.app.nav.NavUnits(), java.util.TimeZone.getTimeZone("UTC"))
        val inForecast = ConditionsFeature.values(a, -33.85, 151.45, now + 2 * hour, format, sea = true).map { it.row }
        assertTrue(inForecast.toString(), "Wind" in inForecast && "Waves" in inForecast)
        val rows = ConditionsFeature.values(a, -33.85, 151.45, now + 6 * day, format, sea = true).map { it.row }
        assertTrue(rows.toString(), "Wind" in rows)
        assertTrue(rows.toString(), rows.all { it == "Wind" || it == "Sun" || it == "Moon" })
    }

    // Saving --------------------------------------------------------------------------------

    private fun roundTrip(area: ConditionsArea): ConditionsArea {
        val bytes = ByteArrayOutputStream().also { ConditionsStore.write(area, it) }.toByteArray()
        return ConditionsStore.read(ByteArrayInputStream(bytes))
    }

    @Test
    fun `an area with a wind outlook saves and reads back whole`() {
        val o = outlook(now + 2 * day, now + 15 * day)
        val back = roundTrip(ConditionsArea("a", "Sydney", -34.0, 151.3, -33.7, 151.6, now, forecast(30), emptyMap(), outlook = o))
        val b = back.outlook!!
        assertArrayEquals(o.times, b.times)
        assertEquals(o.fields.keys, b.fields.keys)
        assertArrayEquals(o.fields.getValue(ForecastField.GUST), b.fields.getValue(ForecastField.GUST), 0f)
        assertTrue(b.grid.sameAs(o.grid))
        assertEquals(30, back.forecast!!.times.size)
    }

    @Test
    fun `an area saved without one reads with none`() {
        assertNull(roundTrip(ConditionsArea("a", "Sydney", -34.0, 151.3, -33.7, 151.6, now, forecast(30), emptyMap())).outlook)
    }

    @Test
    fun `the picture sources still read right with an outlook after them, or none`() {
        val sat = SatelliteGrid(SatelliteKind.CHLOROPHYLL, grid, now, FloatArray(grid.size) { 0.3f }, SatelliteGrid.COPERNICUS)
        val plain = SatelliteGrid(SatelliteKind.SEA_TEMP, grid, now, FloatArray(grid.size) { 20f })
        val o = outlook(now + 2 * day, now + 15 * day)
        // No sources at all, then an outlook: the count (0) comes first.
        val none = roundTrip(ConditionsArea("a", "x", -34.0, 151.3, -33.7, 151.6, now, forecast(30), mapOf(SatelliteKind.SEA_TEMP to plain), outlook = o))
        assertNull(none.satellites.getValue(SatelliteKind.SEA_TEMP).source)
        assertNotNull(none.outlook)
        // A source and an outlook.
        val both = roundTrip(ConditionsArea("a", "x", -34.0, 151.3, -33.7, 151.6, now, forecast(30), mapOf(SatelliteKind.CHLOROPHYLL to sat), outlook = o))
        assertEquals(SatelliteGrid.COPERNICUS, both.satellites.getValue(SatelliteKind.CHLOROPHYLL).source)
        assertArrayEquals(o.times, both.outlook!!.times)
        // A source and no outlook, as before.
        val before = roundTrip(ConditionsArea("a", "x", -34.0, 151.3, -33.7, 151.6, now, forecast(30), mapOf(SatelliteKind.CHLOROPHYLL to sat)))
        assertEquals(SatelliteGrid.COPERNICUS, before.satellites.getValue(SatelliteKind.CHLOROPHYLL).source)
        assertNull(before.outlook)
    }

    @Test
    fun `copies keep it`() {
        val o = outlook(now + 2 * day, now + 15 * day)
        val a = ConditionsArea("a", "x", -34.0, 151.3, -33.7, 151.6, now, forecast(30), emptyMap(), outlook = o)
        assertTrue(a.copyWith(name = "Renamed").outlook === o)
        assertTrue(a.copyWith(satellites = emptyMap(), belowDepthM = 50).outlook === o)
        assertNull(a.copyWith(outlook = null).outlook)
    }

    @Test
    fun `the outlook is credited to Open-Meteo even beside the backup forecast`() {
        val backup = forecast(48)
        val o = outlook(now + 2 * day, now + 15 * day)
        // The backup alone (no gusts): not Open-Meteo's, until its kept outlook shows.
        assertFalse(WindOutlook.openMeteoShown(backup, isBackup = true, shownOutlook = null))
        assertTrue(WindOutlook.openMeteoShown(backup, isBackup = true, shownOutlook = o))
        // The main forecast, or the backup's sea under Open-Meteo's wind (with gusts).
        assertTrue(WindOutlook.openMeteoShown(backup, isBackup = false, shownOutlook = null))
        assertTrue(WindOutlook.openMeteoShown(o, isBackup = true, shownOutlook = null))
        assertFalse(WindOutlook.openMeteoShown(null, isBackup = false, shownOutlook = null))
    }
}
