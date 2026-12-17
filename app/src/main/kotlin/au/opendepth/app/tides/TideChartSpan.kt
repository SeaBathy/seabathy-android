package au.opendepth.app.tides

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The tide chart's window for 1, 3, 5 or 7 days, and the rules for its ticks
 * and labels. Days are local calendar days, so one is 23 or 25 hours on the
 * days the clocks change. Pure Kotlin, unit-tested.
 */
object TideChartSpan {

    /** The spans offered, in days. */
    val DAYS = listOf(1, 3, 5, 7)

    /** The earliest day the chart goes back to: yesterday. */
    const val FIRST_DAY = -1

    const val HOUR_MS = 3_600_000L
    const val DAY_MS = 24 * HOUR_MS

    /** One day's chart starts this long before now on today's chart. */
    const val BEFORE_MS = 3 * HOUR_MS

    /** One day's chart is a day and a half long. */
    const val ONE_DAY_SPAN_MS = 36 * HOUR_MS

    private const val SAMPLES_PER_DAY = 160

    /** [days] if it is one of [DAYS], else 1. */
    fun validDays(days: Int): Int = if (days in DAYS) days else 1

    /** Local midnight [offset] days from [now]'s day. */
    fun startOfDay(now: Long, offset: Int, zone: ZoneId = ZoneId.systemDefault()): Long =
        localDate(now, zone).plusDays(offset.toLong()).atStartOfDay(zone).toInstant().toEpochMilli()

    /**
     * The chart's start and end (ms) for the day [offset] days from today. One day is
     * 36 hours, as it always was: from 3 hours ago on today's chart, else from midnight.
     * More days run from that day's midnight to the midnight [days] days later.
     */
    fun window(now: Long, offset: Int, days: Int, zone: ZoneId = ZoneId.systemDefault()): Pair<Long, Long> {
        if (days <= 1) {
            val start = if (offset == 0) now - BEFORE_MS else startOfDay(now, offset, zone)
            return start to start + ONE_DAY_SPAN_MS
        }
        return startOfDay(now, offset, zone) to startOfDay(now, offset + days, zone)
    }

    /**
     * The last day the chart can start on: the last whole local day with tides
     * ([curveEnd] is when they stop), but never before today.
     */
    fun lastDay(curveEnd: Long?, now: Long, zone: ZoneId = ZoneId.systemDefault()): Int {
        val end = curveEnd ?: return 0
        // The day [end] falls in is cut short (or not started, at midnight); the one before is whole.
        val days = ChronoUnit.DAYS.between(localDate(now, zone), localDate(end, zone)) - 1
        return days.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
    }

    /** The day the back arrow goes to: [days] earlier, but not before yesterday. */
    fun previous(offset: Int, days: Int): Int = maxOf(FIRST_DAY, offset - days)

    /** The day the forward arrow goes to: [days] later, but starting no later than [lastDay]. */
    fun next(offset: Int, days: Int, lastDay: Int): Int = minOf(offset + days, lastDay).coerceAtLeast(offset)

    /** When the tides stop ([curveEnd]), if that is before the window's end [to]; else null. */
    fun endsInside(curveEnd: Long?, to: Long): Long? = curveEnd?.takeIf { it < to }

    /** Points along the curve: 160 a day, so 240 for the 36-hour day as before. */
    fun samples(spanMillis: Long): Int = (spanMillis * SAMPLES_PER_DAY / DAY_MS).toInt().coerceAtLeast(2)

    /** A mark along the time axis: the start of a day (midnight), or a whole hour. */
    data class Tick(val timeMillis: Long, val midnight: Boolean, val hour: Int)

    /** Hours between ticks: every 6 for one day, 12 for three days, midnights only for more. */
    fun tickHours(days: Int): Int = when {
        days <= 1 -> 6
        days <= 3 -> 12
        else -> 24
    }

    /**
     * Midnights and hour ticks strictly between [from] and [to], in time order. Hours are
     * local clock hours; one the clocks skip is left out, and one they repeat is marked once.
     */
    fun ticks(from: Long, to: Long, days: Int, zone: ZoneId = ZoneId.systemDefault()): List<Tick> {
        val step = tickHours(days)
        val out = mutableListOf<Tick>()
        var date = localDate(from, zone)
        while (true) {
            val dayStart = date.atStartOfDay(zone)
            val ms = dayStart.toInstant().toEpochMilli()
            if (ms >= to) break
            if (ms > from) out += Tick(ms, true, dayStart.hour)
            for (h in step until 24 step step) {
                val at = date.atTime(h, 0).atZone(zone)
                if (at.hour != h) continue
                val t = at.toInstant().toEpochMilli()
                if (t > from && t < to) out += Tick(t, false, h)
            }
            date = date.plusDays(1)
        }
        return out
    }

    /** A day's name for under the chart, and the part of that day the chart shows. */
    data class DayLabel(val text: String, val startMillis: Long, val endMillis: Long)

    /**
     * Each day's name ("Wed 17", or "Wed" for 5 and 7 days), to be centred on its part
     * of the window [from]..[to]. One day's chart names days at their midnights instead.
     */
    fun dayLabels(from: Long, to: Long, days: Int, zone: ZoneId = ZoneId.systemDefault()): List<DayLabel> {
        val format = DateTimeFormatter.ofPattern(if (days <= 3) "EEE d" else "EEE", Locale.US)
        val out = mutableListOf<DayLabel>()
        var date = localDate(from, zone)
        while (true) {
            val start = date.atStartOfDay(zone).toInstant().toEpochMilli()
            if (start >= to) break
            val end = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val shownFrom = maxOf(start, from)
            val shownTo = minOf(end, to)
            if (shownTo > shownFrom) out += DayLabel(format.format(date), shownFrom, shownTo)
            date = date.plusDays(1)
        }
        return out
    }

    /** What high and low water are labelled with on the chart (the dots are always drawn). */
    enum class Marks { TIME_AND_HEIGHT, TIME, NONE }

    /** Time and height for one day, the time for three, dots only for more (the list below has them). */
    fun marks(days: Int): Marks = when {
        days <= 1 -> Marks.TIME_AND_HEIGHT
        days <= 3 -> Marks.TIME
        else -> Marks.NONE
    }

    /**
     * Which labels to draw, given each one's left and right edge, in order from left to
     * right: one is kept only when it starts [gap] clear of the last one kept, so none overlap.
     */
    fun thin(lefts: FloatArray, rights: FloatArray, gap: Float): BooleanArray {
        val keep = BooleanArray(lefts.size)
        var lastRight = Float.NEGATIVE_INFINITY
        for (i in lefts.indices) {
            if (lefts[i] >= lastRight + gap) {
                keep[i] = true
                lastRight = rights[i]
            }
        }
        return keep
    }

    /**
     * The left edge for a label [width] wide in its column [columnStart]..[columnEnd]:
     * centred, or moved aside to stay [gap] clear of [avoidStart]..[avoidEnd] (the NOW
     * label); null when it doesn't fit.
     */
    fun placeLabel(
        width: Float,
        columnStart: Float,
        columnEnd: Float,
        avoidStart: Float?,
        avoidEnd: Float?,
        gap: Float
    ): Float? {
        if (width > columnEnd - columnStart) return null
        val centred = (columnStart + columnEnd) / 2 - width / 2
        if (avoidStart == null || avoidEnd == null) return centred
        fun clear(left: Float) = left + width + gap <= avoidStart || left >= avoidEnd + gap
        if (clear(centred)) return centred
        val before = (avoidStart - gap - width).takeIf { it >= columnStart }
        val after = (avoidEnd + gap).takeIf { it + width <= columnEnd }
        return listOfNotNull(before, after).minByOrNull { kotlin.math.abs(it - centred) }
    }

    /**
     * "Wed 17 – Fri 19 Dec" for the days from [start] up to (not including) [end]: the
     * month on both ends when it changes, and the year when it isn't [now]'s year.
     */
    fun rangeLabel(start: Long, end: Long, now: Long, zone: ZoneId = ZoneId.systemDefault()): String {
        val first = localDate(start, zone)
        val last = localDate(maxOf(start, end - 1), zone)
        val year = localDate(now, zone).year
        val lastText = DateTimeFormatter.ofPattern(if (last.year != year) "EEE d MMM yyyy" else "EEE d MMM", Locale.US).format(last)
        val firstPattern = when {
            first.year != last.year && first.year != year -> "EEE d MMM yyyy"
            first.month != last.month || first.year != last.year -> "EEE d MMM"
            else -> "EEE d"
        }
        return "${DateTimeFormatter.ofPattern(firstPattern, Locale.US).format(first)} – $lastText"
    }

    /**
     * "Tides end Fri 25 Dec 10:00. Save offline for longer." for tides that stop at [end]; for
     * a tide gauge's ([gauge]), which are worked out a year ahead, nothing to save.
     */
    fun endCaption(end: Long, now: Long, official: Boolean, zone: ZoneId = ZoneId.systemDefault(), gauge: Boolean = false): String {
        val at = Instant.ofEpochMilli(end).atZone(zone)
        val pattern = if (at.year != localDate(now, zone).year) "EEE d MMM yyyy HH:mm" else "EEE d MMM HH:mm"
        val text = DateTimeFormatter.ofPattern(pattern, Locale.US).format(at)
        return when {
            official -> "Official tides end $text."
            gauge -> "Tide gauge tides are worked out a year ahead, to $text."
            else -> "Tides end $text. Save offline for longer."
        }
    }

    private fun localDate(millis: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
}
