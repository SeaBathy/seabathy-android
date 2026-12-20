package au.opendepth.app.track

import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.nav.SpeedUnit
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackSpeedLinesTest {

    /** Off Sydney. */
    private val lat0 = -33.85
    private val lng0 = 151.3
    private val start = 1_700_000_000_000L
    private val metresPerDegLng = 111_195.0 * Math.cos(Math.toRadians(lat0))

    /** A boat heading north at [knots] for [count] points [stepS] apart, carrying on from [from] (or the start). */
    private fun leg(knots: Double, count: Int, from: TrackPoint? = null, stepS: Long = 10): List<TrackPoint> {
        val ms = knots / 1.943844
        val t0 = from?.timeMillis ?: (start - stepS * 1000)
        val lat = from?.lat ?: (lat0 - ms * stepS / 111_195.0)
        return (1..count).map { i -> TrackPoint(t0 + i * stepS * 1000, lat + ms * stepS * i / 111_195.0, lng0) }
    }

    private fun features(points: List<TrackPoint>) = TrackSpeedLines.features(points, "saved", simplifyAbove = 1_500, toleranceM = 2.0)

    private fun band(feature: String): Int = JsonParser.parseString(feature).asJsonObject
        .getAsJsonObject("properties").get("b").asInt

    private fun coordinates(feature: String): List<Pair<Double, Double>> =
        JsonParser.parseString(feature).asJsonObject.getAsJsonObject("geometry").getAsJsonArray("coordinates")
            .map { it.asJsonArray.let { c -> c[0].asDouble to c[1].asDouble } }

    @Test
    fun `bands have fixed edges in knots`() {
        assertEquals(0, TrackSpeedLines.band(0.0))
        assertEquals(0, TrackSpeedLines.band(1.99))
        assertEquals(1, TrackSpeedLines.band(2.0))
        assertEquals(2, TrackSpeedLines.band(11.9))
        assertEquals(3, TrackSpeedLines.band(12.0))
        assertEquals(4, TrackSpeedLines.band(20.0))
        assertEquals(4, TrackSpeedLines.band(45.0))
    }

    @Test
    fun `a steady 5 knots is one line in the second band`() {
        val points = leg(5.0, 60)
        val out = features(points)
        assertEquals(1, out.size)
        assertEquals(1, band(out[0]))
        assertEquals(points.map { it.lng to it.lat }, coordinates(out[0]))
    }

    @Test
    fun `speeding up splits the line into rising bands that meet end to end`() {
        val slow = leg(4.0, 40)
        val fast = leg(15.0, 40, from = slow.last())
        val points = slow + fast
        val out = features(points)
        val bands = out.map(::band)
        assertEquals(1, bands.first())
        assertEquals(3, bands.last())
        assertEquals(bands.sorted(), bands)
        assertEquals(bands.distinct(), bands)
        // Each line starts where the last one ended, so the track has no gaps.
        out.zipWithNext().forEach { (a, b) -> assertEquals(coordinates(a).last(), coordinates(b).first()) }
        val drawn = out.flatMapIndexed { i, f -> coordinates(f).let { if (i == 0) it else it.drop(1) } }
        assertEquals(points.map { it.lng to it.lat }, drawn)
    }

    @Test
    fun `one stray fix doesn't change the band`() {
        val points = leg(4.0, 30).toMutableList()
        // One fix 60 m off the line for one step: 12 kn over 10 s, but not over 30 s.
        points[15] = points[15].copy(lng = lng0 + 60 / metresPerDegLng)
        val out = features(points)
        assertEquals(1, out.size)
        assertEquals(1, band(out[0]))
    }

    @Test
    fun `a track without times draws in the plain colour`() {
        val points = leg(5.0, 10).map { it.copy(timeMillis = 0L) }
        val out = features(points)
        assertEquals(1, out.size)
        assertEquals(TrackSpeedLines.NO_SPEED, band(out[0]))
        assertEquals(10, coordinates(out[0]).size)
    }

    @Test
    fun `a pause breaks the line`() {
        val before = leg(5.0, 20)
        // Resumed 10 s and 30 m on: no gap by time or distance, only the pause.
        val after = leg(5.0, 20, from = before.last()).let { listOf(it[0].copy(breakBefore = true)) + it.drop(1) }
        val out = features(before + after)
        assertEquals(2, out.size)
        assertEquals(listOf(1, 1), out.map(::band))
        assertEquals(before.last().lng to before.last().lat, coordinates(out[0]).last())
        assertEquals(after.first().lng to after.first().lat, coordinates(out[1]).first())
    }

    @Test
    fun `a long track is banded, then thinned`() {
        val points = leg(5.0, 3_000)
        val out = features(points)
        assertEquals(1, out.size)
        assertEquals(1, band(out[0]))
        // A straight run keeps only its ends.
        assertEquals(2, coordinates(out[0]).size)
    }

    @Test
    fun `a long straight track that speeds up keeps each speed's colour when thinned`() {
        // 4 kn then 15 kn on one straight line, long enough to be thinned. Thinned first, it kept
        // only its two ends and drew one band from the average speed.
        val slow = leg(4.0, 1_000)
        val points = slow + leg(15.0, 1_000, from = slow.last())
        val out = features(points)
        val bands = out.map(::band)
        assertEquals(1, bands.first())
        assertEquals(3, bands.last())
        assertEquals(bands.distinct(), bands)
        // Each run is thinned on its own and they still meet end to end.
        assertTrue(out.sumOf { coordinates(it).size } < 20)
        out.zipWithNext().forEach { (a, b) -> assertEquals(coordinates(a).last(), coordinates(b).first()) }
        assertEquals(points.first().lng to points.first().lat, coordinates(out.first()).first())
        assertEquals(points.last().lng to points.last().lat, coordinates(out.last()).last())
    }

    @Test
    fun `the output is GeoJSON the map can read`() {
        val out = features(leg(4.0, 20).let { it + leg(15.0, 20, from = it.last()) })
        val collection = JsonParser.parseString("""{"type":"FeatureCollection","features":[${out.joinToString(",")}]}""").asJsonObject
        val parsed = collection.getAsJsonArray("features")
        assertEquals(out.size, parsed.size())
        parsed.forEach { f ->
            val feature = f.asJsonObject
            assertEquals("Feature", feature.get("type").asString)
            assertEquals("LineString", feature.getAsJsonObject("geometry").get("type").asString)
            assertEquals("saved", feature.getAsJsonObject("properties").get("kind").asString)
            assertTrue(feature.getAsJsonObject("geometry").getAsJsonArray("coordinates").size() >= 2)
        }
    }

    @Test
    fun `the key reads in the user's speed unit`() {
        val knots = TrackSpeedLines.keyLabels { NavFormat(NavUnits()).speed(it) }
        assertEquals(listOf("Under 2.0 kn", "2.0–6.0 kn", "6.0–12.0 kn", "12.0–20.0 kn", "20.0 kn or more"), knots)
        val kmh = TrackSpeedLines.keyLabels { NavFormat(NavUnits(speed = SpeedUnit.KMH)).speed(it) }
        assertEquals(listOf("Under 3.7 km/h", "3.7–11.1 km/h", "11.1–22.2 km/h", "22.2–37.0 km/h", "37.0 km/h or more"), kmh)
        assertEquals(
            "blue under 2.0 kn, green 2.0–6.0 kn, yellow 6.0–12.0 kn, orange 12.0–20.0 kn, red 20.0 kn or more",
            TrackSpeedLines.keyDescription(knots)
        )
        assertEquals(5, TrackSpeedLines.COLOURS.size)
    }
}
