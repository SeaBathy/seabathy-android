package au.opendepth.app.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The live trail is kept as it grows instead of being worked out again from the whole track on every redraw. */
class LiveTrailFix162Test {

    private val lat0 = -19.0
    private val lng0 = 147.0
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
}
