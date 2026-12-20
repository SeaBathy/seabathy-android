package au.opendepth.app.track

import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One recorded position. [breakBefore] marks the first point after a pause (or a later GPX
 * `<trkseg>`): the line breaks there, and nothing between the two points counts.
 */
data class TrackPoint(val timeMillis: Long, val lat: Double, val lng: Double, val breakBefore: Boolean = false)

/** A saved track as listed: the points live in their own file. */
data class TrackSummary(
    val id: String,
    val name: String,
    val startMillis: Long,
    val endMillis: Long,
    val distanceM: Double,
    val movingMillis: Long,
    val maxSpeedMs: Double,
    val pointCount: Int,
    /** When it was last renamed, ms; 0 if never (or saved before 1.6.3). */
    val renamed: Long = 0L,
    /** When this entry last changed (saved, renamed or synced in), ms; 0 when saved before 1.6.3. */
    val updated: Long = 0L
) {
    /** When it last changed, for sync: a track saved before 1.6.3 counts from its end. */
    val changedMillis: Long get() = maxOf(updated, renamed, endMillis)

    val averageSpeedMs: Double get() = if (movingMillis > 0) distanceM / (movingMillis / 1000.0) else 0.0

    /** Never under the average: tracks saved by older builds could store a lower (even zero) top speed. */
    val topSpeedMs: Double get() = max(maxSpeedMs, averageSpeedMs)
}

/**
 * Decides which GPS fixes go into a track. A boat sitting still (or swinging
 * at anchor) adds nothing, rough fixes are dropped, and a lone fix that
 * jumps impossibly far is ignored as a glitch.
 */
class TrackFilter(private var last: TrackPoint? = null) {

    /** @return the point to record, or null to skip this fix. */
    fun accept(timeMillis: Long, lat: Double, lng: Double, accuracyM: Double?): TrackPoint? {
        if (accuracyM != null && accuracyM > MAX_ACCURACY_M) return null
        val point = TrackPoint(timeMillis, lat, lng)
        val previous = last
        if (previous != null) {
            val metres = TrackMath.distanceM(previous, point)
            if (metres < MIN_STEP_M) return null
            val seconds = (timeMillis - previous.timeMillis) / 1000.0
            if (seconds <= 0) return null
            // Faster than any small boat over a short gap: a GPS jump, not the boat.
            if (seconds < GLITCH_WINDOW_S && metres / seconds > MAX_SPEED_MS) return null
        }
        last = point
        return point
    }

    companion object {
        const val MAX_ACCURACY_M = 50.0
        const val MIN_STEP_M = 10.0
        /** About 60 knots. */
        const val MAX_SPEED_MS = 31.0
        const val GLITCH_WINDOW_S = 60.0
    }
}

object TrackMath {

    private const val EARTH_RADIUS_M = 6_371_008.8
    /** A gap this long that also moved [GAP_JUMP_M] splits the track (GPS lost, or the phone off). */
    const val GAP_MS = 10 * 60_000L
    /** Sitting at anchor for hours is not a gap: the boat comes back to the same spot. */
    private const val GAP_JUMP_M = 500.0
    /** Slower than this between points counts as stopped, not moving. */
    private const val MOVING_MS = 0.25
    /** Top speed is measured over at least this long, so one noisy fix can't set it. */
    private const val MAX_SPEED_WINDOW_MS = 30_000L

    fun distanceM(a: TrackPoint, b: TrackPoint): Double = distanceM(a.lat, a.lng, b.lat, b.lng)

    fun distanceM(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = p2 - p1
        val dl = Math.toRadians(lng2 - lng1)
        val h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_RADIUS_M * asin(sqrt(h.coerceIn(0.0, 1.0)))
    }

    /** True when [b] follows [a] after a pause, or after lost GPS rather than steady recording. */
    fun isGap(a: TrackPoint, b: TrackPoint): Boolean =
        b.breakBefore || (b.timeMillis - a.timeMillis > GAP_MS && distanceM(a, b) > GAP_JUMP_M)

    /** The track split wherever [isGap]. */
    fun segments(points: List<TrackPoint>): List<List<TrackPoint>> {
        if (points.isEmpty()) return emptyList()
        val result = mutableListOf<List<TrackPoint>>()
        var start = 0
        for (i in 1 until points.size) {
            if (isGap(points[i - 1], points[i])) {
                result += points.subList(start, i)
                start = i
            }
        }
        result += points.subList(start, points.size)
        return result
    }

    fun summarise(id: String, name: String, points: List<TrackPoint>): TrackSummary {
        var distance = 0.0
        var moving = 0L
        for (segment in segments(points)) {
            for (i in 1 until segment.size) {
                val metres = distanceM(segment[i - 1], segment[i])
                val dt = segment[i].timeMillis - segment[i - 1].timeMillis
                distance += metres
                if (dt > 0 && metres / (dt / 1000.0) >= MOVING_MS) moving += dt
            }
        }
        // The top speed is a straight line over a stretch, so on a winding
        // track it can come out under the average; it is never really slower.
        val average = if (moving > 0) distance / (moving / 1000.0) else 0.0
        return TrackSummary(
            id = id,
            name = name,
            startMillis = points.firstOrNull()?.timeMillis ?: 0L,
            endMillis = points.lastOrNull()?.timeMillis ?: 0L,
            distanceM = distance,
            movingMillis = moving,
            maxSpeedMs = max(maxSpeedMs(points), average),
            pointCount = points.size
        )
    }

    /**
     * The fastest straight-line speed over any stretch of at least 30 s
     * (within one segment): a fix that jumps off the line and back can't set it.
     * A segment shorter than that uses its whole length, so a short track
     * doesn't show a top speed of zero.
     */
    fun maxSpeedMs(points: List<TrackPoint>): Double {
        var best = 0.0
        for (segment in segments(points)) {
            if (segment.size < 2) continue
            val spanMillis = segment.last().timeMillis - segment.first().timeMillis
            if (spanMillis < MAX_SPEED_WINDOW_MS) {
                if (spanMillis > 0) best = max(best, distanceM(segment.first(), segment.last()) / (spanMillis / 1000.0))
                continue
            }
            var j = 0
            for (i in segment.indices) {
                if (j < i) j = i
                while (j < segment.size && segment[j].timeMillis - segment[i].timeMillis < MAX_SPEED_WINDOW_MS) j++
                if (j >= segment.size) break
                val seconds = (segment[j].timeMillis - segment[i].timeMillis) / 1000.0
                best = max(best, distanceM(segment[i], segment[j]) / seconds)
            }
        }
        return best
    }

    /**
     * Fewer points for drawing (Douglas–Peucker): drops points that lie
     * within [toleranceM] of the line through their neighbours.
     */
    fun simplify(points: List<TrackPoint>, toleranceM: Double): List<TrackPoint> {
        if (points.size < 3) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.size - 1] = true
        val cosLat = cos(Math.toRadians(points[0].lat))
        val stack = ArrayDeque<IntArray>()
        stack.addLast(intArrayOf(0, points.size - 1))
        while (stack.isNotEmpty()) {
            val (first, last) = stack.removeLast()
            var worst = -1
            var worstM = toleranceM
            for (i in first + 1 until last) {
                val d = offLineM(points[i], points[first], points[last], cosLat)
                if (d > worstM) {
                    worst = i
                    worstM = d
                }
            }
            if (worst >= 0) {
                keep[worst] = true
                stack.addLast(intArrayOf(first, worst))
                stack.addLast(intArrayOf(worst, last))
            }
        }
        return points.filterIndexed { i, _ -> keep[i] }
    }

    /** Distance of [p] from the segment [a]–[b], on a flat local projection. */
    private fun offLineM(p: TrackPoint, a: TrackPoint, b: TrackPoint, cosLat: Double): Double {
        val metresPerDeg = 111_320.0
        val ax = a.lng * metresPerDeg * cosLat
        val ay = a.lat * metresPerDeg
        val bx = b.lng * metresPerDeg * cosLat - ax
        val by = b.lat * metresPerDeg - ay
        val px = p.lng * metresPerDeg * cosLat - ax
        val py = p.lat * metresPerDeg - ay
        val lengthSq = bx * bx + by * by
        if (lengthSq == 0.0) return sqrt(px * px + py * py)
        val t = ((px * bx + py * by) / lengthSq).coerceIn(0.0, 1.0)
        val dx = px - t * bx
        val dy = py - t * by
        return sqrt(dx * dx + dy * dy)
    }

    /** "2 h 05 min", "12 min", "45 s". */
    fun duration(millis: Long): String {
        val totalMinutes = abs(millis) / 60_000
        return when {
            totalMinutes >= 60 -> String.format(java.util.Locale.US, "%d h %02d min", totalMinutes / 60, totalMinutes % 60)
            totalMinutes >= 1 -> "$totalMinutes min"
            else -> "${abs(millis) / 1000} s"
        }
    }
}

/**
 * A track's points as text, one "time,lat,lng" line each, so recording only ever appends. The
 * first point after a pause has a fourth column, ",1"; older builds read the first three only.
 */
object TrackCodec {

    fun line(point: TrackPoint): String =
        if (point.breakBefore) "${point.timeMillis},${point.lat},${point.lng},1\n"
        else "${point.timeMillis},${point.lat},${point.lng}\n"

    /**
     * Reads the lines back, skipping any that are damaged. Every line is written with its
     * newline, so a last line without one was cut off part way (the phone died mid-write) and
     * is skipped too: cut before its ",1" it would otherwise lose the break.
     */
    fun parse(text: String): List<TrackPoint> {
        val whole = if (text.isEmpty() || text.endsWith('\n')) text else text.substring(0, text.lastIndexOf('\n') + 1)
        return whole.lineSequence().mapNotNull { line ->
            val parts = line.split(',')
            if (parts.size < 3) return@mapNotNull null
            val time = parts[0].trim().toLongOrNull() ?: return@mapNotNull null
            val lat = parts[1].trim().toDoubleOrNull() ?: return@mapNotNull null
            val lng = parts[2].trim().toDoubleOrNull() ?: return@mapNotNull null
            if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return@mapNotNull null
            TrackPoint(time, lat, lng, breakBefore = parts.getOrNull(3)?.trim() == "1")
        }.toList()
    }
}

/**
 * Whether a recording is paused, and whether the next point starts a new line because it
 * comes after a resume. Kept by [TrackRecorder] in its own preferences, so a pause lasts
 * through a restart.
 */
data class TrackPauseState(val paused: Boolean = false, val breakNext: Boolean = false) {

    fun pause(): TrackPauseState = if (paused) this else copy(paused = true)

    /** Recording again: the next point recorded starts a new line, leaving a gap over the pause. */
    fun resume(): TrackPauseState = if (paused) TrackPauseState(paused = false, breakNext = true) else this

    /** The point to record for a fix the filter took: none while paused, and the first after a resume breaks the line. */
    fun mark(point: TrackPoint): TrackPoint? = when {
        paused -> null
        breakNext -> point.copy(breakBefore = true)
        else -> point
    }

    /** Once [mark]'s point is written: the break is made. */
    fun written(): TrackPauseState = if (breakNext) copy(breakNext = false) else this
}

/**
 * The live track's lines as GeoJSON MultiLineString coordinates, kept as the track grows: what
 * is written stays written, and only the newest points (no more than [chunk]) are written out
 * again on each redraw. Each [chunk] of points is thinned ([TrackMath.simplify]) once, when it
 * fills. Before, the whole track was split, thinned and written out every couple of seconds
 * on the main thread: tens of thousands of points by the end of a long day.
 */
class LiveTrail(private val chunk: Int, private val toleranceM: Double) {

    /** Lines that ended at a gap, written out: "[[lng,lat],…],[…]". */
    private val closed = StringBuilder()
    /** The open line's start, thinned and written out: "[lng,lat],[lng,lat]…". */
    private val frozen = StringBuilder()
    private var frozenCount = 0
    /** The open line's newest points; once [frozen] has some, the first of these is its last. */
    private val tail = mutableListOf<TrackPoint>()
    /** How many of the track's points are in here, and the first and last of them. */
    private var taken = 0
    private var first: TrackPoint? = null
    private var last: TrackPoint? = null

    /**
     * The coordinates for [points] (the live track, which is only ever added to, or cleared
     * and started again), or null while there isn't a line of two points yet.
     */
    fun coordinates(points: List<TrackPoint>): String? {
        val sameTrack = points.size >= taken &&
            (taken == 0 || (points[0] == first && points[taken - 1] == last))
        if (!sameTrack) reset()
        for (i in taken until points.size) add(points[i])
        taken = points.size
        first = points.firstOrNull()
        last = points.lastOrNull()
        val open = openLine()
        return when {
            closed.isEmpty() -> open
            open == null -> closed.toString()
            else -> "$closed,$open"
        }
    }

    /** Forgets the track (it was stopped). */
    fun reset() {
        closed.setLength(0)
        frozen.setLength(0)
        frozenCount = 0
        tail.clear()
        taken = 0
        first = null
        last = null
    }

    private fun add(point: TrackPoint) {
        val previous = tail.lastOrNull()
        if (previous != null && TrackMath.isGap(previous, point)) {
            // A line of a single point isn't drawn, as in TrackMath.segments' use for saved tracks.
            openLine()?.let {
                if (closed.isNotEmpty()) closed.append(',')
                closed.append(it)
            }
            frozen.setLength(0)
            frozenCount = 0
            tail.clear()
        }
        tail += point
        if (tail.size > chunk) {
            val thinned = TrackMath.simplify(tail, toleranceM)
            // The tail starts at the last point already written, when there is one.
            val fresh = if (frozenCount > 0) thinned.subList(1, thinned.size) else thinned
            val written = frozenCount
            fresh.forEachIndexed { i, p -> appendPoint(frozen, p, comma = written > 0 || i > 0) }
            frozenCount += fresh.size
            val end = tail.last()
            tail.clear()
            tail += end
        }
    }

    /** The open line, "[[lng,lat],…]", or null while it has fewer than two points. */
    private fun openLine(): String? {
        val fresh = if (frozenCount > 0) tail.subList(1, tail.size) else tail
        if (frozenCount + fresh.size < 2) return null
        val text = StringBuilder(frozen.length + fresh.size * 40 + 2).append('[').append(frozen)
        fresh.forEachIndexed { i, p -> appendPoint(text, p, comma = frozenCount > 0 || i > 0) }
        return text.append(']').toString()
    }

    private fun appendPoint(text: StringBuilder, p: TrackPoint, comma: Boolean) {
        if (comma) text.append(',')
        text.append('[').append(p.lng).append(',').append(p.lat).append(']')
    }
}
