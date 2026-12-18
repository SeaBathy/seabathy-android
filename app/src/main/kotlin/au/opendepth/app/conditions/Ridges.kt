package au.opendepth.app.conditions

import kotlin.math.atan2
import kotlin.math.cos

/**
 * Ridge lines through a grid: where a magnitude (how fast something changes) peaks across the
 * way it changes, joined up into lines. Found the way edges are found in pictures: each cell is
 * kept only where it is the peak across the ridge, lines start at strong cells and run on
 * through weaker ones touching them, and each patch is then taken end to end. For the front lines
 * ([FrontLines]). Pure Kotlin, unit-tested.
 */
object Ridges {

    /**
     * The ridge lines of [magnitude] on [grid], as lng, lat pairs of cell middles. [dirX] and
     * [dirY] point across the ridge (the way the value rises, east and north, per km). A line
     * starts at a cell of at least [high] and runs on through cells of at least [low]; lines of
     * fewer than [minCells] cells are dropped. Cells within one cell of a blank (land, cloud,
     * the grid's edge) are never part of a line, so a coast or a cloud's edge is not a ridge.
     */
    fun ridges(
        grid: GeoGrid, magnitude: DoubleArray, dirX: DoubleArray, dirY: DoubleArray,
        high: Double, low: Double, minCells: Int
    ): List<DoubleArray> = chains(grid, magnitude, dirX, dirY, high, low, minCells).map { points(grid, it) }

    /** The cells' middles as lng, lat pairs. */
    fun points(grid: GeoGrid, cells: IntArray): DoubleArray {
        val out = DoubleArray(cells.size * 2)
        for (k in cells.indices) {
            out[2 * k] = grid.lngs[cells[k] % grid.cols]
            out[2 * k + 1] = grid.lats[cells[k] / grid.cols]
        }
        return out
    }

    /** As [ridges], each line as the cells ([GeoGrid.index]) it runs through, in order. */
    fun chains(
        grid: GeoGrid, magnitude: DoubleArray, dirX: DoubleArray, dirY: DoubleArray,
        high: Double, low: Double, minCells: Int
    ): List<IntArray> {
        val rows = grid.rows
        val cols = grid.cols
        val n = grid.size
        require(magnitude.size == n && dirX.size == n && dirY.size == n) { "ridge grid size" }
        if (rows < 3 || cols < 3 || !(high > 0) || !(low > 0)) return emptyList()

        // 1. The peaks across the ridge, among cells with no blank round them.
        val peak = BooleanArray(n)
        for (r in 1 until rows - 1) {
            val latStep = (grid.lats[r + 1] - grid.lats[r - 1]) / 2
            val lngScale = cos(Math.toRadians(grid.lats[r])).coerceAtLeast(0.01)
            for (c in 1 until cols - 1) {
                val i = grid.index(r, c)
                val m = magnitude[i]
                if (!(m >= low) || !clearOfBlanks(grid, magnitude, r, c)) continue
                // The change per step of this grid, so the neighbours compared are the ones across the ridge.
                val lngStep = (grid.lngs[c + 1] - grid.lngs[c - 1]) / 2
                val across = dirX[i] * lngStep * lngScale
                val up = dirY[i] * latStep
                if (!across.isFinite() || !up.isFinite() || (across == 0.0 && up == 0.0)) continue
                var angle = Math.toDegrees(atan2(up, across))
                if (angle < 0) angle += 180.0
                val dr: Int
                val dc: Int
                when {
                    angle < 22.5 || angle >= 157.5 -> { dr = 0; dc = 1 }
                    angle < 67.5 -> { dr = 1; dc = 1 }
                    angle < 112.5 -> { dr = 1; dc = 0 }
                    else -> { dr = 1; dc = -1 }
                }
                val ahead = magnitude[grid.index(r + dr, c + dc)]
                val behind = magnitude[grid.index(r - dr, c - dc)]
                // Of two equal cells side by side the first is kept, so a ridge between them is one cell wide.
                if (m >= ahead && m > behind) peak[i] = true
            }
        }

        // 2. From each strong peak, on through the peaks touching it (corners too).
        val edge = BooleanArray(n)
        val stack = IntArray(n)
        for (i in 0 until n) {
            if (!peak[i] || edge[i] || magnitude[i] < high) continue
            edge[i] = true
            var top = 0
            stack[top++] = i
            while (top > 0) {
                val j = stack[--top]
                val r = j / cols
                val c = j % cols
                for (dr in -1..1) for (dc in -1..1) {
                    val rr = r + dr
                    val cc = c + dc
                    if (rr < 0 || cc < 0 || rr >= rows || cc >= cols) continue
                    val k = grid.index(rr, cc)
                    if (peak[k] && !edge[k]) {
                        edge[k] = true
                        stack[top++] = k
                    }
                }
            }
        }

        // 3. Into lines: each patch of touching cells gives its longest run end to end. The cells
        // beside that line go with it, so a stretch two cells wide gives one line, not two side by
        // side; what is left (a branch) is taken the same way, until the pieces are too short.
        val left = edge
        val hops = IntArray(n) { -1 }
        val from = IntArray(n)
        val queue = IntArray(n)
        val touched = ArrayList<Int>()
        /** Fills [hops] out from [start] through [left] cells; the farthest cell reached. */
        fun spread(start: Int): Int {
            for (t in touched) hops[t] = -1
            touched.clear()
            var head = 0
            var tail = 0
            queue[tail++] = start
            hops[start] = 0
            from[start] = -1
            touched += start
            var far = start
            while (head < tail) {
                val j = queue[head++]
                if (hops[j] > hops[far]) far = j
                val r = j / cols
                val c = j % cols
                for (dr in -1..1) for (dc in -1..1) {
                    if (dr == 0 && dc == 0) continue
                    val rr = r + dr
                    val cc = c + dc
                    if (rr < 0 || cc < 0 || rr >= rows || cc >= cols) continue
                    val k = grid.index(rr, cc)
                    if (!left[k] || hops[k] >= 0) continue
                    hops[k] = hops[j] + 1
                    from[k] = j
                    touched += k
                    queue[tail++] = k
                }
            }
            return far
        }
        val out = ArrayList<IntArray>()
        var i = 0
        // Every cell before [i] is done, so what is left of a patch is always at [i] or after it.
        while (i < n) {
            if (!left[i]) {
                i++
                continue
            }
            val end = spread(spread(i))
            val line = IntArray(hops[end] + 1)
            var k = end
            for (p in line.size - 1 downTo 0) {
                line[p] = k
                k = from[k]
            }
            if (line.size >= minCells) {
                out += line
                for (cell in line) {
                    val r = cell / cols
                    val c = cell % cols
                    for (dr in -1..1) for (dc in -1..1) {
                        val rr = r + dr
                        val cc = c + dc
                        if (rr in 0 until rows && cc in 0 until cols) left[grid.index(rr, cc)] = false
                    }
                }
            } else {
                // The patch's longest run is too short: so is the rest of it.
                for (t in touched) left[t] = false
            }
        }
        return out
    }

    /** No blank cell round [r]/[c], and not on the grid's edge. */
    private fun clearOfBlanks(grid: GeoGrid, magnitude: DoubleArray, r: Int, c: Int): Boolean {
        if (r < 1 || c < 1 || r >= grid.rows - 1 || c >= grid.cols - 1) return false
        for (dr in -1..1) for (dc in -1..1) if (!magnitude[grid.index(r + dr, c + dc)].isFinite()) return false
        return true
    }
}
