package au.opendepth.app.ui

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback

/**
 * The guided tour on screen ([GuidedTour]): the chart dimmed, a clear rounded spotlight on one
 * control, and a card in the information card's look with Skip and Next. It sits on the
 * activity's own window (the decor view), so it never covers a dialog such as the terms card,
 * and is taken away on Skip, Back, Done, a turn of the phone or the app going to the background
 * ([dismiss]). Each step reads its control's place on screen as it comes up, so it follows the
 * top bar or the side rail, whichever is showing.
 */
@SuppressLint("ViewConstructor")
class TourOverlay private constructor(
    private val activity: ComponentActivity,
    private val steps: List<GuidedTour.Step>,
    private val target: (GuidedTour.Target) -> View?,
    private val onEnd: () -> Unit
) : FrameLayout(activity) {

    private val palette = AppTheme.palette
    private var index = -1
    private var ended = false
    private val hole = RectF()
    private val holeRadius = context.dpF(14f)
    private val pad = context.dp(6)

    private val scrimPaint = Paint().apply { color = SCRIM }
    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = context.dpF(2.5f)
        color = palette.accent
    }

    private val title = TextView(activity).apply {
        textSize = 18f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(palette.primaryText)
    }
    private val text = TextView(activity).apply {
        textSize = 15f
        setLineSpacing(0f, 1.15f)
        setTextColor(palette.primaryText)
        setPadding(0, context.dp(8), 0, 0)
    }
    private val skip = Button(activity).apply {
        text = "Skip"
        applySecondaryStyle(palette)
        setOnClickListener { dismiss() }
    }
    private val next = Button(activity).apply {
        applyPrimaryStyle(palette)
        setOnClickListener { advance() }
    }
    private val card = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = context.roundedBackground(palette.panel, palette.border, UiRadius.CARD)
        setPadding(context.dp(20), context.dp(16), context.dp(20), context.dp(12))
        elevation = context.dpF(6f)
        isClickable = true
        // TalkBack reads each step as it comes up.
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        addView(title)
        addView(text)
        addView(LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(12), 0, 0)
            addView(skip)
            addView(next, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(8)
            })
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    private val back = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() = dismiss()
    }

    init {
        setWillNotDraw(false)
        // Taps on the dimmed chart do nothing while the tour shows.
        isClickable = true
        isFocusable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        addView(card, LayoutParams(cardWidth(), LayoutParams.WRAP_CONTENT))
    }

    private fun cardWidth(): Int = minOf((resources.displayMetrics.widthPixels * 0.92f).toInt(), context.dp(460))

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = true

    /** The next step whose control is still on screen; the end after the last. */
    private fun advance() {
        while (++index < steps.size) {
            val rect = visibleRect(target(steps[index].target)) ?: continue
            show(index, rect)
            return
        }
        dismiss()
    }

    private fun visibleRect(view: View?): Rect? =
        rectOf(view, IntArray(2).also { getLocationInWindow(it) })

    private fun show(i: Int, rect: Rect) {
        val step = steps[i]
        hole.set((rect.left - pad).toFloat(), (rect.top - pad).toFloat(), (rect.right + pad).toFloat(), (rect.bottom + pad).toFloat())
        title.text = step.title
        text.text = step.text
        // Counted from the start: a step whose control has gone since is passed over.
        val count = steps.size
        next.text = GuidedTour.nextLabel(i, count)
        card.contentDescription = "${GuidedTour.progress(i, count)}. ${step.title}. ${step.text}"
        card.layoutParams = placeCard(card.layoutParams as LayoutParams)
        invalidate()
        card.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
    }

    /**
     * Puts the card below or above the spotlight, whichever it fits; on a phone on its side, where
     * neither may fit (the crosshair, the sea box), beside it; and failing all that, at the foot
     * of the screen, so Skip and Next are always on screen.
     */
    private fun placeCard(params: LayoutParams): LayoutParams = params.apply {
        val host = parent as? View
        val viewWidth = this@TourOverlay.width.takeIf { it > 0 } ?: host?.width?.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val viewHeight = this@TourOverlay.height.takeIf { it > 0 } ?: host?.height?.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val gap = context.dp(14)
        val bars = androidx.core.view.ViewCompat.getRootWindowInsets(this@TourOverlay)
            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        val topInset = bars?.top ?: 0
        val bottomInset = bars?.bottom ?: 0
        fun heightAt(w: Int): Int {
            card.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
            return card.measuredHeight
        }
        width = minOf(cardWidth(), viewWidth - 2 * gap)
        val h = heightAt(width)
        val spaceBelow = viewHeight - bottomInset - hole.bottom - gap
        val spaceAbove = hole.top - topInset - gap
        topMargin = 0
        bottomMargin = 0
        marginStart = 0
        marginEnd = 0
        when {
            spaceBelow >= h && (spaceBelow >= spaceAbove || spaceAbove < h) -> {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                topMargin = (hole.bottom + gap).toInt()
            }
            spaceAbove >= h -> {
                gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                bottomMargin = (viewHeight - hole.top + gap).toInt().coerceAtLeast(0)
            }
            else -> {
                val right = viewWidth - hole.right - 2 * gap
                val left = hole.left - 2 * gap
                val side = maxOf(right, left).toInt()
                if (side >= context.dp(220) && heightAt(minOf(cardWidth(), side)) <= viewHeight - topInset - bottomInset) {
                    width = minOf(cardWidth(), side)
                    if (right >= left) {
                        gravity = Gravity.CENTER_VERTICAL or Gravity.END
                        marginEnd = gap
                    } else {
                        gravity = Gravity.CENTER_VERTICAL or Gravity.START
                        marginStart = gap
                    }
                } else {
                    gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    bottomMargin = bottomInset + gap
                }
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val saved = canvas.saveLayer(0f, 0f, width.toFloat(), height.toFloat(), null)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)
        if (!hole.isEmpty) canvas.drawRoundRect(hole, holeRadius, holeRadius, clearPaint)
        canvas.restoreToCount(saved)
        if (!hole.isEmpty) canvas.drawRoundRect(hole, holeRadius, holeRadius, ringPaint)
    }

    /** Still on screen: not yet skipped, finished or taken away. */
    val showing: Boolean get() = !ended

    /** Takes the tour away (Skip, Back, Done, a turn or leaving the app); it is then marked seen. */
    fun dismiss() {
        if (ended) return
        ended = true
        back.remove()
        (parent as? ViewGroup)?.removeView(this)
        onEnd()
    }

    companion object {
        private const val SCRIM = 0xB3000000.toInt()

        /** [view]'s place on screen relative to [origin] (a window position), or null when it isn't showing. */
        private fun rectOf(view: View?, origin: IntArray): Rect? {
            if (view == null || !view.isShown || view.width == 0 || view.height == 0) return null
            val r = Rect()
            if (!view.getGlobalVisibleRect(r) || r.isEmpty) return null
            r.offset(-origin[0], -origin[1])
            return r
        }

        /**
         * Starts the tour over [activity]'s window with the steps whose control is on screen
         * ([target] gives each step's view), and returns it, to [dismiss] when the phone turns or
         * the app is left. [onEnd] runs once, however it ends. Nothing is shown (and [onEnd]
         * still runs) when no control is on screen.
         */
        fun start(activity: ComponentActivity, target: (GuidedTour.Target) -> View?, onEnd: () -> Unit): TourOverlay? {
            if (activity.isFinishing || activity.isDestroyed) return null
            val decor = activity.window.decorView as ViewGroup
            val origin = IntArray(2).also { decor.getLocationInWindow(it) }
            val steps = GuidedTour.steps { rectOf(target(it), origin) != null }
            if (steps.isEmpty()) {
                onEnd()
                return null
            }
            val tour = TourOverlay(activity, steps, target, onEnd)
            decor.addView(tour, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            activity.onBackPressedDispatcher.addCallback(activity, tour.back)
            tour.post { if (!tour.ended) tour.advance() }
            return tour
        }
    }
}
