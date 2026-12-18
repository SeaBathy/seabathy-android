package au.opendepth.app.map

import au.opendepth.app.geotiff.DepthHistogram
import au.opendepth.app.geotiff.LightDirection
import au.opendepth.app.model.DepthRampSettings
import au.opendepth.app.model.GeoBounds
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The arithmetic of colours that follow the screen ([ScreenRampFollower]):
 * the depth range that fits the depths on screen, whether it is worth
 * changing to, and where Auto lights the relief from. Pure and
 * Android-free, so it is unit-tested on the JVM.
 */
object ScreenRampFit {

    /** Depths on screen, [cols] to a row, north row first, with a cell's size on the ground in metres. */
    class Cells(val values: FloatArray, val cols: Int, val rows: Int, val cellX: Double, val cellY: Double)

    /** Under this span the range is fitted to the half metre rather than the metre. */
    const val HALF_METRES_UNDER = 10.0

    /** The narrowest range fitted: a near-flat screen would otherwise turn its noise into bands. */
    const val MIN_SPAN = 1.0

    /** An end moves only when it would move more than this share of the range in use. */
    const val CHANGE_SHARE = 0.15

    /** Left out at the deep end, as when fitting to a whole layer. */
    private const val DEEP_TAIL = 0.01

    /**
     * The cells of [grid] under [part] of the chart (the screen), without
     * the margin round it. [cellX]/[cellY] are a cell's size in metres. Null
     * when that is less than two cells each way.
     */
    fun cellsWithin(grid: DepthContours.Grid, part: GeoBounds, cellX: Double, cellY: Double): Cells? {
        val p = grid.placement
        val c0 = floor(p.col(part.west)).toInt().coerceIn(0, grid.cols - 1)
        val c1 = ceil(p.col(part.east)).toInt().coerceIn(0, grid.cols - 1)
        val r0 = floor(p.row(part.north)).toInt().coerceIn(0, grid.rows - 1)
        val r1 = ceil(p.row(part.south)).toInt().coerceIn(0, grid.rows - 1)
        val cols = c1 - c0 + 1
        val rows = r1 - r0 + 1
        if (cols < 2 || rows < 2) return null
        val values = FloatArray(cols * rows)
        for (r in 0 until rows) {
            System.arraycopy(grid.values, (r0 + r) * grid.cols + c0, values, r * cols, cols)
        }
        return Cells(values, cols, rows, cellX, cellY)
    }

    /**
     * The range, shallow end first, that fits [values] (metres, negative
     * below sea level, NaN for none): as "Fit to this layer's depths" fits
     * a whole layer ([OverlayLayerController.fitRange]: the deepest 1% left
     * out, and the shallow end at the surface when there is land on
     * screen), to the whole metre, or the half metre on a screen spanning
     * under [HALF_METRES_UNDER]. Null with no depths, or all one depth.
     */
    fun fitRange(values: FloatArray): Pair<Double, Double>? {
        val histogram = DepthHistogram.of(values) ?: return null
        val whole = OverlayLayerController.fitRange(histogram.highest, histogram.lowest, histogram)
        val (shallow, deep) = if (whole.first - whole.second >= HALF_METRES_UNDER) {
            whole
        } else {
            // The same, to the half metre.
            val tail = histogram.percentile(DEEP_TAIL)
            val deepest = if (tail.isFinite() && histogram.highest - tail >= 1.0) tail else histogram.lowest
            val deepEnd = floor(deepest * 2) / 2
            val shallowEnd = (ceil(histogram.highest * 2) / 2).let { if (deepEnd < 0.0) min(it, 0.0) else it }
            shallowEnd to deepEnd
        }
        if (!shallow.isFinite() || !deep.isFinite()) return null
        return if (shallow - deep >= MIN_SPAN) shallow to deep else shallow to shallow - MIN_SPAN
    }

    /**
     * True when moving from the range in use ([shallow] to [deep]) to
     * [fitted] is worth a redraw: either end moves more than [CHANGE_SHARE]
     * of the range in use. Smaller changes are let be, so the colours don't
     * shift at every small pan.
     */
    fun worthChanging(shallow: Double, deep: Double, fitted: Pair<Double, Double>): Boolean {
        val span = max(abs(shallow - deep), 0.1)
        return abs(fitted.first - shallow) > CHANGE_SHARE * span || abs(fitted.second - deep) > CHANGE_SHARE * span
    }

    /**
     * [ramp] as it should be for the depths on screen, [cells]: the range
     * refitted when it fits the screen and the change is worth making, and
     * the light turned when it is Auto (see [LightDirection.next]).
     * Unchanged when neither follows the screen.
     */
    fun refit(ramp: DepthRampSettings, cells: Cells): DepthRampSettings {
        var out = ramp
        if (ramp.fitToScreen) {
            val fitted = fitRange(cells.values)
            if (fitted != null && worthChanging(ramp.shallowMetres, ramp.deepMetres, fitted)) {
                out = out.copy(shallowMetres = fitted.first, deepMetres = fitted.second)
            }
        }
        // With the shading off there is no light to turn: nothing would look different.
        if (ramp.lightAuto && ramp.hillshadeExaggeration > 0.0) {
            val raw = LightDirection.deepeningBearing(cells.values, cells.cols, cells.rows, cells.cellX, cells.cellY)
            val light = LightDirection.next(ramp.lightDegrees, raw)
            if (light != ramp.lightDegrees) out = out.copy(lightFrom = light)
        }
        return out
    }

    /**
     * A change from the colours sheet ([sheet]) as it should go on the
     * layer, whose colours are [current]. The sheet doesn't hear of every
     * refit at once: while the range follows the screen it keeps the range
     * last fitted, and while the light is Auto, the direction last worked
     * out (the sheet turns following off when a range or light is picked).
     */
    fun fromSheet(current: DepthRampSettings?, sheet: DepthRampSettings): DepthRampSettings {
        if (current == null) return sheet
        var out = sheet
        if (sheet.fitToScreen && current.fitToScreen) {
            out = out.copy(shallowMetres = current.shallowMetres, deepMetres = current.deepMetres)
        }
        if (sheet.lightAuto && current.lightAuto) out = out.copy(lightFrom = current.lightFrom)
        return out
    }

    /**
     * What the open colours sheet ([sheet]) shows once the layer is refitted
     * to [refitted]: the range while the sheet still fits it to the screen,
     * the light while it is still Auto. A range set or a light picked in the
     * sheet meanwhile (handed on to the layer a moment after a drag), and
     * the rest of the sheet, stay as they are: following is not put back on.
     */
    fun toSheet(sheet: DepthRampSettings, refitted: DepthRampSettings): DepthRampSettings {
        var out = sheet
        if (sheet.fitToScreen && refitted.fitToScreen) {
            out = out.copy(shallowMetres = refitted.shallowMetres, deepMetres = refitted.deepMetres)
        }
        if (sheet.lightAuto && refitted.lightAuto) out = out.copy(lightFrom = refitted.lightFrom)
        return out
    }

    /**
     * Where a layer's colours were last fitted: the chart's view then, and
     * the colours they were given.
     */
    data class Seen(
        val west: Double,
        val south: Double,
        val east: Double,
        val north: Double,
        val zoom: Double,
        val ramp: DepthRampSettings
    ) {
        /**
         * True when the chart has moved on from [last] enough to fit again:
         * any move, or while it follows the boat ([followingBoat]; it comes
         * to rest every second or two), a move of a third of the screen or
         * half a zoom level.
         */
        fun movedOnFrom(last: Seen, followingBoat: Boolean): Boolean {
            if (followingBoat) {
                val width = last.east - last.west
                val height = last.north - last.south
                val dx = abs((east + west) / 2 - (last.east + last.west) / 2)
                val dy = abs((north + south) / 2 - (last.north + last.south) / 2)
                return dx >= width / 3 || dy >= height / 3 || abs(zoom - last.zoom) >= 0.5
            }
            return abs(west - last.west) > SAME_DEGREES || abs(east - last.east) > SAME_DEGREES ||
                abs(south - last.south) > SAME_DEGREES || abs(north - last.north) > SAME_DEGREES ||
                abs(zoom - last.zoom) > SAME_ZOOM
        }
    }

    /** Closer than these the chart has not moved: about a centimetre, a hundredth of a zoom level. */
    private const val SAME_DEGREES = 1e-7
    private const val SAME_ZOOM = 0.01
}
