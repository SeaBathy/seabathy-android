package au.opendepth.app.tides

import au.opendepth.app.nav.NavGeo
import java.util.concurrent.ConcurrentHashMap

/**
 * Which built-in tide gauge ([GaugeIndex]) each tide place (or "follow me") uses, and its
 * tides as the tide screen shows them, the way [OfficialTides] does for Maritime Safety
 * Queensland's stations. Nothing is downloaded: the tides are worked out from the gauge's
 * constants ([GaugeTides]) from a few days back to [AHEAD_DAYS] ahead, heights from the
 * gauge's mean sea level, and its lowest tide (LAT) from 19 years of them. That takes up to
 * a second or so on a phone, so [choose] and [forecastAt] do it, off the main thread, and
 * [forecast] only reads what they worked out. Plain Kotlin, unit-tested.
 */
class GaugeForecasts(val tides: GaugeTides) {

    private class Choice(val gauge: TideGauge, val lat: Double, val lng: Double)

    /** A gauge's tides as worked out at [builtMillis], and its lowest tide (negative, metres from mean sea level). */
    private class Built(val curve: TideCurve, val lowestM: Double, val builtMillis: Long)

    private val chosen = ConcurrentHashMap<String, Choice>()
    /** Tides worked out so far, by gauge. */
    private val built = ConcurrentHashMap<Int, Built>()

    /** The gauge whose tides hold at [lat]/[lng] (the nearest within its reach), or null. Quick. */
    fun gaugeAt(lat: Double, lng: Double): TideGauge? = tides.index.nearest(lat, lng)

    /**
     * From now on [key] uses the gauge near [lat]/[lng], its tides worked out if they aren't
     * yet or are a day old; with none near, it stops using one. Slow: off the main thread.
     */
    fun choose(key: String, lat: Double, lng: Double, now: Long): TideGauge? {
        val gauge = gaugeAt(lat, lng)
        if (gauge == null) {
            chosen.remove(key)
            return null
        }
        if (stale(gauge, now)) build(gauge, now, AHEAD_DAYS)
        chosen[key] = Choice(gauge, lat, lng)
        trim(gauge.id)
        return gauge
    }

    /** The gauge [key] uses, or null. */
    fun chosenGauge(key: String): TideGauge? = chosen[key]?.gauge

    /** True when [key] uses [gauge], chosen within [withinM] of [lat]/[lng], with its tides worked out within the day. */
    fun isChosen(key: String, gauge: TideGauge, lat: Double, lng: Double, withinM: Double, now: Long): Boolean {
        val c = chosen[key] ?: return false
        return c.gauge.id == gauge.id && NavGeo.distanceM(lat, lng, c.lat, c.lng) <= withinM && !stale(gauge, now)
    }

    fun forget(key: String) {
        chosen.remove(key)
    }

    /** True when [key] uses a gauge whose worked-out tides cover [now]. */
    fun covers(key: String, now: Long): Boolean {
        val c = chosen[key] ?: return false
        return built[c.gauge.id]?.curve?.covers(now) == true
    }

    /** [key]'s gauge tides, when it uses a gauge and they are worked out for [now]; null means another source. Reads only. */
    fun forecast(key: String, now: Long): TideForecast? {
        val c = chosen[key] ?: return null
        val b = built[c.gauge.id]?.takeIf { it.curve.covers(now) } ?: return null
        return forecastOf(c.gauge, b, c.lat, c.lng)
    }

    /**
     * Gauge tides at [lat]/[lng] for [days] days from [now], without choosing them for a place
     * (a route's tide window): the ones worked out already if they reach that far, else worked
     * out now (a year ahead for a gauge a place uses). Null with no gauge near. Off the main thread.
     */
    fun forecastAt(lat: Double, lng: Double, now: Long, days: Int = ROUTE_DAYS): TideForecast? {
        val gauge = gaugeAt(lat, lng) ?: return null
        val b = built[gauge.id]?.takeIf { it.curve.covers(now - DAY_MS) && it.curve.covers(now + days * DAY_MS) }
            ?: build(gauge, now, if (chosen.values.any { it.gauge.id == gauge.id }) AHEAD_DAYS else days)
        trim(gauge.id)
        return forecastOf(gauge, b, lat, lng)
    }

    /** True when [gauge]'s tides aren't worked out a year ahead, or were a day or more ago. */
    private fun stale(gauge: TideGauge, now: Long): Boolean {
        val b = built[gauge.id] ?: return true
        val end = b.curve.endMillis ?: return true
        return now - b.builtMillis !in 0 until REBUILD_MS || end < now + (AHEAD_DAYS - 2) * DAY_MS
    }

    private fun build(gauge: TideGauge, now: Long, days: Int): Built {
        val curve = tides.curve(gauge, now - BACK_MS, now + days * DAY_MS)
        return Built(curve, tides.lowestAstronomical(gauge), now).also { built[gauge.id] = it }
    }

    private fun forecastOf(gauge: TideGauge, b: Built, lat: Double, lng: Double) = TideForecast(
        requestLat = lat,
        requestLng = lng,
        modelLat = gauge.lat,
        modelLng = gauge.lng,
        fetchedMillis = b.builtMillis,
        curve = b.curve,
        // The heights are from the gauge's mean sea level, which is this far above its lowest tide.
        lowestTideM = b.lowestM,
        gauge = gauge
    )

    /** Keeps the worked-out tides (about 1 MB each a year ahead) of the gauges in use, [keep] and at most [MAX_CURVES] more. */
    private fun trim(keep: Int) {
        if (built.size <= MAX_CURVES) return
        val inUse = chosen.values.mapTo(HashSet()) { it.gauge.id } + keep
        built.keys.filter { it !in inUse }.take(built.size - MAX_CURVES).forEach { built.remove(it) }
    }

    /** How many gauges' tides are kept now (tests). */
    internal val builtCount: Int get() = built.size

    companion object {
        /** How far ahead a place's gauge tides are worked out: the date picker goes this far. */
        const val AHEAD_DAYS = 366
        /** A route's tide window is worked out to the end of tomorrow; this leaves room for a slow passage. */
        const val ROUTE_DAYS = 7
        private const val DAY_MS = 24 * 3_600_000L
        /** From this long back, so yesterday's chart is covered all day. */
        private const val BACK_MS = 3 * DAY_MS
        /** Worked out again after this, so the days behind are dropped and a year ahead is kept. */
        private const val REBUILD_MS = DAY_MS
        internal const val MAX_CURVES = 4
    }
}

/**
 * A place's tides, best first: Maritime Safety Queensland's official predictions where they
 * apply and are saved ([official]), else those of the built-in tide gauge it uses ([gauges]),
 * else the tide model's ([model]).
 */
internal fun placeTides(key: String, now: Long, official: OfficialTides, gauges: GaugeForecasts, model: () -> TideForecast?): TideForecast? =
    official.forecast(key, now) ?: gauges.forecast(key, now) ?: model()
