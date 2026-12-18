package au.opendepth.app.nav

import au.opendepth.app.map.MeasureController
import au.opendepth.app.map.MeasureSummary
import au.opendepth.app.map.RouteDepthCheck
import au.opendepth.app.model.RoutePoint
import au.opendepth.app.ui.ChartHud
import au.opendepth.app.ui.MainViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The measure tool's card: the line's length and bearing, the time and fuel at the planning speed
 * (as a route of the same points would show), the least depth under it from the depth layers shown
 * against the boat's draft + margin, and a Profile button for the seabed along it.
 */
class MeasureFeature(
    private val views: MainViews,
    private val hud: ChartHud,
    private val scope: CoroutineScope,
    private val controller: MeasureController,
    private val source: Source
) {
    /** What the card reads from the boat profile, the tides and the depth layers. */
    interface Source {
        fun settings(): NavSettings
        /** The planning speed and where it comes from, as the route card uses. */
        fun planSpeed(): Pair<Double, String>
        /** Magnetic variation (east-positive degrees) at a place. */
        fun variation(lat: Double, lng: Double): Double
        /** Reads the depth layers shown (blocking; call off the main thread). Taken on the main thread. */
        fun depthSampler(): (lat: Double, lng: Double) -> Double?
        /** The tide to add along [points] (see tideOverRoute), or null. */
        fun tideOver(points: List<RoutePoint>): Double?
        /** Opens the seabed profile of [points]. */
        fun openProfile(points: List<RoutePoint>, title: String)
    }

    /** The least depth under the line, once read: null until then. */
    private var depth: Depth? = null
    private var depthJob: Job? = null

    private sealed class Depth {
        data object None : Depth()
        class Found(val check: RouteDepthCheck) : Depth()
    }

    val points: List<RoutePoint> get() = controller.measuredPoints

    fun bind() {
        views.btnMeasureProfile.setOnClickListener {
            val measured = points
            if (measured.size >= 2) source.openProfile(measured, PROFILE_TITLE)
        }
    }

    fun add(lat: Double, lng: Double) {
        controller.add(lat, lng)
        controller.refresh()
        scheduleDepth()
        show()
    }

    fun clear() {
        depthJob?.cancel()
        depthJob = null
        depth = null
        controller.clear()
        controller.refresh()
        show()
    }

    /** A new style: the line goes back on the chart. */
    fun refreshMap() {
        controller.refresh()
        show()
    }

    /** A depth layer was shown, hidden, added or removed: the least depth is read again. */
    fun layersChanged() {
        if (points.size < 2) return
        scheduleDepth()
        show()
    }

    /** The boat profile, units, speed or tide changed: the card says it again. */
    fun show() {
        val measured = points
        val (speed, speedSource) = source.planSpeed()
        val s = source.settings()
        val depthLine = when (val d = depth) {
            null -> null
            Depth.None -> MeasureSummary.NO_DEPTHS
            is Depth.Found -> d.check.cardNote(source.tideOver(measured), s.minimumDepthM, NavFormat(s.units), what = "Line")
        }
        hud.showMeasureSummary(MeasureSummary.text(measured, speed, speedSource, s.fuelBurnLph, s.units, source::variation, depthLine))
        val canProfile = hasLength(measured)
        views.btnMeasureProfile.isEnabled = canProfile
        views.btnMeasureProfile.alpha = if (canProfile) 1f else DISABLED_ALPHA
    }

    /**
     * Reads the least depth along the line a moment after the last point (each new point, a
     * clear or a change of tool cancels it), off the main thread: a layer read can wait on a file.
     */
    private fun scheduleDepth() {
        depthJob?.cancel()
        depth = null
        val measured = points
        // Taps on one spot make no line: nothing to read (it would say no layer has depths).
        if (!hasLength(measured)) return
        val sampler = source.depthSampler()
        depthJob = scope.launch {
            delay(DEBOUNCE_MS)
            val check = withContext(Dispatchers.IO) {
                RouteDepthCheck.compute(measured) { lat, lng -> runCatching { sampler(lat, lng) }.getOrNull() }
            }
            depth = if (check == null) Depth.None else Depth.Found(check)
            show()
        }
    }

    /** Two or more points, not all on one spot. */
    private fun hasLength(line: List<RoutePoint>): Boolean =
        line.size >= 2 && line.any { it.lat != line[0].lat || it.lng != line[0].lng }

    private companion object {
        const val DEBOUNCE_MS = 400L
        const val DISABLED_ALPHA = 0.4f
        const val PROFILE_TITLE = "Seabed profile"
    }
}
