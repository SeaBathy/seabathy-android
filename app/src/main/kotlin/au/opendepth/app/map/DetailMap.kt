package au.opendepth.app.map

import au.opendepth.app.ui.InfoCard
import com.seabathy.bathypicker.core.Json
import com.seabathy.bathypicker.core.Surveys
import com.seabathy.bathypicker.core.World
import java.util.Locale
import kotlin.math.abs

/**
 * The detail map: where the depths High detail builds from are sharp, from the same lists it
 * plans with (the AusSeabed survey catalogue with the app's extras, and AusSeabed's own list of
 * depth models and surveys), coloured by how fine each is, so a box can be drawn where the detail
 * is. Outside Australia: dashed outlines of where High detail looks for each overseas source, with
 * what it gives there in a few words.
 *
 * The lists give each survey's data cells (rectangles), or only its box, so the map shows where a
 * survey lies, not every metre of it: the line under a drawn box
 * ([au.opendepth.app.storage.HighDetailDepths.estimate]) stays the authority on what a box gets.
 *
 * Every place in Australian waters is drawn once, in the colour of the finest source there: the
 * depth models are laid out under the surveys, each set cut so no two of its pieces overlap (see
 * [partition]), which keeps the see-through colours even. No Android here, so it is unit tested.
 */
object DetailMap {

    /** A depth model (one grid over its whole box) or a survey (data where its cells are). */
    enum class Kind { MODEL, SURVEY }

    /** One source as listed: its name, year (null when not known), detail in metres and where it lies (west, south, east, north each). */
    class Patch(val name: String, val year: Int?, val resM: Double, val rects: List<DoubleArray>, val kind: Kind) {
        val tier: Int get() = tierOf(resM)
    }

    /** A place High detail looks in outside Australia: the source, the place, what it gives there and its box. */
    class Region(val source: String, val place: String, val label: String, val resM: Double, val box: DoubleArray)

    /** The upper end of each detail tier, metres: under 2, 2 to 5, 5 to 15, 15 to 50, 50 to 150, then coarser. */
    private val TIER_LIMITS = doubleArrayOf(2.0, 5.0, 15.0, 50.0, 150.0)
    const val TIERS = 6

    /** Each tier's colour, finest first: bright green, teal, sky blue, blue, indigo, then slate for the coarse national model. */
    val TIER_COLOURS = listOf("#4ADE80", "#14B8A6", "#38BDF8", "#2563EB", "#6366F1", "#64748B")
    val TIER_LABELS = listOf("under 2 m", "2-5 m", "5-15 m", "15-50 m", "50-150 m", "coarser")

    /** The tier of a source [resM] metres apart: 1.99 is the finest (0), 2.0 the next, 150 and coarser the last. */
    fun tierOf(resM: Double): Int {
        var t = 0
        while (t < TIER_LIMITS.size && resM >= TIER_LIMITS[t]) t++
        return t
    }

    /** The tiers given an outline (the finest two), so their edges show where the colours have faded. */
    val OUTLINED_TIERS = setOf(0, 1)

    /** The zoom the colours have faded out by, so they never hide the depth colours close in. */
    const val FADE_END_ZOOM = 13.0

    /**
     * A survey listed by its box alone that is bigger than this (square degrees, about 150 km
     * each way) is mostly a ship's lines across open water: its box can't show where its detail
     * is, so it is left off (the line under a drawn box still counts it).
     */
    const val LOOSE_MAX_DEG2 = 2.0

    /** Web mercator's limit: a box reaching the poles is cut here. */
    private const val MAX_LAT = 85.0

    const val CREDIT = "Detail map: © Commonwealth of Australia (Geoscience Australia), AusSeabed, CC BY 4.0, " +
        "with IMAS marine park mosaics (Flukes & Monk 2026), CC BY 4.0, " +
        "and © State of Western Australia (Department of Transport), CC BY 4.0"

    const val CARD_NOTE = "The detail map shows where a survey or depth model lies, not every metre of it. " +
        "The line under a drawn High detail box says exactly what that box gets."
    const val REGION_NOTE = "An outline of where High detail looks for these depths, not where they are. " +
        "The line under a drawn box says what it gets."

    /** What each overseas source gives, in a few words, and its usual detail in metres. */
    private val REGION_TEXT = mapOf(
        World.NOAA to ("USA coasts: about 3 m where NOAA has a DEM" to 3.0),
        World.NONNA to ("Canada: surveyed harbours, 10 m" to 10.0),
        World.EMODNET to ("Europe: about 115 m" to 115.0),
        World.LINZ to ("New Zealand: lidar coasts to about 25 m deep, 1 m" to 1.0),
        World.DEP to ("Pacific: reef shallows, 10 m estimate" to 10.0)
    )

    /** The places outside Australia High detail looks in, each with its words ([World.regions]). */
    fun regions(): List<Region> = World.regions().mapNotNull { r ->
        val (label, res) = REGION_TEXT[r.source] ?: return@mapNotNull null
        val box = normalise(doubleArrayOf(r.west, r.south, r.east, r.north)).singleOrNull() ?: return@mapNotNull null
        Region(r.source, r.place, label, res, box)
    }

    // Reading the lists ------------------------------------------------------------------------

    /** The sources in the lists' texts: AusSeabed's list, and the survey catalogue with the app's extras. */
    fun patches(ausseabedJson: String?, surveysJson: String?, extraJson: String?): List<Patch> =
        patches(
            Surveys.merge(surveysJson?.let { Surveys.parse(it, "bundled") }, extraJson?.let { Surveys.parse(it, "bundled extras") }),
            ausseabedJson
        )

    /** The sources in [surveys] (as the planner reads them) and AusSeabed's list. Entries that can't be read are left out. */
    fun patches(surveys: Surveys?, ausseabedJson: String?): List<Patch> {
        val out = ArrayList<Patch>()
        if (ausseabedJson != null) out += ausSeabed(ausseabedJson)
        surveys?.list?.forEach { s -> catalogued(s)?.let { out += it } }
        return out
    }

    private fun ausSeabed(json: String): List<Patch> {
        val root = runCatching { Json.parse(json) }.getOrNull() as? Map<*, *> ?: return emptyList()
        val out = ArrayList<Patch>()
        for ((key, kind) in listOf("models" to Kind.MODEL, "surveys" to Kind.SURVEY)) {
            for (entry in root[key] as? List<*> ?: continue) {
                val e = entry as? Map<*, *> ?: continue
                val name = (e["name"] as? String)?.trim()?.takeIf { it.isNotEmpty() } ?: continue
                val res = (e["res"] as? Number)?.toDouble()?.takeIf { it.isFinite() && it > 0 && it <= 10_000 } ?: continue
                val bbox = box(e["bbox"]) ?: continue
                // A model is one grid over its box; a survey has data where its cells are.
                val cells = if (kind == Kind.SURVEY) (e["cells"] as? List<*>).orEmpty().mapNotNull(::box) else emptyList()
                // Cells that are only its box say no more than the box.
                val loose = cells.all { it.contentEquals(bbox) }
                if (kind == Kind.SURVEY && loose && area(bbox) > LOOSE_MAX_DEG2) continue
                val rects = cells.ifEmpty { listOf(bbox) }.flatMap(::normalise)
                if (rects.isEmpty()) continue
                out += Patch(name.take(120), year(e["year"]), res, rects, kind)
            }
        }
        return out
    }

    /** A catalogue survey, or null when the planner leaves it off by default or it can't be placed. */
    private fun catalogued(s: Surveys.Survey): Patch? {
        if (s.defaultOff) return null
        val files = s.files ?: return null
        val rects = files.flatMap { f -> f.cells.orEmpty() }
        // Cells that are only each file's box say nothing about where the data is.
        val loose = files.all { f -> f.cells != null && f.cells.size == 1 && f.cells[0].contentEquals(f.bbox) }
        if (loose && rects.sumOf(::area) > LOOSE_MAX_DEG2) return null
        val shown = rects.flatMap(::normalise)
        if (shown.isEmpty() || !(s.resM > 0)) return null
        return Patch((s.name ?: return null).take(120), s.year, s.resM, shown, Kind.SURVEY)
    }

    private fun box(o: Any?): DoubleArray? {
        val l = o as? List<*> ?: return null
        if (l.size != 4) return null
        val v = DoubleArray(4)
        for (i in 0 until 4) v[i] = (l[i] as? Number)?.toDouble()?.takeIf { it.isFinite() } ?: return null
        return v
    }

    private fun year(o: Any?): Int? = (o as? Number)?.toDouble()?.takeIf { it >= 1 && it == Math.rint(it) }?.toInt()

    private fun area(r: DoubleArray): Double = (r[2] - r[0]) * (r[3] - r[1])

    /**
     * [r] (west, south, east, north) as boxes that don't cross the antimeridian: one crossing it
     * (west > east, or east past 180) is split in two at it. Null-sized, out-of-range or
     * unreadable boxes give none. Latitudes are cut at web mercator's limit.
     */
    internal fun normalise(r: DoubleArray): List<DoubleArray> {
        if (r.size != 4 || r.any { !it.isFinite() }) return emptyList()
        val w = r[0]
        var e = r[2]
        if (r[1] < -90 || r[3] > 90 || r[1] >= r[3]) return emptyList()
        val s = r[1].coerceAtLeast(-MAX_LAT)
        val n = r[3].coerceAtMost(MAX_LAT)
        if (s >= n || w < -180 || w > 180) return emptyList()
        if (e > 180) e -= 360
        if (e < -180 || e > 180) return emptyList()
        return when {
            w < e -> listOf(doubleArrayOf(w, s, e, n))
            w > e -> listOfNotNull(doubleArrayOf(w, s, 180.0, n).takeIf { w < 180 }, doubleArrayOf(-180.0, s, e, n).takeIf { e > -180 })
            else -> emptyList()
        }
    }

    // Australian waters --------------------------------------------------------------------------

    /**
     * One side of a piece: a fixed longitude ([edge] -1), or an edge of the waters' outline
     * ([edge], from its point [edge] to the next), whose longitude changes with latitude.
     */
    data class Side(val edge: Int, val lon: Double)

    class Span(val l: Side, val r: Side)

    /** Australian waters as High detail takes them ([World.inAustralia]): inside the outline, or an island box. */
    class Waters(private val pts: Array<DoubleArray>, private val islands: List<DoubleArray>) {

        fun x(side: Side, y: Double): Double {
            if (side.edge < 0) return side.lon
            val a = pts[side.edge]
            val b = pts[(side.edge + 1) % pts.size]
            return a[0] + (y - a[1]) * (b[0] - a[0]) / (b[1] - a[1])
        }

        fun contains(lng: Double, lat: Double): Boolean {
            var inside = false
            var j = pts.size - 1
            for (i in pts.indices) {
                val xi = pts[i][0]
                val yi = pts[i][1]
                val xj = pts[j][0]
                val yj = pts[j][1]
                if ((yi > lat) != (yj > lat) && lng < (xj - xi) * (lat - yi) / (yj - yi) + xi) inside = !inside
                j = i
            }
            return inside || islands.any { lng >= it[0] && lng <= it[2] && lat >= it[1] && lat <= it[3] }
        }

        /** The waters along latitude [y], west to east, as spans whose sides follow the outline. */
        fun spansAt(y: Double): List<Span> {
            val cross = ArrayList<Pair<Double, Int>>()
            for (i in pts.indices) {
                val a = pts[i]
                val b = pts[(i + 1) % pts.size]
                if ((a[1] > y) != (b[1] > y)) cross += x(Side(i, 0.0), y) to i
            }
            cross.sortBy { it.first }
            val spans = ArrayList<Span>()
            var k = 0
            while (k + 1 < cross.size) {
                spans += Span(Side(cross[k].second, 0.0), Side(cross[k + 1].second, 0.0))
                k += 2
            }
            for (b in islands) if (y > b[1] && y < b[3]) spans += Span(Side(-1, b[0]), Side(-1, b[2]))
            return union(spans, y)
        }

        /**
         * The latitudes where the outline turns, the islands' edges and where an island's side
         * crosses the outline: a side's line, or the sides' order, changes there.
         */
        fun breaks(): List<Double> {
            val out = ArrayList<Double>()
            pts.forEach { out += it[1] }
            for (b in islands) {
                out += b[1]
                out += b[3]
                crossings(b[0], b[1], b[3], out)
                crossings(b[2], b[1], b[3], out)
            }
            return out
        }

        /** Adds the latitudes strictly between [s] and [n] where longitude [lon] crosses the outline. */
        fun crossings(lon: Double, s: Double, n: Double, out: MutableCollection<Double>) {
            for (i in pts.indices) {
                val a = pts[i]
                val b = pts[(i + 1) % pts.size]
                if ((a[0] > lon) != (b[0] > lon)) {
                    val y = a[1] + (lon - a[0]) * (b[1] - a[1]) / (b[0] - a[0])
                    if (y > s && y < n) out += y
                }
            }
        }

        /** The parts of the segment from a to b that lie outside these waters, as segments (x0, y0, x1, y1). */
        fun outside(ax: Double, ay: Double, bx: Double, by: Double): List<DoubleArray> {
            val ts = arrayListOf(0.0, 1.0)
            for (i in pts.indices) {
                val c = pts[i]
                val d = pts[(i + 1) % pts.size]
                val den = (bx - ax) * (d[1] - c[1]) - (by - ay) * (d[0] - c[0])
                if (den == 0.0) continue
                val t = ((c[0] - ax) * (d[1] - c[1]) - (c[1] - ay) * (d[0] - c[0])) / den
                val u = ((c[0] - ax) * (by - ay) - (c[1] - ay) * (bx - ax)) / den
                if (t > 0 && t < 1 && u >= 0 && u <= 1) ts += t
            }
            ts.sort()
            val out = ArrayList<DoubleArray>()
            for (k in 0 until ts.size - 1) {
                val t0 = ts[k]
                val t1 = ts[k + 1]
                if (t1 - t0 < 1e-12) continue
                val tm = (t0 + t1) / 2
                if (contains(ax + (bx - ax) * tm, ay + (by - ay) * tm)) continue
                val last = out.lastOrNull()
                val x0 = ax + (bx - ax) * t0
                val y0 = ay + (by - ay) * t0
                if (last != null && last[2] == x0 && last[3] == y0) {
                    last[2] = ax + (bx - ax) * t1
                    last[3] = ay + (by - ay) * t1
                } else {
                    out += doubleArrayOf(x0, y0, ax + (bx - ax) * t1, ay + (by - ay) * t1)
                }
            }
            return out
        }

        /** [spans] merged where they meet or overlap, west to east, comparing at latitude [y]. */
        fun union(spans: List<Span>, y: Double): List<Span> {
            val sorted = spans.sortedBy { x(it.l, y) }
            val out = ArrayList<Span>()
            for (s in sorted) {
                val last = out.lastOrNull()
                if (last != null && x(s.l, y) <= x(last.r, y)) {
                    if (x(s.r, y) > x(last.r, y)) out[out.size - 1] = Span(last.l, s.r)
                } else {
                    out += s
                }
            }
            return out
        }

        companion object {
            fun australia() = Waters(World.australiaOutline(), World.australiaIslands())
        }
    }

    // Cutting the boxes into pieces ----------------------------------------------------------------

    private class Box(val w: Double, val s: Double, val e: Double, val n: Double, val tier: Int)

    /** One piece: in [tier] from latitude [y0] to [y1] between its two sides. */
    internal class Piece(val tier: Int, val l: Side, val r: Side, val y0: Double, val y1: Double)

    internal class Cut(val pieces: List<Piece>, val outlines: Map<Int, List<DoubleArray>>)

    private data class Key(val tier: Int, val l: Side, val r: Side)

    /**
     * Cuts [boxes] (each tagged with its tier) inside [waters] into pieces that don't overlap,
     * each place in the finest tier over it: a sweep from south to north through every latitude
     * where a box starts or ends, the outline turns, or a box's side crosses the outline, so
     * within each band every side is a straight line and the sides keep their order. Each band's
     * spans are the tier's boxes merged, cut to the waters and less the finer tiers; a span that
     * goes on unchanged into the next band grows instead of starting a new piece. For
     * [outlined] tiers, also the edges of the tier's area: the pieces' sides, and along each band
     * boundary where the tier's spans differ either side of it.
     */
    internal fun partition(boxes: List<DoubleArray>, tiers: List<Int>, waters: Waters, outlined: Set<Int> = emptySet()): Cut {
        val all = boxes.indices.map { Box(boxes[it][0], boxes[it][1], boxes[it][2], boxes[it][3], tiers[it]) }
        if (all.isEmpty()) return Cut(emptyList(), emptyMap())
        val ys = HashSet<Double>()
        for (b in all) {
            ys += b.s
            ys += b.n
            waters.crossings(b.w, b.s, b.n, ys)
            waters.crossings(b.e, b.s, b.n, ys)
        }
        val lo = all.minOf { it.s }
        val hi = all.maxOf { it.n }
        waters.breaks().filter { it > lo && it < hi }.forEach { ys += it }
        val levels = ys.toDoubleArray().also { it.sort() }
        val byStart = all.sortedBy { it.s }
        val active = Array(TIERS) { ArrayList<Box>() }
        var next = 0
        var open = HashMap<Key, Double>()
        val pieces = ArrayList<Piece>()
        val edges = HashMap<Int, ArrayList<DoubleArray>>()
        val before = HashMap<Int, List<Span>>()

        fun close(key: Key, bottom: Double, top: Double) {
            pieces += Piece(key.tier, key.l, key.r, bottom, top)
            if (key.tier in outlined) {
                val list = edges.getOrPut(key.tier) { ArrayList() }
                list += doubleArrayOf(waters.x(key.l, bottom), bottom, waters.x(key.l, top), top)
                list += doubleArrayOf(waters.x(key.r, bottom), bottom, waters.x(key.r, top), top)
            }
        }

        for (k in 0 until levels.size - 1) {
            val y0 = levels[k]
            val y1 = levels[k + 1]
            val ym = (y0 + y1) / 2
            while (next < byStart.size && byStart[next].s <= y0) {
                active[byStart[next].tier] += byStart[next]
                next++
            }
            for (list in active) list.removeAll { it.n <= y0 }
            val water = if (active.any { it.isNotEmpty() }) waters.spansAt(ym) else emptyList()
            val covered = ArrayList<Span>()
            val present = ArrayList<Key>()
            for (t in 0 until TIERS) {
                var spans: List<Span> = emptyList()
                if (active[t].isNotEmpty() && water.isNotEmpty()) {
                    val merged = waters.union(active[t].map { Span(Side(-1, it.w), Side(-1, it.e)) }, ym)
                    spans = subtract(clip(merged, water, waters, ym), covered, waters, ym)
                    covered += spans
                    spans.forEach { present += Key(t, it.l, it.r) }
                }
                if (t in outlined) {
                    across(before[t].orEmpty(), spans, y0, waters, edges.getOrPut(t) { ArrayList() })
                    before[t] = spans
                }
            }
            val growing = HashMap<Key, Double>()
            for (key in present) growing[key] = open.remove(key) ?: y0
            for ((key, bottom) in open) close(key, bottom, y0)
            open = growing
        }
        val top = levels.last()
        for ((key, bottom) in open) close(key, bottom, top)
        for (t in outlined) across(before[t].orEmpty(), emptyList(), top, waters, edges.getOrPut(t) { ArrayList() })
        return Cut(pieces, edges.filterValues { it.isNotEmpty() })
    }

    private fun clip(spans: List<Span>, water: List<Span>, waters: Waters, y: Double): List<Span> {
        val out = ArrayList<Span>()
        for (a in spans) for (b in water) {
            val l = if (waters.x(a.l, y) >= waters.x(b.l, y)) a.l else b.l
            val r = if (waters.x(a.r, y) <= waters.x(b.r, y)) a.r else b.r
            if (waters.x(l, y) < waters.x(r, y)) out += Span(l, r)
        }
        return out
    }

    private fun subtract(spans: List<Span>, covered: List<Span>, waters: Waters, y: Double): List<Span> {
        var left = spans
        for (c in covered) {
            if (left.isEmpty()) break
            val cl = waters.x(c.l, y)
            val cr = waters.x(c.r, y)
            val next = ArrayList<Span>(left.size + 1)
            for (p in left) {
                val pl = waters.x(p.l, y)
                val pr = waters.x(p.r, y)
                if (cr <= pl || cl >= pr) {
                    next += p
                    continue
                }
                if (pl < cl) next += Span(p.l, c.l)
                if (cr < pr) next += Span(c.r, p.r)
            }
            left = next
        }
        return left
    }

    /** The tier's edges along latitude [y]: where it is on one side and not the other ([below] and [above] the line). */
    private fun across(below: List<Span>, above: List<Span>, y: Double, waters: Waters, out: MutableList<DoubleArray>) {
        if (below.isEmpty() && above.isEmpty()) return
        val a = below.map { waters.x(it.l, y) to waters.x(it.r, y) }
        val b = above.map { waters.x(it.l, y) to waters.x(it.r, y) }
        val xs = (a.flatMap { listOf(it.first, it.second) } + b.flatMap { listOf(it.first, it.second) }).distinct().sorted()
        var start = Double.NaN
        for (i in 0 until xs.size - 1) {
            val m = (xs[i] + xs[i + 1]) / 2
            val edge = a.any { m > it.first && m < it.second } != b.any { m > it.first && m < it.second }
            if (edge && start.isNaN()) start = xs[i]
            if (!edge && !start.isNaN()) {
                out += doubleArrayOf(start, y, xs[i], y)
                start = Double.NaN
            }
        }
        if (!start.isNaN()) out += doubleArrayOf(start, y, xs.last(), y)
    }

    /** Segments (x0, y0, x1, y1) joined end to end into lines, so the points they share are written once. */
    internal fun chain(segments: List<DoubleArray>): List<List<DoubleArray>> {
        fun key(x: Double, y: Double) = Math.round(x * 1e7) to Math.round(y * 1e7)
        val at = HashMap<Pair<Long, Long>, MutableList<Int>>()
        segments.forEachIndexed { i, s ->
            at.getOrPut(key(s[0], s[1])) { ArrayList() } += i
            at.getOrPut(key(s[2], s[3])) { ArrayList() } += i
        }
        val used = BooleanArray(segments.size)
        val lines = ArrayList<List<DoubleArray>>()
        fun step(x: Double, y: Double): DoubleArray? {
            val i = at[key(x, y)]?.firstOrNull { !used[it] } ?: return null
            used[i] = true
            val s = segments[i]
            return if (key(s[0], s[1]) == key(x, y)) doubleArrayOf(s[2], s[3]) else doubleArrayOf(s[0], s[1])
        }
        for (i in segments.indices) {
            if (used[i]) continue
            used[i] = true
            val s = segments[i]
            val line = ArrayDeque<DoubleArray>()
            line += doubleArrayOf(s[0], s[1])
            line += doubleArrayOf(s[2], s[3])
            while (true) {
                val end = line.last()
                line.addLast(step(end[0], end[1]) ?: break)
            }
            while (true) {
                val start = line.first()
                line.addFirst(step(start[0], start[1]) ?: break)
            }
            lines += line.toList()
        }
        return lines
    }

    // The map's data -------------------------------------------------------------------------------

    /**
     * The detail map for MapLibre: the depth models' pieces ("k":"m"), then the surveys' ("k":"s"),
     * each set coarse tiers first, one feature per tier; the finest tiers' edges ("k":"o"); and the
     * overseas outlines ("k":"r", with their words in "t"). Every feature has its "tier".
     */
    fun geoJson(patches: List<Patch>, regions: List<Region> = regions(), waters: Waters = Waters.australia()): String {
        val sb = StringBuilder(1 shl 20)
        sb.append("""{"type":"FeatureCollection","features":[""")
        var first = true
        fun feature(props: String, type: String, body: StringBuilder.() -> Unit) {
            if (!first) sb.append(',')
            first = false
            sb.append("""{"type":"Feature","properties":""").append(props)
            sb.append(""","geometry":{"type":"""").append(type).append("""","coordinates":""")
            sb.body()
            sb.append("}}")
        }
        for ((group, kind) in listOf("m" to Kind.MODEL, "s" to Kind.SURVEY)) {
            val chosen = patches.filter { it.kind == kind }
            val boxes = chosen.flatMap { it.rects }
            val tiers = chosen.flatMap { p -> List(p.rects.size) { p.tier } }
            val cut = partition(boxes, tiers, waters, if (kind == Kind.SURVEY) OUTLINED_TIERS else emptySet())
            for (t in TIERS - 1 downTo 0) {
                val mine = cut.pieces.filter { it.tier == t }
                if (mine.isEmpty()) continue
                feature("""{"k":"$group","tier":$t}""", "MultiPolygon") {
                    append('[')
                    mine.forEachIndexed { i, p ->
                        if (i > 0) append(',')
                        val bl = waters.x(p.l, p.y0)
                        val br = waters.x(p.r, p.y0)
                        val tr = waters.x(p.r, p.y1)
                        val tl = waters.x(p.l, p.y1)
                        append("[[")
                        point(bl, p.y0); append(','); point(br, p.y0); append(',')
                        point(tr, p.y1); append(','); point(tl, p.y1); append(',')
                        point(bl, p.y0)
                        append("]]")
                    }
                    append(']')
                }
            }
            if (kind == Kind.SURVEY) {
                for (t in TIERS - 1 downTo 0) {
                    val traced = chain(cut.outlines[t] ?: continue)
                    feature("""{"k":"o","tier":$t}""", "MultiLineString") { multiLine(traced) }
                }
            }
        }
        for (r in regions) {
            val b = r.box
            val ring = listOf(doubleArrayOf(b[0], b[1]), doubleArrayOf(b[2], b[1]), doubleArrayOf(b[2], b[3]), doubleArrayOf(b[0], b[3]), doubleArrayOf(b[0], b[1]))
            val parts = ArrayList<DoubleArray>()
            for (i in 0 until ring.size - 1) parts += waters.outside(ring[i][0], ring[i][1], ring[i + 1][0], ring[i + 1][1])
            if (parts.isEmpty()) continue
            feature("""{"k":"r","tier":${tierOf(r.resM)},"t":"${GeoJson.jsonEscape(r.label)}"}""", "MultiLineString") { multiLine(chain(parts)) }
        }
        sb.append("]}")
        return sb.toString()
    }

    private fun StringBuilder.multiLine(lines: List<List<DoubleArray>>) {
        append('[')
        lines.forEachIndexed { i, line ->
            if (i > 0) append(',')
            append('[')
            line.forEachIndexed { j, p ->
                if (j > 0) append(',')
                point(p[0], p[1])
            }
            append(']')
        }
        append(']')
    }

    private fun StringBuilder.point(x: Double, y: Double) {
        append('[')
        number(x)
        append(',')
        number(y)
        append(']')
    }

    /** [v] to five decimals (about a metre), without trailing zeros, whatever the phone's language. */
    private fun StringBuilder.number(v: Double) {
        val scaled = Math.round(v * 1e5)
        if (scaled < 0) append('-')
        val a = abs(scaled)
        append(a / 100_000)
        val frac = a % 100_000
        if (frac != 0L) append('.').append(frac.toString().padStart(5, '0').trimEnd('0'))
    }

    // Taps ---------------------------------------------------------------------------------------

    /** What a tap found: a source in Australian waters, or an overseas outline. */
    class Hit(val patch: Patch?, val region: Region?)

    /** Finds what is under a tap: in Australian waters the finest source there (then the newest), else an overseas outline. */
    class Index(patches: List<Patch>, private val regions: List<Region>, private val waters: Waters = Waters.australia()) {
        private val ordered = patches.sortedWith(compareBy<Patch> { it.resM }.thenByDescending { it.year ?: 0 })

        fun at(lat: Double, lng: Double): Hit? {
            if (waters.contains(lng, lat)) {
                val p = ordered.firstOrNull { p -> p.rects.any { lng >= it[0] && lng <= it[2] && lat >= it[1] && lat <= it[3] } }
                return p?.let { Hit(it, null) }
            }
            val r = regions.filter { lng >= it.box[0] && lng <= it.box[2] && lat >= it.box[1] && lat <= it.box[3] }.minByOrNull { it.resM }
            return r?.let { Hit(null, it) }
        }
    }

    /** "about 2 m", "about 1.7 m", "about 30 m". */
    fun about(resM: Double): String =
        if (resM < 10) "about " + String.format(Locale.US, "%.1f", resM).removeSuffix(".0") + " m"
        else String.format(Locale.US, "about %.0f m", resM)

    /** The card for what a tap found. */
    fun info(hit: Hit): MapInfo? {
        hit.patch?.let { p ->
            return MapInfo(
                badge = "Detail map", badgeColour = colour(TIER_COLOURS[p.tier]),
                title = p.name,
                subtitle = listOfNotNull(if (p.kind == Kind.MODEL) "Depth model" else "Survey", p.year?.toString()).joinToString(" · "),
                rows = listOf(InfoCard.Row("Detail", about(p.resM))),
                paragraphs = listOf(CARD_NOTE),
                fine = CREDIT
            )
        }
        val r = hit.region ?: return null
        return MapInfo(
            badge = "Detail map", badgeColour = colour(TIER_COLOURS[tierOf(r.resM)]),
            title = r.place,
            subtitle = r.label,
            rows = listOf(InfoCard.Row("Detail", about(r.resM))),
            paragraphs = listOf(REGION_NOTE)
        )
    }

    /** "#RRGGBB" as an opaque colour, without Android's Color. */
    fun colour(hex: String): Int = (0xFF000000L or hex.removePrefix("#").toLong(16)).toInt()
}
