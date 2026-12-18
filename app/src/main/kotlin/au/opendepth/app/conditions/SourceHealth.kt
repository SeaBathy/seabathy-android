package au.opendepth.app.conditions

import java.util.Locale

/**
 * The lines under the sea conditions card (and in the values box) that say which of the sources
 * behind what's on show is down or old: the backup forecast in use, why the spot's update waits,
 * a satellite server that didn't answer at the last try (from what was saved then, nothing is
 * asked for here), a picture that has stopped updating, and water clarity from NASA's backup.
 * Pure, unit-tested.
 */
object SourceHealth {

    private const val DAY_MS = 86_400_000L

    /**
     * The notes for [area], in order: the backup forecast, [staleNote] (how old the download is,
     * worked out by the caller), why the spot's update waits ([engineState], for the spot's own area
     * [isSpot] only), then for each of [kinds] whose picture is concerned, a line about its source.
     *
     * [retryKinds]: the pictures whose server failed at the area's last try. Their lines are left
     * out offline, when the stale note already says the data is old. [day] writes a picture's day.
     */
    fun notes(
        area: ConditionsArea,
        retryKinds: Set<SatelliteKind>,
        nowMillis: Long,
        online: Boolean,
        engineState: WeatherState?,
        isSpot: Boolean,
        kinds: Collection<SatelliteKind>,
        day: (Long) -> String,
        staleNote: String? = null
    ): List<String> = listOfNotNull(
        when {
            // The sea forecast is the usual one; the wind is the backup's.
            area.windFromBackup -> "Backup wind: coarser, with no gusts"
            !area.isBackup -> null
            // The wind is the usual one; the waves are the backup's.
            area.forecast?.has(ForecastField.GUST) == true -> "Backup waves and swell: coarser, and no currents"
            else -> "Backup forecast: coarser, with no gusts or currents"
        },
        staleNote,
        // Why the spot's update waits (the free limit, a failed download) while its saved data shows.
        (engineState as? WeatherState.Waiting)?.takeIf { it.untilMillis > 0 && isSpot && !area.wantsMainAgain && online }
            ?.reason?.replaceFirstChar { it.uppercase() }
    ) + satelliteNotes(area.satellites, retryKinds, nowMillis, online, kinds, day)

    /** The satellite lines of [notes] alone. */
    fun satelliteNotes(
        satellites: Map<SatelliteKind, SatelliteGrid>,
        retryKinds: Set<SatelliteKind>,
        nowMillis: Long,
        online: Boolean,
        kinds: Collection<SatelliteKind>,
        day: (Long) -> String
    ): List<String> = kinds.filter { !it.isModel }.distinct().sortedBy { it.ordinal }.mapNotNull { kind ->
        val picture = satellites[kind]
        val source = if (kind == SatelliteKind.TEMP_BELOW) "model" else "satellite"
        when {
            online && kind in retryKinds ->
                "${kind.label} $source didn't answer at the last try" + (picture?.let { "; showing ${day(it.dateMillis)}" } ?: "")
            picture == null -> null
            nowMillis - picture.dateMillis > ConditionsClient.STALE_MS ->
                "${kind.label} picture is ${(nowMillis - picture.dateMillis) / DAY_MS} days old"
            kind == SatelliteKind.WATER_CLARITY && picture.source == SatelliteGrid.NASA ->
                "Water clarity from NASA's backup (Copernicus didn't answer)"
            else -> null
        }
    }

    /**
     * Only a satellite source is down or old for [satellites] (pictures being kept): the box's dot
     * shows amber rather than green, never red for it. Offline it's the download's age that counts.
     */
    fun satelliteDown(
        satellites: Map<SatelliteKind, SatelliteGrid>,
        retryKinds: Set<SatelliteKind>,
        nowMillis: Long,
        online: Boolean
    ): Boolean = online && SatelliteKind.observed.any { kind ->
        kind in retryKinds || satellites[kind]?.let { nowMillis - it.dateMillis > ConditionsClient.STALE_MS } == true
    }

    /** The kinds named in the engine's saved retry list ("SEA_TEMP,CHLOROPHYLL"); unknown names are skipped. */
    fun kindsOf(saved: String?): Set<SatelliteKind> =
        saved?.split(',')?.mapNotNull { name -> SatelliteKind.entries.firstOrNull { it.name == name.trim().uppercase(Locale.US) } }?.toSet().orEmpty()
}
