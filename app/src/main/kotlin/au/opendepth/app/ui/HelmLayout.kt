package au.opendepth.app.ui

import android.app.Activity
import android.content.SharedPreferences
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.view.ViewCompat
import au.opendepth.app.R

/** Settings > Map display > Sideways layout: when the top bar becomes a rail down one side. */
enum class SidewaysLayout(val key: String, val label: String) {
    AUTO("auto", "Automatic: side rail on a phone on its side"),
    ALWAYS("always", "Always side rail when sideways"),
    NEVER("never", "Top bar always");

    companion object {
        fun fromKey(key: String?): SidewaysLayout = entries.firstOrNull { it.key == key } ?: AUTO
    }
}

/** Settings > Map display > Rail side. */
enum class RailSide(val key: String, val label: String) {
    LEFT("left", "Left"),
    RIGHT("right", "Right");

    companion object {
        fun fromKey(key: String?): RailSide = entries.firstOrNull { it.key == key } ?: LEFT
    }
}

/** The rail's buttons, top to bottom. Man overboard is always last, pinned at the foot. */
enum class RailButton { MENU, GPS, WAYPOINT, ROUTE, MEASURE, MOB }

/**
 * The plain rules behind the side rail, kept apart from the views so they can be tested:
 * when the rail is used, and how its buttons fit the height it has.
 */
object HelmRules {

    /** Below this many dp tall a sideways screen is a phone's: Automatic uses the rail there, not on a tablet. */
    const val PHONE_HEIGHT_DP = 480

    /** The rail's width, before any system bar or cutout on its side. */
    const val RAIL_WIDTH_DP = 56

    /** A rail button's size, and the least it shrinks to on a short screen before the list scrolls. */
    const val BUTTON_DP = 48
    const val MIN_BUTTON_DP = 44

    /** The room under each button. */
    const val GAP_DP = 4

    /** Top to bottom; MOB last. */
    val ORDER: List<RailButton> = RailButton.entries.toList()

    /** The buttons above the flexible space, the ones that scroll on a very short screen. */
    val SCROLLING: List<RailButton> = ORDER.filter { it != RailButton.MOB }

    /** Whether the rail is used, for [setting], with the screen sideways ([landscape]) and [screenHeightDp] tall. */
    fun useRail(setting: SidewaysLayout, landscape: Boolean, screenHeightDp: Int): Boolean = when (setting) {
        SidewaysLayout.NEVER -> false
        SidewaysLayout.ALWAYS -> landscape
        SidewaysLayout.AUTO -> landscape && screenHeightDp in 1 until PHONE_HEIGHT_DP
    }

    /**
     * How the rail's buttons fit in [availableDp] (the rail's height less the status bar and
     * any navigation bar under it): [buttonDp] each, the top list [listDp] tall (it scrolls
     * when [scrolls]), MOB under it at the foot.
     */
    data class RailPlan(val buttonDp: Int, val listDp: Int, val scrolls: Boolean) {
        val slotDp: Int get() = buttonDp + GAP_DP
    }

    fun plan(availableDp: Int): RailPlan {
        val count = ORDER.size
        val listCount = SCROLLING.size
        for (size in intArrayOf(BUTTON_DP, MIN_BUTTON_DP)) {
            val slot = size + GAP_DP
            if (count * slot <= availableDp) return RailPlan(size, listCount * slot, scrolls = false)
        }
        val slot = MIN_BUTTON_DP + GAP_DP
        // MOB keeps its place at the foot; the list gets the rest, at least one button's worth.
        return RailPlan(MIN_BUTTON_DP, maxOf(slot, availableDp - slot), scrolls = true)
    }

    /**
     * Margins of something laid across the chart that clears the rail: its own
     * [baseStart] and [baseEnd], plus [railWidth] on the rail's [side] (none without a rail).
     */
    fun sideMargins(baseStart: Int, baseEnd: Int, side: RailSide?, railWidth: Int): Pair<Int, Int> = when (side) {
        RailSide.LEFT -> baseStart + railWidth to baseEnd
        RailSide.RIGHT -> baseStart to baseEnd + railWidth
        null -> baseStart to baseEnd
    }

    /**
     * How wide the route and measure cards are with a phone on its side: half the screen, less
     * room for the crosshair in the middle. Null for the full width (upright, or a tablet, whose
     * cards leave the middle of the chart clear anyway).
     */
    fun cardWidthDp(landscape: Boolean, screenWidthDp: Int, screenHeightDp: Int): Int? =
        if (landscape && screenHeightDp in 1 until PHONE_HEIGHT_DP && screenWidthDp >= MIN_SPLIT_DP) screenWidthDp / 2 - CROSSHAIR_ROOM_DP else null

    private const val CROSSHAIR_ROOM_DP = 24
    /** Narrower than this, half the screen is too little for the card's buttons. */
    private const val MIN_SPLIT_DP = 620

    /** The rail's full width: its own and the system bar or camera cutout on its [side] (it runs under them). */
    fun railWidth(railPx: Int, edgeLeft: Int, edgeRight: Int, side: RailSide): Int =
        railPx + if (side == RailSide.LEFT) edgeLeft else edgeRight
}

/**
 * The sideways layout for a phone mounted at the helm: with the phone on its side (and the
 * setting allowing it) the top bar becomes a rail down one side, so the chart keeps its full
 * height. The rail holds the same buttons, icons and colours, in a column: menu, GPS,
 * waypoint, route and measure at the top (they scroll on a very short screen), man overboard
 * pinned at the foot, never scrolled away. The coordinates move to a small label beside the
 * rail ([ChartFrame.railCoords]). Turning back restores the bar as it was laid out.
 *
 * Settings > Map display > Sideways layout and Rail side; [apply] runs at start and on every
 * configuration change (the activity isn't recreated on rotation).
 */
class HelmLayout(
    private val activity: Activity,
    private val views: MainViews,
    private val hud: ChartHud,
    private val preferences: SharedPreferences
) {
    private val root = views.mapView.parent as ViewGroup
    private val topBar = views.topBar
    private val row = views.btnMenu.parent as LinearLayout

    /** Where everything floating over the chart keeps clear of the bar or the rail. */
    val frame = ChartFrame(root, topBar, views.railCoords)

    private val mob: View = activity.findViewById(R.id.btnMob)
    private val listButtons: List<View> = listOf(
        views.btnMenu,
        views.btnGps,
        activity.findViewById(R.id.btnWpt),
        activity.findViewById(R.id.btnRoute),
        activity.findViewById(R.id.btnMeasure)
    )

    var setting: SidewaysLayout = SidewaysLayout.fromKey(preferences.getString(KEY_LAYOUT, null))
        private set
    var side: RailSide = RailSide.fromKey(preferences.getString(KEY_SIDE, null))
        private set

    /** The top bar as the layout made it, kept on first going to the rail. */
    private class Original(
        val topBarParams: CoordinatorLayout.LayoutParams,
        val rowParams: LinearLayout.LayoutParams,
        val rowOrientation: Int,
        val rowGravity: Int,
        val rowPadding: IntArray,
        val children: List<Triple<View, LinearLayout.LayoutParams, Int>>
    )

    private var original: Original? = null
    private var plan: HelmRules.RailPlan? = null

    /** The rail's own layout, the only one [fitWidth] resizes; null with the top bar. */
    private var railParams: CoordinatorLayout.LayoutParams? = null

    private val column = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
    }
    private val scroll = ScrollView(activity).apply {
        isVerticalScrollBarEnabled = false
        overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(column, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    init {
        // A tap on the label does what a tap on the bar's readout does (Go to coordinates).
        views.railCoords.setOnClickListener { views.coordinates.callOnClick() }
        frame.onChange { fitWidth() }
        // The rail's height is known once laid out: the buttons are fitted to it then.
        row.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (frame.isRail && bottom - top != oldBottom - oldTop) row.post { fitButtons() }
        }
    }

    /** Arranges the bar for [config]: the rail on the chosen side, or the top bar. */
    fun apply(config: Configuration) {
        val landscape = config.orientation == Configuration.ORIENTATION_LANDSCAPE
        fitCards(config, landscape)
        val wanted = if (HelmRules.useRail(setting, landscape, config.screenHeightDp)) side else null
        if (wanted == frame.railSide) return
        // Kept before the frame changes: its listeners size the bar for the rail ([fitWidth]),
        // and a copy taken after that would bring the bar back only as wide as the rail.
        if (wanted != null && original == null) save()
        frame.setRail(wanted)
        if (wanted == null) toTopBar() else toRail(wanted, config)
        hud.railMode = wanted != null
        ViewCompat.requestApplyInsets(root)
    }

    /**
     * With a phone on its side the route and measure cards take the half of the screen away from
     * the rail, not its whole width: laid right across they covered the middle of the chart, where
     * the crosshair is and the next point goes.
     */
    private fun fitCards(config: Configuration, landscape: Boolean) {
        val widthDp = HelmRules.cardWidthDp(landscape, config.screenWidthDp, config.screenHeightDp)
        for (card in listOf(views.routeCard, views.measureCard)) {
            val params = card.layoutParams as CoordinatorLayout.LayoutParams
            params.width = if (widthDp == null) ViewGroup.LayoutParams.MATCH_PARENT else activity.dp(widthDp)
            params.gravity = Gravity.BOTTOM or if (side == RailSide.RIGHT) Gravity.START else Gravity.END
            card.layoutParams = params
        }
    }

    fun changeSetting(value: SidewaysLayout) {
        setting = value
        preferences.edit().putString(KEY_LAYOUT, value.key).apply()
        apply(activity.resources.configuration)
    }

    fun changeSide(value: RailSide) {
        side = value
        preferences.edit().putString(KEY_SIDE, value.key).apply()
        apply(activity.resources.configuration)
    }

    private fun save(): Original = Original(
        topBarParams = CoordinatorLayout.LayoutParams(topBar.layoutParams as CoordinatorLayout.LayoutParams),
        rowParams = LinearLayout.LayoutParams(row.layoutParams as LinearLayout.LayoutParams),
        rowOrientation = row.orientation,
        rowGravity = row.gravity,
        rowPadding = intArrayOf(row.paddingLeft, row.paddingTop, row.paddingRight, row.paddingBottom),
        children = (0 until row.childCount).map { index ->
            val child = row.getChildAt(index)
            Triple(child, LinearLayout.LayoutParams(child.layoutParams as LinearLayout.LayoutParams), child.visibility)
        }
    ).also { original = it }

    private fun detachButtons() {
        listButtons.forEach { (it.parent as? ViewGroup)?.removeView(it) }
    }

    private fun toRail(side: RailSide, config: Configuration) {
        if (original == null) save()
        detachButtons()
        row.orientation = LinearLayout.VERTICAL
        row.gravity = Gravity.CENTER_HORIZONTAL
        row.setPadding(0, activity.dp(RAIL_PADDING_DP), 0, activity.dp(RAIL_PADDING_DP))
        row.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        listButtons.forEach { column.addView(it) }
        if (scroll.parent == null) row.addView(scroll, 0)
        // The readout's width would stretch the column: the label beside the rail has the coordinates.
        views.coordinates.visibility = View.GONE
        views.railSpacer.visibility = View.VISIBLE
        views.railSpacer.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        // A first guess from the screen's height, fitted to the rail's own once it is laid out.
        plan = null
        layoutButtons(HelmRules.plan(config.screenHeightDp - STATUS_GUESS_DP - 2 * RAIL_PADDING_DP))
        val params = CoordinatorLayout.LayoutParams(frame.railWidth(), ViewGroup.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.TOP or if (side == RailSide.LEFT) Gravity.START else Gravity.END
        }
        railParams = params
        topBar.layoutParams = params
        row.post { fitButtons() }
    }

    private fun toTopBar() {
        val saved = original ?: return
        detachButtons()
        column.removeAllViews()
        row.removeAllViews()
        saved.children.forEach { (child, params, visibility) ->
            (child.parent as? ViewGroup)?.removeView(child)
            row.addView(child, LinearLayout.LayoutParams(params))
            child.visibility = visibility
        }
        row.orientation = saved.rowOrientation
        row.gravity = saved.rowGravity
        row.setPadding(saved.rowPadding[0], saved.rowPadding[1], saved.rowPadding[2], saved.rowPadding[3])
        row.layoutParams = LinearLayout.LayoutParams(saved.rowParams)
        railParams = null
        topBar.layoutParams = CoordinatorLayout.LayoutParams(saved.topBarParams)
        plan = null
    }

    /**
     * The rail is as wide as its own width and the system bar or cutout on its side. Only the
     * rail's own layout is resized: the frame says it is a rail before [toRail] has made that,
     * and the top bar's own layout must stay as it was to come back to.
     */
    private fun fitWidth() {
        if (!frame.isRail) return
        val params = railParams ?: return
        if (topBar.layoutParams !== params) return
        val width = frame.railWidth()
        if (params.width != width) {
            params.width = width
            topBar.layoutParams = params
        }
    }

    private fun fitButtons() {
        if (!frame.isRail) return
        val height = row.height - row.paddingTop - row.paddingBottom
        if (height <= 0) return
        layoutButtons(HelmRules.plan((height / activity.resources.displayMetrics.density).toInt()))
    }

    private fun layoutButtons(next: HelmRules.RailPlan) {
        if (next == plan) return
        plan = next
        val size = activity.dp(next.buttonDp)
        val gap = activity.dp(HelmRules.GAP_DP)
        listButtons.forEach { button ->
            button.layoutParams = LinearLayout.LayoutParams(size, size).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = gap
            }
        }
        scroll.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, activity.dp(next.listDp))
        mob.layoutParams = LinearLayout.LayoutParams(size, size).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = gap / 2
        }
    }

    private companion object {
        const val KEY_LAYOUT = "sideways_layout"
        const val KEY_SIDE = "rail_side"
        const val RAIL_PADDING_DP = 4
        /** About a status bar's height, for the first guess at the rail's height. */
        const val STATUS_GUESS_DP = 24
    }
}
