package au.opendepth.app.map

import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Spot soundings for a chart: the shallowest water in each patch of the
 * depth grid, written as a number where it is, as on a paper chart. The
 * map shows the shallowest first where they crowd, and more as it zooms
 * in. Pure Kotlin, unit-tested on the JVM.
 */
object ChartSoundings {

    /** One sounding: where it is in the grid (cells) and its depth in metres (positive down). */
    class Sounding(val x: Double, val y: Double, val depthMetres: Double)

    /** About the most soundings one chart gets. */
    const val MAX_SOUNDINGS = 3000

    /** The side of the square patches that gives about [most] of them over a grid of [cols] by [rows]. */
    fun blockFor(cols: Int, rows: Int, most: Int = MAX_SOUNDINGS): Int =
        max(4, ceil(sqrt(cols.toDouble() * rows / most.coerceAtLeast(1))).toInt())

    /**
     * The shallowest water in each [block] by [block] patch of [values]
     * (heights, negative below the surface, NaN for none): one sounding a
     * patch, at its cell. Ground above the surface and patches with no
     * water get none, nor water deeper than [deepestMetres].
     */
    fun pick(values: FloatArray, cols: Int, rows: Int, block: Int, deepestMetres: Double = Double.POSITIVE_INFINITY): List<Sounding> {
        require(values.size == cols * rows) { "values do not fill the grid" }
        val step = block.coerceAtLeast(1)
        val out = ArrayList<Sounding>()
        var by = 0
        while (by < rows) {
            var bx = 0
            while (bx < cols) {
                var best = -1
                var bestHeight = Float.NEGATIVE_INFINITY
                for (y in by until minOf(rows, by + step)) {
                    for (x in bx until minOf(cols, bx + step)) {
                        val i = y * cols + x
                        val v = values[i]
                        // Water only: heights below zero.
                        if (v.isNaN() || v >= 0f) continue
                        if (v > bestHeight) {
                            bestHeight = v
                            best = i
                        }
                    }
                }
                if (best >= 0 && -bestHeight <= deepestMetres) {
                    out += Sounding((best % cols).toDouble(), (best / cols).toDouble(), -bestHeight.toDouble())
                }
                bx += step
            }
            by += step
        }
        return out
    }
}
