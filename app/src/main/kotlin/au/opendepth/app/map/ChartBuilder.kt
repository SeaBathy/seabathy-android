package au.opendepth.app.map

import au.opendepth.app.gdal.GdalTileSource
import au.opendepth.app.geotiff.DepthSource
import au.opendepth.app.model.ChartSpec
import au.opendepth.app.model.GeoBounds
import java.io.BufferedWriter
import java.io.File
import java.io.OutputStreamWriter
import kotlin.math.max
import kotlin.math.min

/**
 * Makes a chart from a grid of depths, to a [ChartSpec]: works out its
 * lines and colours ([ChartLevels]), traces them ([ChartGeometry]), picks
 * soundings ([ChartSoundings]) and writes the lot as one GeoJSON file the
 * map draws ([ChartLayers]). Nothing is shipped or downloaded: the chart
 * comes only from the user's own depth layer.
 *
 * Runs off the main thread; pure Kotlin, so it is tested on the JVM.
 */
object ChartBuilder {

    /** Thrown inside a build when [build]'s `cancelled` says so. */
    class Stopped : RuntimeException("stopped")

    class Result(val bounds: GeoBounds, val lines: Int, val areas: Int, val soundings: Int, val points: Int)

    /**
     * The most grid cells a side a chart is traced from: more only uses
     * more memory and time. Room for a whole layer held in memory (1600 a
     * side) at full detail, as [DepthContours.gridFromCells] halves a grid
     * that does not fit.
     */
    const val MAX_SIDE = 1700

    /** The most line points one chart keeps; past this the lines are simplified harder, then it gives up. */
    const val MAX_POINTS = 400_000

    /** The most map tiles of a large survey read for a chart of what is on screen. */
    const val MAX_TILES = 64

    /**
     * The depths a chart of [source] is made from: the whole layer, or with
     * [part] the part of it on screen. A large survey's part on screen is
     * read from its tiles, as finely as [MAX_TILES] of them allow (no finer
     * than [maxTileZoom]); anything else from its own cells. Can read the
     * file: off the main thread. Null when there is too little to use.
     */
    fun gridFor(source: DepthSource, part: GeoBounds?, maxTileZoom: Int, cancelled: () -> Boolean = { false }): DepthContours.Grid? {
        if (part == null || source !is GdalTileSource) {
            return DepthContours.gridFromCells(source.previewGrid(), part ?: source.bounds, maxSide = MAX_SIDE, margin = 0.0)
        }
        val tiles = DepthContours.tilesUnder(part, maxTileZoom.coerceAtLeast(0), maxTiles = MAX_TILES)
        val size = source.colourTileSize
        return DepthContours.gridFromTiles(tiles, size, maxSide = MAX_SIDE) { x, y ->
            if (cancelled() || source.isClosed) throw Stopped()
            runCatching { source.tileDepths(tiles.z, x, y, size) }.getOrNull()
        }
    }

    /**
     * Makes the chart of [grid] to [spec] and writes it to [out]. [cellMetres]
     * is the size of a grid cell. [progress] hears what it is doing (and how
     * far, 0 to 1, when known); [cancelled] is asked now and then, and a
     * build it stops throws [Stopped] and leaves no file. A setting that
     * cannot make a chart throws [ChartLevels.SpecError].
     */
    fun build(
        grid: DepthContours.Grid,
        specIn: ChartSpec,
        cellMetres: Double,
        out: File,
        progress: (String, Double?) -> Unit = { _, _ -> },
        cancelled: () -> Boolean = { false }
    ): Result {
        val spec = specIn.normalised()
        val check = { if (cancelled()) throw Stopped() }
        val perMetre = spec.unit.perMetre
        var low = Float.POSITIVE_INFINITY
        var high = Float.NEGATIVE_INFINITY
        for (v in grid.values) {
            if (v.isNaN()) continue
            if (v < low) low = v
            if (v > high) high = v
        }
        if (low > high) throw ChartLevels.SpecError("There are no depths in this area")
        if (low >= 0f) throw ChartLevels.SpecError("There is no water in this area")
        val shallowest = -high * perMetre
        val deepest = -low * perMetre

        val plan = ChartLevels.plan(spec, shallowest, deepest)
        if (plan.levels.isEmpty() && plan.bands.size <= 1) {
            throw ChartLevels.SpecError("Nothing to draw with these settings: no lines fall within the depths here")
        }

        progress("Smoothing the depths", null)
        check()
        val heights = smoothed(grid.values, grid.cols, grid.rows, passes = when (spec.smoothing) { 0 -> 0; 1 -> 1; else -> 3 })
        // Deepest first: the surface takes heights going up.
        val levels = plan.levels.sortedByDescending { it.depth }
        val levelHeights = DoubleArray(levels.size) { -levels[it].depth / perMetre }
        val surface = ChartGeometry.Surface(heights, grid.cols, grid.rows, levelHeights)

        val minDip = if (spec.leaveOutDipsMetres > 0 && cellMetres > 0) {
            val across = spec.leaveOutDipsMetres / cellMetres
            max(1.0, across * across)
        } else {
            1.0
        }
        progress("Tracing the lines", 0.0)
        val traced = ChartGeometry.trace(surface, minDip, check) { f -> progress("Tracing the lines", f * 0.6) }

        var tolerance = when (spec.smoothing) { 0 -> 0.15; 1 -> 0.3; else -> 0.5 }
        var simple = ChartGeometry.simplified(traced, tolerance)
        var tries = 0
        while (pointsOf(simple) > MAX_POINTS && tries < 4) {
            check()
            tolerance *= 2
            simple = ChartGeometry.simplified(traced, tolerance)
            tries++
        }
        if (pointsOf(simple) > MAX_POINTS) {
            throw ChartLevels.SpecError("Too much detail for one chart. Pick a wider line spacing, more smoothing or a smaller area")
        }

        // Colour areas: one set, or for fine lines that wait until zoomed in, a set on the bold lines for zoomed out too.
        class AreaSet(val zoom: Int, val bands: List<ChartLevels.ColourBand>)
        val sets = when {
            plan.bands.size <= 1 && plan.bands.all { it.colour == null } -> emptyList()
            plan.zoomedOutBands != null -> listOf(AreaSet(ZOOMED_OUT, plan.zoomedOutBands), AreaSet(ZOOMED_IN, plan.bands))
            else -> listOf(AreaSet(ALL_ZOOMS, plan.bands))
        }
        class Area(val zoom: Int, val colour: Int, val polygons: List<ChartGeometry.Polygon>)
        val areas = ArrayList<Area>()
        sets.forEachIndexed { n, set ->
            progress("Colouring the water", 0.6 + 0.3 * n / sets.size)
            val edges = set.bands.filter { it.from.isFinite() }
                .mapNotNull { band -> levels.indexOfFirst { kotlin.math.abs(it.depth - band.from) < 1e-6 }.takeIf { it >= 0 } }
                .distinct().sorted().toIntArray()
            val bands = ChartGeometry.bands(simple, edges, check)
            bands.forEachIndexed { j, polygons ->
                if (polygons.isEmpty()) return@forEachIndexed
                // A depth inside band j: between its two edges, or just past the first or last.
                val depth = when {
                    edges.isEmpty() -> 0.0
                    j == 0 -> levels[edges[0]].depth + 1e-3
                    j == edges.size -> levels[edges[edges.size - 1]].depth - 1e-3
                    else -> (levels[edges[j - 1]].depth + levels[edges[j]].depth) / 2
                }
                val colour = ChartLevels.colourAt(set.bands, depth) ?: return@forEachIndexed
                areas += Area(set.zoom, colour, polygons)
            }
        }

        val soundings = if (spec.soundings) {
            val deepestShown = if (spec.onlyWithinLines && (spec.linesFrom > 0 || spec.linesTo > 0)) {
                plan.levels.lastOrNull()?.depth?.div(perMetre) ?: Double.POSITIVE_INFINITY
            } else {
                Double.POSITIVE_INFINITY
            }
            // The depths as they are in the file, not smoothed: a sounding is the shallowest there is.
            ChartSoundings.pick(grid.values, grid.cols, grid.rows, ChartSoundings.blockFor(grid.cols, grid.rows), deepestShown)
        } else {
            emptyList()
        }

        progress("Saving the chart", 0.95)
        check()
        val placement = grid.placement
        val part = File(out.parentFile, out.name + ".part")
        out.parentFile?.mkdirs()
        var lineCount = 0
        try {
            BufferedWriter(OutputStreamWriter(part.outputStream(), Charsets.UTF_8), 1 shl 16).use { w ->
                val writer = Writer(w, placement)
                w.write("""{"type":"FeatureCollection","features":[""")
                var first = true
                fun next() {
                    if (!first) w.write(",")
                    first = false
                }
                for (area in areas) {
                    check()
                    next()
                    w.write("""{"type":"Feature","properties":{"k":"a","c":"${ChartLevels.hex(area.colour)}","z":${area.zoom}},""")
                    w.write(""""geometry":{"type":"MultiPolygon","coordinates":[""")
                    area.polygons.forEachIndexed { p, polygon ->
                        if (p > 0) w.write(",")
                        w.write("[")
                        writer.ring(polygon.outer)
                        for (hole in polygon.holes) {
                            w.write(",")
                            writer.ring(hole)
                        }
                        w.write("]")
                    }
                    w.write("]}}")
                }
                levels.forEachIndexed { k, level ->
                    for (chain in simple.chains[k]) {
                        if (chain.points < 2) continue
                        next()
                        lineCount++
                        w.write("""{"type":"Feature","properties":{"k":"l","t":"${level.label}","d":${ChartLevels.label(level.depth)},""")
                        w.write(""""b":${level.bold},"f":${level.fine},"s":${level.safety}},""")
                        w.write(""""geometry":{"type":"LineString","coordinates":""")
                        writer.line(chain.xy, chain.closed)
                        w.write("}}")
                    }
                    if (k % 16 == 0) check()
                }
                for (s in soundings) {
                    next()
                    val depth = s.depthMetres * perMetre
                    w.write("""{"type":"Feature","properties":{"k":"s","t":"${ChartLevels.soundingLabel(depth)}","d":${ChartLevels.label(depth)}},""")
                    w.write(""""geometry":{"type":"Point","coordinates":""")
                    writer.point(s.x, s.y)
                    w.write("}}")
                }
                w.write("]}")
            }
            check()
            if (out.exists() && !out.delete()) throw java.io.IOException("Could not replace ${out.name}")
            if (!part.renameTo(out)) throw java.io.IOException("Could not save ${out.name}")
        } finally {
            part.delete()
        }

        val west = min(placement.lng(0.0), placement.lng(grid.cols - 1.0))
        val east = max(placement.lng(0.0), placement.lng(grid.cols - 1.0))
        val south = min(placement.lat(0.0), placement.lat(grid.rows - 1.0))
        val north = max(placement.lat(0.0), placement.lat(grid.rows - 1.0))
        return Result(GeoBounds(west, south, east, north), lineCount, areas.sumOf { it.polygons.size }, soundings.size, pointsOf(simple))
    }

    /** Colour areas shown at every zoom, only zoomed out, or only zoomed in (see [ChartLayers]). */
    const val ALL_ZOOMS = 0
    const val ZOOMED_OUT = 1
    const val ZOOMED_IN = 2

    private fun pointsOf(traced: ChartGeometry.Traced): Int = traced.chains.sumOf { level -> level.sumOf { it.points } }

    /**
     * [values] smoothed [passes] times with a light 3 x 3 average (cells
     * with no depth stay so), never deeper than they were: a shoal keeps
     * its height, so smoothing can only make water look shallower.
     */
    fun smoothed(values: FloatArray, cols: Int, rows: Int, passes: Int): FloatArray {
        if (passes <= 0) return values
        var current = values
        repeat(passes) {
            val next = FloatArray(current.size)
            for (y in 0 until rows) {
                for (x in 0 until cols) {
                    val i = y * cols + x
                    val c = current[i]
                    if (c.isNaN()) {
                        next[i] = Float.NaN
                        continue
                    }
                    var sum = 0.0
                    var weights = 0.0
                    for (dy in -1..1) {
                        val yy = y + dy
                        if (yy < 0 || yy >= rows) continue
                        for (dx in -1..1) {
                            val xx = x + dx
                            if (xx < 0 || xx >= cols) continue
                            val v = current[yy * cols + xx]
                            if (v.isNaN()) continue
                            val w = (if (dx == 0) 2.0 else 1.0) * (if (dy == 0) 2.0 else 1.0)
                            sum += v * w
                            weights += w
                        }
                    }
                    next[i] = max((sum / weights).toFloat(), values[i])
                }
            }
            current = next
        }
        return current
    }

    /** Writes grid coordinates as longitude, latitude to six places (about 10 cm). */
    private class Writer(private val w: BufferedWriter, private val placement: DepthContours.Placement) {
        private val buffer = StringBuilder(32)

        fun point(x: Double, y: Double) {
            buffer.setLength(0)
            buffer.append('[')
            degrees(placement.lng(x))
            buffer.append(',')
            degrees(placement.lat(y))
            buffer.append(']')
            w.write(buffer.toString())
        }

        /** A polygon ring, closed by repeating its first point as GeoJSON wants. */
        fun ring(xy: DoubleArray) = line(xy, closed = true)

        fun line(xy: DoubleArray, closed: Boolean) {
            w.write("[")
            val n = xy.size / 2
            for (i in 0 until n) {
                if (i > 0) w.write(",")
                point(xy[2 * i], xy[2 * i + 1])
            }
            if (closed && n > 0) {
                w.write(",")
                point(xy[0], xy[1])
            }
            w.write("]")
        }

        private fun degrees(value: Double) {
            var scaled = Math.round(value * 1e6)
            if (scaled < 0) {
                buffer.append('-')
                scaled = -scaled
            }
            buffer.append(scaled / 1_000_000).append('.')
            val fraction = scaled % 1_000_000
            var divisor = 100_000L
            while (divisor > 0) {
                buffer.append('0' + ((fraction / divisor) % 10).toInt())
                divisor /= 10
            }
        }
    }
}
