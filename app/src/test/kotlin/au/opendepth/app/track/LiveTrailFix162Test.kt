package au.opendepth.app.track

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The live trail is kept as it grows instead of being worked out again from the whole track on every redraw. */
class LiveTrailFix162Test {

    /** The Whitsundays. */
    private val lat0 = -20.3
    private val lng0 = 148.9
    private val start = 1_700_000_000_000L

    /** [metres] north of the start. */
    private fun north(metres: Double) = lat0 + metres / 111_195.0

    /** [count] points heading north, 50 m and 10 s apart, from [fromM] metres and [fromMillis]. */
    private fun run(count: Int, fromM: Double = 0.0, fromMillis: Long = start, zigzag: Boolean = false): List<TrackPoint> =
        (0 until count).map { i ->
            // Every other point 20 m east: nothing is thinned away.
            val lng = if (zigzag && i % 2 == 1) lng0 + 20.0 / (111_195.0 * Math.cos(Math.toRadians(lat0))) else lng0
            TrackPoint(fromMillis + i * 10_000L, north(fromM + 50.0 * i), lng)
        }

    /** After lost GPS: 11 minutes and 1 km on from [last]. */
    private fun afterGap(last: TrackPoint, count: Int, zigzag: Boolean = false): List<TrackPoint> {
        val fromM = (last.lat - lat0) * 111_195.0 + 1_000.0
        return run(count, fromM, last.timeMillis + 11 * 60_000L, zigzag)
    }

    /** What the chart drew before: the whole track split at gaps, lines of one point left out, unthinned. */
    private fun wholeTrack(points: List<TrackPoint>): String? {
        val lines = TrackMath.segments(points).filter { it.size >= 2 }
        if (lines.isEmpty()) return null
        return lines.joinToString(",") { line -> line.joinToString(",", "[", "]") { "[${it.lng},${it.lat}]" } }
    }

    private fun coordinatesOf(text: String): List<Pair<Double, Double>> =
        Regex("""\[([^\[\],]+),([^\[\],]+)]""").findAll(text).map { it.groupValues[1].toDouble() to it.groupValues[2].toDouble() }.toList()

    @Test
    fun `short of a chunk it draws exactly what the whole track gave, redraw after redraw`() {
        val first = run(20, zigzag = true)
        val second = afterGap(first.last(), 15)
        val lone = afterGap(second.last(), 1)
        val all = first + second + lone
        val trail = LiveTrail(chunk = 1_500, toleranceM = 2.0)
        val live = mutableListOf<TrackPoint>()
        assertNull(trail.coordinates(live))
        all.forEach { point ->
            live += point
            assertEquals(wholeTrack(live), trail.coordinates(live))
        }
    }

    @Test
    fun `a lone point before a gap is left out, as before`() {
        val lone = run(1)
        val after = afterGap(lone.last(), 5)
        val trail = LiveTrail(chunk = 1_500, toleranceM = 2.0)
        assertNull(trail.coordinates(lone))
        assertEquals(wholeTrack(lone + after), trail.coordinates(lone + after))
    }

    @Test
    fun `a long straight run is thinned a chunk at a time and stays joined`() {
        val points = run(500)
        val trail = LiveTrail(chunk = 50, toleranceM = 2.0)
        val live = mutableListOf<TrackPoint>()
        var text: String? = null
        points.forEach { live += it; text = trail.coordinates(live) }
        // Each full chunk keeps only its ends; the newest, unfilled one is drawn in full.
        val kept = (0..450 step 50) + (451 until 500)
        assertEquals(kept.map { points[it].lng to points[it].lat }, coordinatesOf(text!!))
    }

    @Test
    fun `fed point by point or all at once, the trail is the same`() {
        val points = run(130, zigzag = true)
            .let { it + afterGap(it.last(), 70, zigzag = true) }
            .let { it + afterGap(it.last(), 3, zigzag = true) }
        val stepwise = LiveTrail(chunk = 40, toleranceM = 2.0)
        val live = mutableListOf<TrackPoint>()
        points.forEach { live += it; stepwise.coordinates(live) }
        val atOnce = LiveTrail(chunk = 40, toleranceM = 2.0).coordinates(points)
        assertEquals(atOnce, stepwise.coordinates(live))
        // A zigzag can't be thinned: every point is drawn, in three lines.
        assertEquals(points.size, coordinatesOf(atOnce!!).size)
        assertEquals(3, Regex("""\[\[""").findAll(atOnce).count())
    }

    @Test
    fun `a stopped recording and the next one start afresh`() {
        val trail = LiveTrail(chunk = 1_500, toleranceM = 2.0)
        val old = run(30)
        trail.coordinates(old)
        // Stopped: the recorder's list is emptied.
        assertNull(trail.coordinates(emptyList()))
        // A new recording, shorter than the old one, somewhere else.
        val next = run(10, fromM = 5_000.0, fromMillis = start + 86_400_000L)
        assertEquals(wholeTrack(next), trail.coordinates(next))
        // A new recording longer than the old one is told apart by its first point.
        val longer = run(40, fromM = 9_000.0, fromMillis = start + 2 * 86_400_000L)
        assertEquals(wholeTrack(longer), trail.coordinates(longer))
        trail.reset()
        assertEquals(wholeTrack(old), trail.coordinates(old))
    }

    // Coloured by speed ------------------------------------------------------------------------

    /** What the saved-track drawing gives for [points]: the features joined, or null for none. */
    private fun batch(points: List<TrackPoint>): String? =
        TrackSpeedLines.features(points, "live", simplifyAbove = 1_500, toleranceM = 2.0).takeIf { it.isNotEmpty() }?.joinToString(",")

    /** [count] points heading north at [knots], 10 s apart, carrying on from [from]; every other one 20 m east with [zigzag]. */
    private fun leg(knots: Double, count: Int, from: TrackPoint, zigzag: Boolean = false, breakFirst: Boolean = false): List<TrackPoint> {
        val stepM = knots / 1.943844 * 10
        val east = 20.0 / (111_195.0 * Math.cos(Math.toRadians(lat0)))
        return (1..count).map { i ->
            TrackPoint(
                from.timeMillis + i * 10_000L,
                from.lat + stepM * i / 111_195.0,
                if (zigzag && i % 2 == 1) lng0 + east else lng0,
                breakBefore = breakFirst && i == 1
            )
        }
    }

    /** A trip of slow and fast stretches, a pause and a lost-GPS gap. */
    private fun trip(stretches: Int, perStretch: Int): List<TrackPoint> {
        val points = mutableListOf(TrackPoint(start, lat0, lng0))
        for (k in 0 until stretches) {
            val knots = if (k % 2 == 0) 4.0 else 15.0
            val from = points.last()
            points += when (k) {
                stretches / 2 -> leg(knots, perStretch, from, zigzag = k % 3 == 0, breakFirst = true)
                stretches - 2 -> afterGap(from, 1).let { gap -> gap + leg(knots, perStretch - 1, gap.last()) }
                else -> leg(knots, perStretch, from, zigzag = k % 3 == 0)
            }
        }
        return points
    }

    private fun lineCoordinates(features: String): List<List<Pair<Double, Double>>> =
        JsonParser.parseString("[$features]").asJsonArray.map { f ->
            f.asJsonObject.getAsJsonObject("geometry").getAsJsonArray("coordinates").map { it.asJsonArray.let { c -> c[0].asDouble to c[1].asDouble } }
        }

    @Test
    fun `coloured by speed, short of a chunk it draws exactly what a saved track gives, redraw after redraw`() {
        val all = trip(stretches = 8, perStretch = 25)
        val trail = LiveSpeedTrail(chunk = 1_500, toleranceM = 2.0, kind = "live")
        val live = mutableListOf<TrackPoint>()
        assertNull(trail.features(live))
        all.forEach { point ->
            live += point
            assertEquals(batch(live), trail.features(live))
        }
        // Several bands, and the pause and the gap both break the line.
        val text = trail.features(live)!!
        assertTrue(text.contains("\"b\":1") && text.contains("\"b\":3"))
    }

    @Test
    fun `coloured by speed, a long track is banded a chunk at a time, the same fed point by point or all at once`() {
        val points = trip(stretches = 20, perStretch = 150)
        val stepwise = LiveSpeedTrail(chunk = 50, toleranceM = 2.0, kind = "live")
        val live = mutableListOf<TrackPoint>()
        var most = 0
        var total = 0L
        points.forEach {
            live += it
            stepwise.features(live)
            most = maxOf(most, stepwise.lastWorked)
            total += stepwise.lastWorked
        }
        val atOnce = LiveSpeedTrail(chunk = 50, toleranceM = 2.0, kind = "live").features(points)
        assertEquals(atOnce, stepwise.features(live))
        // Steps already banded aren't worked out again: a redraw does at most a chunk's worth,
        // and the whole trip a few steps for each point, not ever more as it grows.
        assertTrue("most $most", most <= 50 + 15)
        assertTrue("total $total", total < 6L * points.size)
        // It draws the trip's own points, in order, thinned: fewer of them than were recorded.
        val banded = lineCoordinates(atOnce!!)
        val joined = mutableListOf<Pair<Double, Double>>()
        banded.forEach { line -> joined += if (joined.isNotEmpty() && joined.last() == line.first()) line.drop(1) else line }
        val recorded = points.map { it.lng to it.lat }
        var at = 0
        joined.forEach { p -> while (at < recorded.size && recorded[at] != p) at++; assertTrue("$p not in order", at < recorded.size) }
        assertTrue(joined.size < points.size)
        // Every stretch keeps its own colour: slow and fast both drawn, nothing averaged away.
        assertTrue(atOnce.contains("\"b\":1") && atOnce.contains("\"b\":3"))
    }

    @Test
    fun `coloured by speed, a straight run that speeds up inside one chunk keeps both colours`() {
        // 4 kn then 15 kn on one straight line: thinned before banding it kept only its two ends, one band.
        val slow = leg(4.0, 40, TrackPoint(start, lat0, lng0))
        val fast = leg(15.0, 40, slow.last())
        val points = listOf(TrackPoint(start, lat0, lng0)) + slow + fast + leg(15.0, 5, fast.last())
        val trail = LiveSpeedTrail(chunk = 60, toleranceM = 2.0, kind = "live")
        val live = mutableListOf<TrackPoint>()
        points.forEach { live += it; trail.features(live) }
        val features = JsonParser.parseString("[${trail.features(live)}]").asJsonArray
        val bands = features.map { it.asJsonObject.getAsJsonObject("properties").get("b").asInt }
        assertEquals(1, bands.first())
        assertEquals(3, bands.last())
        // Still thinned: the slow stretch is a straight line, drawn from far fewer points than it had.
        val slowLine = lineCoordinates(features.first().toString()).first()
        assertTrue("${slowLine.size}", slowLine.size < 10)
    }

    @Test
    fun `coloured by speed, a stopped recording and the next start afresh`() {
        val trail = LiveSpeedTrail(chunk = 1_500, toleranceM = 2.0, kind = "live")
        val old = trip(stretches = 4, perStretch = 10)
        trail.features(old)
        assertNull(trail.features(emptyList()))
        val next = leg(6.0, 12, TrackPoint(start + 86_400_000L, lat0 + 0.05, lng0))
        assertEquals(batch(next), trail.features(next))
        trail.reset()
        assertEquals(batch(old), trail.features(old))
    }
}
