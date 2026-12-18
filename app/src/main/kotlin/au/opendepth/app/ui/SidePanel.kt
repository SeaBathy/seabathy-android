package au.opendepth.app.ui

import android.view.View
import android.view.animation.DecelerateInterpolator

/** Slides the layers panel in and out from the left edge. */
class SidePanel(private val views: MainViews) {

    val isOpen: Boolean
        get() = views.panelScrim.visibility == View.VISIBLE

    /** Runs as the panel opens, e.g. to measure the waypoint list from where the boat is now. */
    var onOpened: () -> Unit = {}

    fun bind(onClosed: () -> Unit = {}) {
        views.btnMenu.setOnClickListener { open() }
        views.btnPanelClose.setOnClickListener {
            close()
            onClosed()
        }
        views.panelScrim.setOnClickListener {
            close()
            onClosed()
        }
    }

    fun open() {
        onOpened()
        views.panelScrim.visibility = View.VISIBLE
        views.panelScrim.alpha = 0f
        views.sidePanel.animate()
            .translationX(0f)
            .setDuration(OPEN_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
        views.panelScrim.animate().alpha(1f).setDuration(OPEN_MS).start()
    }

    fun close() {
        // InsetBinder widens the panel past a bar or cutout on the left: all of it goes off screen.
        val width = views.sidePanel.layoutParams.width
        val offscreen = -(if (width > 0) width else views.sidePanel.context.dp(WIDTH_DP)).toFloat()
        views.sidePanel.animate()
            .translationX(offscreen)
            .setDuration(CLOSE_MS)
            .setInterpolator(DecelerateInterpolator())
            .start()
        views.panelScrim.animate()
            .alpha(0f)
            .setDuration(CLOSE_MS)
            .withEndAction { views.panelScrim.visibility = View.GONE }
            .start()
    }

    private companion object {
        /** Matches the panel width declared in the layout. */
        const val WIDTH_DP = 300
        const val OPEN_MS = 250L
        const val CLOSE_MS = 220L
    }
}
