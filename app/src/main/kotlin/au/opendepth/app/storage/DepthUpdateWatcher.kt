package au.opendepth.app.storage

import android.content.Context
import androidx.core.content.edit
import au.opendepth.app.map.OverlayLayerController
import au.opendepth.app.model.LayerKind
import au.opendepth.app.model.OverlayLayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Runs [DepthUpdates] for the layers on the chart: when the app comes to the front or the internet
 * returns (the servers at most once a day), and when a depth layer is added or removed. All its
 * methods are for the main thread.
 */
class DepthUpdateWatcher(
    private val context: Context,
    private val scope: CoroutineScope,
    private val overlays: OverlayLayerController,
    private val isOnline: () -> Boolean,
    /** What is newer changed: the layer cards show it. */
    private val onChanged: () -> Unit,
    /** Something newer that hasn't been told yet, said once. */
    private val onNews: (String) -> Unit
) {
    private val prefs = context.getSharedPreferences("od", Context.MODE_PRIVATE)
    private var newer: Map<String, DepthUpdates.Newer> = emptyMap()
    private var lastPaths: Set<String> = emptySet()
    private var running: Job? = null
    private var again = false

    /** The line for a layer's card, or null when it has the newest depths. */
    fun lineFor(layer: OverlayLayer): String? = newer[layer.source]?.line

    /** Settings' switch. Off, nothing is asked and no card says anything. */
    fun setOn(on: Boolean) {
        DepthUpdates.setOn(context, on)
        lastPaths = emptySet()
        check()
    }

    /** The layer list changed in some way: looks again only when the files did. */
    fun onLayersChanged() {
        if (paths() != lastPaths) check()
    }

    /** The app came to the front, or the internet returned: looks when the servers are due to be asked. */
    fun onShown() {
        if (paths() != lastPaths || (DepthUpdates.isDue(context) && DepthUpdates.isOn(context) && isOnline())) check()
    }

    private fun check() {
        if (running?.isActive == true) {
            again = true
            return
        }
        val paths = paths()
        lastPaths = paths
        if (paths.isEmpty() || !DepthUpdates.isOn(context)) {
            publish(emptyMap())
            return
        }
        val online = isOnline()
        running = scope.launch {
            val files = paths.map(::File)
            // First what the phone already knows, then the servers.
            publish(withContext(Dispatchers.IO) { DepthUpdates.find(context, files) })
            if (online && withContext(Dispatchers.IO) { DepthUpdates.isDue(context).also { if (it) DepthUpdates.refresh(context) } }) {
                publish(withContext(Dispatchers.IO) { DepthUpdates.find(context, files) })
            }
            running = null
            if (again) {
                again = false
                check()
            }
        }
    }

    private fun paths(): Set<String> = overlays.stackTopFirst
        .filter { it.kind == LayerKind.GEOTIFF && DepthUpdates.areaOf(it.source.substringAfterLast('/')) != null }
        .mapTo(mutableSetOf()) { it.source }

    private fun publish(found: Map<String, DepthUpdates.Newer>) {
        // Turned off while it was looking.
        val now = if (DepthUpdates.isOn(context)) found else emptyMap()
        if (now != newer) {
            newer = now
            onChanged()
        }
        if (now.isEmpty()) return
        val told = prefs.getStringSet(KEY_TOLD, null).orEmpty()
        val keys = now.map { (path, n) -> "${path.substringAfterLast('/')}|${n.line}" }.toSet()
        val fresh = keys - told
        if (fresh.isEmpty()) return
        // Only what is still newer is kept, so the list doesn't grow.
        prefs.edit { putStringSet(KEY_TOLD, keys) }
        onNews(
            if (fresh.size == 1) "Newer depths are out for an area you saved. Update it from its card in Layers."
            else "Newer depths are out for ${fresh.size} areas you saved. Update them from their cards in Layers."
        )
    }

    private companion object {
        const val KEY_TOLD = "depth_updates_told"
    }
}
