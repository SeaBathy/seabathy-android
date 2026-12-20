package au.opendepth.app.conditions

import au.opendepth.app.fishing.PlotterLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.cos
import kotlin.math.exp

/** The eddy forecast: the model's days less the bias, and the satellite eddies followed through them. */
class EddyForecastTest {

    private val day = 86_400_000L
    /** The satellite map's day, mid-day UTC (as NOAA's daily sea level is stamped). */
    private val slaDay = java.time.Instant.parse("2026-12-16T12:00:00Z").toEpochMilli()

    // Off Sydney, a quarter degree apart, as the satellite sea level is.
    private val grid = GeoGrid(DoubleArray(33) { -38.0 + it * 0.25 }, DoubleArray(33) { 150.0 + it * 0.25 })
    private val box = doubleArrayOf(-37.0, 151.0, -31.0, 157.0)

    /** A round eddy of [cm] at its middle, about 70 km across to where it fades to a third. */
    private fun bump(lat: Double, lng: Double, cm: Double): FloatArray = FloatArray(grid.size) { i ->
        val dy = (grid.lats[i / grid.cols] - lat) * 111.2
        val dx = (grid.lngs[i % grid.cols] - lng) * 111.2 * cos(Math.toRadians(lat))
        (cm * exp(-(dx * dx + dy * dy) / (2 * 50.0 * 50.0))).toFloat()
    }

    /** Degrees of longitude for [km] east at [lat]. */
    private fun east(km: Double, lat: Double) = km / (111.2 * cos(Math.toRadians(lat)))

    /** The model: [days] grids from the day before the satellite map's, each [offset] cm above it, from [field]. */
    private fun model(days: Int, offset: Float = 50f, field: (Int) -> FloatArray): SatelliteGrid {
        val values = FloatArray(grid.size * days)
        for (k in 0 until days) {
            val f = field(k)
            for (i in 0 until grid.size) values[k * grid.size + i] = f[i] + offset
        }
        return SatelliteGrid(SatelliteKind.MODEL_SEA_LEVEL, grid, slaDay - day, values, SatelliteGrid.COPERNICUS, days)
    }

    private fun sla(values: FloatArray) = SatelliteGrid(SatelliteKind.SEA_LEVEL, grid, slaDay, values)

    private fun tracks(sla: SatelliteGrid, model: SatelliteGrid, now: Long = slaDay + day): List<EddyForecast.Track> =
        EddyForecast.tracks(sla, model, Contours.eddies(sla.grid, sla.values), now, box[0], box[1], box[2], box[3])

    @Test
    fun `day 0 is the satellite map exactly, whatever the model's own level`() {
        val sat = sla(bump(-34.0, 154.0, 30.0))
        // The model's own average sits 50 cm higher, and its eddy is a little weaker and off to one side.
        val m = model(4) { k -> bump(-34.1, 154.2 + k * 0.05, 26.0) }
        val days = EddyForecast.seaLevels(sat, m)!!
        assertEquals(slaDay, days.startMillis)
        for (i in 0 until grid.size) assertEquals(sat.values[i], days.levels[0][i], 0f)
        // The model's day after, less the bias: its change from the day before, on the satellite map.
        assertEquals(3, days.levels.size)
        val i = grid.index(16, 16)
        val change = m.values[2 * grid.size + i] - m.values[1 * grid.size + i]
        assertEquals(sat.values[i] + change, days.levels[1][i], 1e-3f)
    }

    @Test
    fun `an eddy moving 10 km a day is followed, and marked 3 and 7 days on`() {
        val lat = -34.0
        val sat = sla(bump(lat, 154.0, 30.0))
        // The model starts the day before the satellite map: its day k is the map's day k - 1.
        val m = model(10) { k -> bump(lat, 154.0 - east(10.0 * (k - 1), lat), 30.0) }
        val t = tracks(sat, m).single()
        assertTrue(t.warm)
        // Today is the day after the map's: a week ahead of today is the map's day 8.
        assertEquals((0..8).toList(), t.stops.map { it.day })
        val last = t.stops.last()
        assertEquals(80.0, EddyForecast.km(lat, 154.0, last.lat, last.lng), 6.0)
        assertTrue("moved west", last.lng < 154.0)
        val json = Contours.geoJson(emptyList(), extra = EddyForecast.mapFeatures(sat, m, Contours.eddies(grid, sat.values), slaDay + day,
            box[0], box[1], box[2], box[3], light = false) { java.time.Instant.ofEpochMilli(it).toString().take(10) })
        assertTrue(json, "\"kind\":\"path_warm\"" in json)
        assertTrue(json, "\"until\":\"2026-12-24\"" in json)
        assertTrue(json, "\"label\":\"+3 d\"" in json && "\"label\":\"+7 d\"" in json)
        // The plotter export names them.
        val (lines, points) = PlotterLines.seaLines(json, "°C")
        assertEquals(listOf("Warm eddy path (forecast to 2026-12-24)"), lines.map { it.name })
        assertEquals(listOf("Warm eddy +3 d", "Warm eddy +7 d"), points.map { it.name })
    }

    @Test
    fun `with the satellite map a day older than the model, the marks are still on their own days`() {
        val lat = -34.0
        val sat = sla(bump(lat, 154.0, 30.0))
        // The model starts the day after the map's, its eddy moving 10 km a day from where the map has it.
        val values = FloatArray(grid.size * 10)
        for (k in 0 until 10) bump(lat, 154.0 - east(10.0 * k, lat), 30.0).copyInto(values, k * grid.size)
        val m = SatelliteGrid(SatelliteKind.MODEL_SEA_LEVEL, grid, slaDay + day, values, SatelliteGrid.COPERNICUS, 10)
        // Today is the model's day 1: "+3 d" is its day 4, 40 km on, and "+7 d" its day 8, 80 km on.
        val now = slaDay + 2 * day
        val features = EddyForecast.mapFeatures(sat, m, Contours.eddies(grid, sat.values), now, box[0], box[1], box[2], box[3], light = false) { "" }
        fun kmOn(label: String): Double {
            val mark = features.single { "\"label\":\"$label\"" in it }
            val lng = Regex("""\[([-0-9.]+),([-0-9.]+)\]""").find(mark)!!.groupValues[1].toDouble()
            return EddyForecast.km(lat, 154.0, lat, lng)
        }
        assertEquals(40.0, kmOn("+3 d"), 6.0)
        assertEquals(80.0, kmOn("+7 d"), 6.0)
    }

    @Test
    fun `an eddy jumping further than 35 km a day isn't followed`() {
        val lat = -34.0
        val sat = sla(bump(lat, 154.0, 30.0))
        val m = model(10) { k -> bump(lat, 154.0 + east(60.0 * (k - 1).coerceAtLeast(0), lat), 30.0) }
        assertTrue(tracks(sat, m).isEmpty())
    }

    @Test
    fun `a warm eddy never turns into a cold one`() {
        val lat = -34.0
        val sat = sla(bump(lat, 154.0, 30.0))
        // From the map's day on, the model has a cold eddy where the warm one was.
        val m = model(10) { k -> if (k <= 1) bump(lat, 154.0, 30.0) else bump(lat, 154.0, -60.0) }
        assertTrue(tracks(sat, m).isEmpty())
    }

    @Test
    fun `one day missed is bridged, two end the path`() {
        val start = listOf(EddyCentre(-34.0, 154.0, 25.0))
        fun at(km: Double) = listOf(EddyCentre(-34.0, 154.0 + east(km, -34.0), 25.0))
        val bridged = EddyForecast.follow(start, listOf(at(10.0), emptyList(), at(40.0)), box[0], box[1], box[2], box[3]).single()
        assertEquals(listOf(0, 1, 3), bridged.stops.map { it.day })
        val ended = EddyForecast.follow(start, listOf(at(10.0), emptyList(), null, at(40.0)), box[0], box[1], box[2], box[3]).single()
        assertEquals(listOf(0, 1), ended.stops.map { it.day })
        // Too far for the days since: two days missed allow 70 km, not 80.
        val tooFar = EddyForecast.follow(start, listOf(emptyList(), at(80.0)), box[0], box[1], box[2], box[3])
        assertTrue(tooFar.isEmpty())
    }

    @Test
    fun `a path ends where it leaves the area`() {
        val start = listOf(EddyCentre(-34.0, 156.4, 25.0))
        val days = (1..5).map { k -> listOf(EddyCentre(-34.0, 156.4 + east(20.0 * k, -34.0), 25.0)) }
        val t = EddyForecast.follow(start, days, box[0], box[1], box[2], box[3]).single()
        assertTrue(t.stops.all { it.lng <= box[3] })
        assertTrue(t.stops.size < 6)
    }

    @Test
    fun `a model that doesn't reach the satellite map's day gives nothing`() {
        val sat = sla(bump(-34.0, 154.0, 30.0))
        val old = SatelliteGrid(SatelliteKind.MODEL_SEA_LEVEL, grid, slaDay - 12 * day, FloatArray(grid.size * 3), days = 3)
        assertEquals(null, EddyForecast.seaLevels(sat, old))
        val later = SatelliteGrid(SatelliteKind.MODEL_SEA_LEVEL, grid, slaDay + 5 * day, FloatArray(grid.size * 3), days = 3)
        assertEquals(null, EddyForecast.seaLevels(sat, later))
        // A day or two after the map's: its first day stands for the map's.
        val near = SatelliteGrid(SatelliteKind.MODEL_SEA_LEVEL, grid, slaDay + 2 * day, FloatArray(grid.size * 3), days = 3)
        assertEquals(slaDay + 2 * day, EddyForecast.seaLevels(sat, near)!!.startMillis)
    }

    @Test
    fun `the card says why there are no paths, the model not in yet or not reaching the map's day`() {
        val sat = sla(bump(-34.0, 154.0, 30.0))
        val good = model(9) { bump(-34.0, 154.0, 30.0) }
        assertEquals(null, EddyForecast.missingNote(true, sat, good))
        assertEquals(null, EddyForecast.missingNote(false, sat, null))
        assertEquals(null, EddyForecast.missingNote(true, null, null))
        assertTrue(EddyForecast.missingNote(true, sat, null)!!.contains("not downloaded yet"))
        val old = SatelliteGrid(SatelliteKind.MODEL_SEA_LEVEL, grid, slaDay - 12 * day, FloatArray(grid.size * 3), days = 3)
        assertTrue(EddyForecast.missingNote(true, sat, old)!!.contains("don't reach"))
    }

    @Test
    fun `light paths over other maps, and only the sea level map's own kinds draw them`() {
        val t = EddyForecast.Track(false, listOf(EddyForecast.Stop(0, -34.0, 154.0, -20.0), EddyForecast.Stop(1, -34.05, 154.0, -20.0)))
        val f = EddyForecast.features(listOf(t), 0, light = true) { "d$it" }.single()
        assertTrue(f, "\"kind\":\"path_cold_light\"" in f && "\"until\":\"d1\"" in f && "\"label\":\"\"" in f)
        for (k in ContourKinds.EDDY_PATHS + ContourKinds.EDDY_DAYS) {
            assertTrue(k !in ContourKinds.LINES && k !in ContourKinds.COLD && k !in ContourKinds.EDDY_POINTS && k !in ContourKinds.FRONTS)
        }
    }

    @Test
    fun `a model's days are saved and read back, and a one-day picture stays one day`() {
        val m = model(3) { k -> bump(-34.0, 154.0, 10.0 * k) }
        val sat = sla(bump(-34.0, 154.0, 30.0))
        val area = ConditionsArea("a", "Off Sydney", -37.0, 151.0, -31.0, 157.0, slaDay, null,
            mapOf(SatelliteKind.SEA_LEVEL to sat, SatelliteKind.MODEL_SEA_LEVEL to m))
        val bytes = ByteArrayOutputStream().also { ConditionsStore.write(area, it) }.toByteArray()
        val back = ConditionsStore.read(ByteArrayInputStream(bytes))
        val model = back.satellites[SatelliteKind.MODEL_SEA_LEVEL]
        assertNotNull(model)
        assertEquals(3, model!!.days)
        assertEquals(SatelliteGrid.COPERNICUS, model.source)
        assertTrue(m.values.contentEquals(model.values))
        assertEquals(1, back.satellites.getValue(SatelliteKind.SEA_LEVEL).days)
        assertEquals(m.sampleDay(2, -34.0, 154.0), model.sampleDay(2, -34.0, 154.0), 0f)
        assertEquals(m.sampleDay(0, -34.0, 154.0), model.sample(-34.0, 154.0), 0f)
    }
}
