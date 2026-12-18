package au.opendepth.app.tides

/**
 * The sea conditions values box's Tide line: the tide at the time on the time bar, from the
 * tide curve already loaded for the chart (nothing is downloaded for it). For show only: the
 * tide added to depths keeps to the clock ([TideFeature.tideNow]). Pure, unit-tested.
 */
object TideBoxLine {

    /** The line on screen ([text]) and in full words for screen readers ([spoken]). */
    data class Line(val text: String, val spoken: String)

    /**
     * "Tide 1.26 m rising · high 14:56": [height] in the user's unit, its [rateMPerHour] (null
     * when not known), and the next high or low after the time ([next], [nextTime] its time as
     * shown). [place]: the tide spot, named in [Line.spoken] only, the line on screen stays short.
     */
    fun line(height: String, rateMPerHour: Double?, next: TideExtreme?, nextTime: String?, place: String?): Line {
        val trend = when {
            rateMPerHour == null -> null
            rateMPerHour > TURNING_M_PER_HOUR -> "rising"
            rateMPerHour < -TURNING_M_PER_HOUR -> "falling"
            else -> "turning"
        }
        val after = if (next != null && nextTime != null) " · ${if (next.isHigh) "high" else "low"} $nextTime" else ""
        val text = "Tide $height" + (trend?.let { " $it" } ?: "") + after
        val spoken = "Tide" + (place?.takeIf { it.isNotBlank() }?.let { " at $it" } ?: "") + " $height" +
            (trend?.let { ", $it" } ?: "") + after
        return Line(text, spoken)
    }

    /** Slower than this (metres an hour) is the turn of the tide, as the chip's ■. */
    private const val TURNING_M_PER_HOUR = 0.02
}
