package au.opendepth.app.ui

import android.graphics.drawable.InsetDrawable
import android.view.View
import android.view.ViewGroup
import au.opendepth.app.settings.VisualSettings
import au.opendepth.app.util.CoordinateFormatter

/**
 * The readouts drawn over the map: coordinates, crosshair, depth, tool hint and
 * the data attribution line.
 */
class ChartHud(private val views: MainViews) {

    private var visual = VisualSettings()

    /** Applies the user's colour and text-size choices to every readout. */
    fun applyVisualSettings(settings: VisualSettings) {
        visual = settings

        val accent = AppTheme.palette.accent
        views.crosshairDot.setTextColor(parseColorOrDefault(settings.cursorColor, accent))
        views.coordinates.setTextColor(
            parseColorOrDefault(settings.coordinateColor, accent)
        )
        fitCoordinates()
        views.railCoords.setTextColor(parseColorOrDefault(settings.coordinateColor, accent))
        // A small label beside the side rail: no bigger than the bar's readout.
        views.railCoords.textSize = minOf(settings.coordinateTextSize, RAIL_COORDS_MAX_SP)
        views.crosshairDepth.textSize = settings.depthTextSize
    }

    /**
     * The coordinates go to the label beside the side rail while that is up ([HelmLayout]),
     * otherwise to the top bar's readout. Only the one shown is written: a hidden one would
     * still lay the screen out again for every frame of a move.
     */
    var railMode: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            val from = if (value) views.coordinates else views.railCoords
            val to = if (value) views.railCoords else views.coordinates
            to.text = from.text
        }

    fun showCoordinates(lat: Double, lng: Double) {
        // Called for every frame of a move: setting the same text again still lays the screen out again.
        val text = CoordinateFormatter.format(lat, lng)
        val view = if (railMode) views.railCoords else views.coordinates
        if (view.text?.toString() != text) {
            view.text = text
            if (view === views.coordinates && text.length != fittedLength) fitCoordinates()
        }
    }

    /** The length of the text the readout's size was last worked out for, and the width it had. */
    private var fittedLength = -1

    init {
        views.coordinates.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ ->
            if (r - l != or - ol) views.coordinates.post { fitCoordinates() }
        }
    }

    /**
     * The chosen text size, or as much smaller as keeps a whole coordinate on each line: with the
     * phone's own text set large the end of it was cut off by the buttons beside it.
     */
    private fun fitCoordinates() {
        val view = views.coordinates
        val wanted = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, visual.coordinateTextSize, view.resources.displayMetrics)
        val room = view.width - view.paddingLeft - view.paddingRight
        val text = view.text?.toString().orEmpty()
        fittedLength = text.length
        var size = wanted
        if (room > 0 && text.isNotEmpty()) {
            val paint = android.text.TextPaint(view.paint).apply { textSize = wanted }
            // A coordinate a line: the text wraps at the space between latitude and longitude.
            val longest = text.split(' ', '\n').maxOf { paint.measureText(it) }
            if (longest > room) size = wanted * room / longest * 0.98f
        }
        if (kotlin.math.abs(view.textSize - size) > 0.5f) view.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, size)
    }

    /**
     * The credit line: the [short] line, naming whose data is on screen ([MapCredits.compactLine]);
     * tapping it shows every credit in full. Screen readers get the [full] line.
     */
    fun showAttribution(full: String, short: String) {
        val line = views.mapAttribution
        line.contentDescription = "$CREDITS_DESCRIPTION $full"
        line.visibility = if (full.isBlank()) View.GONE else View.VISIBLE
        if (line.text.toString() != short) line.text = short
    }

    /**
     * Keeps the credit line in sight while one of [cards] is open at the foot of the screen: above a
     * full-width card, or beside one that leaves room (a phone held sideways). Called once the line
     * has its place ([onAttributionTapped]).
     */
    fun keepCreditsClearOf(cards: List<View>) {
        val line = views.mapAttribution
        val root = line.parent as? View ?: return
        val base = (line.layoutParams as? ViewGroup.MarginLayoutParams)?.bottomMargin ?: return
        // Half the room for a finger under the text, where nothing is drawn, may go behind the card: the
        // rest stays above it, so the line can still be tapped.
        val blank = (line.paddingBottom - line.paddingTop) / 2
        val place = {
            val params = line.layoutParams as ViewGroup.MarginLayoutParams
            val open = cards.filter { it.visibility == View.VISIBLE && it.height > 0 }
            val beside = open.isNotEmpty() && open.all { it.left > root.width / 3 }
            val margin = if (open.isEmpty() || beside) base
                else maxOf(base, open.maxOf { root.height - it.top } + line.context.dp(4) - blank)
            val room = if (beside) open.minOf { it.left } - params.leftMargin - line.context.dp(8) else Int.MAX_VALUE
            if (line.maxWidth != room) line.maxWidth = room
            if (params.bottomMargin != margin) {
                params.bottomMargin = margin
                line.layoutParams = params
            }
        }
        root.viewTreeObserver.addOnGlobalLayoutListener { place() }
        place()
    }


    /**
     * Tapping the credit line runs [action] (the full list of credits). The
     * line is drawn exactly as before; it is only a few lines of small text,
     * so the room that takes the tap is made finger-sized by growing the
     * view downwards, where nothing is drawn, without moving its top.
     */
    fun onAttributionTapped(action: () -> Unit) {
        val line = views.mapAttribution
        line.setOnClickListener { action() }
        val context = line.context
        val extra = context.dp(MIN_TAP_DP) - (line.lineHeight + line.paddingTop + line.paddingBottom)
        val box = line.background
        val margins = line.layoutParams as? ViewGroup.MarginLayoutParams
        if (extra <= 0 || box == null || margins == null || margins.bottomMargin < extra) return
        val left = line.paddingLeft
        val top = line.paddingTop
        val right = line.paddingRight
        val bottom = line.paddingBottom
        // The same box, drawn over the same part of the view as before.
        line.background = InsetDrawable(box, 0, 0, 0, extra)
        // Setting a background that has insets resets the padding: put back, with the room below.
        line.setPadding(left, top, right, bottom + extra)
        margins.bottomMargin -= extra
        line.layoutParams = margins
    }

    private var hintMessage: String? = null

    fun showHint(message: String?) {
        hintMessage = message
        views.hint.text = message.orEmpty()
        refreshHintVisibility()
    }

    /**
     * The route and measure cards are taller than the hint's bottom margin,
     * so the hint would sit behind them; they carry the same instruction,
     * so it is hidden while either is up.
     */
    private fun refreshHintVisibility() {
        val cardShown = views.routeCard.visibility == View.VISIBLE || views.measureCard.visibility == View.VISIBLE
        views.hint.visibility = if (hintMessage.isNullOrBlank() || cardShown) View.GONE else View.VISIBLE
    }

    fun setCrosshairVisible(visible: Boolean) {
        views.crosshairContainer.visibility = if (visible) View.VISIBLE else View.GONE
    }

    /** Shows a depth readout, or hides it when [depth] is empty. */
    fun showDepth(depth: String) {
        views.crosshairDepth.text = depth
        views.crosshairDepth.visibility = if (depth.isEmpty()) View.GONE else View.VISIBLE
    }

    fun showRouteSummary(summary: String?) {
        views.routeCard.visibility = if (summary == null) View.GONE else View.VISIBLE
        views.routeInfo.text = summary.orEmpty()
        refreshHintVisibility()
    }

    fun showMeasureSummary(summary: String?) {
        views.measureCard.visibility = if (summary == null) View.GONE else View.VISIBLE
        views.measureInfo.text = summary.orEmpty()
        refreshHintVisibility()
    }

    private companion object {
        /** The coordinates label beside the side rail is at most this size, sp. */
        const val RAIL_COORDS_MAX_SP = 12f

        /** The least height, in dp, that takes a tap comfortably. */
        const val MIN_TAP_DP = 48

        /** Read out before the credit line's own text, saying what a tap on it does. */
        const val CREDITS_DESCRIPTION = "Map and depth credits, tap for the full list."

    }
}
