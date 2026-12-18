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
import au.opendepth.app.map.DepthProfile
import au.opendepth.app.nav.DepthUnit
import au.opendepth.app.nav.DistanceUnit
import kotlin.math.max

/**
 * The seabed along a line ([DepthProfile]), drawn like the tide chart: the same card, grid and
 * axis text. Water is filled down to the seabed line, depth runs down the left in the depth unit
 * and distance along the bottom in the distance unit, with a tick where each leg ends. A dashed red
 * line marks the boat's draft + margin ([limitM]) and the seabed above it is filled red. Gaps are
 * left where no layer has depths. Drag along it to read any place ([onScrub]).
 */
class DepthProfileView(context: Context) : View(context) {

    var profile: DepthProfile? = null
        set(value) { field = value; changed() }

    var depthUnit: DepthUnit = DepthUnit.METRES
        set(value) { field = value; changed() }

    var distanceUnit: DistanceUnit = DistanceUnit.NAUTICAL_MILES
        set(value) { field = value; changed() }

    /** The depth the boat needs (draft + margin, less any tide), metres below the depths' datum; null for no line. */
    var limitM: Double? = null
        set(value) { field = value; changed() }

    /** The red line's label: "2.0 m draft + margin". */
    var limitLabel: String = ""
        set(value) { field = value; invalidate() }

    /** Told the sample under the finger while dragging. */
    var onScrub: ((index: Int) -> Unit)? = null

    private var cursor: Int = -1

    private fun changed() {
        cursor = -1
        preparedFor = null
        invalidate()
    }

    private val d = { v: Float -> context.dpF(v) }

    private val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CARD }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = d(1f)
        color = 0x1FFFFFFF
    }
    private val legPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = d(1f)
        color = 0x40FFFFFF
        pathEffect = DashPathEffect(floatArrayOf(d(4f), d(4f)), 0f)
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = d(2f)
        color = MUTED
    }
    private val axisText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(11f)
        color = MUTED
    }
    private val legendText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(12f)
        isFakeBoldText = true
        color = SEABED_TEXT
    }
    private val waterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = WATER }
    private val groundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = GROUND }
    private val shallowFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SHALLOW_FILL }
    private val seabedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d(2.5f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = SEABED
    }
    private val limitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d(2f)
        color = LIMIT
        pathEffect = DashPathEffect(floatArrayOf(d(7f), d(5f)), 0f)
    }
    private val limitText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = d(11f)
        color = LIMIT_TEXT
        isFakeBoldText = true
        textAlign = Paint.Align.RIGHT
    }
    private val cursorLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = d(1.5f)
        color = 0xCCFFFFFF.toInt()
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = SEABED }
    private val dotRing = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = d(2f)
        color = CARD
    }

    // Made once and reused on every draw.
    private val cardRect = RectF()
    private val linePath = Path()
    private val waterPath = Path()
    private val groundPath = Path()

    // Scales and the paths' places, worked out again only when what is drawn or the size changes.
    private var preparedFor: List<Any?>? = null
    private var depthScale: SeriesScale.Scale? = null
    private var distScale: SeriesScale.Scale? = null
    private var distUnitLabel = ""
    private var distPerMetre = 1.0

    private fun prepare(p: DepthProfile, w: Float, h: Float) {
        val key = listOf(p, depthUnit, distanceUnit, limitM, w, h)
        if (key == preparedFor) return
        val per = depthUnit.perMetre
        val shallow = p.shallowest?.depthM
        val deep = p.deepestM
        depthScale = if (shallow == null || deep == null) null else {
            // From the surface down, unless the seabed is far below it (the shape then shows better).
            var lo = shallow
            var hi = deep
            val limit = limitM
            if (lo > 0 && lo <= max(hi - lo, (limit ?: 0.0) * 3)) lo = 0.0
            if (limit != null && limit > 0 && limit >= lo - (hi - lo) * 0.25 && limit < lo) lo = limit
            SeriesScale.nice(lo * per, hi * per)
        }
        val (label, perM) = DepthProfile.distanceAxis(p.totalM, distanceUnit)
        distUnitLabel = label
        distPerMetre = perM
        distScale = SeriesScale.nice(0.0, p.totalM * perM, maxSteps = 4)
        preparedFor = key
    }

    private fun plotTop() = d(28f)
    private fun plotBottom(viewHeight: Float) = viewHeight - d(28f)
    private fun plotLeft() = d(44f)
    private fun plotRight(viewWidth: Float) = viewWidth - d(14f)

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), d(230f).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val width = width.toFloat()
        val height = height.toFloat()
        cardRect.set(0f, 0f, width, height)
        canvas.drawRoundRect(cardRect, d(14f), d(14f), cardPaint)
        val p = profile ?: return
        prepare(p, width, height)
        val ds = depthScale ?: return
        val left = plotLeft()
        val right = plotRight(width)
        val top = plotTop()
        val bottom = plotBottom(height)
        val per = depthUnit.perMetre
        fun x(distanceM: Double) = left + (distanceM / p.totalM).toFloat() * (right - left)
        fun y(depthM: Double) = top + ((depthM * per - ds.min) / (ds.max - ds.min)).toFloat() * (bottom - top)

        canvas.drawText("Depth, ${depthUnit.label}", d(10f), d(18f), legendText)

        // Depth levels down the left.
        axisText.textAlign = Paint.Align.LEFT
        val levels = ((ds.max - ds.min) / ds.step + 0.5).toInt()
        for (k in 0..levels) {
            val v = ds.min + k * ds.step
            val ly = top + ((v - ds.min) / (ds.max - ds.min)).toFloat() * (bottom - top)
            canvas.drawLine(left, ly, right, ly, gridPaint)
            canvas.drawText(SeriesScale.label(v, ds.step), d(6f), ly + d(4f), axisText)
        }

        // Distance along the bottom, the unit at the right end.
        distScale?.let { s ->
            val count = ((s.max - s.min) / s.step + 0.5).toInt()
            for (k in 0..count) {
                val v = s.min + k * s.step
                if (v > p.totalM * distPerMetre + 1e-9) break
                val tx = x(v / distPerMetre)
                val label = if (k == 0) "0" else SeriesScale.label(v, s.step)
                val w = axisText.measureText(label)
                canvas.drawText(label, (tx - w / 2).coerceIn(left - d(4f), right - w), bottom + d(17f), axisText)
            }
            axisText.textAlign = Paint.Align.RIGHT
            canvas.drawText("Distance, $distUnitLabel", width - d(10f), d(18f), axisText)
            axisText.textAlign = Paint.Align.LEFT
        }

        // Where each leg ends (between legs only, dashed up the plot; few enough to read).
        val ends = p.legEndsM
        for (i in 0 until ends.size - 1) {
            val lx = x(ends[i])
            if (ends.size <= MAX_LEG_LINES) canvas.drawLine(lx, top, lx, bottom, legPaint)
            canvas.drawLine(lx, bottom - d(6f), lx, bottom, tickPaint)
        }

        // The water above the seabed, the ground below it, and the seabed line, with gaps where no depths.
        val surfaceY = y(0.0).coerceIn(top, bottom)
        buildPaths(p, ::x, ::y, surfaceY, bottom)
        canvas.withClip(left, top, right, bottom) {
            drawPath(groundPath, groundPaint)
            canvas.withClip(left, surfaceY, right, bottom) { drawPath(waterPath, waterPaint) }
            // Above the boat's line the ground is red.
            limitM?.let { limit ->
                val ly = y(limit)
                if (ly > top) canvas.withClip(left, top, right, ly.coerceAtMost(bottom)) { drawPath(groundPath, shallowFill) }
            }
            drawPath(linePath, seabedPaint)
        }

        // The boat's draft + margin, dashed, labelled at the right.
        limitM?.let { limit ->
            val ly = y(limit)
            if (ly in top..bottom) {
                canvas.drawLine(left, ly, right, ly, limitPaint)
                if (limitLabel.isNotEmpty()) canvas.drawText(limitLabel, right - d(4f), ly - d(5f), limitText)
            }
        }

        // The finger's place.
        if (cursor in p.depthsM.indices) {
            val cx = x(p.distancesM[cursor])
            canvas.drawLine(cx, top, cx, bottom, cursorLine)
            val v = p.depthsM[cursor]
            if (v.isFinite()) {
                val cy = y(v).coerceIn(top, bottom)
                canvas.drawCircle(cx, cy, d(5f), dotPaint)
                canvas.drawCircle(cx, cy, d(5f), dotRing)
            }
        }
    }

    /** The seabed line, the water above it (down from [surfaceY]) and the ground below it, a piece for each run of depths. */
    private fun buildPaths(p: DepthProfile, x: (Double) -> Float, y: (Double) -> Float, surfaceY: Float, bottom: Float) {
        linePath.reset()
        waterPath.reset()
        groundPath.reset()
        val n = p.depthsM.size
        var i = 0
        while (i < n) {
            if (!p.depthsM[i].isFinite()) {
                i++
                continue
            }
            var j = i
            while (j + 1 < n && p.depthsM[j + 1].isFinite()) j++
            // A lone sample gets a short flat piece either side, so it still shows.
            val half = if (j == i) d(2f) else 0f
            val x0 = x(p.distancesM[i]) - half
            val x1 = x(p.distancesM[j]) + half
            linePath.moveTo(x0, y(p.depthsM[i]))
            waterPath.moveTo(x0, surfaceY)
            waterPath.lineTo(x0, y(p.depthsM[i]))
            groundPath.moveTo(x0, bottom)
            groundPath.lineTo(x0, y(p.depthsM[i]))
            for (k in i..j) {
                val px = x(p.distancesM[k])
                val py = y(p.depthsM[k])
                linePath.lineTo(px, py)
                waterPath.lineTo(px, py)
                groundPath.lineTo(px, py)
            }
            if (half > 0f) {
                linePath.lineTo(x1, y(p.depthsM[j]))
                waterPath.lineTo(x1, y(p.depthsM[j]))
                groundPath.lineTo(x1, y(p.depthsM[j]))
            }
            waterPath.lineTo(x1, surfaceY)
            waterPath.close()
            groundPath.lineTo(x1, bottom)
            groundPath.close()
            i = j + 1
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val p = profile ?: return false
        if (depthScale == null) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                // Keep the scrolling panel from taking the drag.
                parent?.requestDisallowInterceptTouchEvent(true)
                val left = plotLeft()
                val right = plotRight(width.toFloat())
                if (right <= left) return true
                val fraction = ((event.x - left) / (right - left)).coerceIn(0f, 1f)
                val index = p.indexNear(p.totalM * fraction)
                if (index != cursor) {
                    cursor = index
                    onScrub?.invoke(index)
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

    /** A tap reads the place under it, like a drag; nothing else happens. */
    override fun performClick(): Boolean {
        super.performClick()
        return true
    }

    private companion object {
        /** More legs than this get only ticks along the bottom, not lines up the plot. */
        const val MAX_LEG_LINES = 20
        const val CARD = 0xFF0F1A27.toInt()
        /** The tide chart's water colour, faint. */
        const val WATER = 0x4038BDF8
        const val SEABED = 0xFFE2C38A.toInt()
        const val SEABED_TEXT = 0xFFEAD7AE.toInt()
        const val GROUND = 0x1FE2C38A
        const val LIMIT = 0xFFEF4444.toInt()
        const val LIMIT_TEXT = 0xFFFF6B6B.toInt()
        const val SHALLOW_FILL = 0x66EF4444
        const val MUTED = 0xFF94A3B8.toInt()
    }
}
