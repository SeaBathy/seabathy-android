package au.opendepth.app.map

import au.opendepth.app.model.RoutePoint
import au.opendepth.app.nav.DistanceUnit
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.util.GeoMath
import java.util.Locale
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/**
 * The seabed along a line of [RoutePoint]s (a measured line, a route leg or a whole route), read
 * from the depth layers shown: evenly spaced samples, where each leg ends, the shallowest point,
 * the steepest slope and how much of the line has depths. Pure Kotlin, unit-tested; the sampling
 * reads the layers, so [build] is called off the main thread.
 */
class DepthProfile(
    /** Distance of each sample from the start, metres, rising to [totalM]. */
    val distancesM: DoubleArray,
    /**
     * Depth below the depths' datum at each sample, metres, positive down (a drying height is
     * negative); NaN where no layer answered. On a long line, the shallowest read nearest the sample.
     */
    val depthsM: DoubleArray,
    val lats: DoubleArray,
    val lngs: DoubleArray,
    /** Distance from the start to the end of each leg, metres; the last is [totalM]. */
    val legEndsM: DoubleArray,
    val totalM: Double,
    /** The least depth found and where, or null with no depths at all. */
    val shallowest: Point?,
    /** The steepest slope between neighbouring depths, degrees; null with fewer than two side by side. */
    val steepestDeg: Double?,
    /** The share of the line read that has a depth, 0..1. */
    val coveredFraction: Double
) {
    /** A sample: its depth (positive down), position and distance along the line. */
    data class Point(val depthM: Double, val lat: Double, val lng: Double, val distanceM: Double)

    /** A depth layer to read, with its name and credit for the captions. [sample] gives metres, negative down, or null. */
    class Layer(val name: String, val credit: String, val sample: (lat: Double, lng: Double) -> Double?)

    /** The greatest depth found, or null with none. */
    val deepestM: Double?
        get() = depthsM.filter { it.isFinite() }.maxOrNull()

    /**
     * The line over the graph: "2.30 nm · 4.1–28.0 m · steepest 12°", the length in the distance
     * unit, the depths in the depth unit ("dries 0.4 m to 28.0 m" over drying ground). Null with no depths.
     */
    fun summary(units: NavUnits): String? {
        val shallow = shallowest?.depthM ?: return null
        val deep = deepestM ?: return null
        val format = NavFormat(units)
        val per = units.depth.perMetre
        val range = when {
            abs(deep - shallow) * per < 0.05 -> format.depth(shallow)
            shallow >= 0 -> String.format(Locale.US, "%.1f–%.1f %s", shallow * per, deep * per, units.depth.label)
            else -> "${format.depth(shallow)} to ${format.depth(deep)}"
        }
        val steep = steepestDeg?.let { String.format(Locale.US, " · steepest %.0f°", it) }.orEmpty()
        return "${format.distance(totalM / GeoMath.METRES_PER_NM)} · $range$steep"
    }

    /** "1.24 nm · 8.6 m": the distance along the line and the depth at sample [index]. */
    fun readout(index: Int, units: NavUnits): String {
        val format = NavFormat(units)
        val depth = depthsM[index]
        return "${format.distance(distancesM[index] / GeoMath.METRES_PER_NM)} · ${if (depth.isFinite()) format.depth(depth) else "no survey"}"
    }

    /** The sample nearest [distanceM] along the line. */
    fun indexNear(distanceM: Double): Int {
        if (distancesM.isEmpty()) return -1
        var lo = 0
        var hi = distancesM.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (distancesM[mid] <= distanceM) lo = mid else hi = mid
        }
        return if (abs(distancesM[hi] - distanceM) < abs(distanceM - distancesM[lo])) hi else lo
    }

    /**
     * The stretches where the seabed is shallower than [limitM] (positive down), as start and end
     * distances: from the first sample above it to the last, each sample standing for the line up to
     * half way to its neighbours. Samples with no depth end a stretch.
     */
    fun shallowerThan(limitM: Double): List<ClosedFloatingPointRange<Double>> {
        val out = ArrayList<ClosedFloatingPointRange<Double>>()
        var start = -1
        val n = depthsM.size
        fun edge(i: Int, before: Boolean): Double = when {
            before -> if (i == 0) 0.0 else (distancesM[i - 1] + distancesM[i]) / 2
            else -> if (i == n - 1) totalM else (distancesM[i] + distancesM[i + 1]) / 2
        }
        for (i in 0 until n) {
            val shallow = depthsM[i].isFinite() && depthsM[i] < limitM
            if (shallow && start < 0) start = i
            if (!shallow && start >= 0) {
                out += edge(start, true)..edge(i - 1, false)
                start = -1
            }
        }
        if (start >= 0) out += edge(start, true)..edge(n - 1, false)
        return out
    }

    companion object {
        const val MAX_SAMPLES = 400
        const val MIN_SPACING_M = 5.0

        /** A long line is read this often (as the route card's least depth is, RouteDepthCheck.compute) ... */
        const val READ_SPACING_M = 25.0

        /** ... up to this many reads in all. */
        const val MAX_READS = 4000

        /**
         * Samples the line through [points] at [maxSamples] or fewer evenly spaced places, at least
         * [minSpacingM] apart (a line shorter than that gets its two ends), reading [depthAt]
         * (metres, negative down, null for no data) at each. A line longer than the samples can
         * cover every [READ_SPACING_M] is read that often (up to [MAX_READS]), each sample taking
         * the shallowest read nearest it: a shoal narrower than the samples' spacing still shows,
         * and the least depth agrees with the route and measure cards'. Null for fewer than two
         * points or a line of no length.
         */
        fun build(
            points: List<RoutePoint>,
            maxSamples: Int = MAX_SAMPLES,
            minSpacingM: Double = MIN_SPACING_M,
            depthAt: (lat: Double, lng: Double) -> Double?
        ): DepthProfile? {
            if (points.size < 2) return null
            // Leg lengths as the route depth check measures them, so the two agree.
            val legM = DoubleArray(points.size - 1) { i ->
                GeoMath.distanceNm(points[i].lat to points[i].lng, points[i + 1].lat to points[i + 1].lng) * GeoMath.METRES_PER_NM
            }
            val legEnds = DoubleArray(legM.size)
            var sum = 0.0
            for (i in legM.indices) {
                sum += legM[i]
                legEnds[i] = sum
            }
            val total = sum
            if (!(total > 0.0)) return null
            val byLength = floor(total / minSpacingM).toLong() + 1
            val n = max(2, min(maxSamples.toLong(), byLength).toInt())
            val reads = max(n, min(MAX_READS.toLong(), floor(total / READ_SPACING_M).toLong() + 1).toInt())

            val distances = DoubleArray(n) { k -> if (k == n - 1) total else total * k / (n - 1) }
            val depths = DoubleArray(n) { Double.NaN }
            val lats = DoubleArray(n)
            val lngs = DoubleArray(n)
            val drawn = Walker(points, legM, legEnds)
            for (k in 0 until n) {
                drawn.moveTo(distances[k])
                lats[k] = drawn.lat
                lngs[k] = drawn.lng
            }
            val read = Walker(points, legM, legEnds)
            var covered = 0
            var shallowest: Point? = null
            for (r in 0 until reads) {
                val d = if (r == reads - 1) total else total * r / (reads - 1)
                read.moveTo(d)
                val height = depthAt(read.lat, read.lng)?.takeIf { it.isFinite() } ?: continue
                covered++
                val depth = -height + 0.0
                // The sample nearest this read (the same one when the line is read only at the samples).
                val k = Math.round(r.toDouble() * (n - 1) / (reads - 1)).toInt()
                if (depths[k].isNaN() || depth < depths[k]) depths[k] = depth
                if (shallowest == null || depth < shallowest.depthM) shallowest = Point(depth, read.lat, read.lng, d)
            }
            return DepthProfile(
                distancesM = distances,
                depthsM = depths,
                lats = lats,
                lngs = lngs,
                legEndsM = legEnds,
                totalM = total,
                shallowest = shallowest,
                steepestDeg = steepestDegrees(distances, depths),
                coveredFraction = covered.toDouble() / reads
            )
        }

        /** Walks the line through [points] to places at rising distances from its start. */
        private class Walker(
            private val points: List<RoutePoint>,
            private val legM: DoubleArray,
            private val legEnds: DoubleArray
        ) {
            private var leg = 0
            private var legStart = 0.0
            var lat = points[0].lat
                private set
            var lng = points[0].lng
                private set

            fun moveTo(d: Double) {
                // The leg this distance falls on (legs of no length are passed over).
                while (leg < legM.size - 1 && d > legEnds[leg]) {
                    legStart = legEnds[leg]
                    leg++
                }
                val from = points[leg]
                val to = points[leg + 1]
                val t = if (legM[leg] > 0) ((d - legStart) / legM[leg]).coerceIn(0.0, 1.0) else 1.0
                lat = from.lat + (to.lat - from.lat) * t
                lng = from.lng + (to.lng - from.lng) * t
            }
        }

        /**
         * The steepest slope along the line, degrees. Layers are read at the nearest cell, so
         * samples closer than a cell repeat its depth and then step to the next: each run of equal
         * depths counts as one point at its middle, and slopes are taken between those, never
         * across a gap with no depth. Null with fewer than two depths side by side.
         */
        fun steepestDegrees(distances: DoubleArray, depths: DoubleArray): Double? {
            var best: Double? = null
            var lastX = Double.NaN
            var lastY = Double.NaN
            var i = 0
            val n = depths.size
            while (i < n) {
                if (!depths[i].isFinite()) {
                    lastX = Double.NaN
                    i++
                    continue
                }
                var j = i
                while (j + 1 < n && depths[j + 1] == depths[i]) j++
                val x = (distances[i] + distances[j]) / 2
                val y = depths[i]
                if (j > i) best = best ?: 0.0
                if (lastX.isFinite() && x > lastX) {
                    best = max(best ?: 0.0, abs(y - lastY) / (x - lastX))
                }
                lastX = x
                lastY = y
                i = j + 1
            }
            return best?.let { Math.toDegrees(atan(it)) }
        }

        /** The depth from the first of [layers] (top first) that has one at [lat]/[lng], marking that layer in [used]. */
        fun firstAnswer(layers: List<Layer>, lat: Double, lng: Double, used: BooleanArray): Double? {
            for (i in layers.indices) {
                val v = runCatching { layers[i].sample(lat, lng) }.getOrNull()?.takeIf { it.isFinite() } ?: continue
                used[i] = true
                return v
            }
            return null
        }

        /**
         * The unit for the distance along a profile of [totalM] in the user's [unit], and metres to
         * it: nautical miles, kilometres or miles, or for a short line metres (feet for miles).
         */
        fun distanceAxis(totalM: Double, unit: DistanceUnit): Pair<String, Double> = when (unit) {
            DistanceUnit.NAUTICAL_MILES -> if (totalM >= 0.1 * GeoMath.METRES_PER_NM) "nm" to 1 / GeoMath.METRES_PER_NM else "m" to 1.0
            DistanceUnit.KILOMETRES -> if (totalM >= 1000.0) "km" to 1 / 1000.0 else "m" to 1.0
            DistanceUnit.STATUTE_MILES -> if (totalM >= 0.1 * METRES_PER_MILE) "mi" to 1 / METRES_PER_MILE else "ft" to FEET_PER_METRE
        }

        private const val METRES_PER_MILE = 1609.344
        private const val FEET_PER_METRE = 3.280840
    }
}
