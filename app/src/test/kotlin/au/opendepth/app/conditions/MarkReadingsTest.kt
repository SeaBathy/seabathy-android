package au.opendepth.app.conditions

import au.opendepth.app.conditions.MarkReadings.Kind
import au.opendepth.app.conditions.MarkReadings.Mark
import au.opendepth.app.map.FishingInfo
import au.opendepth.app.model.Waypoint
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavGeo
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.nav.SeaSpeedUnit
import au.opendepth.app.nav.TemperatureUnit
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.TimeZone

class MarkReadingsTest {

    /** Off the Gold Coast. */
    private val centreLat = -27.95
    private val centreLng = 153.45
    private val utc = TimeZone.getTimeZone("UTC")

    /** [metres] north of the centre. */
    private fun north(metres: Double) = centreLat + metres / 111_195.0

    private fun reading(
        temp: Double? = null, current: Double? = null, towards: Double? = null, wind: Double? = null, from: Double? = null
    ) = SeaReading(temp, temp != null, null, current, towards, wind, from, null, null, null, null)

    @Test
    fun `at most thirty, nearest the middle first`() {
        val marks = (1..50).map { Mark("w$it", north(it * 100.0), centreLng, Kind.WRECK) }.shuffled(java.util.Random(4))
        val picked = MarkReadings.pick(marks, centreLat, centreLng)
        assertEquals(30, picked.size)
        assertEquals((1..30).map { "w$it" }, picked.map { it.id })
    }

    @Test
    fun `a waypoint on a wreck is one mark, the waypoint`() {
        // The wreck is nearer the middle, 20 m from the waypoint.
        val wreck = Mark("wreck", north(500.0), centreLng, Kind.WRECK)
        val waypoint = Mark("wp", north(520.0), centreLng, Kind.WAYPOINT)
        assertEquals(listOf("wp"), MarkReadings.pick(listOf(wreck, waypoint), centreLat, centreLng).map { it.id })
        assertEquals(listOf("wp"), MarkReadings.pick(listOf(waypoint, wreck), centreLat, centreLng).map { it.id })
        // 39 m apart: still one.
        val reef = Mark("reef", north(559.0), centreLng, Kind.REEF)
        assertEquals(listOf("wp"), MarkReadings.pick(listOf(reef, waypoint), centreLat, centreLng).map { it.id })
        // Two wrecks together: the nearer.
        val other = Mark("wreck2", north(530.0), centreLng, Kind.WRECK)
        assertEquals(listOf("wreck"), MarkReadings.pick(listOf(other, wreck), centreLat, centreLng).map { it.id })
    }

    @Test
    fun `marks 60 m apart are both kept`() {
        val wreck = Mark("wreck", north(500.0), centreLng, Kind.WRECK)
        val waypoint = Mark("wp", north(560.0), centreLng, Kind.WAYPOINT)
        assertEquals(60.0, NavGeo.distanceM(wreck.lat, wreck.lng, waypoint.lat, waypoint.lng), 0.5)
        assertEquals(listOf("wreck", "wp"), MarkReadings.pick(listOf(waypoint, wreck), centreLat, centreLng).map { it.id })
    }

    @Test
    fun `a waypoint just past the thirtieth still takes over the wreck it sits on`() {
        val wrecks = (1..30).map { Mark("w$it", north(it * 100.0), centreLng, Kind.WRECK) }
        val waypoint = Mark("wp", north(3_010.0), centreLng, Kind.WAYPOINT)
        val picked = MarkReadings.pick(wrecks + waypoint, centreLat, centreLng)
        assertEquals(30, picked.size)
        assertEquals("wp", picked.last().id)
        assertFalse(picked.any { it.id == "w30" })
    }

    @Test
    fun `nothing to pick`() {
        assertTrue(MarkReadings.pick(emptyList(), centreLat, centreLng).isEmpty())
        assertTrue(MarkReadings.pick(listOf(Mark("a", centreLat, centreLng, Kind.REEF)), centreLat, centreLng, max = 0).isEmpty())
    }

    @Test
    fun `the line in knots and Celsius`() {
        val r = reading(temp = 24.1, current = 0.8, towards = 45.0, wind = 12.2, from = 135.0)
        assertEquals("24.1 °C · 0.8 kn NE · wind 12 kn SE", MarkReadings.label(r, NavFormat(NavUnits(), utc)))
    }

    @Test
    fun `the line in other units`() {
        val r = reading(temp = 24.1, current = 0.8, towards = 45.0, wind = 12.2, from = 135.0)
        val metric = NavUnits(wind = SeaSpeedUnit.KMH, current = SeaSpeedUnit.KMH, temperature = TemperatureUnit.FAHRENHEIT)
        assertEquals("75.4 °F · 1.5 km/h NE · wind 23 km/h SE", MarkReadings.label(r, NavFormat(metric, utc)))
        val beaufort = NavUnits(wind = SeaSpeedUnit.BEAUFORT)
        assertEquals("24.1 °C · 0.8 kn NE · wind 4 Bft SE", MarkReadings.label(r, NavFormat(beaufort, utc)))
        val ms = NavUnits(wind = SeaSpeedUnit.METRES_PER_SECOND, current = SeaSpeedUnit.METRES_PER_SECOND)
        assertEquals("24.1 °C · 0.4 m/s NE · wind 6 m/s SE", MarkReadings.label(r, NavFormat(ms, utc)))
    }

    @Test
    fun `parts not known are left out`() {
        val format = NavFormat(NavUnits(), utc)
        assertEquals("wind 12 kn SE", MarkReadings.label(reading(wind = 12.2, from = 135.0), format))
        assertEquals("21.0 °C", MarkReadings.label(reading(temp = 21.0), format))
        assertEquals("0.8 kn NE · wind 12 kn SE", MarkReadings.label(reading(current = 0.8, towards = 45.0, wind = 12.2, from = 135.0), format))
        // A speed with no direction isn't shown.
        assertEquals("21.0 °C", MarkReadings.label(reading(temp = 21.0, current = 0.8), format))
        assertEquals("", MarkReadings.label(reading(), format))
    }

    @Test
    fun `every letter is one the map's built-in font has`() {
        val r = reading(temp = -1.25, current = 12.345, towards = 359.0, wind = 64.0, from = 202.5)
        for (wind in SeaSpeedUnit.entries) for (current in SeaSpeedUnit.entries) for (temperature in TemperatureUnit.entries) {
            val line = MarkReadings.label(r, NavFormat(NavUnits(wind = wind, current = current, temperature = temperature), utc))
            assertTrue(line, line.isNotEmpty())
            assertTrue(line, MarkReadings.drawable(line))
            for (c in line) assertTrue("$line: U+%04X".format(c.code), c.code in 0x0000..0x01FF || c.code in 0x2000..0x20FF)
        }
        assertFalse(MarkReadings.drawable("→ 12 kn"))
        assertFalse(MarkReadings.drawable("★"))
    }

    @Test
    fun `waypoints on screen`() {
        val inside = Waypoint("a", "Inside", -27.95, 153.45)
        val outside = Waypoint("b", "Outside", -27.5, 153.45)
        val marks = MarkReadings.waypointsIn(listOf(inside, outside), -28.0, 153.4, -27.9, 153.5)
        assertEquals(listOf(Mark("a", -27.95, 153.45, Kind.WAYPOINT)), marks)
    }

    @Test
    fun `rough wreck positions get no reading`() {
        assertTrue(FishingInfo.roughPosition("p1"))
        assertTrue(FishingInfo.roughPosition("nf"))
        for (code in listOf("f", "g", "ae", "ch", "p2", "p3", null)) assertFalse(code.toString(), FishingInfo.roughPosition(code))
    }

    private val hour = ForecastGrid.HOUR_MS
    private val t0 = 1_798_761_600_000L

    /** A small area off the Gold Coast with current, wind and the model's sea temperature. */
    private fun area(): ConditionsArea {
        val grid = GeoGrid(doubleArrayOf(-28.0, -27.9), doubleArrayOf(153.4, 153.5))
        fun hourly(a: Float, b: Float) = FloatArray(2 * grid.size) { if (it < grid.size) a else b }
        val fields = mapOf(
            ForecastField.CURRENT_U to hourly(0.3f, 0.5f), ForecastField.CURRENT_V to hourly(0f, 0f),
            ForecastField.WIND_U to hourly(-5f, -7f), ForecastField.WIND_V to hourly(0f, 0f),
            ForecastField.SEA_TEMP to hourly(22.4f, 22.6f)
        )
        return ConditionsArea("gc", "Gold Coast", -28.0, 153.4, -27.9, 153.5, t0, ForecastGrid(grid, longArrayOf(t0, t0 + hour), fields), emptyMap())
    }

    @Test
    fun `lines for the marks at sea in the area, as GeoJSON`() {
        val format = NavFormat(NavUnits(), utc)
        val atSea = Mark("wp", -27.95, 153.45, Kind.WAYPOINT)
        val ashore = Mark("ramp", -27.96, 153.44, Kind.WAYPOINT)
        val outside = Mark("far", -27.5, 153.45, Kind.WRECK)
        val labelled = MarkReadings.labels(
            listOf(atSea, ashore, outside), area(), t0, format, centreLat, centreLng,
            seaAt = { lat, _ -> if (lat < -27.955) false else null }
        )
        assertEquals(listOf("wp"), labelled.map { it.mark.id })
        // Current east 0.3 m/s, wind from the east 5 m/s, model temperature.
        assertEquals("22.4 °C · 0.6 kn E · wind 10 kn E", labelled.single().label)
        // An hour on, the line follows the time.
        val later = MarkReadings.labels(listOf(atSea), area(), t0 + hour, format, centreLat, centreLng, seaAt = { _, _ -> null })
        assertEquals("22.6 °C · 1.0 kn E · wind 14 kn E", later.single().label)

        val json = JsonParser.parseString(MarkReadings.geoJson(labelled)).asJsonObject
        val features = json.getAsJsonArray("features")
        assertEquals(1, features.size())
        val feature = features[0].asJsonObject
        assertEquals("22.4 °C · 0.6 kn E · wind 10 kn E", feature.getAsJsonObject("properties").get("label").asString)
        val coordinates = feature.getAsJsonObject("geometry").getAsJsonArray("coordinates")
        assertEquals(153.45, coordinates[0].asDouble, 1e-6)
        assertEquals(-27.95, coordinates[1].asDouble, 1e-6)
        // None: the map's empty collection, so an unchanged empty set isn't sent again.
        assertEquals(au.opendepth.app.map.MapLayerIds.EMPTY_GEOJSON, MarkReadings.geoJson(emptyList()))
    }

    @Test
    fun `no more lines than asked for`() {
        val format = NavFormat(NavUnits(), utc)
        val marks = (1..40).map { Mark("w$it", -27.99 + it * 0.002, 153.45, Kind.WRECK) }
        assertEquals(30, MarkReadings.labels(marks, area(), t0, format, centreLat, centreLng, seaAt = { _, _ -> true }).size)
        assertEquals(5, MarkReadings.labels(marks, area(), t0, format, centreLat, centreLng, seaAt = { _, _ -> true }, max = 5).size)
    }
}
