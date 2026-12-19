package au.opendepth.app.model

/**
 * A fish caught: where and when, what it was, and the sea, tide, moon and depth there then
 * ([record]). Saved as JSON with the waypoints' rules (see [au.opendepth.app.data.CatchRepository]):
 * Gson leaves a field missing from older or partial JSON null, whatever its type says, so the
 * repository fixes those up as it loads.
 */
data class Catch(
    val id: String,
    /** When it was caught, ms. */
    var takenMillis: Long,
    var lat: Double,
    var lng: Double,
    /** Where it was logged: [AT_BOAT] (a GPS fix), [AT_CROSSHAIR], or [AT_TYPED] once moved by hand. */
    var at: String = AT_BOAT,
    /** "Snapper"; empty until named. */
    var species: String = "",
    /** [PELAGIC], [DEMERSAL] or null (not said). */
    var kind: String? = null,
    /** True kept, false released, null not said. */
    var kept: Boolean? = null,
    var notes: String? = null,
    /** A plain file name in the app's photos folder, or null. */
    var photo: String? = null,
    /** The sea, tide, moon, bite time and charted depth when caught, as numbers; null until read. */
    var record: CatchRecord? = null,
    /** Lines of text kept when no numbers could be (the tide screen's tide line, say). */
    var conditions: List<String> = emptyList(),
    /** When it was logged, ms. */
    var created: Long? = null,
    /** When it was last changed, ms. */
    var updated: Long? = null
) {
    /** The species, or "Catch" when it has none yet. */
    val title: String get() = species.trim().ifEmpty { "Catch" }

    companion object {
        const val AT_BOAT = "boat"
        const val AT_CROSSHAIR = "crosshair"
        const val AT_TYPED = "typed"
        const val PELAGIC = "pelagic"
        const val DEMERSAL = "demersal"
    }
}

/**
 * What the sea was doing where and when a fish was caught, in SI units (°C, knots, metres)
 * so the words can follow the units chosen later. Every field may be null: nothing saved
 * there, or not read. Read from what is on the phone; nothing is downloaded for it.
 */
data class CatchRecord(
    val seaTempC: Double? = null,
    /**
     * "satellite 2026-12-16" (the day the satellite saw, UTC), with who made it after when that
     * was recorded ("satellite 2026-12-16 coraltemp", [au.opendepth.app.conditions.SatelliteGrid.MUR]
     * and its backups), or "forecast".
     */
    val seaTempFrom: String? = null,
    val currentKn: Double? = null,
    /** Where the current runs to, degrees true. */
    val currentTowardsDeg: Double? = null,
    val windKn: Double? = null,
    /** Where the wind comes from, degrees true. */
    val windFromDeg: Double? = null,
    val gustKn: Double? = null,
    val waveM: Double? = null,
    /** Which forecast the sea values came from: see [au.opendepth.app.fishing.CatchRecords.seaSources]. */
    val seaFrom: String? = null,
    /** The tide height as the tide screen shows it, metres. */
    val tideM: Double? = null,
    /** "rising", "falling" or "turning". */
    val tideTrend: String? = null,
    /**
     * "Official prediction: … (Maritime Safety Queensland)", "Tide gauge: … (TICON-4) …" or "Modelled tides (Open-Meteo) …";
     * without [tideM], the source of the tide screen's line kept in [Catch.conditions], for its credit.
     */
    val tideSource: String? = null,
    /** 0 new to 1 full. */
    val moonIllumination: Double? = null,
    /** "waxing gibbous". */
    val moonPhase: String? = null,
    /** "in a major bite time ★, sunrise" or "next minor 13:40". */
    val biteText: String? = null,
    val biteStar: Boolean? = null,
    /** The survey depth there, metres, negative down (positive where it dries); no tide added. */
    val chartDepthM: Double? = null,
    /** The depth layer it came from. */
    val depthLayer: String? = null,
    /** That layer's credit, as shown on the chart; empty for a file of the user's own without one. */
    val depthCredit: String? = null
)
