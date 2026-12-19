package au.opendepth.app.ui

import android.content.SharedPreferences
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import au.opendepth.app.R
import au.opendepth.app.conditions.ColourChoice
import au.opendepth.app.map.FishingLayersController
import au.opendepth.app.model.OverlayLayer
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.track.TrackSpeedLines

/**
 * The help on the chart itself: the guided tour ([GuidedTour], [TourOverlay]), "About this
 * layer" ([LayerExplainers]) and the map key ([MapKey], [MapKeyCard]). Kept out of the activity:
 * it asks [Sources] for what is on the chart and where the tide chip and sea box are.
 */
class MapGuide(
    private val activity: AppCompatActivity,
    private val prefs: SharedPreferences,
    private val views: MainViews,
    private val sources: Sources
) {
    interface Sources {
        /** The tide chip and the sea conditions box, when they exist. */
        fun tideChip(): View?
        fun seaBox(): View?
        /** Everything on the chart now, for the map key. */
        fun keyState(): MapKey.State
        fun units(): NavUnits
        /** Closes the side panel and open panels before the tour starts. */
        fun closePanels()
    }

    private var tour: TourOverlay? = null

    /** A tour taken away by a turn of the phone or leaving the app: the step to carry on from, and how many were shown. */
    private var interrupted: Pair<Int, Int>? = null

    /** "I agree" was tapped on the terms card: the tour starts on a fresh install only. */
    fun onTermsAgreed(termsBefore: Int) {
        if (!GuidedTour.shouldStart(termsBefore, GuidedTour.seen(prefs))) return
        views.mapView.post { startTour() }
    }

    /** Settings > About > Guided tour. */
    fun replayTour() {
        sources.closePanels()
        views.mapView.post { startTour() }
    }

    private fun startTour(from: Int = 0, shownBefore: Int = 0) {
        if (tour?.showing == true || activity.isFinishing) return
        interrupted = null
        tour = TourOverlay.start(activity, ::target, from, shownBefore) { finished ->
            // Only Skip, Back and Done mark it seen: a turn of the phone or leaving the app
            // (a screen timeout, a call) brings it back, at the same step ([resumeTour]).
            if (finished) GuidedTour.markSeen(prefs)
            tour = null
        }
    }

    /** The phone turned or the app was left: the tour goes for now, and [resumeTour] brings it back. */
    fun stopTour() {
        val t = tour ?: return
        if (t.showing) interrupted = t.resumePoint
        t.interrupt()
        tour = null
    }

    /** Back in the app, or the turn done: a tour [stopTour] took away carries on where it was. */
    fun resumeTour() {
        val (from, shownBefore) = interrupted ?: return
        // After the new layout, so each step finds its control where it now is.
        views.mapView.postDelayed({
            if (interrupted != null && !activity.isFinishing) startTour(from, shownBefore)
        }, RESUME_DELAY_MS)
    }

    private fun target(t: GuidedTour.Target): View? = when (t) {
        GuidedTour.Target.MENU -> views.btnMenu
        GuidedTour.Target.CROSSHAIR -> views.crosshairDot
        GuidedTour.Target.GPS -> views.btnGps
        GuidedTour.Target.WAYPOINT -> views.toolButtons[ToolMode.WAYPOINT]
        GuidedTour.Target.ROUTE -> views.toolButtons[ToolMode.ROUTE]
        GuidedTour.Target.MEASURE -> views.toolButtons[ToolMode.MEASURE]
        GuidedTour.Target.MOB -> activity.findViewById(R.id.btnMob)
        GuidedTour.Target.TIDE_CHIP -> sources.tideChip()
        GuidedTour.Target.SEA_BOX -> sources.seaBox()
        // Offline maps and the offline test are in Settings, behind the menu.
        GuidedTour.Target.OFFLINE -> views.btnMenu
    }

    // About this layer --------------------------------------------------------------------------

    fun aboutLayer(layer: OverlayLayer, isDepth: Boolean) = LayerExplainers.show(activity, LayerExplainers.forLayer(layer, isDepth))

    /** [picture]: the area's saved picture for the map, so the credit names who made it. */
    fun aboutColour(choice: ColourChoice, picture: au.opendepth.app.conditions.SatelliteGrid? = null) {
        val e = LayerExplainers.forColour(choice, picture)
        if (e != null) LayerExplainers.show(activity, e)
        // Lines or arrows alone: the button still answers rather than doing nothing.
        else android.widget.Toast.makeText(activity, "No sea map shown: pick one in Show on the map", android.widget.Toast.LENGTH_SHORT).show()
    }

    // Map key -----------------------------------------------------------------------------------------

    fun showMapKey() {
        val format = NavFormat(sources.units())
        val sections = MapKey.sections(
            sources.keyState(),
            depth = { format.depth(it) },
            speedLabels = TrackSpeedLines.keyLabels { format.speed(it) }
        )
        MapKeyCard.show(activity, sections)
    }

    companion object {
        private const val RESUME_DELAY_MS = 300L

        /** The ids ([LayerExplainers.FISHING_IDS]) of the fishing layers [f] shows. */
        fun fishingOn(f: FishingLayersController): Set<String> = buildSet {
            if (f.wrecks) add(LayerExplainers.WRECKS)
            if (f.reefs) add(LayerExplainers.REEFS)
            if (f.sharkGear) add(LayerExplainers.SHARK_GEAR)
            if (f.closures) add(LayerExplainers.CLOSURES)
            if (f.nswReefs) add(LayerExplainers.NSW_REEFS)
            if (f.seagrass) add(LayerExplainers.SEAGRASS)
            if (f.seabedSamples) add(LayerExplainers.SEABED_SAMPLES)
        }
    }
}
