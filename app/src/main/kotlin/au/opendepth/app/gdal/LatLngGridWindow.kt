package au.opendepth.app.gdal

import au.opendepth.app.model.GeoBounds
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * A north-up latitude/longitude grid, [cols] x [rows] cells over [bounds],
 * laid over a raster whose own pixels aren't one: a projected survey
 * (UTM/MGA) is turned and stretched against the lines of latitude and
 * longitude, and a raster stored south-up runs the other way. Labelling the
 * raster's own pixels with a latitude/longitude box put a big UTM survey
 * hundreds of metres off in 3D and in shared charts.
 *
 * Each cell's centre is placed in the raster exactly every [SAMPLE_STEP]
 * cells and by interpolation in between, as [TileWindow] does for map
 * tiles. The part of the raster needed is [sourceX]..+[sourceWidth] by
 * [sourceY]..+[sourceHeight] native pixels, read at [readWidth] x
 * [readHeight]. Plain sums, so it is unit-tested on the JVM.
 */
internal class LatLngGridWindow private constructor(
    val bounds: GeoBounds,
    val cols: Int,
    val rows: Int,
    val sourceX: Int,
    val sourceY: Int,
    val sourceWidth: Int,
    val sourceHeight: Int,
    val readWidth: Int,
    val readHeight: Int,
    /** Grid nodes across and down: one every [SAMPLE_STEP] cells, and one on the far edge. */
    private val nodesAcross: Int,
    private val nodesDown: Int,
    private val nodeCol: DoubleArray,
    private val nodeRow: DoubleArray
) {
    /** Cells as read for each native pixel: 1 at full detail, less when the read is thinned. */
    private val scaleX: Double = readWidth.toDouble() / sourceWidth
    private val scaleY: Double = readHeight.toDouble() / sourceHeight

    /**
     * The grid's values, north row first: each cell takes the value of
     * [decoded] (the window as read, [readWidth] x [readHeight]) its centre
     * falls in, NaN where it falls off the raster ([nativeWidth] by
     * [nativeHeight]).
     */
    fun resample(decoded: FloatArray, nativeWidth: Int, nativeHeight: Int): FloatArray {
        val out = FloatArray(cols * rows) { Float.NaN }
        val n = nodesAcross
        for (row in 0 until rows) {
            val y = row + 0.5
            val j = floor(y / SAMPLE_STEP).toInt().coerceIn(0, nodesDown - 2)
            val y0 = j * SAMPLE_STEP
            // The last nodes sit on the far edge, nearer than a whole step.
            val ty = (y - y0) / (min(y0 + SAMPLE_STEP, rows) - y0)
            for (col in 0 until cols) {
                val x = col + 0.5
                val i = floor(x / SAMPLE_STEP).toInt().coerceIn(0, n - 2)
                val x0 = i * SAMPLE_STEP
                val tx = (x - x0) / (min(x0 + SAMPLE_STEP, cols) - x0)
                val a = j * n + i
                val b = a + 1
                val c = a + n
                val d = c + 1
                val nativeCol = (nodeCol[a] * (1 - tx) + nodeCol[b] * tx) * (1 - ty) +
                    (nodeCol[c] * (1 - tx) + nodeCol[d] * tx) * ty
                val nativeRow = (nodeRow[a] * (1 - tx) + nodeRow[b] * tx) * (1 - ty) +
                    (nodeRow[c] * (1 - tx) + nodeRow[d] * tx) * ty
                if (nativeCol < 0.0 || nativeRow < 0.0 || nativeCol >= nativeWidth || nativeRow >= nativeHeight) continue
                val readCol = floor((nativeCol - sourceX) * scaleX).toInt()
                val readRow = floor((nativeRow - sourceY) * scaleY).toInt()
                if (readCol !in 0 until readWidth || readRow !in 0 until readHeight) continue
                out[row * cols + col] = decoded[readRow * readWidth + readCol]
            }
        }
        return out
    }

    companion object {
        /**
         * The grid over [area] at the survey's own detail or coarser (at most
         * [maxDim] cells along the longer side), never finer. [toPixel] gives
         * the raster's (column, row) at a latitude/longitude: the projection,
         * then the raster's geotransform. Null when [area] misses the raster
         * ([nativeWidth] by [nativeHeight]) or spans less than two of its
         * cells either way.
         */
        fun plan(
            area: GeoBounds,
            maxDim: Int,
            nativeWidth: Int,
            nativeHeight: Int,
            toPixel: (lat: Double, lng: Double) -> DoubleArray
        ): LatLngGridWindow? {
            val spanLng = area.east - area.west
            val spanLat = area.north - area.south
            if (!(spanLng > 0.0) || !(spanLat > 0.0) || nativeWidth < 1 || nativeHeight < 1) return null

            // How many survey cells the area spans, along its middle lines.
            val midLat = (area.north + area.south) / 2
            val midLng = (area.west + area.east) / 2
            val west = toPixel(midLat, area.west)
            val east = toPixel(midLat, area.east)
            val north = toPixel(area.north, midLng)
            val south = toPixel(area.south, midLng)
            val across = hypot(east[0] - west[0], east[1] - west[1])
            val down = hypot(south[0] - north[0], south[1] - north[1])
            if (!across.isFinite() || !down.isFinite() || across <= 0.0 || down <= 0.0) return null

            val scale = min(1.0, maxDim.coerceAtLeast(2) / max(across, down))
            val cols = max(2, (across * scale).roundToInt())
            val rows = max(2, (down * scale).roundToInt())

            val nodesAcross = ceil(cols.toDouble() / SAMPLE_STEP).toInt() + 1
            val nodesDown = ceil(rows.toDouble() / SAMPLE_STEP).toInt() + 1
            val nodeCol = DoubleArray(nodesAcross * nodesDown)
            val nodeRow = DoubleArray(nodesAcross * nodesDown)
            var minCol = Double.POSITIVE_INFINITY
            var maxCol = Double.NEGATIVE_INFINITY
            var minRow = Double.POSITIVE_INFINITY
            var maxRow = Double.NEGATIVE_INFINITY
            for (j in 0 until nodesDown) {
                val lat = area.north - min(j * SAMPLE_STEP, rows).toDouble() / rows * spanLat
                for (i in 0 until nodesAcross) {
                    val lng = area.west + min(i * SAMPLE_STEP, cols).toDouble() / cols * spanLng
                    val pixel = toPixel(lat, lng)
                    if (!pixel[0].isFinite() || !pixel[1].isFinite()) return null
                    val k = j * nodesAcross + i
                    nodeCol[k] = pixel[0]
                    nodeRow[k] = pixel[1]
                    minCol = min(minCol, pixel[0]); maxCol = max(maxCol, pixel[0])
                    minRow = min(minRow, pixel[1]); maxRow = max(maxRow, pixel[1])
                }
            }
            if (maxCol <= 0.0 || minCol >= nativeWidth || maxRow <= 0.0 || minRow >= nativeHeight) return null

            val sourceX = floor(minCol).toInt().coerceIn(0, nativeWidth - 1)
            val sourceY = floor(minRow).toInt().coerceIn(0, nativeHeight - 1)
            val sourceWidth = ceil(maxCol).toInt().coerceIn(sourceX + 1, nativeWidth) - sourceX
            val sourceHeight = ceil(maxRow).toInt().coerceIn(sourceY + 1, nativeHeight) - sourceY
            if (sourceWidth < 2 || sourceHeight < 2) return null

            // About one value read per grid cell (GDAL picks them, using overviews if it has them).
            val colsPerCell = across / cols
            val rowsPerCell = down / rows
            val readWidth = if (colsPerCell <= 1.0) sourceWidth else ceil(sourceWidth / colsPerCell).toInt().coerceIn(1, sourceWidth)
            val readHeight = if (rowsPerCell <= 1.0) sourceHeight else ceil(sourceHeight / rowsPerCell).toInt().coerceIn(1, sourceHeight)
            return LatLngGridWindow(
                area, cols, rows,
                sourceX, sourceY, sourceWidth, sourceHeight, readWidth, readHeight,
                nodesAcross, nodesDown, nodeCol, nodeRow
            )
        }
    }
}
