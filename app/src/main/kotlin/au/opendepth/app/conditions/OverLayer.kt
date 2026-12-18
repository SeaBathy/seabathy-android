package au.opendepth.app.conditions

/**
 * What is drawn over the sea conditions colours: the lines that go with them (as before), the
 * moving lines of another forecast (current, wind, waves or swell), surface temperature lines
 * from the satellite picture, or nothing. Saved as [ConditionsFeature]'s "conditions_over".
 */
enum class OverChoice(val label: String) {
    /** Wind lines on wind, wave lines on waves, the current under the other forecasts, temperature lines on temperature maps. */
    MATCHING("Matching lines"),
    CURRENT("Current lines"),
    WIND("Wind lines"),
    WAVES("Wave lines"),
    SWELL("Swell lines"),
    /** The satellite's surface temperature lines, whatever the colours are. */
    TEMP_LINES("Temperature lines"),
    NONE("Nothing");

    /**
     * The moving lines (and arrows) over [colour]. A forecast's lines over a satellite picture
     * bring the time bar with them; temperature lines and [NONE] have no moving lines.
     */
    fun flow(colour: ColourChoice): ArrowChoice = when (this) {
        MATCHING -> ArrowChoice.SAME.resolve(colour)
        CURRENT -> ArrowChoice.CURRENT
        WIND -> ArrowChoice.WIND
        WAVES -> ArrowChoice.WAVES
        SWELL -> ArrowChoice.SWELL
        TEMP_LINES, NONE -> ArrowChoice.NONE
    }

    /**
     * The picture the temperature lines over [colour] are drawn from, or null for none: a
     * temperature map's own (kept under another forecast's moving lines), the satellite's surface
     * temperature for [TEMP_LINES] whatever the colours, none for [NONE].
     */
    fun tempLinesFrom(colour: ColourChoice): SatelliteKind? = when (this) {
        TEMP_LINES -> SatelliteKind.SEA_TEMP
        NONE -> null
        else -> matchingTempLines(colour)
    }

    /**
     * The step for the temperature lines: [saved] (0 off, -1 automatic, else the step), but
     * automatic when temperature lines were picked here while they're off in their own setting.
     */
    fun contourStep(saved: Double): Double = if (this == TEMP_LINES && saved == 0.0) -1.0 else saved

    /** The target band's edges are drawn too: only over the temperature map the band is for. */
    fun bandEdges(colour: ColourChoice): Boolean {
        val from = tempLinesFrom(colour)
        return from != null && from == matchingTempLines(colour)
    }

    companion object {
        /** The saved choice, [MATCHING] when there's none (as before 1.6.4) or it isn't known. */
        fun of(saved: String?): OverChoice = entries.firstOrNull { it.name == saved } ?: MATCHING

        /** The temperature lines a map has of its own. */
        fun matchingTempLines(colour: ColourChoice): SatelliteKind? = when (colour) {
            ColourChoice.SEA_TEMP_SATELLITE, ColourChoice.SEA_TEMP_BREAKS -> SatelliteKind.SEA_TEMP
            ColourChoice.TEMP_BELOW -> SatelliteKind.TEMP_BELOW
            else -> null
        }

        /**
         * What a long press on the values box line [row] puts over the colours: its moving lines,
         * or the Sea line's temperature lines when a satellite temperature picture is saved
         * ([hasSeaTemp]); null for a line that has nothing to put there.
         */
        fun ofRow(row: String, hasSeaTemp: Boolean): OverChoice? = when (row) {
            "Current" -> CURRENT
            "Wind" -> WIND
            "Waves" -> WAVES
            "Swell" -> SWELL
            "Sea" -> TEMP_LINES.takeIf { hasSeaTemp }
            else -> null
        }
    }
}

/** Pure helpers for what's over the colours: the box line to mark, the keys, the card's words. Unit-tested. */
object OverLayer {

    /** The values box line of [flow]'s moving lines. */
    fun rowOf(flow: ArrowChoice): String? = when (flow) {
        ArrowChoice.CURRENT -> "Current"
        ArrowChoice.WIND -> "Wind"
        ArrowChoice.WAVES -> "Waves"
        ArrowChoice.SWELL -> "Swell"
        ArrowChoice.SAME, ArrowChoice.NONE -> null
    }

    /**
     * The values box line to mark as what's over the colours, or null: the moving lines' line
     * while they're drawn ([linesDrawn]), or the Sea line for satellite temperature lines over
     * another map; never [colourRow], the colours' own line (it's marked already).
     */
    fun overRow(over: OverChoice, colour: ColourChoice, linesDrawn: Boolean, colourRow: String?, hasSeaTemp: Boolean): String? {
        val row = when {
            over == OverChoice.TEMP_LINES -> "Sea".takeIf { hasSeaTemp }
            over == OverChoice.NONE -> null
            linesDrawn -> rowOf(over.flow(colour))
            else -> null
        }
        return row?.takeIf { it != colourRow }
    }

    /**
     * The key of the lines worked out for the map (temperature lines, eddies, fronts): they're
     * worked out again when any part changes, the choice over the colours included.
     */
    fun linesKey(areaId: String, fetchedMillis: Long, colour: ColourChoice, over: OverChoice, settings: String): String =
        "$areaId:$fetchedMillis:$colour:${over.name}:${over.tempLinesFrom(colour)}:$settings"

    /**
     * The card's first line for a satellite (or model) picture with a forecast's moving lines over
     * it, naming both times: "Sea temperature, satellite 16 Dec · current flow Tue 14:00".
     * [layerName]: the map's name ("Sea temperature (satellite)": the bracket goes);
     * [source]: "satellite" or "model"; [linesName]: "current flow"; [time]: the bar's time.
     */
    fun bothDates(layerName: String, source: String, pictureDay: String, linesName: String, time: String): String =
        "${layerName.substringBefore(" (")}, $source $pictureDay · $linesName $time"

    /** Satellite temperature lines are over a map that isn't the satellite temperature's own. */
    fun tempLinesOverOther(over: OverChoice, colour: ColourChoice): Boolean =
        over == OverChoice.TEMP_LINES && OverChoice.matchingTempLines(colour) != SatelliteKind.SEA_TEMP

    /** " · temperature lines: satellite 16 Dec" for temperature lines over another map ([day]: the picture's), else "". */
    fun tempLinesNote(over: OverChoice, colour: ColourChoice, day: String?): String =
        if (day != null && tempLinesOverOther(over, colour)) " · temperature lines: satellite $day" else ""
}
