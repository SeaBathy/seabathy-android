package au.opendepth.app.conditions

import kotlin.math.max
import kotlin.math.sqrt

/**
 * The flow lines' trail segments as triangles, for one Canvas.drawVertices
 * call a frame instead of thousands of stroked lines.
 *
 * A stroked, anti-aliased line wider than a pixel has no fast path in the
 * graphics library: each one is turned into a path of its own and drawn on
 * its own, so 600 specks with 11 segments each meant some 6,600 separate
 * draws, 15 times a second. Here each segment is three strips across its
 * width: a solid core and a one-pixel fade either side, which is what
 * anti-aliasing draws, and the ends reach half the width past the points,
 * as the round caps did. Plain arithmetic, unit-tested.
 */
class FlowStrokes(capacity: Int) {

    /** Segments the arrays hold. */
    val capacity: Int = capacity.coerceIn(0, MAX_SEGMENTS)

    /** x, y per vertex: [VERTICES] per segment. */
    val vertices = FloatArray(this.capacity * VERTICES * 2)

    /** ARGB per vertex. */
    val colors = IntArray(this.capacity * VERTICES)

    /** The triangles: [INDICES] per segment, the same pattern for each. */
    val indices = ShortArray(this.capacity * INDICES).also { out ->
        for (s in 0 until this.capacity) {
            val v = s * VERTICES
            for (k in PATTERN.indices) out[s * INDICES + k] = (v + PATTERN[k]).toShort()
        }
    }

    /** Segments added since [clear]. */
    var size = 0
        private set

    fun clear() {
        size = 0
    }

    /**
     * Adds the segment from ([x0], [y0]) to ([x1], [y1]), [width] pixels
     * wide, in white at [alpha] (0-255). A segment of no length, or one past
     * [capacity], is left out.
     */
    fun add(x0: Float, y0: Float, x1: Float, y1: Float, width: Float, alpha: Int) {
        if (size >= capacity) return
        val dx = x1 - x0
        val dy = y1 - y0
        val length = sqrt(dx * dx + dy * dy)
        if (length < 1e-3f) return
        val ux = dx / length
        val uy = dy / length
        // Across the line (n) and along it (cap: half the width past each end, as a round cap reaches).
        val nx = -uy
        val ny = ux
        val half = width / 2f
        val core = max(0f, half - 0.5f)
        val outer = half + 0.5f
        val ax = x0 - ux * half
        val ay = y0 - uy * half
        val bx = x1 + ux * half
        val by = y1 + uy * half
        val p = size * VERTICES * 2
        across(p, ax, ay, nx, ny, core, outer)
        across(p + 8, bx, by, nx, ny, core, outer)
        val solid = (alpha.coerceIn(0, 255) shl 24) or 0xFFFFFF
        val clear = 0x00FFFFFF
        val c = size * VERTICES
        for (end in 0..1) {
            colors[c + end * 4] = clear
            colors[c + end * 4 + 1] = solid
            colors[c + end * 4 + 2] = solid
            colors[c + end * 4 + 3] = clear
        }
        size++
    }

    /** The four points across the line at one end ([ex], [ey]), from [p] in [vertices]. */
    private fun across(p: Int, ex: Float, ey: Float, nx: Float, ny: Float, core: Float, outer: Float) {
        vertices[p] = ex + nx * outer
        vertices[p + 1] = ey + ny * outer
        vertices[p + 2] = ex + nx * core
        vertices[p + 3] = ey + ny * core
        vertices[p + 4] = ex - nx * core
        vertices[p + 5] = ey - ny * core
        vertices[p + 6] = ex - nx * outer
        vertices[p + 7] = ey - ny * outer
    }

    /** Values (two per vertex) to draw for the segments added: drawVertices' vertexCount. */
    val vertexCount: Int get() = size * VERTICES * 2

    /** Indices to draw for the segments added. */
    val indexCount: Int get() = size * INDICES

    companion object {
        /** Per segment: four across the width at each end. */
        const val VERTICES = 8
        /** Per segment: three strips, two triangles each. */
        const val INDICES = 18
        /** Vertex numbers must fit a 16-bit index. */
        const val MAX_SEGMENTS = 65_536 / VERTICES

        /** Strips outer-core, core-core, core-outer: ends 0-3 at the start, 4-7 at the end. */
        private val PATTERN = intArrayOf(0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6)
    }
}
