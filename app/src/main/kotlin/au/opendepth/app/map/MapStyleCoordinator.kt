package au.opendepth.app.map

import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.model.GeoBounds
import au.opendepth.app.model.MapCredit
import au.opendepth.app.model.MapCredits
import au.opendepth.app.settings.AppSettingsRepository
import au.opendepth.app.settings.BasemapType
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.maps.MapLibreMap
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
    /** The credit line in full, and the short line drawn on the chart ([MapCredits.compactLine]). */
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
    /** A timed retry is waiting to run. */
    private var retryQueued = false
    /** The offline canvas is up because the phone had no internet, not because the basemap failed. */
    private var waitingForInternet = false
    /** When the timed retries ran out with the internet up (elapsed time, ms), or null. */
    private var gaveUpAtMs: Long? = null
    private val retryBasemap = Runnable {
        retryQueued = false
        if (!usingOfflineFallback || !MapStyleFactory.requiresNetwork(currentType)) return@Runnable
        // The internet went while the retry waited: the connection callback brings the basemap back.
        if (!isOnline()) {
            waitingForInternet = true
            return@Runnable
        }
        DiagnosticLog.log(TAG, "retrying the $currentType basemap (retry $autoRetries)")
        rebuild(currentType)
    }

    // A pan, zoom or boat-follow move made while a new style loads is kept: the camera saved at
    // the start is put back only when nothing has moved it since. The map reports moves through
    // the main thread's queue, so watching starts through the queue too: a move made before the
    // rebuild but reported after it starts isn't taken for one made during the load.
    private var cameraWatch = 0
    private var watchingCamera = false
    private var cameraMovedDuringLoad = false
    private var cameraListenerMap: MapLibreMap? = null
    private val cameraMoveStarted = MapLibreMap.OnCameraMoveStartedListener {
        if (watchingCamera) cameraMovedDuringLoad = true
    }

    private fun watchCameraWhileLoading(map: MapLibreMap) {
        if (cameraListenerMap !== map) {
            map.addOnCameraMoveStartedListener(cameraMoveStarted)
            cameraListenerMap = map
        }
        cameraMovedDuringLoad = false
        watchingCamera = false
        val watch = ++cameraWatch
        retryHandler.post { if (cameraWatch == watch) watchingCamera = true }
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
        retryQueued = false
        // Some styles (dark-matter too) set their own centre and zoom when they load;
        // the camera is put back afterwards so the view doesn't jump.
        val preservedCamera = map.cameraPosition
        watchCameraWhileLoading(map)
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
            waitingForInternet = true
            DiagnosticLog.log(TAG, "rebuild: offline, using the offline style straight away")
            onMessage("No internet — showing your own layers. The online basemap comes back when you're connected.")
            map.setStyle(MapStyleFactory.offlineFallback()) { loadedStyle ->
                if (!mapHolder.isCurrent(generation)) return@setStyle
                finishStyleLoad(generation, loadedStyle, preservedCamera, onReady, path = "offlineStart:$type")
            }
            return
        }
        usingOfflineFallback = false
        waitingForInternet = false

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
        val online = isOnline()
        waitingForInternet = !online
        if (online && autoRetries < RETRY_DELAYS_MS.size) {
            val delayMs = RETRY_DELAYS_MS[autoRetries++]
            DiagnosticLog.log(TAG, "online basemap failed while online: trying again in ${delayMs / 1000} s")
            retryHandler.postDelayed(retryBasemap, delayMs)
            retryQueued = true
            if (autoRetries == 1) onMessage("Couldn't load the online basemap — trying again")
        } else {
            // Out of retries with the internet up: a connection report tries again only after a wait.
            if (online) gaveUpAtMs = android.os.SystemClock.elapsedRealtime()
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

    /**
     * The internet is back: swap the offline canvas for the chosen basemap.
     *
     * Called for every report that the connection is working, which comes often on a moving
     * boat, so it reloads only when the canvas went up for want of internet (or [newConnection]:
     * the caller saw the phone go from no internet to internet, or onto another network). A
     * basemap that failed with the internet up is left to the timed retries and, once those have
     * run out, tried again at most once every [BasemapReconnect.WAIT_AFTER_GIVING_UP_MS].
     */
    fun onConnectivityRestored(newConnection: Boolean = false) {
        if (!usingOfflineFallback || !MapStyleFactory.requiresNetwork(currentType)) return
        val cameBack = waitingForInternet || newConnection
        if (!BasemapReconnect.shouldReload(cameBack, retryQueued, gaveUpAtMs, android.os.SystemClock.elapsedRealtime())) return
        // A new connection gets the timed retries afresh.
        if (cameBack) {
            autoRetries = 0
            gaveUpAtMs = null
        }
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
        if (path.startsWith("primary:")) {
            autoRetries = 0
            gaveUpAtMs = null
        }
        mapHolder.style = loadedStyle
        // Stop watching (a start still queued too) before putting the camera back: that is a move as well.
        cameraWatch++
        watchingCamera = false
        if (cameraMovedDuringLoad) {
            DiagnosticLog.log(TAG, "the chart was moved while the style loaded: left where it is")
        } else {
            mapHolder.map?.cameraPosition = preservedCamera
        }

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
        addAll(overlays.visibleCredits(viewOnScreen()))
        // Each of these already says what it is the credit of ("Sea: ...", "Nav marks: ...").
        extraAttributions().forEach { add(MapCredit(MapCredit.Group.BUILT_IN, "", it)) }
    }

    /** The part of the chart on screen; null when it isn't known, or crosses the 180° line. */
    private fun viewOnScreen(): GeoBounds? = runCatching {
        val b = mapHolder.map?.projection?.visibleRegion?.latLngBounds ?: return null
        GeoBounds(b.longitudeWest, b.latitudeSouth, b.longitudeEast, b.latitudeNorth).takeIf { it.isValid }
    }.getOrNull()

    /** Recomputes the credit line from the basemap and the layers on screen. */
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

/**
 * Whether a report that the internet is working should load the online basemap again while the
 * offline canvas stands in for it. Kept apart from the map so the rule can be tested on its own.
 */
internal object BasemapReconnect {
    /** How long after the timed retries have run out before a connection report tries again. */
    const val WAIT_AFTER_GIVING_UP_MS = 10 * 60_000L

    /**
     * [cameBack]: the canvas went up for want of internet, or the phone is on a new connection.
     * [retryQueued]: a timed retry is already waiting. [gaveUpAtMs]: when the timed retries ran
     * out with the internet up, or null. [nowMs] is on the same clock as [gaveUpAtMs].
     */
    fun shouldReload(cameBack: Boolean, retryQueued: Boolean, gaveUpAtMs: Long?, nowMs: Long): Boolean = when {
        cameBack -> true
        // The timed retry keeps its wait.
        retryQueued -> false
        gaveUpAtMs == null -> true
        else -> nowMs - gaveUpAtMs >= WAIT_AFTER_GIVING_UP_MS
    }
}
