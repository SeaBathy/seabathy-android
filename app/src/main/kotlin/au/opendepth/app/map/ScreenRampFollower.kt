package au.opendepth.app.map

import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.fishing.ScreenDepths
import au.opendepth.app.geotiff.DepthSource
import au.opendepth.app.model.DepthRampSettings
import au.opendepth.app.model.GeoBounds
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.min

/**
 * Depth layers whose colours follow the chart on screen: "Colours fit: the
 * depths on screen" stretches the range over the depths in view, and "Light
 * from: Auto" lights the relief from the deep water in view. Worked out a
 * moment after the chart comes to rest ([refresh]), off the main thread,
 * from the depths the contour lines use when they are on; a change goes on
 * the layer only when it is big enough to see (see [ScreenRampFit]), and is
 * saved when the app is left, not at every refit.
 *
 * Everything here but the reading and the sums runs on the main thread.
 */
class ScreenRampFollower(
    private val mapHolder: MapHolder,
    private val overlays: OverlayLayerController,
    private val scope: CoroutineScope,
    /** True while the chart follows the boat: it comes to rest every second or two then. */
    private val followingBoat: () -> Boolean
) {
    private var pending: Job? = null

    /** Where each layer's colours were last fitted, so the same screen is not fitted twice. */
    private val lastFitted = HashMap<String, ScreenRampFit.Seen>()

    /** The colours sheet open for a layer, if any, which shows each refit as it is made. */
    private var watched: Pair<String, (DepthRampSettings) -> Unit>? = null

    private var failuresLogged = 0

    /** The fit under way (its wait over), if any. */
    private var running: Job? = null

    /** Asked for while a fit was under way and let finish: how soon to fit again once it has. */
    private var again: Long? = null

    private var released = false

    /** Fits again shortly: the chart came to rest, a layer was shown, or its colours changed. */
    fun refresh(delayMs: Long = SETTLE_MS) {
        if (released) return
        // Following the boat the chart comes to rest every second or so: cancelled at each
        // rest, a fit that has to read a big survey's depths would never finish. It is let
        // finish, and another follows it.
        if (running?.isActive == true && followingBoat()) {
            again = again?.let { min(it, delayMs) } ?: delayMs
            return
        }
        again = null
        pending?.cancel()
        if (followers().isEmpty()) {
            pending = null
            return
        }
        pending = scope.launch {
            delay(delayMs)
            val me = coroutineContext[Job]
            running = me
            try {
                run()
            } finally {
                if (running === me) running = null
            }
            val next = again ?: return@launch
            again = null
            if (pending === me) pending = null
            refresh(next)
        }
    }

    /**
     * A change made in [id]'s colours sheet: put on the layer (with the
     * range or light last worked out while they follow the screen; see
     * [ScreenRampFit.fromSheet]), then fitted to the screen at once when
     * it follows it.
     */
    fun applyFromSheet(id: String, ramp: DepthRampSettings) {
        val current = overlays.stackTopFirst.firstOrNull { it.id == id }?.ramp
        val next = ScreenRampFit.fromSheet(current, ramp)
        overlays.setRamp(id, next)
        if (next.followsScreen) refresh(0) else lastFitted.remove(id)
    }

    /** [id]'s colours sheet is open: [show] is given each refit. */
    fun watch(id: String, show: (DepthRampSettings) -> Unit) {
        watched = id to show
    }

    /** [id]'s colours sheet closed. */
    fun unwatch(id: String) {
        if (watched?.first == id) watched = null
    }

    /**
     * The range that fits [id]'s depths on screen now, once (the "Fit to
     * the depths on screen" preset), given to [reply] on the main thread:
     * null when none of the layer is on screen, or its depths there can't
     * be read.
     */
    fun fitOnce(id: String, reply: (Pair<Double, Double>?) -> Unit) {
        val map = mapHolder.map
        val view = map?.let { ScreenDepths.viewOf(it) }
        val source = overlays.depthSourceFor(id)
        if (view == null || source == null) {
            reply(null)
            return
        }
        scope.launch {
            val cells = try {
                cellsOnScreen(id, source, view)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                logFailure(id, error)
                null
            }
            reply(cells?.let { withContext(Dispatchers.Default) { ScreenRampFit.fitRange(it.values) } })
        }
    }

    fun release() {
        released = true
        pending?.cancel()
        pending = null
        running = null
        again = null
        lastFitted.clear()
        watched = null
    }

    /** The layers on show whose colours or light follow the screen, topmost first. */
    private fun followers() = overlays.stackTopFirst.filter { it.visible && it.ramp?.followsScreen == true }

    private suspend fun run() {
        val map = mapHolder.map ?: return
        val view = ScreenDepths.viewOf(map) ?: return
        val following = followingBoat()
        val followers = followers()
        lastFitted.keys.retainAll(followers.map { it.id }.toSet())
        for (layer in followers) {
            val ramp = layer.ramp ?: continue
            val source = overlays.depthSourceFor(layer.id) ?: continue
            val seen = ScreenRampFit.Seen(
                view.bounds.west, view.bounds.south, view.bounds.east, view.bounds.north, view.zoom, ramp
            )
            val last = lastFitted[layer.id]
            // Fitted to this screen already (and the colours not changed since): nothing new to see.
            if (last != null && last.ramp == ramp && !seen.movedOnFrom(last, following)) continue
            val cells = try {
                cellsOnScreen(layer.id, source, view)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                // A file that could not be read just now: the next rest tries again.
                logFailure(layer.id, error)
                continue
            }
            if (cells == null) {
                // None of it on screen, or the read was cut short (hidden or removed under it).
                continue
            }
            val next = withContext(Dispatchers.Default) { ScreenRampFit.refit(ramp, cells) }
            // Hidden, removed or recoloured while this was worked out: it is for colours no longer on the layer.
            val now = overlays.stackTopFirst.firstOrNull { it.id == layer.id }
            if (now == null || !now.visible || now.ramp != ramp) continue
            lastFitted[layer.id] = seen.copy(ramp = next)
            if (next == ramp) continue
            DiagnosticLog.log(
                TAG,
                "refit: layer=${layer.name} range=${next.shallowMetres}..${next.deepMetres} light=${next.lightDegrees}"
            )
            overlays.setRamp(layer.id, next, persistNow = false)
            watched?.takeIf { it.first == layer.id }?.second?.invoke(next)
        }
    }

    /**
     * [source]'s depths under the screen ([view]), without the margin
     * round it: the depths the contour lines were worked out from when they
     * are for this screen, else read off the main thread. Null when none of
     * it is on screen, or the read was cut short.
     */
    private suspend fun cellsOnScreen(id: String, source: DepthSource, view: ScreenDepths.View): ScreenRampFit.Cells? {
        val part: GeoBounds = ScreenDepths.partOf(view.bounds, source.bounds) ?: return null
        val gathered = overlays.contourDepthsFor(id, part, view.zoom)
        val tileZoom = overlays.depthTileZoom(id)
        return withContext(Dispatchers.IO) {
            val grid = gathered ?: ScreenDepths.grid(source, part, view.zoom, tileZoom) { !isActive } ?: return@withContext null
            val (cellX, cellY) = ScreenDepths.cellMetres(grid)
            ScreenRampFit.cellsWithin(grid, part, cellX, cellY)
        }
    }

    private fun logFailure(id: String, error: Exception) {
        if (failuresLogged++ < MAX_LOGGED_FAILURES) {
            DiagnosticLog.logError(TAG, "colours to the screen FAILED: layer=$id", error)
        }
    }

    private companion object {
        const val TAG = "ScreenRampFollower"

        /** After the chart comes to rest: long enough that a pan in a few strokes is fitted once. */
        const val SETTLE_MS = 700L
        const val MAX_LOGGED_FAILURES = 5
    }
}
