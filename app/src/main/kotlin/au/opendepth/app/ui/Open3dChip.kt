package au.opendepth.app.ui

import android.app.Activity
import android.graphics.Typeface
import android.view.Gravity
import android.view.View
import android.widget.TextView
import au.opendepth.app.model.GeoBounds
import au.opendepth.app.model.OverlayLayer

/**
 * The small 3D button on the chart, in the column of chips under the top bar: there while a depth
 * layer is on screen. With one on screen it opens that one; with more it asks which, the one under
 * the crosshair first.
 */
class Open3dChip(
    activity: Activity,
    private val panels: PanelDialogs,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        /** The shown depth layers, the top one first, each with where it is (null when not known). */
        fun depthLayers(): List<Pair<OverlayLayer, GeoBounds?>>
        /** The part of the world on screen, or null before the chart is ready. */
        fun onScreen(): GeoBounds?
        fun crosshair(): Pair<Double, Double>?
        /** The navigation display covers the chips. */
        fun isNavigating(): Boolean
        fun open(layer: OverlayLayer)
    }

    val view: View = TextView(activity).apply {
        text = "3D"
        textSize = 13f
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        maxLines = 1
        setTextColor(AppTheme.palette.primaryText)
        background = activity.roundedBackground(CHIP_FILL, AppTheme.palette.border, 16)
        setPadding(activity.dp(14), activity.dp(6), activity.dp(14), activity.dp(6))
        elevation = activity.dp(4).toFloat()
        contentDescription = "Show the seabed in 3D"
        visibility = View.GONE
        setOnClickListener { tapped() }
    }

    private fun choices(): List<Layers3d.Choice<OverlayLayer>> =
        Layers3d.choices(callbacks.depthLayers(), callbacks.onScreen(), callbacks.crosshair())

    /** The chart rested, or the layers changed: shown only while there is something to open. */
    fun refresh() {
        val wanted = if (!callbacks.isNavigating() && choices().isNotEmpty()) View.VISIBLE else View.GONE
        if (view.visibility != wanted) view.visibility = wanted
    }

    private fun tapped() {
        val choices = choices()
        when (choices.size) {
            0 -> refresh()
            1 -> callbacks.open(choices[0].layer)
            else -> panels.showChoicePanel(
                title = "Open in 3D",
                labels = choices.map { if (it.underCrosshair) "${it.layer.name}\nUnder the crosshair" else it.layer.name }
            ) { index -> callbacks.open(choices[index].layer) }
        }
    }

    private companion object {
        /** As the Catch chip beside it. */
        const val CHIP_FILL = 0xE6111827.toInt()
    }
}

/** Which depth layers the 3D button can open, and in what order. Pure, unit-tested. */
object Layers3d {

    data class Choice<T>(val layer: T, val underCrosshair: Boolean)

    /**
     * The [layers] (top one first) that are on screen, those under the [crosshair] first and
     * otherwise in the order given. A layer whose place isn't known counts as on screen; nothing
     * does before the chart is ready ([onScreen] null).
     */
    fun <T> choices(layers: List<Pair<T, GeoBounds?>>, onScreen: GeoBounds?, crosshair: Pair<Double, Double>?): List<Choice<T>> {
        if (onScreen == null) return emptyList()
        return layers
            .filter { (_, bounds) -> bounds == null || bounds.overlaps(onScreen) }
            .map { (layer, bounds) -> Choice(layer, crosshair != null && bounds?.contains(crosshair.first, crosshair.second) == true) }
            .sortedByDescending { it.underCrosshair }
    }
}
