package au.opendepth.app.conditions

import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Where the eddies on the satellite sea level map are expected to move over the next week, from
 * the Copernicus Marine ocean model's daily sea level ([CopernicusModel]). Pure Kotlin, unit-tested.
 *
 * The model's sea surface height isn't measured from the same average as the satellites' sea
 * level, and it has its own errors on the day: the difference between the two on the satellite
 * map's day (the bias) is taken off every forecast day, so day 0 is the satellite map itself
 * and the days after it are how the model moves it on. Eddy middles are found on each day as on
 * the map ([Contours.eddies]) and each satellite eddy is followed day to day to the nearest middle
 * of its own kind within [MAX_KM_PER_DAY] a day; it may be missed for [ALLOW_GAP_DAYS] day, and
 * ends when missed for longer or when it leaves the area. A guide only: eddies stall, split and merge.
 */
object EddyForecast {
    /** Eddies drift a few km a day; one moving further than this has been mistaken for another. */
    const val MAX_KM_PER_DAY = 35.0
    /** Days an eddy may go unfound (too weak that day) and still be followed. */
    const val ALLOW_GAP_DAYS = 1
    /** The model's nearest day may be this many days from the satellite map's and still give the bias. */
    const val MAX_BIAS_DAYS = 2
    /** Days ahead of today shown. */
    const val SHOWN_DAYS = 7
    /** Days ahead of today marked on each path. */
    val MARKED_DAYS = intArrayOf(3, 7)

    private const val DAY_MS = 86_400_000L
    private const val KM_PER_DEGREE = 111.2

    /** An eddy's middle on day [day] after the satellite map's. */
    class Stop(val day: Int, val lat: Double, val lng: Double, val valueCm: Double)

    /** One eddy followed: its stops, the first the satellite map's own middle (day 0). */
    class Track(val warm: Boolean, val stops: List<Stop>)

    /**
     * The forecast's days on the satellite map's points: [levels] 0 is the map itself, and each
     * after it the model's next day less the bias. Day 0 is the model's day [startMillis], the
     * satellite map's own day (or the model's first, when the map is a day or two older).
     */
    class Days(val startMillis: Long, val levels: List<FloatArray>)

    /** The model's day that is the satellite map's day, as a model day index (negative: before its first). */
    private fun mapDay(sla: SatelliteGrid, model: SatelliteGrid): Int =
        Math.round((sla.dateMillis - model.dateMillis).toDouble() / DAY_MS).toInt()

    /** Whether [model]'s days reach [sla]'s (within [MAX_BIAS_DAYS]), with a day after it to show. */
    fun reaches(sla: SatelliteGrid, model: SatelliteGrid): Boolean {
        val at = mapDay(sla, model)
        return at >= -MAX_BIAS_DAYS && at.coerceAtLeast(0) + 1 < model.days
    }

    /**
     * Why the eddy forecast's paths can't be drawn on [sla]'s map, in words for the card, or null
     * when they can (or it's off, [on] false, or there's no map): its model not saved yet, or its days
     * not reaching the map's. Without it, a map with eddies and no paths says nothing about why.
     */
    fun missingNote(on: Boolean, sla: SatelliteGrid?, model: SatelliteGrid?): String? = when {
        !on || sla == null -> null
        model == null -> "eddy forecast: not downloaded yet, comes with the next update"
        !reaches(sla, model) -> "eddy forecast: the model's days don't reach this map's, comes with the next update"
        else -> null
    }

    /** The forecast's [Days], or null when the model doesn't reach the satellite map's day (within [MAX_BIAS_DAYS]). */
    fun seaLevels(sla: SatelliteGrid, model: SatelliteGrid): Days? {
        val g = sla.grid
        if (!reaches(sla, model)) return null
        val at = mapDay(sla, model)
        val biasDay = at.coerceAtLeast(0)
        fun onSla(day: Int) = FloatArray(g.size) { i -> model.sampleDay(day, g.lats[i / g.cols], g.lngs[i % g.cols]) }
        val reference = onSla(biasDay)
        val bias = FloatArray(g.size) { i -> reference[i] - sla.values[i] }
        val levels = arrayListOf(sla.values.copyOf(g.size))
        for (day in biasDay + 1 until model.days) {
            val zos = onSla(day)
            levels += FloatArray(g.size) { i -> zos[i] - bias[i] }
        }
        return Days(model.dateMillis + biasDay * DAY_MS, levels)
    }

    /**
     * The satellite eddies [start] (as found on [sla]'s map) followed through the model's days, up
     * to [SHOWN_DAYS] after [now], inside [south]..[north], [west]..[east].
     */
    fun tracks(
        sla: SatelliteGrid, model: SatelliteGrid, start: List<EddyCentre>, now: Long,
        south: Double, west: Double, north: Double, east: Double
    ): List<Track> {
        val days = seaLevels(sla, model) ?: return emptyList()
        return tracks(days, sla.grid, start, now, south, west, north, east)
    }

    private fun tracks(
        days: Days, grid: GeoGrid, start: List<EddyCentre>, now: Long,
        south: Double, west: Double, north: Double, east: Double
    ): List<Track> {
        if (days.levels.size < 2 || start.isEmpty()) return emptyList()
        val lastDay = todayAfter(days.startMillis, now) + SHOWN_DAYS
        val found = (1..minOf(lastDay, days.levels.size - 1)).map { d ->
            val v = days.levels[d]
            Contours.eddies(grid, v).map { refine(grid, v, it) }
        }
        return follow(start, found, south, west, north, east)
    }

    /**
     * The map's features ([features]) for the satellite eddies [start] on [sla]'s map, followed
     * through [model]'s days; [dayText] words a day (its UTC midday) for the path's "until".
     */
    fun mapFeatures(
        sla: SatelliteGrid, model: SatelliteGrid, start: List<EddyCentre>, now: Long,
        south: Double, west: Double, north: Double, east: Double, light: Boolean, dayText: (Long) -> String
    ): List<String> {
        val days = seaLevels(sla, model) ?: return emptyList()
        val tracks = tracks(days, sla.grid, start, now, south, west, north, east)
        return features(tracks, todayAfter(days.startMillis, now), light) { d -> dayText(days.startMillis + d * DAY_MS) }
    }

    /** Whole days from the UTC day of [startMillis] (the forecast's day 0) to [now]'s. */
    fun todayAfter(startMillis: Long, now: Long): Int =
        ((CopernicusTiles.dayOf(now) - CopernicusTiles.dayOf(startMillis)) / DAY_MS).toInt().coerceAtLeast(0)

    /**
     * Each of [start] followed through [days] (day 1, day 2...; null for a day with no data): to the
     * nearest middle of its own kind within [maxKmPerDay] for each day since it was last found,
     * missed for at most [allowGapDays] days at a time, and inside the box. Only those found at
     * least once more.
     */
    fun follow(
        start: List<EddyCentre>, days: List<List<EddyCentre>?>,
        south: Double, west: Double, north: Double, east: Double,
        maxKmPerDay: Double = MAX_KM_PER_DAY, allowGapDays: Int = ALLOW_GAP_DAYS
    ): List<Track> {
        val out = ArrayList<Track>()
        for (s in start) {
            val stops = arrayListOf(Stop(0, s.lat, s.lng, s.valueCm))
            for ((k, found) in days.withIndex()) {
                val day = k + 1
                val last = stops.last()
                val since = day - last.day
                if (since > allowGapDays + 1) break
                val reach = maxKmPerDay * since
                val next = found.orEmpty()
                    .filter { it.warm == s.warm }
                    .map { it to km(last.lat, last.lng, it.lat, it.lng) }
                    .filter { it.second <= reach }
                    .minByOrNull { it.second }?.first
                    ?: continue
                if (next.lat < south || next.lat > north || next.lng < west || next.lng > east) break
                stops += Stop(day, next.lat, next.lng, next.valueCm)
            }
            if (stops.size > 1) out += Track(s.warm, stops)
        }
        return out
    }

    /**
     * [c] moved to where a curve through it and its neighbours peaks, along each axis: the grid's
     * cells are 25 km apart, so a middle moving a few km a day would otherwise jump a cell at a time.
     */
    fun refine(grid: GeoGrid, values: FloatArray, c: EddyCentre): EddyCentre {
        val r = grid.lats.indices.minByOrNull { abs(grid.lats[it] - c.lat) } ?: return c
        val col = grid.lngs.indices.minByOrNull { abs(grid.lngs[it] - c.lng) } ?: return c
        if (r < 1 || col < 1 || r >= grid.rows - 1 || col >= grid.cols - 1) return c
        fun v(rr: Int, cc: Int) = values[grid.index(rr, cc)].toDouble()
        fun offset(lo: Double, mid: Double, hi: Double): Double {
            val d = lo - 2 * mid + hi
            if (!d.isFinite() || d == 0.0) return 0.0
            return (0.5 * (lo - hi) / d).coerceIn(-0.5, 0.5)
        }
        val dr = offset(v(r - 1, col), v(r, col), v(r + 1, col))
        val dc = offset(v(r, col - 1), v(r, col), v(r, col + 1))
        val lat = grid.lats[r] + dr * (grid.lats[r + 1] - grid.lats[r - 1]) / 2
        val lng = grid.lngs[col] + dc * (grid.lngs[col + 1] - grid.lngs[col - 1]) / 2
        return EddyCentre(lat, lng, c.valueCm)
    }

    /** Distance in km (flat over the short hops between days). */
    fun km(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val x = (lng2 - lng1) * cos(Math.toRadians((lat1 + lat2) / 2)) * KM_PER_DEGREE
        val y = (lat2 - lat1) * KM_PER_DEGREE
        return sqrt(x * x + y * y)
    }

    /**
     * The map's features for [tracks] (GeoJSON, for [Contours.geoJson]): each path a line of kind
     * "path_warm" or "path_cold" ("_light" over maps other than sea level) with no label and the
     * day it reaches in "until" ([dayText]); and on each path a point of kind "eddy_day" labelled
     * "+3 d" and "+7 d" where it is that many days after today ([todayAfter] days after the map).
     */
    fun features(tracks: List<Track>, todayAfter: Int, light: Boolean, dayText: (Int) -> String): List<String> {
        val out = ArrayList<String>()
        for (t in tracks) {
            val sign = if (t.warm) "warm" else "cold"
            val kind = "path_$sign" + if (light) "_light" else ""
            val coordinates = t.stops.joinToString(",") { String.format(Locale.US, "[%.4f,%.4f]", it.lng, it.lat) }
            out += """{"type":"Feature","properties":{"kind":"$kind","label":"","eddy":"$sign","until":"${dayText(t.stops.last().day).replace("\"", "")}"},""" +
                """"geometry":{"type":"LineString","coordinates":[$coordinates]}}"""
            for (stop in t.stops) {
                val ahead = stop.day - todayAfter
                if (ahead !in MARKED_DAYS) continue
                out += String.format(Locale.US,
                    """{"type":"Feature","properties":{"kind":"eddy_day","label":"+%d d","eddy":"%s"},"geometry":{"type":"Point","coordinates":[%.4f,%.4f]}}""",
                    ahead, sign, stop.lng, stop.lat)
            }
        }
        return out
    }
}
