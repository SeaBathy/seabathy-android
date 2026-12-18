package au.opendepth.app.fishing

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Pieces the structure finder and the channel finder share: a grid of depths
 * averaged down to a size a phone works through quickly, box sums for ring
 * means, the seabed's ordinary roughness and the step its depths are rounded
 * to. Depths are metres, negative down; NaN is no depth.
 */
internal object SeabedGrid {

    /**
     * [values] averaged in blocks of [factor] cells a side to [w] by [h].
     * [topAt] and [bottomAt], when asked for, say which cell of [values] is the
     * shallowest and deepest in each block (-1 where none).
     */
    class Blocks(val z: FloatArray, val w: Int, val h: Int, val factor: Int, val topAt: IntArray?, val bottomAt: IntArray?)

    /**
     * Averages [values] ([cols] to a row) down to at most [maxSide] cells a
     * side. Land and drying banks (0 and above) and NaN count as no depth; a
     * block mostly without depths is left out, so the edge of the depths stays
     * where it is.
     */
    fun blockAverage(values: FloatArray, cols: Int, rows: Int, maxSide: Int, extremes: Boolean): Blocks {
        val f = max(1, ceil(max(cols, rows).toDouble() / maxSide).toInt())
        val w = (cols + f - 1) / f
        val h = (rows + f - 1) / f
        val z = FloatArray(w * h) { Float.NaN }
        val topAt = if (extremes) IntArray(w * h) { -1 } else null
        val bottomAt = if (extremes) IntArray(w * h) { -1 } else null
        for (bj in 0 until h) {
            for (bi in 0 until w) {
                var sum = 0.0
                var n = 0
                var total = 0
                var hi = Float.NEGATIVE_INFINITY
                var lo = Float.POSITIVE_INFINITY
                for (y in bj * f until min(rows, (bj + 1) * f)) {
                    for (x in bi * f until min(cols, (bi + 1) * f)) {
                        total++
                        val at = y * cols + x
                        val v = values[at]
                        // No depth, or land and drying banks: not seabed.
                        if (v.isNaN() || v >= 0f) continue
                        sum += v
                        n++
                        if (v > hi) {
                            hi = v
                            topAt?.set(bj * w + bi, at)
                        }
                        if (v < lo) {
                            lo = v
                            bottomAt?.set(bj * w + bi, at)
                        }
                    }
                }
                if (n > 0 && n * 2 >= total) z[bj * w + bi] = (sum / n).toFloat()
            }
        }
        return Blocks(z, w, h, f, topAt, bottomAt)
    }

    /** Box sums of the depths and of how many cells have one, for ring means in a few steps. */
    class Table(z: FloatArray, private val w: Int, private val h: Int) {
        private val sums = DoubleArray((w + 1) * (h + 1))
        private val counts = IntArray((w + 1) * (h + 1))

        init {
            for (j in 0 until h) {
                var rowSum = 0.0
                var rowCount = 0
                for (i in 0 until w) {
                    val v = z[j * w + i]
                    if (!v.isNaN()) {
                        rowSum += v
                        rowCount++
                    }
                    val k = (j + 1) * (w + 1) + i + 1
                    sums[k] = sums[k - (w + 1)] + rowSum
                    counts[k] = counts[k - (w + 1)] + rowCount
                }
            }
        }

        /** Sum and count over columns [i0]..[i1] and rows [j0]..[j1], clipped to the grid. */
        fun box(i0: Int, j0: Int, i1: Int, j1: Int): Pair<Double, Int> {
            val a = max(0, i0)
            val b = max(0, j0)
            val c = min(w - 1, i1)
            val d = min(h - 1, j1)
            if (c < a || d < b) return 0.0 to 0
            val s = sums[(d + 1) * (w + 1) + c + 1] - sums[b * (w + 1) + c + 1] - sums[(d + 1) * (w + 1) + a] + sums[b * (w + 1) + a]
            val n = counts[(d + 1) * (w + 1) + c + 1] - counts[b * (w + 1) + c + 1] - counts[(d + 1) * (w + 1) + a] + counts[b * (w + 1) + a]
            return s to n
        }

        /**
         * The mean depth of the square ring from [inner] to [outer] cells
         * round (i, j), or null when fewer than [cover] of its cells (counting
         * those off the grid) have a depth: at the edge of the depths the
         * ring is mostly unknown, and a mean of what's left would mislead.
         */
        fun ringMean(i: Int, j: Int, inner: Int, outer: Int, cover: Double): Double? {
            val (so, no) = box(i - outer, j - outer, i + outer, j + outer)
            val (si, ni) = box(i - inner + 1, j - inner + 1, i + inner - 1, j + inner - 1)
            val n = no - ni
            val full = (2 * outer + 1) * (2 * outer + 1) - (2 * inner - 1) * (2 * inner - 1)
            if (n <= 0 || n < cover * full) return null
            return (so - si) / n
        }

        /** The mean of a rectangle, or null when fewer than [cover] of its cells have a depth. */
        fun mean(i0: Int, j0: Int, i1: Int, j1: Int, cover: Double): Double? {
            val (s, n) = box(i0, j0, i1, j1)
            val full = (i1 - i0 + 1) * (j1 - j0 + 1)
            if (n <= 0 || n < cover * full) return null
            return s / n
        }
    }

    /**
     * The seabed's ordinary roughness: the robust spread (1.4826 times the
     * median absolute value) of how far each cell sits from the mean of the
     * ring [inner]..[outer] cells round it. 0 on a plane, or with no depths.
     */
    fun roughness(z: FloatArray, w: Int, h: Int, table: Table, inner: Int, outer: Int, cover: Double): Double {
        val spread = FloatArray(w * h)
        var count = 0
        for (j in 0 until h) {
            for (i in 0 until w) {
                val v = z[j * w + i]
                if (v.isNaN()) continue
                table.ringMean(i, j, inner, outer, cover)?.let { mean -> spread[count++] = abs(v - mean).toFloat() }
            }
        }
        return if (count == 0) 0.0 else 1.4826 * median(spread, count)
    }

    /**
     * The step the depths are rounded to (1 for whole metres), or 0 when they
     * aren't: the smallest difference between neighbours, over a sample.
     */
    fun roundingStep(values: FloatArray, cols: Int, rows: Int): Double {
        var smallest = Double.POSITIVE_INFINITY
        val step = max(1, (cols * rows) / 50_000)
        var at = 0
        while (at < values.size - 1) {
            if ((at + 1) % cols != 0) {
                val a = values[at]
                val b = values[at + 1]
                if (!a.isNaN() && !b.isNaN()) {
                    val d = abs(a - b).toDouble()
                    if (d > 1e-3 && d < smallest) smallest = d
                }
            }
            at += step
        }
        // Finer than 5 cm is no rounding worth allowing for.
        return if (smallest.isFinite() && smallest >= 0.05) smallest else 0.0
    }

    /** The middle of the first [count] of [values] (the upper one of two). */
    fun median(values: FloatArray, count: Int): Double {
        val copy = values.copyOf(count)
        copy.sort()
        return copy[count / 2].toDouble()
    }
}
