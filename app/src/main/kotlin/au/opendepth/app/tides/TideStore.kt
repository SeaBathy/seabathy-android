package au.opendepth.app.tides

import android.content.Context
import android.content.SharedPreferences
import au.opendepth.app.BuildConfig
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.nav.NavGeo
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class TideMode { OFF, MODEL, MANUAL }

/** What the survey's depths are measured from. */
enum class TideDatum { MEAN_SEA_LEVEL, CHART_DATUM }

/**
 * How tides are applied. Heights are shown above chart datum (the lowest
 * tide, LAT) like a tide table: worked out from the tide model, unless
 * [chartDatumAuto] is off and [chartDatumBelowMslM] is typed in. [placeId]
 * null means "follow me": tides for where the boat is, refreshed as it travels.
 */
data class TideSettings(
    val mode: TideMode = TideMode.MODEL,
    val datum: TideDatum = TideDatum.MEAN_SEA_LEVEL,
    val chartDatumAuto: Boolean = true,
    val chartDatumBelowMslM: Double = 0.0,
    val manualHeightM: Double = 0.0,
    val showChip: Boolean = true,
    /** Add the tide to depth readouts (crosshair, navigation, alarms). */
    val correctDepths: Boolean = true,
    val placeId: String? = null,
    /** Set once the user has chosen where tides come from. */
    val locationChosen: Boolean = false,
    /** Days the tide chart shows: 1, 3, 5 or 7. */
    val chartDays: Int = 1,
    /** Bite times (solunar windows) on the tide chart and under it. */
    val biteTimes: Boolean = true
)

/** Chart datum below mean sea level, metres: the biggest tides on Earth put it about 8 m down. */
fun validChartDatum(m: Double): Boolean = m.isFinite() && m in 0.0..MAX_CHART_DATUM_M

/** A tide height above chart datum, metres: a little below it in odd weather, up to the biggest tides. */
fun validTideHeight(m: Double): Boolean = m.isFinite() && m in -2.0..MAX_TIDE_HEIGHT_M

const val MAX_CHART_DATUM_M = 10.0
const val MAX_TIDE_HEIGHT_M = 17.0

class TideSettingsRepository(private val preferences: SharedPreferences) {
    fun load(): TideSettings {
        val d = TideSettings()
        return TideSettings(
            mode = runCatching { TideMode.valueOf(preferences.getString(K_MODE, null) ?: "") }.getOrDefault(d.mode),
            datum = runCatching { TideDatum.valueOf(preferences.getString(K_DATUM, null) ?: "") }.getOrDefault(d.datum),
            chartDatumBelowMslM = preferences.getString(K_OFFSET, null)?.toDoubleOrNull()?.takeIf(::validChartDatum) ?: d.chartDatumBelowMslM,
            // In older builds the offset was always typed in; a sensible typed one is kept.
            chartDatumAuto = if (preferences.contains(K_AUTO)) {
                preferences.getBoolean(K_AUTO, true)
            } else {
                preferences.getString(K_OFFSET, null)?.toDoubleOrNull()?.takeIf { it != 0.0 && validChartDatum(it) } == null
            },
            manualHeightM = preferences.getString(K_MANUAL, null)?.toDoubleOrNull()?.takeIf(::validTideHeight) ?: d.manualHeightM,
            showChip = preferences.getBoolean(K_CHIP, d.showChip),
            correctDepths = preferences.getBoolean(K_CORRECT, d.correctDepths),
            placeId = preferences.getString(K_PLACE, null),
            locationChosen = preferences.getBoolean(K_CHOSEN, d.locationChosen),
            chartDays = runCatching { preferences.getInt(K_DAYS, d.chartDays) }.getOrNull()?.takeIf { it in TideChartSpan.DAYS } ?: d.chartDays,
            biteTimes = runCatching { preferences.getBoolean(K_BITES, d.biteTimes) }.getOrDefault(d.biteTimes)
        )
    }

    fun save(s: TideSettings) {
        preferences.edit()
            .putString(K_MODE, s.mode.name)
            .putString(K_DATUM, s.datum.name)
            .putString(K_OFFSET, s.chartDatumBelowMslM.toString())
            .putBoolean(K_AUTO, s.chartDatumAuto)
            .putString(K_MANUAL, s.manualHeightM.toString())
            .putBoolean(K_CHIP, s.showChip)
            .putBoolean(K_CORRECT, s.correctDepths)
            .putString(K_PLACE, s.placeId)
            .putBoolean(K_CHOSEN, s.locationChosen)
            .putInt(K_DAYS, TideChartSpan.validDays(s.chartDays))
            .putBoolean(K_BITES, s.biteTimes)
            .apply()
    }

    private companion object {
        const val K_MODE = "tide_mode"
        const val K_DATUM = "tide_datum"
        const val K_OFFSET = "tide_datum_offset_m"
        const val K_AUTO = "tide_datum_auto"
        const val K_MANUAL = "tide_manual_m"
        const val K_CHIP = "tide_show_chip"
        const val K_CORRECT = "tide_correct_depths"
        const val K_PLACE = "tide_place_id"
        const val K_CHOSEN = "tide_location_chosen"
        const val K_DAYS = "tide_chart_days"
        const val K_BITES = "tide_bite_times"
    }
}

/** A downloaded tide forecast for one place. */
class TideForecast(
    val requestLat: Double,
    val requestLng: Double,
    val modelLat: Double,
    val modelLng: Double,
    val fetchedMillis: Long,
    val curve: TideCurve,
    /** End of the tides saved for offline use, or null if none are. */
    val savedUntilMillis: Long? = null,
    /** Space the place's tide files take, bytes. */
    val storedBytes: Long = 0,
    /** The lowest tide here (LAT), metres from local mean sea level (negative), once worked out. */
    val lowestTideM: Double? = null,
    /**
     * The Maritime Safety Queensland station when these are its official predictions
     * ([modelLat]/[modelLng] are then the gauge's position), or null for the model.
     */
    val station: MsqStation? = null,
    /** Official tides drawn from MSQ's 10-minute predictions (not half cosines between highs and lows). */
    val tenMinute: Boolean = false,
    /**
     * The built-in tide gauge when these are worked out from its constants (TICON-4,
     * [GaugeForecasts]; [modelLat]/[modelLng] are then its position), or null.
     */
    val gauge: TideGauge? = null
) {
    /** How far the model's nearest ocean point (or the official station, or the tide gauge) is from the spot asked for. */
    val modelDistanceM: Double get() = NavGeo.distanceM(requestLat, requestLng, modelLat, modelLng)
}

/** How far ahead tides are saved for offline use. */
enum class SavePeriod(val label: String, private val days: Long = 0, private val months: Long = 0) {
    WEEK("1 week", days = 7),
    TWO_WEEKS("2 weeks", days = 14),
    MONTH("1 month", months = 1),
    THREE_MONTHS("3 months", months = 3),
    SIX_MONTHS("6 months", months = 6),
    YEAR("1 year", months = 12),
    TWO_YEARS("2 years", months = 24);

    /** The end of the period, at the end of that day. */
    fun endFrom(now: java.time.ZonedDateTime): java.time.ZonedDateTime =
        now.plusDays(days).plusMonths(months).toLocalDate().plusDays(1).atStartOfDay(now.zone).minusSeconds(1)
}

/** A town or place found by name. */
data class PlaceResult(val name: String, val detail: String, val lat: Double, val lng: Double)

/**
 * Modelled sea level from the Open-Meteo marine API (free, no key), one
 * forecast per place (or "follow me"), each cached to a file so it keeps
 * working offline for the days it covers (about nine). The API picks the nearest ocean
 * cell to the spot asked for, so a town or a point on land still gets the
 * tide just offshore. This is a global model, not an official tide table.
 * Near a Maritime Safety Queensland station its official predictions are used
 * instead ([official]), whenever they are saved; else near one of the built-in
 * tide gauges, its tides, worked out on the phone ([gauges]).
 */
class TideStore(context: Context) {

    private val cacheDir = File(context.filesDir, CACHE_DIR).apply { mkdirs() }
    private val client by lazy {
        OkHttpClient.Builder().addInterceptor(au.opendepth.app.util.NetworkGate.interceptor).dns(au.opendepth.app.util.FallbackDns).connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()
    }
    private val assets = context.applicationContext.assets

    /** Official Queensland predictions: the station list is read on first use. */
    private val official: OfficialTides by lazy {
        val index = runCatching { MsqStationIndex.parse(assets.open(MsqStationIndex.ASSET).use { it.readBytes().decodeToString() }) }
            .onFailure { DiagnosticLog.logError(TAG, "tide station list unreadable", it) }
            .getOrElse { MsqStationIndex(emptyList(), emptyList()) }
        OfficialTides(File(cacheDir, OFFICIAL_DIR), index, ::getOfficial)
    }

    /** Tides worked out from the built-in tide gauges' constants (TICON-4): the list is read on first use. */
    private val gauges: GaugeForecasts by lazy {
        val index = runCatching { GaugeIndex.read(assets.open(GaugeIndex.ASSET)) }
            .onFailure { DiagnosticLog.logError(TAG, "tide gauge list unreadable", it) }
            .getOrElse { GaugeIndex.empty() }
        GaugeForecasts(GaugeTides(index), cacheDir)
    }
    /** Short-range model forecasts, as downloaded (heights from the model's own zero). */
    private val forecasts = mutableMapOf<String, TideForecast>()

    /** Long-range tides (harmonic fits) saved for offline use. */
    private val saved = mutableMapOf<String, SavedTides>()

    /** The lowest tide (LAT) worked out for a place. */
    private val lowest = mutableMapOf<String, LowestTide>()

    /** Forecast and saved tides joined into one curve, rebuilt as time moves on. */
    private val merged = mutableMapOf<String, Pair<Long, TideForecast>>()

    init {
        // Before places, there was one cache file for wherever the user was.
        val legacy = File(context.filesDir, "tide_forecast.json")
        if (legacy.isFile) legacy.renameTo(File(cacheDir, "$FOLLOW_KEY.json"))
    }

    /**
     * Tides for a place ([placeTides]): official predictions where they apply and are
     * saved, else a nearby tide gauge's, else the model forecast while it lasts, then the
     * saved long-range prediction, from local mean sea level ([modelTides]). Null when
     * there are none.
     */
    fun forecast(key: String): TideForecast? {
        val now = System.currentTimeMillis()
        merged[key]?.let { (builtAt, value) ->
            // Kept while fresh, unless official tides have run out, or have just come to cover now (or a gauge's).
            val stillRight = when {
                value.station != null -> value.curve.covers(now)
                value.gauge != null -> !official.covers(key, now) && value.curve.covers(now)
                else -> !official.covers(key, now) && !gauges.covers(key, now)
            }
            if (now - builtAt < REBUILD_MS && stillRight) return value
        }
        val result = placeTides(key, now, official, gauges) { modelTides(forecasts[key], saved[key], lowest[key], now, storedBytes(key)) }
        // Only the place shown is kept: another's joined curve (a gauge's is a year) is built again when it is chosen.
        merged.keys.retainAll(setOf(key))
        if (result == null) merged.remove(key) else merged[key] = now to result
        return result
    }

    /** Loads a place's downloaded and saved tides from disk. */
    suspend fun load(key: String): TideForecast? = withContext(Dispatchers.IO) {
        // Reads the tide station and tide gauge lists here, off the main thread.
        if (official.index.stations.isEmpty()) DiagnosticLog.log(TAG, "no official tide stations")
        if (gauges.tides.index.gauges.isEmpty()) DiagnosticLog.log(TAG, "no tide gauges")
        if (key !in forecasts) {
            val file = file(key)
            if (file.isFile) {
                runCatching { parse(file.readText(), file.lastModified()) }
                    .onFailure { DiagnosticLog.logError(TAG, "tide cache unreadable; ignoring it", it) }
                    .getOrNull()
                    ?.let { forecasts[key] = it }
            }
        }
        if (key !in saved) {
            val file = savedFile(key)
            if (file.isFile) {
                runCatching { readSavedTides(file.readText()) }
                    .onFailure { DiagnosticLog.logError(TAG, "saved tides unreadable; ignoring them", it) }
                    .getOrNull()
                    ?.let { (entry, moved) ->
                        saved[key] = entry
                        // Saved by an older build: written back with its times put right, once.
                        if (moved) {
                            runCatching { writeWhole(file, savedTidesJson(entry)) }
                                .onFailure { DiagnosticLog.logError(TAG, "saved tides not updated; kept as they were", it) }
                        }
                    }
            }
        }
        if (key !in lowest) {
            val file = lowestFile(key)
            if (file.isFile) {
                runCatching { readLowestTide(file.readText()) }.getOrNull()?.let { lowest[key] = it }
            }
        }
        merged.remove(key)
        forecast(key)
    }

    /**
     * Downloads the past year of tides for [lat]/[lng], fits the tidal
     * harmonics and keeps them, so the tides are known offline for [period].
     * Takes a few seconds; the saved file is a few KB whatever the period.
     */
    suspend fun saveOffline(key: String, lat: Double, lng: Double, period: SavePeriod): TideForecast = withContext(Dispatchers.IO) {
        val (harmonics, root, shiftMs) = fitYear(lat, lng, userAsked = true)
        val low = lowestFrom(key, harmonics, lat, lng)
        val now = System.currentTimeMillis()
        val until = period.endFrom(java.time.ZonedDateTime.now()).toInstant().toEpochMilli()
        val entry = SavedTides(
            harmonics = harmonics,
            untilMillis = until,
            requestLat = lat,
            requestLng = lng,
            modelLat = root.get("latitude")?.asDouble ?: lat,
            modelLng = root.get("longitude")?.asDouble ?: lng,
            savedMillis = now,
            timeShiftMs = shiftMs
        )
        savedFile(key).writeText(savedTidesJson(entry))
        saved[key] = entry
        lowest[key] = low
        merged.remove(key)
        forecast(key)!!
    }

    /**
     * Where the place's lowest tide is worked out: the spot its downloaded forecast is for, so
     * the two always match ([forecast] attaches it only then); [lat]/[lng] until there is one.
     */
    private fun lowestSpot(key: String, lat: Double, lng: Double): Pair<Double, Double> =
        forecasts[key]?.let { it.requestLat to it.requestLng } ?: (lat to lng)

    /**
     * True when the place's lowest tide (chart datum) isn't known yet, was worked out somewhere
     * else, or was worked out by an older build without the model's mean level ([lowestNeedsFit]).
     */
    fun needsLowest(key: String, lat: Double, lng: Double): Boolean {
        val (sLat, sLng) = lowestSpot(key, lat, lng)
        return lowestNeedsFit(lowest[key], saved[key], sLat, sLng)
    }

    /**
     * Works out the lowest tide (LAT) for a place, so heights can be shown
     * above chart datum like a tide table: from its saved tides if it has
     * them, otherwise from a year of the model downloaded for it (once).
     * Automatic, so it stops short of the forecast service's limits.
     * Returns it in metres from local mean sea level.
     */
    suspend fun findLowest(key: String, lat: Double, lng: Double): Double {
        val (sLat, sLng) = lowestSpot(key, lat, lng)
        val s = saved[key]?.takeIf { it.harmonics.nodal && lowestTideHolds(sLat, sLng, it.requestLat, it.requestLng) }
        val entry = withContext(Dispatchers.IO) { lowestFrom(key, s?.harmonics ?: fitYear(sLat, sLng, userAsked = false).first, sLat, sLng) }
        lowest[key] = entry
        merged.remove(key)
        return entry.metres - (entry.mean ?: 0.0)
    }

    /** Computes and saves the lowest tide, and the mean level, from a place's harmonics; slow-ish, off the main thread. */
    private fun lowestFrom(key: String, harmonics: TideHarmonics, lat: Double, lng: Double): LowestTide {
        val metres = harmonics.lowestAstronomical(System.currentTimeMillis())
        // Deeper than any tide on Earth goes: the fit is wrong, and would show metres of water that isn't there.
        if (!metres.isFinite() || !harmonics.mean.isFinite() || harmonics.mean - metres > MAX_CHART_DATUM_M) {
            throw IOException("The tides worked out from the history here aren't believable, so they weren't used.")
        }
        val entry = LowestTide(metres, lat, lng, harmonics.mean)
        lowestFile(key).writeText(lowestTideJson(entry))
        return entry
    }

    /**
     * Downloads the past year of modelled tides here and fits the harmonics to it. Also gives the
     * reply, and how far its times were moved ([MODEL_TIME_SHIFT_MS]).
     */
    private fun fitYear(lat: Double, lng: Double, userAsked: Boolean): Triple<TideHarmonics, com.google.gson.JsonObject, Long> {
        val end = java.time.LocalDate.now(java.time.ZoneOffset.UTC).minusDays(2)
        val start = end.minusDays(365)
        val calls = openMeteoCalls(1, java.time.temporal.ChronoUnit.DAYS.between(start, end) + 1)
        val root = atSea(lat, lng, userAsked) { sLat, sLng ->
            val url = String.format(
                Locale.US,
                "https://marine-api.open-meteo.com/v1/marine?latitude=%.4f&longitude=%.4f" +
                    "&hourly=sea_level_height_msl&timeformat=unixtime&cell_selection=sea&start_date=%s&end_date=%s",
                sLat, sLng, start, end
            )
            JsonParser.parseString(get(url, "Tide service", calls, userAsked)).asJsonObject.also { parseModelHourly(it) }
        }
        val year = parseModelHourly(root)
        if (year.timesMillis.size < 24 * 60) throw IOException("Not enough tide history here to save tides offline.")
        return Triple(TideHarmonics.fit(year.timesMillis, year.heightsM), root, year.shiftMs)
    }

    /** Removes the place's downloaded and saved tides. */
    fun deleteSaved(key: String) {
        forecasts.remove(key)
        saved.remove(key)
        merged.remove(key)
        file(key).delete()
        savedFile(key).delete()
    }

    fun storedBytes(key: String): Long = file(key).length() + savedFile(key).length()

    /** Where a place's saved tides are for and when they run out (lat, lng, until); null if none are saved. Off the main thread. */
    fun savedSpot(key: String): Triple<Double, Double, Long>? =
        saved[key]?.let { Triple(it.requestLat, it.requestLng, it.untilMillis) }
            ?: runCatching {
                val file = savedFile(key)
                if (!file.isFile) return@runCatching null
                val o = JsonParser.parseString(file.readText()).asJsonObject
                Triple(o.get("requestLat").asDouble, o.get("requestLng").asDouble, o.get("until").asLong)
            }.getOrNull()

    /** When a place's saved tides run out, without loading them all; null if none are saved. */
    fun savedUntil(key: String): Long? = saved[key]?.untilMillis
        ?: runCatching { JsonParser.parseString(savedFile(key).readText()).asJsonObject.get("until").asLong }.getOrNull()

    /**
     * The nearest town, bay, reef, island or point to a spot, from the built-in list
     * ([PlaceNames], GeoNames), to suggest a name. Offline; null far from any named place.
     */
    suspend fun nearbyName(lat: Double, lng: Double): String? = withContext(Dispatchers.IO) {
        runCatching { PlaceNames.nearest(assets.open(PlaceNames.ASSET), lat, lng) }
            .onFailure { DiagnosticLog.logError(TAG, "place name list unreadable", it) }
            .getOrNull()
    }

    /** True when the forecast is missing, far from [lat]/[lng], old, or runs out within a day. */
    fun needsRefresh(key: String, lat: Double, lng: Double, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val f = forecasts[key] ?: return true
        val far = NavGeo.distanceM(lat, lng, f.requestLat, f.requestLng) > REFRESH_DISTANCE_M
        val old = nowMillis - f.fetchedMillis > REFRESH_AGE_MS
        val runningOut = !f.curve.covers(nowMillis + TideCurve.HOUR_MS * 24)
        return far || old || runningOut
    }

    /**
     * Downloads a fresh forecast for [lat]/[lng] and caches it under [key]. It is checked against
     * the forecast service's limits first (less of them for an automatic one, [userAsked] false),
     * as the sea forecast's downloads are, and isn't sent while the service has said "too many
     * requests".
     */
    suspend fun refresh(key: String, lat: Double, lng: Double, userAsked: Boolean = false): TideForecast = withContext(Dispatchers.IO) {
        val body = atSea(lat, lng, userAsked) { sLat, sLng ->
            get(modelForecastUrl(sLat, sLng), "Tide service", openMeteoCalls(1, MODEL_PAST_DAYS + MODEL_AHEAD_DAYS), userAsked)
                .also { parseModelHourly(JsonParser.parseString(it).asJsonObject) }
        }
        // Kept against where the user is (not the sea point), so moving on re-checks from there.
        val json = JsonParser.parseString(body).asJsonObject.apply {
            addProperty(REQUEST_LAT, lat)
            addProperty(REQUEST_LNG, lng)
        }.toString()
        val forecast = parse(json, System.currentTimeMillis())
        file(key).writeText(json)
        forecasts[key] = forecast
        merged.remove(key)
        forecast(key)!!
    }

    /** Removes everything kept for a place, its chart datum too. */
    fun forget(key: String) {
        deleteSaved(key)
        lowest.remove(key)
        lowestFile(key).delete()
        official.forget(key)
        gauges.forget(key)
    }

    // Official predictions (Maritime Safety Queensland) -------------------------------

    /** The Queensland tide station whose official predictions hold at [lat]/[lng], or null. */
    fun officialStationAt(lat: Double, lng: Double): MsqStation? = official.stationAt(lat, lng)

    /** The waters with tides of their own that [lat]/[lng] is in (no station is used there), if any. */
    fun separateAreaAt(lat: Double, lng: Double): String? = official.index.separateAt(lat, lng)?.name

    /** The station whose official predictions [key] uses, if any. */
    fun officialStationFor(key: String): MsqStation? = official.chosenStation(key)

    /** True when [key] already uses [station], chosen near [lat]/[lng]. */
    fun usesOfficial(key: String, station: MsqStation, lat: Double, lng: Double): Boolean =
        official.isChosen(key, station, lat, lng, OFFICIAL_MOVE_M)

    /** Points [key] at the station near [lat]/[lng] (or back to the model), reading its saved predictions. */
    suspend fun useOfficial(key: String, lat: Double, lng: Double): MsqStation? {
        val station = withContext(Dispatchers.IO) { official.choose(key, lat, lng) }
        merged.remove(key)
        return station
    }

    /** Back to the model for [key]. */
    fun dropOfficial(key: String) {
        if (official.chosenStation(key) == null) return
        official.forget(key)
        merged.remove(key)
    }

    /** When the official tides saved for a spot run out, or null without any. */
    fun officialSavedUntil(lat: Double, lng: Double): Long? = official.savedUntilAt(lat, lng, System.currentTimeMillis())

    /** True when [key] has official predictions for now. */
    fun hasOfficial(key: String): Boolean = official.covers(key, System.currentTimeMillis())

    fun officialNeedsDownload(station: MsqStation, ignoreWait: Boolean = false): Boolean =
        official.needsDownload(station, System.currentTimeMillis(), ignoreWait)

    /** Downloads [station]'s missing years from data.qld.gov.au. */
    suspend fun downloadOfficial(station: MsqStation) {
        withContext(Dispatchers.IO) { official.download(station, System.currentTimeMillis()) }
        merged.clear()
    }

    /** Official tides at [lat]/[lng] from what is saved, without changing which tides a place uses. */
    suspend fun officialAt(lat: Double, lng: Double): TideForecast? = withContext(Dispatchers.IO) {
        official.forecastAt(lat, lng, System.currentTimeMillis())
    }

    // Tide gauges (TICON-4), worked out on the phone -----------------------------------

    /** The built-in tide gauge whose tides hold at [lat]/[lng], or null. Quick: a look through the list. */
    fun gaugeAt(lat: Double, lng: Double): TideGauge? = gauges.gaugeAt(lat, lng)

    /** The gauge [key] uses, if any. */
    fun gaugeFor(key: String): TideGauge? = gauges.chosenGauge(key)

    /**
     * True when [key] wants pointing at the gauge near [lat]/[lng]: a different gauge, moved on
     * from where it was chosen, or its tides worked out a day ago. False with no gauge near.
     */
    fun gaugeNeedsUpdate(key: String, lat: Double, lng: Double): Boolean {
        val gauge = gauges.gaugeAt(lat, lng) ?: return false
        return !gauges.isChosen(key, gauge, lat, lng, OFFICIAL_MOVE_M, System.currentTimeMillis())
    }

    /** True when [key]'s tides come from the gauge whose tides hold at [lat]/[lng]. */
    fun gaugeHolds(key: String, lat: Double, lng: Double): Boolean {
        val gauge = gauges.gaugeAt(lat, lng) ?: return false
        return gauges.chosenGauge(key)?.id == gauge.id && gauges.covers(key, System.currentTimeMillis())
    }

    /**
     * Points [key] at the gauge near [lat]/[lng] (or none), working out its tides a year ahead
     * and its lowest tide when they aren't yet: no download, up to a second or so on a phone.
     */
    suspend fun useGauge(key: String, lat: Double, lng: Double): TideGauge? {
        val gauge = withContext(Dispatchers.Default) { gauges.choose(key, lat, lng, System.currentTimeMillis()) }
        merged.remove(key)
        return gauge
    }

    /** [key] stops using a gauge's tides. */
    fun dropGauge(key: String) {
        if (gauges.chosenGauge(key) == null) return
        gauges.forget(key)
        merged.remove(key)
    }

    /** A gauge's tides at [lat]/[lng], without changing which tides a place uses (a route's tide window). */
    suspend fun gaugeTidesAt(lat: Double, lng: Double): TideForecast? = withContext(Dispatchers.Default) {
        gauges.forecastAt(lat, lng, System.currentTimeMillis())
    }

    /** Official tide files: data.qld.gov.au, CC BY 4.0; not counted against the tide model's calls. */
    private fun getOfficial(url: String): String =
        try {
            client.newCall(
                Request.Builder().url(url).header("User-Agent", "SeaBathy/${BuildConfig.VERSION_NAME} (Android tides)").build()
            ).execute().use { response ->
                // Redirects are followed: the answer must still come from data.qld.gov.au.
                if (!OfficialTides.isDataQld(response.request.url.toString())) {
                    throw IOException("Tide predictions came from somewhere else (${response.request.url.host})")
                }
                if (response.code == 404) throw OfficialTides.NotFound(url)
                if (!response.isSuccessful) throw IOException("Tide predictions returned an error (HTTP ${response.code})")
                val body = response.body ?: throw IOException("Tide predictions sent an empty reply")
                // A year of highs and lows is about 50 KB; anything far bigger isn't one. Read with a
                // limit, as a reply sent in chunks doesn't say its length.
                if (body.contentLength() > OFFICIAL_MAX_BYTES) throw IOException("Tide predictions file is too big")
                body.byteStream().use { OfficialTides.readCapped(it, OFFICIAL_MAX_BYTES) }.decodeToString()
            }
        } catch (error: java.net.UnknownHostException) {
            throw IOException("No internet connection. Tides already downloaded keep working offline.")
        } catch (error: java.net.SocketTimeoutException) {
            throw IOException("data.qld.gov.au didn't answer — check the connection and try again.")
        }

    /** Towns and places matching [query] (Open-Meteo geocoding, free). */
    suspend fun search(query: String): List<PlaceResult> = withContext(Dispatchers.IO) {
        val url = "https://geocoding-api.open-meteo.com/v1/search".toHttpUrl().newBuilder()
            .addQueryParameter("name", query.trim())
            .addQueryParameter("count", "10")
            .addQueryParameter("language", "en")
            .addQueryParameter("format", "json")
            .build()
            .toString()
        val root = JsonParser.parseString(get(url, "Place search")).asJsonObject
        val results = root.getAsJsonArray("results") ?: return@withContext emptyList()
        results.mapNotNull { element ->
            val o = element.asJsonObject
            val lat = o.get("latitude")?.asDouble ?: return@mapNotNull null
            val lng = o.get("longitude")?.asDouble ?: return@mapNotNull null
            val detail = listOfNotNull(o.get("admin1")?.asString, o.get("country")?.asString).joinToString(", ")
            PlaceResult(o.get("name")?.asString ?: "Place", detail, lat, lng)
        }
    }

    /**
     * One request. To the sea forecast's service it is counted with that service's [calls] (a
     * call a point, per two weeks of data: [openMeteoCalls]), so its downloads are paced by what
     * the app as a whole has asked. With [userAsked] given, it is first checked to fit in what is
     * left of the hour and the day (less for an automatic one), as the forecast's downloads are.
     */
    private fun get(url: String, what: String, calls: Int = 1, userAsked: Boolean? = null): String =
        try {
            val budget = au.opendepth.app.conditions.CallBudget
            val seaService = "//marine-api." in url
            if (seaService) {
                if (userAsked != null) {
                    try {
                        budget.shared.check(calls, userAsked, budget.MARINE)
                    } catch (limit: au.opendepth.app.conditions.LimitReachedException) {
                        throw IOException("Tides not downloaded: ${limit.message}. Try again later; tides already saved keep working.")
                    }
                }
                budget.shared.count(calls, budget.MARINE)
            }
            client.newCall(
                Request.Builder().url(url).header("User-Agent", "SeaBathy/${BuildConfig.VERSION_NAME} (Android tides)").build()
            ).execute().use { response ->
                // "Too many requests": the forecast's downloads leave the service alone as well until that passes.
                if (response.code == 429 && seaService) budget.shared.limited(budget.kindOf(response.body?.string()), budget.MARINE)
                if (!response.isSuccessful) throw IOException("$what returned an error (HTTP ${response.code})")
                response.body?.string() ?: throw IOException("$what sent an empty reply")
            }
        } catch (error: java.net.UnknownHostException) {
            throw IOException("No internet connection. Tides already downloaded keep working offline.")
        } catch (error: java.net.SocketTimeoutException) {
            throw IOException("$what didn't answer — check the connection and try again.")
        }

    /** The marine model has no sea at the point asked for (it only looks in the grid cells next to it). */
    class TooFarFromSea : IOException("No tides here — too far from the sea. Pick a spot on the water.")

    /**
     * Runs [fetch] at [lat]/[lng]; if that's too far inland for the model, runs it again at the
     * nearest point that has tides ([nearestSea]), so following the GPS inland still gives the
     * tides at the nearest coast. The tide screen shows how far away that point is. A spot
     * found to have no tides in reach isn't asked about again for [NO_SEA_MS], even after a
     * restart, unless the user asks: each search is over a hundred calls to the service.
     */
    private fun <T> atSea(lat: Double, lng: Double, userAsked: Boolean, fetch: (Double, Double) -> T): T {
        val spot = seaKey(lat, lng)
        if (!userAsked && noSeaLately(spot)) throw noTidesNear()
        val result = try {
            fetch(lat, lng)
        } catch (inland: TooFarFromSea) {
            val (sLat, sLng) = nearestSea(lat, lng, userAsked) ?: run {
                noteNoSea(spot, none = true)
                throw noTidesNear()
            }
            fetch(sLat, sLng)
        }
        // Asked for again, and tides found after all.
        if (noSea.containsKey(spot)) noteNoSea(spot, none = false)
        return result
    }

    private fun noTidesNear() = IOException("No tides within about ${SEA_SEARCH_KM.last().toInt()} km of here. Pick a spot on the water.")

    /** An inland spot rounded to about 5 km, so moving about inland doesn't search again. */
    private fun seaKey(lat: Double, lng: Double): String =
        String.format(Locale.US, "%.2f,%.2f", Math.round(lat * 20) / 20.0, Math.round(lng * 20) / 20.0)

    /** Sea points found for inland spots, by [seaKey]. */
    private val seaPoints = java.util.concurrent.ConcurrentHashMap<String, Pair<Double, Double>>()

    /** Inland spots with no tides in reach, by [seaKey], and when that was found; kept on disk. */
    private val noSea: java.util.concurrent.ConcurrentHashMap<String, Long> by lazy {
        val map = java.util.concurrent.ConcurrentHashMap<String, Long>()
        val file = File(cacheDir, NO_SEA_FILE)
        if (file.isFile) {
            runCatching { JsonParser.parseString(file.readText()).asJsonObject.entrySet().forEach { (k, v) -> map[k] = v.asLong } }
                .onFailure { DiagnosticLog.logError(TAG, "inland spots unreadable; ignoring them", it) }
        }
        map
    }

    private fun noSeaLately(spot: String, now: Long = System.currentTimeMillis()): Boolean =
        noSea[spot]?.let { now - it in 0 until NO_SEA_MS } == true

    /** Notes whether [spot] has no tides in reach ([none]), on disk too; old notes are dropped. */
    private fun noteNoSea(spot: String, none: Boolean) {
        val now = System.currentTimeMillis()
        if (none) {
            noSea[spot] = now
        } else {
            noSea.remove(spot)
        }
        noSea.entries.removeAll { now - it.value !in 0 until NO_SEA_MS }
        synchronized(noSea) {
            runCatching {
                File(cacheDir, NO_SEA_FILE).writeText(com.google.gson.JsonObject().apply { noSea.forEach { (k, v) -> addProperty(k, v) } }.toString())
            }.onFailure { DiagnosticLog.logError(TAG, "inland spots not saved", it) }
        }
    }

    /**
     * The nearest point with modelled tides: asks the model about rings of points round
     * [lat]/[lng] (16 directions, 15 km out to [SEA_SEARCH_KM]'s last ring), a few rings per
     * request, and takes the closest that has tides. Null when there's none in range.
     */
    private fun nearestSea(lat: Double, lng: Double, userAsked: Boolean): Pair<Double, Double>? {
        val cacheKey = seaKey(lat, lng)
        seaPoints[cacheKey]?.let { return it }
        for (rings in SEA_SEARCH_KM.chunked(2)) {
            val points = rings.flatMap { km ->
                (0 until SEA_SEARCH_BEARINGS).map { i ->
                    val bearing = Math.toRadians(i * 360.0 / SEA_SEARCH_BEARINGS)
                    val pLat = lat + km / 111.32 * Math.cos(bearing)
                    val pLng = lng + km / (111.32 * Math.cos(Math.toRadians(lat)).coerceAtLeast(0.05)) * Math.sin(bearing)
                    pLat.coerceIn(-89.0, 89.0) to ((pLng + 540.0) % 360.0 - 180.0)
                }
            }
            val url = "https://marine-api.open-meteo.com/v1/marine?latitude=" +
                points.joinToString(",") { String.format(Locale.US, "%.4f", it.first) } +
                "&longitude=" + points.joinToString(",") { String.format(Locale.US, "%.4f", it.second) } +
                "&hourly=sea_level_height_msl&forecast_days=1&timeformat=unixtime&cell_selection=sea"
            val reply = JsonParser.parseString(get(url, "Tide service", openMeteoCalls(points.size, 1), userAsked))
            val results = if (reply.isJsonArray) reply.asJsonArray.map { it.asJsonObject } else listOf(reply.asJsonObject)
            val best = results.mapNotNull { r ->
                val heights = r.getAsJsonObject("hourly")?.getAsJsonArray("sea_level_height_msl") ?: return@mapNotNull null
                if (heights.count { !it.isJsonNull } < 6) return@mapNotNull null
                val gLat = r.get("latitude")?.asDouble ?: return@mapNotNull null
                val gLng = r.get("longitude")?.asDouble ?: return@mapNotNull null
                Triple(gLat, gLng, NavGeo.distanceM(lat, lng, gLat, gLng))
            }.minByOrNull { it.third }
            if (best != null) {
                DiagnosticLog.log(TAG, String.format(Locale.US, "inland spot: nearest tides %.0f km away", best.third / 1000))
                return (best.first to best.second).also { seaPoints[cacheKey] = it }
            }
        }
        return null
    }

    private fun parse(json: String, fetched: Long): TideForecast {
        val root = JsonParser.parseString(json).asJsonObject
        val hourly = parseModelHourly(root)
        val requestLat = root.get(REQUEST_LAT)?.asDouble ?: 0.0
        val requestLng = root.get(REQUEST_LNG)?.asDouble ?: 0.0
        return TideForecast(
            requestLat = requestLat,
            requestLng = requestLng,
            modelLat = root.get("latitude")?.asDouble ?: requestLat,
            modelLng = root.get("longitude")?.asDouble ?: requestLng,
            fetchedMillis = fetched,
            curve = TideCurve(hourly.timesMillis, hourly.heightsM)
        )
    }

    /** Writes [text] to [file] by way of a new file, so one cut short never leaves it half written. */
    private fun writeWhole(file: File, text: String) {
        val next = File(file.path + ".new")
        next.writeText(text)
        if (!next.renameTo(file)) {
            next.delete()
            throw IOException("couldn't replace ${file.name}")
        }
    }

    private fun safe(key: String) = key.filter { it.isLetterOrDigit() || it == '-' }
    private fun file(key: String) = File(cacheDir, safe(key) + ".json")
    private fun savedFile(key: String) = File(cacheDir, safe(key) + ".saved.json")
    private fun lowestFile(key: String) = File(cacheDir, safe(key) + ".lat.json")

    companion object {
        /** Cache key for "follow me". */
        const val FOLLOW_KEY = "follow"
        private const val TAG = "TideStore"
        private const val CACHE_DIR = "tides"
        private const val OFFICIAL_DIR = "official"
        /** Following the boat, the official (or tide gauge) tides' spot moves along every this far. */
        private const val OFFICIAL_MOVE_M = 1_000.0
        private const val OFFICIAL_MAX_BYTES = 4 * 1024 * 1024
        private const val REQUEST_LAT = "seabathy_request_lat"
        private const val REQUEST_LNG = "seabathy_request_lng"
        private const val REFRESH_DISTANCE_M = 15_000.0
        /** Rings searched for the nearest tides from an inland spot, in km; two rings per request. */
        private val SEA_SEARCH_KM = listOf(15.0, 30.0, 50.0, 75.0, 100.0, 140.0, 200.0, 260.0)
        private const val SEA_SEARCH_BEARINGS = 16
        /** Inland spots with no tides in reach, kept for [NO_SEA_MS]. */
        private const val NO_SEA_FILE = "no_sea.json"
        private const val NO_SEA_MS = 24 * TideCurve.HOUR_MS
        private const val REFRESH_AGE_MS = 12 * TideCurve.HOUR_MS
        /** The joined curve starts two days back, so rebuild it now and then. */
        private const val REBUILD_MS = 6 * TideCurve.HOUR_MS
    }
}

/**
 * How far chart datum (LAT) is below mean sea level here: typed in, or worked out for the
 * tides shown; null until known. Official predictions are published above LAT, so while
 * they are the tides shown (Forecast), theirs is used (the station's mean sea level
 * above LAT), whatever is typed. A tide gauge's lowest tide (over 19 years, worked out
 * from its constants) is used only when nothing is typed: it can sit up to about 45 cm
 * above a tide table's chart datum, or a few cm below, and a chart's datum may not be
 * LAT at all (MLLW in the USA). With a manual height, a typed value counts as before.
 * One worked out that no real tide gives ([validChartDatum]) is taken as unknown, as a
 * typed one is, rather than adding metres of water that isn't there.
 */
fun TideSettings.chartDatumBelowMsl(forecast: TideForecast?): Double? = when {
    forecast?.station != null && mode == TideMode.MODEL -> forecast.lowestTideM?.let { -it }?.takeIf(::validChartDatum)
    !chartDatumAuto -> chartDatumBelowMslM
    else -> forecast?.lowestTideM?.let { -it }?.takeIf(::validChartDatum)
}

/** How far a place's tides are used from where they're for, metres: beyond this the tide is someone else's. */
const val TIDE_REACH_M = 50_000.0

/**
 * True when these tides are the ones to add to depths at [lat]/[lng]: within [TIDE_REACH_M]
 * of where they're for. Official predictions and a tide gauge's count there too, beyond
 * their own station's or gauge's reach, as the model's do: they are the nearest tides there
 * are, and adding none would read depths at mean sea level, metres too deep at a spring low.
 * (A route's tide window is stricter, with [holdsAt], and says when it has no tides.)
 */
fun TideForecast.addsTideAt(lat: Double, lng: Double): Boolean =
    NavGeo.distanceM(lat, lng, requestLat, requestLng) <= TIDE_REACH_M

/**
 * True when these tides (the tide screen's) hold at [lat]/[lng]: within [TIDE_REACH_M] of
 * where they're for, and, for official predictions, only where their own station is the
 * one that applies ([stationThere], from [MsqStationIndex.nearest]); not near another
 * station, nor in waters with tides of their own. A tide gauge's the same: only where
 * that gauge is the one that applies ([gaugeThere], from [GaugeIndex.nearest]), within
 * its reach. Modelled tides say they're modelled, so they hold anywhere within reach.
 */
fun TideForecast.holdsAt(lat: Double, lng: Double, stationThere: MsqStation?, gaugeThere: TideGauge? = null): Boolean {
    if (NavGeo.distanceM(lat, lng, requestLat, requestLng) > TIDE_REACH_M) return false
    station?.let { own -> return stationThere?.id == own.id }
    gauge?.let { own -> return gaugeThere?.id == own.id }
    return true
}

/** How far a lowest tide (chart datum) is used from where it was worked out: beyond this it is another place's. */
const val LOWEST_TIDE_REACH_M = 15_000.0

/** True when a lowest tide worked out at [lowLat]/[lowLng] is the one for tides at [lat]/[lng]. */
fun lowestTideHolds(lat: Double, lng: Double, lowLat: Double, lowLng: Double): Boolean =
    NavGeo.distanceM(lat, lng, lowLat, lowLng) <= LOWEST_TIDE_REACH_M

/**
 * What the forecast service counts a request as: a call a point, per two weeks of data (more
 * is counted in part calls; rounded up here). A year of tides at one point is 27, not 1.
 */
/**
 * Days of the model's tides asked for before today (UTC): the sea conditions time bar goes back
 * [au.opendepth.app.conditions.TimeLine.HINDCAST_HOURS] (48), and the tide chip follows it there.
 * With one day, a place with only the model's tides (no gauge, no saved year) had none for the
 * bar's first day ("Tide at Fri 14:00 —"). Three cover it at any hour, with the half-hour shift
 * ([MODEL_TIME_SHIFT_MS]) to spare, and cost no more calls than one did: 19 days is still two.
 */
const val MODEL_PAST_DAYS = 3L
/** And after: the service's reach. */
const val MODEL_AHEAD_DAYS = 16L

/** The model's tides at the sea point [lat]/[lng]: [MODEL_PAST_DAYS] back to [MODEL_AHEAD_DAYS] ahead. */
internal fun modelForecastUrl(lat: Double, lng: Double): String = String.format(
    Locale.US,
    "https://marine-api.open-meteo.com/v1/marine?latitude=%.4f&longitude=%.4f" +
        "&hourly=sea_level_height_msl&timeformat=unixtime&past_days=%d&forecast_days=%d&cell_selection=sea",
    lat, lng, MODEL_PAST_DAYS, MODEL_AHEAD_DAYS
)

fun openMeteoCalls(points: Int, days: Long): Int = points * ((days + 13) / 14).toInt().coerceAtLeast(1)

/**
 * How late the model's sea level really is against the times Open-Meteo gives it. The Copernicus
 * Marine global model it comes from keeps hourly means, each stamped at the middle of its hour
 * (HH:30), and Open-Meteo's download cuts the time down to the hour, so every height comes
 * labelled 30 minutes early (a year at 55 Australian ports: highs and lows a steady 30 minutes
 * early). Added as the times are read ([parseModelHourly]), only to times on the hour
 * ([modelTimeShiftMs]): if Open-Meteo starts giving them at half past, nothing is added, and this
 * can go. Downloaded forecasts are kept on disk as they came, so ones cached before this are put
 * right as they are read too; tides saved offline are moved once ([readSavedTides]).
 */
const val MODEL_TIME_SHIFT_MS = 30 * 60_000L

/** [MODEL_TIME_SHIFT_MS] when all of [timesMillis] are on the hour (Open-Meteo's cut-down times), else 0. */
internal fun modelTimeShiftMs(timesMillis: LongArray): Long =
    if (timesMillis.isNotEmpty() && timesMillis.all { Math.floorMod(it, TideCurve.HOUR_MS) == 0L }) MODEL_TIME_SHIFT_MS else 0L

/** The model's hourly sea level from a marine API reply: times (ms, moved [shiftMs] later) and heights. */
internal class ModelHourly(val timesMillis: LongArray, val heightsM: DoubleArray, val shiftMs: Long)

/**
 * Hourly times and heights from a marine API reply, skipping gaps, with the times put right
 * ([MODEL_TIME_SHIFT_MS]). The one place the model's times are read.
 */
internal fun parseModelHourly(root: JsonObject): ModelHourly {
    val hourly = root.getAsJsonObject("hourly") ?: throw IOException("No tide data in the reply")
    val times = hourly.getAsJsonArray("time")
    val heights = hourly.getAsJsonArray("sea_level_height_msl")
    val t = ArrayList<Long>(times.size())
    val h = ArrayList<Double>(times.size())
    for (i in 0 until minOf(times.size(), heights.size())) {
        val value = heights[i]
        if (value == null || value.isJsonNull) continue
        t += times[i].asLong * 1000
        h += value.asDouble
    }
    if (t.size < 6) throw TideStore.TooFarFromSea()
    val given = t.toLongArray()
    val shift = modelTimeShiftMs(given)
    return ModelHourly(LongArray(given.size) { given[it] + shift }, h.toDoubleArray(), shift)
}

/** Long-range tides (a harmonic fit, heights from the model's zero) saved for offline use: a place's `<key>.saved.json`. */
internal class SavedTides(
    val harmonics: TideHarmonics,
    val untilMillis: Long,
    val requestLat: Double,
    val requestLng: Double,
    val modelLat: Double,
    val modelLng: Double,
    val savedMillis: Long,
    /**
     * How far the model's times were moved before the fit ([MODEL_TIME_SHIFT_MS], or 0 if they
     * came at half past). Kept in the file, so it's known its times are right; files saved by
     * older builds don't have it and are put right as they are read ([readSavedTides]).
     */
    val timeShiftMs: Long
)

internal fun savedTidesJson(e: SavedTides): String = JsonObject().apply {
    addProperty("mean", e.harmonics.mean)
    add("cos", com.google.gson.JsonArray().apply { e.harmonics.cosines.forEach { add(it) } })
    add("sin", com.google.gson.JsonArray().apply { e.harmonics.sines.forEach { add(it) } })
    addProperty("epoch", e.harmonics.epochMillis)
    addProperty("until", e.untilMillis)
    addProperty("requestLat", e.requestLat)
    addProperty("requestLng", e.requestLng)
    addProperty("modelLat", e.modelLat)
    addProperty("modelLng", e.modelLng)
    addProperty("saved", e.savedMillis)
    addProperty("constituents", TideHarmonics.CONSTITUENTS.joinToString(",") { it.name })
    addProperty("nodal", e.harmonics.nodal)
    addProperty("timeShiftMs", e.timeShiftMs)
}.toString()

/**
 * Reads saved tides; the second value is true when the file came from an older build and was put
 * right here, to be written back. Those were fitted on the model's times as Open-Meteo gave them,
 * 30 minutes early ([MODEL_TIME_SHIFT_MS]): their epoch is moved 30 minutes later, which moves
 * every prediction 30 minutes later, as heights depend only on the time since the epoch (the
 * nodal factors, worked out a day at a time, barely change). A fit's epoch is one of its samples'
 * times, so one at half past was fitted on times already right, and isn't moved.
 */
internal fun readSavedTides(json: String): Pair<SavedTides, Boolean> {
    val o = JsonParser.parseString(json).asJsonObject
    // Saved with a different constituent list (an older version): can't be used.
    val names = TideHarmonics.CONSTITUENTS.joinToString(",") { it.name }
    if (o.get("constituents")?.asString != names) throw IOException("saved tides from another version")
    val epoch = o.get("epoch").asLong
    val stored = o.get("timeShiftMs")?.takeIf { !it.isJsonNull }?.asLong
    val move = if (stored == null) modelTimeShiftMs(longArrayOf(epoch)) else 0L
    val entry = SavedTides(
        harmonics = TideHarmonics(
            mean = o.get("mean").asDouble,
            cosines = o.getAsJsonArray("cos").map { it.asDouble }.toDoubleArray(),
            sines = o.getAsJsonArray("sin").map { it.asDouble }.toDoubleArray(),
            epochMillis = epoch + move,
            nodal = o.get("nodal")?.asBoolean ?: false
        ),
        untilMillis = o.get("until").asLong,
        requestLat = o.get("requestLat").asDouble,
        requestLng = o.get("requestLng").asDouble,
        modelLat = o.get("modelLat").asDouble,
        modelLng = o.get("modelLng").asDouble,
        savedMillis = o.get("saved").asLong,
        timeShiftMs = stored ?: move
    )
    return entry to (stored == null)
}

/**
 * The lowest tide (LAT) worked out for a place, metres from the model's zero, and where (its
 * forecast's spot): a place's `<key>.lat.json`. [mean] is the model's mean level from the same
 * fit, metres from its zero; null in files from older builds.
 */
internal class LowestTide(val metres: Double, val requestLat: Double, val requestLng: Double, val mean: Double?)

internal fun lowestTideJson(l: LowestTide): String = JsonObject().apply {
    addProperty("lowest", l.metres)
    addProperty("requestLat", l.requestLat)
    addProperty("requestLng", l.requestLng)
    l.mean?.let { addProperty("mean", it) }
}.toString()

internal fun readLowestTide(json: String): LowestTide {
    val o = JsonParser.parseString(json).asJsonObject
    return LowestTide(
        o.get("lowest").asDouble,
        o.get("requestLat").asDouble,
        o.get("requestLng").asDouble,
        o.get("mean")?.takeIf { !it.isJsonNull }?.asDouble?.takeIf { it.isFinite() }
    )
}

/**
 * A place's model tides as shown and added to depths: the forecast ([raw], as downloaded) while
 * it lasts, then the saved prediction ([saved], until it runs out), joined ([joinedCurve]), and
 * the lowest tide worked out near them ([lowest]). The model's own mean level
 * ([modelMeanLevel]) is taken off both, so heights and the lowest tide are from local mean sea
 * level, as official predictions are. Null when there is neither.
 */
internal fun modelTides(
    raw: TideForecast?,
    saved: SavedTides?,
    lowest: LowestTide?,
    nowMillis: Long,
    storedBytes: Long = 0
): TideForecast? {
    // Saved tides that have run out are left for the user to renew or delete.
    val long = saved?.takeIf { it.untilMillis >= nowMillis }
    val lat = raw?.requestLat ?: long?.requestLat ?: return null
    val lng = raw?.requestLng ?: long?.requestLng ?: return null
    // Only a lowest tide worked out near these tides' spot: after "follow me" moves on, the
    // last place's stays out until this one's is worked out (chart datum unknown meanwhile).
    val low = lowest?.takeIf { lowestTideHolds(lat, lng, it.requestLat, it.requestLng) }
    val mean = modelMeanLevel(low, saved, lat, lng, raw?.curve)
    val curve = if (long == null) raw!!.curve else joinedCurve(raw?.curve, long.harmonics, long.untilMillis, nowMillis)
    return TideForecast(
        requestLat = lat,
        requestLng = lng,
        modelLat = raw?.modelLat ?: long!!.modelLat,
        modelLng = raw?.modelLng ?: long!!.modelLng,
        fetchedMillis = raw?.fetchedMillis ?: long!!.savedMillis,
        curve = curve.lowered(mean),
        savedUntilMillis = long?.untilMillis,
        storedBytes = storedBytes,
        lowestTideM = low?.let { it.metres - mean }
    )
}

/**
 * The model's own mean level at [lat]/[lng], metres from its zero. Open-Meteo's sea level is from
 * the global mean sea level, not the local one: its long-term mean there is a few centimetres to
 * over half a metre up round Australia (more in the north), and added to depths surveyed from
 * mean sea level it read that much more water than there is. Taken from the year fit behind the
 * lowest tide ([lowest]), else from the saved tides fitted here ([saved]); lowest tides worked
 * out by older builds didn't keep it. Without either, a stop-gap ([forecastMeanLevel]) until the
 * lowest tide is worked out again ([lowestNeedsFit]). Only the constant: the seasonal terms
 * (SA, SSA) are real changes in sea level and stay in.
 */
internal fun modelMeanLevel(lowest: LowestTide?, saved: SavedTides?, lat: Double, lng: Double, forecast: TideCurve?): Double =
    lowest?.takeIf { lowestTideHolds(lat, lng, it.requestLat, it.requestLng) }?.mean
        ?: savedMeanAt(saved, lat, lng)
        ?: forecastMeanLevel(forecast)

/** The mean level of saved tides fitted near [lat]/[lng], or null. */
private fun savedMeanAt(saved: SavedTides?, lat: Double, lng: Double): Double? =
    saved?.takeIf { lowestTideHolds(lat, lng, it.requestLat, it.requestLng) }?.harmonics?.mean?.takeIf { it.isFinite() }

/**
 * The stop-gap mean level while no year fit gives it: the forecast's own mean over its whole
 * days, never below zero (0 without a whole day). Never below zero, so depths surveyed from mean
 * sea level never read deeper than they did before the mean was taken off, where it is above
 * zero (all round Australia); a week of weather can move it a little either way.
 */
internal fun forecastMeanLevel(curve: TideCurve?): Double {
    val start = curve?.startMillis ?: return 0.0
    val end = curve.endMillis ?: return 0.0
    val hours = ((end - start) / DAY_MS * 24).toInt()
    if (hours < 24) return 0.0
    var sum = 0.0
    var count = 0
    for (i in 0 until hours) curve.heightAt(start + i * TideCurve.HOUR_MS)?.let { sum += it; count++ }
    return if (count == 0) 0.0 else maxOf(0.0, sum / count)
}

/**
 * True when a place's lowest tide has to be worked out (again) for tides at [lat]/[lng]: none
 * yet, one from somewhere else, or one from an older build that didn't keep the model's mean
 * level, with no saved tides here to take it from. That is a year of the model downloaded once,
 * within the automatic share of the service's limits; the stop-gap mean is used till then.
 */
internal fun lowestNeedsFit(lowest: LowestTide?, saved: SavedTides?, lat: Double, lng: Double): Boolean {
    val l = lowest?.takeIf { lowestTideHolds(lat, lng, it.requestLat, it.requestLng) } ?: return true
    return l.mean == null && savedMeanAt(saved, lat, lng) == null
}

private const val DAY_MS = 24 * TideCurve.HOUR_MS
/** How long the forecast's last level takes to ease into the saved prediction. */
private const val SEAM_MS = 24 * TideCurve.HOUR_MS

/**
 * The forecast ([raw]) and the saved prediction ([harmonics], to [untilMillis]) joined into one
 * hourly curve ([joinedHeights]) from [MODEL_PAST_DAYS] days before [nowMillis] (the time bar's 48
 * hours back, its first hour on the hour, with room to spare). The hours line up with the
 * forecast's own (half past, [MODEL_TIME_SHIFT_MS]), so the curve goes through each of its
 * samples and runs on from the last without a step; on the hour, it would be read between them.
 */
internal fun joinedCurve(raw: TideCurve?, harmonics: TideHarmonics, untilMillis: Long, nowMillis: Long, seamMs: Long = SEAM_MS): TideCurve {
    val from = minOf(raw?.startMillis ?: nowMillis, nowMillis - MODEL_PAST_DAYS * DAY_MS)
    val to = maxOf(untilMillis, raw?.endMillis ?: 0L)
    val start = from - Math.floorMod(from - (raw?.startMillis ?: 0L), TideCurve.HOUR_MS)
    val count = ((to - start) / TideCurve.HOUR_MS).toInt() + 1
    val times = LongArray(count) { start + it * TideCurve.HOUR_MS }
    val predicted = harmonics.heights(start, count)
    return TideCurve(times, joinedHeights(times, predicted, raw, harmonics::heightAt, seamMs))
}

/**
 * The joined curve's heights at [times]: the forecast ([raw]) where it has them, else the saved
 * prediction ([predicted], from [predictedAt]). Where the forecast ends, the prediction eases in
 * from the forecast's last level over [seamMs] instead of jumping (the two differ by the day's
 * weather, often 5-15 cm); before it starts (yesterday), the same from its first level. Hours
 * before it used to take the difference at its end, two weeks ahead, and jump where it started.
 */
internal fun joinedHeights(
    times: LongArray,
    predicted: DoubleArray,
    raw: TideCurve?,
    predictedAt: (Long) -> Double,
    seamMs: Long
): DoubleArray {
    val rawStart = raw?.startMillis
    val rawEnd = raw?.endMillis
    fun stepAt(t: Long?): Double = if (raw == null || t == null) 0.0 else (raw.heightAt(t) ?: 0.0) - predictedAt(t)
    val startStep = stepAt(rawStart)
    val endStep = stepAt(rawEnd)
    fun fade(apartMs: Long): Double = (1.0 - apartMs.toDouble() / seamMs).coerceIn(0.0, 1.0)
    return DoubleArray(times.size) { i ->
        val t = times[i]
        raw?.heightAt(t) ?: when {
            rawStart != null && t < rawStart -> predicted[i] + startStep * fade(rawStart - t)
            rawEnd != null -> predicted[i] + endStep * fade(t - rawEnd)
            else -> predicted[i]
        }
    }
}

/**
 * When to try a tide download that failed again: [RETRY_STEPS_MS] after it, longer after each
 * failure in a row (5 minutes, then 30, 2 hours, 6 hours), so one that can't work (no tides
 * near an inland spot, no connection) isn't repeated every few minutes all day. Moving on more
 * than [RETRY_MOVE_M] from where it failed, or a success, starts again.
 */
internal class TideRetry {
    private var failures = 0
    private var failedAt = 0L
    private var failedLat = 0.0
    private var failedLng = 0.0

    /** True when a download for [lat]/[lng] may be tried at [now]. */
    fun due(now: Long, lat: Double, lng: Double): Boolean {
        if (failures == 0 || movedOn(lat, lng)) return true
        val wait = RETRY_STEPS_MS[minOf(failures, RETRY_STEPS_MS.size) - 1]
        return now - failedAt !in 0 until wait
    }

    fun failed(now: Long, lat: Double, lng: Double) {
        failures = if (failures == 0 || movedOn(lat, lng)) 1 else failures + 1
        failedAt = now
        failedLat = lat
        failedLng = lng
    }

    /** After a success, or a new place chosen: the next download may go at once. */
    fun reset() {
        failures = 0
    }

    private fun movedOn(lat: Double, lng: Double): Boolean = NavGeo.distanceM(lat, lng, failedLat, failedLng) > RETRY_MOVE_M

    companion object {
        val RETRY_STEPS_MS = longArrayOf(5 * 60_000L, 30 * 60_000L, 2 * TideCurve.HOUR_MS, 6 * TideCurve.HOUR_MS)
        const val RETRY_MOVE_M = 15_000.0
    }
}

/**
 * True when a typed (manual) tide is added to depths at [lat]/[lng]. A tide table's height is
 * above chart datum, so a mean-sea-level survey needs chart datum for here: typed in, or worked
 * out for tides within [TIDE_REACH_M]. Otherwise nothing is added, rather than the whole
 * tide-table height, which would read metres more water than there is.
 */
fun TideSettings.manualTideAppliesAt(forecast: TideForecast?, lat: Double, lng: Double): Boolean = when {
    datum == TideDatum.CHART_DATUM || !chartDatumAuto -> true
    forecast == null || chartDatumBelowMsl(forecast) == null -> false
    else -> forecast.addsTideAt(lat, lng)
}

/**
 * The tide to add to survey depths at [timeMillis]: its height above the
 * survey's datum. Null when off or unknown — and, for a chart-datum survey,
 * until chart datum is known here, so depths stay as charted (the least
 * water there normally is) rather than being guessed. A manual (tide-table)
 * height on a mean-sea-level survey is null too until chart datum is known.
 */
fun TideSettings.heightAboveDatum(forecast: TideForecast?, timeMillis: Long): Double? = when (mode) {
    TideMode.OFF -> null
    // A tide table's height is above chart datum; never added whole to mean-sea-level depths.
    TideMode.MANUAL -> if (datum == TideDatum.CHART_DATUM) manualHeightM else chartDatumBelowMsl(forecast)?.let { manualHeightM - it }
    TideMode.MODEL -> forecast?.curve?.heightAt(timeMillis)?.let { msl ->
        if (datum == TideDatum.MEAN_SEA_LEVEL) msl else chartDatumBelowMsl(forecast)?.let { msl + it }
    }
}

/** What shown heights are measured from: true for chart datum (LAT), false for mean sea level until that is known. */
fun TideSettings.showsChartDatum(forecast: TideForecast?): Boolean = mode == TideMode.MANUAL || chartDatumBelowMsl(forecast) != null

/** Added to the model's heights (from mean sea level) to show them above chart datum. */
fun TideSettings.shownOffset(forecast: TideForecast?): Double = chartDatumBelowMsl(forecast) ?: 0.0

/** The tide as a tide table gives it at [timeMillis]: metres above chart datum (or mean sea level until known). */
fun TideSettings.shownHeight(forecast: TideForecast?, timeMillis: Long): Double? = when (mode) {
    TideMode.OFF -> null
    TideMode.MANUAL -> manualHeightM
    TideMode.MODEL -> forecast?.curve?.heightAt(timeMillis)?.let { it + shownOffset(forecast) }
}
