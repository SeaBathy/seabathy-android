package au.opendepth.app.tides

import au.opendepth.app.conditions.Astro
import au.opendepth.app.util.DisplayTime
import java.time.ZoneId
import java.util.Locale

/**
 * Bite times: the solunar periods as windows, not just their middles. A major runs an hour
 * either side of the moon overhead or underfoot, a minor half an hour either side of moonrise
 * or moonset (a plain convention of our own, said on the tide screen). A window is starred when
 * it meets sunrise or sunset (half an hour either side) or a high or low tide (within half an
 * hour of the window). Worked out on the phone from [Astro] and the tides already shown: no data,
 * no download. Pure Kotlin, unit-tested.
 */
object BiteTimes {

    const val MAJOR_HALF_MS = 60 * 60_000L
    const val MINOR_HALF_MS = 30 * 60_000L
    const val LIGHT_PAD_MS = 30 * 60_000L

    /**
     * How far outside a stretch of time a tide turn can star a window touching it: a whole
     * major's length, and the half hour either side.
     */
    const val REACH_MS = 2 * MAJOR_HALF_MS + LIGHT_PAD_MS

    /** Why a window is starred. */
    sealed class Reason {
        object Sunrise : Reason() {
            override fun toString() = "Sunrise"
        }

        object Sunset : Reason() {
            override fun toString() = "Sunset"
        }

        data class High(val timeMillis: Long) : Reason()
        data class Low(val timeMillis: Long) : Reason()
    }

    data class Window(
        val startMillis: Long,
        val endMillis: Long,
        val centreMillis: Long,
        val major: Boolean,
        val star: Boolean,
        val reasons: List<Reason>
    ) {
        operator fun contains(timeMillis: Long): Boolean = timeMillis in startMillis..endMillis
    }

    /**
     * The windows of [day], in time order, starred by its sunrise and sunset and by the highs
     * and lows in [extremes] (none: Manual or Off tides, so only the sun counts). Only windows
     * centred from [fromMillis] until [untilMillis] are kept: a day's own, when [day] was worked
     * out over more than that day. [sunrises] and [sunsets] are the day's own unless given: pass
     * the days either side too, as a window near midnight can meet the next day's sunrise or the
     * last day's sunset (times shown in a zone far from here, or far north or south).
     */
    fun forDay(
        day: Astro.Day,
        extremes: List<TideExtreme>,
        majorHalfMs: Long = MAJOR_HALF_MS,
        minorHalfMs: Long = MINOR_HALF_MS,
        lightPadMs: Long = LIGHT_PAD_MS,
        fromMillis: Long = Long.MIN_VALUE,
        untilMillis: Long = Long.MAX_VALUE,
        sunrises: List<Long> = listOfNotNull(day.sunrise),
        sunsets: List<Long> = listOfNotNull(day.sunset)
    ): List<Window> {
        val centres = day.majors.map { it to true } + day.minors.map { it to false }
        return centres
            .filter { (centre, _) -> centre >= fromMillis && centre < untilMillis }
            .map { (centre, major) ->
                val half = if (major) majorHalfMs else minorHalfMs
                val start = centre - half
                val end = centre + half
                val reasons = buildList {
                    // Polar days and nights have no sunrise or sunset: no star from the sun.
                    if (sunrises.any { meets(start, end, it, lightPadMs) }) add(Reason.Sunrise)
                    if (sunsets.any { meets(start, end, it, lightPadMs) }) add(Reason.Sunset)
                    extremes.filter { it.timeMillis >= start - lightPadMs && it.timeMillis <= end + lightPadMs }
                        .sortedBy { it.timeMillis }
                        .forEach { add(if (it.isHigh) Reason.High(it.timeMillis) else Reason.Low(it.timeMillis)) }
                }
                Window(start, end, centre, major, reasons.isNotEmpty(), reasons)
            }
            .sortedBy { it.startMillis }
    }

    /** True when [start]..[end] overlaps [event] give or take [pad]. */
    private fun meets(start: Long, end: Long, event: Long, pad: Long): Boolean = start <= event + pad && end >= event - pad

    /** The window [timeMillis] is in, else the next one, else null (all have passed). */
    fun at(windows: List<Window>, timeMillis: Long): Window? =
        windows.firstOrNull { timeMillis in it } ?: windows.filter { it.startMillis > timeMillis }.minByOrNull { it.startMillis }

    /** The window [timeMillis] is in, or null. */
    fun inside(windows: List<Window>, timeMillis: Long): Window? = windows.firstOrNull { timeMillis in it }

    /** "★ 05:10–07:10 major (sunrise) · 11:40–12:40 minor · ★ 17:30–19:30 major (sunset, high 18:05)". */
    fun text(windows: List<Window>, clock: (Long) -> String): String =
        windows.joinToString(" · ") { w ->
            buildString {
                if (w.star) append("★ ")
                append(clock(w.startMillis)).append('–').append(clock(w.endMillis))
                append(if (w.major) " major" else " minor")
                if (w.reasons.isNotEmpty()) append(" (").append(w.reasons.joinToString(", ") { words(it, clock) }).append(')')
            }
        }

    /** [text] for a screen reader: "starred" in words. */
    fun spoken(windows: List<Window>, clock: (Long) -> String): String =
        windows.joinToString("; ") { w ->
            buildString {
                append(if (w.major) "major " else "minor ")
                append(clock(w.startMillis)).append(" to ").append(clock(w.endMillis))
                if (w.star) append(", starred: ").append(w.reasons.joinToString(", ") { words(it, clock) })
            }
        }

    /** "sunrise", "sunset", "high 18:05", "low 06:12". */
    fun words(reason: Reason, clock: (Long) -> String): String = when (reason) {
        Reason.Sunrise -> "sunrise"
        Reason.Sunset -> "sunset"
        is Reason.High -> "high ${clock(reason.timeMillis)}"
        is Reason.Low -> "low ${clock(reason.timeMillis)}"
    }

    /** What the chart's finger readout adds inside a window. */
    fun label(window: Window): String = if (window.major) "major bite time" else "minor bite time"

    /**
     * The sun and moon for local days at one place, each worked out once (a day takes about
     * 1,100 sun and moon positions), and the bite windows over a stretch of time from them.
     * Safe to share between threads.
     */
    class Days(private val maxDays: Int = 24) {
        private val cache = object : LinkedHashMap<String, Astro.Day>(32, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Astro.Day>?): Boolean = size > maxDays
        }

        /** The local day from [dayStart] to [dayEnd] (23, 24 or 25 hours) at [lat]/[lng]. */
        fun astro(dayStart: Long, dayEnd: Long, lat: Double, lng: Double): Astro.Day {
            // About a kilometre: following the boat across a bay doesn't move the moon's times.
            val key = String.format(Locale.US, "%d:%d:%.2f:%.2f", dayStart, dayEnd, lat, lng)
            synchronized(cache) { cache[key]?.let { return it } }
            val day = Astro.day(dayStart, lat, lng, dayEnd - dayStart)
            synchronized(cache) { cache[key] = day }
            return day
        }

        /**
         * Every window touching [fromMillis]..[toMillis], local days in [zone] (so a day the
         * clocks change is 23 or 25 hours), starred by [extremes]: pass the tides from
         * [REACH_MS] before to [REACH_MS] after, so turns just outside still count.
         */
        fun windows(
            fromMillis: Long,
            toMillis: Long,
            lat: Double,
            lng: Double,
            zone: ZoneId,
            extremes: List<TideExtreme>
        ): List<Window> {
            if (toMillis <= fromMillis) return emptyList()
            val skies = mutableListOf<Triple<Long, Long, Astro.Day>>()
            // From the day before: its last window can run past midnight.
            var dayStart = DisplayTime.startOfDay(fromMillis, -1, zone)
            while (dayStart < toMillis + MAJOR_HALF_MS) {
                val dayEnd = DisplayTime.startOfDay(dayStart, 1, zone)
                skies += Triple(dayStart, dayEnd, astro(dayStart, dayEnd, lat, lng))
                dayStart = dayEnd
            }
            // Every sunrise and sunset, the day after the last's too: a window near midnight can
            // meet the one in the day next to its own.
            val suns = skies.map { it.third } + astro(dayStart, DisplayTime.startOfDay(dayStart, 1, zone), lat, lng)
            val sunrises = suns.mapNotNull { it.sunrise }
            val sunsets = suns.mapNotNull { it.sunset }
            return skies
                .flatMap { (start, end, sky) -> forDay(sky, extremes, fromMillis = start, untilMillis = end, sunrises = sunrises, sunsets = sunsets) }
                .filter { it.endMillis > fromMillis && it.startMillis < toMillis }
                .sortedBy { it.startMillis }
        }
    }

    /** The windows centred in the local day [dayStart]..[dayEnd]. */
    fun ofDay(windows: List<Window>, dayStart: Long, dayEnd: Long): List<Window> =
        windows.filter { it.centreMillis >= dayStart && it.centreMillis < dayEnd }

    const val CAPTION = "Solunar times are a traditional fishing guide, not a promise. " +
        "Starred: at sunrise or sunset, or a turn of the tide."
}
