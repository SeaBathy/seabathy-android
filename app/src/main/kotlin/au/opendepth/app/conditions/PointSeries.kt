package au.opendepth.app.conditions

import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.nav.SeaSpeedUnit
import au.opendepth.app.ui.SeriesScale
import au.opendepth.app.util.DisplayTime

/**
 * The sea and tide at one point over time, hour by hour, for the graph at a waypoint
 * ([PointForecastPanel]): wind, current, waves and the forecast model's sea temperature from a
 * saved area, read by the same rules as the values box ([SeaReadings]), and the tide as the tide
 * screen shows it. The satellite layers are single pictures, not series, so they aren't offered.
 * Read only: nothing is downloaded. Pure Kotlin, unit-tested.
 */
object PointSeries {

    enum class Series(val label: String) {
        /** The forecast model's sea temperature (the satellite's is one picture a day). */
        SEA_TEMP("Sea temperature"),
        /** Speed, and where it runs to. */
        CURRENT("Current"),
        /** Speed and where it comes from, with the gusts as a fainter line. */
        WIND("Wind"),
        /** Height, with the period and where they come from. */
        WAVES("Waves"),
        TIDE("Tide")
    }

    /**
     * One series: a value at each of [times] in the stored unit (knots, metres, °C), NaN where
     * nothing is known.
     */
    class Track(
        val series: Series,
        val times: LongArray,
        val values: DoubleArray,
        /** Degrees true at each time: where the current runs to, where the wind and waves come from. Null for the others. */
        val directions: DoubleArray? = null,
        /** A fainter line on the same scale: the wind's gusts. */
        val faint: DoubleArray? = null,
        /** The waves' period, seconds. */
        val periods: DoubleArray? = null
    ) {
        /** Some value is known. */
        val hasData: Boolean get() = values.any { it.isFinite() }
    }

    const val HOUR_MS = ForecastGrid.HOUR_MS

    /** The tide is read every quarter hour: hourly points would show its curve as corners. */
    const val TIDE_STEP_MS = 15 * 60_000L

    /** What can be drawn here and the order they're offered in. */
    val ORDER = listOf(Series.WIND, Series.TIDE, Series.CURRENT, Series.WAVES, Series.SEA_TEMP)

    /** Line 1 and line 2 when nothing has been chosen. */
    val DEFAULT_LINE_1 = Series.WIND
    val DEFAULT_LINE_2: Series? = Series.TIDE

    const val OPEN_METEO_CREDIT = "Weather data by Open-Meteo.com (CC BY 4.0), with E.U. Copernicus Marine Service Information"
    const val BACKUP_CREDIT = "NOAA GFS and WaveWatch III (via PacIOOS, University of Hawaii)"
    const val BACKUP_WIND_CREDIT = "Wind: NOAA GFS (via PacIOOS, University of Hawaii)"

    /** The forecast field each series needs; null for the tide. */
    private fun fieldOf(series: Series): ForecastField? = when (series) {
        Series.SEA_TEMP -> ForecastField.SEA_TEMP
        Series.CURRENT -> ForecastField.CURRENT_U
        Series.WIND -> ForecastField.WIND_U
        Series.WAVES -> ForecastField.WAVE_HEIGHT
        Series.TIDE -> null
    }

    /** The series [area]'s saved forecast has (in [ORDER]), and the tide when [tidesKnown]. */
    fun available(area: ConditionsArea?, tidesKnown: Boolean): List<Series> = ORDER.filter { s ->
        val field = fieldOf(s)
        if (field == null) tidesKnown else area?.forecast?.has(field) == true
    }

    /**
     * Why [series] has nothing to draw at the point: [tideReason] for the tide; no area saved there;
     * not in the (backup) forecast; on land by the coastline ([onLand]); or nothing at this point.
     */
    fun missingReason(series: Series, area: ConditionsArea?, onLand: Boolean, tideReason: String?): String {
        if (series == Series.TIDE) return tideReason ?: "No tides here"
        val f = area?.forecast ?: return "No sea conditions saved here"
        val field = fieldOf(series)
        if (field != null && !f.has(field)) return if (area.isBackup) "Not in the backup forecast" else "Not in the saved forecast"
        return if (onLand) "On land by the coastline" else "Nothing saved at this point"
    }

    /**
     * The series at [lat]/[lng] from [from] to [to]: the forecast's every [stepMs] on the hour,
     * within the hours [area] has; the tide every [tideStepMs] from [tideAt] (the height as the
     * tide screen shows it, null where unknown). [sea]: whether the point is sea by the coastline
     * the colours are cut at, as for [SeaReadings.at]. Series with nothing known are left out.
     */
    fun build(
        area: ConditionsArea?, tideAt: ((Long) -> Double?)?, lat: Double, lng: Double,
        from: Long, to: Long, stepMs: Long = HOUR_MS, sea: Boolean? = null, tideStepMs: Long = TIDE_STEP_MS
    ): Map<Series, Track> {
        val out = LinkedHashMap<Series, Track>()
        val source = area?.takeIf { it.contains(lat, lng) }?.let { SeaReadings.forecastAt(it, lat, lng, sea) }
        if (source != null) {
            val f = source.forecast
            val coastal = source.coastal
            val times = steps(maxOf(from, f.startMillis), minOf(to, f.endMillis), stepMs)
            fun field(field: ForecastField): DoubleArray =
                DoubleArray(times.size) { i -> f.sample(field, lat, lng, times[i], coastal).toDouble() }
            /** Speeds (knots) and directions from a pair of east/north fields. */
            fun flow(u: ForecastField, v: ForecastField, towards: Boolean): Pair<DoubleArray, DoubleArray> {
                val speeds = DoubleArray(times.size) { Double.NaN }
                val directions = DoubleArray(times.size) { Double.NaN }
                for (i in times.indices) {
                    val flow = f.vector(u, v, lat, lng, times[i], coastal) ?: continue
                    speeds[i] = flow.speed * SeaReadings.KNOTS_PER_MS
                    directions[i] = if (towards) flow.towardsDegrees else flow.fromDegrees
                }
                return speeds to directions
            }
            if (times.isNotEmpty()) {
                if (f.has(ForecastField.SEA_TEMP)) out[Series.SEA_TEMP] = Track(Series.SEA_TEMP, times, field(ForecastField.SEA_TEMP))
                if (f.has(ForecastField.CURRENT_U) && f.has(ForecastField.CURRENT_V)) {
                    val (speeds, towards) = flow(ForecastField.CURRENT_U, ForecastField.CURRENT_V, towards = true)
                    out[Series.CURRENT] = Track(Series.CURRENT, times, speeds, towards)
                }
                if (f.has(ForecastField.WIND_U) && f.has(ForecastField.WIND_V)) {
                    val (speeds, windFrom) = flow(ForecastField.WIND_U, ForecastField.WIND_V, towards = false)
                    val gusts = if (f.has(ForecastField.GUST)) field(ForecastField.GUST).also { g -> for (i in g.indices) g[i] *= SeaReadings.KNOTS_PER_MS } else null
                    out[Series.WIND] = Track(Series.WIND, times, speeds, windFrom, faint = gusts)
                }
                if (f.has(ForecastField.WAVE_HEIGHT)) {
                    val heights = field(ForecastField.WAVE_HEIGHT)
                    val periods = if (f.has(ForecastField.WAVE_PERIOD)) field(ForecastField.WAVE_PERIOD) else null
                    val wavesFrom = if (f.has(ForecastField.WAVE_U) && f.has(ForecastField.WAVE_V)) flow(ForecastField.WAVE_U, ForecastField.WAVE_V, towards = false).second else null
                    out[Series.WAVES] = Track(Series.WAVES, times, heights, wavesFrom, periods = periods)
                }
            }
        }
        if (tideAt != null) {
            val times = steps(from, to, tideStepMs)
            val heights = DoubleArray(times.size) { i -> tideAt(times[i])?.takeIf { it.isFinite() } ?: Double.NaN }
            out[Series.TIDE] = Track(Series.TIDE, times, heights)
        }
        return out.filterValues { it.hasData }
    }

    /** Whole multiples of [stepMs] from [from] to [to], both included where they fall on one. */
    fun steps(from: Long, to: Long, stepMs: Long): LongArray {
        if (to < from || stepMs <= 0) return LongArray(0)
        val first = Math.floorDiv(from + stepMs - 1, stepMs) * stepMs
        if (first > to) return LongArray(0)
        val count = ((to - first) / stepMs + 1).toInt()
        return LongArray(count) { first + it * stepMs }
    }

    /**
     * The stretch of time to draw for a span of [spanMs]: from a quarter of it before [now] (or
     * the first value, if later) to the span after it (or the last value, if sooner). Null when
     * [tracks] have nothing in that stretch.
     */
    fun window(tracks: Collection<Track>, now: Long, spanMs: Long): Pair<Long, Long>? {
        var first = Long.MAX_VALUE
        var last = Long.MIN_VALUE
        for (t in tracks) {
            for (i in t.times.indices) {
                if (!t.values[i].isFinite()) continue
                first = minOf(first, t.times[i])
                last = maxOf(last, t.times[i])
            }
        }
        if (first > last) return null
        val from = maxOf(first, now - spanMs / 4)
        val to = minOf(last, now + spanMs)
        return if (to > from) from to to else null
    }

    /** A stored value in the unit shown: wind in its unit (Beaufort as the force), current, heights, temperatures. */
    fun shown(series: Series, value: Double, units: NavUnits): Double = when {
        !value.isFinite() -> Double.NaN
        series == Series.WIND -> if (units.wind == SeaSpeedUnit.BEAUFORT) SeaSpeedUnit.beaufort(value).toDouble() else value * units.wind.perKnot
        series == Series.CURRENT -> if (units.current == SeaSpeedUnit.BEAUFORT) value else value * units.current.perKnot
        series == Series.WAVES -> units.waves.of(value)
        series == Series.TIDE -> units.tide.of(value)
        else -> units.temperature.of(value)
    }

    /** The unit a series is drawn in: "kn", "Bft", "m", "°C"... */
    fun unitLabel(series: Series, units: NavUnits): String = when (series) {
        Series.WIND -> units.wind.label
        Series.CURRENT -> if (units.current == SeaSpeedUnit.BEAUFORT) "kn" else units.current.label
        Series.WAVES -> units.waves.label
        Series.TIDE -> units.tide.label
        Series.SEA_TEMP -> units.temperature.label
    }

    /**
     * What [tracks] say at [time], after its day and time: "Thu 14:00 · wind 14 kn SE, gusts 19 ·
     * tide 1.32 m". Parts with nothing known then are left out.
     */
    fun readout(time: Long, tracks: List<Track>, format: NavFormat): String {
        val parts = ArrayList<String>(tracks.size + 1)
        parts += DisplayTime.format("EEE HH:mm", time)
        for (t in tracks) part(t, time, format)?.let { parts += it }
        if (parts.size == 1) parts += "nothing saved for this time"
        return parts.joinToString(" · ")
    }

    private fun part(track: Track, time: Long, format: NavFormat): String? {
        val v = SeriesScale.valueAt(track.times, track.values, time)
        if (!v.isFinite()) return null
        val direction = track.directions?.let { nearest(track.times, it, time) }?.takeIf { it.isFinite() }
        val compass = direction?.let { " ${ConditionsFeature.compass(it)}" }.orEmpty()
        return when (track.series) {
            Series.WIND -> {
                val gust = track.faint?.let { SeriesScale.valueAt(track.times, it, time) }?.takeIf { it.isFinite() && it > v * 1.15 }
                "wind ${format.windWhole(v)}$compass" + (gust?.let { ", gusts ${format.windWhole(it).substringBefore(' ')}" }.orEmpty())
            }
            Series.CURRENT -> "current ${format.current(v)}" + (direction?.let { " to ${ConditionsFeature.compass(it)}" }.orEmpty())
            Series.WAVES -> {
                val period = track.periods?.let { SeriesScale.valueAt(track.times, it, time) }?.takeIf { it.isFinite() }
                "waves ${format.waveHeight(v)}" + (period?.let { String.format(java.util.Locale.US, ", %.0f s", it) }.orEmpty()) +
                    (direction?.let { " from ${ConditionsFeature.compass(it)}" }.orEmpty())
            }
            Series.SEA_TEMP -> "sea ${format.temperature(v)}"
            Series.TIDE -> "tide ${format.tideHeight(v)}"
        }
    }

    /** The value at the time nearest [time] (directions aren't blended: 350° and 10° would give 180°). */
    private fun nearest(times: LongArray, values: DoubleArray, time: Long): Double {
        if (times.isEmpty()) return Double.NaN
        var best = 0
        for (i in times.indices) if (kotlin.math.abs(times[i] - time) < kotlin.math.abs(times[best] - time)) best = i
        return if (kotlin.math.abs(times[best] - time) <= HOUR_MS) values[best] else Double.NaN
    }

    /**
     * The credit for [area]'s forecast, naming what is actually saved: Open-Meteo's, the backup's
     * (NOAA via PacIOOS), or Open-Meteo's sea with the backup's wind. Null with no forecast.
     */
    fun forecastCredit(area: ConditionsArea): String? {
        val f = area.forecast ?: return null
        val parts = buildList {
            // As the chart's credit line: the main service unless the backup stands in for all of it.
            if (!area.isBackup || f.has(ForecastField.GUST)) add(OPEN_METEO_CREDIT)
            if (area.isBackup) add(BACKUP_CREDIT) else if (area.windFromBackup) add(BACKUP_WIND_CREDIT)
        }
        return parts.joinToString("; ")
    }
}
