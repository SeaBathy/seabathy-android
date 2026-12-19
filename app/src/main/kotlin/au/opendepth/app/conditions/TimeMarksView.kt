package au.opendepth.app.conditions

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.widget.SeekBar
import kotlin.math.abs

/**
 * The thin strip under the sea conditions time bar ([slider]), lined up with its thumb: the hours
 * gone darker, a tick at now, a tick at each midnight with the day's name, the forecast's end, and
 * a small diamond on the day of each satellite picture saved (tap one: [onSatelliteTapped]).
 * Drawn from a [TimeLine]; nothing is allocated while drawing.
 */
// Made in code only, beside its slider.
@SuppressLint("ViewConstructor")
class TimeMarksView(
    context: Context,
    private val slider: SeekBar,
    private val accent: Int,
    private val textColour: Int,
    private val onSatelliteTapped: (List<TimeLine.Mark>) -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density
    private var line: TimeLine? = null
    private var marks: List<TimeLine.Mark> = emptyList()

    private val pastPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PAST; strokeWidth = 3 * density }
    private val aheadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = AHEAD; strokeWidth = 3 * density }
    private val nowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent; strokeWidth = 2 * density }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = textColour; strokeWidth = 1 * density; alpha = 160 }
    private val endPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = textColour; strokeWidth = 1.5f * density }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = textColour; textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 7.5f, resources.displayMetrics) }
    private val diamondPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SATELLITE; style = Paint.Style.FILL }
    private val diamond = Path()

    init {
        contentDescription = "Time bar marks: days, now and satellite dates"
    }

    /** What to draw: [line] and its [marks] ([TimeLine.marks]). */
    fun show(line: TimeLine?, marks: List<TimeLine.Mark>) {
        if (line === this.line && marks == this.marks) return
        this.line = line
        this.marks = marks
        invalidate()
    }

    /** Where [position] (in bar places) is across the view: as the slider puts its thumb. */
    private fun xOf(position: Double, places: Int): Float {
        val left = slider.paddingLeft.toFloat()
        val width = (width - slider.paddingLeft - slider.paddingRight).toFloat()
        return if (places <= 1) left else left + (width * position / (places - 1)).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        val l = line ?: return
        val places = l.times.size
        if (places == 0) return
        val h = height.toFloat()
        val barY = 1.5f * density
        val nowX = l.position(l.nowMillis)?.let { xOf(it, places) }
        val startX = xOf(0.0, places)
        val endX = xOf((places - 1).toDouble(), places)
        // The hours gone darker than those to come.
        val split = nowX ?: if (l.nowMillis > l.endMillis) endX else startX
        if (split > startX) canvas.drawLine(startX, barY, split, barY, pastPaint)
        if (endX > split) canvas.drawLine(split, barY, endX, barY, aheadPaint)
        var lastLabelEnd = -1f
        for (m in marks) {
            val x = l.position(m.millis)?.let { xOf(it, places) } ?: continue
            when (m.kind) {
                TimeLine.MarkKind.MIDNIGHT -> {
                    canvas.drawLine(x, 0f, x, h * 0.45f, tickPaint)
                    val label = m.label ?: continue
                    // The whole name where there's room, else its first letter; none over the last one.
                    val text = if (textPaint.measureText(label) + 3 * density < spacePerDay(l, places)) label else label.take(1)
                    if (x + 2 * density > lastLabelEnd) {
                        canvas.drawText(text, x + 2 * density, h - 0.5f * density, textPaint)
                        lastLabelEnd = x + 2 * density + textPaint.measureText(text) + 2 * density
                    }
                }
                TimeLine.MarkKind.FORECAST_END -> if (m.millis < l.endMillis) canvas.drawLine(x, 0f, x, h, endPaint)
                TimeLine.MarkKind.HINDCAST_START -> canvas.drawLine(x, 0f, x, h * 0.45f, tickPaint)
                TimeLine.MarkKind.SATELLITE -> {
                    val r = 3f * density
                    val cy = h * 0.55f
                    diamond.reset()
                    diamond.moveTo(x, cy - r)
                    diamond.lineTo(x + r, cy)
                    diamond.lineTo(x, cy + r)
                    diamond.lineTo(x - r, cy)
                    diamond.close()
                    canvas.drawPath(diamond, diamondPaint)
                }
                TimeLine.MarkKind.NOW -> Unit
            }
        }
        // Now on top of the rest.
        if (nowX != null) canvas.drawLine(nowX, 0f, nowX, h, nowPaint)
    }

    /** About how wide a day is on the bar, for whether a day's name fits. */
    private fun spacePerDay(l: TimeLine, places: Int): Float {
        val span = (l.endMillis - l.startMillis).coerceAtLeast(1L)
        val width = (width - slider.paddingLeft - slider.paddingRight).toFloat()
        return if (places <= 1) width else width * DAY_MS / span
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        val l = line ?: return false
        val satellites = marks.filter { it.kind == TimeLine.MarkKind.SATELLITE }
        if (satellites.isEmpty()) return false
        val places = l.times.size
        val reach = TOUCH_DP * density
        val near = satellites.filter { m -> l.position(m.millis)?.let { abs(xOf(it, places) - event.x) <= reach } == true }
        if (near.isEmpty()) return false
        if (event.actionMasked == MotionEvent.ACTION_UP) {
            performClick()
            onSatelliteTapped(near)
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    internal companion object {
        const val DAY_MS = 86_400_000L
        const val TOUCH_DP = 14
        const val PAST = 0xFF2A323C.toInt()
        const val AHEAD = 0xFF55616E.toInt()
        const val SATELLITE = 0xFFF2C14E.toInt()
    }
}
