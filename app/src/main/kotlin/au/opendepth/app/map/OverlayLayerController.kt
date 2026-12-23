package au.opendepth.app.map

import au.opendepth.app.tiles.WebMercatorTiles
import kotlin.math.ln
import android.Manifest
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import au.opendepth.app.data.OverlayLayerRepository
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.diagnostics.ResourceTracker
import au.opendepth.app.download.redactUrl
import au.opendepth.app.gdal.GdalSupport
import au.opendepth.app.gdal.GdalTileCache
import au.opendepth.app.gdal.GdalTileSource
import au.opendepth.app.geotiff.DepthGrid
import au.opendepth.app.geotiff.DepthGridRenderer
import au.opendepth.app.geotiff.DepthSource
import au.opendepth.app.geotiff.GeoTiffReader
import au.opendepth.app.geotiff.InMemoryDepthGrid
import au.opendepth.app.geotiff.ShallowWater
import au.opendepth.app.geotiff.TiledDepthPyramid
import au.opendepth.app.model.ChartInfo
import au.opendepth.app.model.ContourSettings
import au.opendepth.app.model.DepthRampSettings
import au.opendepth.app.model.GeoBounds
import au.opendepth.app.model.LayerKind
import au.opendepth.app.model.MapCredit
import au.opendepth.app.model.MapCredits
import au.opendepth.app.model.OverlayLayer
import au.opendepth.app.nav.DepthUnit
import au.opendepth.app.settings.XyzTilePreset
import au.opendepth.app.storage.AppOwnedArtifacts
import au.opendepth.app.storage.DescriptorPaths
import au.opendepth.app.storage.GeoTiffImporter
import au.opendepth.app.storage.MbtilesImporter
import au.opendepth.app.storage.RealPathResolver
import au.opendepth.app.terrain.TerrainDrape
import au.opendepth.app.tiles.LocalTileServer
import au.opendepth.app.util.UserFacingErrors
import au.opendepth.app.util.openOnIoClosingOnCancel
import au.opendepth.app.util.runCatchingCancellable
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngQuad
import org.maplibre.android.maps.Style
import org.maplibre.android.style.layers.FillLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.RasterLayer
import org.maplibre.android.style.sources.ImageSource
import org.maplibre.android.style.sources.RasterSource
import org.maplibre.android.style.sources.TileSet
import org.maplibre.android.style.sources.VectorSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.ceil
import kotlin.math.floor

/**
 * Owns the ordered overlay stack: imported MBTiles archives, imported GeoTIFF
 * rasters, remote XYZ tile overlays and charts made on the phone.
 *
 * The list runs bottom to top. Every overlay is inserted below
 * [MapLayerIds.OVERLAY_ANCHOR], so appending puts a new layer on top of the
 * existing overlays while still leaving waypoints, routes and measurements
 * above everything.
 *
 * A hidden layer is not on the map at all, and holds nothing for drawing:
 * hiding one takes its sources and layers off the style and gives back its
 * memory ([rest]); showing it puts it back in its place in the stack. One
 * hidden when the app starts is not opened until it is shown ([asleep]).
 */
class OverlayLayerController(
    private val context: Context,
    private val mapHolder: MapHolder,
    private val repository: OverlayLayerRepository,
    private val scope: CoroutineScope,
    private val onStackChanged: () -> Unit,
    private val onMessage: (String) -> Unit,
    /** A layer was shown or hidden (its credit and the depth readout change; the list itself doesn't). */
    private val onVisibilityChanged: () -> Unit = {},
    /**
     * Colours refitted to the screen as the chart moved ([setRamp] with persistNow false): only
     * what shows the colours needs redoing. The depths are the same, so the route and measure
     * depth checks and the crosshair depth ([onStackChanged]) are left alone.
     */
    private val onRampRefitted: () -> Unit = {},
    /** The unit depths are written in on contour lines, as chosen in Boat & navigation. */
    depthUnit: () -> DepthUnit = { DepthUnit.METRES }
) {
    private val layers = mutableListOf<OverlayLayer>()
    private val databases = mutableMapOf<String, SQLiteDatabase>()
    private val depthSources = mutableMapOf<String, DepthSource>()
    private val imageBitmaps = mutableMapOf<String, Bitmap>()
    private val layerBounds = mutableMapOf<String, GeoBounds>()
    private val renderTargets = mutableMapOf<String, DepthGridRenderer.Target>()

    // A whole-grid depth layer's picture is drawn off the main thread, when it
    // goes on the map and when it is recoloured (a 4096-cell grid takes long
    // enough to freeze the UI). [renderLock] guards [renderTargets] and the
    // other drawing caches, and is only ever held for a moment. Each layer's
    // own [drawLockFor] is held for the whole of a drawing, and for every
    // other touch of its reused bitmap (handing it to MapLibre, recycling
    // it), so the main thread never waits for a drawing.
    private val renderLock = Any()
    private val drawLocks = ConcurrentHashMap<String, ReentrantLock>()
    private val recolourJobs = mutableMapOf<String, Job>()

    private fun drawLockFor(id: String): ReentrantLock = drawLocks.getOrPut(id) { ReentrantLock() }

    /** The contour lines of the depth layers that have them on. */
    private val contours = DepthContourLayers(mapHolder, scope, depthUnit)

    /** Serves MBTiles and GDAL tiles to MapLibre; started with the first such layer, stopped after the last. */
    private var tileServer: LocalTileServer? = null

    private var restoreJob: Job? = null
    private var restored = false

    /** Decides which files [remove] and the post-restore sweep may delete; see its doc. */
    private val artifacts = AppOwnedArtifacts(
        context.filesDir,
        listOf(
            MBTILES_DIR, GEOTIFF_TILE_CACHE_DIR, SEABED_DIR, GeoTiffImporter.SURVEY_COPY_DIR,
            LEGACY_GEOTIFF_DIR, LEGACY_GEOTIFF_PYRAMID_DIR, CHART_DIR
        )
    )

    /** While the first restore runs: the stack it is reloading, and layers added before it began. */
    private var restoreSaved: List<OverlayLayer>? = null
    private var restoreAddedEarly: List<OverlayLayer> = emptyList()

    /** Told a layer's id once it has been removed (tools that worked on it let go of what they found). Main thread. */
    private val removedListeners = mutableListOf<(String) -> Unit>()

    fun addRemovedListener(listener: (String) -> Unit) {
        removedListeners += listener
    }

    /** The newest [attachOrRestore] caller's callback, run when the restore finishes. */
    private var pendingRestoreCompletion: (() -> Unit)? = null

    /**
     * Saved layers that failed to reload this session although their file was
     * not confirmed missing (a revoked permission, a damaged file, a transient
     * error). Kept in the saved stack — below the loaded layers — and tried
     * again on the next launch; never drawn, and removable from the panel.
     */
    private val unloaded = mutableListOf<OverlayLayer>()

    /**
     * Hidden layers whose file is closed, so nothing of theirs is in memory:
     * those hidden when the app started (never opened), and those hidden
     * since ([rest]). Showing one, or using one of its tools, opens it again
     * ([wake]). Only layers [LayerStack.closesWhenHidden] says so are ever
     * here, and every id here is in [layers].
     */
    private val asleep = mutableSetOf<String>()

    /** Layers whose file is being opened again, and what waits for each. */
    private val wakeJobs = mutableMapOf<String, Job>()
    private val wakeWaiters = mutableMapOf<String, MutableList<Waiter>>()

    /**
     * Waiters whose layer finished opening while a new style was loading
     * (the basemap changed): they run once the stack is back on the map.
     */
    private val deferredWaiters = mutableMapOf<String, MutableList<Waiter>>()

    /** What each layer's tools are using it for: a hidden layer in use is not closed (see [endUse]). */
    private val uses = LayerUses()

    /** A tool waiting for a layer's file to open: [run] once it is, or only [done] if it never is. */
    private class Waiter(val run: (OverlayLayer) -> Unit, val done: () -> Unit)

    /**
     * The visible depth layers' sources, topmost first, for reading off the
     * main thread (the depth readout, navigation's shallow-water look-ahead).
     * A new list is put here on the main thread each time a layer is shown,
     * hidden, opened, closed, moved, added or removed; a list once put here
     * is never changed.
     */
    @Volatile
    private var visibleDepthSnapshot: List<DepthSource> = emptyList()

    /** Counts what [say] has told the user, so a load that already explained its failure is not explained twice. */
    private var messagesSaid = 0

    private fun say(message: String) {
        messagesSaid++
        onMessage.invoke(message)
    }

    /** Top-to-bottom order, as listed in the layers panel. */
    val stackTopFirst: List<OverlayLayer> get() = layers.asReversed().toList()

    /** Saved layers that could not be loaded this session; see [unloaded]. */
    val unavailableLayers: List<OverlayLayer> get() = unloaded.toList()

    /** Layers the local tile server currently serves — for the debug resource snapshot. */
    val serverLayerCount: Int get() = tileServer?.activeLayerCount ?: 0

    /**
     * The depth data backing a GeoTIFF layer, or null for other kinds, and
     * for a hidden layer whose file is closed (see [whenAwake]).
     */
    fun depthSourceFor(id: String): DepthSource? = depthSources[id]

    /** The finest zoom a depth layer's tiles are drawn at (0 for one held in memory), for tools reading the depths on screen. */
    fun depthTileZoom(id: String): Int {
        val source = depthSources[id] as? GdalTileSource ?: return 0
        val layer = layers.firstOrNull { it.id == id } ?: return 0
        return gdalMaxTileZoom(layer, source.colourTileSize).toInt()
    }

    /** Whether [layer] holds depths (so has colours, contour lines and a 3D view), known even while its file is closed. */
    fun isDepthLayer(layer: OverlayLayer): Boolean =
        layer.kind != LayerKind.CHART &&
            (depthSources.containsKey(layer.id) || (layer.id in asleep && LayerStack.holdsDepths(layer)))

    /** The saved layers are still being opened (just after a start): an empty list doesn't mean there are none. */
    val isOpeningSaved: Boolean get() = !restored

    /** True for a hidden layer whose file is closed. */
    fun isAsleep(id: String): Boolean = id in asleep

    /**
     * Runs [then] with the layer once its file is open: straight away for
     * most, and for a hidden layer whose file is closed after opening it
     * (without showing it). Nothing runs when the file cannot be opened; the
     * user is told. Used by a layer's own tools: its colours, 3D view and
     * "go to".
     *
     * The layer is in [use] from now until [then] calls the `done` it is
     * given, once it has finished with the layer (the sheet or the view
     * closed); a hidden layer is closed again when its last use is done.
     * Returns false, doing nothing, while that use of the layer is already
     * waiting or under way: a second tap on the same tool is ignored.
     */
    fun whenAwake(id: String, use: LayerUse, then: (layer: OverlayLayer, done: () -> Unit) -> Unit): Boolean {
        val layer = layers.firstOrNull { it.id == id } ?: return false
        if (!uses.begin(id, use)) return false
        var ended = false
        val done = {
            if (!ended) {
                ended = true
                endUse(id, use)
            }
        }
        if (id in asleep) wake(id, Waiter({ opened -> then(opened, done) }, done)) else then(layer, done)
        return true
    }

    /**
     * Closes again every hidden layer that was opened for one of its tools
     * and that no tool is using any more: hidden layers hold nothing between uses.
     */
    fun restHidden() {
        layers.toList().forEach { layer ->
            if (!layer.visible && layer.id !in asleep && LayerStack.closesWhenHidden(layer) && !uses.inUse(layer.id)) {
                rest(layer)
            }
        }
    }

    /** One use of a layer is done ([whenAwake]): a hidden layer no tool is using any more is closed again. */
    private fun endUse(id: String, use: LayerUse) {
        if (!uses.end(id, use)) return
        val layer = layers.firstOrNull { it.id == id } ?: return
        if (!layer.visible && id !in asleep && LayerStack.closesWhenHidden(layer)) rest(layer)
    }

    /** Runs the tools that waited for a layer to open while a new style loaded, once the stack is back on the map. */
    private fun runDeferredWaiters() {
        if (deferredWaiters.isEmpty() || mapHolder.style == null) return
        val due = deferredWaiters.toList()
        deferredWaiters.clear()
        due.forEach { (id, waiters) ->
            val layer = layers.firstOrNull { it.id == id }
            waiters.forEach { waiter -> if (layer != null && id !in asleep) waiter.run(layer) else waiter.done() }
        }
    }

    /** Puts a fresh [visibleDepthSnapshot]: a layer was shown, hidden, opened, closed, moved, added or removed. */
    private fun refreshDepthSnapshot() {
        visibleDepthSnapshot = layers.asReversed().filter { it.visible }.mapNotNull { depthSources[it.id] }
    }

    // Style lifecycle -------------------------------------------------------

    /**
     * Loads the saved layers the first time, then adds them all to the current
     * style. Called after every style rebuild.
     *
     * A rebuild during the first load doesn't cancel it (that would leak what it
     * had opened and read every file again): each layer goes onto whichever
     * style is current when it's ready, and only the newest [onComplete] runs.
     */
    fun attachOrRestore(generation: Int, onComplete: () -> Unit) {
        DiagnosticLog.log(
            TAG,
            "attachOrRestore: generation=$generation restored=$restored loaded=${layers.size} " +
                "restoreJobActive=${restoreJob?.isActive == true} styleCurrent=${mapHolder.styleFor(generation) != null}"
        )

        if (restored) {
            DiagnosticLog.log(TAG, "attachOrRestore: already restored, re-attaching ${layers.map { "${it.kind}:${it.name}" }}")
            attachAll(generation)
            runDeferredWaiters()
            onComplete()
            return
        }

        if (restoreJob?.isActive == true) {
            DiagnosticLog.log(
                TAG,
                "attachOrRestore: restore already in progress, joining it for generation=$generation; " +
                    "re-attaching ${layers.size} already-loaded layer(s)"
            )
            attachAll(generation)
            runDeferredWaiters()
            pendingRestoreCompletion = onComplete
            return
        }

        // Layers added before the first restore (a finished download opened while
        // the style loads) go back on top of the restored stack. persist() hasn't
        // saved them, so the saved stack still has every earlier layer.
        val addedBeforeRestore = layers.toList()
        layers.clear()

        val saved = chartsOnTheirDepthFiles(repository.load())
        restoreSaved = saved
        restoreAddedEarly = addedBeforeRestore
        DiagnosticLog.log(
            TAG,
            "restore: ${saved.size} persisted record(s): " +
                saved.joinToString {
                    "${it.kind}:${it.name}(id=${it.id}, visible=${it.visible}, opacity=${it.opacity}, " +
                        "gdalOnDemand=${it.gdalOnDemand}, source=${loggableSource(it)})"
                }
        )
        if (saved.isEmpty()) {
            addedBeforeRestore.forEach { layer ->
                layers.add(layer)
                attach(layer, generation)
            }
            refreshDepthSnapshot()
            restored = true
            if (addedBeforeRestore.isNotEmpty()) {
                persist()
                onStackChanged()
            }
            onComplete()
            return
        }

        pendingRestoreCompletion = onComplete
        restoreJob = scope.launch {
            val missing = mutableListOf<OverlayLayer>()
            for (record in saved) {
                if (!record.visible && LayerStack.closesWhenHidden(record)) {
                    // Hidden: listed in its place, but its file is not opened until it is shown.
                    // A file that is gone drops its layer, as for one on show (only asked whether it is there).
                    val gone = isConfirmedMissing(record)
                    if (!isActive) {
                        DiagnosticLog.log(TAG, "restore CANCELLED at hidden ${record.kind}:${record.name}")
                        return@launch
                    }
                    if (gone) {
                        DiagnosticLog.log(TAG, "restore ${record.kind}:${record.name} -> hidden, file confirmed missing (dropped)")
                        missing += record
                        continue
                    }
                    layers.add(record)
                    asleep += record.id
                    DiagnosticLog.log(TAG, "restore ${record.kind}:${record.name} -> hidden, left unopened")
                    continue
                }
                val prepared = prepare(record)
                // Only a file confirmed gone drops its layer; any other failure
                // keeps the record to retry next launch (see [unloaded]).
                val confirmedMissing = prepared == null && isConfirmedMissing(record)
                DiagnosticLog.log(
                    TAG,
                    "restore prepare ${record.kind}:${record.name} -> " +
                        when {
                            prepared != null -> "ok"
                            confirmedMissing -> "NULL, file confirmed missing (dropped)"
                            else -> "NULL, file not confirmed missing (kept, retried next launch)"
                        }
                )
                if (!isActive) {
                    // Only release() cancels a restore now, and the opens in
                    // prepare() close their own resource if cancelled
                    // mid-open; this covers a cancel landing after it returned.
                    DiagnosticLog.log(TAG, "restore CANCELLED after preparing ${record.kind}:${record.name}; discarding")
                    prepared?.discard()
                    return@launch
                }
                when {
                    prepared != null -> {
                        commit(prepared)
                        attach(prepared.layer, mapHolder.generation)
                        refreshDepthSnapshot()
                    }
                    confirmedMissing -> missing += record
                    else -> unloaded += record
                }
            }

            if (missing.isNotEmpty()) {
                DiagnosticLog.log(
                    TAG,
                    "restore PRUNING records whose file is confirmed missing: " +
                        missing.joinToString { "${it.kind}:${it.name}(${loggableSource(it)})" }
                )
                say(
                    "Removed from your layers because the file is no longer on this device: " +
                        missing.joinToString { it.name }
                )
            }
            addedBeforeRestore.forEach { layer ->
                layers.add(layer)
                attach(layer, mapHolder.generation)
            }
            refreshDepthSnapshot()
            restored = true
            restoreSaved = null
            restoreAddedEarly = emptyList()
            // Always: changes made to layers while restore ran were held back.
            persist()
            DiagnosticLog.log(
                TAG,
                "restore complete: ${layers.size}/${saved.size} layer(s) loaded, generation=${mapHolder.generation}"
            )
            onStackChanged()
            ResourceTracker.snapshot(context, "restore complete", serverLayerCount)
            sweepOrphanedArtifacts()
            runDeferredWaiters()
            val completion = pendingRestoreCompletion
            pendingRestoreCompletion = null
            completion?.invoke()
        }
    }

    /**
     * Deletes app files no saved layer uses (left by older builds or a crashed
     * import). Runs once after the restore, when every layer is known; files
     * from this session are never touched (see [AppOwnedArtifacts.sweepOrphans]).
     */
    private fun sweepOrphanedArtifacts() {
        // Restore has just persisted exactly these, so they are the saved stack.
        val referenced = (unloaded + layers).flatMap(::artifactPathsOf)
        scope.launch(Dispatchers.IO) {
            val deleted = artifacts.sweepOrphans(referenced, olderThanMillis = PROCESS_START_MILLIS)
            if (deleted.isNotEmpty()) {
                DiagnosticLog.log(
                    TAG,
                    "orphan sweep: deleted ${deleted.size} file(s), ${deleted.sumOf { it.length() }} bytes: " +
                        deleted.joinToString { it.name }
                )
            }
        }
    }

    /** Re-adds every already-loaded layer to a freshly created style. */
    fun attachAll(generation: Int) {
        layers.forEach { layer ->
            if (!mapHolder.isCurrent(generation)) return
            attach(layer, generation)
        }
    }

    /** Removes and re-adds the whole stack, applying the current order. */
    private fun reattachStack() {
        val style = mapHolder.style ?: return
        layers.forEach { layer -> detach(style, layer.id) }
        layers.forEach { layer -> attach(layer, mapHolder.generation) }
    }

    // Adding layers ---------------------------------------------------------

    fun addMbtiles(imported: MbtilesImporter.ImportedMbtiles, attribution: String = "") {
        val id = OverlayLayerRepository.newLayerId()
        databases[id] = imported.database

        val layer = OverlayLayer(
            id = id,
            kind = LayerKind.MBTILES,
            name = imported.displayName,
            source = imported.file.absolutePath,
            attribution = attribution
        )
        // Imagery and raster charts go under depth surveys; a vector chart's
        // lines and labels stay on top.
        val metadata = readMbtilesMetadata(imported.database)
        mbtilesMetadata[id] = metadata
        appendLayer(layer, belowDepthLayers = !metadata.isVector)
    }

    /** The loaded layer opened from [source] (a picked document's URI), if any. */
    fun layerWithSource(source: String): OverlayLayer? = layers.firstOrNull { it.source == source }

    /** Where a loaded layer lies, when known. */
    fun boundsOf(id: String): GeoBounds? = layerBounds[id] ?: depthSources[id]?.bounds

    private val layerMinZoom = mutableMapOf<String, Double>()
    /** Each MBTiles layer's metadata, read once (off the main thread on restore): attaching runs at every style change. */
    private val mbtilesMetadata = mutableMapOf<String, MbtilesMetadata>()

    /** The least zoom a layer draws at (an MBTiles pack's minzoom), when it has one. */
    fun minZoomOf(id: String): Double? = layerMinZoom[id]

    /** The deepest zoom an MBTiles pack holds, once it has been read (the offline test's list). */
    fun packMaxZoomOf(id: String): Int? = mbtilesMetadata[id]?.maxZoom

    /**
     * The raster layers that can cover the 3D terrain, top of the stack
     * first: offline MBTiles packs, read straight from the file, and XYZ
     * links. Vector packs (contours) are left out.
     */
    fun terrainDrapes(): List<TerrainDrape> = stackTopFirst.mapNotNull { layer ->
        when (layer.kind) {
            LayerKind.XYZ -> TerrainDrape(
                layer.id, layer.name, 0, layer.maxZoom.coerceIn(1, OverlayLayer.DEFAULT_MAX_ZOOM),
                urlTemplate = layer.source, attribution = MapCredits.current(layer.attribution)
            )
            LayerKind.MBTILES -> {
                val database = databases[layer.id] ?: return@mapNotNull null
                val metadata = mbtilesMetadata.getOrPut(layer.id) { readMbtilesMetadata(database) }
                if (metadata.isVector) return@mapNotNull null
                TerrainDrape(
                    layer.id, layer.name, metadata.minZoom, metadata.maxZoom,
                    attribution = MapCredits.current(layer.attribution.ifBlank { metadata.attribution }),
                    bounds = metadata.bounds ?: layerBounds[layer.id]
                ) { z, x, y ->
                    // MBTiles rows count from the south (TMS). The layer may be
                    // removed, and its file closed, while the 3D view reads it.
                    runCatching {
                        database.rawQuery(
                            "SELECT tile_data FROM tiles WHERE zoom_level = ? AND tile_column = ? AND tile_row = ? LIMIT 1",
                            arrayOf(z.toString(), x.toString(), ((1 shl z) - 1 - y).toString())
                        ).use { cursor -> if (cursor.moveToFirst()) cursor.getBlob(0) else null }
                    }.getOrNull()
                }
            }
            LayerKind.GEOTIFF, LayerKind.CHART -> null
        }
    }

    // Charts ----------------------------------------------------------------

    /** A tile cache for a chart's own reading of its depth file: app-owned, removed with the chart. */
    private fun newChartCachePath(): String =
        File(File(context.filesDir, CHART_DIR), "chart_${System.currentTimeMillis()}_${(0..9999).random()}.tiles").absolutePath

    /**
     * A chart of depth layer [from] as a layer of its own, on top of the
     * stack, with [from]'s credit: it reads [from]'s file itself (so it draws
     * whether [from] is shown or not) and draws it tile by tile as a chart
     * ([ChartTiles]). Nothing is built first. Returns its id.
     */
    fun addChart(name: String, from: OverlayLayer, info: ChartInfo, attribution: String): String {
        val id = OverlayLayerRepository.newLayerId()
        info.bounds?.let { layerBounds[id] = it }
        // Opened like a hidden depth layer, and put on the map once its file is open.
        asleep += id
        appendLayer(
            OverlayLayer(
                id = id,
                kind = LayerKind.CHART,
                name = name,
                source = from.source,
                attribution = attribution,
                gdalOnDemand = from.gdalOnDemand,
                gdalCachePath = if (from.gdalOnDemand) newChartCachePath() else null,
                maxZoom = from.maxZoom,
                chart = info
            )
        )
        wake(id)
        return id
    }

    /** Chart layer [id] with new settings: drawn again in its place. False when the layer is gone. */
    fun replaceChart(id: String, info: ChartInfo): Boolean {
        if (layers.none { it.id == id && it.kind == LayerKind.CHART }) return false
        val layer = updateLayer(id) { it.copy(chart = info) } ?: return false
        info.bounds?.let { layerBounds[id] = it }
        attach(layer, mapHolder.generation)
        persist()
        onStackChanged()
        return true
    }

    /**
     * Charts saved by 1.5.6 were a GeoJSON file of their own; now a chart
     * reads its depth layer's file. Each such chart is pointed at the file
     * of the depth layer it was made from (its old file is then swept up as
     * unused); one whose depth layer is gone is left as it was, and can't open.
     */
    private fun chartsOnTheirDepthFiles(saved: List<OverlayLayer>): List<OverlayLayer> {
        val byId = saved.associateBy { it.id }
        return saved.map { layer ->
            if (layer.kind != LayerKind.CHART || !layer.source.endsWith(".geojson")) return@map layer
            val from = layer.chart?.fromLayerId?.let(byId::get)?.takeIf { it.kind == LayerKind.GEOTIFF } ?: return@map layer
            DiagnosticLog.log(TAG, "chart ${layer.name}: now drawn from ${from.name}'s file")
            layer.copy(
                source = from.source,
                gdalOnDemand = from.gdalOnDemand,
                gdalCachePath = if (from.gdalOnDemand) newChartCachePath() else null,
                maxZoom = from.maxZoom
            )
        }
    }

    /** Adds the imported file as a new layer and returns its id. */
    fun addGeoTiff(imported: GeoTiffImporter.ImportedGeoTiff, attribution: String = ""): String {
        val id = OverlayLayerRepository.newLayerId()

        var gdalOnDemand = false
        var gdalCachePath: String? = null
        var maxZoom = OverlayLayer.DEFAULT_MAX_ZOOM

        val (source, ramp) = when (imported) {
            is GeoTiffImporter.ImportedGeoTiff.InMemory -> {
                val result = imported.result
                layerBounds[id] = result.bounds
                imported.sourceUri to when (result) {
                    is GeoTiffReader.Result.Depth -> {
                        depthSources[id] = InMemoryDepthGrid(result.grid)
                        autoFitRamp(result.grid)
                    }

                    is GeoTiffReader.Result.Image -> {
                        imageBitmaps[id] = mercatorPicture(result.bitmap, result.bounds)
                        null
                    }
                }
            }

            is GeoTiffImporter.ImportedGeoTiff.OnDemand -> {
                val tileSource = imported.tileSource
                layerBounds[id] = tileSource.bounds
                depthSources[id] = tileSource
                gdalOnDemand = true
                gdalCachePath = imported.cacheFile.absolutePath
                maxZoom = tileSource.nativeMaxZoom
                imported.sourceUri to autoFitRamp(tileSource)
            }
        }

        appendLayer(
            OverlayLayer(
                id = id,
                kind = LayerKind.GEOTIFF,
                name = imported.displayName,
                source = source,
                ramp = ramp,
                attribution = attribution,
                maxZoom = maxZoom,
                gdalOnDemand = gdalOnDemand,
                gdalCachePath = gdalCachePath
            )
        )
        return id
    }

    /**
     * Puts newer depths where depth layer [id] is: the same place in the stack, name, opacity,
     * contour lines and colours, and the charts made from it drawn from the new file. Then the old
     * layer and its file go. Colours still on the range fitted to the old depths are fitted to the
     * new ones, so nothing deeper is hidden. Returns the new layer's id.
     */
    fun replaceGeoTiff(id: String, imported: GeoTiffImporter.ImportedGeoTiff, attribution: String): String {
        val old = layers.firstOrNull { it.id == id }
        val oldFit = depthSources[id]?.let { autoFitRamp(it) }
        val newId = addGeoTiff(imported, attribution)
        // Removed while the new depths were on their way: they are simply added.
        if (old == null) return newId
        val fitted = layers.first { it.id == newId }.ramp
        val ramp = old.ramp?.let { was ->
            val untouched = oldFit != null && was.shallowMetres == oldFit.shallowMetres && was.deepMetres == oldFit.deepMetres
            if (untouched && fitted != null) was.copy(shallowMetres = fitted.shallowMetres, deepMetres = fitted.deepMetres) else was
        }
        ramp?.let { setRamp(newId, it) }
        takePlaceOf(old, newId)
        old.contours?.let { setContours(newId, it) }
        layers.filter { it.kind == LayerKind.CHART && it.source == old.source }.forEach { chart ->
            val from = layers.first { it.id == newId }
            val info = (chart.chart ?: return@forEach).copy(fromLayerId = newId)
            takePlaceOf(chart, addChart(chart.name, from, info, attribution))
            remove(chart.id)
        }
        remove(id)
        return newId
    }

    /** Gives layer [newId] (just added, on top) [old]'s name, opacity and place, right above it. */
    private fun takePlaceOf(old: OverlayLayer, newId: String) {
        updateLayer(newId) { it.copy(name = old.name) }
        setOpacity(newId, old.opacity, persistNow = false)
        move(newId, layers.indexOfFirst { it.id == old.id } + 1 - layers.indexOfFirst { it.id == newId })
        if (!old.visible) setVisible(newId, false)
    }

    fun addXyz(
        name: String,
        urlTemplate: String,
        attribution: String,
        opacity: Float = 1f,
        maxZoom: Int = OverlayLayer.DEFAULT_MAX_ZOOM
    ) {
        appendLayer(
            OverlayLayer(
                id = OverlayLayerRepository.newLayerId(),
                kind = LayerKind.XYZ,
                name = name,
                source = urlTemplate,
                opacity = opacity.coerceIn(0f, 1f),
                attribution = attribution,
                maxZoom = maxZoom
            ),
            // Online imagery/maps are opaque: under any depth survey.
            belowDepthLayers = true
        )
    }

    fun addXyzPreset(preset: XyzTilePreset, opacity: Float = 1f) {
        addXyz(
            name = preset.label,
            urlTemplate = preset.urlTemplate,
            attribution = preset.attribution,
            opacity = opacity,
            maxZoom = preset.maxZoom
        )
    }

    /**
     * Adds [layer] at the top, or with [belowDepthLayers] just under the
     * lowest depth survey: an opaque imagery download or online map layered
     * over a survey hid it completely.
     */
    private fun appendLayer(layer: OverlayLayer, belowDepthLayers: Boolean = false) {
        val lowestDepth = layers.indexOfFirst(::isDepthLayer)
        if (belowDepthLayers && lowestDepth >= 0) {
            layers.add(lowestDepth, layer)
            reattachStack()
        } else {
            layers.add(layer)
            attach(layer, mapHolder.generation)
        }
        refreshDepthSnapshot()
        persist()
        onStackChanged()
        ResourceTracker.snapshot(context, "layer attach ${layer.kind}", serverLayerCount)
    }

    // Mutating layers -------------------------------------------------------

    /**
     * Shows a layer, or hides it. A hidden layer is taken off the map and
     * gives back what it held for drawing ([rest]); shown again, it goes back
     * in its place in the stack with its opacity, colours and contour lines
     * as they were (for a layer whose file was closed, once that is open again).
     */
    fun setVisible(id: String, visible: Boolean) {
        val was = layers.firstOrNull { it.id == id }?.visible
        val layer = updateLayer(id) { it.copy(visible = visible) }
        // Logged so a layer that restores hidden can be traced back to when
        // it was hidden (the other writer of visible=false is a layer that
        // could not be opened when shown; see [wake]).
        DiagnosticLog.log(
            TAG,
            "setVisible: layer=${layer?.name ?: "unknown"} (id=$id) visible=$visible " +
                "restored=$restored loaded=${layers.size} asleep=${id in asleep}"
        )
        if (layer != null && was != visible) {
            when {
                !visible -> rest(layer)
                id in asleep -> wake(id)
                else -> attach(layer, mapHolder.generation)
            }
        }
        refreshDepthSnapshot()
        persist()
        onVisibilityChanged()
    }

    /**
     * Takes a hidden layer off the map and gives back what it held: its map
     * sources and layers (and with them the map's own copies of its picture
     * or tiles), its rendered picture and shading, its contour lines, and its
     * place on the tile server. A GeoTIFF's file is closed as well, with its
     * decoded depths and tile caches in memory ([asleep]); an MBTiles pack
     * keeps only its open file (see [LayerStack.closesWhenHidden]).
     *
     * What is saved with the layer (opacity, colours, contour lines, order)
     * is untouched, and where it lies is remembered, so "go to" still works.
     *
     * A layer one of its tools is still using (its colours, its 3D view, a
     * "go to" waiting for it to open; see [whenAwake]) only comes off the
     * map: its file stays open until the last use is done ([endUse]).
     */
    private fun rest(layer: OverlayLayer) {
        val id = layer.id
        mapHolder.style?.let { style -> detach(style, id) }
        // As in release(): off the server before closing what it served from.
        tileServer?.let { server ->
            server.removeMbtiles(id)
            server.removeGdal(id)
        }
        contours.forget(id)
        if (LayerStack.closesWhenHidden(layer) && uses.inUse(id)) {
            stopTileServerIfIdle()
            refreshDepthSnapshot()
            DiagnosticLog.log(TAG, "rest ${layer.kind}:${layer.name}: off the map, kept open while in use")
            return
        }
        wakeJobs.remove(id)?.cancel()
        wakeWaiters.remove(id)
        // A colour change still on its way never reached the saved tiles.
        val recolouring = recolourJobs.remove(id)?.let { job -> job.isActive.also { job.cancel() } } == true
        giveBackDrawing(id)
        if (LayerStack.closesWhenHidden(layer)) {
            depthSources.remove(id)?.let(::closeOffMainThread)
            imageBitmaps.remove(id)
            asleep += id
            if (recolouring && layer.gdalOnDemand) emptySavedColourTiles(layer)
        } else if (layer.kind == LayerKind.MBTILES) {
            // The pack's file stays open; SQLite lets go of the pages it read for the map.
            runCatching { SQLiteDatabase.releaseMemory() }
        }
        stopTileServerIfIdle()
        refreshDepthSnapshot()
        DiagnosticLog.log(TAG, "rest ${layer.kind}:${layer.name}: off the map, asleep=${id in asleep}")
        // Queued behind this layer's close, so the counts reflect it.
        val serverLayers = serverLayerCount
        RELEASE_EXECUTOR.execute { ResourceTracker.snapshot(context, "layer hide ${layer.kind}", serverLayers) }
    }

    /**
     * Opens a hidden layer's closed file again, off the main thread, and puts
     * the layer on the map if it is on show by then; [then] runs once it is
     * open. One load at a time for a layer. If the file cannot be opened the
     * layer goes back to hidden and the user is told.
     */
    private fun wake(id: String, waiter: Waiter? = null) {
        waiter?.let { wakeWaiters.getOrPut(id) { mutableListOf() } += it }
        if (wakeJobs[id]?.isActive == true) return
        val record = layers.firstOrNull { it.id == id } ?: return
        DiagnosticLog.log(TAG, "wake ${record.kind}:${record.name}: opening its file again")
        wakeJobs[id] = scope.launch {
            // A file closed by hiding the layer a moment ago is let go of first.
            awaitReleases()
            val saidBefore = messagesSaid
            // Anything that goes wrong (too little memory for a big file, say) counts as not opened.
            val prepared = runCatchingCancellable { prepare(record) }
                .onFailure { DiagnosticLog.logError(TAG, "wake ${record.kind}:${record.name} FAILED", it) }
                .getOrNull()
            val mine = wakeJobs[id] === coroutineContext[Job]
            val index = layers.indexOfFirst { it.id == id }
            if (!isActive || !mine || index < 0 || id !in asleep) {
                // Hidden again, or removed, as the read finished: a later load, if any, is the one that counts.
                prepared?.discard()
                return@launch
            }
            wakeJobs.remove(id)
            if (prepared == null) {
                DiagnosticLog.log(TAG, "wake ${record.kind}:${record.name}: could not be opened, left hidden")
                if (messagesSaid == saidBefore) say("Could not open ${record.name}: its file may have been moved or deleted")
                if (layers[index].visible) {
                    layers[index] = layers[index].copy(visible = false)
                    refreshDepthSnapshot()
                    persist()
                    onStackChanged()
                }
                // Nothing to run them with: their uses are over.
                wakeWaiters.remove(id)?.forEach { it.done() }
                return@launch
            }
            publish(prepared)
            asleep -= id
            refreshDepthSnapshot()
            // What is saved with the layer may have changed while its file was read:
            // only colours it never had are taken from the read.
            val current = layers[index]
            val coloursFitted = current.ramp == null && prepared.layer.ramp != null
            if (coloursFitted) layers[index] = current.copy(ramp = prepared.layer.ramp)
            val layer = layers[index]
            if (layer.visible) attach(layer, mapHolder.generation)
            if (coloursFitted) {
                persist()
                onStackChanged()
            } else {
                // Its depths can be read again: the readout under the crosshair may change.
                onVisibilityChanged()
            }
            val waiters = wakeWaiters.remove(id).orEmpty()
            if (mapHolder.style != null) {
                waiters.forEach { it.run(layer) }
            } else if (waiters.isNotEmpty()) {
                // A new style is loading (the basemap changed): they run once the stack is back on it.
                deferredWaiters.getOrPut(id) { mutableListOf() } += waiters
            }
            ResourceTracker.snapshot(context, "layer show ${layer.kind}", serverLayerCount)
        }
    }

    /** Waits, off the main thread, for every close queued so far to have run (they run in order on one thread). */
    private suspend fun awaitReleases() {
        withContext(Dispatchers.IO) { runCatching { RELEASE_EXECUTOR.submit(Runnable { }).get() } }
    }

    /**
     * Empties the saved colour tiles of a big survey whose file is closed:
     * they were drawn in colours that have changed since, and would be shown
     * as they are when the layer is opened again (only a change of tile size
     * or shallow-water mark empties them on opening).
     */
    private fun emptySavedColourTiles(layer: OverlayLayer) {
        val path = layer.gdalCachePath ?: return
        // On the thread the layer's own close runs on, so behind it.
        RELEASE_EXECUTOR.execute {
            runCatching { GdalTileCache.open(File(path), STALE_COLOURS_KEY).close() }
                .onFailure { DiagnosticLog.logError(TAG, "emptying the saved colour tiles of ${layer.name} FAILED", it) }
        }
    }

    fun setOpacity(id: String, opacity: Float, persistNow: Boolean) {
        updateLayer(id) { it.copy(opacity = opacity.coerceIn(0f, 1f)) }
            ?.let { applyPaint(it) }
        if (persistNow) persist()
    }

    fun rename(id: String, name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        updateLayer(id) { it.copy(name = trimmed) }
        persist()
        onStackChanged()
    }

    /**
     * Applies a new depth-colour tile size (from the GeoTIFF quality setting)
     * to every GDAL-backed layer, and re-attaches them so MapLibre fetches
     * the sharper tiles instead of its cached ones.
     */
    fun setGdalTileSize(size: Int) {
        GdalTileSource.defaultColourTileSize = size
        val changed = layers.toList().mapNotNull { layer ->
            val source = depthSources[layer.id] as? GdalTileSource ?: return@mapNotNull null
            if (source.colourTileSize == size) null else layer to source
        }
        if (changed.isEmpty()) return
        // Emptying a big tile cache takes a while, so it runs off the main
        // thread; on it, Android would report the app as not responding.
        scope.launch {
            withContext(Dispatchers.IO) { changed.forEach { (_, source) -> source.setColourTileSize(size) } }
            changed.forEach { (layer, _) ->
                layers.firstOrNull { it.id == layer.id }?.let { attach(it, mapHolder.generation) }
            }
        }
    }

    /**
     * Applies a new palette or depth range without re-reading the file.
     * [persistNow] is false for colours refitted to the screen as the chart
     * moves ([ScreenRampFollower]): saved with the next change, or by
     * [saveFollowedRamps] on leaving the app, not every few seconds.
     */
    fun setRamp(id: String, ramp: DepthRampSettings, persistNow: Boolean = true) {
        val before = layers.firstOrNull { it.id == id }?.ramp
        val layer = updateLayer(id) { it.copy(ramp = ramp.normalised()) } ?: return
        val saveRamp = {
            if (persistNow) persist() else followedRampsUnsaved = true
        }
        // A refit changes only the colours: a lighter callback than a change to the stack.
        val changed = if (persistNow) onStackChanged else onRampRefitted
        val depthSource = depthSources[id]
        if (depthSource == null) {
            // A hidden layer whose file is closed: the colours are saved, and drawn when it is shown.
            if (id in asleep) {
                if (layer.gdalOnDemand) emptySavedColourTiles(layer)
                saveRamp()
                changed()
            }
            return
        }
        val effectiveRamp = layer.ramp ?: ramp
        // Only following the screen turned on or off: nothing on the map looks any different.
        val drawnAlike = before != null && before.drawsLike(effectiveRamp)

        if (layer.gdalOnDemand) {
            val gdal = depthSource as? GdalTileSource
            // Colours that follow the screen change every few pans: their tiles are not
            // kept on disk (emptying and refilling a big survey's cache each time would
            // wear the storage), only drawn. Off at once, before a tile in them is drawn.
            if (effectiveRamp.followsScreen) gdal?.setColourCaching(false)
            if (drawnAlike && effectiveRamp.followsScreen) {
                tileServer?.updateGdalRamp(id, effectiveRamp)
                saveRamp()
                changed()
                return
            }
            // Tiles drawn with the old colours are in this cache and in MapLibre's: the
            // first is emptied, and the layer is re-added with a new tile URL to skip the
            // second. Emptying a big survey's cache takes a while, so it runs off the
            // main thread, and only the last of a burst of changes (a slider drag)
            // re-adds the layer.
            recolourJobs.remove(id)?.cancel()
            recolourJobs[id] = scope.launch {
                if (!effectiveRamp.followsScreen) {
                    withContext(Dispatchers.IO) { gdal?.clearCache(effectiveRamp) }
                    // Kept again from now on, unless the colours went back to following the screen meanwhile.
                    if (layers.firstOrNull { it.id == id }?.ramp?.followsScreen != true) gdal?.setColourCaching(true)
                }
                tileServer?.updateGdalRamp(id, effectiveRamp)
                layers.firstOrNull { it.id == id }?.let { attach(it, mapHolder.generation) }
            }
            saveRamp()
            changed()
            return
        }

        if (!drawnAlike) redrawInMemory(layer, depthSource, effectiveRamp)
        saveRamp()
        changed()
    }

    /** Set when colours refitted to the screen were not saved yet; see [saveFollowedRamps]. */
    private var followedRampsUnsaved = false

    /** Saves colours refitted to the screen since the last save: the app is being left. */
    fun saveFollowedRamps() {
        if (followedRampsUnsaved) persist()
    }

    /**
     * The depths last gathered from [id]'s tiles for its contour lines,
     * when they are those under [part] of the chart at [mapZoom]: the
     * screen's depths without reading them again. Null otherwise.
     */
    fun contourDepthsFor(id: String, part: GeoBounds, mapZoom: Double): au.opendepth.app.map.DepthContours.Grid? {
        val source = depthSources[id] as? GdalTileSource ?: return null
        return contours.depthsGathered(id, part, mapZoom, depthTileZoom(id), source.colourTileSize)
    }

    /**
     * Draws a whole-grid depth layer again, off the main thread, and hands
     * the new picture to the map: its colours changed, or the shallow-water mark.
     */
    private fun redrawInMemory(layer: OverlayLayer, depthSource: DepthSource, ramp: DepthRampSettings) {
        val id = layer.id
        // None while a new style loads: the layer goes back on with these colours when it is in.
        val mapSource = runCatching { mapHolder.style?.getSourceAs<ImageSource>(MapLayerIds.sourceFor(id)) }.getOrNull()
        if (mapSource == null) {
            attach(layer, mapHolder.generation)
            return
        }
        drawInBackground(layer, depthSource, ramp) { "Could not apply the new colours to ${layer.name}" }
    }

    /**
     * Draws a whole-grid depth layer's picture off the main thread, then
     * hands it to the layer's map source (the one on the map by then). Only
     * the newest drawing asked for a layer is handed over; [failure] is what
     * the user is told if it can't be drawn.
     */
    private fun drawInBackground(
        layer: OverlayLayer,
        depthSource: DepthSource,
        ramp: DepthRampSettings,
        failure: (Throwable) -> String
    ) {
        val id = layer.id
        val ticket = drawTicket(id)
        recolourJobs.remove(id)?.cancel()
        recolourJobs[id] = scope.launch {
            try {
                // Null when the layer was hidden or removed, or drawn again, before this got to draw.
                val bitmap = withContext(Dispatchers.Default) {
                    renderDepth(id, depthSource, depthSource.previewGrid(), ramp, ticket)
                } ?: return@launch
                showDrawn(id, bitmap, ticket)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                // Hidden or removed meanwhile, its depths let go of: not a failure to tell anyone about.
                if (!isActive) return@launch
                Log.e(TAG, "Drawing failed for ${layer.name}", error)
                DiagnosticLog.logError(TAG, "depth picture FAILED: layer=${layer.name}", error)
                say(failure(error))
            }
        }
    }

    /**
     * Marks water shallower than [metres] with red stripes on every depth
     * layer (0 for none), and draws them all again. See [ShallowWater].
     */
    fun setShallowMark(metres: Double) {
        val before = ShallowWater.markMetres
        ShallowWater.markMetres = metres
        val mark = ShallowWater.markMetres
        if (mark == before) return
        layers.toList().forEach { layer ->
            val depthSource = depthSources[layer.id] ?: return@forEach
            val ramp = layer.ramp ?: autoFitRamp(depthSource)
            if (layer.gdalOnDemand) {
                // As for a colour change: the tiles drawn before are emptied out, off the
                // main thread, and the layer goes back on with a new tile address. (A colour
                // change waiting its turn is overtaken; going back on sets its colours too.)
                recolourJobs.remove(layer.id)?.cancel()
                recolourJobs[layer.id] = scope.launch {
                    withContext(Dispatchers.IO) { (depthSource as? GdalTileSource)?.clearCache(ramp, mark) }
                    layers.firstOrNull { it.id == layer.id }?.let { attach(it, mapHolder.generation) }
                }
            } else {
                redrawInMemory(layer, depthSource, ramp)
            }
        }
    }

    /** Turns a depth layer's contour lines on or off, or changes how far apart they are. */
    fun setContours(id: String, settings: ContourSettings) {
        val layer = updateLayer(id) { it.copy(contours = settings) } ?: return
        // A hidden layer's lines are saved, and go on the map with it when it is shown.
        if (layer.visible) mapHolder.style?.let { style -> attachContours(style, layer) }
        persist()
    }

    /** The chart came to rest, or the depth unit changed: the contour lines are worked out again. */
    fun refreshContours() = contours.refresh()

    /** Moves a layer up or down the draw order by [delta] positions. */
    fun move(id: String, delta: Int) {
        val currentIndex = layers.indexOfFirst { it.id == id }
        if (currentIndex < 0) return
        val newIndex = (currentIndex + delta).coerceIn(0, layers.lastIndex)
        if (newIndex == currentIndex) return

        layers.add(newIndex, layers.removeAt(currentIndex))
        // While a new style loads this does nothing: the rebuild puts the stack on in its new order.
        reattachStack()
        refreshDepthSnapshot()
        persist()
        onStackChanged()
    }

    /**
     * Removes a layer from the map. The user's own files are never deleted, only
     * the app's files for the layer (its tile cache, a private copy).
     * [AppOwnedArtifacts] refuses any other path.
     */
    fun remove(id: String) {
        val index = layers.indexOfFirst { it.id == id }
        if (index < 0) {
            removeUnloaded(id)
            return
        }
        val layer = layers.removeAt(index)

        mapHolder.style?.let { style -> detach(style, id) }
        releaseResources(id)
        refreshDepthSnapshot()
        releaseContentUriPermission(layer)
        deleteArtifactsOf(layer)

        persist()
        onStackChanged()
        removedListeners.forEach { it(id) }
        // Queued behind this layer's close and file deletion, so the counts reflect them.
        val serverLayers = serverLayerCount
        RELEASE_EXECUTOR.execute { ResourceTracker.snapshot(context, "layer remove ${layer.kind}", serverLayers) }
    }

    /** As [remove], for a layer in [unloaded]: nothing is attached or open, so only bookkeeping and app-owned files. */
    private fun removeUnloaded(id: String) {
        val index = unloaded.indexOfFirst { it.id == id }
        if (index < 0) return
        val layer = unloaded.removeAt(index)
        releaseContentUriPermission(layer)
        deleteArtifactsOf(layer)
        persist()
        onStackChanged()
    }

    /**
     * True only when [record]'s file is positively gone: a plain path that no
     * longer exists, or a `content://` document its provider reports as not
     * found. A permission error or any other failure is not proof — the file
     * may still be there — so it returns false and the layer is kept.
     *
     * A plain path outside this app's own storage only counts while the app
     * still has storage access: with all-files access revoked, `exists()` is
     * false for another app's file that is still there, and pruning on that
     * would silently drop the user's layer for good.
     */
    private suspend fun isConfirmedMissing(record: OverlayLayer): Boolean {
        if (record.kind == LayerKind.XYZ) return false
        val source = record.source
        return withContext(Dispatchers.IO) {
            if (source.startsWith("content://")) {
                try {
                    context.contentResolver.openFileDescriptor(Uri.parse(source), "r")?.close()
                    false
                } catch (notFound: java.io.FileNotFoundException) {
                    true
                } catch (other: Exception) {
                    false
                }
            } else {
                val file = File(source)
                !file.exists() && (isAppPrivate(file) || hasSharedStorageAccess())
            }
        }
    }

    private fun isAppPrivate(file: File): Boolean = runCatching {
        file.canonicalPath.startsWith(context.filesDir.canonicalPath + File.separator)
    }.getOrDefault(false)

    /** On Android 10 the storage permission only reaches shared storage in legacy mode, which this app never gets. */
    private fun hasSharedStorageAccess(): Boolean = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Environment.isExternalStorageManager()
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !Environment.isExternalStorageLegacy() -> false
        else -> ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
    }

    private inline fun updateLayer(
        id: String,
        transform: (OverlayLayer) -> OverlayLayer
    ): OverlayLayer? {
        val index = layers.indexOfFirst { it.id == id }
        if (index < 0) return null
        val updated = transform(layers[index])
        layers[index] = updated
        return updated
    }

    // Depth lookups ---------------------------------------------------------

    /**
     * The visible GeoTIFF depth layers' sources, topmost first, sampled off
     * the main thread by [DepthQueryController] (a GDAL sample can wait
     * behind a tile render) and by navigation's look-ahead. Safe to call from
     * any thread: a list that is replaced whole, never changed (see
     * [visibleDepthSnapshot]). A source in it may be closed by a hide or a
     * removal while it is read; it then has no answer.
     */
    fun visibleDepthSourcesTopFirst(): List<DepthSource> = visibleDepthSnapshot

    /**
     * The same layers with their names and credits, for a tool that says which
     * layer answered (the seabed profile). Main thread; the samplers may then be
     * read off it, as [visibleDepthSourcesTopFirst]'s are.
     */
    fun visibleDepthLayersTopFirst(): List<DepthProfile.Layer> = layers.asReversed()
        .filter { it.visible }
        .mapNotNull { layer ->
            depthSources[layer.id]?.let { source ->
                DepthProfile.Layer(layer.name, creditOf(layer)) { lat, lng -> runCatching { source.sampleMetres(lat, lng) }.getOrNull() }
            }
        }

    /** Vector MBTiles layer ids, which is where contour features live. */
    fun contourLayerIds(): Array<String> {
        val style = mapHolder.style ?: return emptyArray()
        return layers
            .filter { it.visible && it.kind == LayerKind.MBTILES }
            .map { MapLayerIds.layerFor(it.id) }
            .filter { style.getLayer(it) is LineLayer }
            .toTypedArray()
    }

    /**
     * The credit of every layer on show that has one, each under its layer's
     * name, for the credit line and the full list behind it. A credit is
     * shown as it was saved or typed, with nothing added. Those off the part of the chart in [view]
     * say so ([MapCredit.inView]).
     */
    fun visibleCredits(view: GeoBounds? = null): List<MapCredit> = layers
        .filter { it.visible }
        .map { it to creditOf(it) }
        .filter { (_, text) -> text.isNotBlank() }
        .map { (layer, text) -> MapCredit(MapCredit.Group.LAYER, layer.name, text, depths = layer.kind != LayerKind.MBTILES && layer.kind != LayerKind.XYZ,
            inView = view == null || boundsOf(layer.id)?.overlaps(view) != false) }

    /** The credit of layer [id] (see [creditOf]), or "" for no such layer; e.g. for the 3D view, which covers the chart's credit line. */
    fun creditFor(id: String): String = layers.firstOrNull { it.id == id }?.let(::creditOf).orEmpty()

    /** A layer's credit: its own, or for a pack loaded without one, the one written in the file. */
    private fun creditOf(layer: OverlayLayer): String =
        MapCredits.current(layer.attribution.ifBlank { mbtilesMetadata[layer.id]?.attribution.orEmpty() })

    // Teardown --------------------------------------------------------------

    fun release() {
        saveHeldBackLayers()
        restoreJob?.cancel()
        restoreJob = null
        pendingRestoreCompletion = null
        wakeJobs.values.forEach { it.cancel() }
        wakeJobs.clear()
        wakeWaiters.clear()
        deferredWaiters.clear()
        uses.clear()
        asleep.clear()
        visibleDepthSnapshot = emptyList()
        // Stop the server first, so no request thread can be handed a database or
        // GDAL source that is about to be closed.
        runCatching { tileServer?.stop() }
        tileServer = null
        contours.release()
        databases.values.toSet().forEach { database ->
            runCatching { database.close() }
        }
        databases.clear()
        depthSources.values.toSet().forEach(::closeOffMainThread)
        depthSources.clear()
        imageBitmaps.clear()
        layerBounds.clear()
        layerMinZoom.clear()
        mbtilesMetadata.clear()
        recolourJobs.values.forEach { it.cancel() }
        recolourJobs.clear()
        val targets = synchronized(renderLock) {
            drawingReleased = true
            shades.clear()
            slopes.clear()
            drawnPictures.clear()
            renderTargets.toMap().also { renderTargets.clear() }
        }
        targets.forEach { (id, target) -> recycleWhenFree(id, target) }
    }

    private fun releaseResources(id: String) {
        // As in release(): take the layer off the server before closing what it
        // served from.
        tileServer?.let { server ->
            server.removeMbtiles(id)
            server.removeGdal(id)
        }

        wakeJobs.remove(id)?.cancel()
        wakeWaiters.remove(id)
        deferredWaiters.remove(id)
        // A tool still open on a removed layer finds nothing to give back when it is done.
        uses.forget(id)
        asleep -= id
        databases.remove(id)?.let { database -> runCatching { database.close() } }
        depthSources.remove(id)?.let(::closeOffMainThread)
        imageBitmaps.remove(id)
        layerBounds.remove(id)
        layerMinZoom.remove(id)
        mbtilesMetadata.remove(id)
        contours.forget(id)
        recolourJobs.remove(id)?.cancel()
        giveBackDrawing(id)
        // A drawing still under way holds its own; any later one for this id draws nothing.
        drawLocks.remove(id)

        stopTileServerIfIdle()
    }

    /** The tile server runs only while a layer on the map is served from it. */
    private fun stopTileServerIfIdle() {
        tileServer?.let { server ->
            if (server.activeLayerCount == 0) {
                runCatching { server.stop() }
                tileServer = null
            }
        }
    }

    /**
     * A [GdalTileSource]'s close waits for its dataset lock, which a tile
     * render on a NanoHTTPD thread can hold for seconds (a low-zoom tile of a
     * large raster without overviews reads much of the file) — on the main
     * thread that is an ANR when removing a layer or leaving the app. The
     * source is already unregistered from the tile server, so nothing new can
     * reach it; it is closed on [RELEASE_EXECUTOR] instead.
     */
    private fun closeOffMainThread(source: DepthSource) {
        if (source !is AutoCloseable) return
        RELEASE_EXECUTOR.execute {
            runCatching { source.close() }
                .onFailure { DiagnosticLog.logError(TAG, "closing a depth source FAILED", it) }
        }
    }

    /** Starts the shared local tile server on first use; see [tileServer]'s doc. */
    private fun ensureTileServer(): LocalTileServer =
        tileServer ?: LocalTileServer.start().also { tileServer = it }

    /** Runs after [releaseResources]; deletion is queued behind its closes. */
    private fun deleteArtifactsOf(layer: OverlayLayer) {
        val stillReferenced = (unloaded + layers).flatMap(::artifactPathsOf).toSet()
        val paths = artifactPathsOf(layer).filter { it !in stillReferenced }
        if (paths.isEmpty()) return
        // Same single thread as closeOffMainThread, so a cache is only
        // deleted after its source has closed it — and not skipped when the
        // Activity scope is cancelled right after a removal.
        RELEASE_EXECUTOR.execute {
            val deleted = paths.flatMap(artifacts::delete)
            DiagnosticLog.log(
                TAG,
                "remove ${layer.kind}:${layer.name}: deleted ${deleted.size} app-owned file(s): " +
                    deleted.joinToString { it.name }
            )
        }
    }

    /**
     * Every path a layer *might* own. Deliberately unfiltered (and so free of
     * disk I/O on the main thread): [AppOwnedArtifacts] makes the actual
     * app-owned decision on the IO thread, and refuses a real user path.
     */
    private fun artifactPathsOf(layer: OverlayLayer): List<String> = listOfNotNull(
        // GEOTIFF too: a layer imported by a pre-1.0 build may still load
        // from its private copy (or pyramid) in a legacy directory, and must
        // count as a reference so the sweep keeps that file.
        layer.source.takeIf { layer.kind == LayerKind.MBTILES || layer.kind == LayerKind.GEOTIFF || layer.kind == LayerKind.CHART },
        layer.gdalCachePath
    )

    /**
     * Releases this app's own persisted read-permission grant for a
     * `content://`-sourced layer — bookkeeping for a permission grant, not
     * a file.
     */
    private fun releaseContentUriPermission(layer: OverlayLayer) {
        if (layer.kind == LayerKind.XYZ) return
        if (!layer.source.startsWith("content://")) return
        // A chart reads the same file as the depth layer it came from: keep the grant while either is here.
        if ((unloaded + layers).any { it.id != layer.id && it.source == layer.source }) return
        // The document kept open for reading in place is closed too, after the layer's own close
        // (queued on the same thread), so a deleted survey frees its space.
        // Taken out now, so the same document picked again straight away is opened afresh rather
        // than handed this one, which is about to be closed.
        val source = layer.source
        DescriptorPaths.detach(source)?.let { descriptor -> RELEASE_EXECUTOR.execute { DescriptorPaths.close(source, descriptor) } }
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                Uri.parse(layer.source),
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
    }

    /**
     * Saves the stack — but never before the first restore has finished:
     * until then [layers] holds only part of it (or only a layer added early),
     * and saving that would overwrite every layer not yet reloaded. Restore
     * persists once it completes, which captures any change held back here.
     */
    private fun persist() {
        if (!restored) return
        repository.save(unloaded + layers)
        followedRampsUnsaved = false
    }

    /**
     * [persist] holds back saves until the first restore finishes; if this
     * controller is torn down first, layers added in the meantime would be
     * lost (and their app-owned files later swept as orphans). Saves the
     * saved stack plus those additions instead. Edits to restored layers made
     * during the restore are not kept — they are reloaded as last saved.
     */
    private fun saveHeldBackLayers() {
        if (restored) return
        val base = restoreSaved ?: repository.load()
        val baseIds = base.map { it.id }.toSet()
        val added = (restoreAddedEarly + layers + unloaded).filter { it.id !in baseIds }.distinctBy { it.id }
        if (added.isNotEmpty()) repository.save(base + added)
    }

    /** A layer's source for the shareable debug log: XYZ templates can carry an API key. */
    private fun loggableSource(layer: OverlayLayer): String =
        if (layer.kind == LayerKind.XYZ) redactUrl(layer.source) else layer.source

    // Restoring from disk ---------------------------------------------------

    /**
     * Everything a restored layer needs, loaded off the main thread but not yet
     * published.
     *
     * Loading happens without touching shared state so a restore that gets
     * superseded mid-read can be discarded wholesale, rather than half-writing
     * over the state of the restore that replaced it.
     */
    private class Prepared(
        val layer: OverlayLayer,
        val database: SQLiteDatabase? = null,
        val depthSource: DepthSource? = null,
        val bitmap: Bitmap? = null,
        val bounds: GeoBounds? = null,
        val mbtiles: MbtilesMetadata? = null
    ) {
        fun discard() {
            database?.let { runCatching { it.close() } }
            (depthSource as? AutoCloseable)?.let { runCatching { it.close() } }
        }
    }

    private suspend fun prepare(record: OverlayLayer): Prepared? = when (record.kind) {
        LayerKind.XYZ -> Prepared(record)

        LayerKind.MBTILES -> {
            val file = File(record.source)
            if (!existsOffMain(file)) {
                DiagnosticLog.log(TAG, "restore MBTiles ${record.name}: file.exists()=false")
                null
            } else {
                runCatchingCancellable {
                    openOnIoClosingOnCancel({ MbtilesImporter.openReadOnly(file) }) { it.close() }
                }.onFailure { error ->
                    Log.e(TAG, "Reopening ${record.name} failed", error)
                    DiagnosticLog.logError(TAG, "restore MBTiles ${record.name}: openReadOnly FAILED", error)
                    say("Could not reload ${record.name}")
                }.map { database ->
                    val metadata = withContext(Dispatchers.IO) { readMbtilesMetadata(database) }
                    val bounds = metadata.bounds
                        ?: withContext(Dispatchers.IO) { mbtilesTileBounds(database, metadata.maxZoom) }
                    Prepared(record, database = database, bounds = bounds, mbtiles = metadata)
                }.getOrNull()
            }
        }

        LayerKind.GEOTIFF -> if (record.gdalOnDemand) prepareGdalOnDemand(record) else prepareGeoTiff(record)

        // A chart reads its depth layer's file, opened the same way.
        LayerKind.CHART -> when {
            record.source.endsWith(".geojson") -> {
                say("${record.name} was made by an older version: make it again from its depth layer")
                null
            }
            record.gdalOnDemand -> prepareGdalOnDemand(record)
            else -> prepareGeoTiff(record)
        }
    }

    /** A GeoTIFF layer saved before on-demand rendering: a tile pyramid on disk, or the whole file in memory. */
    private suspend fun prepareGeoTiff(record: OverlayLayer): Prepared? {
        val asFile = File(record.source)
        if (!TiledDepthPyramid.isPyramidFile(asFile)) {
            return readGeoTiffForRestore(record)?.let { result ->
                when (result) {
                    is GeoTiffReader.Result.Depth -> Prepared(
                        layer = if (record.ramp == null) record.copy(ramp = autoFitRamp(result.grid)) else record,
                        depthSource = InMemoryDepthGrid(result.grid),
                        bounds = result.bounds
                    )

                    is GeoTiffReader.Result.Image -> Prepared(
                        layer = record,
                        // Off the main thread, where restore runs: a big picture takes a while to lay out.
                        bitmap = withContext(Dispatchers.Default) { mercatorPicture(result.bitmap, result.bounds) },
                        bounds = result.bounds
                    )
                }
            }
        }
        if (!existsOffMain(asFile)) return null
        return runCatchingCancellable { openOnIoClosingOnCancel({ TiledDepthPyramid.open(asFile) }) { it.close() } }
            .onFailure { error ->
                Log.e(TAG, "Reopening pyramid ${record.name} failed", error)
                DiagnosticLog.logError(TAG, "restore pyramid ${record.name} FAILED", error)
                say("Could not reload ${record.name}")
            }
            .map { pyramid ->
                Prepared(
                    layer = if (record.ramp == null) record.copy(ramp = autoFitRamp(pyramid)) else record,
                    depthSource = pyramid,
                    bounds = pyramid.bounds
                )
            }
            .getOrNull()
    }

    /**
     * Reopens a GDAL layer: finds the real path for its saved `content://` URI
     * again ([RealPathResolver]) and reuses its tile cache, so tiles drawn
     * before don't have to be drawn again.
     */
    private suspend fun prepareGdalOnDemand(record: OverlayLayer): Prepared? {
        val cachePath = record.gdalCachePath
        if (cachePath == null) {
            Log.e(TAG, "GDAL layer ${record.name} has no recorded tile cache path")
            DiagnosticLog.log(TAG, "restore GDAL ${record.name}: no recorded tile cache path -> dropping")
            return null
        }

        // A plain filesystem path is already real; RealPathResolver only
        // resolves content:// URIs, so only those are passed through it.
        val isContentUri = record.source.startsWith("content://")
        val realPath = if (isContentUri) {
            withContext(Dispatchers.IO) {
                val uri = Uri.parse(record.source)
                RealPathResolver.readablePath(context, uri) ?: runCatching {
                    GdalSupport.ensureInitialized(context)
                    DescriptorPaths.gdalPathFor(context, uri)
                }.getOrNull()
            }
        } else {
            record.source
        }
        val isInPlace = realPath?.startsWith("/vsiseabathyfd/") == true
        if (realPath == null || (!isInPlace && !withContext(Dispatchers.IO) { RealPathResolver.canOpen(realPath) })) {
            Log.e(TAG, "Reopening GDAL layer ${record.name} failed: no readable real path")
            DiagnosticLog.log(TAG, "restore GDAL ${record.name}: no readable real path (source=${record.source})")
            say("Could not reload ${record.name} — its access permission may have been revoked")
            return null
        }

        return runCatchingCancellable {
            openOnIoClosingOnCancel({ GdalTileSource.open(context, realPath, File(cachePath)) }) { it.close() }
        }.onFailure { error ->
            Log.e(TAG, "Reopening GDAL layer ${record.name} failed", error)
            DiagnosticLog.logError(TAG, "restore GDAL ${record.name} FAILED", error)
            say("Could not reload ${record.name}")
        }.map { tileSource ->
            Prepared(
                layer = if (record.ramp == null) record.copy(ramp = autoFitRamp(tileSource)) else record,
                depthSource = tileSource,
                bounds = tileSource.bounds
            )
        }.getOrNull()
    }

    /**
     * Reopens a persisted GeoTIFF layer's source, which is either a
     * `content://` URI (reopened the same way [GeoTiffImporter] resolves
     * one) or a plain filesystem path (a private copy made by a pre-1.0
     * build, still read so those layers keep loading).
     */
    private suspend fun readGeoTiffForRestore(record: OverlayLayer): GeoTiffReader.Result? {
        val isContentUri = record.source.startsWith("content://")

        val outcome = if (isContentUri) {
            runCatchingCancellable {
                withContext(Dispatchers.IO) {
                    GeoTiffImporter.readFrom(context, Uri.parse(record.source))
                        ?: throw GeoTiffReader.UnsupportedGeoTiffException(
                            "Cannot reopen this file — its access permission may have been revoked"
                        )
                }
            }
        } else {
            val file = File(record.source)
            if (!existsOffMain(file)) return null
            runCatchingCancellable { withContext(Dispatchers.IO) { GeoTiffReader.read(file) } }
        }

        return outcome.onFailure { error ->
            Log.e(TAG, "Re-reading ${record.name} failed", error)
            DiagnosticLog.logError(TAG, "restore GeoTIFF ${record.name} FAILED", error)
            say("Could not reload ${record.name}")
        }.getOrNull()
    }

    /** Restore runs on the main dispatcher; even a stat is disk I/O to StrictMode. */
    private suspend fun existsOffMain(file: File): Boolean =
        withContext(Dispatchers.IO) { file.exists() }

    /** Publishes a prepared layer into the live stack. */
    private fun commit(prepared: Prepared) {
        publish(prepared)
        layers.add(prepared.layer)
    }

    /** Takes over what a prepared layer opened: its file, depths or picture, and where it lies. */
    private fun publish(prepared: Prepared) {
        val id = prepared.layer.id
        prepared.database?.let { databases[id] = it }
        prepared.depthSource?.let { depthSources[id] = it }
        prepared.bitmap?.let { imageBitmaps[id] = it }
        prepared.bounds?.let { layerBounds[id] = it }
        prepared.mbtiles?.let {
            mbtilesMetadata[id] = it
            // Known here too: a pack that starts hidden is not put on the map, where this was set.
            layerMinZoom[id] = it.minZoom.toDouble()
        }
    }

    // Attaching a single layer ---------------------------------------------

    /**
     * Puts [layer] on the map in its place in the stack, replacing what was
     * there for it. A hidden layer is only taken off: it has no map sources
     * or layers until it is shown.
     */
    private fun attach(layer: OverlayLayer, generation: Int) {
        val style = mapHolder.styleFor(generation) ?: run {
            DiagnosticLog.log(
                TAG,
                "attach SKIPPED (no current style): ${layer.kind}:${layer.name} generation=$generation " +
                    "current=${mapHolder.generation} styleSet=${mapHolder.style != null}"
            )
            return
        }
        detach(style, layer.id)
        if (!layer.visible) return
        // Opened again in the background (see [wake]), which puts it on the map when ready.
        if (layer.id in asleep) return

        runCatching {
            val below = slotBelow(style, layer.id)
            when (layer.kind) {
                LayerKind.MBTILES -> attachMbtiles(style, layer, below)
                LayerKind.GEOTIFF -> {
                    attachGeoTiff(style, layer, below)
                    attachContours(style, layer)
                }
                LayerKind.XYZ -> attachXyz(style, layer, below)
                LayerKind.CHART -> attachChart(style, layer, below)
            }
        }.onSuccess {
            val mode = if (layer.kind == LayerKind.GEOTIFF) {
                if (layer.gdalOnDemand) " mode=gdalOnDemand(LocalTileServer)" else " mode=ImageSource(in-memory)"
            } else {
                ""
            }
            DiagnosticLog.log(
                TAG,
                "attach ${layer.kind} SUCCESS: layer=${layer.name} visible=${layer.visible} opacity=${layer.opacity}$mode " +
                    "styleHasLayer=${runCatching { style.getLayer(MapLayerIds.layerFor(layer.id)) != null }.getOrDefault(false)}"
            )
        }.onFailure { error ->
            Log.e(TAG, "Attaching ${layer.name} failed", error)
            DiagnosticLog.logError(TAG, "attach ${layer.kind} FAILED: layer=${layer.name}", error)
            // Tell the user: otherwise the layer sits in the stack with
            // working controls but never draws, with no explanation.
            say(UserFacingErrors.describe(error, "Could not display ${layer.name}"))
        }
    }

    private fun detach(style: Style, id: String) {
        contours.detach(style, id)
        ChartLayers.detach(style, id)
        runCatching { style.removeLayer(MapLayerIds.layerFor(id)) }
        runCatching { style.removeSource(MapLayerIds.sourceFor(id)) }
    }

    /**
     * The map layer that [id]'s own go under: the colours of the next layer
     * above it that is on the map (its lowest map layer), or the anchor all
     * overlays sit under when there is none. So a layer shown again, or put
     * back after a colour change, keeps its place in the stack.
     */
    private fun slotBelow(style: Style, id: String): String =
        LayerStack.firstOnMapAbove(layers.map { it.id }, id) { above ->
            style.getLayer(MapLayerIds.layerFor(above)) != null
        }?.let(MapLayerIds::layerFor) ?: MapLayerIds.OVERLAY_ANCHOR

    /** A depth layer's contour lines go on just above its colours, when it has them on. */
    private fun attachContours(style: Style, layer: OverlayLayer) {
        val source = depthSources[layer.id]
        val maxTileZoom = (source as? GdalTileSource)?.let { gdalMaxTileZoom(layer, it.colourTileSize).toInt() } ?: 0
        // On their own: lines that cannot be drawn must not report the layer itself as not displayed.
        runCatching { contours.attach(style, layer, source, maxTileZoom) }
            .onFailure { DiagnosticLog.logError(TAG, "attach contour lines FAILED: layer=${layer.name}", it) }
    }

    /**
     * The finest zoom a GDAL layer's tiles are drawn at. A tile of N x 256
     * pixels already holds the source's full detail one zoom level (or more)
     * earlier, so the map stops there and overzooms, rather than drawing
     * tiles finer than the data itself.
     */
    private fun gdalMaxTileZoom(layer: OverlayLayer, tileSize: Int): Float {
        val extraZoom = floor(ln(tileSize / WebMercatorTiles.TILE_SIZE.toDouble()) / ln(2.0)).toInt().coerceAtLeast(0)
        return (layer.sanitisedMaxZoom - extraZoom).coerceAtLeast(1f)
    }

    private fun attachMbtiles(style: Style, layer: OverlayLayer, below: String) {
        val database = databases[layer.id] ?: run {
            DiagnosticLog.log(TAG, "attachMbtiles: NO open database registered for ${layer.name} (id=${layer.id}) -- nothing added")
            return
        }
        val metadata = mbtilesMetadata.getOrPut(layer.id) { readMbtilesMetadata(database) }
        // Where it lies, for "go to layer" in the list (the tile scan only once).
        if (layer.id !in layerBounds) {
            (metadata.bounds ?: mbtilesTileBounds(database, metadata.maxZoom))?.let { layerBounds[layer.id] = it }
        }
        layerMinZoom[layer.id] = metadata.minZoom.toDouble()
        val server = ensureTileServer()
        server.putMbtiles(layer.id, database, metadata.isVector)
        DiagnosticLog.log(
            TAG,
            "attachMbtiles: layer=${layer.name} url=${server.urlTemplateFor(layer.id, LocalTileServer.Kind.MBTILES)} " +
                "minZoom=${metadata.minZoom} maxZoom=${metadata.maxZoom} isVector=${metadata.isVector} " +
                "mapLibreConnected=${runCatching { org.maplibre.android.MapLibre.isConnected() }.getOrNull()}"
        )

        val tileSet = TileSet(TILEJSON_VERSION, server.urlTemplateFor(layer.id, LocalTileServer.Kind.MBTILES)).apply {
            minZoom = metadata.minZoom.toFloat()
            maxZoom = metadata.maxZoom.toFloat()
        }
        val sourceId = MapLayerIds.sourceFor(layer.id)
        val layerId = MapLayerIds.layerFor(layer.id)
        val opacity = paintOpacity(layer)

        if (metadata.isVector) {
            style.addSource(local(VectorSource(sourceId, tileSet)))
            val contourLayer = LineLayer(layerId, sourceId).apply {
                setSourceLayer(VECTOR_CONTOUR_SOURCE_LAYER)
                setProperties(
                    PropertyFactory.lineColor(CONTOUR_COLOR),
                    PropertyFactory.lineWidth(1f),
                    PropertyFactory.lineOpacity(opacity)
                )
            }
            style.addLayerBelow(contourLayer, below)
        } else {
            style.addSource(local(RasterSource(sourceId, tileSet, RASTER_TILE_SIZE)))
            style.addLayerBelow(
                RasterLayer(layerId, sourceId).withProperties(
                    PropertyFactory.rasterOpacity(opacity)
                ),
                below
            )
        }
    }

    /**
     * An imported picture laid out for the map. The reader spaces its rows
     * evenly in latitude, but MapLibre stretches an image evenly in Mercator
     * between its corners, so a tall picture's middle sat toward the pole
     * (about 126 m on one 1 degree tall at 27 S). Each drawn row takes the
     * picture row at the latitude it is drawn at, as depth layers do (see
     * [DepthGridRenderer.mercatorRows]). [bitmap] is recycled when replaced;
     * on failure (low memory) it is kept as it is.
     */
    private fun mercatorPicture(bitmap: Bitmap, bounds: GeoBounds): Bitmap {
        val rows = bitmap.height
        val cols = bitmap.width
        val rowMap = DepthGridRenderer.mercatorRows(rows, bounds.north, bounds.south)
        if (rowMap.indices.all { rowMap[it] == it }) return bitmap
        return runCatching {
            val out = Bitmap.createBitmap(cols, rows, Bitmap.Config.ARGB_8888)
            val line = IntArray(cols)
            for (row in 0 until rows) {
                bitmap.getPixels(line, 0, cols, 0, rowMap[row], cols, 1)
                out.setPixels(line, 0, cols, 0, row, cols, 1)
            }
            bitmap.recycle()
            out
        }.getOrElse { error ->
            DiagnosticLog.logError(TAG, "picture row layout FAILED; drawn as read", error)
            bitmap
        }
    }

    private fun attachGeoTiff(style: Style, layer: OverlayLayer, below: String) {
        if (layer.gdalOnDemand) {
            attachGdalOnDemand(style, layer, below)
            return
        }

        val bounds = layerBounds[layer.id] ?: throw GeoTiffReader.UnsupportedGeoTiffException(
            "This layer has no recorded geographic bounds"
        )
        val sourceId = MapLayerIds.sourceFor(layer.id)
        val image = imageBitmaps[layer.id]
        val depthSource = depthSources[layer.id]
        // A depth layer's picture is drawn off the main thread: the one drawn
        // last goes back on as it is when nothing has changed since (a new
        // basemap, a layer moved); otherwise the layer goes on clear, and its
        // picture is put in once drawn.
        var toDraw: Pair<DepthSource, DepthRampSettings>? = null
        when {
            image != null -> style.addSource(ImageSource(sourceId, bounds.toQuad(), image))
            depthSource != null -> {
                val ramp = layer.ramp ?: autoFitRamp(depthSource)
                if (!addDrawnPicture(style, sourceId, bounds.toQuad(), layer.id, depthSource, ramp)) toDraw = depthSource to ramp
            }
            else -> throw GeoTiffReader.UnsupportedGeoTiffException(
                "This layer's pixel data was never decoded into memory " +
                    "(neither an image nor a depth source is cached for it)"
            )
        }
        style.addLayerBelow(
            RasterLayer(MapLayerIds.layerFor(layer.id), sourceId).withProperties(
                PropertyFactory.rasterOpacity(paintOpacity(layer)),
                // Depth cells are meaningful values, not photographs, so keep
                // the cell edges crisp instead of smearing between them.
                PropertyFactory.rasterResampling(
                    if (depthSources.containsKey(layer.id)) {
                        Property.RASTER_RESAMPLING_NEAREST
                    } else {
                        Property.RASTER_RESAMPLING_LINEAR
                    }
                ),
                PropertyFactory.rasterFadeDuration(0f)
            ),
            below
        )
        toDraw?.let { (source, ramp) ->
            drawInBackground(layer, source, ramp) { UserFacingErrors.describe(it, "Could not display ${layer.name}") }
        }
    }

    /**
     * Adds a whole-grid depth layer's map source with the picture last drawn
     * for it, if that shows [source] in [ramp] with the shallow-water mark
     * as it is now, and true; else with a clear picture of one pixel until
     * its own is drawn, and false. Never waits: while the layer is being
     * drawn, its picture is not touched.
     */
    private fun addDrawnPicture(
        style: Style,
        sourceId: String,
        quad: LatLngQuad,
        id: String,
        source: DepthSource,
        ramp: DepthRampSettings
    ): Boolean {
        val lock = drawLockFor(id)
        if (lock.tryLock()) {
            try {
                val drawn = synchronized(renderLock) { drawnPictures[id] }
                if (drawn != null && drawn.shows(source, ramp, ShallowWater.markMetres) && !drawn.bitmap.isRecycled) {
                    // MapLibre copies the picture here, so it is read under the layer's lock.
                    style.addSource(ImageSource(sourceId, quad, drawn.bitmap))
                    return true
                }
            } finally {
                lock.unlock()
            }
        }
        style.addSource(ImageSource(sourceId, quad, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)))
        return false
    }

    /**
     * Hands a picture [renderDepth] drew to the layer's map source, re-fetched
     * as the style may have been rebuilt while drawing; nothing if the layer
     * was hidden or removed, or asked to be drawn again, since [ticket].
     */
    private fun showDrawn(id: String, bitmap: Bitmap, ticket: DrawTicket) {
        // Free but for a moment: this is the newest drawing of the layer, and
        // a drawing that is not only checks that and stops.
        drawLockFor(id).withLock {
            if (bitmap.isRecycled || !synchronized(renderLock) { isCurrent(id, ticket) }) return
            mapHolder.style?.getSourceAs<ImageSource>(MapLayerIds.sourceFor(id))?.setImage(bitmap)
        }
    }

    /**
     * A GDAL layer as a raster source from [LocalTileServer], drawn on demand
     * up to [OverlayLayer.maxZoom], the file's real detail.
     */
    private fun attachGdalOnDemand(style: Style, layer: OverlayLayer, below: String) {
        val source = depthSources[layer.id] as? GdalTileSource
            ?: throw GeoTiffReader.UnsupportedGeoTiffException(
                "This layer's GDAL tile source is not loaded"
            )
        val bounds = layerBounds[layer.id] ?: source.bounds
        val server = ensureTileServer()
        val ramp = layer.ramp ?: autoFitRamp(source)
        // Colours that follow the screen are never kept on disk (see setRamp), and what
        // is there is from before they did (a source opened since starts with it on).
        if (ramp.followsScreen) source.setColourCaching(false)
        server.putGdal(layer.id, source, ramp)

        // Ramp-versioned so a later setRamp's re-attach forces MapLibre to
        // treat the source as new and refetch every visible tile, rather
        // than serving stale-coloured tiles out of its own client cache.
        // Size-versioned for the same reason: a quality change re-renders every tile.
        // And mark-versioned: the shallow-water stripes are drawn into the tiles too.
        // And file-versioned: a survey replaced at the same place draws new tiles.
        val tileSize = source.colourTileSize
        val url = server.urlTemplateFor(layer.id, LocalTileServer.Kind.GDAL) +
            "?ramp=${ramp.hashCode()}&px=$tileSize&v=${GdalTileSource.RENDER_VERSION}&shallow=${ShallowWater.markMetres}" +
            "&src=${source.sourceStamp}"
        val tileSet = TileSet(TILEJSON_VERSION, url).apply {
            minZoom = 0f
            maxZoom = gdalMaxTileZoom(layer, tileSize)
            setBounds(bounds.west.toFloat(), bounds.south.toFloat(), bounds.east.toFloat(), bounds.north.toFloat())
        }

        val sourceId = MapLayerIds.sourceFor(layer.id)
        style.addSource(local(RasterSource(sourceId, tileSet, RASTER_TILE_SIZE)))
        style.addLayerBelow(
            RasterLayer(MapLayerIds.layerFor(layer.id), sourceId).withProperties(
                PropertyFactory.rasterOpacity(paintOpacity(layer)),
                // Linear, not nearest: when MapLibre stretches a tile, nearest
                // turns every survey cell into a hard-edged block.
                PropertyFactory.rasterResampling(Property.RASTER_RESAMPLING_LINEAR),
                PropertyFactory.rasterFadeDuration(0f)
            ),
            below
        )
        // Relief shading is now baked into the colour tiles themselves, at
        // their full pixel size (see ReliefShading); MapLibre's own hillshade
        // only had 256px elevation tiles to work from and showed far less.
        DiagnosticLog.log(
            TAG,
            "attachGdalOnDemand: layer=${layer.name} url=$url maxZoom=${layer.sanitisedMaxZoom} " +
                "bounds=$bounds"
        )
    }

    /**
     * A chart as a raster source from [LocalTileServer], each tile drawn from
     * its depth file to its settings ([ChartTiles]): the survey's full detail
     * zoomed in, and nothing big for the map to hold or lay out again.
     */
    private fun attachChart(style: Style, layer: OverlayLayer, below: String) {
        val source = depthSources[layer.id]
            ?: throw GeoTiffReader.UnsupportedGeoTiffException("This chart's depth file is not open")
        val info = layer.chart ?: ChartInfo()
        val bounds = layerBounds[layer.id] ?: info.bounds ?: source.bounds
        val gdal = source as? GdalTileSource
        val tileSize = gdal?.colourTileSize ?: 512
        val renderer = ChartTiles.Renderer(source, info.spec, { Coastline.load(context) }, chartStore(layer, info, tileSize, gdal?.sourceStamp ?: 0))
        val server = ensureTileServer()
        server.putChart(layer.id, renderer)
        // Settings-versioned, so a chart made again is fetched afresh rather than from MapLibre's own cache.
        val url = server.urlTemplateFor(layer.id, LocalTileServer.Kind.CHART) +
            "?spec=${info.spec.hashCode()}&px=$tileSize&v=$CHART_RENDER_VERSION&src=${gdal?.sourceStamp ?: 0}"
        val tileSet = TileSet(TILEJSON_VERSION, url).apply {
            minZoom = 0f
            // Two zooms past the survey's own detail: lines stay sharp when zoomed right in.
            maxZoom = (if (gdal != null) gdalMaxTileZoom(layer, tileSize) else layer.sanitisedMaxZoom).plus(2f).coerceAtMost(22f)
            setBounds(bounds.west.toFloat(), bounds.south.toFloat(), bounds.east.toFloat(), bounds.north.toFloat())
        }
        val sourceId = MapLayerIds.sourceFor(layer.id)
        style.addSource(local(RasterSource(sourceId, tileSet, RASTER_TILE_SIZE)))
        style.addLayerBelow(
            RasterLayer(MapLayerIds.layerFor(layer.id), sourceId).withProperties(
                PropertyFactory.rasterOpacity(paintOpacity(layer)),
                PropertyFactory.rasterResampling(Property.RASTER_RESAMPLING_LINEAR),
                PropertyFactory.rasterFadeDuration(0f)
            ),
            below
        )
        DiagnosticLog.log(TAG, "attachChart: layer=${layer.name} url=$url bounds=$bounds")
    }

    /**
     * A source of tiles from this phone's own tile server, kept out of
     * MapLibre's tile cache on disk. The server keeps its own (see
     * GdalTileCache), and its address changes every time the app starts, so
     * stored copies were never found again; meanwhile every tile was written
     * to the cache, crowding out downloaded map tiles, and one found there
     * was asked for again anyway, because it said nothing of how long it keeps.
     */
    private fun <T : org.maplibre.android.style.sources.Source> local(source: T): T = source.apply { setVolatile(true) }

    /**
     * The file beside a chart's depth-file caches where its drawn tiles are
     * kept ([ChartTiles.Store]), emptied when anything that changes how they
     * look changes: the chart's settings, the tile size, the depth file, or
     * the app (its drawing or coastline may have changed). If it can't be
     * opened, the chart simply draws every tile.
     *
     * Opened by the tile server when the first tile is asked for, not here
     * on the main thread ([ChartTiles.LazyStore]): emptying a big store
     * (after every app update, or new settings) would freeze the app, and
     * nothing is left open if the chart can't be drawn at all.
     */
    private fun chartStore(layer: OverlayLayer, info: ChartInfo, tileSize: Int, sourceStamp: Any): ChartTiles.Store? {
        val base = layer.gdalCachePath ?: return null
        val key = listOf(info.spec.toString(), CHART_RENDER_VERSION, tileSize, sourceStamp, au.opendepth.app.BuildConfig.VERSION_CODE)
            .joinToString("|").hashCode()
        val file = File(base + AppOwnedArtifacts.CHART_TILES_SUFFIX)
        return ChartTiles.LazyStore opening@{
            val cache = runCatching { GdalTileCache.open(file, key) }
                .onFailure { DiagnosticLog.logError(TAG, "chart tile store unavailable", it) }
                .getOrNull() ?: return@opening null
            object : ChartTiles.Store {
                override fun read(z: Int, x: Int, y: Int) = cache.readTile(z, x, y)
                override fun write(z: Int, x: Int, y: Int, bytes: ByteArray) = cache.writeTile(z, x, y, bytes)
                override fun close() = cache.close()
            }
        }
    }

    private fun attachXyz(style: Style, layer: OverlayLayer, below: String) {
        val sourceId = MapLayerIds.sourceFor(layer.id)
        val tileSet = TileSet(TILEJSON_VERSION, layer.source).apply {
            minZoom = 0f
            maxZoom = layer.sanitisedMaxZoom
        }
        style.addSource(RasterSource(sourceId, tileSet, RASTER_TILE_SIZE))
        style.addLayerBelow(
            RasterLayer(MapLayerIds.layerFor(layer.id), sourceId).withProperties(
                PropertyFactory.rasterOpacity(paintOpacity(layer))
            ),
            below
        )
    }

    /**
     * Counts, for each layer, the times it has given back its drawing caches
     * (hidden and closed, or removed). A drawing made off the main thread
     * remembers the count it began at ([drawTicket]) and draws nothing if it
     * has changed by the time it gets to draw: it would fill the caches
     * again for a layer that is asleep or gone. Guarded by [renderLock].
     */
    private val drawEpochs = mutableMapOf<String, Int>()

    /**
     * The newest drawing asked for each layer ([drawTicket]): an older one
     * still waiting for its turn draws nothing, and is never handed to the
     * map over the newer one. Guarded by [renderLock].
     */
    private val drawRequests = mutableMapOf<String, Int>()

    /** Set by [release], under [renderLock]: nothing draws after it. */
    private var drawingReleased = false

    private class DrawTicket(val epoch: Int, val request: Int)

    /** Asks for a new drawing of [id]: any asked for before it is overtaken. */
    private fun drawTicket(id: String): DrawTicket = synchronized(renderLock) {
        val request = (drawRequests[id] ?: 0) + 1
        drawRequests[id] = request
        DrawTicket(drawEpochs[id] ?: 0, request)
    }

    /** Called holding [renderLock]: whether [ticket] is still the drawing to make of [id]. */
    private fun isCurrent(id: String, ticket: DrawTicket): Boolean =
        !drawingReleased && (drawEpochs[id] ?: 0) == ticket.epoch && drawRequests[id] == ticket.request

    /** Called holding [renderLock]: drawings of [id] begun before now draw nothing. */
    private fun retireDrawings(id: String) {
        drawEpochs[id] = (drawEpochs[id] ?: 0) + 1
    }

    /**
     * Gives back a layer's drawing caches (it was hidden and closed, or
     * removed) without waiting for a drawing of it still under way on
     * another thread: that keeps nothing, and its picture is recycled once
     * it has finished.
     */
    private fun giveBackDrawing(id: String) {
        val target = synchronized(renderLock) {
            retireDrawings(id)
            shades.remove(id)
            slopes.remove(id)
            drawnPictures.remove(id)
            renderTargets.remove(id)
        } ?: return
        recycleWhenFree(id, target)
    }

    /** Recycles a layer's picture once no drawing of it is using it, on [RELEASE_EXECUTOR]. */
    private fun recycleWhenFree(id: String, target: DepthGridRenderer.Target) {
        val lock = drawLockFor(id)
        RELEASE_EXECUTOR.execute { lock.withLock { target.recycle() } }
    }

    /**
     * The phone is short of memory, or the app is out of sight: every
     * whole-grid depth layer that is not being drawn just now lets go of its
     * drawing caches (its picture, the pixels behind it and its shading, each
     * the size of its grid). The map keeps its own copy of what it shows, so
     * nothing on screen changes; they are made again when the layer is next
     * drawn. Called on the main thread; never waits.
     */
    @Suppress("DEPRECATION") // TRIM_MEMORY_RUNNING_LOW: still sent before Android 14.
    fun trimMemory(level: Int) {
        // Not when the app is merely out of sight (another app, a file picker, the screen off): the
        // layers would come back blank and be shaded again from scratch. Only when memory is short.
        if (level < ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) return
        val ids = synchronized(renderLock) { renderTargets.keys + shades.keys + slopes.keys }
        var trimmed = 0
        ids.forEach { id ->
            // Being drawn, or drawn and not yet on the map: its picture is still needed.
            if (recolourJobs[id]?.isActive == true) return@forEach
            val lock = drawLockFor(id)
            if (!lock.tryLock()) return@forEach
            try {
                val target = synchronized(renderLock) {
                    shades.remove(id)
                    slopes.remove(id)
                    drawnPictures.remove(id)
                    renderTargets.remove(id)
                }
                target?.recycle()
                trimmed++
            } finally {
                lock.unlock()
            }
        }
        if (trimmed > 0) DiagnosticLog.log(TAG, "trimMemory level=$level: let go of $trimmed depth layer(s)' drawing caches")
    }

    /**
     * Draws [source]'s grid into that layer's reusable bitmap target, off the
     * main thread, holding only that layer's [drawLockFor]. Draws and keeps
     * nothing (returning null) when, by the time it gets to draw, [ticket] is
     * no longer the drawing to make (see [isCurrent]). When the picture already
     * shows what is asked (an overtaken drawing made it), it is not drawn again.
     */
    private fun renderDepth(
        id: String,
        source: DepthSource,
        grid: DepthGrid,
        ramp: DepthRampSettings,
        ticket: DrawTicket
    ): Bitmap? = drawLockFor(id).withLock {
        val mark = ShallowWater.markMetres
        val kept = synchronized(renderLock) {
            if (!isCurrent(id, ticket)) return null
            drawnPictures[id]?.takeIf { it.shows(source, ramp, mark) && !it.bitmap.isRecycled }?.let { return it.bitmap }
            // It is about to be drawn over: until it is done, it shows nothing to put back on the map.
            drawnPictures.remove(id)
            Triple(renderTargets[id], shades[id], slopes[id])
        }
        val target = kept.first?.takeIf { it.matches(grid) } ?: DepthGridRenderer.newTarget(grid)
        // Shading only changes with its strength and light (or a new grid): a
        // colour change reuses it, which roughly halves a recolour of a big survey.
        val shade = kept.second?.takeIf {
            it.grid === grid && it.strength == ramp.hillshadeExaggeration && it.light == ramp.lightDegrees
        } ?: ShadeCache(grid, ramp.hillshadeExaggeration, ramp.lightDegrees, DepthGridRenderer.shadeFor(grid, ramp))
        // Slopes only change with the grid: kept while the layer is coloured by
        // slope (so a change of the angle drawn red is quick), let go when it isn't.
        val slope = if (!ramp.colourBySlope) {
            null
        } else {
            kept.third?.takeIf { it.grid === grid } ?: SlopeCache(grid, DepthGridRenderer.slopesOf(grid))
        }
        val bitmap = try {
            DepthGridRenderer.render(grid, ramp, target, shade.shade, slope?.slopes, shallowMetres = mark)
        } catch (error: Throwable) {
            if (target !== kept.first) target.recycle()
            throw error
        }
        val replaced = synchronized(renderLock) {
            // Hidden or removed while drawing: nothing is kept (what was kept is already being let go of).
            if (drawingReleased || (drawEpochs[id] ?: 0) != ticket.epoch) {
                target.recycle()
                return null
            }
            shades[id] = shade
            if (slope != null) slopes[id] = slope else slopes.remove(id)
            drawnPictures[id] = DrawnPicture(source, ramp, mark, bitmap)
            renderTargets.put(id, target)?.takeIf { it !== target }
        }
        // No one else touches it: this layer's lock is held.
        replaced?.recycle()
        bitmap
    }

    /** A layer's relief shading: of [grid], at [strength], lit from [light] degrees. */
    private class ShadeCache(val grid: DepthGrid, val strength: Double, val light: Int, val shade: FloatArray?)

    private class SlopeCache(val grid: DepthGrid, val slopes: FloatArray)

    /** What a layer's reused picture shows: [source] drawn in [ramp], with the shallow-water mark at [mark]. */
    private class DrawnPicture(val source: DepthSource, val ramp: DepthRampSettings, val mark: Double, val bitmap: Bitmap) {
        fun shows(source: DepthSource, ramp: DepthRampSettings, mark: Double): Boolean =
            this.source === source && this.ramp.drawsLike(ramp) && this.mark == mark
    }

    /** Guarded by [renderLock]; a picture in it is only read holding its layer's [drawLockFor]. */
    private val drawnPictures = mutableMapOf<String, DrawnPicture>()

    /** Guarded by [renderLock]. */
    private val shades = mutableMapOf<String, ShadeCache>()

    /** Guarded by [renderLock]. */
    private val slopes = mutableMapOf<String, SlopeCache>()

    /** Pushes the opacity into a layer on the map. A hidden layer has nothing there to change: it is saved for when it is shown. */
    private fun applyPaint(layer: OverlayLayer) {
        val opacity = paintOpacity(layer)
        // No style while a new one loads: the layer goes back on at this opacity when it is in.
        runCatching {
            when (val mapLayer = mapHolder.style?.getLayer(MapLayerIds.layerFor(layer.id))) {
                is RasterLayer -> mapLayer.setProperties(PropertyFactory.rasterOpacity(opacity))
                is LineLayer -> mapLayer.setProperties(PropertyFactory.lineOpacity(opacity))
                is FillLayer -> mapHolder.style?.let { style -> ChartLayers.applyPaint(style, layer) }
                else -> Unit
            }
        }.onFailure { DiagnosticLog.logError(TAG, "opacity change FAILED: layer=${layer.name}", it) }
        contours.applyPaint(layer)
    }

    /** Only a layer on show is ever on the map (see [attach]), so this is simply its opacity. */
    private fun paintOpacity(layer: OverlayLayer): Float = layer.sanitisedOpacity

    // MBTiles metadata ------------------------------------------------------

    private data class MbtilesMetadata(
        val minZoom: Int,
        val maxZoom: Int,
        val isVector: Boolean,
        val bounds: GeoBounds? = null,
        /** The pack's own credit (this app writes its source's), for a layer loaded without one. */
        val attribution: String = ""
    )

    private fun readMbtilesMetadata(database: SQLiteDatabase): MbtilesMetadata {
        var minZoom = DEFAULT_MIN_ZOOM
        var maxZoom = DEFAULT_MAX_ZOOM
        var format = DEFAULT_FORMAT
        var bounds: GeoBounds? = null
        var attribution = ""

        runCatching {
            database.rawQuery("SELECT name, value FROM metadata", null).use { cursor ->
                while (cursor.moveToNext()) {
                    val value = cursor.getString(1)
                    when (cursor.getString(0)?.lowercase()) {
                        "minzoom" -> minZoom = value?.toIntOrNull() ?: minZoom
                        "maxzoom" -> maxZoom = value?.toIntOrNull() ?: maxZoom
                        "format" -> format = value ?: format
                        "attribution" -> attribution = value?.trim().orEmpty()
                        // "left,bottom,right,top" in degrees, per the MBTiles spec.
                        "bounds" -> bounds = value?.split(',')?.mapNotNull { it.trim().toDoubleOrNull() }
                            ?.takeIf { it.size == 4 }
                            ?.let { GeoBounds(it[0], it[1], it[2], it[3]) }
                            ?.takeIf { it.isValid }
                    }
                }
            }
        }.onFailure { Log.w(TAG, "MBTiles metadata unreadable", it) }

        return MbtilesMetadata(
            minZoom = minZoom,
            maxZoom = maxZoom,
            isVector = format.lowercase() in VECTOR_FORMATS,
            bounds = bounds,
            attribution = attribution
        )
    }

    /** The area the tiles at [zoom] cover, for files without a "bounds" entry. */
    private fun mbtilesTileBounds(database: SQLiteDatabase, zoom: Int): GeoBounds? = runCatching {
        database.rawQuery(
            "SELECT MIN(tile_column), MAX(tile_column), MIN(tile_row), MAX(tile_row) FROM tiles WHERE zoom_level = ?",
            arrayOf(zoom.toString())
        ).use { c ->
            if (!c.moveToFirst() || c.isNull(0)) return@use null
            val n = 1 shl zoom
            fun lng(x: Int) = x.toDouble() / n * 360.0 - 180.0
            // MBTiles rows count up from the south (TMS).
            fun lat(tmsRow: Int): Double {
                val y = n - tmsRow
                return Math.toDegrees(kotlin.math.atan(kotlin.math.sinh(Math.PI * (1 - 2.0 * y / n))))
            }
            GeoBounds(lng(c.getInt(0)), lat(c.getInt(2)), lng(c.getInt(1) + 1), lat(c.getInt(3) + 1)).takeIf { it.isValid }
        }
    }.getOrNull()

    private fun GeoBounds.toQuad(): LatLngQuad = LatLngQuad(
        LatLng(north, west),
        LatLng(north, east),
        LatLng(south, east),
        LatLng(south, west)
    )

    companion object {
        const val MBTILES_DIR = "mbtiles"

        /**
         * When the first controller in this process was created — before
         * any import could start. The orphan sweep only deletes files older
         * than this, so an in-flight import's not-yet-saved files are safe.
         */
        private val PROCESS_START_MILLIS = System.currentTimeMillis()

        /** Where a [au.opendepth.app.gdal.GdalTileCache] file lives — an app-owned on-demand tile cache, not a copy of the source. */
        const val GEOTIFF_TILE_CACHE_DIR = "geotiff_tile_cache"

        /** Seabed depths the app downloaded: its own files, removed with their layer. */
        const val SEABED_DIR = "seabed"

        /** Charts made on the phone from depth layers: the app's own files, removed with their layer. */
        const val CHART_DIR = "charts"

        /** Raised when chart tiles are drawn differently, so old ones aren't shown from MapLibre's cache. */
        private const val CHART_RENDER_VERSION = 1

        /** Private GeoTIFF copies made by pre-1.0 builds; read for those layers, never written. */
        private const val LEGACY_GEOTIFF_DIR = "geotiff"

        /** Precomputed depth pyramids (`.sbdp`) from those same pre-1.0 builds. */
        private const val LEGACY_GEOTIFF_PYRAMID_DIR = "geotiff_pyramids"

        private const val TAG = "SeaBathyLayers"

        /**
         * One background thread for closing layer resources and deleting their
         * app-owned files, in submission order. Process-wide (not tied to the
         * Activity), so teardown work queued by onDestroy still completes.
         */
        private val RELEASE_EXECUTOR = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "layer-release").apply { isDaemon = true }
        }
        /** Never a real colour-tile key (those are positive): tiles saved under it are emptied on the next opening. */
        private const val STALE_COLOURS_KEY = -1
        private const val TILEJSON_VERSION = "2.1.0"
        private const val RASTER_TILE_SIZE = 256
        private const val DEFAULT_MIN_ZOOM = 0
        private const val DEFAULT_MAX_ZOOM = 22
        private const val DEFAULT_FORMAT = "png"
        private const val CONTOUR_COLOR = "#00C8B4"
        private const val VECTOR_CONTOUR_SOURCE_LAYER = "contours"
        private val VECTOR_FORMATS = setOf("pbf", "mvt")

        /** Left out at the deep end when fitting colours to a layer's depths. */
        private const val FIT_TAIL = 0.01

        /**
         * The colour range that fits a layer: its depths, from the surface
         * down. Land in a survey (a coast or islands) would otherwise take
         * the shallow colours and squash the water into a few.
         */
        fun fitRange(shallowestMetres: Double, deepestMetres: Double, histogram: au.opendepth.app.geotiff.DepthHistogram? = null): Pair<Double, Double> {
            // The bulk of the survey: one deep hole shouldn't stretch the
            // colours so the rest is all one shade. Only the deep tail is
            // trimmed: the shallowest few cells are reef tops, bommies and
            // shoals, and the range must never hide them.
            if (histogram != null && !histogram.isEmpty) {
                val deepest = histogram.percentile(FIT_TAIL)
                if (deepest.isFinite() && shallowestMetres - deepest >= 1.0) {
                    return fitRange(shallowestMetres, deepest)
                }
            }
            val deep = floor(deepestMetres)
            val shallow = ceil(shallowestMetres).let { if (deep < 0.0) minOf(it, 0.0) else it }
            return shallow to deep
        }

        /**
         * Starts a depth layer on a ramp that spans its own data, rounded to
         * whole metres, so an imported raster always renders with usable
         * contrast before the user touches the range controls.
         */
        fun autoFitRamp(grid: DepthGrid): DepthRampSettings =
            autoFitRamp(grid.shallowestMetres, grid.deepestMetres)

        /** As above, from a [DepthSource]'s real extremes rather than a decoded grid's. */
        fun autoFitRamp(source: DepthSource): DepthRampSettings =
            autoFitRamp(source.shallowestMetres, source.deepestMetres)

        private fun autoFitRamp(shallowestMetres: Double, deepestMetres: Double): DepthRampSettings {
            val (shallow, deep) = fitRange(shallowestMetres, deepestMetres)
            if (!shallow.isFinite() || !deep.isFinite() || shallow - deep < 1.0) {
                return DepthRampSettings()
            }
            return DepthRampSettings(
                paletteId = DepthRampSettings.DEFAULT_PALETTE_ID,
                shallowMetres = shallow,
                deepMetres = deep
            )
        }
    }
}
