package au.opendepth.app.tides

import au.opendepth.app.util.DisplayTime
import java.time.ZoneId
import java.util.Locale

/**
 * Which time the tide chip shows: the sea conditions time bar's while a time is picked on it
 * (so the tide follows the bar), else now. Only the chip follows the bar: the tide added to
 * depths, the route's tide checks, the shallow-water alarm and navigation always use the clock
 * ([TideFeature.tideNow]). Pure, unit-tested.
 */
object TideChipTime {

    /** The time the chip's tide is for: [barMillis] (a time picked on the bar), or [nowMillis]. */
    fun shownAt(barMillis: Long?, nowMillis: Long): Long = barMillis ?: nowMillis

    /**
     * "at 14:00" for a time picked on the bar today (in the zone times are shown in), "at Wed 14:00"
     * on another day; null while following the clock.
     */
    fun atText(barMillis: Long?, nowMillis: Long, zone: ZoneId = DisplayTime.zoneId, locale: Locale = Locale.getDefault()): String? {
        barMillis ?: return null
        val sameDay = DisplayTime.startOfDay(barMillis, 0, zone) == DisplayTime.startOfDay(nowMillis, 0, zone)
        return "at " + DisplayTime.format(if (sameDay) "HH:mm" else "EEE HH:mm", barMillis, zone, locale)
    }

    /**
     * Why the tides have no height at [timeMillis], a time picked on the bar, when it's outside
     * the saved ones ([startMillis]..[endMillis]): "none saved that far back" or "... ahead"; null
     * when it's inside them, or not known.
     */
    fun gap(startMillis: Long?, endMillis: Long?, timeMillis: Long): String? = when {
        startMillis != null && timeMillis < startMillis -> "none saved that far back"
        endMillis != null && timeMillis > endMillis -> "none saved that far ahead"
        else -> null
    }

    /**
     * The chip's words for a tide curve. [where] is the place's short name and a space, or "";
     * [at] is [atText]; [reading] "▲ 1.2 m", or null when the tides don't reach the time shown;
     * [next] "H 14:56"; [tag] the zone ("UTC") when times aren't the phone's. A time picked on
     * the bar that the tides don't reach still says when ("Tide at Tue 14:00 —"), so it doesn't
     * read as the tide now being unknown.
     */
    fun text(where: String, at: String?, reading: String?, next: String?, tag: String?, gap: String? = null): String {
        val zone = tag?.let { " $it" }.orEmpty()
        if (reading == null) return when {
            at == null -> "${where}Tide —"
            // Why there's no height at that time, in words: not a dash that reads as "unknown".
            gap != null -> "${where}Tide $at$zone — $gap"
            else -> "${where}Tide $at —$zone"
        }
        val head = where.ifEmpty { "Tide " } + (at?.let { "$it " }.orEmpty())
        return head + reading + (next?.let { " • $it" }.orEmpty()) + if (at != null || next != null) zone else ""
    }
}
