package au.opendepth.app.tides

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.view.MotionEvent
import android.view.View
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.ui.dpF
import au.opendepth.app.util.DisplayTime
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil
import kotlin.math.floor

/**
 * The tide over a day and a half, or over 3, 5 or 7 days: a smooth curve with
 * high and low water marked, a "now" marker, day and hour labels, and bite times along
 * the bottom. Heights in metres.
 */
class TideGraphView(context: Context) : View(context) {

    var curve: TideCurve? = null
        set(value) { field = value; invalidate() }

    /** Heights in the units chosen in Settings. */
    var heightFormat: NavFormat = NavFormat(NavUnits())
    /** Added to every height (chart datum offset), so the graph matches the readouts. */
    var offsetM: Double = 0.0
        set(value) { field = value; invalidate() }

    var nowMillis: Long = System.currentTimeMillis()

    /** Left edge of the chart; [spanMillis] is shown from here. Defaults to just before now. */
    var windowStartMillis: Long = nowMillis - TideChartSpan.BEFORE_MS
        set(value) { field = value; cursorMillis = null; invalidate() }

    /** How long the chart is: a day and a half for one day, else the whole days shown. */
    var spanMillis: Long = TideChartSpan.ONE_DAY_SPAN_MS
        set(value) { field = value; cursorMillis = null; invalidate() }

    /** Days shown (1, 3, 5 or 7): sets how many ticks and labels there are. */
    var days: Int = 1
        set(value) { field = value; invalidate() }

    /** Sunset-to-sunrise spans, shaded darker. */
    var nights: List<Pair<Long, Long>> = emptyList()
        set(value) { field = value; invalidate() }

    /** Bite times: a thin strip along the bottom (majors taller), a star over the starred ones. */
    var biteWindows: List<BiteTimes.Window> = emptyList()
        set(value) { field = value; invalidate() }

    /** Where the finger is (or was last), shown with its time and height. */
    private var cursorMillis: Long? = null

    /** Told about the time under the finger while dragging. */
    var onScrub: ((timeMillis: Long, heightM: Double) -> Unit)? = null

    private var plotLeft = 0f
    private var plotRight = 0f

    private val d = { v: Float -> context.dpF(v) }
    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CARD }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d(3f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = WATER
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = d(1f)
        color = 0x1FFFFFFF
    }
    private val dayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = d(1f)
        color = 0x40FFFFFF
        pathEffect = DashPathEffect(floatArrayOf(d(4f), d(4f)), 0f)
    }
    private val axisText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(11f)
        color = MUTED
    }
    private val dayText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(12f)
        color = 0xFFE2E8F0.toInt()
        isFakeBoldText = true
    }
    private val markTime = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(12f)
        color = 0xFFF8FAFC.toInt()
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val markHeight = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(11f)
        color = MUTED
        textAlign = Paint.Align.CENTER
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d(2f)
        color = CARD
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
    private val hourFormat = SimpleDateFormat("HH:mm", Locale.US)
    private val dayFormat = SimpleDateFormat("EEE d", Locale.US)

    // Made once and reused on every draw.
    private val cardRect = RectF()
    private val bubbleRect = RectF()
    private val curvePath = Path()
    private val fillPath = Path()
    private val date = Date()

    private fun dateAt(timeMillis: Long): Date = date.apply { time = timeMillis }

    // The window's points, highs and lows, ticks and day names: worked out again only when
    // the window changes, not on every move of a drag.
    private var preparedFor: List<Any>? = null
    private var samples: List<Pair<Long, Double>> = emptyList()
    private var extremes: List<TideExtreme> = emptyList()
    private var ticks: List<TideChartSpan.Tick> = emptyList()
    private var dayLabels: List<TideChartSpan.DayLabel> = emptyList()

    private fun prepare(curve: TideCurve, from: Long, to: Long) {
        // Midnights, day names and times in the zone times are shown in.
        val zone = DisplayTime.zoneId
        val key = listOf(curve, from, to, offsetM, days, zone.id)
        if (key == preparedFor) return
        val n = TideChartSpan.samples(to - from)
        // Evenly along the window, and exactly where the tides start or stop inside it.
        val times = (0..n).map { i -> from + (to - from) * i / n }.toMutableList()
        listOfNotNull(curve.startMillis, curve.endMillis).filter { it > from && it < to }.forEach { times += it }
        times.sort()
        samples = times.mapNotNull { t -> curve.heightAt(t)?.let { t to it + offsetM } }
        extremes = curve.extremes(from, to)
        val timeZone = TimeZone.getTimeZone(zone)
        listOf(hourFormat, dayFormat, cursorFormat).forEach { it.timeZone = timeZone }
        ticks = TideChartSpan.ticks(from, to, days, zone)
        dayLabels = if (days > 1) TideChartSpan.dayLabels(from, to, days, zone) else emptyList()
        preparedFor = key
    }

    /** Top and bottom of the plot area, leaving room for labels around it. */
    private fun plotTop() = d(46f)
    private fun plotBottom(viewHeight: Float) = viewHeight - d(62f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        setMeasuredDimension(w, d(250f).toInt())
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // The fill's fade spans the plot area, which only changes with the view's size.
        fillPaint.shader = LinearGradient(0f, plotTop(), 0f, plotBottom(h.toFloat()), 0x6638BDF8, 0x0838BDF8, Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        val width = width.toFloat()
        val height = height.toFloat()
        cardRect.set(0f, 0f, width, height)
        canvas.drawRoundRect(cardRect, d(14f), d(14f), cardPaint)
        val curve = curve ?: return
        val from = windowStartMillis
        val to = windowStartMillis + spanMillis
        prepare(curve, from, to)
        val samples = samples
        if (samples.size < 2) return

        // Plot area, leaving room for labels around it.
        val left = d(36f)
        val right = width - d(12f)
        plotLeft = left
        plotRight = right
        val top = plotTop()
        val bottom = plotBottom(height)
        val minH = floor(samples.minOf { it.second } * 2) / 2
        val maxH = ceil(samples.maxOf { it.second } * 2) / 2
        val range = (maxH - minH).coerceAtLeast(0.5)
        fun x(t: Long) = left + (t - from).toFloat() / (to - from) * (right - left)
        fun y(v: Double) = top + ((maxH - v) / range * (bottom - top)).toFloat()

        // Night, behind everything else.
        for ((dusk, dawn) in nights) {
            if (dawn <= from || dusk >= to) continue
            canvas.drawRect(x(maxOf(dusk, from)), top - d(6f), x(minOf(dawn, to)), bottom, nightPaint)
        }

        // Bite times along the bottom of the plot, under the curve.
        for (w in biteWindows) {
            if (w.endMillis <= from || w.startMillis >= to) continue
            val stripTop = bottom - d(if (w.major) 6f else 3f)
            canvas.drawRect(x(maxOf(w.startMillis, from)), stripTop, x(minOf(w.endMillis, to)), bottom, bitePaint)
            if (w.star && w.centreMillis in from..to) drawStar(canvas, x(w.centreMillis), stripTop - d(6f), d(4.5f))
        }

        // Height lines every half metre (whole metres for big tides), labelled at the left.
        val step = heightFormat.tideChartStep(range)
        val perMetre = heightFormat.tideUnitsPerMetre()
        var level = ceil(minH * perMetre / step - 1e-6) * step
        while (level / perMetre <= maxH + 1e-6) {
            val lineY = y(level / perMetre)
            canvas.drawLine(left, lineY, right, lineY, gridPaint)
            canvas.drawText(String.format(Locale.US, if (step < 1) "%.1f" else "%.0f", level + 0.0), d(8f), lineY + d(4f), axisText)
            level += step
        }

        // Midnights (dashed) and ticks along the bottom: for one day, 6-hourly with the
        // day's name at its midnight; for more, 12-hourly or none, each day's name in its middle.
        val oneDay = days <= 1
        for (tick in ticks) {
            val t = tick.timeMillis
            if (tick.midnight) {
                // Midnight: a dashed line, and the new day's name in the time row.
                canvas.drawLine(x(t), top - d(6f), x(t), bottom, dayPaint)
                if (oneDay && kotlin.math.abs(x(t) - x(nowMillis)) > d(30f)) {
                    val label = dayFormat.format(dateAt(t))
                    canvas.drawText(label, (x(t) - dayText.measureText(label) / 2).coerceIn(left, right - dayText.measureText(label)), bottom + d(52f), dayText)
                }
            } else if (!oneDay) {
                canvas.drawLine(x(t), top - d(6f), x(t), bottom, gridPaint)
            } else if (kotlin.math.abs(x(t) - x(nowMillis)) > d(26f)) {
                // On their own row below the low-water labels; NOW takes the slot it falls in.
                val label = String.format(Locale.US, "%02d:00", tick.hour)
                canvas.drawText(label, x(t) - axisText.measureText(label) / 2, bottom + d(52f), axisText)
            }
        }
        val nowShown = nowMillis in from..to && curve.heightAt(nowMillis) != null
        val nowLabelX = x(nowMillis).coerceIn(left + d(14f), right - d(14f))
        val nowLabelHalf = nowText.measureText("NOW") / 2
        for (day in dayLabels) {
            // Moved aside within its day to keep clear of NOW, or left out when there's no room.
            val w = dayText.measureText(day.text)
            val lx = TideChartSpan.placeLabel(
                w, x(day.startMillis), x(day.endMillis),
                if (nowShown) nowLabelX - nowLabelHalf else null,
                if (nowShown) nowLabelX + nowLabelHalf else null,
                d(6f)
            ) ?: continue
            canvas.drawText(day.text, lx, bottom + d(52f), dayText)
        }

        // The curve, with a soft fill below it.
        val path = curvePath.apply { reset() }
        samples.forEachIndexed { i, (t, v) -> if (i == 0) path.moveTo(x(t), y(v)) else path.lineTo(x(t), y(v)) }
        val fill = fillPath.apply {
            set(path)
            lineTo(x(samples.last().first), bottom)
            lineTo(x(samples.first().first), bottom)
            close()
        }
        canvas.drawPath(fill, fillPaint)
        canvas.drawPath(path, linePaint)

        // High and low water: a dot each, and its label as room allows: time and height for
        // one day, the time for three, none for more (the list and a drag give them).
        val marks = TideChartSpan.marks(days)
        val labelled = labelled(marks, left, right) { x(it) }
        extremes.forEachIndexed { i, e ->
            val v = e.heightM + offsetM
            val cx = x(e.timeMillis)
            val cy = y(v)
            dotPaint.color = if (e.isHigh) HIGH else LOW
            canvas.drawCircle(cx, cy, d(5f), dotPaint)
            canvas.drawCircle(cx, cy, d(5f), dotRing)
            if (!labelled[i]) return@forEachIndexed
            val lx = cx.coerceIn(left + d(22f), right - d(22f))
            val time = hourFormat.format(dateAt(e.timeMillis))
            if (marks == TideChartSpan.Marks.TIME) {
                canvas.drawText(time, lx, if (e.isHigh) cy - d(10f) else cy + d(21f), markTime)
                return@forEachIndexed
            }
            val metres = heightFormat.tideMark(v)
            if (e.isHigh) {
                canvas.drawText(time, lx, cy - d(22f), markTime)
                canvas.drawText(metres, lx, cy - d(9f), markHeight)
            } else {
                canvas.drawText(time, lx, cy + d(21f), markTime)
                canvas.drawText(metres, lx, cy + d(34f), markHeight)
            }
        }

        // Now, when it's on this chart.
        val nx = x(nowMillis)
        if (nowShown) curve.heightAt(nowMillis)?.let { h ->
            val ny = y(h + offsetM)
            canvas.drawLine(nx, top - d(4f), nx, bottom, nowLine)
            dotPaint.color = NOW
            canvas.drawCircle(nx, ny, d(6f), dotPaint)
            canvas.drawCircle(nx, ny, d(6f), dotRing)
            canvas.drawText("NOW", nowLabelX, bottom + d(52f), nowText)
        }

        cursorMillis?.let { t ->
            val h = curve.heightAt(t) ?: return@let
            val rate = curve.rateMPerHour(t) ?: 0.0
            val arrow = if (rate > 0.02) "▲" else if (rate < -0.02) "▼" else "■"
            val bite = BiteTimes.inside(biteWindows, t)?.let(BiteTimes::label)
            drawCursor(canvas, x(t), y(h + offsetM), top, bottom, "${cursorFormat.format(dateAt(t))}   ${heightFormat.tideHeight(h + offsetM)} $arrow", bite)
        }
    }

    /** A small five-point star centred at [cx]/[cy], [r] to its points. */
    private fun drawStar(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val path = starPath.apply { reset() }
        for (i in 0 until 10) {
            val radius = if (i % 2 == 0) r else r * 0.45f
            val angle = -Math.PI / 2 + i * Math.PI / 5
            val px = cx + (radius * kotlin.math.cos(angle)).toFloat()
            val py = cy + (radius * kotlin.math.sin(angle)).toFloat()
            if (i == 0) path.moveTo(px, py) else path.lineTo(px, py)
        }
        path.close()
        canvas.drawPath(path, starPaint)
    }

    /**
     * Which highs and lows get a label: those still to come (a past one's would crowd the
     * NOW marker), unless it would overlap the last one labelled on the same side.
     */
    private fun labelled(marks: TideChartSpan.Marks, left: Float, right: Float, x: (Long) -> Float): BooleanArray {
        val shown = BooleanArray(extremes.size)
        if (marks == TideChartSpan.Marks.NONE) return shown
        for (high in listOf(true, false)) {
            val side = extremes.indices.filter { extremes[it].isHigh == high && extremes[it].timeMillis >= nowMillis }
            val lefts = FloatArray(side.size)
            val rights = FloatArray(side.size)
            side.forEachIndexed { k, i ->
                val e = extremes[i]
                val lx = x(e.timeMillis).coerceIn(left + d(22f), right - d(22f))
                var w = markTime.measureText(hourFormat.format(dateAt(e.timeMillis)))
                if (marks == TideChartSpan.Marks.TIME_AND_HEIGHT) w = maxOf(w, markHeight.measureText(heightFormat.tideMark(e.heightM + offsetM)))
                lefts[k] = lx - w / 2
                rights[k] = lx + w / 2
            }
            val keep = TideChartSpan.thin(lefts, rights, d(4f))
            side.forEachIndexed { k, i -> shown[i] = keep[k] }
        }
        return shown
    }

    /** The finger's line and dot, and its readout; [extra] ("major bite time") after it, or below when there's no room. */
    private fun drawCursor(canvas: Canvas, x: Float, y: Float, top: Float, bottom: Float, label: String, extra: String? = null) {
        canvas.drawLine(x, top - d(4f), x, bottom, cursorLine)
        dotPaint.color = 0xFFFFFFFF.toInt()
        canvas.drawCircle(x, y, d(6f), dotPaint)
        canvas.drawCircle(x, y, d(6f), dotRing)
        val oneLine = extra?.let { "$label · $it" } ?: label
        val room = width - d(8f)
        if (extra == null || bubbleText.measureText(oneLine) + d(16f) <= room) {
            val w = bubbleText.measureText(oneLine) + d(16f)
            val bx = (x - w / 2).coerceIn(d(4f), width - w - d(4f))
            val rect = bubbleRect.apply { set(bx, d(4f), bx + w, d(28f)) }
            canvas.drawRoundRect(rect, d(8f), d(8f), bubblePaint)
            canvas.drawText(oneLine, rect.centerX(), rect.bottom - d(7f), bubbleText)
            return
        }
        // Two lines, still above the plot.
        val w = maxOf(bubbleText.measureText(label), bubbleSmall.measureText(extra)) + d(16f)
        val bx = (x - w / 2).coerceIn(d(4f), width - w - d(4f))
        val rect = bubbleRect.apply { set(bx, d(2f), bx + w, d(42f)) }
        canvas.drawRoundRect(rect, d(8f), d(8f), bubblePaint)
        canvas.drawText(label, rect.centerX(), rect.top + d(17f), bubbleText)
        canvas.drawText(extra, rect.centerX(), rect.bottom - d(6f), bubbleSmall)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val curve = curve ?: return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                // Keep the scrolling panel from taking the drag.
                parent?.requestDisallowInterceptTouchEvent(true)
                if (plotRight <= plotLeft) return true
                val span = spanMillis
                val fraction = ((event.x - plotLeft) / (plotRight - plotLeft)).coerceIn(0f, 1f)
                val t = windowStartMillis + (span * fraction).toLong()
                cursorMillis = t
                curve.heightAt(t)?.let { onScrub?.invoke(t, it + offsetM) }
                invalidate()
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private val nightPaint = Paint().apply { color = 0x73000000 }
    private val cursorLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = d(1.5f)
        color = 0xCCFFFFFF.toInt()
    }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFF8FAFC.toInt() }
    private val bubbleText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(13f)
        color = 0xFF0F1A27.toInt()
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }
    private val cursorFormat = SimpleDateFormat("EEE HH:mm", Locale.US)
    private val bubbleSmall = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(12f)
        color = 0xFF0F1A27.toInt()
        textAlign = Paint.Align.CENTER
    }
    private val bitePaint = Paint().apply { color = BITE_STRIP }
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = BITE_STAR }
    private val starPath = Path()

    private companion object {
        const val CARD = 0xFF0F1A27.toInt()
        const val WATER = 0xFF38BDF8.toInt()
        const val HIGH = 0xFF38BDF8.toInt()
        const val LOW = 0xFF94A3B8.toInt()
        const val NOW = 0xFFFFB020.toInt()
        const val MUTED = 0xFF94A3B8.toInt()
        /** Bite times: one pale moonlight colour, faint for the strip. */
        const val BITE_STRIP = 0x59E2E8F0
        const val BITE_STAR = 0xD9E2E8F0.toInt()
    }
}
