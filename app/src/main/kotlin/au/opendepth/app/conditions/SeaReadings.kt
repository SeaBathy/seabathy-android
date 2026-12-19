package au.opendepth.app.conditions

/**
 * What the sea is doing at one point and time, as numbers: for the readings at marks on the
 * chart, and anything else that wants the values box's readings without its words. Null where
 * nothing is saved for the point (on land, outside the forecast, a part the backup forecast
 * doesn't have).
 */
data class SeaReading(
    /** The satellite's surface temperature (of its day) where saved, else the forecast model's at the time asked; °C. */
    val seaTempC: Double?,
    val seaTempIsSatellite: Boolean,
    /** The day the satellite saw, for its temperature; null for the model's. */
    val seaTempDateMillis: Long?,
    val currentKn: Double?,
    /** Where the current runs to, degrees true. */
    val currentTowardsDeg: Double?,
    val windKn: Double?,
    /** Where the wind comes from, degrees true. */
    val windFromDeg: Double?,
    val gustKn: Double?,
    val waveM: Double?,
    val wavePeriodS: Double?,
    val swellM: Double?,
    /** Who made the satellite's temperature ([SatelliteGrid.MUR] or a backup), where recorded; null for the model's. */
    val seaTempSource: String? = null
) {
    /** Nothing at all is known here. */
    val isEmpty: Boolean
        get() = seaTempC == null && currentKn == null && windKn == null && gustKn == null && waveM == null && swellM == null
}

/**
 * Reads a saved area at a point by exactly the rules the values box follows
 * ([ConditionsFeature.values]): where a coastline says what is sea ([sea] given, or a satellite
 * temperature saved), the forecast reaches right to the shore and says nothing on land; the
 * satellite temperature is carried to the shore where the coastline says sea; the backup
 * forecast has no current, gusts or sea temperature. Pure, unit-tested against the box.
 */
object SeaReadings {

    const val KNOTS_PER_MS = 1.943844

    /**
     * [sea]: whether the point is sea by the coastline the colours are cut at, or null when that
     * can't tell (then the satellite temperature's cells say), as for [ConditionsFeature.values].
     */
    fun at(area: ConditionsArea, lat: Double, lng: Double, time: Long, sea: Boolean? = null): SeaReading {
        val source = forecastAt(area, lat, lng, sea)
        val f = source?.forecast
        val masked = source?.coastal == true

        fun sample(field: ForecastField): Double? = f?.sample(field, lat, lng, time, masked)?.takeIf { it.isFinite() }?.toDouble()

        val current = f?.vector(ForecastField.CURRENT_U, ForecastField.CURRENT_V, lat, lng, time, masked)
        val wind = f?.vector(ForecastField.WIND_U, ForecastField.WIND_V, lat, lng, time, masked)
        val waveM = sample(ForecastField.WAVE_HEIGHT)

        val satellite = area.satellites[SatelliteKind.SEA_TEMP]
        val satTemp = (if (sea == true) area.toShore(SatelliteKind.SEA_TEMP)?.sampleToShore(lat, lng) else null)?.takeIf { it.isFinite() }
            ?: satellite?.sample(lat, lng)
        val satC = satTemp?.takeIf { it.isFinite() }?.toDouble()
        val modelC = if (satC == null) sample(ForecastField.SEA_TEMP) else null

        return SeaReading(
            seaTempC = satC ?: modelC,
            seaTempIsSatellite = satC != null,
            seaTempDateMillis = if (satC != null) satellite?.dateMillis else null,
            currentKn = current?.speed?.times(KNOTS_PER_MS),
            currentTowardsDeg = current?.towardsDegrees,
            windKn = wind?.speed?.times(KNOTS_PER_MS),
            windFromDeg = wind?.fromDegrees,
            gustKn = sample(ForecastField.GUST)?.times(KNOTS_PER_MS),
            waveM = waveM,
            wavePeriodS = if (waveM != null) sample(ForecastField.WAVE_PERIOD) else null,
            swellM = sample(ForecastField.SWELL_HEIGHT),
            seaTempSource = if (satC != null) satellite?.source else null
        )
    }

    /** The forecast to read at a point, and whether to read it right to the shore ([coastal]). */
    class Source(val forecast: ForecastGrid, val coastal: Boolean)

    /**
     * The forecast [area]'s readings at [lat]/[lng] come from, by the rules of [at]: null with no
     * forecast saved, or on land where a coastline says so ([sea] false, or the satellite
     * temperature's cells). With a coastline to mask the land, the forecast reaches the shore.
     */
    fun forecastAt(area: ConditionsArea, lat: Double, lng: Double, sea: Boolean? = null): Source? {
        val isSea = sea ?: area.isSea(lat, lng)
        val masked = sea != null || area.satellites.containsKey(SatelliteKind.SEA_TEMP)
        val f = area.forecast?.takeIf { !masked || isSea != false } ?: return null
        return Source(f, masked)
    }
}
