package au.opendepth.app.fishing

import au.opendepth.app.map.DepthContours
import au.opendepth.app.nav.DepthUnit
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Traces old river channels and gullies in a grid of chart depths: where the
 * seabed is shaped like a drowned valley. The depths are treated as a
 * landscape and water is let run down it, from shallow to deep: closed
 * dips are filled first (priority-flood with a tiny slope over flats;
 * Barnes, Lehman and Mulla 2014), each cell drains to its steepest lower
 * neighbour (D8; O'Callaghan and Mark 1984), and the cells a lot of the
 * grid drains through are the channel lines. A line is kept only where it
 * runs in a groove (the seabed a few cells to either side is shallower by
 * more than the roughness and rounding of the depths), so an even slope
 * gives none. Lines run shallow to deep, end at the edge of the depths, at
 * a line they join, or in a hole, and carry their Strahler order (1 for a
 * gully with nothing joining it, 2 where two of those meet...).
 *
 * An automatic guess from the depths, nothing more. Works on a grid of at
 * most [MAX_SIDE] cells a side. Land and drying cells count as no depth.
 * Pure Kotlin on plain arrays, unit-tested on the JVM.
 */
object ChannelFinder {

    /** How many lines: the share of the grid a channel must drain. */
    enum class Detail(val share: Double) { FEWER(0.008), NORMAL(0.004), MORE(0.002) }

    /**
     * One channel or gully, shallow end first. [points] are (lat, lng)
     * pairs; depths are metres of water, positive down.
     */
    class Line(
        val points: List<Pair<Double, Double>>,
        val startDepthM: Double,
        val endDepthM: Double,
        val lengthM: Double,
        /** Strahler order: 1 for a gully nothing joins, one more where two of the same order meet. */
        val order: Int,
        /** True when it runs into a closed hole rather than on down. */
        val endsInHole: Boolean,
        /** How deep that hole is below the lip it would spill over, metres; 0 without one. */
        val holeM: Double = 0.0
    )

    /** What was found, most important first, and the size of the cells it was worked out on. */
    class Result(val lines: List<Line>, val cellMetres: Double, val cellsWorked: Int)

    /**
     * The depths averaged down to at most [MAX_SIDE] a side, ready to trace,
     * and small enough (at most 640 KB) to keep for a second tracing at
     * another detail without reading the depths again.
     */
    class Prepared internal constructor(
        internal val z: FloatArray,
        internal val w: Int,
        internal val h: Int,
        internal val cellX: Double,
        internal val cellY: Double,
        internal val rounding: Double,
        private val factor: Int,
        private val cols: Int,
        private val rows: Int,
        private val placement: DepthContours.Placement
    ) {
        /** Where the middle of the averaged cell at column [i], row [j] lies: (lat, lng). */
        internal fun latLng(i: Double, j: Double): Pair<Double, Double> {
            val x = min(cols - 1.0, i * factor + (factor - 1) / 2.0)
            val y = min(rows - 1.0, j * factor + (factor - 1) / 2.0)
            return placement.lat(y) to placement.lng(x)
        }

        val cellMetres: Double get() = sqrt(cellX * cellY)
        val cells: Int get() = w * h
    }

    /** The most cells along a side of the grid worked on: bigger grids are averaged down to it. */
    const val MAX_SIDE = 400

    /** The most lines kept, and points over all of them. */
    const val MAX_LINES = 300
    const val MAX_POINTS = 40_000

    /** A channel drains at least this many cells, however small the grid. */
    private const val MIN_DRAINED = 25

    /** Fewer cells than this along a line: no line. */
    private const val MIN_CELLS = 8

    /** At least this share of a line's cells (of those that can be told) must lie in a groove. */
    private const val GROOVE_SHARE = 0.6

    /** The groove is measured against the ring from this many cells out... */
    private const val GROOVE_IN = 2

    /** ...to this many. */
    private const val GROOVE_OUT = 4

    /** A groove is never shallower than this, metres. */
    private const val MIN_GROOVE_M = 0.3

    /** Nor than this many times the seabed's ordinary roughness... */
    private const val ROUGHNESS_TIMES = 2.0

    /** ...nor this many steps of the depths' own rounding. */
    private const val ROUNDING_STEPS = 2.0

    /** At least this share of a ring has to have depths for its mean to count. */
    private const val MIN_COVER = 0.5

    /**
     * For the groove, more: beside the edge of the depths the ring is all on one side, and
     * a cell at the foot of a slope down to that edge would look like a groove.
     */
    private const val GROOVE_COVER = 0.75

    /** Cells filled more than this are inside a dip (flats only get a whisker from the fill). */
    private const val IN_DIP_M = 0.05

    /** Lines are simplified to within this share of a cell. */
    private const val SIMPLIFY_CELLS = 0.5

    /**
     * Traces channels in [values] ([cols] to a row, north row first, metres
     * negative down, NaN for no depth), whose cells are [cellXMetres] by
     * [cellYMetres] and lie where [placement] says. Only lines with a point
     * [within] says yes to are kept. [cancelled] is checked as it goes.
     */
    fun find(
        values: FloatArray,
        cols: Int,
        rows: Int,
        cellXMetres: Double,
        cellYMetres: Double,
        placement: DepthContours.Placement,
        detail: Detail = Detail.NORMAL,
        within: (lat: Double, lng: Double) -> Boolean = { _, _ -> true },
        cancelled: () -> Boolean = { false }
    ): Result {
        val prepared = prepare(values, cols, rows, cellXMetres, cellYMetres, placement)
            ?: return Result(emptyList(), 0.0, 0)
        return find(prepared, detail, within, cancelled)
    }

    /** [values] averaged and ready for [find]; null for a grid too small or without a cell size. */
    fun prepare(
        values: FloatArray,
        cols: Int,
        rows: Int,
        cellXMetres: Double,
        cellYMetres: Double,
        placement: DepthContours.Placement
    ): Prepared? {
        require(values.size == cols * rows) { "grid size" }
        if (cols < 2 || rows < 2 || !(cellXMetres > 0.0) || !(cellYMetres > 0.0)) return null
        val blocks = SeabedGrid.blockAverage(values, cols, rows, MAX_SIDE, extremes = false)
        return Prepared(
            blocks.z, blocks.w, blocks.h,
            cellXMetres * blocks.factor, cellYMetres * blocks.factor,
            SeabedGrid.roundingStep(values, cols, rows),
            blocks.factor, cols, rows, placement
        )
    }

    /** Traces channels in [grid] at [detail]; see the other [find]. */
    fun find(
        grid: Prepared,
        detail: Detail = Detail.NORMAL,
        within: (lat: Double, lng: Double) -> Boolean = { _, _ -> true },
        cancelled: () -> Boolean = { false },
        maxLines: Int = MAX_LINES,
        maxPoints: Int = MAX_POINTS
    ): Result {
        val w = grid.w
        val h = grid.h
        val n = w * h
        val cell = grid.cellMetres
        val none = Result(emptyList(), cell, n)
        val raw = grid.z

        // One 3x3 mean, over the neighbours that have depths: rounding steps and noise smoothed off.
        val z = DoubleArray(n) { Double.NaN }
        var valid = 0
        for (j in 0 until h) {
            for (i in 0 until w) {
                if (raw[j * w + i].isNaN()) continue
                var sum = 0.0
                var count = 0
                for (jj in max(0, j - 1)..min(h - 1, j + 1)) {
                    for (ii in max(0, i - 1)..min(w - 1, i + 1)) {
                        val v = raw[jj * w + ii]
                        if (v.isNaN()) continue
                        sum += v
                        count++
                    }
                }
                z[j * w + i] = sum / count
                valid++
            }
        }
        if (valid < MIN_DRAINED || cancelled()) return none

        // Dips filled: priority-flood from the edge of the grid and of the depths, lowest first.
        val filled = DoubleArray(n) { Double.NaN }
        val order = IntArray(valid)
        var popped = 0
        val heap = Heap(n)
        val queued = BooleanArray(n)
        // Where water leaves: the edge of the grid and of the depths. Nothing runs on along them.
        val outlet = BooleanArray(n)
        for (j in 0 until h) {
            for (i in 0 until w) {
                val at = j * w + i
                if (z[at].isNaN() || !atEdge(z, w, h, i, j)) continue
                filled[at] = z[at]
                queued[at] = true
                outlet[at] = true
                heap.push(z[at], at)
            }
        }
        while (heap.size > 0) {
            val at = heap.pop()
            order[popped++] = at
            if ((popped and 0xFFF) == 0 && cancelled()) return none
            val i = at % w
            val j = at / w
            val level = filled[at]
            for (dj in -1..1) {
                for (di in -1..1) {
                    if (di == 0 && dj == 0) continue
                    val ii = i + di
                    val jj = j + dj
                    if (ii < 0 || jj < 0 || ii >= w || jj >= h) continue
                    val k = jj * w + ii
                    if (queued[k] || z[k].isNaN()) continue
                    queued[k] = true
                    // A cell no higher than the one it is reached from is in a dip: raised a whisker above it.
                    filled[k] = if (z[k] > level) z[k] else Math.nextUp(level)
                    heap.push(filled[k], k)
                }
            }
        }

        // Each cell drains to its steepest lower neighbour (D8; diagonals over their longer run).
        val diagonal = hypot(grid.cellX, grid.cellY)
        val receiver = IntArray(n) { -1 }
        for (at in 0 until n) {
            if (filled[at].isNaN() || outlet[at]) continue
            val i = at % w
            val j = at / w
            var best = 0.0
            for (dj in -1..1) {
                for (di in -1..1) {
                    if (di == 0 && dj == 0) continue
                    val ii = i + di
                    val jj = j + dj
                    if (ii < 0 || jj < 0 || ii >= w || jj >= h) continue
                    val k = jj * w + ii
                    val f = filled[k]
                    if (f.isNaN() || f >= filled[at]) continue
                    val run = if (di == 0) grid.cellY else if (dj == 0) grid.cellX else diagonal
                    val drop = (filled[at] - f) / run
                    if (drop > best) {
                        best = drop
                        receiver[at] = k
                    }
                }
            }
        }

        // How many cells drain through each: shallow to deep, the reverse of the order the flood took them.
        val drained = IntArray(n)
        for (k in popped - 1 downTo 0) {
            val at = order[k]
            drained[at] += 1
            val to = receiver[at]
            if (to >= 0) drained[to] += drained[at]
        }
        if (cancelled()) return none

        // Closed dips, and how deep each is below its lip.
        val dipOf = IntArray(n) { -1 }
        val dipDepth = ArrayList<Double>()
        run {
            val stack = IntArray(n)
            for (start in 0 until n) {
                if (filled[start].isNaN() || dipOf[start] >= 0 || filled[start] - z[start] <= IN_DIP_M) continue
                val id = dipDepth.size
                var deepest = 0.0
                var top = 0
                stack[top++] = start
                dipOf[start] = id
                while (top > 0) {
                    val at = stack[--top]
                    deepest = max(deepest, filled[at] - z[at])
                    val i = at % w
                    val j = at / w
                    for (dj in -1..1) {
                        for (di in -1..1) {
                            val ii = i + di
                            val jj = j + dj
                            if (ii < 0 || jj < 0 || ii >= w || jj >= h) continue
                            val k = jj * w + ii
                            if (dipOf[k] >= 0 || filled[k].isNaN() || filled[k] - z[k] <= IN_DIP_M) continue
                            dipOf[k] = id
                            stack[top++] = k
                        }
                    }
                }
                dipDepth += deepest
            }
        }

        // The least groove that counts, and the least hole a line ends in.
        val table = SeabedGrid.Table(raw, w, h)
        val roughness = SeabedGrid.roughness(raw, w, h, table, 1, 3, MIN_COVER)
        val least = maxOf(MIN_GROOVE_M, ROUGHNESS_TIMES * roughness, ROUNDING_STEPS * grid.rounding)
        fun inHole(at: Int): Boolean = dipOf[at] >= 0 && dipDepth[dipOf[at]] >= least

        // Channel cells: enough of the grid drains through them, and not inside a hole.
        val threshold = max(MIN_DRAINED.toDouble(), detail.share * valid)
        val channel = BooleanArray(n) { !filled[it].isNaN() && drained[it] >= threshold && !inHole(it) }

        // Each channel cell's main feeder: the one draining most.
        val feeders = IntArray(n)
        val mainFeeder = IntArray(n) { -1 }
        for (k in popped - 1 downTo 0) {
            val at = order[k]
            if (!channel[at]) continue
            val to = receiver[at]
            if (to < 0 || !channel[to]) continue
            feeders[to]++
            val main = mainFeeder[to]
            if (main < 0 || drained[at] > drained[main] || (drained[at] == drained[main] && at < main)) mainFeeder[to] = at
        }
        if (cancelled()) return none

        // Lines: from each channel's lowest cell up its main feeders to the head, the main stem first,
        // and each other feeder a line of its own ending where it joins.
        class Traced(val cells: IntArray, val end: Int, val hole: Int)
        val traced = ArrayList<Traced>()
        val starts = ArrayDeque<Int>()
        for (k in 0 until popped) {
            val at = order[k]
            if (!channel[at]) continue
            val to = receiver[at]
            if (to < 0 || !channel[to]) starts += at
        }
        var steps = 0
        while (starts.isNotEmpty()) {
            val start = starts.removeFirst()
            val up = ArrayList<Int>()
            var at = start
            while (at >= 0) {
                up += at
                if ((++steps and 0xFFF) == 0 && cancelled()) return none
                val main = mainFeeder[at]
                // The other feeders start lines of their own, which end here.
                if (feeders[at] > 1) {
                    val i = at % w
                    val j = at / w
                    for (dj in -1..1) {
                        for (di in -1..1) {
                            val ii = i + di
                            val jj = j + dj
                            if (ii < 0 || jj < 0 || ii >= w || jj >= h) continue
                            val k = jj * w + ii
                            if (k != main && channel[k] && receiver[k] == at) starts += k
                        }
                    }
                }
                at = main
            }
            up.reverse()
            val to = receiver[start]
            val joins = to >= 0 && channel[to]
            val hole = if (to >= 0 && inHole(to)) dipOf[to] else -1
            traced += Traced(up.toIntArray(), if (joins || hole >= 0) to else -1, hole)
        }

        // Kept only in a groove: its own cells mostly deeper than the ring round them by [least].
        class Kept(val path: IntArray, val own: Int, val end: Int, val lengthM: Double, val points: List<Pair<Double, Double>>, val hole: Int, val inside: Boolean)
        val kept = ArrayList<Kept>()
        for (line in traced) {
            if (cancelled()) return none
            val groove = IntArray(line.cells.size) { k ->
                val at = line.cells[k]
                val mean = table.ringMean(at % w, at / w, GROOVE_IN, GROOVE_OUT, GROOVE_COVER)
                when {
                    mean == null -> 0
                    mean - raw[at] >= least -> 1
                    else -> -1
                }
            }
            // Its head starts where the groove does; one running out to the edge ends where it does.
            var first = 0
            while (first < groove.size && groove[first] < 0) first++
            var last = groove.size - 1
            if (line.end < 0) while (last >= first && groove[last] < 0) last--
            var yes = 0
            var no = 0
            for (k in first..last) {
                if (groove[k] > 0) yes++ else if (groove[k] < 0) no++
            }
            val own = last - first + 1
            if (own < MIN_CELLS || yes == 0 || yes < GROOVE_SHARE * (yes + no)) continue
            val path = ArrayList<Int>(own + 1)
            for (k in first..last) path += line.cells[k]
            if (last == line.cells.size - 1 && line.end >= 0) path += line.end

            var lengthM = 0.0
            for (k in 1 until path.size) {
                val dx = (path[k] % w - path[k - 1] % w) * grid.cellX
                val dy = (path[k] / w - path[k - 1] / w) * grid.cellY
                lengthM += hypot(dx, dy)
            }
            val xy = DoubleArray(path.size * 2)
            for (k in path.indices) {
                xy[2 * k] = (path[k] % w).toDouble()
                xy[2 * k + 1] = (path[k] / w).toDouble()
            }
            val simple = DepthContours.simplified(xy, SIMPLIFY_CELLS)
            val points = ArrayList<Pair<Double, Double>>(simple.size / 2)
            for (k in simple.indices step 2) points += grid.latLng(simple[k], simple[k + 1])
            val ends = last == line.cells.size - 1
            kept += Kept(path.toIntArray(), own, if (ends) line.end else -1, lengthM, points, if (ends) line.hole else -1,
                points.any { (lat, lng) -> within(lat, lng) })
        }
        if (cancelled()) return none

        // Strahler order over the lines kept (a gully too short or not in a groove doesn't count):
        // feeders are traced after the line they join, so taken last first, each one's order is known
        // before the line it joins needs it.
        val lineAt = HashMap<Int, Int>()
        for ((k, line) in kept.withIndex()) for (p in 0 until line.own) lineAt[line.path[p]] = k
        val joining = Array(kept.size) { ArrayList<Pair<Int, Int>>() }
        for ((k, line) in kept.withIndex()) {
            if (line.end < 0 || line.hole >= 0) continue
            val into = lineAt[line.end] ?: continue
            if (into == k) continue
            joining[into] += line.path.indexOf(line.end) to k
        }
        val strahler = IntArray(kept.size)
        for (k in kept.indices.reversed()) {
            var s = 1
            for ((_, from) in joining[k].sortedBy { it.first }) {
                val o = strahler[from]
                s = if (o == s) s + 1 else max(s, o)
            }
            strahler[k] = s
        }

        // The main channels first, then the longest; capped for the phone and the map.
        val out = ArrayList<Line>()
        var pointCount = 0
        for (k in kept.indices.sortedWith(compareByDescending<Int> { strahler[it] }.thenByDescending { kept[it].lengthM })) {
            if (out.size >= maxLines) break
            val line = kept[k]
            // Only the part asked for (the screen); lines beyond it still counted towards the orders.
            if (!line.inside) continue
            if (pointCount + line.points.size > maxPoints) continue
            out += Line(
                points = line.points,
                startDepthM = -z[line.path.first()],
                endDepthM = -z[line.path.last()],
                lengthM = line.lengthM,
                order = strahler[k],
                endsInHole = line.hole >= 0,
                holeM = if (line.hole >= 0) dipDepth[line.hole] else 0.0
            )
            pointCount += line.points.size
        }
        return Result(out, cell, n)
    }

    // ---------------------------------------------------------------- words

    /** "12 m deepening to 25 m", in [unit]. */
    fun depths(line: Line, unit: DepthUnit): String =
        "${number(line.startDepthM, unit)} ${unit.label} deepening to ${number(line.endDepthM, unit)} ${unit.label}"

    /** A name for the chartplotter: "Old channel 3 (12-25 m)". */
    fun name(number: Int, line: Line, unit: DepthUnit): String =
        "Old channel $number (${number(line.startDepthM, unit)}-${number(line.endDepthM, unit)} ${unit.label})"

    /** "Ends in a hole 3.2 m deep", or null. */
    fun holeText(line: Line, unit: DepthUnit): String? =
        if (!line.endsInHole) null else String.format(Locale.US, "Ends in a hole %.1f %s deep", line.holeM * unit.perMetre, unit.label)

    /** A depth: whole from 10 up, else to a tenth. */
    private fun number(metres: Double, unit: DepthUnit): String {
        val v = metres * unit.perMetre
        return if (v >= 10) Math.round(v).toString() else String.format(Locale.US, "%.1f", v)
    }

    // ---------------------------------------------------------------- pieces

    /** True for a cell on the grid's edge or beside one without a depth: where water leaves. */
    private fun atEdge(z: DoubleArray, w: Int, h: Int, i: Int, j: Int): Boolean {
        if (i == 0 || j == 0 || i == w - 1 || j == h - 1) return true
        for (dj in -1..1) {
            for (di in -1..1) {
                if (z[(j + dj) * w + i + di].isNaN()) return true
            }
        }
        return false
    }

    /** A binary min-heap of cells by level. */
    private class Heap(capacity: Int) {
        private val keys = DoubleArray(capacity)
        private val cells = IntArray(capacity)
        var size = 0
            private set

        fun push(key: Double, cell: Int) {
            var k = size++
            while (k > 0) {
                val parent = (k - 1) / 2
                if (keys[parent] <= key) break
                keys[k] = keys[parent]
                cells[k] = cells[parent]
                k = parent
            }
            keys[k] = key
            cells[k] = cell
        }

        fun pop(): Int {
            val top = cells[0]
            size--
            if (size > 0) {
                val key = keys[size]
                val cell = cells[size]
                var k = 0
                while (true) {
                    var child = 2 * k + 1
                    if (child >= size) break
                    if (child + 1 < size && keys[child + 1] < keys[child]) child++
                    if (keys[child] >= key) break
                    keys[k] = keys[child]
                    cells[k] = cells[child]
                    k = child
                }
                keys[k] = key
                cells[k] = cell
            }
            return top
        }
    }
}
