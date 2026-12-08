package au.opendepth.app.map

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.max
import kotlin.math.min

/**
 * The shapes of a chart made from a grid of depths: contour lines, and the
 * water between them as polygons with their holes and islands.
 *
 * Each grid cell is split into four triangles around its middle (the mean
 * of its corners), so the depth changes evenly inside each triangle. A
 * triangle cut at a depth gives one straight piece, and two triangles that
 * share a side agree on every point along it. So a band's outline is made
 * of only its two depths' lines and the edge of the depths (the grid's
 * border, or cells with no depth): its rings come out closed, outlines
 * anticlockwise and holes clockwise, and the contour lines are the very
 * same pieces, so lines and colour edges match point for point. (The live
 * contour lines, [DepthContours.trace], are lines only; a chart needs the
 * areas too, which marching squares on whole cells cannot close.)
 *
 * Coordinates are grid x (column) and y (row, down). A point is known by a
 * number: a grid corner or cell middle, or where a triangle side is cut at
 * a level, so the same point found from two triangles is the same number.
 *
 * Pure Kotlin on plain arrays, unit-tested on the JVM.
 */
object ChartGeometry {

    /** One contour line at levels[[level]]: x, y pairs. A closed one does not repeat its first point. */
    class Chain(val level: Int, val xy: DoubleArray, val closed: Boolean, val start: Long, val end: Long) {
        val points: Int get() = xy.size / 2
    }

    /** An outline (anticlockwise on the map) and its holes, as x, y pairs without the closing point. */
    class Polygon(val outer: DoubleArray, val holes: List<DoubleArray>)

    /**
     * The grid the shapes are cut from. [values] are heights ([cols] to a
     * row, north row first, NaN where there are none: depths below the
     * surface are negative), [levels] the heights cut at, lowest (deepest)
     * first. A value exactly on a level is nudged up a hair, so no corner
     * sits on a line.
     */
    class Surface(values: FloatArray, val cols: Int, val rows: Int, val levels: DoubleArray) {
        val values: FloatArray = values.copyOf()
        val vertexCount = cols * rows
        private val cellCols = cols - 1
        val centres: FloatArray
        val valid: BooleanArray
        val pointCount: Long

        init {
            require(cols >= 2 && rows >= 2) { "a chart needs at least two cells each way" }
            require(values.size == cols * rows) { "values do not fill the grid" }
            for (i in 1 until levels.size) require(levels[i] > levels[i - 1]) { "levels must go up" }
            for (i in this.values.indices) this.values[i] = nudge(this.values[i])
            val cells = (cols - 1) * (rows - 1)
            centres = FloatArray(cells)
            valid = BooleanArray(cells)
            for (r in 0 until rows - 1) {
                for (c in 0 until cols - 1) {
                    val i = r * cols + c
                    val a = this.values[i]
                    val b = this.values[i + 1]
                    val d = this.values[i + cols]
                    val e = this.values[i + cols + 1]
                    val cell = r * cellCols + c
                    if (a.isNaN() || b.isNaN() || d.isNaN() || e.isNaN()) {
                        centres[cell] = Float.NaN
                    } else {
                        valid[cell] = true
                        centres[cell] = nudge(((a.toDouble() + b + d + e) / 4).toFloat())
                    }
                }
            }
            pointCount = vertexCount.toLong() + cells
        }

        private fun nudge(v: Float): Float {
            if (v.isNaN() || levels.isEmpty()) return v
            var f = v
            while (java.util.Arrays.binarySearch(levels, f.toDouble()) >= 0) f = Math.nextUp(f)
            return f
        }

        fun cellValid(r: Int, c: Int): Boolean = r in 0 until rows - 1 && c in 0 until cols - 1 && valid[r * cellCols + c]

        fun value(p: Int): Double = if (p < vertexCount) values[p].toDouble() else centres[p - vertexCount].toDouble()

        fun x(p: Int): Double = if (p < vertexCount) (p % cols).toDouble() else ((p - vertexCount) % cellCols) + 0.5

        fun y(p: Int): Double = if (p < vertexCount) (p / cols).toDouble() else ((p - vertexCount) / cellCols) + 0.5

        fun centreOf(r: Int, c: Int): Int = vertexCount + r * cellCols + c

        /** The number of the point where the side from grid point [a] to [b] is cut at level [k]. */
        fun cutId(a: Int, b: Int, k: Int): Long {
            val side = if (a < b) a * pointCount + b else b * pointCount + a
            return side * levels.size + k
        }

        /** Grid points are numbered below zero, so they never meet a cut's number. */
        fun vertexId(p: Int): Long = -(p.toLong() + 1)

        fun pointX(id: Long): Double = point(id, true)

        fun pointY(id: Long): Double = point(id, false)

        private fun point(id: Long, wantX: Boolean): Double {
            if (id < 0) {
                val p = (-id - 1).toInt()
                return if (wantX) x(p) else y(p)
            }
            val k = (id % levels.size).toInt()
            val side = id / levels.size
            val a = (side / pointCount).toInt()
            val b = (side % pointCount).toInt()
            val va = value(a)
            val t = (levels[k] - va) / (value(b) - va)
            return if (wantX) x(a) + t * (x(b) - x(a)) else y(a) + t * (y(b) - y(a))
        }
    }

    /** Where every level cuts the grid, and the sides along the edge of the depths. */
    class Traced(val surface: Surface, val chains: List<List<Chain>>, val openSides: IntArray)

    /**
     * Cuts [surface] at all its levels and joins the pieces into lines.
     * Closed lines around deeper water smaller than [minDipCells] cells are
     * left out, with anything inside them; ones around shallower water
     * (shoals, bommies) are always kept. [check] is called now and then: it
     * throws to stop. [progress] gets 0 to 1.
     */
    fun trace(
        surface: Surface,
        minDipCells: Double = 1.0,
        check: () -> Unit = {},
        progress: (Double) -> Unit = {}
    ): Traced {
        val s = surface
        val n = s.levels.size
        val segments = Array(n) { LongList() }
        val open = IntList()
        val tri = IntArray(4)
        for (r in 0 until s.rows - 1) {
            if (r % 32 == 0) {
                check()
                progress(r.toDouble() / (s.rows - 1) * 0.7)
            }
            for (c in 0 until s.cols - 1) {
                if (!s.cellValid(r, c)) continue
                val tl = r * s.cols + c
                tri[0] = tl
                tri[1] = tl + 1
                tri[2] = tl + 1 + s.cols
                tri[3] = tl + s.cols
                val centre = s.centreOf(r, c)
                for (i in 0 until 4) {
                    val a = tri[i]
                    val b = tri[(i + 1) % 4]
                    // (a, middle, b) is anticlockwise on the map (x right, y up).
                    if (n > 0) cutTriangle(s, a, centre, b, segments)
                    // Its grid side runs b -> a with the triangle on its left: open where no cell is across it.
                    val across = when (i) {
                        0 -> s.cellValid(r - 1, c)
                        1 -> s.cellValid(r, c + 1)
                        2 -> s.cellValid(r + 1, c)
                        else -> s.cellValid(r, c - 1)
                    }
                    if (!across) open.add(b, a)
                }
            }
        }
        val chains = ArrayList<List<Chain>>(n)
        for (k in 0 until n) {
            check()
            progress(0.7 + 0.3 * k / max(1, n))
            chains += join(s, k, segments[k])
            segments[k] = LongList()
        }
        return Traced(s, dropDips(chains, minDipCells), open.toArray())
    }

    /**
     * The pieces of triangle (p0, p1, p2), anticlockwise, at each level
     * that crosses it, each with the deeper side on its left.
     */
    private fun cutTriangle(s: Surface, p0: Int, p1: Int, p2: Int, segments: Array<LongList>) {
        val v0 = s.value(p0)
        val v1 = s.value(p1)
        val v2 = s.value(p2)
        val lo = min(v0, min(v1, v2))
        val hi = max(v0, max(v1, v2))
        val levels = s.levels
        // Levels with lo < L <= hi: some corners below, some at or above.
        var k = firstAbove(levels, lo)
        while (k < levels.size && levels[k] <= hi) {
            val level = levels[k]
            val a0 = v0 >= level
            val a1 = v1 >= level
            val a2 = v2 >= level
            // The corner on its own side of the level.
            val odd = if (a0 == a1) 2 else if (a0 == a2) 1 else 0
            val pi = if (odd == 0) p0 else if (odd == 1) p1 else p2
            val pPrev = if (odd == 0) p2 else if (odd == 1) p0 else p1
            val pNext = if (odd == 0) p1 else if (odd == 1) p2 else p0
            val oddAbove = if (odd == 0) a0 else if (odd == 1) a1 else a2
            val cPrev = s.cutId(pPrev, pi, k)
            val cNext = s.cutId(pi, pNext, k)
            // Round the corner anticlockwise, the cut runs next -> prev with the corner on its left.
            if (oddAbove) segments[k].add(cPrev, cNext) else segments[k].add(cNext, cPrev)
            k++
        }
    }

    /** The first index whose level is above [v]. */
    private fun firstAbove(levels: DoubleArray, v: Double): Int {
        var lo = 0
        var hi = levels.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (levels[mid] > v) hi = mid else lo = mid + 1
        }
        return lo
    }

    /** Joins one level's pieces head to tail: lines that end at the edge of the depths first, then closed ones. */
    private fun join(s: Surface, k: Int, segs: LongList): List<Chain> {
        val count = segs.size / 2
        if (count == 0) return emptyList()
        val byStart = LongIntMap(count)
        val byEnd = LongIntMap(count)
        for (i in 0 until count) {
            byStart.put(segs[2 * i], i)
            byEnd.put(segs[2 * i + 1], i)
        }
        val used = BooleanArray(count)
        val out = ArrayList<Chain>()
        val ids = LongList()
        fun follow(first: Int, closed: Boolean) {
            ids.clear()
            ids.add(segs[2 * first])
            var cur = first
            while (true) {
                used[cur] = true
                val to = segs[2 * cur + 1]
                val next = byStart.get(to)
                if (next < 0 || used[next]) {
                    // A closed line comes back to where it began: that point is not repeated.
                    if (!(closed && to == ids[0])) ids.add(to)
                    break
                }
                ids.add(to)
                cur = next
            }
            val xy = DoubleArray(ids.size * 2)
            for (i in 0 until ids.size) {
                xy[2 * i] = s.pointX(ids[i])
                xy[2 * i + 1] = s.pointY(ids[i])
            }
            if (closed && ids.size < 3) return
            out += Chain(k, xy, closed, ids[0], ids[ids.size - 1])
        }
        for (i in 0 until count) if (!used[i] && byEnd.get(segs[2 * i]) < 0) follow(i, closed = false)
        for (i in 0 until count) if (!used[i]) follow(i, closed = true)
        return out
    }

    /** Leaves out small closed lines round deeper water, and every line inside one. */
    private fun dropDips(chains: List<List<Chain>>, minDipCells: Double): List<List<Chain>> {
        if (!(minDipCells > 0)) return chains
        val dropped = ArrayList<Chain>()
        for (level in chains) for (chain in level) {
            // The deeper side is on the left: anticlockwise round deeper water.
            if (chain.closed && areaUp(chain.xy) in 0.0..minDipCells) dropped += chain
        }
        if (dropped.isEmpty()) return chains
        val droppedSet = HashSet(dropped)
        val boxes = dropped.map { bbox(it.xy) }
        return chains.map { level ->
            level.filter { chain ->
                if (chain in droppedSet) return@filter false
                if (!chain.closed) return@filter true
                val x = chain.xy[0]
                val y = chain.xy[1]
                dropped.indices.none { i ->
                    val b = boxes[i]
                    x >= b[0] && x <= b[2] && y >= b[1] && y <= b[3] && inside(dropped[i].xy, x, y)
                }
            }
        }
    }

    // ---------------------------------------------------------------- simplifying

    /**
     * [traced]'s lines with points closer than [tolerance] cells to the
     * line through their neighbours left out (Douglas-Peucker). A line's
     * ends stay put, so the bands either side of it, built from the same
     * simplified line, still meet it exactly. Small closed lines are kept
     * as they are.
     */
    fun simplified(traced: Traced, tolerance: Double): Traced {
        if (!(tolerance > 0)) return traced
        val chains = traced.chains.map { level ->
            level.mapNotNull { chain ->
                if (chain.closed) {
                    if (chain.points <= SMALL_RING) return@mapNotNull chain
                    // Split at the first point and the one farthest from it, both kept.
                    val n = chain.points
                    var far = 0
                    var best = -1.0
                    for (i in 1 until n) {
                        val dx = chain.xy[2 * i] - chain.xy[0]
                        val dy = chain.xy[2 * i + 1] - chain.xy[1]
                        val d = dx * dx + dy * dy
                        if (d > best) {
                            best = d
                            far = i
                        }
                    }
                    val keep = BooleanArray(n + 1)
                    val ring = DoubleArray((n + 1) * 2)
                    System.arraycopy(chain.xy, 0, ring, 0, n * 2)
                    ring[2 * n] = chain.xy[0]
                    ring[2 * n + 1] = chain.xy[1]
                    keep[0] = true
                    keep[far] = true
                    keep[n] = true
                    douglasPeucker(ring, 0, far, tolerance, keep)
                    douglasPeucker(ring, far, n, tolerance, keep)
                    val kept = (0 until n).count { keep[it] }
                    if (kept < 3) return@mapNotNull chain
                    val out = DoubleArray(kept * 2)
                    var j = 0
                    for (i in 0 until n) if (keep[i]) {
                        out[j++] = ring[2 * i]
                        out[j++] = ring[2 * i + 1]
                    }
                    Chain(chain.level, out, true, chain.start, chain.end)
                } else {
                    val n = chain.points
                    if (n <= 2) return@mapNotNull chain
                    val keep = BooleanArray(n)
                    keep[0] = true
                    keep[n - 1] = true
                    douglasPeucker(chain.xy, 0, n - 1, tolerance, keep)
                    val kept = keep.count { it }
                    val out = DoubleArray(kept * 2)
                    var j = 0
                    for (i in 0 until n) if (keep[i]) {
                        out[j++] = chain.xy[2 * i]
                        out[j++] = chain.xy[2 * i + 1]
                    }
                    Chain(chain.level, out, false, chain.start, chain.end)
                }
            }
        }
        return Traced(traced.surface, chains, traced.openSides)
    }

    /** Closed lines of this many points or fewer are not simplified: a small shoal keeps its shape. */
    private const val SMALL_RING = 12

    private fun douglasPeucker(p: DoubleArray, first: Int, last: Int, tolerance: Double, keep: BooleanArray) {
        val stack = IntList()
        stack.add(first, last)
        val tol2 = tolerance * tolerance
        while (stack.size > 0) {
            val b = stack.pop()
            val a = stack.pop()
            if (b <= a + 1) continue
            val ax = p[2 * a]
            val ay = p[2 * a + 1]
            val dx = p[2 * b] - ax
            val dy = p[2 * b + 1] - ay
            val l2 = dx * dx + dy * dy
            var best = -1.0
            var index = a
            for (i in a + 1 until b) {
                val px = p[2 * i] - ax
                val py = p[2 * i + 1] - ay
                val d2 = if (l2 == 0.0) px * px + py * py else (px * dy - py * dx).let { it * it / l2 }
                if (d2 > best) {
                    best = d2
                    index = i
                }
            }
            if (best > tol2) {
                keep[index] = true
                stack.add(a, index)
                stack.add(index, b)
            }
        }
    }

    // ---------------------------------------------------------------- bands

    /**
     * The water between levels [edges] (indices into the surface's levels,
     * deepest first), as polygons: band 0 is deeper than the first edge,
     * band i between edges i - 1 and i, the last one above the last edge.
     */
    fun bands(traced: Traced, edges: IntArray, check: () -> Unit = {}): List<List<Polygon>> {
        val s = traced.surface
        for (i in 1 until edges.size) require(edges[i] > edges[i - 1]) { "edges must go up" }
        val count = edges.size + 1
        val pieces = Array(count) { Pieces() }
        val rings = Array(count) { ArrayList<DoubleArray>() }
        edges.forEachIndexed { j, k ->
            for (chain in traced.chains[k]) {
                // The deeper side, band j, is on a line's left; band j + 1 has it the other way round.
                if (chain.closed) {
                    rings[j] += chain.xy
                    rings[j + 1] += reversed(chain.xy)
                } else {
                    pieces[j].add(chain.start, chain.end, chain.xy)
                    pieces[j + 1].add(chain.end, chain.start, reversed(chain.xy))
                }
            }
        }
        // The edge of the depths, cut where it crosses an edge level.
        val edgeLevels = DoubleArray(edges.size) { s.levels[edges[it]] }
        val open = traced.openSides
        var i = 0
        while (i < open.size) {
            if (i % 4096 == 0) check()
            val a = open[i]
            val b = open[i + 1]
            i += 2
            val va = s.value(a)
            val vb = s.value(b)
            // The band at a: how many edge levels it is at or above.
            var band = firstAbove(edgeLevels, va)
            var fromId = s.vertexId(a)
            if (va < vb) {
                // Going up: edges with va < L <= vb, lowest first.
                var e = band
                while (e < edgeLevels.size && edgeLevels[e] <= vb) {
                    val cut = s.cutId(a, b, edges[e])
                    pieces[band].addStraight(s, fromId, cut)
                    fromId = cut
                    band++
                    e++
                }
            } else if (vb < va) {
                // Going down: edges with vb < L <= va, highest first.
                val lowest = firstAbove(edgeLevels, vb)
                var e = band - 1
                while (e >= lowest) {
                    val cut = s.cutId(a, b, edges[e])
                    pieces[band].addStraight(s, fromId, cut)
                    fromId = cut
                    band--
                    e--
                }
            }
            pieces[band].addStraight(s, fromId, s.vertexId(b))
        }
        return (0 until count).map { j ->
            check()
            rings[j] += pieces[j].rings()
            polygons(rings[j])
        }
    }

    /** One band's outline in pieces, each from one point number to another, joined into rings. */
    private class Pieces {
        val starts = LongList()
        val ends = LongList()
        val xys = ArrayList<DoubleArray>()

        fun add(start: Long, end: Long, xy: DoubleArray) {
            starts.add(start)
            ends.add(end)
            xys += xy
        }

        fun addStraight(s: Surface, from: Long, to: Long) {
            add(from, to, doubleArrayOf(s.pointX(from), s.pointY(from), s.pointX(to), s.pointY(to)))
        }

        fun rings(): List<DoubleArray> {
            val n = starts.size
            if (n == 0) return emptyList()
            // Several pieces can start at one grid point, where two cells with no depths meet corner to corner.
            val first = LongIntMap(n)
            val nextSame = IntArray(n) { -1 }
            for (i in n - 1 downTo 0) {
                val before = first.get(starts[i])
                if (before >= 0) nextSame[i] = before
                first.put(starts[i], i)
            }
            val used = BooleanArray(n)
            val out = ArrayList<DoubleArray>()
            val ring = DoubleList()
            val candidates = ArrayList<Int>(2)
            for (seed in 0 until n) {
                if (used[seed]) continue
                ring.clear()
                val startId = starts[seed]
                var cur = seed
                var closed = false
                while (true) {
                    used[cur] = true
                    val xy = xys[cur]
                    // Each piece starts where the last ended: that point is not repeated.
                    val from = if (ring.size == 0) 0 else 2
                    for (p in from until xy.size step 2) ring.add(xy[p], xy[p + 1])
                    val end = ends[cur]
                    if (end == startId) {
                        closed = true
                        break
                    }
                    candidates.clear()
                    var candidate = first.get(end)
                    while (candidate >= 0) {
                        if (!used[candidate]) candidates += candidate
                        candidate = nextSame[candidate]
                    }
                    val chosen = when (candidates.size) {
                        0 -> -1
                        1 -> candidates[0]
                        else -> candidates.minByOrNull { turnTo(ring, xys[it]) } ?: -1
                    }
                    if (chosen < 0) break
                    cur = chosen
                }
                if (closed && ring.size >= 8) {
                    // The last point is the first again.
                    out += ring.toArray(ring.size - 2)
                }
            }
            return out
        }

        /**
         * How far clockwise the way back along the ring has to turn to meet
         * the piece [xy] going on: the least keeps the band on the left as
         * one ring, rather than crossing to another touching it at a corner.
         */
        private fun turnTo(ring: DoubleList, xy: DoubleArray): Double {
            val n = ring.size
            val px = ring[n - 4]
            val py = ring[n - 3]
            val cx = ring[n - 2]
            val cy = ring[n - 1]
            // With y up.
            val back = atan2(-(py - cy), px - cx)
            val on = atan2(-(xy[3] - xy[1]), xy[2] - xy[0])
            var turn = back - on
            while (turn <= 0) turn += 2 * PI
            while (turn > 2 * PI) turn -= 2 * PI
            return turn
        }
    }

    /**
     * Rings to polygons: anticlockwise ones (on the map) are outlines,
     * clockwise ones holes, each in the smallest outline round it. A hole
     * in no outline is left out.
     */
    fun polygons(rings: List<DoubleArray>): List<Polygon> {
        class Outer(val xy: DoubleArray, val area: Double, val box: DoubleArray) {
            val holes = ArrayList<DoubleArray>()
        }
        val outers = ArrayList<Outer>()
        val holes = ArrayList<DoubleArray>()
        for (raw in rings) {
            val ring = withoutStraightPoints(raw)
            if (ring.size < 6) continue
            val area = areaUp(ring)
            if (area > 0) outers += Outer(ring, area, bbox(ring)) else if (area < 0) holes += ring
        }
        outers.sortBy { it.area }
        for (hole in holes) {
            // A point inside the hole near its first side: never on another ring, as rings do not cross.
            val x = (hole[0] + hole[2]) / 2
            val y = (hole[1] + hole[3]) / 2
            val holeBox = bbox(hole)
            val parent = outers.firstOrNull { o ->
                o.box[0] <= holeBox[0] && o.box[1] <= holeBox[1] && o.box[2] >= holeBox[2] && o.box[3] >= holeBox[3] &&
                    inside(o.xy, x, y)
            }
            parent?.holes?.add(hole)
        }
        return outers.map { Polygon(it.xy, it.holes) }
    }

    /** Leaves out points on a straight run (the grid's edge is a row of them). */
    private fun withoutStraightPoints(xy: DoubleArray): DoubleArray {
        val n = xy.size / 2
        if (n < 4) return xy
        val keep = BooleanArray(n) { true }
        var kept = n
        for (i in 0 until n) {
            val a = (i + n - 1) % n
            val b = (i + 1) % n
            val ax = xy[2 * i] - xy[2 * a]
            val ay = xy[2 * i + 1] - xy[2 * a + 1]
            val bx = xy[2 * b] - xy[2 * i]
            val by = xy[2 * b + 1] - xy[2 * i + 1]
            val cross = ax * by - ay * bx
            val same = (ax == 0.0 && ay == 0.0) || (bx == 0.0 && by == 0.0)
            if (same || (abs(cross) < 1e-12 && ax * bx + ay * by > 0)) {
                keep[i] = false
                kept--
            }
        }
        if (kept == n || kept < 3) return xy
        val out = DoubleArray(kept * 2)
        var j = 0
        for (i in 0 until n) if (keep[i]) {
            out[j++] = xy[2 * i]
            out[j++] = xy[2 * i + 1]
        }
        return out
    }

    // ---------------------------------------------------------------- sums

    /** The area of a ring in cells, above zero when it runs anticlockwise on the map (y up). */
    fun areaUp(xy: DoubleArray): Double {
        val n = xy.size / 2
        var sum = 0.0
        for (i in 0 until n) {
            val j = (i + 1) % n
            sum += xy[2 * i] * xy[2 * j + 1] - xy[2 * j] * xy[2 * i + 1]
        }
        // y runs down the grid, so the usual sum comes out the other way round.
        return -sum / 2
    }

    fun inside(xy: DoubleArray, x: Double, y: Double): Boolean {
        var inside = false
        val n = xy.size / 2
        var j = n - 1
        for (i in 0 until n) {
            val xi = xy[2 * i]
            val yi = xy[2 * i + 1]
            val xj = xy[2 * j]
            val yj = xy[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            j = i
        }
        return inside
    }

    private fun bbox(xy: DoubleArray): DoubleArray {
        var x0 = Double.POSITIVE_INFINITY
        var y0 = Double.POSITIVE_INFINITY
        var x1 = Double.NEGATIVE_INFINITY
        var y1 = Double.NEGATIVE_INFINITY
        for (i in xy.indices step 2) {
            x0 = min(x0, xy[i])
            x1 = max(x1, xy[i])
            y0 = min(y0, xy[i + 1])
            y1 = max(y1, xy[i + 1])
        }
        return doubleArrayOf(x0, y0, x1, y1)
    }

    fun reversed(xy: DoubleArray): DoubleArray {
        val n = xy.size / 2
        val out = DoubleArray(xy.size)
        for (i in 0 until n) {
            out[2 * i] = xy[2 * (n - 1 - i)]
            out[2 * i + 1] = xy[2 * (n - 1 - i) + 1]
        }
        return out
    }

    // ---------------------------------------------------------------- growing arrays

    internal class LongList {
        private var items = LongArray(64)
        var size = 0
            private set

        fun add(v: Long) {
            if (size == items.size) items = items.copyOf(items.size * 2)
            items[size++] = v
        }

        fun add(a: Long, b: Long) {
            add(a)
            add(b)
        }

        operator fun get(i: Int): Long = items[i]

        fun clear() {
            size = 0
        }
    }

    internal class IntList {
        private var items = IntArray(64)
        var size = 0
            private set

        fun add(a: Int, b: Int) {
            if (size + 2 > items.size) items = items.copyOf(items.size * 2)
            items[size++] = a
            items[size++] = b
        }

        fun pop(): Int = items[--size]

        fun toArray(): IntArray = items.copyOf(size)
    }

    internal class DoubleList {
        private var items = DoubleArray(64)
        var size = 0
            private set

        fun add(x: Double, y: Double) {
            if (size + 2 > items.size) items = items.copyOf(items.size * 2)
            items[size++] = x
            items[size++] = y
        }

        operator fun get(i: Int): Double = items[i]

        fun clear() {
            size = 0
        }

        fun toArray(length: Int = size): DoubleArray = items.copyOf(length)
    }

    /** Point numbers to piece indices without a box for each: open addressing, keys never [EMPTY]. */
    internal class LongIntMap(expected: Int) {
        private val capacity: Int
        private val keys: LongArray
        private val values: IntArray

        init {
            var c = 16
            while (c < expected * 2) c = c shl 1
            capacity = c
            keys = LongArray(c) { EMPTY }
            values = IntArray(c)
        }

        private fun slot(key: Long): Int {
            var h = key * -0x61c8864680b583ebL
            h = h xor (h ushr 29)
            return (h.toInt() and (capacity - 1))
        }

        fun put(key: Long, value: Int) {
            var i = slot(key)
            while (keys[i] != EMPTY && keys[i] != key) i = (i + 1) and (capacity - 1)
            keys[i] = key
            values[i] = value
        }

        /** The value for [key], or -1. */
        fun get(key: Long): Int {
            var i = slot(key)
            while (true) {
                val k = keys[i]
                if (k == EMPTY) return -1
                if (k == key) return values[i]
                i = (i + 1) and (capacity - 1)
            }
        }

        private companion object {
            const val EMPTY = Long.MIN_VALUE
        }
    }
}
