package au.opendepth.app.track

/**
 * Tracks coloured by speed. Each step of a track is put in a speed band by the boat's speed over
 * at least 30 s around it (as the top speed is, so one stray fix can't paint a fast blip), and
 * neighbouring steps in the same band are joined into one line. The bands stay the same from
 * track to track: drifting, trolling, cruising, fast and planing. Pure: runs off the main thread.
 */
object TrackSpeedLines {

    /** The bands' edges, in knots: under 2, 2–6, 6–12, 12–20, and 20 or more. */
    val EDGES_KN = doubleArrayOf(2.0, 6.0, 12.0, 20.0)

    /** The bands' colours, slow to fast, from the waypoint colours. */
    val COLOURS = listOf("#3B82F6", "#22C55E", "#EAB308", "#F97316", "#EF4444")

    /** The bands' colours by name, for the key's spoken description. */
    private val COLOUR_NAMES = listOf("blue", "green", "yellow", "orange", "red")

    /** A step with no times to go by (a GPX file without them): drawn in the plain track colour. */
    const val NO_SPEED = -1

    /** A step's speed is taken over at least this long. */
    const val WINDOW_MS = 30_000L

    /** A window never takes in more points than this (a 10-a-second logger, or times out of order). */
    private const val MAX_WINDOW_POINTS = 400

    private const val MS_TO_KNOTS = 1.943844

    /** The band of a speed in knots, 0 (slowest) to 4. */
    fun band(knots: Double): Int {
        var b = 0
        while (b < EDGES_KN.size && knots >= EDGES_KN[b]) b++
        return b
    }

    /**
     * The band of the step from [points] `[i]` to `[i + 1]`: the straight-line speed over a window
     * grown a point at a time, on alternate sides, until it spans [WINDOW_MS] (or the line runs
     * out). The window reaches no later than the first point [WINDOW_MS] after `[i]`, so once
     * that point is known the band can't change ([LiveSpeedTrail] relies on it).
     */
    fun stepBand(points: List<TrackPoint>, i: Int): Int {
        if (points[i].timeMillis <= 0 || points[i + 1].timeMillis <= 0) return NO_SPEED
        var a = i
        var b = i + 1
        var right = true
        while (points[b].timeMillis - points[a].timeMillis < WINDOW_MS && b - a < MAX_WINDOW_POINTS) {
            val canRight = b + 1 < points.size
            val canLeft = a > 0
            if (!canRight && !canLeft) break
            if ((right && canRight) || !canLeft) b++ else a--
            right = !right
        }
        val start = points[a].timeMillis
        val span = points[b].timeMillis - start
        if (span <= 0 || start <= 0) return NO_SPEED
        return band(TrackMath.distanceM(points[a], points[b]) / (span / 1000.0) * MS_TO_KNOTS)
    }

    /** The band of each step of one unbroken [line] (one fewer than its points). */
    fun bands(line: List<TrackPoint>): IntArray {
        val steps = (line.size - 1).coerceAtLeast(0)
        // Without a time on every point there is no speed to go by.
        if (line.any { it.timeMillis <= 0 }) return IntArray(steps) { NO_SPEED }
        return IntArray(steps) { stepBand(line, it) }
    }

    /**
     * A track as GeoJSON features, one LineString for each run of steps in the same band, with
     * "kind" ([kind]) and "b" (the band, or [NO_SPEED]). Split where the track breaks (lost GPS,
     * a pause). Stretches longer than [simplifyAbove] points are banded from every fix first and
     * only then thinned, a run at a time: thinned first, a straight run that sped up kept only its
     * two ends and was drawn in one band, from its average speed.
     */
    fun features(points: List<TrackPoint>, kind: String, simplifyAbove: Int, toleranceM: Double): List<String> {
        val out = mutableListOf<String>()
        for (segment in TrackMath.segments(points)) {
            lineFeatures(segment, kind, out, if (segment.size > simplifyAbove) toleranceM else null)
        }
        return out
    }

    /**
     * One unbroken [line]'s features, added to [out]. Runs share their end points, so the line has
     * no gaps. With [thinM] each run is thinned to that tolerance after the bands are worked out.
     */
    fun lineFeatures(line: List<TrackPoint>, kind: String, out: MutableList<String>, thinM: Double? = null) {
        if (line.size < 2) return
        val bands = bands(line)
        for ((start, end) in runs(bands)) {
            val run = line.subList(start, end + 1).let { if (thinM != null) TrackMath.simplify(it, thinM) else it }
            val text = StringBuilder(run.size * 40 + 120).append(HEAD)
            run.forEachIndexed { k, p -> appendPoint(text, p, comma = k > 0) }
            out += text.append(tail(kind, bands[start])).toString()
        }
    }

    /**
     * The runs of steps in one band, as (first point, last point) of each: neighbouring runs share
     * a point. [bands] holds a band per step, so a line of n points gives runs ending at n - 1.
     */
    fun runs(bands: IntArray): List<Pair<Int, Int>> {
        val out = mutableListOf<Pair<Int, Int>>()
        var start = 0
        for (i in 1..bands.size) {
            if (i == bands.size || bands[i] != bands[start]) {
                out += start to i
                start = i
            }
        }
        return out
    }

    /**
     * The key's labels, slow to fast, with [speed] writing a speed given in knots in the user's
     * unit ("2.0 kn"): "Under 2.0 kn", "2.0–6.0 kn" … "20.0 kn or more".
     */
    fun keyLabels(speed: (Double) -> String): List<String> {
        val edges = EDGES_KN.map(speed)
        val middle = (1 until edges.size).map { "${edges[it - 1].substringBefore(' ')}–${edges[it]}" }
        return listOf("Under ${edges.first()}") + middle + "${edges.last()} or more"
    }

    /** The key read out: "blue under 2.0 kn, green 2.0–6.0 kn, …". */
    fun keyDescription(labels: List<String>): String =
        labels.mapIndexed { i, label -> "${COLOUR_NAMES[i]} ${label.replaceFirstChar { it.lowercase() }}" }.joinToString(", ")

    internal const val HEAD = """{"type":"Feature","geometry":{"type":"LineString","coordinates":["""

    internal fun tail(kind: String, band: Int) = """]},"properties":{"kind":"$kind","b":$band}}"""

    internal fun appendPoint(text: StringBuilder, p: TrackPoint, comma: Boolean) {
        if (comma) text.append(',')
        text.append('[').append(p.lng).append(',').append(p.lat).append(']')
    }
}

/**
 * The live track as speed-coloured lines, kept as the track grows the way [LiveTrail] keeps the
 * plain line (the same chunks). A chunk is banded from every fix before it is thinned, and then
 * thinned a run of one band at a time, so a straight run that sped up keeps its change of colour
 * (thinned first, it kept only its ends and one average band). The newest steps' bands are worked
 * out once for good when a point [TrackSpeedLines.WINDOW_MS] after them is in, and a thinned
 * chunk keeps the bands it had, so each redraw works out only the newest steps.
 */
class LiveSpeedTrail(private val chunk: Int, private val toleranceM: Double, private val kind: String) {

    /** Lines that ended at a gap or a pause, as features. */
    private val closed = StringBuilder()
    /** The open line's start, thinned. */
    private val frozen = mutableListOf<TrackPoint>()
    /** The band of each of [frozen]'s steps, from the fixes before thinning. */
    private val frozenBands = mutableListOf<Int>()
    /** The open line's newest points; once [frozen] has some, the first of these is its last. */
    private val tail = mutableListOf<TrackPoint>()
    /** How many of the track's points are in here, and the first and last of them. */
    private var taken = 0
    private var first: TrackPoint? = null
    private var last: TrackPoint? = null

    /** Finished runs of the open line's [frozen] steps, as features. */
    private val done = StringBuilder()
    /** The run still going at the end of [done]: its coordinates and band. */
    private val run = StringBuilder()
    private var runBand = TrackSpeedLines.NO_SPEED
    /** The open line's steps before this one are in [done] or [run] for good. */
    private var settled = 0
    /** Bands of the tail's steps (from [settled] on) that can't change any more. */
    private val known = mutableListOf<Int>()

    /** Steps worked out by the last call: stays small however long the track grows. */
    internal var lastWorked = 0
        private set

    /** The open line as one list: [frozen], then the [tail] after its shared first point. */
    private val line = object : AbstractList<TrackPoint>() {
        private val skip get() = if (frozen.isEmpty()) 0 else 1
        override val size: Int get() = frozen.size + tail.size - skip
        override fun get(index: Int): TrackPoint =
            if (index < frozen.size) frozen[index] else tail[index - frozen.size + skip]
    }

    /**
     * The features for [points] (the live track, which is only ever added to, or cleared and
     * started again), comma-separated, or null while there isn't a line of two points yet.
     */
    fun features(points: List<TrackPoint>): String? {
        lastWorked = 0
        val sameTrack = points.size >= taken &&
            (taken == 0 || (points[0] == first && points[taken - 1] == last))
        if (!sameTrack) reset()
        for (i in taken until points.size) add(points[i])
        taken = points.size
        first = points.firstOrNull()
        last = points.lastOrNull()
        val open = openFeatures()
        return when {
            closed.isEmpty() -> open
            open == null -> closed.toString()
            else -> "$closed,$open"
        }
    }

    /** Forgets the track (it was stopped, or the colours turned off). */
    fun reset() {
        closed.setLength(0)
        frozen.clear()
        tail.clear()
        taken = 0
        first = null
        last = null
        clearOpenBands()
    }

    private fun clearOpenBands() {
        done.setLength(0)
        run.setLength(0)
        runBand = TrackSpeedLines.NO_SPEED
        settled = 0
        known.clear()
        frozenBands.clear()
    }

    private fun add(point: TrackPoint) {
        val previous = tail.lastOrNull()
        if (previous != null && TrackMath.isGap(previous, point)) {
            // A line of a single point isn't drawn, as for saved tracks.
            openFeatures()?.let {
                if (closed.isNotEmpty()) closed.append(',')
                closed.append(it)
            }
            frozen.clear()
            tail.clear()
            clearOpenBands()
        }
        tail += point
        if (tail.size > chunk) {
            // The tail's steps are banded from every fix (those already known kept), then each
            // run of one band is thinned on its own: the thinned line keeps every change of band.
            val base = line.size - tail.size
            val bands = IntArray(tail.size - 1) { k ->
                if (k < known.size) known[k] else {
                    lastWorked++
                    TrackSpeedLines.stepBand(line, base + k)
                }
            }
            for ((start, end) in TrackSpeedLines.runs(bands)) {
                val thinned = TrackMath.simplify(tail.subList(start, end + 1), toleranceM)
                // Each run starts at the last point already frozen, when there is one.
                val added = if (frozen.isNotEmpty()) thinned.subList(1, thinned.size) else thinned
                frozen += added
                repeat(frozen.size - 1 - frozenBands.size) { frozenBands += bands[start] }
            }
            val end = tail.last()
            tail.clear()
            tail += end
            known.clear()
            settle()
        }
    }

    /** Puts the frozen steps into [done] and [run], once: their bands were fixed when they were frozen. */
    private fun settle() {
        while (settled < frozen.size - 1) {
            val band = frozenBands[settled]
            if (run.isEmpty()) {
                runBand = band
                TrackSpeedLines.appendPoint(run, frozen[settled], comma = false)
            } else if (band != runBand) {
                if (done.isNotEmpty()) done.append(',')
                done.append(TrackSpeedLines.HEAD).append(run).append(TrackSpeedLines.tail(kind, runBand))
                run.setLength(0)
                runBand = band
                TrackSpeedLines.appendPoint(run, frozen[settled], comma = false)
            }
            TrackSpeedLines.appendPoint(run, frozen[settled + 1], comma = true)
            settled++
        }
    }

    /** The open line's features: [done], then [run] carried on through the steps after [settled]. */
    private fun openFeatures(): String? {
        val size = line.size
        if (size < 2) return null
        val out = StringBuilder(done.length + run.length + (size - settled) * 40 + 200).append(done)
        var band = runBand
        var open = false
        if (run.isNotEmpty()) {
            if (out.isNotEmpty()) out.append(',')
            out.append(TrackSpeedLines.HEAD).append(run)
            open = true
        }
        val endTime = line[size - 1].timeMillis
        for (i in settled until size - 1) {
            val k = i - settled
            val b = if (k < known.size) known[k] else {
                lastWorked++
                TrackSpeedLines.stepBand(line, i).also {
                    // Known for good (until the tail is thinned) once a point 30 s on is in.
                    if (k == known.size && endTime - line[i].timeMillis >= TrackSpeedLines.WINDOW_MS) known += it
                }
            }
            if (!open) {
                if (out.isNotEmpty()) out.append(',')
                out.append(TrackSpeedLines.HEAD)
                TrackSpeedLines.appendPoint(out, line[i], comma = false)
                band = b
                open = true
            } else if (b != band) {
                out.append(TrackSpeedLines.tail(kind, band)).append(',').append(TrackSpeedLines.HEAD)
                TrackSpeedLines.appendPoint(out, line[i], comma = false)
                band = b
            }
            TrackSpeedLines.appendPoint(out, line[i + 1], comma = true)
        }
        if (open) out.append(TrackSpeedLines.tail(kind, band))
        return out.toString()
    }
}
