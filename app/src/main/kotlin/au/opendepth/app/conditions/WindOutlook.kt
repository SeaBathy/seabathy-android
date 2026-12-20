package au.opendepth.app.conditions

import kotlin.math.min

/**
 * The wind outlook: wind and gusts every 3 hours from the end of the main forecast to about 16
 * days ahead, on a coarse grid of its own ([POINTS_PER_SIDE] a side). Kept apart from the main
 * forecast ([ConditionsArea.outlook]), so everything that goes by the forecast's end (its
 * freshness, the alerts, the drift planner) is unchanged: only the Wind map, its lines and the
 * values box read it, past the forecast's last hour. Pure, unit-tested.
 *
 * Beyond the first week or so the forecast models are coarse (about 25 km) and far less sure:
 * a rough guide only, as the app says wherever it shows.
 */
object WindOutlook {
    private const val HOUR = 3_600_000L
    private const val DAY = 24 * HOUR
    /** Points a side: 64 calls of the forecast service at most. */
    const val POINTS_PER_SIDE = 8
    const val MAX_POINTS = POINTS_PER_SIDE * POINTS_PER_SIDE
    const val STEP_HOURS = 3
    private const val STEP_MS = STEP_HOURS * HOUR
    /** How far ahead it goes, from the start of this hour (the service's own reach is 16 days). */
    const val REACH_DAYS = 16
    /**
     * The longest span asked for. The free service counts a request over more than two weeks for
     * a place as more than one call: this keeps each point at one.
     */
    const val MAX_SPAN_DAYS = 14
    /** Downloaded again when older than this: the models it comes from run every 6 to 12 hours. */
    const val EVERY_MS = 12 * HOUR
    /** A failed download waits this long before the next try, doubling each time up to [EVERY_MS]. */
    const val RETRY_MS = HOUR
    /** Less than this beyond the forecast is not worth asking for. */
    const val MIN_SPAN_MS = 6 * HOUR

    /** What to ask the service for: from [startMillis] to [endMillis], both on 3-hour steps (UTC). */
    data class Window(val startMillis: Long, val endMillis: Long) {
        init {
            require(endMillis - startMillis in 0..MAX_SPAN_DAYS * DAY) { "the wind outlook may span at most $MAX_SPAN_DAYS days" }
        }
    }

    /**
     * The hours to ask for beyond a forecast that ends at [forecastEndMillis]: from its last
     * 3-hour step (so the two meet with no gap) to [REACH_DAYS] days from now less one step (the
     * service refuses an end past its reach), and never more than [MAX_SPAN_DAYS]. Null when
     * that adds less than [MIN_SPAN_MS].
     */
    fun window(forecastEndMillis: Long, nowMillis: Long): Window? {
        // A forecast that has run out: from now, not hours that are already past.
        val start = Math.floorDiv(maxOf(forecastEndMillis, nowMillis / HOUR * HOUR), STEP_MS) * STEP_MS
        val reach = Math.floorDiv(nowMillis / HOUR * HOUR + REACH_DAYS * DAY - STEP_MS, STEP_MS) * STEP_MS
        val end = min(reach, start + MAX_SPAN_DAYS * DAY)
        if (end - forecastEndMillis < MIN_SPAN_MS) return null
        return Window(start, end)
    }

    /**
     * Whether to download it now: missing, more than [EVERY_MS] old, or ending no later than the
     * forecast does; but never sooner than [RETRY_MS] after the last try, doubled for each
     * failure in a row ([failures]), so a failing service is never asked over and over.
     * [gotAt]: when the outlook held was downloaded; [triedAt]: the last try, whatever came of it.
     * The wait doesn't hold for the user's own Update now ([userAsked]), nor for a try made before
     * the setting was last turned on ([wantedSince]): an old failure (with the setting off, or in
     * the offline test) would otherwise keep the outlook away for up to [EVERY_MS] after turning it on.
     */
    fun due(
        outlook: ForecastGrid?, forecastEndMillis: Long, gotAt: Long?, triedAt: Long?, failures: Int, nowMillis: Long,
        userAsked: Boolean = false, wantedSince: Long? = null
    ): Boolean {
        val oldTry = triedAt != null && wantedSince != null && triedAt < wantedSince
        if (triedAt != null && !userAsked && !oldTry && nowMillis - triedAt in 0 until retryWaitMs(failures)) return false
        if (outlook == null) return true
        if (gotAt == null || nowMillis - gotAt !in 0..EVERY_MS) return true
        return outlook.endMillis <= forecastEndMillis
    }

    /** How long after a try the next waits: [RETRY_MS], doubled for each failure in a row after the first, up to [EVERY_MS]. */
    fun retryWaitMs(failures: Int): Long = min(EVERY_MS, RETRY_MS shl (failures - 1).coerceIn(0, 4))

    /**
     * [outlook] kept with a new forecast ending at [forecastEndMillis] when it still reaches past
     * it; null when it adds nothing.
     */
    fun keep(outlook: ForecastGrid?, forecastEndMillis: Long?): ForecastGrid? =
        outlook?.takeIf { forecastEndMillis != null && it.endMillis > forecastEndMillis }

    /**
     * Whether what shows needs Open-Meteo's credit: its forecast (all of it, or under the backup
     * forecast its wind, the one with gusts), or the [shownOutlook], which is always Open-Meteo's,
     * even when kept beside a backup forecast ([keep]).
     */
    fun openMeteoShown(forecast: ForecastGrid?, isBackup: Boolean, shownOutlook: ForecastGrid?): Boolean =
        (forecast != null && (!isBackup || forecast.has(ForecastField.GUST))) || shownOutlook != null

    /**
     * The times the slider steps through on the Wind map: the forecast's hours, then the outlook's
     * 3-hour steps after the forecast's last hour. In order, none twice.
     */
    fun sliderTimes(forecast: ForecastGrid?, outlook: ForecastGrid?): LongArray {
        val hours = forecast?.times ?: return LongArray(0)
        val end = forecast.endMillis
        val later = outlook?.times?.filter { it > end } ?: return hours
        if (later.isEmpty()) return hours
        return hours + later.toLongArray()
    }

    /** The last time there is wind for: the outlook's end when it reaches past the forecast's. */
    fun windEnd(forecast: ForecastGrid?, outlook: ForecastGrid?): Long? {
        val end = forecast?.endMillis ?: return null
        val further = outlook?.endMillis ?: return end
        return if (further > end) further else end
    }

    /**
     * Whether [timeMillis] is past the forecast's last hour, where only the outlook has wind. (The
     * forecast is read half an hour past its end, as [ForecastGrid.sample] does.)
     */
    fun pastForecast(forecast: ForecastGrid?, timeMillis: Long): Boolean =
        forecast != null && timeMillis > forecast.endMillis + HOUR / 2

    /**
     * Where to read the wind at [timeMillis]: the forecast to its end, then the outlook while it
     * covers the time; null past both (or with no forecast).
     */
    fun windAt(forecast: ForecastGrid?, outlook: ForecastGrid?, timeMillis: Long): ForecastGrid? {
        if (forecast == null) return null
        if (!pastForecast(forecast, timeMillis)) return forecast
        return outlook?.takeIf { timeMillis <= it.endMillis + HOUR / 2 && it.has(ForecastField.WIND_U) }
    }
}
