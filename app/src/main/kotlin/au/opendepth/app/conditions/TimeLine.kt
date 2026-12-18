package au.opendepth.app.conditions

import au.opendepth.app.util.DisplayTime
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/**
 * The time bar under the sea conditions card: the hours it steps through, from up to
 * [HINDCAST_HOURS] before now (the hours the forecast was asked for before the time it was
 * downloaded) to the forecast's last hour, and on the Wind map on into the wind outlook's 3-hour
 * steps ([WindOutlook.sliderTimes]); where the time shown sits on it; a step back or on, and
 * playing at 1x, 2x or 4x; and the marks drawn under it ([marks]).
 *
 * [allTimes]: every time the forecast (and outlook) has, in order. [pickedMillis]: a time picked
 * on the bar, or null to follow the clock ([nowMillis]). Pure, unit-tested.
 */
class TimeLine(
    allTimes: LongArray,
    val nowMillis: Long,
    val pickedMillis: Long?,
    speed: Int = 1,
    /** The forecast's own last hour: past it the bar is the wind outlook's (the Wind map only). */
    forecastEndMillis: Long? = null
) {
    /** The times on the bar: none earlier than [HINDCAST_HOURS] before this hour. */
    val times: LongArray = visible(allTimes, nowMillis)

    val speed: Int = speedOf(speed)

    val forecastEndMillis: Long = forecastEndMillis ?: times.lastOrNull() ?: nowMillis

    val startMillis: Long get() = times.firstOrNull() ?: nowMillis
    val endMillis: Long get() = times.lastOrNull() ?: nowMillis

    /** Following the clock. */
    val live: Boolean get() = pickedMillis == null

    /** The time shown: the one picked, or now. */
    val shownMillis: Long get() = pickedMillis ?: nowMillis

    /** The bar's position for [millis]: the nearest time on it (the first at or after half an hour before), else the last. */
    fun indexOf(millis: Long): Int {
        if (times.isEmpty()) return 0
        val i = times.indexOfFirst { it >= millis - HALF_HOUR }
        return if (i < 0) times.size - 1 else i
    }

    /** Where the bar's thumb is. */
    val index: Int get() = indexOf(shownMillis)

    /** Where now is on the bar. */
    val nowIndex: Int get() = indexOf(nowMillis)

    /** What the time shown is: this hour, an hour gone (hindcast) or one to come. */
    enum class Phase { NOW, HINDCAST, FORECAST }

    val phase: Phase
        get() {
            val t = pickedMillis ?: return Phase.NOW
            return when {
                kotlin.math.abs(t - nowMillis) < HALF_HOUR -> Phase.NOW
                t < nowMillis -> Phase.HINDCAST
                else -> Phase.FORECAST
            }
        }

    /**
     * The time [steps] places along the bar from the one shown (back when negative): stops at the
     * ends, or with [wrap] (playing) goes back to now after the last. Null with nothing on the bar.
     */
    fun step(steps: Int, wrap: Boolean = false): Long? {
        if (times.isEmpty()) return null
        var next = index + steps
        if (wrap && next > times.size - 1) next = nowIndex
        return times[next.coerceIn(0, times.size - 1)]
    }

    /** The next time while playing at [speed]: see [stepsPerTick]. */
    fun playStep(): Long? = step(stepsPerTick(speed), wrap = true)

    /**
     * Where [millis] falls along the bar, in places (0 the first time, [times].size - 1 the last),
     * between two times when it's between them: for drawing a mark under the bar's thumb positions.
     * Null when it's off the bar.
     */
    fun position(millis: Long): Double? {
        if (times.isEmpty() || millis < times.first() || millis > times.last()) return null
        if (times.size == 1) return 0.0
        var i = times.indexOfFirst { it >= millis }
        if (times[i] == millis) return i.toDouble()
        i -= 1
        return i + (millis - times[i]).toDouble() / (times[i + 1] - times[i])
    }

    enum class MarkKind { HINDCAST_START, NOW, MIDNIGHT, FORECAST_END, SATELLITE }

    /**
     * A mark under the bar at [millis]. [label]: the day's name ("Tue") for a midnight, the day
     * ("16 Dec") for a satellite's; [satellite]: which picture.
     */
    data class Mark(val kind: MarkKind, val millis: Long, val label: String? = null, val satellite: SatelliteKind? = null)

    /**
     * The marks under the bar: where the hours gone start, now, each midnight in [zone] (the
     * zone times are shown in: a day is 23 or 25 hours when the clocks change), the forecast's
     * end, and the days of the satellite pictures saved ([satellites]: each kind's day), at
     * midday of that day. Only those on the bar.
     */
    fun marks(
        zone: ZoneId = DisplayTime.zoneId,
        satellites: Map<SatelliteKind, Long> = emptyMap(),
        locale: Locale = Locale.getDefault()
    ): List<Mark> {
        if (times.isEmpty()) return emptyList()
        val start = startMillis
        val end = endMillis
        val out = ArrayList<Mark>()
        if (start < nowMillis - HALF_HOUR) out += Mark(MarkKind.HINDCAST_START, start)
        if (nowMillis in start..end) out += Mark(MarkKind.NOW, nowMillis)
        var day = 1
        while (true) {
            val midnight = DisplayTime.startOfDay(start, day++, zone)
            if (midnight > end) break
            if (midnight > start) out += Mark(MarkKind.MIDNIGHT, midnight, DisplayTime.format("EEE", midnight, zone, locale))
        }
        if (forecastEndMillis in start..end) out += Mark(MarkKind.FORECAST_END, forecastEndMillis)
        for ((kind, dateMillis) in satellites.entries.sortedBy { it.key.ordinal }) {
            val at = satelliteMidday(dateMillis, zone)
            if (at in start..end) out += Mark(MarkKind.SATELLITE, at, DisplayTime.format("d MMM", dateMillis, zone, locale), kind)
        }
        return out
    }

    companion object {
        /** Hours kept from before now: the bar starts this long ago. */
        const val HINDCAST_HOURS = 48

        private const val HOUR = 3_600_000L
        private const val HALF_HOUR = HOUR / 2

        /** The play speeds, in turn. */
        val SPEEDS: List<Int> = listOf(1, 2, 4)

        /** [speed] if it's one of [SPEEDS], else 1. */
        fun speedOf(speed: Int): Int = if (speed in SPEEDS) speed else 1

        /** The speed after [speed]: 1x, 2x, 4x and round again. */
        fun nextSpeed(speed: Int): Int = SPEEDS[(SPEEDS.indexOf(speedOf(speed)) + 1) % SPEEDS.size]

        /**
         * Between steps while playing: 1x an hour every 650 ms, 2x an hour every 325 ms, 4x two
         * hours every 325 ms. Never more than about 3 pictures a second, which a phone draws.
         */
        fun delayMillis(speed: Int): Long = if (speedOf(speed) == 1) 650L else 325L

        /** Places on the bar each step while playing (an hour each, 3 hours each in the wind outlook). */
        fun stepsPerTick(speed: Int): Int = if (speedOf(speed) == 4) 2 else 1

        /** [allTimes] from [HINDCAST_HOURS] before [nowMillis]'s hour; all of them when none is that recent. */
        fun visible(allTimes: LongArray, nowMillis: Long): LongArray {
            val from = nowMillis / HOUR * HOUR - HINDCAST_HOURS * HOUR
            val first = allTimes.indexOfFirst { it >= from }
            return when {
                first <= 0 -> allTimes
                else -> allTimes.copyOfRange(first, allTimes.size)
            }
        }

        /** Midday of the day [dateMillis] is on, in [zone]: where a whole-day picture's mark goes. */
        fun satelliteMidday(dateMillis: Long, zone: ZoneId): Long =
            Instant.ofEpochMilli(DisplayTime.startOfDay(dateMillis, 0, zone)).plusMillis(12 * HOUR).toEpochMilli()
    }
}
