package au.opendepth.app.geotiff

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max

/**
 * Where to light the relief from with "Light from: Auto": from the deep
 * water on screen. Lit from the deep side, a slope rising to the shore faces
 * the light, and ridges and reefs on it read as raised rather than sunk.
 *
 * Fits one flat plane through the water on screen (least squares) and takes
 * the way it tilts down. Pure and Android-free, so it is unit-tested on the JVM.
 */
object LightDirection {

    /** Flatter than this (2 m in a kilometre) the seabed has no deep side to speak of. */
    const val MIN_SLOPE = 0.002

    /** Fewer water cells than this on screen are too few to say. */
    const val MIN_CELLS = 50

    /** At most this many cells a side are looked at: enough for a plane. */
    const val MAX_SIDE = 200

    /** Directions are whole compass points: 45, 90 ... 360. */
    const val STEP = 45

    /** A new direction is taken only when the seabed turns at least this far from the one in use. */
    const val TURN_DEGREES = 30.0

    /**
     * The compass bearing (above 0, to 360; clockwise from north) in which
     * the water on screen deepens, or null when it is too flat or there is
     * too little of it. [values] are depths in metres, negative below sea
     * level, [cols] to a row, north row first, NaN for none; land (0 and
     * above) is left out. [cellX]/[cellY] are a cell's width and height in
     * metres.
     */
    fun deepeningBearing(values: FloatArray, cols: Int, rows: Int, cellX: Double, cellY: Double): Double? {
        if (cols < 2 || rows < 2 || values.size < cols * rows || !(cellX > 0.0) || !(cellY > 0.0)) return null
        val stride = max(1, ceil(max(cols, rows) / MAX_SIDE.toDouble()).toInt())

        // Two passes, about the middle, so big coordinates don't swamp the sums.
        var n = 0
        var sumX = 0.0
        var sumY = 0.0
        var sumZ = 0.0
        forEachWater(values, cols, rows, stride) { c, r, v ->
            n++
            sumX += c * cellX
            sumY -= r * cellY
            sumZ += v
        }
        if (n < MIN_CELLS) return null
        val meanX = sumX / n
        val meanY = sumY / n
        val meanZ = sumZ / n
        var xx = 0.0
        var yy = 0.0
        var xy = 0.0
        var xz = 0.0
        var yz = 0.0
        forEachWater(values, cols, rows, stride) { c, r, v ->
            // East and north from the middle, in metres; depth from the mean.
            val x = c * cellX - meanX
            val y = -r * cellY - meanY
            val z = v - meanZ
            xx += x * x
            yy += y * y
            xy += x * y
            xz += x * z
            yz += y * z
        }
        val det = xx * yy - xy * xy
        // All the water in one line: no plane through it.
        if (!(det > 1e-9 * xx * yy) || !det.isFinite()) return null
        // The plane's rise eastward and northward, metres a metre.
        val east = (yy * xz - xy * yz) / det
        val north = (xx * yz - xy * xz) / det
        if (!(hypot(east, north) >= MIN_SLOPE)) return null
        // Depths fall (grow more negative) down the slope: against the rise.
        val bearing = Math.toDegrees(atan2(-east, -north))
        return if (bearing <= 0.0) bearing + 360.0 else bearing
    }

    /** [bearing] to the nearest compass point of [STEP] degrees, north as 360. */
    fun snap(bearing: Double): Int {
        val snapped = (floor(bearing / STEP + 0.5).toInt() * STEP).mod(360)
        return if (snapped == 0) 360 else snapped
    }

    /** The compass point the water on screen deepens towards, or null; see [deepeningBearing]. */
    fun fromScreen(values: FloatArray, cols: Int, rows: Int, cellX: Double, cellY: Double): Int? =
        deepeningBearing(values, cols, rows, cellX, cellY)?.let(::snap)

    /**
     * The light to use next, given the one in use ([current] degrees; 0
     * is the usual north-west) and the screen's [raw] bearing of deepening
     * (null to keep the light as it is). It changes only when the nearest
     * compass point differs and the seabed has turned [TURN_DEGREES] or
     * more from the light in use, so a seabed tilted half-way between two
     * points doesn't flick the light back and forth as the chart moves.
     */
    fun next(current: Int, raw: Double?): Int {
        val now = if (current in 1..360) current else au.opendepth.app.model.DepthRampSettings.DEFAULT_LIGHT_DEGREES
        if (raw == null || !raw.isFinite()) return now
        val snapped = snap(raw)
        if (snapped == now) return now
        return if (angleBetween(raw, now.toDouble()) >= TURN_DEGREES) snapped else now
    }

    /** The smaller angle between two bearings, 0 to 180 degrees. */
    fun angleBetween(a: Double, b: Double): Double {
        val d = abs((a - b).mod(360.0))
        return if (d > 180.0) 360.0 - d else d
    }

    private inline fun forEachWater(values: FloatArray, cols: Int, rows: Int, stride: Int, block: (c: Int, r: Int, v: Double) -> Unit) {
        var r = 0
        while (r < rows) {
            var c = 0
            val row = r * cols
            while (c < cols) {
                val v = values[row + c]
                // Land and no-data are not the seabed.
                if (!v.isNaN() && v < 0f) block(c, r, v.toDouble())
                c += stride
            }
            r += stride
        }
    }
}
