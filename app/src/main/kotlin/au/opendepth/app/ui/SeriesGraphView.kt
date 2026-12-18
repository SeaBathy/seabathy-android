package au.opendepth.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import androidx.core.graphics.withClip
import androidx.core.graphics.withTranslation
import au.opendepth.app.tides.TideChartSpan
import au.opendepth.app.util.DisplayTime
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Up to two series over time at one place, drawn like the tide chart ([au.opendepth.app.tides.TideGraphView]):
 * the same card, grid, night shading, day and hour labels and NOW marker. Line 1 is on the
 * left scale in the tide's water colour, line 2 on the right scale in one other colour; each is
 * solid up to now and dashed after it (the forecast). Small arrows along the top show where the
 * current or wind goes. Drag along it to read any time ([onScrub]). Values are in the units
 * shown; times in the zone times are shown in ([DisplayTime]).
 */
class SeriesGraphView(context: Context) : View(context) {

    /** One line: a value at each of [times] (NaN where unknown). */
    class Line(
        /** "Wind, kn": named over the scale it is read against. */
        val label: String,
        val times: LongArray,
        val values: DoubleArray,
        /** A fainter line on the same scale (the wind's gusts). */
        val faint: DoubleArray? = null,
        /** Where each arrow along the top points, degrees true; null for none. */
        val arrows: DoubleArray? = null
    )

    var line1: Line? = null
        set(value) { field = value; changed() }
    var line2: Line? = null
        set(value) { field = value; changed() }

    var windowStartMillis: Long = 0L
        set(value) { field = value; changed() }
    var windowEndMillis: Long = 0L
        set(value) { field = value; changed() }

    var nowMillis: Long = System.currentTimeMillis()
        set(value) { field = value; invalidate() }

    /** Days shown (1, 3 or 7): sets the ticks and the day labels, as on the tide chart. */
    var days: Int = 1
        set(value) { field = value; changed() }

    /** Sunset-to-sunrise spans, shaded darker. */
    var nights: List<Pair<Long, Long>> = emptyList()
        set(value) { field = value; invalidate() }

    /** Told the time under the finger while dragging. */
    var onScrub: ((timeMillis: Long) -> Unit)? = null

    /** Where the finger is (or was last). */
    private var cursorMillis: Long? = null

    private fun changed() {
        cursorMillis = null
        preparedFor = null
        invalidate()
    }

    private val d = { v: Float -> context.dpF(v) }

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CARD }
    private val nightPaint = Paint().apply { color = NIGHT }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = d(1f)
        color = 0x1FFFFFFF
    }
    private val dayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = d(1f)
        color = 0x40FFFFFF
        pathEffect = DashPathEffect(floatArrayOf(d(4f), d(4f)), 0f)
    }
    private val axisText = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = d(11f) }
    private val legendText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(12f)
        isFakeBoldText = true
    }
    private val timeText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(11f)
        color = MUTED
    }
    private val dayText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(12f)
        color = 0xFFE2E8F0.toInt()
        isFakeBoldText = true
    }
    private val solidPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d(2.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dashedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d(2.5f)
        strokeJoin = Paint.Join.ROUND
        pathEffect = DashPathEffect(floatArrayOf(d(7f), d(5f)), 0f)
    }
    private val faintSolid = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d(1.5f)
        strokeJoin = Paint.Join.ROUND
    }
    private val faintDashed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d(1.5f)
        strokeJoin = Paint.Join.ROUND
        pathEffect = DashPathEffect(floatArrayOf(d(5f), d(5f)), 0f)
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d(1.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val nowLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = d(2f)
        color = NOW
    }
    private val nowText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(11f)
        color = NOW
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val cursorLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = d(1.5f)
        color = 0xCCFFFFFF.toInt()
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d(2f)
        color = CARD
    }

    // Made once and reused on every draw.
    private val cardRect = RectF()
    private val pastPath = Path()
    private val futurePath = Path()
    private val arrowPath = Path()

    // Scales, ticks and arrow places: worked out again only when what is drawn changes, not on every move of a drag.
    private var preparedFor: List<Any?>? = null
    private var scale1: SeriesScale.Scale? = null
    private var scale2: SeriesScale.Scale? = null
    private var ticks: List<TideChartSpan.Tick> = emptyList()
    private var dayLabels: List<TideChartSpan.DayLabel> = emptyList()
    private var midnightLabels: List<String> = emptyList()
    private var arrows1: IntArray = IntArray(0)
    private var arrows2: IntArray = IntArray(0)

    private fun prepare(from: Long, to: Long, plotWidth: Float) {
        val zone = DisplayTime.zoneId
        val key = listOf(line1, line2, from, to, days, zone.id, plotWidth)
        if (key == preparedFor) return
        scale1 = line1?.let { SeriesScale.of(it.times, from, to, it.values, it.faint) }
        scale2 = line2?.let { SeriesScale.of(it.times, from, to, it.values, it.faint) }
        ticks = TideChartSpan.ticks(from, to, days, zone)
        dayLabels = if (days > 1) TideChartSpan.dayLabels(from, to, days, zone) else emptyList()
        midnightLabels = ticks.map { if (it.midnight) DisplayTime.format("EEE d", it.timeMillis) else "" }
        arrows1 = arrowPlaces(line1, from, to, plotWidth)
        arrows2 = arrowPlaces(line2, from, to, plotWidth)
        preparedFor = key
    }

    /** Which of [line]'s times get an arrow: every 3 hours on the clock shown, or every 6, 12 or 24 when they'd crowd. */
    private fun arrowPlaces(line: Line?, from: Long, to: Long, plotWidth: Float): IntArray {
        val dirs = line?.arrows ?: return IntArray(0)
        if (to <= from || plotWidth <= 0f) return IntArray(0)
        var hours = 3
        while (hours < 24 && hours * HOUR_MS * plotWidth / (to - from) < d(16f)) hours *= 2
        return SeriesScale.arrowPlaces(line.times, dirs, from, to, hours * HOUR_MS, DisplayTime.zoneId).toIntArray()
    }

    /** Top and bottom of the plot, leaving room for the names, arrows and times around it. */
    private fun plotTop() = d(58f)
    private fun plotBottom(viewHeight: Float) = viewHeight - d(30f)
    private fun plotLeft() = d(40f)
    private fun plotRight(viewWidth: Float) = viewWidth - if (line2 != null) d(40f) else d(14f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), d(240f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val width = width.toFloat()
        val height = height.toFloat()
        cardRect.set(0f, 0f, width, height)
        canvas.drawRoundRect(cardRect, d(14f), d(14f), cardPaint)
        val from = windowStartMillis
        val to = windowEndMillis
        if (to <= from || (line1 == null && line2 == null)) return
        val left = plotLeft()
        val right = plotRight(width)
        val top = plotTop()
        val bottom = plotBottom(height)
        prepare(from, to, right - left)
        fun x(t: Long) = left + (t - from).toFloat() / (to - from) * (right - left)

        // Night, behind everything else.
        for ((dusk, dawn) in nights) {
            if (dawn <= from || dusk >= to) continue
            canvas.drawRect(x(maxOf(dusk, from)), top - d(4f), x(minOf(dawn, to)), bottom, nightPaint)
        }

        // Each line's name over its scale, in its colour.
        line1?.let {
            legendText.color = LINE_1
            legendText.textAlign = Paint.Align.LEFT
            canvas.drawText(it.label, d(10f), d(18f), legendText)
        }
        line2?.let {
            legendText.color = LINE_2
            legendText.textAlign = Paint.Align.RIGHT
            canvas.drawText(it.label, width - d(10f), d(18f), legendText)
        }

        // Level lines on line 1's scale (line 2's when it is alone), labelled at the left; line 2's levels at the right.
        val gridScale = scale1 ?: scale2
        gridScale?.let { s ->
            axisText.color = if (scale1 != null) LINE_1_TEXT else LINE_2_TEXT
            axisText.textAlign = Paint.Align.LEFT
            forLevels(s) { v ->
                val ly = yOf(v, s, top, bottom)
                canvas.drawLine(left, ly, right, ly, gridPaint)
                canvas.drawText(SeriesScale.label(v, s.step), d(6f), ly + d(4f), axisText)
            }
        }
        if (scale1 != null) scale2?.let { s ->
            axisText.color = LINE_2_TEXT
            axisText.textAlign = Paint.Align.RIGHT
            forLevels(s) { v -> canvas.drawText(SeriesScale.label(v, s.step), width - d(6f), yOf(v, s, top, bottom) + d(4f), axisText) }
        }

        // Midnights (dashed) and the times along the bottom: for one day, 6-hourly with the day's name at
        // its midnight; for more, each day's name in its middle.
        val oneDay = days <= 1
        val nowShown = nowMillis in from..to
        val nowX = x(nowMillis)
        ticks.forEachIndexed { i, tick ->
            val tx = x(tick.timeMillis)
            if (tick.midnight) canvas.drawLine(tx, top - d(4f), tx, bottom, dayPaint)
            else if (!oneDay) canvas.drawLine(tx, top - d(4f), tx, bottom, gridPaint)
            if (!oneDay || (nowShown && abs(tx - nowX) < d(30f))) return@forEachIndexed
            val label = if (tick.midnight) midnightLabels[i] else String.format(Locale.US, "%02d:00", tick.hour)
            val paint = if (tick.midnight) dayText else timeText
            val w = paint.measureText(label)
            canvas.drawText(label, (tx - w / 2).coerceIn(left, right - w), bottom + d(18f), paint)
        }
        val nowLabelX = nowX.coerceIn(left + d(14f), right - d(14f))
        val nowHalf = nowText.measureText("NOW") / 2
        for (day in dayLabels) {
            val w = dayText.measureText(day.text)
            val lx = TideChartSpan.placeLabel(
                w, x(day.startMillis), x(day.endMillis),
                if (nowShown) nowLabelX - nowHalf else null, if (nowShown) nowLabelX + nowHalf else null, d(6f)
            ) ?: continue
            canvas.drawText(day.text, lx, bottom + d(18f), dayText)
        }

        // The lines, kept inside the plot: line 2 under line 1, each with its faint line under it.
        canvas.withClip(left, top - d(4f), right, bottom + d(2f)) {
            line2?.let { l -> scale2?.let { s -> drawLine(this, l, s, LINE_2, from, to, top, bottom, ::x) } }
            line1?.let { l -> scale1?.let { s -> drawLine(this, l, s, LINE_1, from, to, top, bottom, ::x) } }
        }

        // Arrows along the top: line 1's above line 2's.
        var row = d(32f)
        if (arrows1.isNotEmpty()) {
            drawArrows(canvas, line1!!, arrows1, LINE_1, row, ::x)
            row += d(15f)
        }
        if (arrows2.isNotEmpty()) drawArrows(canvas, line2!!, arrows2, LINE_2, row, ::x)

        if (nowShown) {
            canvas.drawLine(nowX, top - d(4f), nowX, bottom, nowLine)
            canvas.drawText("NOW", nowLabelX, bottom + d(18f), nowText)
        }

        cursorMillis?.let { t ->
            val cx = x(t)
            canvas.drawLine(cx, top - d(4f), cx, bottom, cursorLine)
            line2?.let { l -> scale2?.let { s -> dot(canvas, cx, SeriesScale.valueAt(l.times, l.values, t), s, LINE_2, top, bottom) } }
            line1?.let { l -> scale1?.let { s -> dot(canvas, cx, SeriesScale.valueAt(l.times, l.values, t), s, LINE_1, top, bottom) } }
        }
    }

    private inline fun forLevels(s: SeriesScale.Scale, draw: (Double) -> Unit) {
        val count = ((s.max - s.min) / s.step + 0.5).toInt()
        for (k in 0..count) draw(s.min + k * s.step)
    }

    private fun yOf(v: Double, s: SeriesScale.Scale, top: Float, bottom: Float): Float =
        top + ((s.max - v) / (s.max - s.min) * (bottom - top)).toFloat()

    private fun dot(canvas: Canvas, cx: Float, v: Double, s: SeriesScale.Scale, colour: Int, top: Float, bottom: Float) {
        if (!v.isFinite()) return
        dotPaint.color = colour
        val cy = yOf(v, s, top, bottom).coerceIn(top, bottom)
        canvas.drawCircle(cx, cy, d(5f), dotPaint)
        canvas.drawCircle(cx, cy, d(5f), dotRing)
    }

    /** [line] solid up to now and dashed after it, its faint line likewise; gaps where nothing is known. */
    private fun drawLine(
        canvas: Canvas, line: Line, s: SeriesScale.Scale, colour: Int, from: Long, to: Long,
        top: Float, bottom: Float, x: (Long) -> Float
    ) {
        line.faint?.let { faint ->
            faintSolid.color = colour and 0x00FFFFFF or FAINT_ALPHA
            faintDashed.color = faintSolid.color
            drawSplit(canvas, line.times, faint, s, from, to, top, bottom, x, faintSolid, faintDashed)
        }
        solidPaint.color = colour
        dashedPaint.color = colour
        drawSplit(canvas, line.times, line.values, s, from, to, top, bottom, x, solidPaint, dashedPaint)
    }

    private fun drawSplit(
        canvas: Canvas, times: LongArray, values: DoubleArray, s: SeriesScale.Scale, from: Long, to: Long,
        top: Float, bottom: Float, x: (Long) -> Float, solid: Paint, dashed: Paint
    ) {
        val now = nowMillis
        val split = SeriesScale.splitAtNow(times, now)
        pastPath.reset()
        futurePath.reset()
        // Solid up to the last point at or before now.
        val pen = segments(pastPath, times, values, 0, split.lastPast, false, s, from, to, top, bottom, x)
        // The step now falls in: solid to now, dashed from it.
        var bridged = false
        val a = split.lastPast
        val b = split.firstFuture
        if (a >= 0 && b < times.size && a != b && values[a].isFinite() && values[b].isFinite() && times[b] >= from && times[a] <= to) {
            val f = (now - times[a]).toDouble() / (times[b] - times[a])
            val xm = x(now)
            val ym = yOf(values[a] + (values[b] - values[a]) * f, s, top, bottom)
            if (!pen) pastPath.moveTo(x(times[a]), yOf(values[a], s, top, bottom))
            pastPath.lineTo(xm, ym)
            futurePath.moveTo(xm, ym)
            futurePath.lineTo(x(times[b]), yOf(values[b], s, top, bottom))
            bridged = true
        }
        // Dashed from the first point at or after now.
        segments(futurePath, times, values, b, times.size - 1, bridged, s, from, to, top, bottom, x)
        canvas.drawPath(pastPath, solid)
        canvas.drawPath(futurePath, dashed)
    }

    /**
     * Adds the steps between points [first] and [last] of [values] to [path], lifting the pen over
     * gaps and outside [from]..[to]; [pen] says it is already at point [first]. Returns whether it
     * ends there with the pen down.
     */
    private fun segments(
        path: Path, times: LongArray, values: DoubleArray, first: Int, last: Int, pen: Boolean,
        s: SeriesScale.Scale, from: Long, to: Long, top: Float, bottom: Float, x: (Long) -> Float
    ): Boolean {
        var down = pen
        var i = maxOf(first, 0)
        while (i < last) {
            val t0 = times[i]
            val t1 = times[i + 1]
            val v0 = values[i]
            val v1 = values[i + 1]
            if (!v0.isFinite() || !v1.isFinite() || t1 < from || t0 > to) {
                down = false
            } else {
                if (!down) path.moveTo(x(t0), yOf(v0, s, top, bottom))
                path.lineTo(x(t1), yOf(v1, s, top, bottom))
                down = true
            }
            i++
        }
        return down
    }

    /** A small arrow at each of [places], pointing where [line]'s arrows say (north up). */
    private fun drawArrows(canvas: Canvas, line: Line, places: IntArray, colour: Int, rowY: Float, x: (Long) -> Float) {
        val dirs = line.arrows ?: return
        arrowPaint.color = colour
        val h = d(5f)
        val w = d(3f)
        arrowPath.reset()
        arrowPath.moveTo(0f, h)
        arrowPath.lineTo(0f, -h)
        arrowPath.moveTo(-w, -h + w)
        arrowPath.lineTo(0f, -h)
        arrowPath.lineTo(w, -h + w)
        for (i in places) {
            canvas.withTranslation(x(line.times[i]), rowY) {
                rotate(dirs[i].toFloat())
                drawPath(arrowPath, arrowPaint)
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val from = windowStartMillis
        val to = windowEndMillis
        if (to <= from || (line1 == null && line2 == null)) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                // Keep the scrolling panel from taking the drag.
                parent?.requestDisallowInterceptTouchEvent(true)
                val left = plotLeft()
                val right = plotRight(width.toFloat())
                if (right <= left) return true
                val fraction = ((event.x - left) / (right - left)).coerceIn(0f, 1f)
                val t = SeriesScale.snap(from + ((to - from) * fraction).toLong(), SNAP_MS).coerceIn(from, to)
                if (t != cursorMillis) {
                    cursorMillis = t
                    onScrub?.invoke(t)
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                performClick()
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    /** A tap reads the time under it, like a drag; nothing else happens. */
    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private companion object {
        const val HOUR_MS = 3_600_000L
        /** The finger's time goes in quarter hours. */
        const val SNAP_MS = 15 * 60_000L
        const val CARD = 0xFF0F1A27.toInt()
        const val NIGHT = 0x73000000
        /** The tide chart's water colour. */
        const val LINE_1 = 0xFF38BDF8.toInt()
        const val LINE_2 = 0xFFC4B5FD.toInt()
        const val LINE_1_TEXT = 0xFF7DD3FC.toInt()
        const val LINE_2_TEXT = 0xFFDDD6FE.toInt()
        const val NOW = 0xFFFFB020.toInt()
        const val MUTED = 0xFF94A3B8.toInt()
        const val FAINT_ALPHA = 0x73000000
    }
}

/**
 * The graph's scales and its reading between points. Pure Kotlin, unit-tested.
 */
object SeriesScale {

    /** A scale from [min] to [max] with a level line every [step]. */
    data class Scale(val min: Double, val max: Double, val step: Double)

    /** At most this many steps up a scale. */
    const val MAX_STEPS = 5

    private val NICE = doubleArrayOf(1.0, 2.0, 2.5, 5.0)

    /**
     * The scale for the values of [series] at [times] in [from]..[to] (and the points either side,
     * which the line runs to): null when none is known.
     */
    fun of(times: LongArray, from: Long, to: Long, vararg series: DoubleArray?): Scale? {
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (values in series) {
            if (values == null) continue
            for (i in times.indices) {
                val inside = times[i] in from..to ||
                    (i + 1 < times.size && times[i] < from && times[i + 1] > from) ||
                    (i > 0 && times[i] > to && times[i - 1] < to)
                if (!inside) continue
                val v = values[i]
                if (!v.isFinite()) continue
                lo = minOf(lo, v)
                hi = maxOf(hi, v)
            }
        }
        return if (lo > hi) null else nice(lo, hi)
    }

    /**
     * A scale with round steps (1, 2, 2.5 or 5 times a power of ten) covering [lo]..[hi] in at most
     * [maxSteps] steps. A flat series gets a little room either side (not below zero when it is 0 or more).
     */
    fun nice(lo: Double, hi: Double, maxSteps: Int = MAX_STEPS): Scale {
        var a = lo
        var b = hi
        if (b - a < 1e-9) {
            val pad = max(0.5, abs(a) * 0.1)
            if (a == 0.0) b = 1.0 else {
                val wasPositive = a >= 0
                a -= pad
                b += pad
                if (wasPositive && a < 0) a = 0.0
            }
        }
        var exponent = floor(log10((b - a) / maxSteps)).toInt() - 1
        while (true) {
            val power = 10.0.pow(exponent)
            for (m in NICE) {
                val step = m * power
                val first = floor(a / step + 1e-9)
                val last = ceil(b / step - 1e-9)
                if (last - first <= maxSteps) return Scale(clean(first * step), clean(last * step), clean(step))
            }
            exponent++
        }
    }

    /** Rounds away float dust (0.30000000000000004 to 0.3). */
    private fun clean(v: Double): Double = (v * 1e9).roundToLong() / 1e9

    /** A level's label: as many decimals as the step needs, never "-0". */
    fun label(value: Double, step: Double): String {
        val decimals = (0..2).firstOrNull { d -> 10.0.pow(d).let { abs(step * it - Math.rint(step * it)) < 1e-9 } } ?: 3
        val text = String.format(Locale.US, "%.${decimals}f", value + 0.0)
        return if (text.trimStart('-').all { it == '0' || it == '.' }) text.trimStart('-') else text
    }

    /** Where now falls: the last of [times] at or before it, and the first at or after it (-1 and size when none). */
    data class Split(val lastPast: Int, val firstFuture: Int)

    fun splitAtNow(times: LongArray, now: Long): Split {
        var lastPast = -1
        var firstFuture = times.size
        for (i in times.indices) {
            if (times[i] <= now) lastPast = i
            if (times[i] >= now && firstFuture == times.size) firstFuture = i
        }
        return Split(lastPast, firstFuture)
    }

    /** The value at [time], blended between the points either side; NaN outside them or beside a gap. */
    fun valueAt(times: LongArray, values: DoubleArray, time: Long): Double {
        if (times.isEmpty() || time < times.first() || time > times.last()) return Double.NaN
        var lo = 0
        var hi = times.size - 1
        while (hi - lo > 1) {
            val mid = (lo + hi) ushr 1
            if (times[mid] <= time) lo = mid else hi = mid
        }
        if (times[lo] == time) return values[lo]
        if (times[hi] == time) return values[hi]
        val a = values[lo]
        val b = values[hi]
        if (!a.isFinite() || !b.isFinite()) return Double.NaN
        return a + (b - a) * (time - times[lo]).toDouble() / (times[hi] - times[lo])
    }

    /** [time] to the nearest [stepMs]. */
    fun snap(time: Long, stepMs: Long): Long = Math.floorDiv(time + stepMs / 2, stepMs) * stepMs

    /**
     * Which of the hourly [times] in [from]..[to] get a direction arrow: the first in each [everyMs]
     * on the clock of [zone] (00:00, 03:00, ...), where [directions] is known. In zones a half or
     * quarter hour off UTC (Adelaide, Darwin) the hours fall at :30 or :45 on the clock, so the
     * first point in each stretch is taken rather than one exactly on it.
     */
    fun arrowPlaces(times: LongArray, directions: DoubleArray, from: Long, to: Long, everyMs: Long, zone: ZoneId): List<Int> {
        val rules = zone.rules
        val out = ArrayList<Int>()
        for (i in times.indices) {
            val t = times[i]
            if (t < from || t > to || !directions[i].isFinite()) continue
            val local = t + rules.getOffset(Instant.ofEpochMilli(t)).totalSeconds * 1000L
            if (Math.floorMod(local, everyMs) < HOUR_MS) out += i
        }
        return out
    }

    private const val HOUR_MS = 3_600_000L
}
