package au.opendepth.app.conditions

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import au.opendepth.app.MainActivity
import au.opendepth.app.R
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavSettingsRepository
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.nav.SeaSpeedUnit
import au.opendepth.app.util.DisplayTime
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/** A place the alert watches: the forecast within [radiusKm] of it, the worst of its points counting ([ConditionsAlerts.placePoints]). */
data class AlertPlace(val id: String, val name: String, val lat: Double, val lng: Double, val radiusKm: Double)

/**
 * Good-weather alerts: the user picks up to [AlertRules.MAX_PLACES] places
 * (a point and a radius on the map), the most wind, gusts and waves they'll
 * go out in, and the hours and days that suit them. Every few hours Android
 * wakes a small job for a few seconds (the app itself doesn't run) that
 * fetches each place's forecast and says when a day starts, or stops,
 * looking good.
 */
data class AlertRules(
    val enabled: Boolean = false,
    val windMaxKn: Double = 12.0,
    /** 0: no limit on gusts. */
    val gustMaxKn: Double = 0.0,
    val waveMaxM: Double = 1.5,
    /** Today and up to this many days after it. */
    val daysAhead: Int = 3,
    /** Calendar.SUNDAY (1) to Calendar.SATURDAY (7). */
    val weekdays: Set<Int> = ALL_DAYS,
    /** Hours in a row the limits must hold. */
    val minHours: Int = 4,
    /** The earliest hour a good stretch may start; null: sunrise. */
    val fromHour: Int? = null,
    /** The hour it must be over by; null: sunset. */
    val toHour: Int? = null,
    /** None: the Sea conditions spot instead. */
    val places: List<AlertPlace> = emptyList(),
    /** Saving the place's forecast, so it's there when the app opens: [SAVE_ANY], [SAVE_WIFI] or [SAVE_OFF]. */
    val saveForecast: String = SAVE_ANY
) {
    companion object {
        val ALL_DAYS = (1..7).toSet()
        val WEEKENDS = setOf(Calendar.SATURDAY, Calendar.SUNDAY)
        const val SAVE_ANY = "any"
        const val SAVE_WIFI = "wifi"
        const val SAVE_OFF = "off"
        const val MAX_PLACES = 3
    }
}

/** A good stretch of a day: [from] to [to] (the end of its last hour), with the worst and calmest of it. */
data class GoodWindow(
    val day: Long, val from: Long, val to: Long, val maxWindKn: Double, val maxWaveM: Double,
    val minWindKn: Double = maxWindKn,
    val maxGustKn: Double = Double.NaN,
    /** Where the wind mostly comes from, degrees; NaN when unknown. */
    val windFromDeg: Double = Double.NaN
)

/** What changed at a place since the user was last told: days that now look good, and ones that no longer do. */
data class PlaceNews(val place: AlertPlace, val good: List<GoodWindow>, val newDays: List<GoodWindow>, val goneDays: List<Long>) {
    val hasNews: Boolean get() = newDays.isNotEmpty() || goneDays.isNotEmpty()
}

object ConditionsAlerts {

    const val KEY_RULES = "conditions_alert_rules"
    private const val KEY_SEEN = "conditions_alert_seen"
    /** The zone the days in [KEY_SEEN] are in. */
    private const val KEY_SEEN_ZONE = "conditions_alert_seen_zone"
    /** The old "days told" list (one spot): cleared with the rules. */
    private const val KEY_TOLD = "conditions_alert_told"
    private const val WORK = "conditions-alerts"
    private const val CHANNEL = "conditions_alerts"
    private const val HOUR_MS = 3_600_000L
    private const val DAY_MS = 24 * HOUR_MS
    private const val KNOTS_PER_MS = 1.943844
    /** How often the job runs. Android may run it a little later to save battery. */
    const val CHECK_HOURS = 4L
    /** No notifications from this hour of the evening to [MORNING_HOUR]: they wait for the first check after it. */
    private const val EVENING_HOUR = 21
    private const val MORNING_HOUR = 7
    /** The saved forecast's area: this far each way from the place (more if its radius is bigger). */
    private const val SAVE_RADIUS_KM = 100.0
    /**
     * A saved forecast round the place that already reaches the good days and is newer than this
     * isn't downloaded again. A day: the copy is only there for when the app opens offline (online,
     * the app renews the area on show itself), and each download is up to 512 calls.
     */
    private const val FRESH_MS = 24 * HOUR_MS
    const val AREA_PREFIX = "alert-"
    private const val ALERT_ID = 4207
    private val gson = Gson()

    /** The saved rules; anything missing or unreadable falls back to the defaults (Gson leaves absent fields null). */
    @Suppress("SENSELESS_COMPARISON", "USELESS_ELVIS")
    fun load(prefs: SharedPreferences): AlertRules {
        val raw = prefs.getString(KEY_RULES, null) ?: return AlertRules()
        val r = runCatching { gson.fromJson(raw, AlertRules::class.java) }.getOrNull() ?: return AlertRules()
        val d = AlertRules()
        val days: Set<Int>? = r.weekdays
        val places: List<AlertPlace?>? = r.places
        val save: String? = r.saveForecast
        return AlertRules(
            enabled = r.enabled,
            windMaxKn = r.windMaxKn.takeIf { it > 0 } ?: d.windMaxKn,
            gustMaxKn = r.gustMaxKn.coerceAtLeast(0.0),
            waveMaxM = r.waveMaxM.takeIf { it > 0 } ?: d.waveMaxM,
            daysAhead = r.daysAhead.coerceIn(1, 7),
            weekdays = days?.filter { it in 1..7 }?.toSet()?.ifEmpty { null } ?: AlertRules.ALL_DAYS,
            minHours = r.minHours.takeIf { it > 0 } ?: d.minHours,
            fromHour = r.fromHour?.takeIf { it in 0..23 },
            toHour = r.toHour?.takeIf { it in 1..24 },
            places = places.orEmpty().filterNotNull().filter { it.id != null && it.name != null }.take(AlertRules.MAX_PLACES),
            saveForecast = save?.takeIf { it in setOf(AlertRules.SAVE_ANY, AlertRules.SAVE_WIFI, AlertRules.SAVE_OFF) } ?: d.saveForecast
        )
    }

    /**
     * Saves [rules] and (re)schedules the job. What the user has been told is forgotten, so the
     * next check reports afresh under the new rules; a removed place's saved forecast goes too.
     */
    fun save(context: Context, prefs: SharedPreferences, rules: AlertRules) {
        val before = load(prefs)
        prefs.edit().putString(KEY_RULES, gson.toJson(rules)).remove(KEY_SEEN).remove(KEY_SEEN_ZONE).remove(KEY_TOLD).apply()
        val kept = rules.places.map { it.id }.toSet()
        val gone = before.places.filter { it.id !in kept }
        if (gone.isNotEmpty()) {
            val store = ConditionsStore(conditionsDir(context))
            gone.forEach { runCatching { store.delete(areaId(it)) } }
        }
        schedule(context, rules.enabled)
    }

    fun schedule(context: Context, on: Boolean) {
        val work = WorkManager.getInstance(context)
        if (!on) {
            work.cancelUniqueWork(WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<AlertWorker>(CHECK_HOURS, TimeUnit.HOURS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .setRequiresBatteryNotLow(true)
                    .build()
            )
            .build()
        work.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    fun conditionsDir(context: Context) = File(context.filesDir, "conditions")

    /** The saved-forecast id for [place]. */
    fun areaId(place: AlertPlace) = AREA_PREFIX + place.id

    /**
     * The good stretches in [times] (hourly), one per day at most: the
     * longest run of hours inside the user's hours (sunrise to sunset unless
     * set) with wind, gusts and waves within the limits, if it's at least
     * [AlertRules.minHours] long. The functions give NaN where there's no
     * forecast (no gusts: no gust limit). Pure, unit-tested.
     *
     * Set hours are clock hours in [zone], the zone times are shown in, and so are their days.
     * Sunrise to sunset (no hours set) goes by the place's own days, from one solar midnight
     * there to the next, whatever the zone: a zone far from the place's would otherwise cut its
     * daylight in two at its midnight, and the weekdays picked are the place's. Each is
     * labelled ([GoodWindow.day]) with the day its middle falls on in [zone].
     */
    fun findWindows(
        times: LongArray, windKn: (Long) -> Double, waveM: (Long) -> Double,
        rules: AlertRules, now: Long, lat: Double, lng: Double, zone: TimeZone = DisplayTime.timeZone,
        gustKn: (Long) -> Double = { Double.NaN },
        windFromDeg: (Long) -> Double = { Double.NaN }
    ): List<GoodWindow> {
        return alertDays(rules, now, lat, lng, zone).mapNotNull { bestRun(it, times, windKn, waveM, gustKn, windFromDeg, rules, now) }
    }

    private fun alertDays(rules: AlertRules, now: Long, lat: Double, lng: Double, zone: TimeZone): List<AlertDay> =
        if (rules.fromHour == null && rules.toHour == null) placeDays(rules, now, lat, lng, zone) else clockDays(rules, now, lat, lng, zone)

    /** The spans [findWindows] looks in for [place]: a stretch told before outside them wasn't checked, so isn't gone. */
    fun daysLookedAt(rules: AlertRules, now: Long, place: AlertPlace, zone: TimeZone): List<LongRange> =
        alertDays(rules, now, place.lat, place.lng, zone).map { it.start until it.end }

    /** A day the alert looks at: [label] (midnight in the zone shown), its span, and which of its hours count. */
    private class AlertDay(val label: Long, val start: Long, val end: Long, val inHours: (Long) -> Boolean)

    /** Today and [AlertRules.daysAhead] more, midnight to midnight in [zone], on the weekdays picked. */
    private fun clockDays(rules: AlertRules, now: Long, lat: Double, lng: Double, zone: TimeZone): List<AlertDay> {
        val cal = Calendar.getInstance(zone).apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
        // The clock hour on that day (adding hours to midnight is an hour out on daylight-saving days).
        fun hourOf(dayStart: Long, dayEnd: Long, hour: Int): Long = if (hour >= 24) dayEnd else Calendar.getInstance(zone).run {
            timeInMillis = dayStart
            set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
            timeInMillis
        }
        val out = mutableListOf<AlertDay>()
        repeat(rules.daysAhead + 1) {
            val dayStart = cal.timeInMillis
            val weekday = cal.get(Calendar.DAY_OF_WEEK)
            cal.add(Calendar.DAY_OF_MONTH, 1)
            val dayEnd = cal.timeInMillis
            if (weekday !in rules.weekdays) return@repeat
            val sky = Astro.day(dayStart, lat, lng, dayEnd - dayStart)
            val sunrise = sky.sunrise ?: (dayStart + 6 * HOUR_MS)
            val sunset = sky.sunset ?: (dayStart + 18 * HOUR_MS)
            // A day in a zone far from the place's can start in daylight: its sunset comes before
            // its sunrise, and the light is at both ends of it.
            val split = sunrise > sunset
            fun daylight(t: Long) = if (split) t <= sunset || t >= sunrise else t in sunrise..sunset
            val first = rules.fromHour?.let { hourOf(dayStart, dayEnd, it) }
            // Sunset: an hour starting before it counts. A set hour: the stretch is over by then.
            val lastStart = rules.toHour?.let { hourOf(dayStart, dayEnd, it) - HOUR_MS }
            out += AlertDay(dayStart, dayStart, dayEnd) { t ->
                (if (first != null) t >= first else if (split) daylight(t) else t >= sunrise) &&
                    (if (lastStart != null) t <= lastStart else if (split) daylight(t) else t <= sunset)
            }
        }
        return out
    }

    /**
     * The place's own days, solar midnight to solar midnight at [lng] (local mean time), whose
     * middle falls from today to [AlertRules.daysAhead] days on in [zone], on the weekdays picked
     * (the place's): sunrise to sunset in each, never cut by a midnight.
     */
    private fun placeDays(rules: AlertRules, now: Long, lat: Double, lng: Double, zone: TimeZone): List<AlertDay> {
        val shift = Math.round(lng / 15.0 * HOUR_MS)
        val zoneId = zone.toZoneId()
        val today = DisplayTime.startOfDay(now, 0, zoneId)
        val lastDay = DisplayTime.startOfDay(now, rules.daysAhead, zoneId)
        // From the day before the one now is in: its middle can still be today in the zone shown.
        val firstDate = Math.floorDiv(now + shift, DAY_MS) - 1
        return (0..rules.daysAhead + 2).mapNotNull { i ->
            val date = firstDate + i
            val start = date * DAY_MS - shift
            val end = start + DAY_MS
            val label = DisplayTime.startOfDay(start + DAY_MS / 2, 0, zoneId)
            if (label < today || label > lastDay) return@mapNotNull null
            // Calendar's weekdays: Sunday 1 to Saturday 7.
            val weekday = java.time.LocalDate.ofEpochDay(date).dayOfWeek.value % 7 + 1
            if (weekday !in rules.weekdays) return@mapNotNull null
            val sky = Astro.day(start, lat, lng, DAY_MS)
            val sunrise = sky.sunrise ?: (start + 6 * HOUR_MS)
            val sunset = sky.sunset ?: (start + 18 * HOUR_MS)
            // Far north or south a summer sunset can fall after solar midnight: light at both ends.
            if (sunrise > sunset) AlertDay(label, start, end) { t -> t <= sunset || t >= sunrise }
            else AlertDay(label, start, end) { t -> t in sunrise..sunset }
        }
    }

    /** The longest good run of [day]'s hours, if it's long enough. */
    private fun bestRun(
        day: AlertDay, times: LongArray, windKn: (Long) -> Double, waveM: (Long) -> Double,
        gustKn: (Long) -> Double, windFromDeg: (Long) -> Double, rules: AlertRules, now: Long
    ): GoodWindow? {
        var best: GoodWindow? = null
        var runStart = -1L
        var runEnd = -1L
        var maxWind = 0.0
        var minWind = 0.0
        var maxWave = 0.0
        var maxGust = Double.NaN
        var dirX = 0.0
        var dirY = 0.0
        fun close() {
            if (runStart < 0) return
            val hours = ((runEnd - runStart) / HOUR_MS).toInt()
            if (hours >= rules.minHours && (best == null || runEnd - runStart > best!!.to - best!!.from)) {
                val dir = if (dirX == 0.0 && dirY == 0.0) Double.NaN else (Math.toDegrees(atan2(dirX, dirY)) + 360) % 360
                best = GoodWindow(day.label, runStart, runEnd, maxWind, maxWave, minWind, maxGust, dir)
            }
            runStart = -1L
        }
        for (t in times) {
            if (t < day.start || t >= day.end) continue
            // An hour counts when it's inside the hours and still to come.
            val usable = day.inHours(t) && t + HOUR_MS > now
            val wind = windKn(t)
            val wave = waveM(t)
            val gust = gustKn(t)
            val gustOk = rules.gustMaxKn <= 0 || !gust.isFinite() || gust <= rules.gustMaxKn
            val ok = usable && wind.isFinite() && wave.isFinite() && wind <= rules.windMaxKn && wave <= rules.waveMaxM && gustOk
            if (ok) {
                if (runStart < 0) {
                    runStart = t; maxWind = wind; minWind = wind; maxWave = wave; maxGust = Double.NaN; dirX = 0.0; dirY = 0.0
                }
                runEnd = t + HOUR_MS
                maxWind = max(maxWind, wind)
                minWind = minOf(minWind, wind)
                maxWave = max(maxWave, wave)
                if (gust.isFinite()) maxGust = if (maxGust.isNaN()) gust else max(maxGust, gust)
                val d = windFromDeg(t)
                if (d.isFinite()) {
                    dirX += sin(Math.toRadians(d)) * max(wind, 0.1)
                    dirY += cos(Math.toRadians(d)) * max(wind, 0.1)
                }
            } else {
                close()
            }
        }
        close()
        return best
    }

    /** The Sea conditions spot, for an alert with no places of its own: the boat's last fix when following the GPS, else the chosen spot. */
    fun spot(prefs: SharedPreferences): Pair<Double, Double>? {
        // Same settings as ConditionsFeature's spot.
        val followGps = prefs.getBoolean("conditions_spot_gps", true)
        val raw = prefs.getString(if (followGps) "conditions_last_fix" else "conditions_spot", null) ?: return null
        val p = raw.split(',').mapNotNull { it.toDoubleOrNull() }
        return if (p.size == 2) p[0] to p[1] else null
    }

    /** The places to check: the user's, or the Sea conditions spot when there are none. */
    fun placesToCheck(rules: AlertRules, prefs: SharedPreferences): List<AlertPlace> =
        rules.places.ifEmpty { spot(prefs)?.let { (lat, lng) -> listOf(AlertPlace("spot", "Your spot", lat, lng, 0.0)) }.orEmpty() }

    /**
     * The points checked for [place]: its middle, and with a radius 8 more on the circle round it
     * (north, north-east, east and so on, each [AlertPlace.radiusKm] out), so every point is inside
     * the circle the user drew. Each point is one forecast call for the sea and one for the wind.
     */
    fun placePoints(place: AlertPlace): List<Pair<Double, Double>> =
        placeGrids(place).flatMap { g -> g.lats.flatMap { lat -> g.lngs.map { lng -> lat to lng } } }

    /**
     * [placePoints] as the forecast is asked for them. A forecast grid is rows by columns and a
     * circle isn't, so it's three small ones (the first holds the middle): the middle with the
     * points north and south of it, the points east and west, and the four between, at
     * radius/√2 on each axis.
     */
    fun placeGrids(place: AlertPlace): List<GeoGrid> {
        if (place.radiusKm < 1.0) return listOf(GeoGrid(doubleArrayOf(place.lat), doubleArrayOf(place.lng)))
        val dLat = place.radiusKm / 111.0
        val dLng = place.radiusKm / (111.0 * cos(Math.toRadians(place.lat)).coerceAtLeast(0.2))
        val diagLat = dLat * sqrt(0.5)
        val diagLng = dLng * sqrt(0.5)
        return listOf(
            GeoGrid(doubleArrayOf(place.lat - dLat, place.lat, place.lat + dLat), doubleArrayOf(place.lng)),
            GeoGrid(doubleArrayOf(place.lat), doubleArrayOf(place.lng - dLng, place.lng + dLng)),
            GeoGrid(doubleArrayOf(place.lat - diagLat, place.lat + diagLat), doubleArrayOf(place.lng - diagLng, place.lng + diagLng))
        )
    }

    /**
     * The forecast calls the checks use a day: each point of each place ([placePoints]; the spot,
     * one point, when there are no places) is a call to the sea forecast and another to the wind,
     * every [CHECK_HOURS] hours. Not counting saving a forecast when a day looks good, which is up to
     * [ConditionsFeature.MAX_POINTS_PER_SIDE]² + [ConditionsFeature.MAX_WIND_POINTS_PER_SIDE]² more
     * (512) each time.
     */
    fun callsPerDay(rules: AlertRules): Int {
        val points = if (rules.places.isEmpty()) 1 else rules.places.sumOf { placePoints(it).size }
        return (24 / CHECK_HOURS).toInt() * points * 2
    }

    /** The worst of [values] that are known; NaN when none is. */
    fun worst(values: DoubleArray): Double {
        var w = Double.NaN
        for (v in values) if (v.isFinite()) w = if (w.isNaN()) v else max(w, v)
        return w
    }

    /** Fetches each place's forecast at its few points ([placePoints]) and finds the good stretches. Off the main thread. */
    fun check(prefs: SharedPreferences, now: Long = System.currentTimeMillis()): Pair<AlertRules, List<Pair<AlertPlace, List<GoodWindow>>>>? {
        val rules = load(prefs)
        val places = placesToCheck(rules, prefs)
        if (places.isEmpty()) return null
        val client = ConditionsClient.forApp(prefs)
        var failure: Throwable? = null
        val results = places.mapNotNull { place ->
            runCatching { place to checkPlace(client, place, rules, now) }
                .onFailure { failure = it; DiagnosticLog.logError("Alerts", "forecast for ${place.name} FAILED", it) }
                .getOrNull()
        }
        if (results.isEmpty()) failure?.let { throw it }
        return rules to results
    }

    private fun checkPlace(client: ConditionsClient, place: AlertPlace, rules: AlertRules, now: Long): List<GoodWindow> {
        val days = (rules.daysAhead + 1).coerceIn(1, ConditionsClient.MAX_DAYS)
        // The main service out of reach or at its limit: the backup still has the wind and the waves.
        // Once the main service has failed, the rest of the place's points go straight to the backup.
        var mainFailed: Throwable? = null
        val forecasts = placeGrids(place).map { grid ->
            val main = if (mainFailed == null) runCatching { client.forecast(grid, days) }.onFailure { mainFailed = it }.getOrNull() else null
            main ?: runCatching { client.backupForecast(grid, days) }.getOrElse { throw mainFailed!! }
        }
        // Each point, with the forecast it's in.
        val points = forecasts.flatMap { f -> f.grid.lats.flatMap { lat -> f.grid.lngs.map { lng -> Triple(f, lat, lng) } } }
        fun each(value: (ForecastGrid, Double, Double) -> Double) = DoubleArray(points.size) { i -> value(points[i].first, points[i].second, points[i].third) }
        fun windAt(f: ForecastGrid, lat: Double, lng: Double, t: Long): Double {
            val u = f.sample(ForecastField.WIND_U, lat, lng, t)
            val v = f.sample(ForecastField.WIND_V, lat, lng, t)
            return if (u.isNaN() || v.isNaN()) Double.NaN else hypot(u.toDouble(), v.toDouble()) * KNOTS_PER_MS
        }
        val wind = { t: Long -> worst(each { f, lat, lng -> windAt(f, lat, lng, t) }) }
        val gust = { t: Long -> worst(each { f, lat, lng -> f.sample(ForecastField.GUST, lat, lng, t).toDouble() * KNOTS_PER_MS }) }
        val wave = { t: Long -> worst(each { f, lat, lng -> f.sample(ForecastField.WAVE_HEIGHT, lat, lng, t).toDouble() }) }
        // The middle is in the first grid.
        val middle = forecasts.first()
        val from = { t: Long ->
            val u = middle.sample(ForecastField.WIND_U, place.lat, place.lng, t)
            val v = middle.sample(ForecastField.WIND_V, place.lat, place.lng, t)
            if (u.isNaN() || v.isNaN()) Double.NaN else (Math.toDegrees(atan2(-u.toDouble(), -v.toDouble())) + 360) % 360
        }
        return findWindows(middle.times, wind, wave, rules, now, place.lat, place.lng, gustKn = gust, windFromDeg = from)
    }

    // What changed ---------------------------------------------------------------------

    private val seenType = object : TypeToken<Map<String, Map<String, List<Long>>>>() {}.type

    private fun dayKey(millis: Long, zone: TimeZone) = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = zone }.format(Date(millis))

    /** What the user was last told: place id → day → [from, to], each stretch under its day's key ([dayKey]) in the zone [KEY_SEEN_ZONE] names. */
    private fun seen(prefs: SharedPreferences): Map<String, Map<String, List<Long>>> =
        prefs.getString(KEY_SEEN, null)?.let { json ->
            runCatching { gson.fromJson<Map<String, Map<String, List<Long>>>>(json, seenType) }.getOrNull()
        }.orEmpty()

    /**
     * Whether what was told was keyed by days in [zone]. Told under another zone (the zone for
     * times shown was changed, or the phone's moved), its day keys mean other days: only the
     * stretches themselves are compared then. Older builds kept no zone: taken as the same.
     */
    private fun toldInZone(prefs: SharedPreferences, zone: TimeZone): Boolean =
        prefs.getString(KEY_SEEN_ZONE, null)?.let { it == zone.id } ?: true

    /**
     * What's new at each place since the user was last told. With [rules], a stretch told before
     * that falls outside the days now looked at ([daysLookedAt]: the days moved with a change of
     * zone) isn't counted as gone.
     */
    fun news(
        prefs: SharedPreferences, results: List<Pair<AlertPlace, List<GoodWindow>>>, now: Long,
        zone: TimeZone = DisplayTime.timeZone, rules: AlertRules? = null
    ): List<PlaceNews> {
        val told = seen(prefs)
        val sameZone = toldInZone(prefs, zone)
        return results.map { (place, good) ->
            val spans = rules?.let { daysLookedAt(it, now, place, zone) }
            compare(place, good, told[place.id].orEmpty(), now, zone, sameZone) { t -> spans == null || spans.any { t in it } }
        }
    }

    /**
     * Days that now look good, and good days ([before]: day → [from, to]) that no longer do.
     * A stretch that overlaps one told before is the same news, whatever day it's under (the
     * zone for times changed); with [sameZone], a day told before is too, though its stretch
     * moved. Not ones that simply went by: a stretch told before counts as gone only if it
     * hadn't started, and only if it starts in a day looked at this time ([lookedAt]). Pure, unit-tested.
     */
    fun compare(
        place: AlertPlace, good: List<GoodWindow>, before: Map<String, List<Long>>, now: Long, zone: TimeZone,
        sameZone: Boolean = true, lookedAt: (Long) -> Boolean = { true }
    ): PlaceNews {
        val told = before.mapNotNull { (key, window) -> if (window.size >= 2) Triple(key, window[0], window[1]) else null }
        fun overlaps(from: Long, to: Long, otherFrom: Long, otherTo: Long) = from < otherTo && otherFrom < to
        val keys = if (sameZone) good.map { dayKey(it.day, zone) }.toSet() else emptySet()
        val fresh = good.filter { w ->
            (!sameZone || dayKey(w.day, zone) !in before) && told.none { (_, from, to) -> overlaps(w.from, w.to, from, to) }
        }
        val gone = told.filter { (key, from, to) ->
            from > now && lookedAt(from) && key !in keys && good.none { overlaps(it.from, it.to, from, to) }
        }.map { it.second }.sorted()
        return PlaceNews(place, good, fresh, gone)
    }

    /**
     * Remembers what the user has now been told, forgetting days gone by, with the zone its days
     * are in. A place missing from [results] (its forecast couldn't be had this time) keeps what
     * it was told before, so its good days aren't reported again as new next time.
     */
    fun remember(prefs: SharedPreferences, results: List<Pair<AlertPlace, List<GoodWindow>>>, zone: TimeZone = DisplayTime.timeZone) {
        val map = seen(prefs) + results.associate { (place, good) -> place.id to good.associate { dayKey(it.day, zone) to listOf(it.from, it.to) } }
        prefs.edit().putString(KEY_SEEN, gson.toJson(map)).putString(KEY_SEEN_ZONE, zone.id).apply()
    }

    /** Evening and night: news waits for the morning. On the phone's clock, whatever zone times are shown in: it's about not waking anyone. */
    fun quietHours(now: Long, zone: TimeZone = TimeZone.getDefault()): Boolean {
        val hour = Calendar.getInstance(zone).apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
        return hour >= EVENING_HOUR || hour < MORNING_HOUR
    }

    // Saving the forecast for the app ------------------------------------------------------

    private fun onUnmeteredNetwork(context: Context): Boolean {
        if (au.opendepth.app.util.NetworkGate.offlineTest) return false
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /**
     * How many days of forecast to save round a place whose good days end at [lastGood], or null
     * when there's no need: one of [covering] (saved areas round the place) was downloaded in
     * the last [FRESH_MS] (a day) and already reaches [lastGood], or reaches as far as a download
     * of that many days did when it was made (a stretch beyond the longest forecast can't be had
     * by downloading again, so it mustn't bring a download at every check). A copy that falls
     * short of the good days is replaced however new it is.
     *
     * At least [setting] days ("Days of forecast to save"), more when the good days are further
     * off, at most [ConditionsClient.MAX_DAYS]. More days cost no more calls (a call is a point).
     * Pure, unit-tested.
     */
    fun daysToSave(lastGood: Long, setting: Int, covering: List<ConditionsStore.Summary>, now: Long): Int? {
        val needed = ceil((lastGood - now / HOUR_MS * HOUR_MS).toDouble() / DAY_MS).toInt()
        val days = max(setting, needed).coerceIn(1, ConditionsClient.MAX_DAYS)
        val saved = covering.any { s ->
            val until = s.forecastUntilMillis ?: return@any false
            // A download of [days] reaches at least this far from the hour it was made (12 hours more, in fact).
            val reach = s.fetchedMillis / HOUR_MS * HOUR_MS + days * DAY_MS
            // Saved during this check counts (a little after [now]); much later is a clock that was changed.
            val age = now - s.fetchedMillis
            age < FRESH_MS && age > -HOUR_MS && until >= minOf(lastGood, reach)
        }
        return if (saved) null else days
    }

    /**
     * For each place with a good day coming: downloads the forecast round it,
     * far enough ahead to reach its last good day (unless one saved in the
     * last day already has it: [daysToSave]), so it's on the map
     * straight away when the app opens, even offline. Each place has one
     * saved copy, replaced each time; the app removes it once its forecast
     * has run out, like any other. Up to 512 calls a place, inside the
     * [CallBudget]: when that refuses, nothing more is tried until the next check.
     */
    fun saveForecasts(context: Context, prefs: SharedPreferences, rules: AlertRules, results: List<Pair<AlertPlace, List<GoodWindow>>>, now: Long) {
        if (rules.saveForecast == AlertRules.SAVE_OFF) return
        if (results.all { it.second.isEmpty() }) return
        if (rules.saveForecast == AlertRules.SAVE_WIFI && !onUnmeteredNetwork(context)) {
            DiagnosticLog.log("Alerts", "forecast not saved: not on Wi-Fi")
            return
        }
        val store = ConditionsStore(conditionsDir(context))
        val setting = prefs.getInt(ConditionsFeature.KEY_DAYS, ConditionsFeature.DEFAULT_DAYS)
        val client = ConditionsClient.forApp(prefs)
        for ((place, good) in results) {
            if (good.isEmpty()) continue
            // Every saved area round the place: a newer, shorter one (My spot's) mustn't hide a copy that
            // already reaches the good days, or each check after the spot's update would download again.
            // The notification opens the one that reaches furthest ([ConditionsFeature.showAlertPlace]).
            val covering = store.summaries().filter { place.lat in it.south..it.north && place.lng in it.west..it.east }
            val days = daysToSave(good.maxOf { it.to }, setting, covering, now) ?: continue
            val b = ConditionsFeature.boxAround(place.lat, place.lng, max(SAVE_RADIUS_KM, place.radiusKm * 2))
            val span = max(b[2] - b[0], b[3] - b[1])
            val grid = GeoGrid.covering(b[0], b[1], b[2], b[3],
                max(ConditionsFeature.MIN_STEP_DEG, span / (ConditionsFeature.MAX_POINTS_PER_SIDE - 1)), ConditionsFeature.MAX_POINTS_PER_SIDE)
            val windGrid = GeoGrid.covering(b[0], b[1], b[2], b[3],
                max(ConditionsFeature.MIN_STEP_DEG, span / (ConditionsFeature.MAX_WIND_POINTS_PER_SIDE - 1)), ConditionsFeature.MAX_WIND_POINTS_PER_SIDE)
            val saved = runCatching {
                val forecast = client.forecast(grid, days, windGrid)
                val old = store.load(areaId(place))
                store.save(
                    ConditionsArea(
                        id = areaId(place), name = place.name, south = b[0], west = b[1], north = b[2], east = b[3],
                        fetchedMillis = System.currentTimeMillis(), forecast = forecast,
                        satellites = old?.satellites.orEmpty(),
                        belowDepthM = old?.belowDepthM ?: ConditionsArea.DEFAULT_BELOW_DEPTH_M,
                        // A wind outlook saved here by hand is kept (this job never downloads one).
                        outlook = WindOutlook.keep(old?.takeIf { it.sameBoundsAs(b[0], b[1], b[2], b[3]) }?.outlook, forecast.endMillis)
                    )
                )
                DiagnosticLog.log("Alerts", "saved $days days of forecast round ${place.name}")
            }.onFailure { DiagnosticLog.logError("Alerts", "saving the forecast round ${place.name} FAILED", it) }
            // The service's limit, or the app's share of it: the other places would be refused too.
            if (saved.exceptionOrNull() is LimitReachedException) break
        }
    }

    // Telling the user ----------------------------------------------------------------

    private fun compass(deg: Double): String {
        if (!deg.isFinite()) return ""
        val names = arrayOf("N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE", "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW")
        return names[((((deg % 360) + 360) % 360) / 22.5 + 0.5).toInt() % 16]
    }

    /** The user's units, as the rest of the app has them (Settings → units). */
    fun units(prefs: SharedPreferences): NavUnits = NavSettingsRepository(prefs).load().units

    /** A wind speed given in knots as a whole number of [unit] (a force for Beaufort). */
    private fun windFigure(knots: Double, unit: SeaSpeedUnit): Int =
        if (unit == SeaSpeedUnit.BEAUFORT) SeaSpeedUnit.beaufort(knots) else Math.round(knots * unit.perKnot).toInt()

    /**
     * One line for a good day, in the user's [units]: "Sat 22 Nov · 06:00–13:00 · wind 8–11 kn SE,
     * gusts 15 · waves 0.6 m".
     */
    fun line(w: GoodWindow, units: NavUnits = NavUnits(), zone: TimeZone = DisplayTime.timeZone): String {
        val day = SimpleDateFormat("EEE d MMM", Locale.getDefault()).apply { timeZone = zone }
        val clock = SimpleDateFormat("HH:mm", Locale.getDefault()).apply { timeZone = zone }
        val unit = units.wind
        val lo = windFigure(w.minWindKn, unit)
        val hi = windFigure(w.maxWindKn, unit)
        val from = compass(w.windFromDeg)
        val wind = (if (lo < hi) "$lo–$hi ${unit.label}" else "$hi ${unit.label}") + (if (from.isEmpty()) "" else " $from") +
            (if (w.maxGustKn.isFinite() && w.maxGustKn > w.maxWindKn * 1.15) ", gusts ${windFigure(w.maxGustKn, unit)}" else "")
        return "${day.format(Date(w.day))} · ${clock.format(Date(w.from))}–${clock.format(Date(w.to))} · wind $wind · " +
            "waves ${NavFormat(units, zone).waveHeight(w.maxWaveM)}"
    }

    /** "Saturday", "Sat and Sun", "Fri, Sat and Sun", "4 days". */
    private fun dayNames(days: List<Long>, zone: TimeZone): String {
        val sorted = days.sorted()
        val long = SimpleDateFormat("EEEE", Locale.getDefault()).apply { timeZone = zone }
        val short = SimpleDateFormat("EEE", Locale.getDefault()).apply { timeZone = zone }
        return when (sorted.size) {
            1 -> long.format(Date(sorted[0]))
            2, 3 -> sorted.dropLast(1).joinToString(", ") { short.format(Date(it)) } + " and " + short.format(Date(sorted.last()))
            else -> "${sorted.size} days"
        }
    }

    /** Who the alerts' forecast comes from, said next to it (Open-Meteo asks for that). */
    const val FORECAST_CREDIT = "Forecast: Open-Meteo.com (CC BY 4.0), or NOAA (PacIOOS) as a backup."

    /**
     * True when an alert can actually be seen: notifications allowed for the app (Android 13+
     * asks) and the alerts' channel not turned off. Android drops a notification quietly otherwise.
     */
    fun canNotify(context: Context): Boolean {
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val channel = context.getSystemService(NotificationManager::class.java)?.getNotificationChannel(CHANNEL)
        return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Posts one notification per place with news, in the user's [units]; returns how many were posted. */
    fun notifyNews(context: Context, news: List<PlaceNews>, units: NavUnits): Int {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return 0
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Good-weather alerts", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "When the forecast at your places is inside your wind and wave limits, or stops being"
        })
        var posted = 0
        // Days and times in the zone the app shows them in; said when that isn't the phone's.
        val zone = DisplayTime.timeZone
        val zoneNote = DisplayTime.header()?.let { "$it. " }.orEmpty()
        for (n in news.filter { it.hasNews }) {
            val place = n.place
            val title = if (n.newDays.isNotEmpty()) {
                "${place.name}: ${dayNames(n.newDays.map { it.day }, zone)} look${if (n.newDays.size == 1) "s" else ""} good"
            } else {
                "${place.name}: ${dayNames(n.goneDays, zone)} no longer look${if (n.goneDays.size == 1) "s" else ""} good"
            }
            val dayName = SimpleDateFormat("EEE d MMM", Locale.getDefault()).apply { timeZone = zone }
            val lines = n.good.sortedBy { it.day }.map { line(it, units, zone) } + n.goneDays.map { "${dayName.format(Date(it))} · no longer looks good" }
            val where = if (place.radiusKm >= 1) "Worst of the forecast within ${place.radiusKm.toInt()} km. " else "Forecast at your spot. "
            val style = NotificationCompat.InboxStyle()
            lines.take(7).forEach { style.addLine(it) }
            style.setSummaryText(where + zoneNote + "Check it before you go. " + FORECAST_CREDIT)
            val open = PendingIntent.getActivity(
                context, place.id.hashCode(),
                Intent(context, MainActivity::class.java)
                    .setAction(MainActivity.ACTION_SHOW_ALERT_PLACE)
                    .putExtra(MainActivity.EXTRA_ALERT_LAT, place.lat)
                    .putExtra(MainActivity.EXTRA_ALERT_LNG, place.lng)
                    .putExtra(MainActivity.EXTRA_ALERT_RADIUS_KM, place.radiusKm)
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notification = NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_anchor)
                .setContentTitle(title)
                .setContentText(lines.firstOrNull().orEmpty())
                .setStyle(style)
                .setContentIntent(open)
                .setAutoCancel(true)
                .build()
            if (runCatching { manager.notify(ALERT_ID + (place.id.hashCode() and 0xFFF), notification) }.isSuccess) posted++
        }
        return posted
    }

    class AlertWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
        override suspend fun doWork(): Result {
            val prefs = applicationContext.getSharedPreferences(MainActivity.PREFERENCES_NAME, Context.MODE_PRIVATE)
            if (!load(prefs).enabled) return Result.success()
            // The offline test is on: as with no signal, nothing is fetched; the next check tries.
            if (au.opendepth.app.util.NetworkGate.offlineTest) {
                DiagnosticLog.log("Alerts", "check skipped: offline test on")
                return Result.success()
            }
            return runCatching {
                val now = System.currentTimeMillis()
                val (rules, results) = check(prefs, now) ?: return Result.success()
                // The forecast first, so it's there when the notification is tapped.
                runCatching { saveForecasts(applicationContext, prefs, rules, results, now) }
                // Days are kept as told only once they could be shown: with notifications off they
                // are kept back, so the first check after they're allowed brings every good day.
                if (!quietHours(now)) {
                    if (canNotify(applicationContext)) {
                        val zone = DisplayTime.timeZone
                        notifyNews(applicationContext, news(prefs, results, now, zone, rules), units(prefs))
                        remember(prefs, results, zone)
                    } else {
                        DiagnosticLog.log("Alerts", "news held: notifications off")
                    }
                }
                Result.success()
            }.getOrElse {
                DiagnosticLog.logError("Alerts", "check FAILED", it)
                // The forecast service's limit, or the app's share of it, lasts a while: asking again
                // within minutes (WorkManager's retry) would only be refused again. The next check tries.
                if (it is LimitReachedException) Result.success() else Result.retry()
            }
        }
    }
}
