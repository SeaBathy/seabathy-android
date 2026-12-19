package au.opendepth.app.fishing

import au.opendepth.app.conditions.Astro
import au.opendepth.app.conditions.ConditionsFeature
import au.opendepth.app.conditions.PointSeries
import au.opendepth.app.conditions.SatelliteCredits
import au.opendepth.app.conditions.SatelliteGrid
import au.opendepth.app.conditions.SeaReading
import au.opendepth.app.model.Catch
import au.opendepth.app.model.CatchRecord
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.tides.BiteTimes
import au.opendepth.app.tides.GaugeIndex
import au.opendepth.app.tides.TideCurve
import au.opendepth.app.tides.TideExtreme
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.roundToInt

/**
 * A catch's record as numbers ([build]) and as words in the units chosen ([lines]), and the
 * credits of the data it came from ([credits], [gpxCredit]). Pure Kotlin, unit-tested.
 */
object CatchRecords {

    /** [CatchRecord.seaFrom]'s parts, joined with commas. */
    const val SEA_OPEN_METEO = "open-meteo"
    const val SEA_BACKUP = "noaa-gfs-ww3"
    const val SEA_BACKUP_WIND = "noaa-gfs-wind"

    const val FORECAST = "forecast"
    const val SATELLITE = "satellite"

    const val RISING = "rising"
    const val FALLING = "falling"
    const val TURNING = "turning"

    /** The tide is turning while it moves less than this, metres an hour (as the tide line on a photo). */
    private const val TURNING_M_PER_HOUR = 0.02
    private const val RATE_STEP_MS = 10 * 60_000L
    private const val TIDE_STEP_MS = 10 * 60_000L

    const val CC_BY = "https://creativecommons.org/licenses/by/4.0/"
    const val NO_SEA = "No sea conditions saved here"

    /** The satellite sea temperature's credit from its main source (MUR); a backup's is [SatelliteCredits.seaTemp]'s. */
    const val SATELLITE_SST_CREDIT = SatelliteCredits.MUR_SST
    const val MSQ_CREDIT = "Tides: Maritime Safety Queensland predictions, © State of Queensland (Department of Transport and Main Roads), CC BY 4.0"
    const val GAUGE_CREDIT = "Tides worked out from ${GaugeIndex.CREDIT}"
    const val TIDE_MODEL_CREDIT = "Tide model: Weather data by Open-Meteo.com (CC BY 4.0), with E.U. Copernicus Marine Service Information"
    const val GMRT_CREDIT = "Depth: GMRT (Ryan et al. 2009, doi:10.1029/2008GC002332), CC BY 4.0, not for navigation"
    const val OWN_DEPTH_CREDIT = "Depth: your own depth file"

    /**
     * Which forecast a saved area's values come from, as the chart's credit line names them:
     * Open-Meteo's unless the backup stands in for all of it, the backup's (NOAA via PacIOOS),
     * or the backup's wind alone.
     */
    fun seaSources(isBackup: Boolean, hasGust: Boolean, windFromBackup: Boolean): String =
        buildList {
            if (!isBackup || hasGust) add(SEA_OPEN_METEO)
            if (isBackup) add(SEA_BACKUP) else if (windFromBackup) add(SEA_BACKUP_WIND)
        }.joinToString(",")

    /** "rising", "falling" or "turning" at [time], from heights either side; null where unknown. */
    fun tideTrend(heightAt: (Long) -> Double?, time: Long): String? {
        val before = heightAt(time - RATE_STEP_MS) ?: return null
        val after = heightAt(time + RATE_STEP_MS) ?: return null
        val perHour = (after - before) / (2.0 * RATE_STEP_MS / TideCurve.HOUR_MS)
        return when {
            perHour > TURNING_M_PER_HOUR -> RISING
            perHour < -TURNING_M_PER_HOUR -> FALLING
            else -> TURNING
        }
    }

    /** The highs and lows from [from] to [to] of the tide [heightAt] gives (sampled every 10 minutes). */
    fun tideExtremes(heightAt: (Long) -> Double?, from: Long, to: Long): List<TideExtreme> {
        if (to <= from) return emptyList()
        val times = ArrayList<Long>()
        val heights = ArrayList<Double>()
        var t = from
        while (t <= to) {
            heightAt(t)?.takeIf { it.isFinite() }?.let { times += t; heights += it }
            t += TIDE_STEP_MS
        }
        if (times.size < 3) return emptyList()
        return TideCurve(times.toLongArray(), heights.toDoubleArray()).extremes(from, to)
    }

    /**
     * The bite time at [time]: "in a major bite time ★, sunrise" inside one, else
     * "next minor bite time 13:40" (with its star and reasons); null without one.
     */
    fun biteText(window: BiteTimes.Window?, time: Long, clock: (Long) -> String): String? {
        val w = window ?: return null
        val kind = if (w.major) "major" else "minor"
        val head = if (time in w) "in a $kind bite time" else "next $kind bite time ${clock(w.startMillis)}"
        val star = if (w.star) " ★" else ""
        val why = if (w.reasons.isEmpty()) "" else ", " + w.reasons.joinToString(", ") { BiteTimes.words(it, clock) }
        return head + star + why
    }

    /** The record of a catch at [time] from what was read there; null parts stay null. */
    fun build(
        reading: SeaReading?,
        /** [seaSources] of the area read, or null with none. */
        seaFrom: String?,
        tideM: Double?,
        tideTrend: String?,
        tideSource: String?,
        sky: Astro.Day?,
        bite: BiteTimes.Window?,
        time: Long,
        clock: (Long) -> String,
        depthM: Double?,
        depthLayer: String?,
        depthCredit: String?
    ): CatchRecord {
        val r = reading?.takeIf { !it.isEmpty }
        val satellite = r?.seaTempC != null && r.seaTempIsSatellite
        val tempFrom = when {
            r?.seaTempC == null -> null
            satellite -> listOfNotNull(
                SATELLITE,
                r.seaTempDateMillis?.let { Instant.ofEpochMilli(it).atOffset(ZoneOffset.UTC).toLocalDate().toString() },
                r.seaTempSource?.takeIf { it in SEA_TEMP_SOURCES }
            ).joinToString(" ")
            else -> FORECAST
        }
        val forecastUsed = r != null && (r.currentKn != null || r.windKn != null || r.gustKn != null || r.waveM != null || (r.seaTempC != null && !satellite))
        val depth = depthM?.takeIf { it.isFinite() }
        val tide = tideM?.takeIf { it.isFinite() }
        val text = biteText(bite, time, clock)
        return CatchRecord(
            seaTempC = r?.seaTempC,
            seaTempFrom = tempFrom,
            currentKn = r?.currentKn?.takeIf { r.currentTowardsDeg != null },
            currentTowardsDeg = r?.currentTowardsDeg?.takeIf { r.currentKn != null },
            windKn = r?.windKn?.takeIf { r.windFromDeg != null },
            windFromDeg = r?.windFromDeg?.takeIf { r.windKn != null },
            gustKn = r?.gustKn,
            waveM = r?.waveM,
            seaFrom = seaFrom?.takeIf { forecastUsed && it.isNotEmpty() },
            tideM = tide,
            tideTrend = tideTrend.takeIf { tide != null },
            tideSource = tideSource.takeIf { tide != null },
            moonIllumination = sky?.illumination,
            moonPhase = sky?.phaseName,
            biteText = text,
            biteStar = if (text != null) bite?.star else null,
            chartDepthM = depth,
            depthLayer = depthLayer.takeIf { depth != null },
            depthCredit = depthCredit.takeIf { depth != null }
        )
    }

    /** A catch's record, and the tide screen's line kept beside it when the record has no tide ([Catch.conditions]). */
    data class Read(val record: CatchRecord, val conditions: List<String>)

    /** How long after a catch is logged a record never read (the app closed first) is still read at the next start. */
    const val READ_AGAIN_MS = 2 * 24 * 3_600_000L

    /** The catches logged in the last [READ_AGAIN_MS] whose record was never read. */
    fun needingRead(catches: List<Catch>, now: Long): List<Catch> =
        catches.filter { c -> c.record == null && c.conditions.isEmpty() && (c.created ?: c.takenMillis).let { now - it in 0..READ_AGAIN_MS } }

    /** How far a catch can be moved, keeping its time, for what was kept when it was caught to stand in for what can't be read now. */
    const val CARRY_MAX_M = 2_000.0

    /**
     * [fresh], read again after a catch was moved a little ([CARRY_MAX_M]) without changing its
     * time, with [old]'s sea and tide kept where [fresh] has none: the forecast and tides saved
     * when it was caught may have been replaced since, and what was kept then is the only record
     * of them. The charted depth, moon and bite time are always the new read's.
     */
    fun carryOver(old: Read?, fresh: Read): Read {
        val was = old?.record ?: return fresh
        var r = fresh.record
        var conditions = fresh.conditions
        if (!hasSea(r) && hasSea(was)) {
            r = r.copy(
                seaTempC = was.seaTempC, seaTempFrom = was.seaTempFrom,
                currentKn = was.currentKn, currentTowardsDeg = was.currentTowardsDeg,
                windKn = was.windKn, windFromDeg = was.windFromDeg, gustKn = was.gustKn,
                waveM = was.waveM, seaFrom = was.seaFrom
            )
        }
        if (r.tideM == null && conditions.isEmpty()) {
            if (was.tideM != null) {
                r = r.copy(tideM = was.tideM, tideTrend = was.tideTrend, tideSource = was.tideSource)
            } else if (old.conditions.isNotEmpty()) {
                r = r.copy(tideSource = was.tideSource)
                conditions = old.conditions
            }
        }
        return Read(r, conditions)
    }

    private fun hasSea(r: CatchRecord): Boolean =
        r.seaTempC != null || r.currentKn != null || r.windKn != null || r.gustKn != null || r.waveM != null

    /** A survey depth (negative down) as the crosshair reads it: "14.0 m", or "+0.4 m dries" above the datum. */
    fun depthWords(chartDepthM: Double, format: NavFormat): String =
        if (chartDepthM > 0) "+" + format.depth(chartDepthM) + " dries" else format.depth(-chartDepthM)

    /** "16 Dec" from "satellite 2026-12-16"; null for the forecast's or a day that can't be read. */
    fun satelliteDay(seaTempFrom: String?): String? {
        val from = seaTempFrom ?: return null
        if (!from.startsWith(SATELLITE)) return null
        val word = from.removePrefix(SATELLITE).trim().substringBefore(' ')
        val day = runCatching { LocalDate.parse(word) }.getOrNull() ?: return null
        return day.format(DAY_MONTH)
    }

    /** Who made a satellite temperature ([SatelliteGrid.MUR] or a backup) by [seaTempFrom]; null for the forecast's or when not recorded. */
    fun satelliteSource(seaTempFrom: String?): String? {
        val from = seaTempFrom ?: return null
        if (!from.startsWith(SATELLITE)) return null
        return from.trim().substringAfterLast(' ').takeIf { it in SEA_TEMP_SOURCES }
    }

    /** The satellite temperature's credit for a record, by who made it; null when it isn't the satellite's. */
    private fun satelliteCredit(r: CatchRecord): String? =
        if (r.seaTempC != null && r.seaTempFrom?.startsWith(SATELLITE) == true) SatelliteCredits.seaTemp(satelliteSource(r.seaTempFrom)) else null

    private val SEA_TEMP_SOURCES = setOf(SatelliteGrid.MUR, SatelliteGrid.CORAL_TEMP, SatelliteGrid.GEO_POLAR)

    private val DAY_MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("d MMM", Locale.US)

    /** Where a catch was logged, in words. */
    fun placeWords(at: String): String = when (at) {
        Catch.AT_BOAT -> "At the boat (GPS)"
        Catch.AT_TYPED -> "Position set by hand"
        else -> "At the crosshair"
    }

    /** The tide's source, short: "official prediction", "tide gauge" or "modelled"; null when unknown. */
    fun tideSourceShort(source: String?): String? = when {
        source == null -> null
        source.contains("Maritime Safety Queensland") -> "official prediction"
        source.contains("TICON") -> "tide gauge"
        source.contains("Open-Meteo") -> "modelled"
        else -> null
    }

    /** The record in words, in the units chosen; empty with none. */
    fun lines(record: CatchRecord?, format: NavFormat): List<String> {
        val r = record ?: return emptyList()
        val out = mutableListOf<String>()
        r.seaTempC?.let { c ->
            val from = satelliteDay(r.seaTempFrom)?.let { "satellite, $it" }
                ?: if (r.seaTempFrom?.startsWith(SATELLITE) == true) "satellite" else FORECAST
            out += "Sea temp ${format.temperature(c)} ($from)"
        }
        if (r.currentKn != null && r.currentTowardsDeg != null) {
            out += "Current ${format.current(r.currentKn)} to ${ConditionsFeature.compass(r.currentTowardsDeg)}"
        }
        if (r.windKn != null && r.windFromDeg != null) {
            val gust = r.gustKn?.takeIf { it > r.windKn * 1.15 }?.let { ", gusts ${format.wind(it)}" }.orEmpty()
            out += "Wind ${format.wind(r.windKn)} from ${ConditionsFeature.compass(r.windFromDeg)}$gust"
        }
        r.waveM?.let { out += "Waves ${format.waveHeight(it)}" }
        if (out.isEmpty()) out += NO_SEA
        r.tideM?.let { h ->
            val trend = r.tideTrend?.let { ", $it" }.orEmpty()
            val from = tideSourceShort(r.tideSource)?.let { " ($it)" }.orEmpty()
            out += "Tide ${format.tideHeight(h)}$trend$from"
        }
        r.moonIllumination?.let { lit ->
            out += "Moon ${(lit * 100).roundToInt()}%" + (r.moonPhase?.let { ", $it" }.orEmpty())
        }
        r.biteText?.let { out += it.replaceFirstChar { c -> c.uppercase() } }
        r.chartDepthM?.let { d ->
            out += "Charted depth ${depthWords(d, format)}, tide not added" + (r.depthLayer?.let { " ($it)" }.orEmpty())
        }
        return out
    }

    /** The credits for what [record] shows, short, as the app shows them elsewhere. */
    fun credits(record: CatchRecord?): List<String> {
        val r = record ?: return emptyList()
        return buildList {
            r.seaFrom?.split(',')?.forEach { part ->
                when (part) {
                    SEA_OPEN_METEO -> add(PointSeries.OPEN_METEO_CREDIT)
                    SEA_BACKUP -> add(PointSeries.BACKUP_CREDIT)
                    SEA_BACKUP_WIND -> add(PointSeries.BACKUP_WIND_CREDIT)
                }
            }
            satelliteCredit(r)?.let(::add)
            // With a height, or for the tide screen's line kept beside the record ([Catch.conditions]).
            tideCredit(r.tideSource)?.let(::add)
            if (r.chartDepthM != null) add(depthCredit(r.depthCredit))
        }
    }

    /** The credit of the tides a source line names. */
    fun tideCredit(source: String?): String? = when (tideSourceShort(source)) {
        "official prediction" -> MSQ_CREDIT
        "tide gauge" -> GAUGE_CREDIT
        "modelled" -> TIDE_MODEL_CREDIT
        else -> null
    }

    /** A depth layer's credit for a value taken from it, saying it is not for navigation. */
    fun depthCredit(layerCredit: String?): String {
        // Layer credits start "Depths: ..."; the line says "Depth:" once.
        val credit = layerCredit?.trim().orEmpty().removePrefix("Depths:").removePrefix("Depth:").trim()
        return when {
            credit.isEmpty() -> OWN_DEPTH_CREDIT
            credit.contains("Open Government Licence") -> credit
            credit.contains("GMRT") && !credit.contains(';') && !credit.contains("·") -> GMRT_CREDIT
            credit.contains("not for navigation", ignoreCase = true) -> "Depth: $credit"
            else -> "Depth: $credit, not for navigation"
        }
    }

    /**
     * What a GPX file of [catches] must say about the data in it (CC BY 4.0 asks for the credit,
     * a licence link and a note of changes), naming only the sources used in that file; null when
     * no catch carries any of their values.
     */
    fun gpxCredit(catches: List<Catch>): String? {
        val records = catches.mapNotNull { it.record }
        val sea = LinkedHashSet<String>()
        records.forEach { r -> r.seaFrom?.split(',')?.filter { it.isNotEmpty() }?.let(sea::addAll) }
        val satellite = records.mapNotNull(::satelliteCredit).distinct()
        val parts = mutableListOf<String>()
        if (SEA_OPEN_METEO in sea) {
            parts += "Sea and weather values: Weather data by Open-Meteo.com (https://open-meteo.com), CC BY 4.0 ($CC_BY), " +
                "with E.U. Copernicus Marine Service Information"
        }
        if (SEA_BACKUP in sea) parts += "Wind and waves: NOAA GFS and WaveWatch III (via PacIOOS, University of Hawaii)"
        else if (SEA_BACKUP_WIND in sea) parts += "Wind: NOAA GFS (via PacIOOS, University of Hawaii)"
        satellite.forEach { credit -> parts += credit.replaceFirstChar { it.lowercase() } }
        val out = mutableListOf<String>()
        if (parts.isNotEmpty()) {
            out += parts.joinToString("; ") + ". Values picked from saved forecasts and rounded by SeaBathy (changed from the original)."
        }
        records.mapNotNull { tideCredit(it.tideSource) }.distinct().forEach { credit ->
            out += "Tide: " + when (credit) {
                MSQ_CREDIT -> "Maritime Safety Queensland predictions, © State of Queensland (Department of Transport and Main Roads), CC BY 4.0 ($CC_BY)."
                GAUGE_CREDIT -> "TICON-4, Hart-Davis, Dettmering & Seitz (2025), CC BY 4.0 ($CC_BY), worked out by SeaBathy."
                else -> "Weather data by Open-Meteo.com (https://open-meteo.com), CC BY 4.0 ($CC_BY), with E.U. Copernicus Marine Service Information."
            }
        }
        records.filter { it.chartDepthM != null }.map { depthCredit(it.depthCredit) }.distinct().forEach { out += "$it." }
        if (out.isEmpty()) return null
        return (out + "Not for navigation.").joinToString(" ")
    }

    /** "Snapper · kept", "Catch · released". */
    fun listTitle(c: Catch): String = c.title + when (c.kept) {
        true -> " · kept"
        false -> " · released"
        null -> ""
    }

    /** "Tue 12 Dec 05:41 · 22.1 °C · 14.0 m", the time written by [stamp]. */
    fun listDetail(c: Catch, format: NavFormat, stamp: (Long) -> String): String =
        listOfNotNull(
            stamp(c.takenMillis),
            c.record?.seaTempC?.let { format.temperature(it) },
            c.record?.chartDepthM?.let { depthWords(it, format) }
        ).joinToString(" · ")

    /** The list's line for a catch: "Snapper · kept · Tue 12 Dec 05:41 · 22.1 °C · 14.0 m". */
    fun listLine(c: Catch, format: NavFormat, stamp: (Long) -> String): String = listTitle(c) + " · " + listDetail(c, format, stamp)

    /** Kept or released, pelagic or demersal, and the notes, for a GPX description or a card. */
    fun aboutWords(c: Catch): List<String> = listOfNotNull(
        when (c.kept) { true -> "Kept"; false -> "Released"; null -> null },
        when (c.kind) { Catch.PELAGIC -> "pelagic"; Catch.DEMERSAL -> "demersal"; else -> null },
        c.notes?.trim()?.takeIf { it.isNotEmpty() }
    )
}

/**
 * Where a catch goes: at the boat when the GPS has a fix no older than [FIX_MAX_AGE_MS] (as a
 * photo's "Where I am"), else at the crosshair; always the crosshair when asked for it (a long
 * press). Pure, unit-tested.
 */
object CatchPlacement {
    const val FIX_MAX_AGE_MS = 30_000L

    data class Place(val lat: Double, val lng: Double, val at: String)

    fun choose(
        fix: Pair<Double, Double>?,
        fixAgeMs: Long,
        crosshair: Pair<Double, Double>?,
        atCrosshair: Boolean,
        maxAgeMs: Long = FIX_MAX_AGE_MS
    ): Place? {
        if (!atCrosshair && fix != null && fixAgeMs <= maxAgeMs) return Place(fix.first, fix.second, Catch.AT_BOAT)
        return crosshair?.let { Place(it.first, it.second, Catch.AT_CROSSHAIR) }
    }
}
