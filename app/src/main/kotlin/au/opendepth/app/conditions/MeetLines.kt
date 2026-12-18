package au.opendepth.app.conditions

/** When the lines where the currents meet are drawn ([Convergence]). Off unless chosen. */
enum class MeetMode(val label: String) {
    OFF("Off"),
    WITH_CURRENT("With the current map"),
    ALWAYS("On every sea map");

    /** Drawn over [choice]: the current map, or every map. */
    fun over(choice: ColourChoice): Boolean = when (this) {
        OFF -> false
        WITH_CURRENT -> choice == ColourChoice.CURRENT
        ALWAYS -> true
    }

    companion object {
        /** The saved choice, or the default (off). */
        fun of(name: String?): MeetMode = entries.firstOrNull { it.name == name } ?: OFF
    }
}

/**
 * The lines where the currents meet for the sea conditions map: which day's, whether there are
 * any for it, and their map features, worked out once per area, currents and day ([Convergence.Cache]).
 * Pure Kotlin, unit-tested.
 *
 * Over a forecast map (it has the time bar) the lines are the bar's day's (UTC), so they change
 * once at a day's end and not at each hour; over a satellite map, today's. From the ocean model's
 * saved daily currents; a day they don't reach (not fetched yet, its server down, or saved long ago)
 * has the forecast's own hourly currents stand in where they go back far enough ([Convergence.forecastWindow]).
 */
class MeetLines(private val cache: Convergence.Cache = Convergence.Cache()) {

    /** The day (a time in it) whose lines [mode] draws over [choice] with the bar at [barMillis]; null for none. */
    fun dayFor(mode: MeetMode, choice: ColourChoice, barMillis: Long, now: Long): Long? = when {
        !mode.over(choice) -> null
        choice.forecast -> barMillis
        else -> now
    }

    /** The key part that changes only when another day's lines are wanted: the UTC day, or -1 for none. */
    fun dayKey(day: Long?): Long = day?.let { CopernicusTiles.dayOf(it) / DAY_MS } ?: -1L

    /** [a]'s saved model currents, as a pair. */
    private fun model(a: ConditionsArea): Convergence.DailyCurrents? =
        Convergence.DailyCurrents.of(a.satellites[SatelliteKind.MODEL_CURRENT_U], a.satellites[SatelliteKind.MODEL_CURRENT_V])

    /**
     * Whether [a]'s lines for [day] would come from the Copernicus model's currents (true) or the
     * forecast's standing in (false); null when neither reaches that day. Cheap: for the map's card.
     */
    fun source(a: ConditionsArea, day: Long?): Boolean? {
        if (day == null) return null
        if (modelFor(a, day) != null) return true
        val f = a.forecast ?: return null
        return false.takeIf { Convergence.forecastWindow(f, day) != null }
    }

    /**
     * [a]'s model currents when they reach [day]'s three days. Ones that don't (saved long ago, the
     * setting off for a while, or a day past their last) leave it to the forecast's, as when none are saved.
     */
    private fun modelFor(a: ConditionsArea, day: Long): Convergence.DailyCurrents? =
        model(a)?.takeIf { Convergence.covers(it, day) }

    /**
     * [a]'s lines for [day] as the map's features ([Convergence.features]), the day's noon worded by
     * [dayText]; none when there are no currents for it. Off the main thread.
     */
    fun features(a: ConditionsArea, day: Long?, dayText: (Long) -> String): List<String> {
        if (day == null) return emptyList()
        val m = modelFor(a, day)
        val f = a.forecast
        val key = when {
            m != null -> Convergence.cacheKey(a.id, a.south, a.west, a.north, a.east, m.firstNoon, m.lastNoon, true, day)
            f != null -> Convergence.cacheKey(a.id, a.south, a.west, a.north, a.east, f.startMillis, f.endMillis, false, day)
            else -> return emptyList()
        }
        val lines = cache.getOrPut(key) {
            Convergence.day(m, if (m == null) f else null, day, a.south, a.west, a.north, a.east)
        } ?: return emptyList()
        return Convergence.features(lines, dayText(lines.noonMillis))
    }

    companion object {
        private const val DAY_MS = 86_400_000L

        /** The map's lines include ones worked out from the Copernicus model's currents (its credit is shown). */
        fun fromModel(geoJson: String): Boolean = "\"from\":\"model\"" in geoJson
    }
}
