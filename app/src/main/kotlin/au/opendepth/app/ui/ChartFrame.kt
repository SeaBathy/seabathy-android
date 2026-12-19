package au.opendepth.app.ui

import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.graphics.Insets
import au.opendepth.app.R

/**
 * What the chart's floating views keep clear of along its edges: the top bar, or with the
 * phone on its side the rail down one side ([HelmLayout]).
 *
 * With the top bar, things along the top sit under its foot. With the rail, the top is the
 * status bar's foot, and whatever lies across the chart moves in by the rail's width on its
 * side. Floating views ask [below] for their top (only views that share some of their width
 * push them down) and [startInset] / [endInset] for their sides, and [onChange] says when
 * to ask again: the rail came or went, the top bar was laid out, or the system bars changed.
 */
class ChartFrame(
    private val root: ViewGroup,
    private val topBar: View,
    /** The small coordinates label beside the rail, in place of the top bar's readout. */
    val railCoords: View
) {
    private val context = root.context
    private val listeners = mutableListOf<() -> Unit>()

    /** The rail's side, or null while the top bar is across the top. */
    var railSide: RailSide? = null
        private set

    val isRail: Boolean get() = railSide != null

    private var edges: Insets = Insets.NONE
    private var statusTop = 0

    /** The offline test's banner: at the foot of the top bar, or floating along the top beside the rail. */
    private var banner: View? = null
    private val bannerHolder: FrameLayout by lazy {
        FrameLayout(context).apply {
            background = topBar.background?.constantState?.newDrawable()?.mutate()
            elevation = topBar.elevation
            isClickable = true
            // The label moves under the banner when that shows or hides.
            addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
                if (top != oldTop || bottom != oldBottom) placeRailParts()
            }
        }
    }

    init {
        root.setTag(R.id.topBar, this)
        topBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> changed() }
        railCoords.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> changed() }
    }

    /** Runs [listener] whenever the frame may have moved; it should only set what differs. */
    fun onChange(listener: () -> Unit) {
        listeners += listener
    }

    private fun changed() = listeners.toList().forEach { it() }

    /** The system bars and cutout, from the top bar's inset listener ([InsetBinder]). */
    fun onInsets(edges: Insets, statusTop: Int) {
        if (edges == this.edges && statusTop == this.statusTop) return
        this.edges = edges
        this.statusTop = statusTop
        placeRailParts()
        changed()
    }

    /** Switches between the top bar (null) and the rail on [side]; [HelmLayout] arranges the bar itself. */
    fun setRail(side: RailSide?) {
        if (side == railSide) return
        railSide = side
        moveBanner()
        placeRailParts()
        changed()
    }

    /** The rail's full width, its side's system bar or cutout included; 0 without a rail. */
    fun railWidth(): Int {
        val side = railSide ?: return 0
        return HelmRules.railWidth(context.dp(HelmRules.RAIL_WIDTH_DP), edges.left, edges.right, side)
    }

    /** The top of the chart's free space: the top bar's foot, or the status bar's beside the rail. */
    fun topInset(): Int = when {
        isRail -> statusTop
        topBar.visibility == View.VISIBLE -> topBar.bottom
        else -> statusTop
    }

    /** How far in from the left the rail reaches (0 when it is on the right, or not there). */
    fun startInset(): Int = if (railSide == RailSide.LEFT) railWidth() else 0

    /** How far in from the right the rail reaches (0 when it is on the left, or not there). */
    fun endInset(): Int = if (railSide == RailSide.RIGHT) railWidth() else 0

    /** What the frame puts along the top: the top bar, or beside the rail the offline banner and the coordinates label. The rail itself is never one. */
    val topViews: List<View>
        get() = if (isRail) listOfNotNull(bannerHolder.takeIf { banner?.parent === it }, railCoords) else listOf(topBar)

    /** The top for [target]: [gap] below the lowest of [views] (shown) that share its width, never above [topInset]. */
    fun below(target: View, views: List<View> = topViews, gap: Int = 0): Int =
        below(target.left, target.right, views, gap)

    /** As [below] for the span [left]..[right] of the screen (the compass, which isn't a view). */
    fun below(left: Int, right: Int, views: List<View> = topViews, gap: Int = 0): Int =
        FrameMath.below(topInset(), spans(views), left, right, gap)

    private fun spans(views: List<View>): List<FrameMath.Span> = views
        .filter { it.visibility == View.VISIBLE && it.isAttachedToWindow }
        .map { FrameMath.Span(it.left, it.top, it.right, it.bottom) }

    /**
     * Keeps [view] (laid across the chart) clear of the rail: its start and end margins are
     * [baseStart] and [baseEnd] plus the rail's width on its side. Set now and at every change.
     */
    fun clearSides(view: View, baseStart: Int, baseEnd: Int) {
        val apply = {
            (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
                val (start, end) = HelmRules.sideMargins(baseStart, baseEnd, railSide, railWidth())
                if (params.marginStart != start || params.marginEnd != end) {
                    params.marginStart = start
                    params.marginEnd = end
                    view.layoutParams = params
                }
            }
            Unit
        }
        apply()
        onChange(apply)
    }

    /** Takes the offline test's [view]: at the foot of the top bar, or floating beside the rail. */
    fun hostBanner(view: View) {
        banner = view
        moveBanner()
        placeRailParts()
    }

    private fun moveBanner() {
        val view = banner ?: return
        val wanted: ViewGroup = if (isRail) bannerHolder else topBar as? ViewGroup ?: return
        if (view.parent === wanted) return
        (view.parent as? ViewGroup)?.removeView(view)
        if (isRail) {
            bannerHolder.addView(view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (bannerHolder.parent == null) {
                // Just after the top bar in the drawing order: over the chart, under cards and panels.
                root.addView(bannerHolder, root.indexOfChild(topBar) + 1,
                    CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        gravity = Gravity.TOP
                    })
            }
            bannerHolder.visibility = View.VISIBLE
        } else {
            wanted.addView(view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            bannerHolder.visibility = View.GONE
        }
    }

    /** The banner holder and coordinates label beside the rail, at the top on the rail's side. */
    private fun placeRailParts() {
        val side = railSide
        if (side == null) {
            railCoords.visibility = View.GONE
            return
        }
        if (banner != null) (bannerHolder.layoutParams as? ViewGroup.MarginLayoutParams)?.let { params ->
            val (start, end) = HelmRules.sideMargins(0, 0, side, railWidth())
            if (params.topMargin != statusTop || params.marginStart != start || params.marginEnd != end) {
                params.topMargin = statusTop
                params.marginStart = start
                params.marginEnd = end
                bannerHolder.layoutParams = params
            }
        }
        val params = railCoords.layoutParams as? CoordinatorLayout.LayoutParams ?: return
        val gap = context.dp(COORDS_GAP_DP)
        val gravity = Gravity.TOP or if (side == RailSide.LEFT) Gravity.START else Gravity.END
        val (start, end) = HelmRules.sideMargins(gap, gap, side, railWidth())
        val bannerShown = banner?.let { it.parent != null && it.parent === bannerHolder && it.visibility == View.VISIBLE } == true
        val top = (if (bannerShown && bannerHolder.height > 0) bannerHolder.bottom else statusTop) + gap
        if (params.gravity != gravity || params.marginStart != start || params.marginEnd != end || params.topMargin != top) {
            params.gravity = gravity
            params.marginStart = start
            params.marginEnd = end
            params.topMargin = top
            railCoords.layoutParams = params
        }
        railCoords.visibility = View.VISIBLE
    }

    companion object {
        /** The label's distance from the rail and the status bar. */
        private const val COORDS_GAP_DP = 6

        /** The frame of the chart [view] is on, once [HelmLayout] has made it. */
        fun of(view: View?): ChartFrame? {
            var current: View? = view
            while (current != null) {
                (current.getTag(R.id.topBar) as? ChartFrame)?.let { return it }
                current = current.parent as? View
            }
            return null
        }
    }
}

/**
 * Where things sit along the top of the chart, worked out from plain rectangles: see [ChartFrame].
 */
object FrameMath {

    /** A view's place on screen, in pixels. */
    data class Span(val left: Int, val top: Int, val right: Int, val bottom: Int)

    /** Whether [a] and the span [left]..[right] share some of the screen's width. An empty span counts as all of it. */
    fun overlaps(a: Span, left: Int, right: Int): Boolean =
        right <= left || (a.left < right && left < a.right)

    /**
     * The top for something that spans [left]..[right]: [gap] below the lowest of [views] that
     * share its width, and never above [base] (the top bar's foot, or the status bar beside a rail).
     */
    fun below(base: Int, views: List<Span>, left: Int, right: Int, gap: Int): Int {
        val lowest = views.filter { overlaps(it, left, right) }.maxOfOrNull { it.bottom } ?: base
        return maxOf(base, lowest) + gap
    }
}
