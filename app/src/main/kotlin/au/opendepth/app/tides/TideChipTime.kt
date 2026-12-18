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
}
