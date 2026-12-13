package au.opendepth.app.ui

import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

/**
 * Sizes the spacer views that keep content clear of the status bar, the
 * navigation bar and the keyboard, and pads the controls along the screen's
 * sides clear of a navigation bar or camera cutout there (a phone on its side
 * with 3-button navigation).
 *
 * The layout draws edge to edge, so each floating surface carries its own
 * spacer rather than the whole screen being padded. Since Android 15 the
 * keyboard no longer shrinks the window either, so whatever holds a text box
 * moves up for the keyboard itself.
 */
object InsetBinder {

    private const val SHEET_EXTRA_PADDING_DP = 8

    fun bind(views: MainViews) {
        val topBarSides = SidePadding(views.topBar)
        ViewCompat.setOnApplyWindowInsetsListener(views.topBar) { view, insets ->
            views.statusBarSpacer.layoutParams.height =
                insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            topBarSides.pad(edges(insets))
            view.requestLayout()
            insets
        }
        applyPanelInsets(views.sidePanel, views.panelStatusSpacer, views.basemapSpinner.parent as? View)
        // The route card holds the custom speed box, so it clears the keyboard too.
        applyBottomInset(views.routeCard, views.navBarSpacer, withKeyboard = true)
        applyBottomInset(views.measureCard, views.measureNavSpacer, withKeyboard = false)
        applyKeyboardInset(views.waypointSheet, views.waypointNavSpacer)
        applySideInsets(views.waypointSheetScrim)
        applySideInsets(views.hint)
        applyStartMargin(views.mapAttribution)
    }

    /** What can cover an edge of the screen: the system bars and the camera cutout. */
    private fun edges(insets: WindowInsetsCompat): Insets =
        insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())

    /** Keeps [view]'s own left and right padding, plus whatever covers that side of the screen. */
    private class SidePadding(private val view: View) {
        private val left = view.paddingLeft
        private val right = view.paddingRight

        fun pad(edges: Insets) {
            view.setPadding(left + edges.left, view.paddingTop, right + edges.right, view.paddingBottom)
        }
    }

    private fun applySideInsets(host: View) {
        val sides = SidePadding(host)
        ViewCompat.setOnApplyWindowInsetsListener(host) { view, insets ->
            sides.pad(edges(insets))
            view.requestLayout()
            insets
        }
    }

    /** The credit line sits at the bottom left: it moves in past a bar or cutout on that side. */
    private fun applyStartMargin(host: View) {
        val params = host.layoutParams as? ViewGroup.MarginLayoutParams ?: return
        val start = params.marginStart
        ViewCompat.setOnApplyWindowInsetsListener(host) { view, insets ->
            (view.layoutParams as? ViewGroup.MarginLayoutParams)?.let { margins ->
                val side = start + edges(insets).left
                if (margins.marginStart != side) {
                    margins.marginStart = side
                    view.layoutParams = margins
                }
            }
            insets
        }
    }

    /**
     * A bottom card: the spacer clears the navigation bar (and with [withKeyboard] the
     * keyboard, whichever is taller), and the sides clear a bar or cutout there.
     */
    private fun applyBottomInset(host: View, spacer: View, withKeyboard: Boolean) {
        val sides = SidePadding(host)
        ViewCompat.setOnApplyWindowInsetsListener(host) { view, insets ->
            val navigation = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val keyboard = if (withKeyboard) insets.getInsets(WindowInsetsCompat.Type.ime()).bottom else 0
            spacer.layoutParams.height = maxOf(keyboard, navigation)
            sides.pad(edges(insets))
            view.requestLayout()
            insets
        }
    }

    /** The waypoint sheet has to clear the keyboard as well as the nav bar. */
    private fun applyKeyboardInset(host: View, spacer: View) {
        ViewCompat.setOnApplyWindowInsetsListener(host) { view, insets ->
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val navigation = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            spacer.layoutParams.height =
                maxOf(keyboard, navigation) + view.context.dp(SHEET_EXTRA_PADDING_DP)
            view.requestLayout()
            insets
        }
    }

    /**
     * The side panel slides in from the left. It clears the status bar at the top; a bar or
     * cutout on the left makes it that much wider, so its content keeps its full width; the
     * basemap block at the bottom runs on under the navigation bar, its own colour, with its
     * selector above the bar; and with the keyboard up the panel ends above it, as it did
     * before Android 15, so the waypoint search box scrolls into view.
     */
    private fun applyPanelInsets(panel: View, statusSpacer: View, footer: View?) {
        val width = panel.layoutParams.width
        val footerBottom = footer?.paddingBottom ?: 0
        ViewCompat.setOnApplyWindowInsetsListener(panel) { view, insets ->
            statusSpacer.layoutParams.height =
                insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            val left = edges(insets).left
            if (width > 0 && view.layoutParams.width != width + left) {
                // A closed panel stays just off the screen at its new width.
                val closed = view.translationX < 0f
                view.layoutParams.width = width + left
                if (closed) view.translationX = -(width + left).toFloat()
            }
            val navigation = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            if (footer != null) {
                footer.setPadding(footer.paddingLeft, footer.paddingTop, footer.paddingRight, footerBottom + navigation)
                view.setPadding(left, 0, 0, maxOf(0, keyboard - navigation))
            } else {
                view.setPadding(left, 0, 0, maxOf(keyboard, navigation))
            }
            view.requestLayout()
            insets
        }
    }
}
