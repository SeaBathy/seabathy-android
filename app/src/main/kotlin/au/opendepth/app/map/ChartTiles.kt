package au.opendepth.app.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import au.opendepth.app.gdal.GdalTileSource
import au.opendepth.app.geotiff.DepthGrid
import au.opendepth.app.geotiff.DepthSource
import au.opendepth.app.model.ChartColours
import au.opendepth.app.model.ChartFineLines
import au.opendepth.app.model.ChartSpec
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sinh

/**
 * A chart drawn as map tiles, straight from its depth file, to a
 * [ChartSpec]: coloured water, contour lines, their depths and spot
 * soundings, worked out afresh for each tile at that tile's own detail.
 * Zoomed in, a tile is traced from the survey's own cells (every one of
 * them); zoomed out, from about one value per tile pixel. So any depth
 * file gets its full detail, there is nothing to build first, and the map
 * only ever holds a few pictures (no huge vector file to lay out again at
 * every zoom, which is what made phones hot).
 *
 * Each tile reads a margin from its neighbours, so lines and smoothing run
 * on across tile edges without a seam. Where the chosen lines would be
 * packed too tightly to read (0.5 m lines on a steep slope, zoomed out), a
 * tile leaves out the lines between the bold ones, then every other bold
 * one, and so on: it draws what can be read.
 *
 * The geometry ([lookFor], [trace], [blur], [soundings]) is plain Kotlin and
 * unit-tested; [Renderer] draws with Android's canvas.
 */
object ChartTiles {

    /** What every tile of one chart draws, worked out once. Depths in the chart's unit, positive down. */
    class Look(
        val spec: ChartSpec,
        /** All lines, ordered by height, lowest (deepest) first. */
        val levels: List<ChartLevels.Level>,
        /** [levels]' heights in metres (negative below the depth file's zero), ascending. */
        val heights: DoubleArray,
        /** Colours with every line, and with the bold lines alone (for tiles that leave the fine ones out). */
        val bands: Bands,
        val zoomedOutBands: Bands,
        val colours: ChartLevels.StyleColours,
        val dusk: Boolean,
        /** For each line, how far (metres of height) it is from the nearest other line. */
        val gaps: DoubleArray,
        /** How far apart the bold lines are, in metres of height. */
        val boldGapMetres: Double
    )

    /** Colour bands ready for a fast lookup: where each starts (chart unit) and its ARGB colour (0 for clear). */
    class Bands(val from: DoubleArray, val argb: IntArray) {
        fun colourAt(depth: Double): Int {
            var lo = 0
            var hi = from.size - 1
            var found = -1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                if (from[mid] <= depth) {
                    found = mid
                    lo = mid + 1
                } else {
                    hi = mid - 1
                }
            }
            return if (found < 0) 0 else argb[found]
        }

        companion object {
            fun of(bands: List<ChartLevels.ColourBand>) = Bands(
                DoubleArray(bands.size) { bands[it].from },
                IntArray(bands.size) { i -> bands[i].colour?.let { 0xFF000000.toInt() or it } ?: 0 }
            )
        }
    }

    /**
     * The look of a chart of water from [shallowestMetres] to [deepestMetres]
     * (heights as the depth file stores them: negative below its zero).
     * Throws [ChartLevels.SpecError] for settings that cannot make a chart.
     */
    fun lookFor(specIn: ChartSpec, shallowestMetres: Double, deepestMetres: Double): Look {
        val spec = specIn.normalised()
        val perMetre = spec.unit.perMetre
        val shallowest = -shallowestMetres * perMetre
        val deepest = -deepestMetres * perMetre
        if (!shallowest.isFinite() || !deepest.isFinite()) throw ChartLevels.SpecError("There are no depths in this layer")
        if (deepest <= 0) throw ChartLevels.SpecError("There is no water in this layer")
        val plan = ChartLevels.plan(spec, shallowest, deepest)
        val levels = plan.levels.sortedByDescending { it.depth }
        val heights = DoubleArray(levels.size) { -levels[it].depth / perMetre }
        return Look(
            spec = spec,
            levels = levels,
            heights = heights,
            bands = Bands.of(plan.bands),
            zoomedOutBands = Bands.of(plan.zoomedOutBands ?: plan.bands),
            colours = ChartLevels.styleColours(spec.colours),
            dusk = spec.colours == ChartColours.PAPER_DUSK,
            gaps = DoubleArray(heights.size) { k ->
                val below = if (k > 0) heights[k] - heights[k - 1] else Double.POSITIVE_INFINITY
                val above = if (k < heights.size - 1) heights[k + 1] - heights[k] else Double.POSITIVE_INFINITY
                min(below, above).takeIf { it.isFinite() } ?: (spec.boldEvery / perMetre)
            },
            boldGapMetres = spec.boldEvery / perMetre
        )
    }

    /** The zoom fine lines appear from with this setting (0: always). */
    fun fineFromZoom(fineLines: ChartFineLines): Int = when (fineLines) {
        ChartFineLines.ALWAYS -> 0
        ChartFineLines.MEDIUM -> 12
        ChartFineLines.CLOSE -> 14
    }

    // ------------------------------------------------------------------ geometry

    /**
     * Contour segments of [grid] ([w] by [h], NaN for no data) at each of
     * [heights] (ascending). Cell corners sit at whole grid positions; a cell
     * with a missing corner draws nothing. [emit] gets the level's index and
     * the segment's ends in grid units. Each cell only visits the levels that
     * cross it, so many levels cost little.
     */
    inline fun trace(grid: FloatArray, w: Int, h: Int, heights: DoubleArray, emit: (level: Int, x1: Float, y1: Float, x2: Float, y2: Float) -> Unit) {
        if (heights.isEmpty()) return
        for (y in 0 until h - 1) {
            val row = y * w
            for (x in 0 until w - 1) {
                val a = grid[row + x]             // top left
                val b = grid[row + x + 1]         // top right
                val c = grid[row + w + x + 1]     // bottom right
                val d = grid[row + w + x]         // bottom left
                if (a.isNaN() || b.isNaN() || c.isNaN() || d.isNaN()) continue
                val lo = min(min(a, b), min(c, d)).toDouble()
                val hi = max(max(a, b), max(c, d)).toDouble()
                if (lo == hi) continue
                // First level above the cell's lowest corner.
                var k = firstAbove(heights, lo)
                while (k < heights.size && heights[k] <= hi) {
                    val t = heights[k].toFloat()
                    var case = 0
                    if (a >= t) case = case or 8
                    if (b >= t) case = case or 4
                    if (c >= t) case = case or 2
                    if (d >= t) case = case or 1
                    // Edge crossings: top (a-b), right (b-c), bottom (d-c), left (a-d).
                    val fx = x.toFloat()
                    val fy = y.toFloat()
                    when (case) {
                        1, 14 -> emit(k, fx, fy + cross(a, d, t), fx + cross(d, c, t), fy + 1f)
                        2, 13 -> emit(k, fx + cross(d, c, t), fy + 1f, fx + 1f, fy + cross(b, c, t))
                        3, 12 -> emit(k, fx, fy + cross(a, d, t), fx + 1f, fy + cross(b, c, t))
                        4, 11 -> emit(k, fx + cross(a, b, t), fy, fx + 1f, fy + cross(b, c, t))
                        6, 9 -> emit(k, fx + cross(a, b, t), fy, fx + cross(d, c, t), fy + 1f)
                        7, 8 -> emit(k, fx, fy + cross(a, d, t), fx + cross(a, b, t), fy)
                        5, 10 -> {
                            // A saddle: the corners on the middle's side of the level join across it,
                            // and the other two are cut off.
                            val middleAbove = (a + b + c + d) / 4f >= t
                            val cutOffAC = (case == 5) == middleAbove
                            if (cutOffAC) {
                                emit(k, fx, fy + cross(a, d, t), fx + cross(a, b, t), fy)
                                emit(k, fx + cross(d, c, t), fy + 1f, fx + 1f, fy + cross(b, c, t))
                            } else {
                                emit(k, fx, fy + cross(a, d, t), fx + cross(d, c, t), fy + 1f)
                                emit(k, fx + cross(a, b, t), fy, fx + 1f, fy + cross(b, c, t))
                            }
                        }
                    }
                    k++
                }
            }
        }
    }

    /** Where between values [p] and [q] (0 to 1) the height [t] falls. */
    fun cross(p: Float, q: Float, t: Float): Float {
        val span = q - p
        if (span == 0f) return 0.5f
        return ((t - p) / span).coerceIn(0f, 1f)
    }

    /** The index of the first of [sorted] above [value] ([sorted].size if none). */
    fun firstAbove(sorted: DoubleArray, value: Double): Int {
        var lo = 0
        var hi = sorted.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (sorted[mid] <= value) lo = mid + 1 else hi = mid
        }
        return lo
    }

    /**
     * A box average of [radius] cells each way, missing values left out
     * (and left missing): smooths the steps a survey cell makes when
     * zoomed in past its own detail, much as drawing between cells would.
     */
    fun blur(values: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
        if (radius <= 0) return values
        val across = FloatArray(values.size)
        val sum = DoubleArray(w + 1)
        val count = IntArray(w + 1)
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                val v = values[row + x]
                sum[x + 1] = sum[x] + if (v.isNaN()) 0.0 else v.toDouble()
                count[x + 1] = count[x] + if (v.isNaN()) 0 else 1
            }
            for (x in 0 until w) {
                if (values[row + x].isNaN()) {
                    across[row + x] = Float.NaN
                    continue
                }
                val l = max(0, x - radius)
                val r = min(w, x + radius + 1)
                across[row + x] = ((sum[r] - sum[l]) / (count[r] - count[l])).toFloat()
            }
        }
        val out = FloatArray(values.size)
        val colSum = DoubleArray(h + 1)
        val colCount = IntArray(h + 1)
        for (x in 0 until w) {
            for (y in 0 until h) {
                val v = across[y * w + x]
                colSum[y + 1] = colSum[y] + if (v.isNaN()) 0.0 else v.toDouble()
                colCount[y + 1] = colCount[y] + if (v.isNaN()) 0 else 1
            }
            for (y in 0 until h) {
                if (across[y * w + x].isNaN()) {
                    out[y * w + x] = Float.NaN
                    continue
                }
                val t = max(0, y - radius)
                val b = min(h, y + radius + 1)
                out[y * w + x] = ((colSum[b] - colSum[t]) / (colCount[b] - colCount[t])).toFloat()
            }
        }
        return out
    }

    /** One spot sounding: where it is in the tile (pixels) and its height (metres, negative below zero). */
    class Sounding(val x: Int, val y: Int, val height: Float)

    /**
     * The shallowest water in each [patch]-pixel square of the tile part of
     * [grid] ([size] pixels from [margin] in), one a square. A square on the
     * shore (with dry ground in it) gets none: its shallowest is just the
     * water's edge. Squares are fixed to the tile, so neighbours don't double up;
     * the few pixels left over where they don't divide it get none.
     */
    fun soundings(grid: FloatArray, w: Int, margin: Int, size: Int, patch: Int): List<Sounding> {
        val out = ArrayList<Sounding>()
        var py = 0
        while (py + patch <= size) {
            var px = 0
            while (px + patch <= size) {
                var best = Float.NEGATIVE_INFINITY
                var bx = -1
                var by = -1
                var dry = false
                loop@ for (y in py until py + patch) {
                    val row = (y + margin) * w + margin
                    for (x in px until px + patch) {
                        val v = grid[row + x]
                        if (v.isNaN()) continue
                        if (v >= 0f) {
                            dry = true
                            break@loop
                        }
                        if (v > best) {
                            best = v
                            bx = x
                            by = y
                        }
                    }
                }
                // Water only a few centimetres deep is the water's edge too.
                if (!dry && bx >= 0 && best < -EDGE_METRES) out += Sounding(bx, by, best)
                px += patch
            }
            py += patch
        }
        return out
    }

    // ------------------------------------------------------------------ land

    /** A growing list of points, x then y. */
    class Points(capacity: Int = 64) {
        var data = DoubleArray(capacity * 2)
        /** How many points. */
        var count = 0
        fun add(x: Double, y: Double) {
            if (count * 2 + 2 > data.size) data = data.copyOf(data.size * 2)
            data[count * 2] = x
            data[count * 2 + 1] = y
            count++
        }
        fun x(i: Int) = data[i * 2]
        fun y(i: Int) = data[i * 2 + 1]
    }

    /**
     * The closed ring [xs], [ys] in a tile's pixels ([scale] pixels to the
     * world, the tile's corner at [ox], [oy]), cut to the square from [lo] to
     * [hi] both ways: the same land inside it, and nothing outside. Where the
     * ring leaves the square the cut runs along its edge. Moving each far
     * point to the nearest edge instead would bend every line that crosses it.
     */
    fun ringOnTile(xs: DoubleArray, ys: DoubleArray, scale: Double, ox: Double, oy: Double, lo: Double, hi: Double): Points {
        fun off(x: Double, y: Double) =
            (if (x < lo) 1 else if (x > hi) 2 else 0) or (if (y < lo) 4 else if (y > hi) 8 else 0)
        // A coast can have very many points: first drop each run of them all off one side of the square.
        var points = Points()
        var px = xs[0] * scale - ox
        var py = ys[0] * scale - oy
        var here = off(px, py)
        var kept = 0
        for (i in xs.indices) {
            val j = if (i + 1 < xs.size) i + 1 else 0
            val nx = xs[j] * scale - ox
            val ny = ys[j] * scale - oy
            val next = off(nx, ny)
            if (i == 0 || (kept and here and next) == 0) {
                points.add(px, py)
                kept = here
            }
            px = nx
            py = ny
            here = next
        }
        points = cut(points, true, lo, 1)
        points = cut(points, true, hi, -1)
        points = cut(points, false, lo, 1)
        return cut(points, false, hi, -1)
    }

    /** The part of the ring [points] where x (or y, not [acrossX]) is at least [limit] ([side] 1) or at most it (-1). */
    private fun cut(points: Points, acrossX: Boolean, limit: Double, side: Int): Points {
        val out = Points(points.count + 4)
        if (points.count == 0) return out
        var px = points.x(points.count - 1)
        var py = points.y(points.count - 1)
        var wasIn = ((if (acrossX) px else py) - limit) * side >= 0
        for (i in 0 until points.count) {
            val x = points.x(i)
            val y = points.y(i)
            val isIn = ((if (acrossX) x else y) - limit) * side >= 0
            if (isIn != wasIn) {
                if (acrossX) out.add(limit, py + (y - py) * ((limit - px) / (x - px)))
                else out.add(px + (x - px) * ((limit - py) / (y - py)), limit)
            }
            if (isIn) out.add(x, y)
            px = x
            py = y
            wasIn = isIn
        }
        return out
    }

    // ------------------------------------------------------------------ reading a tile

    /**
     * The heights tile [z]/[x]/[y] is drawn from, [size] pixels a side plus
     * [margin] all round, north row first, NaN where there are none; null
     * when the tile has no depths at all. A GDAL survey gives its own tile
     * values (and its neighbours' for the margin); anything else is sampled
     * between its cells.
     */
    fun heightsFor(source: DepthSource, z: Int, x: Int, y: Int, size: Int, margin: Int): FloatArray? {
        val w = size + 2 * margin
        if (source is GdalTileSource) {
            val centre = source.tileDepths(z, x, y, size) ?: return null
            if (centre.all { it.isNaN() }) return null
            val out = FloatArray(w * w) { Float.NaN }
            val tiles = 1 shl z
            for (dy in -1..1) {
                val ny = y + dy
                if (ny < 0 || ny >= tiles) continue
                for (dx in -1..1) {
                    val values = if (dx == 0 && dy == 0) centre else {
                        val nx = Math.floorMod(x + dx, tiles)
                        source.tileDepths(z, nx, ny, size) ?: continue
                    }
                    if (values.size != size * size) continue
                    // Neighbour pixel (i, j) lands at (margin + dx * size + i, margin + dy * size + j).
                    val j0 = max(0, -(margin + dy * size))
                    val j1 = min(size, w - (margin + dy * size))
                    val i0 = max(0, -(margin + dx * size))
                    val i1 = min(size, w - (margin + dx * size))
                    for (j in j0 until j1) {
                        val to = (margin + dy * size + j) * w + margin + dx * size
                        System.arraycopy(values, j * size + i0, out, to + i0, i1 - i0)
                    }
                }
            }
            return out
        }
        val grid = source.previewGrid()
        val out = FloatArray(w * w)
        val worldPixels = size.toDouble() * (1L shl z)
        var any = false
        for (j in 0 until w) {
            val worldY = (y.toDouble() * size + j - margin + 0.5) / worldPixels
            val lat = Math.toDegrees(atan(sinh(PI * (1 - 2 * worldY))))
            for (i in 0 until w) {
                val worldX = (x.toDouble() * size + i - margin + 0.5) / worldPixels
                val lng = worldX * 360.0 - 180.0
                val v = sampleBetween(grid, lat, lng)
                out[j * w + i] = v
                if (!v.isNaN() && i in margin until margin + size && j in margin until margin + size) any = true
            }
        }
        return if (any) out else null
    }

    /** The height at [lat]/[lng] between [grid]'s cell centres (nearest where a neighbour is missing), NaN outside. */
    fun sampleBetween(grid: DepthGrid, lat: Double, lng: Double): Float {
        val b = grid.bounds
        val spanLng = b.east - b.west
        val spanLat = b.north - b.south
        if (spanLng <= 0 || spanLat <= 0 || !b.contains(lat, lng)) return Float.NaN
        val fx = (lng - b.west) / spanLng * grid.cols - 0.5
        val fy = (b.north - lat) / spanLat * grid.rows - 0.5
        val x0 = floor(fx).toInt().coerceIn(0, grid.cols - 1)
        val y0 = floor(fy).toInt().coerceIn(0, grid.rows - 1)
        val x1 = min(x0 + 1, grid.cols - 1)
        val y1 = min(y0 + 1, grid.rows - 1)
        val tx = (fx - x0).coerceIn(0.0, 1.0).toFloat()
        val ty = (fy - y0).coerceIn(0.0, 1.0).toFloat()
        val v = grid.values
        val a = v[y0 * grid.cols + x0]
        val bb = v[y0 * grid.cols + x1]
        val c = v[y1 * grid.cols + x0]
        val d = v[y1 * grid.cols + x1]
        if (a.isNaN() || bb.isNaN() || c.isNaN() || d.isNaN()) {
            val nx = if (tx < 0.5f) x0 else x1
            val ny = if (ty < 0.5f) y0 else y1
            return v[ny * grid.cols + nx]
        }
        val top = a + (bb - a) * tx
        val bottom = c + (d - c) * tx
        return top + (bottom - top) * ty
    }

    // ------------------------------------------------------------------ drawing

    /**
     * Draws the tiles of one chart: [source] (kept open by the chart's
     * layer) to [spec]. Thread-safe; the last few tiles drawn are kept, as
     * the map asks for the same ones again when panning back.
     */
    /** Where a chart's drawn tiles are kept between visits and app starts (a file on the phone), see [Renderer]. */
    interface Store : AutoCloseable {
        fun read(z: Int, x: Int, y: Int): ByteArray?
        fun write(z: Int, x: Int, y: Int, bytes: ByteArray)
    }

    /**
     * A [Store] opened by [openStore] when the first tile is read or written (on
     * a tile server thread), not when it is made (on the main thread, when
     * the chart goes on the map): opening a chart's file can mean emptying a
     * big store of tiles drawn to old settings. One that can't be opened
     * ([openStore] gives null or throws) is not tried again, and its tiles are
     * simply drawn. Closed before it was ever opened, it opens nothing;
     * closed while it opens, what it opened is closed as soon as it is open.
     */
    class LazyStore(private val openStore: () -> Store?) : Store {
        private val opening = Any()
        private val opened = AtomicReference<Store?>(null)

        /** Guarded by [opening]. */
        private var tried = false

        @Volatile
        private var closed = false

        private fun store(): Store? {
            if (closed) return null
            opened.get()?.let { return it }
            return synchronized(opening) {
                if (closed) return null
                opened.get()?.let { return it }
                if (tried) return null
                tried = true
                val store = runCatching { openStore() }.getOrNull() ?: return null
                opened.set(store)
                // Closed while it opened (the chart left the map): let it go now.
                if (closed) opened.getAndSet(null)?.let { runCatching { it.close() } }
                opened.get()
            }
        }

        override fun read(z: Int, x: Int, y: Int): ByteArray? = store()?.read(z, x, y)

        override fun write(z: Int, x: Int, y: Int, bytes: ByteArray) {
            store()?.write(z, x, y, bytes)
        }

        override fun close() {
            closed = true
            opened.getAndSet(null)?.close()
        }
    }

    class Renderer(
        private val source: DepthSource,
        spec: ChartSpec,
        /** The built-in coastline (read on first use), or null for none. */
        private val coast: () -> Coastline.Data? = { null },
        /**
         * Tiles drawn before, for this chart's settings and file (null: none
         * kept). Drawing a chart tile is heavy, and without this every tile
         * past the last [RECENT_TILES] was drawn again on every visit.
         */
        private val store: Store? = null
    ) : AutoCloseable {
        private val look: Look = lookFor(spec, source.shallowestMetres, source.deepestMetres)

        /**
         * Land and shore come from the built-in coastline, as in AT5 Chart Maker, unless asked not to,
         * or the layer is a lake or dam (most of its water lies inside the coastline's land).
         */
        private val coastline: Coastline.Data? by lazy {
            if (look.spec.fileShore) null else coast()?.takeIf { !looksInland(it) }
        }

        private fun looksInland(data: Coastline.Data): Boolean {
            val grid = runCatching { source.previewGrid() }.getOrNull() ?: return false
            val b = grid.bounds
            val rings = data.near(b.west, b.south, b.east, b.north)
            if (rings.isEmpty()) return false
            val water = ArrayList<Int>()
            for (i in grid.values.indices) if (grid.values[i] < 0f) water += i
            if (water.size < 20) return false
            val step = (water.size / 300).coerceAtLeast(1)
            var tried = 0
            var inland = 0
            var k = 0
            while (k < water.size) {
                val i = water[k]
                val lng = b.west + (i % grid.cols + 0.5) / grid.cols * (b.east - b.west)
                val lat = b.north - (i / grid.cols + 0.5) / grid.rows * (b.north - b.south)
                tried++
                if (data.isLand(Coastline.worldX(lng), Coastline.worldY(lat), rings)) inland++
                k += step
            }
            return inland >= tried * 0.8
        }
        private val recent = object : LinkedHashMap<String, ByteArray>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > RECENT_TILES
        }

        /** The picture for tile [z]/[x]/[y], or null where the chart has nothing (outside the survey). */
        fun tile(z: Int, x: Int, y: Int): ByteArray? {
            val key = "$z/$x/$y"
            synchronized(recent) { recent[key] }?.let { return it }
            // The store is a help, never a need: closed under a request (the layer went) or failing, draw.
            store?.let { s -> runCatching { s.read(z, x, y) }.getOrNull() }?.let { kept ->
                synchronized(recent) { recent[key] = kept }
                return kept
            }
            val size = (source as? GdalTileSource)?.colourTileSize ?: DEFAULT_SIZE
            val png = draw(z, x, y, size) ?: return null
            synchronized(recent) { recent[key] = png }
            store?.let { s -> runCatching { s.write(z, x, y, png) } }
            return png
        }

        /** Closes the [store]; tiles asked for after this are drawn, not kept. */
        override fun close() {
            store?.let { s -> runCatching { s.close() } }
        }

        private fun draw(z: Int, x: Int, y: Int, size: Int): ByteArray? {
            val spec = look.spec
            val u = size / 256f
            // Zoomed in past the survey's own detail, each cell fills several pixels: blur by about
            // half a cell so lines run smoothly between cells instead of in steps.
            val perCell = (source as? GdalTileSource)?.cellsAcrossTile(z, x, y, size)
                ?.takeIf { it > 0 }?.let { size / it } ?: 1.0
            val stepBlur = floor(perCell / 2).toInt().coerceIn(0, 12)
            val passes = when (spec.smoothing) { 0 -> 0; 1 -> 1; else -> 3 }
            val margin = stepBlur + passes + 2
            val w = size + 2 * margin
            var grid = heightsFor(source, z, x, y, size, margin) ?: return null
            grid = blur(grid, w, w, stepBlur)
            grid = ChartBuilder.smoothed(grid, w, w, passes)

            // The lines, sorted by level, in tile pixels. Each piece of line is kept only where it can be
            // read: from the seabed's slope in its cell, how far apart the lines lie there. Steep ground
            // keeps the bold lines (every other one, and so on, if even they crowd); flat ground shows all.
            // Decided cell by cell from the depths alone, so neighbouring tiles agree at their edges.
            // The coastline's land on this tile, where it has any near: a mask, and outlines to draw.
            val land = coastline?.let { landOn(it, z, x, y, size) }
            val levels = look.levels
            val fineAllowed = z >= fineFromZoom(spec.fineLines)
            val minGap = MIN_SPACING_DP * u
            val segs = Array(levels.size) { FloatList() }
            val off = 0.5f - margin
            trace(grid, w, w, look.heights) { k, x1, y1, x2, y2 ->
                val l = levels[k]
                if (!l.bold && !fineAllowed && l.fine) return@trace
                if (land != null) {
                    // The coastline draws the shore: the depth file's own 0 line, and lines on land, are left out.
                    if (l.depth <= 1e-9) return@trace
                    if (land.at((x1 + x2) / 2 + off, (y1 + y2) / 2 + off)) return@trace
                }
                if (!l.safety && l.depth > 1e-9) {
                    val cx = floor((x1 + x2) / 2).toInt().coerceIn(0, w - 2)
                    val cy = floor((y1 + y2) / 2).toInt().coerceIn(0, w - 2)
                    val i = cy * w + cx
                    val a = grid[i]
                    val b = grid[i + 1]
                    val c = grid[i + w + 1]
                    val d = grid[i + w]
                    // Metres of height per pixel across the cell.
                    val slope = hypot(((b - a) + (c - d)) / 2f, ((d - a) + (c - b)) / 2f)
                    if (slope > 0f) {
                        if (!l.bold) {
                            if (look.gaps[k] / slope < minGap) return@trace
                        } else {
                            var stride = 1
                            while (stride < 64 && look.boldGapMetres * stride / slope < minGap) stride *= 2
                            if (!boldIndex(k, stride)) return@trace
                        }
                    }
                }
                segs[k].add(x1 + off, y1 + off, x2 + off, y2 + off)
            }
            val bandsHere = if (fineAllowed) look.bands else look.zoomedOutBands
            val drawn = BooleanArray(levels.size) { segs[it].size > 0 }

            val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            try {
                // Colours, pixel by pixel.
                if (spec.areas || spec.land) {
                    val pixels = IntArray(size * size)
                    val perMetre = spec.unit.perMetre
                    val landArgb = argb(look.colours.land)
                    for (j in 0 until size) {
                        val row = (j + margin) * w + margin
                        for (i in 0 until size) {
                            val v = grid[row + i]
                            pixels[j * size + i] = when {
                                land == null -> if (v.isNaN()) 0 else bandsHere.colourAt(-v * perMetre)
                                land.mask[j * size + i] -> if (spec.land) landArgb else 0
                                v.isNaN() -> 0
                                // On the sea side of the coastline: ground the depth file calls dry is
                                // drying ground (wharves and banks), unless it's well above the tides.
                                v >= 0f -> if (v > DRY_LAND_METRES) (if (spec.land) landArgb else 0) else bandsHere.colourAt(0.0)
                                else -> bandsHere.colourAt(-v * perMetre)
                            }
                        }
                    }
                    bitmap.setPixels(pixels, 0, size, 0, 0, size, size)
                }
                val canvas = Canvas(bitmap)
                val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeCap = Paint.Cap.ROUND
                    strokeJoin = Paint.Join.ROUND
                }
                // Fine first, then bold, then the safety contour on top.
                for (pass in 0..2) {
                    for (k in levels.indices) {
                        if (!drawn[k]) continue
                        val l = levels[k]
                        val p = when {
                            l.safety -> 2
                            l.bold -> 1
                            else -> 0
                        }
                        if (p != pass) continue
                        when (p) {
                            2 -> { line.color = argb(if (look.dusk) 0xD8D8D8 else ChartLevels.SAFETY_LINE); line.strokeWidth = 2.4f * u }
                            1 -> { line.color = argb(look.colours.boldLine); line.strokeWidth = 1.3f * u }
                            else -> { line.color = argb(look.colours.fineLine); line.strokeWidth = 0.8f * u }
                        }
                        val s = segs[k]
                        if (s.size > 0) canvas.drawLines(s.data, 0, s.size, line)
                    }
                }
                if (land != null) {
                    // Crisp land over everything, or a clean cut to the map below; then the shoreline.
                    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
                    if (spec.land && (spec.areas || spec.land)) {
                        fill.color = argb(look.colours.land)
                    } else {
                        fill.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
                    }
                    canvas.save()
                    canvas.clipRect(land.area)
                    canvas.drawPath(land.path, fill)
                    line.color = argb(look.colours.boldLine)
                    line.strokeWidth = 1.1f * u
                    if (land.outline.size > 0) canvas.drawLines(land.outline.data, 0, land.outline.size, line)
                    canvas.restore()
                    // Soundings count the coastline's land as dry ground.
                    for (j in 0 until size) {
                        val row = (j + margin) * w + margin
                        for (i in 0 until size) if (land.mask[j * size + i]) grid[row + i] = 1f
                    }
                }
                if (spec.labels) drawLabels(canvas, segs, drawn, size, u, land)
                if (spec.soundings) drawSoundings(canvas, grid, w, margin, size, u)
                return encode(bitmap)
            } finally {
                bitmap.recycle()
            }
        }

        /** The coastline's land on one tile: a pixel mask, a path to fill and the shoreline's segments. */
        private inner class Land(val mask: BooleanArray, val path: Path, val outline: FloatList, val area: RectF, private val size: Int) {
            fun at(px: Float, py: Float): Boolean {
                val i = px.toInt()
                val j = py.toInt()
                if (px < 0 || py < 0 || i >= size || j >= size) return false
                return mask[j * size + i]
            }
        }

        /**
         * The land of [data] on tile [z]/[x]/[y], or null when the coastline has none near (open sea,
         * or outside Australia: the depth file's own shore is used there). Rings are cut just outside
         * the tile ([ringOnTile]), which keeps what is inside exact and a big coast small.
         */
        private fun landOn(data: Coastline.Data, z: Int, x: Int, y: Int, size: Int): Land? {
            val tiles = (1L shl z).toDouble()
            val west = x / tiles * 360.0 - 180.0
            val east = (x + 1) / tiles * 360.0 - 180.0
            val north = Math.toDegrees(atan(sinh(PI * (1 - 2 * y / tiles))))
            val south = Math.toDegrees(atan(sinh(PI * (1 - 2 * (y + 1) / tiles))))
            val pad = (east - west) * 0.05
            val rings = data.near(west - pad, south - pad, east + pad, north + pad)
            if (rings.isEmpty()) return null
            val scale = tiles * size
            val ox = x.toDouble() * size
            val oy = y.toDouble() * size
            // Land only within the depth layer's own area, as a chart of it: the map shows round it.
            val b = source.bounds
            val area = RectF(
                (Coastline.worldX(b.west) * scale - ox).toFloat(), (Coastline.worldY(b.north) * scale - oy).toFloat(),
                (Coastline.worldX(b.east) * scale - ox).toFloat(), (Coastline.worldY(b.south) * scale - oy).toFloat()
            )
            if (area.right <= 0f || area.bottom <= 0f || area.left >= size || area.top >= size) return null
            val lo = -4.0
            val hi = size + 4.0
            val path = Path().apply { fillType = Path.FillType.EVEN_ODD }
            val outline = FloatList()
            for (r in rings) {
                val ring = ringOnTile(r.x, r.y, scale, ox, oy, lo, hi)
                if (ring.count < 3) continue
                var prevX = ring.x(ring.count - 1)
                var prevY = ring.y(ring.count - 1)
                for (i in 0 until ring.count) {
                    val px = ring.x(i)
                    val py = ring.y(i)
                    if (i == 0) path.moveTo(px.toFloat(), py.toFloat()) else path.lineTo(px.toFloat(), py.toFloat())
                    // The shoreline is the ring's own pieces, not the cuts along the square's edge.
                    val isCut = (px == prevX && (px == lo || px == hi)) || (py == prevY && (py == lo || py == hi))
                    if (!isCut && max(px, prevX) >= area.left && min(px, prevX) <= area.right &&
                        max(py, prevY) >= area.top && min(py, prevY) <= area.bottom
                    ) {
                        outline.add(prevX.toFloat(), prevY.toFloat(), px.toFloat(), py.toFloat())
                    }
                    prevX = px
                    prevY = py
                }
                path.close()
            }
            val maskBitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8)
            try {
                Canvas(maskBitmap).apply { clipRect(area) }.drawPath(path, Paint().apply { color = 0xFF000000.toInt() })
                val bytes = java.nio.ByteBuffer.allocate(maskBitmap.rowBytes * size)
                maskBitmap.copyPixelsToBuffer(bytes)
                val raw = bytes.array()
                val row = maskBitmap.rowBytes
                val mask = BooleanArray(size * size) { k -> raw[(k / size) * row + k % size].toInt() != 0 }
                if (mask.none { it } && outline.size == 0) return null
                return Land(mask, path, outline, area, size)
            } finally {
                maskBitmap.recycle()
            }
        }

        private fun boldIndex(k: Int, stride: Int): Boolean {
            if (stride <= 1) return true
            val l = look.levels[k]
            if (l.depth <= 1e-9) return true
            val step = look.spec.boldEvery * stride
            val r = l.depth / step
            return abs(r - Math.round(r)) < 1e-6
        }

        private fun textPaints(u: Float, sizeDp: Float): Pair<Paint, Paint> {
            val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = sizeDp * u
                color = argb(if (look.dusk) 0xE6E6E6 else 0x333333)
                textAlign = Paint.Align.CENTER
            }
            val halo = Paint(fill).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.6f * u
                strokeJoin = Paint.Join.ROUND
                color = argb(if (look.dusk) 0x202020 else 0xFFFFFF)
            }
            return fill to halo
        }

        /** Depths along the lines drawn, spaced out and kept clear of each other and the tile's edges. */
        private fun drawLabels(canvas: Canvas, segs: Array<FloatList>, drawn: BooleanArray, size: Int, u: Float, land: Land?) {
            val (fill, halo) = textPaints(u, 10.5f)
            val placed = ArrayList<RectF>()
            val gap = 230f * u
            val edge = 26f * u
            val reach = 10f * u
            for (k in look.levels.indices) {
                if (!drawn[k]) continue
                val level = look.levels[k]
                if (level.depth <= 1e-9) continue   // the water's edge: a "0" says nothing
                val s = segs[k]
                var since = gap * 0.5f
                var i = 0
                while (i < s.size) {
                    val x1 = s.data[i]; val y1 = s.data[i + 1]; val x2 = s.data[i + 2]; val y2 = s.data[i + 3]
                    i += 4
                    since += hypot(x2 - x1, y2 - y1)
                    if (since < gap) continue
                    val cx = (x1 + x2) / 2
                    val cy = (y1 + y2) / 2
                    if (cx < edge || cy < edge || cx > size - edge || cy > size - edge) continue
                    if (land != null && land.at(cx, cy)) continue
                    val angle = directionNear(s, cx, cy, reach) ?: continue
                    val text = level.label
                    val half = fill.measureText(text) / 2 + 2 * u
                    val box = RectF(cx - half, cy - half, cx + half, cy + half)
                    if (placed.any { RectF.intersects(it, box) }) continue
                    placed += box
                    since = 0f
                    canvas.save()
                    canvas.rotate(angle, cx, cy)
                    val baseline = cy + fill.textSize * 0.35f
                    canvas.drawText(text, cx, baseline, halo)
                    canvas.drawText(text, cx, baseline, fill)
                    canvas.restore()
                }
            }
        }

        /** The way the line runs near ([cx], [cy]), in degrees, kept upright; null where it is too short to tell. */
        private fun directionNear(s: FloatList, cx: Float, cy: Float, reach: Float): Float? {
            var sxx = 0.0; var syy = 0.0; var sxy = 0.0; var n = 0
            var i = 0
            val r2 = reach * reach
            while (i < s.size) {
                val mx = (s.data[i] + s.data[i + 2]) / 2 - cx
                val my = (s.data[i + 1] + s.data[i + 3]) / 2 - cy
                if (mx * mx + my * my <= r2) {
                    val dx = (s.data[i + 2] - s.data[i]).toDouble()
                    val dy = (s.data[i + 3] - s.data[i + 1]).toDouble()
                    // Direction from the segments themselves (doubled angle, so opposite ways agree).
                    sxx += dx * dx; syy += dy * dy; sxy += dx * dy
                    n++
                }
                i += 4
            }
            if (n < 3) return null
            var deg = Math.toDegrees(0.5 * atan2(2 * sxy, sxx - syy)).toFloat()
            if (deg > 90) deg -= 180
            if (deg < -90) deg += 180
            return deg
        }

        private fun drawSoundings(canvas: Canvas, grid: FloatArray, w: Int, margin: Int, size: Int, u: Float) {
            val (fill, halo) = textPaints(u, 9.5f)
            val patch = (size / SOUNDINGS_ACROSS).coerceAtLeast(16)
            val perMetre = look.spec.unit.perMetre
            for (s in soundings(grid, w, margin, size, patch)) {
                val text = ChartLevels.soundingLabel(-s.height * perMetre)
                val half = fill.measureText(text) / 2 + u
                val px = (s.x / patch) * patch
                val py = (s.y / patch) * patch
                // Kept inside its own square, so it never runs into the next tile.
                val cx = s.x.toFloat().coerceIn(px + half, px + patch - half)
                val cy = s.y.toFloat().coerceIn(py + fill.textSize * 0.7f, py + patch - fill.textSize * 0.4f)
                canvas.drawText(text, cx, cy + fill.textSize * 0.35f, halo)
                canvas.drawText(text, cx, cy + fill.textSize * 0.35f, fill)
            }
        }
    }

    /** A growing list of floats: line ends, four to a segment. */
    class FloatList {
        var data = FloatArray(256)
        var size = 0
        fun add(a: Float, b: Float, c: Float, d: Float) {
            if (size + 4 > data.size) data = data.copyOf(data.size * 2)
            data[size] = a; data[size + 1] = b; data[size + 2] = c; data[size + 3] = d
            size += 4
        }
        fun length(): Double {
            var total = 0.0
            var i = 0
            while (i < size) {
                total += hypot((data[i + 2] - data[i]).toDouble(), (data[i + 3] - data[i + 1]).toDouble())
                i += 4
            }
            return total
        }
    }

    private fun argb(rgb: Int): Int = 0xFF000000.toInt() or rgb

    private fun encode(bitmap: Bitmap): ByteArray {
        val stream = ByteArrayOutputStream()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            bitmap.compress(Bitmap.CompressFormat.WEBP_LOSSLESS, WEBP_EFFORT, stream)
        } else {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
        }
        return stream.toByteArray()
    }

    /** Lines closer together than this (dp) are too tight to read: there the chart leaves some out. */
    const val MIN_SPACING_DP = 6f
    private const val SOUNDINGS_ACROSS = 5

    /** On the sea side of the coastline, ground higher than this (metres) is land the coastline missed, not drying ground. */
    private const val DRY_LAND_METRES = 2f

    /** Water shallower than this (metres) gets no sounding: it would only read 0. */
    const val EDGE_METRES = 0.05f
    private const val RECENT_TILES = 48
    private const val DEFAULT_SIZE = 512
    private const val WEBP_EFFORT = 25
}
