package au.opendepth.app.conditions

import java.util.Locale
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Where the currents meet: lines the surface water has been drawn together along over the last
 * few days, where weed, foam and bait often gather. Worked out from daily surface currents (the
 * Copernicus Marine ocean model's, [CopernicusModel.currents]) by following a fine net of water
 * particles back in time and seeing where neighbours came from far apart: the backward
 * finite-time Lyapunov exponent (FTLE). Its ridges are the lines. Pure Kotlin, unit-tested.
 *
 * The particles are followed in km on a flat plane laid on the area's middle, with RK4 steps of
 * [STEP_HOURS], the current blended between the four nearest points and, in time, between the
 * days (each a day's mean, so taken at its noon). A particle that meets land is dropped, and no
 * value is given where it or its neighbours were. One that leaves the currents' grid (fast water
 * near the area's edge) is carried on by the current at the nearest point of the grid's edge,
 * which keeps the stretching along the edge and adds none across it; a value is given only where
 * the water was followed on the grid itself for at least [MIN_FOLLOWED_HOURS]. Without that, a
 * strip upstream of a fast current would get no lines at all. A guide only: the model's currents
 * are about 9 km apart and don't know the tide.
 */
object Convergence {
    /** How far back the water is followed. */
    const val WINDOW_DAYS = 3
    /** The offline stand-in (the forecast's hourly currents) needs at least this much. */
    const val MIN_WINDOW_HOURS = 48
    const val STEP_HOURS = 3
    /** Water followed on the grid for less than this before it left gives no value (too short to tell). */
    const val MIN_FOLLOWED_HOURS = 24
    /** Particles this far apart (a third of the model's spacing), at most [MAX_SIDE] a side. */
    const val PARTICLE_KM = 3.0
    const val MAX_SIDE = 180
    /** Weaker than this (per day) is no line however the rest of the area looks: calm water draws none. */
    const val FLOOR_PER_DAY = 0.15
    /** Lines start in the strongest 15% and the strongest 5% are graded "meet1". */
    const val START_SHARE = 0.85
    const val STRONG_SHARE = 0.95
    const val MIN_LENGTH_KM = 10.0
    /** Most lines drawn, the strongest first, so the map's lines stay light. */
    const val MAX_LINES = 120

    const val KIND_STRONG = "meet1"
    const val KIND_PLAIN = "meet2"

    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 86_400_000L
    private const val KM_PER_DEG = 111.195
    /** m/s to km/h. */
    private const val KMH = 3.6

    /** The surface current at a place and time: east and north in m/s into [out]; false where there's none. */
    fun interface Currents {
        fun at(lat: Double, lng: Double, timeMillis: Long, out: DoubleArray): Boolean

        /**
         * For a place off the currents' grid: the nearest place on its edge, lat and lng into
         * [into], and true. False for a place on the grid (where [at] giving none means land).
         */
        fun toGrid(lat: Double, lng: Double, into: DoubleArray): Boolean = false
    }

    /**
     * The model's daily currents, [u] east and [v] north on the same points and days: each day at
     * its noon ([SatelliteGrid.dateMillis] is the first's), straight lines in time between them,
     * nothing before the first noon or after the last. In space blended between the four points
     * round a place, and none where any of them is land.
     */
    class DailyCurrents private constructor(private val u: SatelliteGrid, private val v: SatelliteGrid) : Currents {
        private val g = u.grid
        private val latStep = (g.north - g.south) / max(1, g.rows - 1)
        private val lngStep = (g.east - g.west) / max(1, g.cols - 1)
        val firstNoon: Long get() = u.dateMillis
        val lastNoon: Long get() = u.dateMillis + (u.days - 1) * DAY_MS

        override fun toGrid(lat: Double, lng: Double, into: DoubleArray): Boolean {
            val y = (lat - g.south) / latStep
            val x = (lng - g.west) / lngStep
            if (y >= 0 && x >= 0 && y <= g.rows - 1 && x <= g.cols - 1) return false
            into[0] = g.south + y.coerceIn(0.0, (g.rows - 1).toDouble()) * latStep
            into[1] = g.west + x.coerceIn(0.0, (g.cols - 1).toDouble()) * lngStep
            return true
        }

        override fun at(lat: Double, lng: Double, timeMillis: Long, out: DoubleArray): Boolean {
            val pos = (timeMillis - u.dateMillis).toDouble() / DAY_MS
            if (pos < -1e-9 || pos > u.days - 1 + 1e-9) return false
            val y = (lat - g.south) / latStep
            val x = (lng - g.west) / lngStep
            if (!(y >= 0 && x >= 0 && y <= g.rows - 1 && x <= g.cols - 1)) return false
            val r0 = min(floor(y).toInt(), g.rows - 2)
            val c0 = min(floor(x).toInt(), g.cols - 2)
            val fy = y - r0
            val fx = x - c0
            val d0 = min(floor(pos).toInt().coerceAtLeast(0), u.days - 2)
            val ft = (pos - d0).coerceIn(0.0, 1.0)
            var east = 0.0
            var north = 0.0
            for (k in 0..1) {
                val wt = if (k == 0) 1 - ft else ft
                if (wt == 0.0) continue
                val off = (d0 + k) * g.size
                val i00 = off + r0 * g.cols + c0
                val i01 = i00 + 1
                val i10 = i00 + g.cols
                val i11 = i10 + 1
                val u00 = u.values[i00]; val u01 = u.values[i01]; val u10 = u.values[i10]; val u11 = u.values[i11]
                val v00 = v.values[i00]; val v01 = v.values[i01]; val v10 = v.values[i10]; val v11 = v.values[i11]
                // NaN in any corner (land, no data) gives NaN here.
                val ue = (u00 * (1 - fx) + u01 * fx) * (1 - fy) + (u10 * (1 - fx) + u11 * fx) * fy
                val vn = (v00 * (1 - fx) + v01 * fx) * (1 - fy) + (v10 * (1 - fx) + v11 * fx) * fy
                if (ue.isNaN() || vn.isNaN()) return false
                east += wt * ue
                north += wt * vn
            }
            out[0] = east
            out[1] = north
            return true
        }

        companion object {
            /** The pair's currents, or null when they're missing or not on the same points and days. */
            fun of(u: SatelliteGrid?, v: SatelliteGrid?): DailyCurrents? {
                if (u == null || v == null || u.days < 2 || u.days != v.days || u.dateMillis != v.dateMillis) return null
                if (u.grid.rows < 2 || u.grid.cols < 2 || !u.grid.sameAs(v.grid)) return null
                return DailyCurrents(u, v)
            }
        }
    }

    /** The forecast's hourly currents (Open-Meteo's, the tide in them), for when the model's aren't saved. */
    class ForecastCurrents(private val f: ForecastGrid) : Currents {
        override fun toGrid(lat: Double, lng: Double, into: DoubleArray): Boolean {
            val g = f.grid
            if (lat in g.south..g.north && lng in g.west..g.east) return false
            into[0] = lat.coerceIn(g.south, g.north)
            into[1] = lng.coerceIn(g.west, g.east)
            return true
        }

        override fun at(lat: Double, lng: Double, timeMillis: Long, out: DoubleArray): Boolean {
            if (timeMillis < f.startMillis || timeMillis > f.endMillis) return false
            val e = f.sample(ForecastField.CURRENT_U, lat, lng, timeMillis)
            val n = f.sample(ForecastField.CURRENT_V, lat, lng, timeMillis)
            if (e.isNaN() || n.isNaN()) return false
            out[0] = e.toDouble()
            out[1] = n.toDouble()
            return true
        }
    }

    /** Noon UTC of the day [millis] falls in: the end of the water's three days for that day's lines. */
    fun noonOf(millis: Long): Long = CopernicusTiles.dayOf(millis) + DAY_MS / 2

    /** The model's currents reach back [WINDOW_DAYS] from the noon of [dayMillis]'s day, and to it. */
    fun covers(c: DailyCurrents, dayMillis: Long): Boolean {
        val end = noonOf(dayMillis)
        return end - WINDOW_DAYS * DAY_MS >= c.firstNoon && end <= c.lastNoon
    }

    /**
     * How far back the forecast's own currents can follow the water from the noon of [dayMillis]'s
     * day: [WINDOW_DAYS], or less down to [MIN_WINDOW_HOURS] when the forecast starts later; null
     * when that is too short or the noon is past its end.
     */
    fun forecastWindow(f: ForecastGrid, dayMillis: Long): Long? {
        if (!f.has(ForecastField.CURRENT_U) || !f.has(ForecastField.CURRENT_V)) return null
        val end = noonOf(dayMillis)
        if (end > f.endMillis) return null
        val span = min(WINDOW_DAYS * DAY_MS, end - f.startMillis)
        return span.takeIf { it >= MIN_WINDOW_HOURS * HOUR_MS }
    }

    /** The FTLE per day on [grid] (rows south to north), particles [spacingKm] apart; NaN where none was found. */
    class Field(val grid: GeoGrid, val ftle: DoubleArray, val spacingKm: Double)

    /**
     * The backward FTLE over [south]..[north], [west]..[east]: particles about [PARTICLE_KM] apart
     * (at most [maxSide] a side) followed back from [endMillis] for [windowMs] through [currents].
     * [cancelled] is asked now and then; true stops the work with a [java.util.concurrent.CancellationException].
     */
    fun ftle(
        currents: Currents, south: Double, west: Double, north: Double, east: Double, endMillis: Long,
        windowMs: Long = WINDOW_DAYS * DAY_MS, maxSide: Int = MAX_SIDE, cancelled: () -> Boolean = { false }
    ): Field? {
        if (!(north > south && east > west) || windowMs <= 0) return null
        val lat0 = (south + north) / 2
        val lng0 = (west + east) / 2
        val kmPerLng = KM_PER_DEG * cos(Math.toRadians(lat0)).coerceAtLeast(0.01)
        val heightKm = (north - south) * KM_PER_DEG
        val widthKm = (east - west) * kmPerLng
        val spacing = max(PARTICLE_KM, max(heightKm, widthKm) / (maxSide - 1))
        val rows = (heightKm / spacing).toInt() + 1
        val cols = (widthKm / spacing).toInt() + 1
        if (rows < 3 || cols < 3) return null
        val y0 = (south - lat0) * KM_PER_DEG
        val x0 = (west - lng0) * kmPerLng
        val lats = DoubleArray(rows) { south + it * spacing / KM_PER_DEG }
        val lngs = DoubleArray(cols) { west + it * spacing / kmPerLng }
        val n = rows * cols
        val fx = DoubleArray(n)
        val fy = DoubleArray(n)
        val alive = BooleanArray(n)
        /** How long each particle was followed on the grid itself, in ms (the whole window unless it left). */
        val followed = LongArray(n)

        val steps = max(1, Math.round(windowMs.toDouble() / (STEP_HOURS * HOUR_MS)).toInt())
        val hHours = -windowMs.toDouble() / HOUR_MS / steps
        val hMs = -windowMs / steps
        val out = DoubleArray(2)
        val edge = DoubleArray(2)
        // The current at a point on the plane, in km/h; false where there's none (land). Off the
        // grid, the current at the nearest point of its edge, and [offGrid] says so.
        val k = DoubleArray(2)
        var offGrid = false
        fun vel(x: Double, y: Double, t: Long): Boolean {
            val lat = lat0 + y / KM_PER_DEG
            val lng = lng0 + x / kmPerLng
            if (!currents.at(lat, lng, t, out)) {
                if (!currents.toGrid(lat, lng, edge) || !currents.at(edge[0], edge[1], t, out)) return false
                offGrid = true
            }
            k[0] = out[0] * KMH
            k[1] = out[1] * KMH
            return true
        }
        val k1 = DoubleArray(2); val k2 = DoubleArray(2); val k3 = DoubleArray(2); val k4 = DoubleArray(2)
        fun take(dst: DoubleArray) { dst[0] = k[0]; dst[1] = k[1] }
        for (r in 0 until rows) {
            if (cancelled()) throw java.util.concurrent.CancellationException("where the currents meet: no longer wanted")
            for (c in 0 until cols) {
                var x = x0 + c * spacing
                var y = y0 + r * spacing
                var t = endMillis
                var ok = true
                offGrid = false
                var time = windowMs
                for (s in 0 until steps) {
                    val tHalf = t + hMs / 2
                    if (!vel(x, y, t)) { ok = false; break }
                    take(k1)
                    if (!vel(x + hHours / 2 * k1[0], y + hHours / 2 * k1[1], tHalf)) { ok = false; break }
                    take(k2)
                    if (!vel(x + hHours / 2 * k2[0], y + hHours / 2 * k2[1], tHalf)) { ok = false; break }
                    take(k3)
                    if (!vel(x + hHours * k3[0], y + hHours * k3[1], t + hMs)) { ok = false; break }
                    take(k4)
                    // The time on the grid ends with the first step that reached off it.
                    if (offGrid && time == windowMs) time = endMillis - t
                    x += hHours / 6 * (k1[0] + 2 * k2[0] + 2 * k3[0] + k4[0])
                    y += hHours / 6 * (k1[1] + 2 * k2[1] + 2 * k3[1] + k4[1])
                    t += hMs
                }
                val i = r * cols + c
                alive[i] = ok
                fx[i] = x
                fy[i] = y
                followed[i] = time
            }
        }

        // FTLE from the spread of each particle's neighbours: ln(sqrt(largest eigenvalue of FᵀF)) / T.
        // None where any of them was on the grid itself for less than [MIN_FOLLOWED_HOURS].
        val days = windowMs.toDouble() / DAY_MS
        val shortest = min(MIN_FOLLOWED_HOURS * HOUR_MS, windowMs)
        val ftle = DoubleArray(n) { Double.NaN }
        for (r in 1 until rows - 1) for (c in 1 until cols - 1) {
            val i = r * cols + c
            val e = i + 1
            val w = i - 1
            val nn = i + cols
            val s = i - cols
            if (!alive[i] || !alive[e] || !alive[w] || !alive[nn] || !alive[s]) continue
            if (minOf(followed[i], followed[e], followed[w], followed[nn], followed[s]) < shortest) continue
            val dXdx = (fx[e] - fx[w]) / (2 * spacing)
            val dYdx = (fy[e] - fy[w]) / (2 * spacing)
            val dXdy = (fx[nn] - fx[s]) / (2 * spacing)
            val dYdy = (fy[nn] - fy[s]) / (2 * spacing)
            val a = dXdx * dXdx + dYdx * dYdx
            val b = dXdx * dXdy + dYdx * dYdy
            val d = dXdy * dXdy + dYdy * dYdy
            val half = (a - d) / 2
            val lambda = (a + d) / 2 + sqrt(half * half + b * b)
            if (lambda > 0) ftle[i] = 0.5 * ln(lambda) / days
        }
        return Field(GeoGrid(lats, lngs), ftle, spacing)
    }

    /** One line where the currents meet: lng, lat pairs, and whether it's among the strongest ([KIND_STRONG]). */
    class Line(val points: DoubleArray, val strong: Boolean) {
        val kind: String get() = if (strong) KIND_STRONG else KIND_PLAIN
    }

    /**
     * The ridges of [field]: lines start at [FLOOR_PER_DAY] or the strongest 15%, whichever is
     * higher, run on down to half that, are at least [MIN_LENGTH_KM] long, and are rounded and
     * thinned. Strongest first, at most [MAX_LINES].
     */
    fun lines(field: Field): List<Line> {
        val g = field.grid
        val f = field.ftle
        val p85 = FrontLines.percentile(f, START_SHARE) ?: return emptyList()
        val p95 = FrontLines.percentile(f, STRONG_SHARE) ?: return emptyList()
        val high = max(FLOOR_PER_DAY, p85)
        val (dirX, dirY) = acrossRidge(g, f, field.spacingKm)
        val minCells = ceil(MIN_LENGTH_KM / field.spacingKm).toInt().coerceAtLeast(3)
        val tolerance = 0.5 * field.spacingKm / KM_PER_DEG
        val out = ArrayList<Pair<Line, Double>>()
        for (chain in Ridges.chains(g, f, dirX, dirY, high, high / 2, minCells)) {
            val values = DoubleArray(chain.size) { f[chain[it]] }
            values.sort()
            val median = values[values.size / 2]
            val points = FrontLines.simplify(Contours.rounded(Ridges.points(g, chain), 2), tolerance)
            out += Line(points, median >= max(p95, FLOOR_PER_DAY)) to median
        }
        return out.sortedByDescending { it.second }.take(MAX_LINES).map { it.first }
    }

    /**
     * Across the FTLE's ridges at each cell: the Hessian's direction of most downward curvature
     * (its smaller eigenvalue's eigenvector), east and north. Zero where the value doesn't curve
     * down (no ridge there) or a neighbour is blank.
     */
    private fun acrossRidge(g: GeoGrid, f: DoubleArray, km: Double): Pair<DoubleArray, DoubleArray> {
        val dx = DoubleArray(g.size)
        val dy = DoubleArray(g.size)
        val cols = g.cols
        for (r in 1 until g.rows - 1) for (c in 1 until cols - 1) {
            val i = r * cols + c
            val fxx = (f[i + 1] - 2 * f[i] + f[i - 1]) / (km * km)
            val fyy = (f[i + cols] - 2 * f[i] + f[i - cols]) / (km * km)
            val fxy = (f[i + cols + 1] - f[i + cols - 1] - f[i - cols + 1] + f[i - cols - 1]) / (4 * km * km)
            if (!fxx.isFinite() || !fyy.isFinite() || !fxy.isFinite()) continue
            val half = (fxx - fyy) / 2
            val lambda = (fxx + fyy) / 2 - sqrt(half * half + fxy * fxy)
            if (lambda >= 0) continue
            // Two ways to write the eigenvector; the longer is the better conditioned.
            val ax = fxy
            val ay = lambda - fxx
            val bx = lambda - fyy
            val by = fxy
            if (ax * ax + ay * ay >= bx * bx + by * by) {
                dx[i] = ax; dy[i] = ay
            } else {
                dx[i] = bx; dy[i] = by
            }
            if (dx[i] == 0.0 && dy[i] == 0.0) {
                // A ridge straight along an axis: across it is the axis that curves down.
                if (fxx <= fyy) dx[i] = 1.0 else dy[i] = 1.0
            }
        }
        return dx to dy
    }

    /** Where the currents meet for one day: its lines, whether from the model ([fromModel]) and that day's noon. */
    class Day(val lines: List<Line>, val noonMillis: Long, val fromModel: Boolean)

    /**
     * The lines for the day [dayMillis] falls in over [south]..[north], [west]..[east]: from the
     * model's [model] currents when they cover its three days, otherwise from the forecast's [forecast]
     * currents when they cover at least [MIN_WINDOW_HOURS]; null when neither does.
     */
    fun day(
        model: DailyCurrents?, forecast: ForecastGrid?, dayMillis: Long,
        south: Double, west: Double, north: Double, east: Double, cancelled: () -> Boolean = { false }
    ): Day? {
        val noon = noonOf(dayMillis)
        if (model != null) {
            if (!covers(model, dayMillis)) return null
            val field = ftle(model, south, west, north, east, noon, cancelled = cancelled) ?: return null
            return Day(lines(field), noon, true)
        }
        val f = forecast ?: return null
        val window = forecastWindow(f, dayMillis) ?: return null
        val field = ftle(ForecastCurrents(f), south, west, north, east, noon, window, cancelled = cancelled) ?: return null
        return Day(lines(field), noon, false)
    }

    /**
     * The map's features for [day]'s lines (GeoJSON, for [Contours.geoJson]): kind "meet1" or
     * "meet2", no label, the day ([dayText] of its noon) in "day", and "from" "model" or "forecast".
     */
    fun features(day: Day, dayText: String): List<String> {
        val text = dayText.replace("\"", "")
        val from = if (day.fromModel) "model" else "forecast"
        return day.lines.map { line ->
            val sb = StringBuilder()
            sb.append("""{"type":"Feature","properties":{"kind":"""").append(line.kind)
                .append("""","label":"","day":"""").append(text).append("""","from":"""").append(from)
                .append(""""},"geometry":{"type":"LineString","coordinates":[""")
            for (p in 0 until line.points.size / 2) {
                if (p > 0) sb.append(',')
                sb.append(String.format(Locale.US, "[%.4f,%.4f]", line.points[2 * p], line.points[2 * p + 1]))
            }
            sb.append("]}}").toString()
        }
    }

    /**
     * The days' lines worked out lately, by area, its model's (or forecast's) date and the day: at
     * most [max], the least used going first. Moving the time bar back and forth across a day
     * doesn't work them out again. Safe from any thread.
     */
    class Cache(private val max: Int = 11) {
        private val map = object : LinkedHashMap<String, Day?>(16, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Day?>?): Boolean = size > this@Cache.max
        }

        @Synchronized fun put(key: String, day: Day?) { map[key] = day }
        @Synchronized fun size(): Int = map.size

        /**
         * [key]'s day, worked out by [make] the first time ([make] may give null: nothing that day).
         * One that fails or is cancelled (throws) isn't kept.
         */
        fun getOrPut(key: String, make: () -> Day?): Day? {
            synchronized(this) { if (map.containsKey(key)) return map[key] }
            val day = make()
            put(key, day)
            return day
        }
    }

    /** The cache's key for [dayMillis]'s lines over an area, from currents dated [sourceMillis] to [untilMillis]. */
    fun cacheKey(
        areaId: String, south: Double, west: Double, north: Double, east: Double,
        sourceMillis: Long, untilMillis: Long, fromModel: Boolean, dayMillis: Long
    ): String = String.format(Locale.US, "%s:%.3f,%.3f,%.3f,%.3f:%s%d-%d:%d", areaId, south, west, north, east,
        if (fromModel) "m" else "f", sourceMillis, untilMillis, CopernicusTiles.dayOf(dayMillis) / DAY_MS)
}
