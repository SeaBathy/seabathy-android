package au.opendepth.app.map

import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.model.MapCredit
import au.opendepth.app.model.MapCredits
import au.opendepth.app.settings.AppSettingsRepository
import au.opendepth.app.settings.BasemapType
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.maps.Style

/**
 * Owns every basemap and style change.
 *
 * MapLibre discards custom sources and layers on `setStyle()`, so all style
 * changes funnel through [rebuild], which reinstalls the fixed layers, reattaches
 * the overlay stack and only then reports readiness. Work from a superseded
 * rebuild is dropped by checking the map generation.
 */
class MapStyleCoordinator(
    private val mapHolder: MapHolder,
    private val settings: AppSettingsRepository,
    private val overlays: OverlayLayerController,
    private val onStyleInstalled: () -> Unit,
    /** The credit line in full, and the short line it shrinks to ([MapCredits.compactLine]). */
    private val onAttributionChanged: (full: String, short: String) -> Unit,
    private val onMessage: (String) -> Unit,
    /** Whether the phone has working internet now (checked, not just a network). */
    private val isOnline: () -> Boolean = { true },
    /** Credits for data drawn outside the overlay stack (sea conditions, buoys, zones), each saying what it is for. */
    private val extraAttributions: () -> List<String> = { emptyList() },
    private val graticule: GraticuleController? = null,
    private val navMarks: NavMarksController? = null,
    private val zones: MarineZonesController? = null
) {
    /** Showing the blank offline canvas instead of the chosen online basemap. */
    var usingOfflineFallback = false
        private set

    var currentType: String = BasemapType.DEFAULT
        private set

    var customUrl: String = ""
        private set

    var customAttribution: String = ""
        private set

    val customBasemapConfigured: Boolean get() = customUrl.isNotBlank()

    /** The person's own map links, newest first. */
    var savedBasemaps: List<au.opendepth.app.settings.SavedBasemap> = emptyList()
        private set

    /** The saved map shown as the basemap now, if any. */
    val savedInUse: au.opendepth.app.settings.SavedBasemap?
        get() = if (currentType == BasemapType.CUSTOM) savedBasemaps.firstOrNull { it.url == customUrl } else null

    // Tracks the style fetch that [rebuild] is currently waiting on, so a
    // later report that it failed (from the map's own fail-loading listener)
    // can tell whether it's still relevant and whether it's worth falling
    // back for (only a remote basemap's style document can fail this way).
    private var pendingGeneration: Int = -1
    private var pendingIsRemote: Boolean = false

    // A style that failed while the phone was online (a DNS hiccup just after start-up, a busy
    // server) is tried again a few times; the connectivity callback can't help, because nothing
    // about the connection changes.
    private val retryHandler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
    private var autoRetries = 0
    private val retryBasemap = Runnable {
        if (!usingOfflineFallback || !MapStyleFactory.requiresNetwork(currentType) || !isOnline()) return@Runnable
        DiagnosticLog.log(TAG, "retrying the $currentType basemap (retry $autoRetries)")
        rebuild(currentType)
    }

    /** Loads the persisted basemap selection into memory. */
    fun loadSettings() {
        settings.loadBasemap().let { saved ->
            currentType = saved.current
            customUrl = saved.customUrl
            // The built-in satellite map chosen as the basemap by an older version was saved with its old credit.
            customAttribution = MapCredits.current(saved.customAttribution)
        }
        savedBasemaps = settings.loadSavedBasemaps()
    }

    fun saveCustomBasemap(url: String, attribution: String) {
        customUrl = url
        customAttribution = attribution
        settings.saveCustomBasemap(url, attribution)
    }

    /** Keeps a link in the saved list (the same link again replaces its name and credit) and shows it. */
    fun saveAndUseOwn(name: String, url: String, attribution: String) {
        savedBasemaps = au.opendepth.app.settings.SavedBasemaps.upsert(savedBasemaps, au.opendepth.app.settings.SavedBasemap(name, url, attribution))
        settings.saveSavedBasemaps(savedBasemaps)
        val kept = savedBasemaps.first()
        saveCustomBasemap(kept.url, kept.attribution)
        rebuild(BasemapType.CUSTOM)
    }

    fun useSaved(map: au.opendepth.app.settings.SavedBasemap) {
        saveCustomBasemap(map.url, map.attribution)
        rebuild(BasemapType.CUSTOM)
    }

    /** Takes a link out of the list; if it is the basemap now, the default map takes its place. */
    fun deleteSaved(map: au.opendepth.app.settings.SavedBasemap) {
        savedBasemaps = au.opendepth.app.settings.SavedBasemaps.remove(savedBasemaps, map.url)
        settings.saveSavedBasemaps(savedBasemaps)
        if (customUrl == map.url) clearCustomBasemap()
    }

    fun clearCustomBasemap() {
        customUrl = ""
        customAttribution = ""
        settings.clearCustomBasemap()
        if (currentType == BasemapType.CUSTOM) {
            rebuild(BasemapType.DEFAULT)
        } else {
            refreshAttribution()
        }
    }

    fun rebuild(requestedType: String = currentType, onReady: (() -> Unit)? = null) {
        val type = resolveType(requestedType)
        currentType = type
        settings.saveCurrentBasemap(type)

        val map = mapHolder.map ?: return
        retryHandler.removeCallbacks(retryBasemap)
        // Some styles (dark-matter too) set their own centre and zoom when they load;
        // the camera is put back afterwards so the view doesn't jump.
        val preservedCamera = map.cameraPosition
        val generation = mapHolder.beginRebuild()
        pendingGeneration = generation
        pendingIsRemote = MapStyleFactory.requiresNetwork(type)
        DiagnosticLog.log(TAG, "rebuild: type=$type remote=$pendingIsRemote generation=$generation")

        // With no internet the online style can only fail, after a long
        // timeout — a blank chart (and no layers) for ten seconds or more at
        // sea. Go straight to the offline canvas; the basemap comes back
        // when the connection does (see [onConnectivityRestored]).
        if (pendingIsRemote && !isOnline()) {
            pendingGeneration = -1
            usingOfflineFallback = true
            DiagnosticLog.log(TAG, "rebuild: offline, using the offline style straight away")
            onMessage("No internet — showing your own layers. The online basemap comes back when you're connected.")
            map.setStyle(MapStyleFactory.offlineFallback()) { loadedStyle ->
                if (!mapHolder.isCurrent(generation)) return@setStyle
                finishStyleLoad(generation, loadedStyle, preservedCamera, onReady, path = "offlineStart:$type")
            }
            return
        }
        usingOfflineFallback = false

        map.setStyle(MapStyleFactory.create(type, customUrl)) { loadedStyle ->
            if (pendingGeneration == generation) pendingGeneration = -1
            if (!mapHolder.isCurrent(generation)) {
                DiagnosticLog.log(TAG, "style loaded but superseded: generation=$generation current=${mapHolder.generation}")
                return@setStyle
            }
            finishStyleLoad(generation, loadedStyle, preservedCamera, onReady, path = "primary:$type")
        }
    }

    /**
     * The online basemap's style failed to load. Overlays are added only after
     * the style loads, so this switches to the blank offline style and the
     * user's own layers still show.
     */
    fun handleStyleLoadFailure() {
        val generation = pendingGeneration
        if (generation == -1 || !mapHolder.isCurrent(generation) || !pendingIsRemote) {
            DiagnosticLog.log(
                TAG,
                "handleStyleLoadFailure ignored: pendingGeneration=$generation " +
                    "current=${mapHolder.generation} pendingIsRemote=$pendingIsRemote"
            )
            return
        }
        pendingGeneration = -1
        val map = mapHolder.map ?: run {
            DiagnosticLog.log(TAG, "handleStyleLoadFailure ignored: no map")
            return
        }
        usingOfflineFallback = true
        DiagnosticLog.log(TAG, "handleStyleLoadFailure: falling back to offline style, generation=$generation")
        if (isOnline() && autoRetries < RETRY_DELAYS_MS.size) {
            val delayMs = RETRY_DELAYS_MS[autoRetries++]
            DiagnosticLog.log(TAG, "online basemap failed while online: trying again in ${delayMs / 1000} s")
            retryHandler.postDelayed(retryBasemap, delayMs)
            if (autoRetries == 1) onMessage("Couldn't load the online basemap — trying again")
        } else {
            onMessage("Couldn't load the online basemap (no internet, or the basemap address isn't working) — showing offline layers only")
        }
        val preservedCamera = map.cameraPosition
        map.setStyle(MapStyleFactory.offlineFallback()) { loadedStyle ->
            if (!mapHolder.isCurrent(generation)) {
                DiagnosticLog.log(TAG, "fallback style loaded but superseded: generation=$generation current=${mapHolder.generation}")
                return@setStyle
            }
            finishStyleLoad(generation, loadedStyle, preservedCamera, onReady = null, path = "offlineFallback")
        }
    }

    /** The internet is back: swap the offline canvas for the chosen basemap. */
    fun onConnectivityRestored() {
        if (!usingOfflineFallback || !MapStyleFactory.requiresNetwork(currentType)) return
        DiagnosticLog.log(TAG, "connectivity restored: reloading the $currentType basemap")
        rebuild(currentType)
    }

    private fun finishStyleLoad(
        generation: Int,
        loadedStyle: Style,
        preservedCamera: CameraPosition,
        onReady: (() -> Unit)?,
        path: String
    ) {
        DiagnosticLog.log(TAG, "finishStyleLoad: path=$path generation=$generation")
        if (path.startsWith("primary:")) autoRetries = 0
        mapHolder.style = loadedStyle
        mapHolder.map?.cameraPosition = preservedCamera

        BaseMapLayers.install(loadedStyle, graticule, navMarks, zones)
        overlays.attachOrRestore(generation) {
            if (!mapHolder.isCurrent(generation)) return@attachOrRestore
            DiagnosticLog.log(TAG, "overlays ready: path=$path generation=$generation")
            onStyleInstalled()
            refreshAttribution()
            onReady?.invoke()
        }
    }

    /**
     * Every credit for what is on the chart now, in the order of the credit
     * line: the basemap, the layers on show, then the built-in data that is
     * switched on. The line and the full list are both made from these.
     */
    fun credits(): List<MapCredit> = buildList {
        baseAttribution()?.let { add(MapCredit(MapCredit.Group.BASEMAP, "", it)) }
        addAll(overlays.visibleCredits())
        // Each of these already says what it is the credit of ("Sea: ...", "Nav marks: ...").
        extraAttributions().forEach { add(MapCredit(MapCredit.Group.BUILT_IN, "", it)) }
    }

    /** Recomputes the credit line from the basemap and visible overlays. */
    fun refreshAttribution() {
        val all = credits()
        onAttributionChanged(MapCredits.line(all), MapCredits.compactLine(all))
    }

    private fun baseAttribution(): String? = when {
        usingOfflineFallback -> null
        currentType == BasemapType.DARK || currentType == BasemapType.OSM -> "OpenFreeMap © OpenMapTiles • © OpenStreetMap contributors"
        // A map link somebody added shows the credit they typed, with nothing added to it.
        currentType == BasemapType.CUSTOM -> MapCredits.current(customAttribution.trim()).ifBlank { savedInUse?.name ?: "Custom online tiles" }

        else -> null
    }

    /** Falls back off "custom" when no custom URL has been configured. */
    private fun resolveType(requestedType: String): String {
        if (requestedType != BasemapType.CUSTOM || customUrl.isNotBlank()) {
            return requestedType
        }
        onMessage("Set a custom basemap link in Settings first")
        return if (currentType == BasemapType.CUSTOM) BasemapType.DEFAULT else currentType
    }

    private companion object {
        const val TAG = "SeaBathyStyle"
        /** Waits before each automatic retry of a basemap that failed while online. */
        val RETRY_DELAYS_MS = longArrayOf(2_000L, 6_000L, 20_000L)
    }
}
