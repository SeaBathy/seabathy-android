package au.opendepth.app.conditions

import au.opendepth.app.nav.TemperatureUnit
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Front lines: where sea temperature or chlorophyll changes sharply, drawn as one line along the
 * sharpest change (not two lines either side of a band, as a threshold would), and graded by
 * how much the water differs across it. Worked out on the phone from a saved satellite picture.
 * Pure Kotlin, unit-tested.
 */
object FrontLines {

    enum class Kind { TEMP, CHL }

    enum class Grade(val rank: Int, val word: String) {
        MAJOR(1, "major"), MEDIUM(2, "medium"), MINOR(3, "minor")
    }

    /**
     * One front: [points] as lng, lat pairs, and [delta], the difference across it: °C, warm
     * side less cold side; for chlorophyll how many times as much there is on the green side.
     */
    class Front(val kind: Kind, val points: DoubleArray, val grade: Grade, val delta: Double) {
        val size: Int get() = points.size / 2
    }

    /**
     * The fronts in [sat] (sea temperature in °C for [Kind.TEMP], chlorophyll in mg/m³ for
     * [Kind.CHL]) inside [south]..[north], [west]..[east]: majors first, at most [MAX_FRONTS].
     */
    fun find(
        sat: SatelliteGrid, kind: Kind,
        south: Double = Double.NEGATIVE_INFINITY, west: Double = Double.NEGATIVE_INFINITY,
        north: Double = Double.POSITIVE_INFINITY, east: Double = Double.POSITIVE_INFINITY
    ): List<Front> {
        val g = sat.grid
        if (g.rows < 5 || g.cols < 5) return emptyList()
        // Kept inside the area (the grid can reach past it); chlorophyll on a log scale, as its colours are.
        val raw = FloatArray(g.size) { i ->
            val lat = g.lats[i / g.cols]
            val lng = g.lngs[i % g.cols]
            val v = sat.values[i]
            when {
                lat < south || lat > north || lng < west || lng > east -> Float.NaN
                kind == Kind.CHL -> if (v > 0f) log10(v) else Float.NaN
                else -> v
            }
        }
        val smooth = Contours.smooth(g, raw, if (g.size > SMOOTH_TWICE_CELLS) 2 else 1)
        val grad = gradient(g, smooth)
        val magnitude = DoubleArray(g.size) { hypot(grad.east[it], grad.north[it]) }
        val floor = if (kind == Kind.TEMP) MIN_TEMP_PER_KM else MIN_CHL_PER_KM
        val high = max(floor, percentile(magnitude, STRONGEST_SHARE) ?: return emptyList())

        val midLat = (g.south + g.north) / 2
        val latKm = (g.north - g.south) / (g.rows - 1) * KM_PER_DEG
        val lngKm = (g.east - g.west) / (g.cols - 1) * KM_PER_DEG * cos(Math.toRadians(midLat)).coerceAtLeast(0.01)
        val cellKm = (latKm + lngKm) / 2
        if (!(cellKm > 0)) return emptyList()
        val minCells = ceil(MIN_LENGTH_KM / cellKm).toInt().coerceAtLeast(3)
        val reachKm = max(REACH_CELLS * max(latKm, lngKm), REACH_KM)
        val tolerance = 0.5 * min(latKm, lngKm) / KM_PER_DEG

        val out = ArrayList<Front>()
        for (chain in Ridges.chains(g, magnitude, grad.east, grad.north, high, high / 2, minCells)) {
            val deltas = DoubleArray(chain.size) { k -> across(g, raw, grad, chain[k], reachKm) }
            // Where one side is land, cloud or past the area, the difference can't be told: the line breaks there.
            var from = 0
            while (from < chain.size) {
                if (deltas[from].isNaN()) {
                    from++
                    continue
                }
                var to = from
                while (to < chain.size && !deltas[to].isNaN()) to++
                if (to - from >= minCells) {
                    val median = median(deltas, from, to)
                    val delta = if (kind == Kind.CHL) 10.0.pow(median) else median
                    grade(kind, delta)?.let { grade ->
                        val points = Ridges.points(g, chain.copyOfRange(from, to))
                        out += Front(kind, simplify(Contours.rounded(points, 2), tolerance), grade, delta)
                    }
                }
                from = to
            }
        }
        return out.sortedWith(compareBy<Front> { it.grade.rank }.thenByDescending { it.size }).take(MAX_FRONTS)
    }

    /** The grade of a front [delta] across (°C, or the chlorophyll ratio); null when too slight to show. */
    fun grade(kind: Kind, delta: Double): Grade? {
        val limits = if (kind == Kind.TEMP) TEMP_GRADES else CHL_GRADES
        return when {
            delta >= limits[0] -> Grade.MAJOR
            delta >= limits[1] -> Grade.MEDIUM
            delta >= limits[2] -> Grade.MINOR
            else -> null
        }
    }

    /** The map's label, on major fronts only: "1.4°" (the difference in [unit]) or "×2.3"; "" for the rest. */
    fun label(front: Front, unit: TemperatureUnit): String = if (front.grade != Grade.MAJOR) "" else when (front.kind) {
        Kind.TEMP -> String.format(Locale.US, "%.1f°", unit.ofDifference(front.delta))
        Kind.CHL -> String.format(Locale.US, "×%.1f", front.delta)
    }

    /** The map's kind for [front] ([ContourKinds.FRONTS]): "front1" to "front3", "chl1" to "chl3", major to minor. */
    fun mapKind(front: Front): String = ContourKinds.front(front.kind, front.grade)

    /**
     * The fronts [mode] draws over [choice], from the saved [satellites] (sea temperature and
     * chlorophyll) inside the area, as the map's lines: each with its kind and label.
     */
    fun mapLines(
        mode: FrontMode, choice: ColourChoice, satellites: Map<SatelliteKind, SatelliteGrid>,
        south: Double, west: Double, north: Double, east: Double, unit: TemperatureUnit
    ): List<Pair<ContourLine, Pair<String, String>>> {
        val out = ArrayList<Pair<ContourLine, Pair<String, String>>>()
        for (kind in mode.kindsOver(choice)) {
            val sat = satellites[if (kind == Kind.TEMP) SatelliteKind.SEA_TEMP else SatelliteKind.CHLOROPHYLL] ?: continue
            for (front in find(sat, kind, south, west, north, east)) {
                out += ContourLine(front.delta, front.points) to (mapKind(front) to label(front, unit))
            }
        }
        return out
    }

    /**
     * The difference across the front at [cell]: the unsmoothed value [reachKm] to the side the
     * value rises less the value as far to the other side; NaN when either is blank.
     */
    private fun across(g: GeoGrid, raw: FloatArray, grad: Gradient, cell: Int, reachKm: Double): Double {
        val gx = grad.east[cell]
        val gy = grad.north[cell]
        val m = hypot(gx, gy)
        if (!(m > 0)) return Double.NaN
        val lat = g.lats[cell / g.cols]
        val lng = g.lngs[cell % g.cols]
        val dLat = reachKm * gy / m / KM_PER_DEG
        val dLng = reachKm * gx / m / (KM_PER_DEG * cos(Math.toRadians(lat)).coerceAtLeast(0.01))
        val high = g.sample(raw, 0, lat + dLat, lng + dLng)
        val low = g.sample(raw, 0, lat - dLat, lng - dLng)
        return if (high.isFinite() && low.isFinite()) (high - low).toDouble() else Double.NaN
    }

    /** The value [share] of the way up the finite [values]; null with none. */
    internal fun percentile(values: DoubleArray, share: Double): Double? {
        val finite = values.filter { it.isFinite() }.sorted()
        if (finite.isEmpty()) return null
        return finite[(finite.size * share).toInt().coerceIn(0, finite.size - 1)]
    }

    private fun median(values: DoubleArray, from: Int, to: Int): Double {
        val part = values.copyOfRange(from, to)
        part.sort()
        val mid = part.size / 2
        return if (part.size % 2 == 1) part[mid] else (part[mid - 1] + part[mid]) / 2
    }

    /**
     * Fewer points (Douglas-Peucker): any within [tolerance] (degrees of latitude) of the line
     * between the points kept are dropped. Ends stay.
     */
    fun simplify(points: DoubleArray, tolerance: Double): DoubleArray {
        val n = points.size / 2
        if (n < 3 || !(tolerance > 0)) return points
        var latSum = 0.0
        for (i in 0 until n) latSum += points[2 * i + 1]
        val xScale = cos(Math.toRadians(latSum / n)).coerceAtLeast(0.01)
        val keep = BooleanArray(n)
        keep[0] = true
        keep[n - 1] = true
        val stack = ArrayDeque<Long>()
        stack.addLast(pack(0, n - 1))
        while (stack.isNotEmpty()) {
            val span = stack.removeLast()
            val a = (span shr 32).toInt()
            val b = span.toInt()
            if (b - a < 2) continue
            val ax = points[2 * a] * xScale
            val ay = points[2 * a + 1]
            val bx = points[2 * b] * xScale
            val by = points[2 * b + 1]
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            var worst = -1.0
            var at = -1
            for (i in a + 1 until b) {
                val px = points[2 * i] * xScale - ax
                val py = points[2 * i + 1] - ay
                val d = if (len2 == 0.0) sqrt(px * px + py * py) else {
                    val t = ((px * dx + py * dy) / len2).coerceIn(0.0, 1.0)
                    hypot(px - t * dx, py - t * dy)
                }
                if (d > worst) {
                    worst = d
                    at = i
                }
            }
            if (worst > tolerance) {
                keep[at] = true
                stack.addLast(pack(a, at))
                stack.addLast(pack(at, b))
            }
        }
        val out = DoubleArray(keep.count { it } * 2)
        var k = 0
        for (i in 0 until n) if (keep[i]) {
            out[k++] = points[2 * i]
            out[k++] = points[2 * i + 1]
        }
        return out
    }

    private fun pack(a: Int, b: Int): Long = (a.toLong() shl 32) or (b.toLong() and 0xFFFFFFFFL)

    /** Grids bigger than this are smoothed twice, as the temperature lines are. */
    private const val SMOOTH_TWICE_CELLS = 40_000
    /** Weaker than this is no front however the rest of the area looks: °C per km, and log10 of chlorophyll per km. */
    const val MIN_TEMP_PER_KM = 0.06
    const val MIN_CHL_PER_KM = 0.015
    /** A front starts in the sharpest 15% of the sea. */
    private const val STRONGEST_SHARE = 0.85
    /** Shorter fronts are left out. */
    const val MIN_LENGTH_KM = 8.0
    /** How far each side of a front the water is compared: this, or two cells when they're bigger. */
    private const val REACH_KM = 4.0
    private const val REACH_CELLS = 2
    /** Most fronts drawn, so the map's lines stay light. */
    const val MAX_FRONTS = 150
    /** Major, medium and minor: °C across, and times as much chlorophyll. */
    private val TEMP_GRADES = doubleArrayOf(1.0, 0.5, 0.25)
    private val CHL_GRADES = doubleArrayOf(2.0, 1.5, 1.25)
    private const val KM_PER_DEG = 111.195
}

/** When the front lines are drawn. */
enum class FrontMode(val label: String) {
    WITH_MAPS("On the satellite temperature and chlorophyll maps"),
    ALWAYS("On every sea map"),
    OFF("Off");

    /**
     * The fronts drawn over [choice]: temperature fronts on the satellite temperature and breaks
     * maps, chlorophyll fronts on the chlorophyll map, or both on every map.
     */
    fun kindsOver(choice: ColourChoice): List<FrontLines.Kind> = when (this) {
        OFF -> emptyList()
        ALWAYS -> listOf(FrontLines.Kind.TEMP, FrontLines.Kind.CHL)
        WITH_MAPS -> when (choice) {
            ColourChoice.SEA_TEMP_SATELLITE, ColourChoice.SEA_TEMP_BREAKS -> listOf(FrontLines.Kind.TEMP)
            ColourChoice.CHLOROPHYLL -> listOf(FrontLines.Kind.CHL)
            else -> emptyList()
        }
    }

    companion object {
        /** The saved choice, or the default. */
        fun of(name: String?): FrontMode = entries.firstOrNull { it.name == name } ?: WITH_MAPS
    }
}
