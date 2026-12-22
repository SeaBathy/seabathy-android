package au.opendepth.app.conditions

import kotlin.math.abs

/** The sums behind keeping the flow lines evenly spread when the map is zoomed out. Pure, unit-tested. */
object FlowSpread {

    /**
     * The share of the specks to leave where they are when the map's scale changes: the part of
     * the new screen the old one covers. [oldDet] and [newDet] are the determinants of the
     * Mercator-to-screen transforms (screen area per map area). 1 for a zoom in or no change.
     */
    fun keepShare(oldDet: Double, newDet: Double): Double {
        if (oldDet == 0.0 || !oldDet.isFinite() || !newDet.isFinite()) return 1.0
        val share = abs(newDet / oldDet)
        // A hair's change is the camera settling, not a zoom.
        return if (share > 0.999) 1.0 else share
    }

    fun onScreen(x: Double, y: Double, width: Int, height: Int): Boolean = x >= 0 && y >= 0 && x <= width && y <= height
}
