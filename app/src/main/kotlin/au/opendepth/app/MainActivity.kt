package au.opendepth.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.os.StrictMode
import android.util.Log
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import au.opendepth.app.data.DataSourceRepository
import au.opendepth.app.data.DataSourceStore
import au.opendepth.app.data.OverlayLayerRepository
import au.opendepth.app.data.WaypointRepository
import au.opendepth.app.data.WaypointStore
import au.opendepth.app.diagnostics.DebugLogShareService
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.diagnostics.MapLibreDiagnostics
import au.opendepth.app.diagnostics.ResourceTracker
import au.opendepth.app.download.OfflineTileDownloadController
import au.opendepth.app.download.isOfflineDownload
import au.opendepth.app.download.offlineDownloadsDir
import au.opendepth.app.download.CompletedDownloads
import au.opendepth.app.download.DownloadPrompts
import au.opendepth.app.map.DepthQueryController
import au.opendepth.app.map.GpsController
import au.opendepth.app.map.GraticuleController
import au.opendepth.app.map.LocalTileConnectivity
import au.opendepth.app.map.MapHolder
import au.opendepth.app.map.MapStyleCoordinator
import au.opendepth.app.map.OverlayLayerController
import au.opendepth.app.map.RouteController
import au.opendepth.app.model.RoutePoint
import au.opendepth.app.nav.NavGeo
import au.opendepth.app.nav.NavigationFeature
import au.opendepth.app.map.WaypointOverlayController
import au.opendepth.app.gdal.GdalTileSource
import au.opendepth.app.geotiff.GeoTiffReader
import au.opendepth.app.model.GeoBounds
import au.opendepth.app.model.OverlayLayer
import au.opendepth.app.model.Waypoint
import au.opendepth.app.ui.dp
import au.opendepth.app.settings.AppSettingsRepository
import au.opendepth.app.settings.BasemapType
import au.opendepth.app.settings.DepthDisplayMode
import au.opendepth.app.settings.VisualSettings
import au.opendepth.app.settings.XyzTilePreset
import au.opendepth.app.storage.GeoTiffImporter
import au.opendepth.app.storage.GpxExportService
import au.opendepth.app.storage.LayerImportCoordinator
import au.opendepth.app.storage.MbtilesImporter
import au.opendepth.app.storage.SeabedDownload
import au.opendepth.app.terrain.Terrain3DScreen
import au.opendepth.app.ui.AppTheme
import au.opendepth.app.ui.BasemapSelector
import au.opendepth.app.ui.ChartHud
import au.opendepth.app.ui.CoordinateEditorDialog
import au.opendepth.app.ui.CustomBasemapDialog
import au.opendepth.app.ui.DataSourceDialog
import au.opendepth.app.ui.DownloadZoneDialog
import au.opendepth.app.ui.DepthRampDialog
import au.opendepth.app.ui.ImportProgressDialog
import au.opendepth.app.ui.InsetBinder
import au.opendepth.app.ui.LayerPanelBinder
import au.opendepth.app.ui.MainViews
import au.opendepth.app.ui.NewWaypointSheet
import au.opendepth.app.ui.PanelDialogs
import au.opendepth.app.ui.SettingsPanel
import au.opendepth.app.ui.SidePanel
import au.opendepth.app.ui.ToolMode
import au.opendepth.app.ui.WaypointEditDialog
import au.opendepth.app.ui.WaypointPanelBinder
import au.opendepth.app.ui.XyzTileDialog
import com.google.android.material.snackbar.Snackbar
import com.google.gson.Gson
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Hosts the chart screen and wires the map, overlay stack, tools and panels
 * together.
 *
 * Domain behaviour lives in the `map`, `ui`, `data`, `storage` and `geotiff`
 * packages. What is left here is activity-level work: lifecycle, the armed tool
 * mode, and the handful of decisions that need to see more than one
 * collaborator at once.
 */
class MainActivity : AppCompatActivity() {

    private lateinit var preferences: SharedPreferences
    private lateinit var views: MainViews

    private val gson = Gson()

    /**
     * Logs and swallows any exception a child coroutine didn't catch (for
     * example an import finishing while the activity closes), rather than
     * crashing the app.
     */
    private val scope = CoroutineScope(
        Dispatchers.Main + SupervisorJob() + CoroutineExceptionHandler { _, error ->
            Log.e(TAG, "Unhandled coroutine exception", error)
            DiagnosticLog.logError(TAG, "unhandled coroutine exception", error)
        }
    )
    private val mapHolder = MapHolder()

    private lateinit var settingsRepository: AppSettingsRepository
    private lateinit var waypointStore: WaypointStore
    private lateinit var dataSourceStore: DataSourceStore

    private lateinit var overlays: OverlayLayerController
    private lateinit var styleCoordinator: MapStyleCoordinator
    private lateinit var waypointOverlay: WaypointOverlayController
    private lateinit var graticule: GraticuleController
    private lateinit var navMarks: au.opendepth.app.map.NavMarksController
    private lateinit var navFeature: NavigationFeature
    private lateinit var conditions: au.opendepth.app.conditions.ConditionsFeature
    private val routeController: RouteController get() = navFeature.routes
    private lateinit var depthQuery: DepthQueryController
    private lateinit var gpsController: GpsController
    private lateinit var layerImports: LayerImportCoordinator
    private lateinit var depthUpdates: au.opendepth.app.storage.DepthUpdateWatcher
    private lateinit var offlineDownloads: OfflineTileDownloadController

    private lateinit var hud: ChartHud
    /** The top bar, or a side rail with the phone on its side (Settings > Map display). */
    private lateinit var helm: au.opendepth.app.ui.HelmLayout
    private lateinit var sidePanel: SidePanel
    private lateinit var basemapSelector: BasemapSelector
    private lateinit var panels: PanelDialogs
    private lateinit var backup: au.opendepth.app.backup.BackupFeature
    private lateinit var importProgressDialog: ImportProgressDialog
    private lateinit var coordinateEditor: CoordinateEditorDialog
    private lateinit var layerPanel: LayerPanelBinder
    private lateinit var waypointSheet: NewWaypointSheet
    private lateinit var waypointEditDialog: WaypointEditDialog
    private lateinit var depthRampDialog: DepthRampDialog
    private lateinit var rampFollower: au.opendepth.app.map.ScreenRampFollower
    private lateinit var contourLinesDialog: au.opendepth.app.ui.ContourLinesDialog
    private lateinit var chartMakerDialog: au.opendepth.app.ui.ChartMakerDialog
    private lateinit var settingsPanel: SettingsPanel
    private lateinit var dataSourcesPanel: au.opendepth.app.ui.DataSourcesPanel
    private lateinit var storagePanel: au.opendepth.app.ui.StoragePanel
    private lateinit var xyzDialog: XyzTileDialog
    private lateinit var dataSourceDialog: DataSourceDialog
    private lateinit var downloadZoneDialog: DownloadZoneDialog
    private lateinit var customBasemapDialog: CustomBasemapDialog
    private lateinit var gpxExport: GpxExportService
    private lateinit var debugLogShare: DebugLogShareService
    private lateinit var terrain3d: Terrain3DScreen

    /** When the chart's place was last saved (elapsed realtime), see [CAMERA_SAVE_MS]. */
    private var cameraSavedAt = 0L

    /**
     * The chart's place, in its own small file ([CAMERA_PREFERENCES_NAME]): saved every few
     * seconds while following the boat, it no longer rewrites the main settings file, with all
     * the waypoints, routes and layers, each time.
     */
    private lateinit var cameraPreferences: SharedPreferences
    private lateinit var cameraSettings: AppSettingsRepository
    private lateinit var scaleBar: au.opendepth.app.ui.ChartScaleBar
    private lateinit var open3dChip: au.opendepth.app.ui.Open3dChip
    private lateinit var creditsPanel: au.opendepth.app.ui.MapCreditsPanel
    /** The structure finder, drift planner and chartplotter export. */
    private lateinit var fishingTools: au.opendepth.app.fishing.FishingTools
    /** The catch log: the Catch chip, catches on the chart, their list and GPX. */
    private lateinit var catchLog: au.opendepth.app.fishing.CatchLog
    /** Sync between devices through the backup folder; see [au.opendepth.app.backup.SyncFeature]. */
    private lateinit var sync: au.opendepth.app.backup.SyncFeature

    private var visual = VisualSettings()
    private var tool = ToolMode.NONE
    private var depthQueryJob: Job? = null
    private var resourceSnapshotJob: Job? = null

    private val downloadPrompts by lazy {
        DownloadPrompts(
            context = this,
            scope = scope,
            isLoaded = { path -> overlays.layerWithSource(path) != null },
            offerImport = { pending ->
                closePanelsForImport()
                offlineDownloads.offerImportForCompletedDownload(pending.path, pending.sourceName, pending.attribution)
            },
            showMessage = ::showAlert
        )
    }

    private val mbtilesPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let {
                closePanelsForImport()
                layerImports.importMbtiles(it)
            }
        }
    }

    private val geoTiffPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                // A persisted grant is what lets this URI be reopened again
                // later — after the app restarts — without ever having
                // copied the file into private storage.
                runCatching {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                closePanelsForImport()
                layerImports.importGeoTiff(uri)
            }
        }
    }


    private val locationPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        askingLocation = false
        if (granted[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            gpsController.start()
            watchForFirstFix()
            // A man overboard pressed before location was allowed: the GPS is kept on for it now.
            if (mob != null) au.opendepth.app.nav.MobWaitService.start(this)
        } else {
            // Drop back to off so the button does not claim to be tracking.
            gpsController.turnOff()
            cancelPendingMob()
            explainLocationRefused(approximateOnly = granted[Manifest.permission.ACCESS_COARSE_LOCATION] == true)
        }
        updateGpsButton()
    }

    /** Only for the download's progress notification: downloads work without it. */
    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        DiagnosticLog.init(applicationContext)
        recordCrashes()
        if (BuildConfig.DEBUG) installStrictMode()
        super.onCreate(savedInstanceState)
        MapLibre.getInstance(this)
        DiagnosticLog.log(TAG, "=== cold start: onCreate (savedState=${savedInstanceState != null}) ===")
        MapLibreDiagnostics.install(applicationContext)
        LocalTileConnectivity.install(applicationContext)
        setContentView(R.layout.activity_main)

        preferences = getSharedPreferences(PREFERENCES_NAME, MODE_PRIVATE)
        views = MainViews(this)
        // The one agreement that covers every feature (see SafetyTerms); posted so it sits above startup cards.
        window.decorView.post { au.opendepth.app.ui.SafetyTerms.showIfNeeded(this, preferences) { mapGuide.onTermsAgreed(it) } }
        if (au.opendepth.app.backup.AppBackup.takeRestoreFailed(filesDir)) {
            DiagnosticLog.log(TAG, "the backup chosen before the restart couldn't be restored: nothing was changed")
            window.decorView.post { showAlert("Couldn't restore the backup, so nothing was changed. The phone may be short of space: free some and restore it again.") }
        }

        buildDomain()
        buildUi()

        waypointStore.load()
        catchLog.load()
        // A photo being taken when Android closed the app: its result comes after onStart.
        savedInstanceState?.let { state ->
            val id = state.getString(STATE_PHOTO_FOR_ID)
            val file = au.opendepth.app.ui.waypointPhotoFile(java.io.File(filesDir, PHOTOS_DIR), state.getString(STATE_PHOTO_FOR_FILE))
            if (id != null && file != null) photoFor = id to file
        }
        dataSourceStore.load()
        visual = settingsRepository.loadVisual()
        // Before any position is written: the waypoint list below, then the chart readout.
        au.opendepth.app.util.CoordinateFormatter.mode = settingsRepository.loadPositionFormat()
        settingsRepository.loadRasterQuality(this).let { quality ->
            GeoTiffReader.importMaxDimension = quality.maxDimension
            GdalTileSource.defaultColourTileSize = quality.gdalTilePixels
        }
        // Before any depth layer is drawn: its shallow water is striped from the first tile.
        au.opendepth.app.geotiff.ShallowWater.markMetres = navFeature.settings.shallowMarkM
        waypointOverlay.setNamesVisible(settingsRepository.loadShowWaypointNames())
        waypointOverlay.setClustering(settingsRepository.loadWaypointClusters())
        styleCoordinator.loadSettings()

        InsetBinder.bind(views, helm.frame)
        helm.apply(resources.configuration)
        // Back closes the 3D view, the waypoint sheet and the side panel first. A
        // callback (not onBackPressed, which Android 16 no longer calls for apps
        // targeting it) also gives the system's predictive back animation.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    terrain3d.isOpen -> terrain3d.close()
                    waypointSheet.isVisible -> waypointSheet.hide()
                    sidePanel.isOpen -> sidePanel.close()
                    else -> {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                        isEnabled = true
                    }
                }
            }
        })
        sidePanel.bind()
        // Sorted by nearest, the list is measured again from where the boat is as it opens.
        sidePanel.onOpened = { if (waypointGroups.sort == au.opendepth.app.ui.WaypointSort.NEAREST) refreshWaypointPanel() }
        basemapSelector.bind()
        waypointSheet.bind()
        bindTopBar()
        bindPanelActions()
        bindCards()

        views.applyPalette()
        hud.applyVisualSettings(visual)
        highlightTools()
        refreshWaypointPanel()
        layerPanel.rebuild()

        setupMap(savedInstanceState)
        // Recreated after Android closed the app, or reopened from recents, the screen gets the
        // intent it first opened with again: that was handled then (onNewIntent takes new taps).
        val fromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (savedInstanceState == null && !fromHistory) handleIncomingIntent(intent)
    }

    /**
     * Writes any crash (with its stack trace) to the debug log before the app
     * closes, so Settings > Export Debug Log shows what went wrong. Once only,
     * even when the screen is recreated.
     */
    private fun recordCrashes() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is CrashRecorder) return
        Thread.setDefaultUncaughtExceptionHandler(CrashRecorder(previous))
    }

    private class CrashRecorder(private val next: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, error: Throwable) {
            runCatching { DiagnosticLog.logError(TAG, "CRASH on thread ${thread.name}", error) }
            next?.uncaughtException(thread, error)
        }
    }

    /** Debug builds: main-thread disk/network use and leaked closeables go to the debug log. */
    private fun installStrictMode() {
        val threadPolicy = StrictMode.ThreadPolicy.Builder()
            .detectDiskReads()
            .detectDiskWrites()
            .detectNetwork()
            .detectCustomSlowCalls()
        val vmPolicy = StrictMode.VmPolicy.Builder()
            .detectLeakedSqlLiteObjects()
            .detectLeakedClosableObjects()
            .detectActivityLeaks()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val immediateExecutor = java.util.concurrent.Executor { it.run() }
            threadPolicy.penaltyListener(immediateExecutor) { violation ->
                DiagnosticLog.logError("StrictMode", "main-thread violation", violation)
            }
            vmPolicy.penaltyListener(immediateExecutor) { violation ->
                DiagnosticLog.logError("StrictMode", "VM policy violation (leaked resource)", violation)
            }
        } else {
            threadPolicy.penaltyLog()
            vmPolicy.penaltyLog()
        }

        StrictMode.setThreadPolicy(threadPolicy.build())
        StrictMode.setVmPolicy(vmPolicy.build())
    }

    /** A tapped good-weather alert's place, shown once the map and its layers are ready. */
    private var pendingAlertPlace: Triple<Double, Double, Double>? = null

    private fun showPendingAlertPlace() {
        val (lat, lng, radius) = pendingAlertPlace ?: return
        if (mapHolder.style == null || !::conditions.isInitialized) return
        pendingAlertPlace = null
        closePanelsForImport()
        conditions.showAlertPlace(lat, lng, radius)
    }

    /** The "download finished" notification was tapped (at a cold start or while running): offer the file as a layer. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.action == ACTION_SHOW_ALERT_PLACE) {
            val lat = intent.getDoubleExtra(EXTRA_ALERT_LAT, Double.NaN)
            val lng = intent.getDoubleExtra(EXTRA_ALERT_LNG, Double.NaN)
            val radius = intent.getDoubleExtra(EXTRA_ALERT_RADIUS_KM, 0.0)
            intent.action = null
            if (lat.isFinite() && lng.isFinite()) {
                pendingAlertPlace = Triple(lat, lng, radius)
                showPendingAlertPlace()
            }
            return
        }
        if (intent?.action != ACTION_OFFER_IMPORT_DOWNLOAD) return
        val path = intent.getStringExtra(EXTRA_DOWNLOADED_FILE_PATH) ?: return
        if (!isOfflineDownload(path, offlineDownloadsDir(this))) {
            DiagnosticLog.log(TAG, "ignoring import offer for a path outside the offline downloads folder")
            intent.action = null
            return
        }
        val sourceName = intent.getStringExtra(EXTRA_DOWNLOADED_SOURCE_NAME) ?: "Download"
        val attribution = intent.getStringExtra(EXTRA_DOWNLOADED_ATTRIBUTION).orEmpty()
        // Consumed so rotation or another unrelated onNewIntent call does not re-show this.
        intent.action = null
        // The same download is also recorded for the in-app offer; offer it once.
        CompletedDownloads.clear(this)
        // Already a layer (imported from the in-app offer, or the notification tapped twice): not added again.
        if (overlays.layerWithSource(java.io.File(path).absolutePath) != null) {
            toast("$sourceName is already loaded as a layer")
            return
        }
        closePanelsForImport()
        offlineDownloads.offerImportForCompletedDownload(path, sourceName, attribution)
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    // Construction ---------------------------------------------------------

    private fun buildDomain() {
        settingsRepository = AppSettingsRepository(preferences)
        cameraPreferences = getSharedPreferences(CAMERA_PREFERENCES_NAME, MODE_PRIVATE)
        cameraSettings = AppSettingsRepository(cameraPreferences)
        waypointStore = WaypointStore(WaypointRepository(preferences, gson), au.opendepth.app.data.SyncTombstones(preferences))
        dataSourceStore = DataSourceStore(DataSourceRepository(preferences, gson))

        // Built here, ahead of the rest of buildUi()'s dialogs, because
        // LayerImportCoordinator (also built in this function) needs it
        // for ImportProgressDialog — PanelDialogs itself has
        // no dependency on anything else this Activity builds.
        panels = PanelDialogs(this)
        importProgressDialog = ImportProgressDialog(this, panels)
        backup = au.opendepth.app.backup.BackupFeature(this, panels, preferences, ::toast)
        // Keeps the good-weather alert's check running after an update or a restored backup.
        au.opendepth.app.conditions.ConditionsAlerts.schedule(this, au.opendepth.app.conditions.ConditionsAlerts.load(preferences).enabled)

        overlays = OverlayLayerController(
            context = this,
            mapHolder = mapHolder,
            repository = OverlayLayerRepository(preferences, gson),
            scope = scope,
            onStackChanged = ::onOverlayStackChanged,
            onMessage = ::showAlert,
            onVisibilityChanged = ::onOverlayVisibilityChanged,
            // The layer list shows each depth layer's colour range.
            onRampRefitted = { if (::layerPanel.isInitialized) layerPanel.rebuild() },
            // Read when lines are drawn, by which time the settings are loaded.
            depthUnit = { if (::navFeature.isInitialized) navFeature.settings.units.depth else au.opendepth.app.nav.DepthUnit.METRES }
        )

        waypointOverlay = WaypointOverlayController(this, mapHolder, waypointStore.all) { waypointGroups.hidden }
        depthQuery = DepthQueryController(mapHolder, overlays)
        // Depth colours and relief light that follow the chart on screen.
        rampFollower = au.opendepth.app.map.ScreenRampFollower(mapHolder, overlays, scope) { gpsController.mode == GpsController.Mode.FOLLOW }
        gpsController = GpsController(
            this,
            mapHolder,
            onLocationChanged = { location ->
                navFeature.onLocation(location)
                noteApproximate(location)
                if (::conditions.isInitialized) conditions.onLocation(location.latitude, location.longitude)
                terrain3d.updateBoat(location)
                if (mob != null) onMobFix(location)
                checkNoTake(location.latitude, location.longitude)
                if (::fishingTools.isInitialized) fishingTools.onLocation(location)
            },
            followBearing = { location -> navFeature.chartBearing(location) },
            cameraPaused = { ::terrain3d.isInitialized && terrain3d.isOpen }
        )

        graticule = GraticuleController(mapHolder).apply {
            setVisible(settingsRepository.loadShowGrid())
        }
        // Always starts off: turning it on asks for the not-for-navigation tick again.
        navMarks = au.opendepth.app.map.NavMarksController(mapHolder)
        zones = au.opendepth.app.map.MarineZonesController(mapHolder, preferences)
        fishing = au.opendepth.app.map.FishingLayersController(this, mapHolder, preferences)
        detailMap = au.opendepth.app.map.DetailMapLayer(this, mapHolder, preferences) {
            if (::styleCoordinator.isInitialized) styleCoordinator.refreshAttribution()
        }

        styleCoordinator = MapStyleCoordinator(
            graticule = graticule,
            navMarks = navMarks,
            zones = zones,
            mapHolder = mapHolder,
            settings = settingsRepository,
            overlays = overlays,
            onStyleInstalled = ::onStyleInstalled,
            onAttributionChanged = { full, short -> hud.showAttribution(full, short) },
            onMessage = ::toast,
            isOnline = ::hasWorkingInternet,
            extraAttributions = {
                (if (::conditions.isInitialized) conditions.credits() else emptyList()) +
                    (if (::navMarks.isInitialized && navMarks.visible) listOf(au.opendepth.app.map.NavMarksController.CREDIT) else emptyList()) +
                    zoneCredits() +
                    (if (::fishing.isInitialized) fishing.credits() else emptyList()) +
                    (if (::detailMap.isInitialized) detailMap.credits() else emptyList()) +
                    (if (::navFeature.isInitialized) navFeature.tides.credits() else emptyList())
            }
        )
        watchConnectivity()

        layerImports = LayerImportCoordinator(
            context = this,
            contentResolver = contentResolver,
            filesDir = filesDir,
            scope = scope,
            overlays = overlays,
            importProgress = importProgressDialog,
            onResult = ::toastLong,
            onError = ::showAlert,
            onShowArea = ::showArea
        )
        depthUpdates = au.opendepth.app.storage.DepthUpdateWatcher(
            context = this,
            scope = scope,
            overlays = overlays,
            isOnline = ::hasWorkingInternet,
            onChanged = { if (::layerPanel.isInitialized) layerPanel.rebuild() },
            onNews = ::toastLong
        )
    }

    private fun buildUi() {
        hud = ChartHud(views)
        // First: the floating views placed below ask its frame where the top bar or rail is.
        helm = au.opendepth.app.ui.HelmLayout(this, views, hud, preferences)
        navFeature = NavigationFeature(
            activity = this,
            views = views,
            hud = hud,
            panels = panels,
            mapHolder = mapHolder,
            scope = scope,
            preferences = preferences,
            gson = gson,
            waypointStore = waypointStore,
            callbacks = object : NavigationFeature.Callbacks {
                override fun depthSampler(): (Double, Double) -> Double? {
                    val sources = overlays.visibleDepthSourcesTopFirst()
                    return { lat, lng -> sources.firstNotNullOfOrNull { runCatching { it.sampleMetres(lat, lng) }.getOrNull() } }
                }
                override fun depthLayers() = overlays.visibleDepthLayersTopFirst()
                override fun routeToolActive() = tool == ToolMode.ROUTE
                override fun creditsChanged() = styleCoordinator.refreshAttribution()
                override fun mapCentre() = mapHolder.map?.cameraPosition?.target?.let { it.latitude to it.longitude }
                override fun startGpsFollow() = followWithGps()
                override fun lastKnownPosition() = lastKnownPhonePosition()
                override fun onNavigationStarted() {
                    sidePanel.close()
                    panels.dismissAll()
                    if (tool != ToolMode.NONE) toggleTool(tool)
                }
                override fun waypointsChanged() = refreshWaypoints()
                override fun launchGpxImport() = launchGpxImportPicker()
                override fun shareGpx(points: List<RoutePoint>, name: String) = shareRouteGpx(points, name)
                override fun toast(message: String) = this@MainActivity.toastLong(message)
                override fun alert(message: String) = showAlert(message)
                override fun startGps() = startGpsAsked()
                override fun closePanels() {
                    panels.dismissAll()
                    sidePanel.close()
                }
                override fun requestNotifications() = requestNotificationPermissionIfNeeded()
                override fun unitsChanged() {
                    if (::conditions.isInitialized) conditions.unitsChanged()
                    // The depth layers are drawn again if the shallow-water mark changed, and
                    // contour lines written again in the depth unit.
                    overlays.setShallowMark(navFeature.settings.shallowMarkM)
                    overlays.refreshContours()
                    // The scale bar is in the distance unit.
                    if (::scaleBar.isInitialized) scaleBar.update()
                }
                override fun depthReadoutChanged() {
                    if (tool == ToolMode.MEASURE) return
                    mapHolder.map?.cameraPosition?.target?.let { scheduleDepthQuery(it.latitude, it.longitude) }
                }
                override fun northUp() {
                    mapHolder.map?.let { map ->
                        map.animateCamera(CameraUpdateFactory.newCameraPosition(CameraPosition.Builder(map.cameraPosition).bearing(0.0).build()))
                    }
                }
            }
        )
        conditions = au.opendepth.app.conditions.ConditionsFeature(
            activity = this,
            panels = panels,
            mapHolder = mapHolder,
            scope = scope,
            preferences = preferences,
            units = { navFeature.settings.units },
            callbacks = object : au.opendepth.app.conditions.ConditionsFeature.Callbacks {
                override fun toast(message: String) = this@MainActivity.toastLong(message)
                override fun showArea(bounds: GeoBounds) = this@MainActivity.showArea(bounds)
                override fun creditsChanged() = styleCoordinator.refreshAttribution()
                override fun isOnline() = hasWorkingInternet()
                override fun lastKnownPosition() = lastKnownPhonePosition()
                override fun startGps() = startGpsAsked()
                override fun isNavigating() = navFeature.isNavigating
                override fun marksInView(): List<au.opendepth.app.conditions.MarkReadings.Mark> {
                    val b = mapHolder.map?.projection?.visibleRegion?.latLngBounds ?: return emptyList()
                    val screen = android.graphics.RectF(0f, 0f, views.mapView.width.toFloat(), views.mapView.height.toFloat())
                    return au.opendepth.app.conditions.MarkReadings.waypointsIn(waypointOverlay.shownOnChart(screen), b.latitudeSouth, b.longitudeWest, b.latitudeNorth, b.longitudeEast) +
                        (if (::fishing.isInitialized) fishing.marksInView(screen) else emptyList())
                }
                override fun barTimeChanged() = navFeature.tides.refreshChip()
                override fun tideAt(millis: Long) = navFeature.tides.boxLine(millis)
                override fun aboutLayer(choice: au.opendepth.app.conditions.ColourChoice, picture: au.opendepth.app.conditions.SatelliteGrid?) =
                    mapGuide.aboutColour(choice, picture)
                override fun showMapKey() = mapGuide.showMapKey()
            }
        )
        // The tide chip shows the tide at the time picked on the sea conditions time bar (the chip only).
        navFeature.tides.displayTime = { if (::conditions.isInitialized) conditions.barTime() else null }
        sidePanel = SidePanel(views)
        addPhotoWaypointButton()
        coordinateEditor = CoordinateEditorDialog(this, panels)
        gpxExport = GpxExportService(this)
        debugLogShare = DebugLogShareService(this)
        terrain3d = Terrain3DScreen(
            activity = this,
            scope = scope,
            units = { navFeature.settings.units },
            shallowMetres = { navFeature.settings.shallowMarkM },
            onAddWaypoint = { lat, lng, depth ->
                val waypoint = waypointStore.add(
                    name = waypointStore.nextDefaultName(),
                    lat = lat,
                    lng = lng,
                    color = Waypoint.DEFAULT_COLOR,
                    // Signed: a drying bank is "Dries 1.5 m", not 1.5 m of water.
                    description = Terrain3DNote.describe(depth, navFeature.settings.units.depth)
                )
                refreshWaypoints()
                waypoint
            },
            onStartGps = {
                // Off -> locate, through the same permission flow as the GPS button.
                if (gpsController.mode == GpsController.Mode.OFF) cycleGps()
            },
            mapLayers = { overlays.terrainDrapes() + conditions.terrainDrapes() },
            onSaveOffline = { source, bounds, maxZoom ->
                requestNotificationPermissionIfNeeded()
                offlineDownloads.beginDownload(source, bounds, maxZoom)
            },
            onShowingChanged = { showing ->
                // The sea conditions' moving lines would keep drawing, unseen, under the 3D view.
                if (showing) conditions.onPause() else conditions.onResume()
                // Following, the chart stayed put under the 3D view: it catches up with the boat.
                if (!showing) gpsController.cameraResumed()
                // A hidden layer's file was opened to show it in 3D: closed again with the view.
                if (!showing && ::overlays.isInitialized) overlays.restHidden()
            },
            onEditWaypoint = { id ->
                waypointStore.all.firstOrNull { it.id == id }?.let { waypoint ->
                    // "Go to" from 3D centres the pin there instead of moving the hidden chart.
                    showWaypointEditor(waypoint) { terrain3d.focusWaypoint(it.id) }
                }
            }
        )
        depthRampDialog = DepthRampDialog(this, panels)
        contourLinesDialog = au.opendepth.app.ui.ContourLinesDialog(this, panels)
        chartMakerDialog = au.opendepth.app.ui.ChartMakerDialog(this, panels)
        xyzDialog = XyzTileDialog(this, panels)
        dataSourceDialog = DataSourceDialog(this, panels)
        downloadZoneDialog = DownloadZoneDialog(this, panels)
        settingsPanel = SettingsPanel(this, panels, xyzDialog, dataSourceDialog)
        dataSourcesPanel = au.opendepth.app.ui.DataSourcesPanel(this, panels, scope)
        storagePanel = au.opendepth.app.ui.StoragePanel(this, panels, scope, clear3dTiles = { terrain3d.clearSavedTiles() },
            clearReefOutlines = { fishing.clearReefOutlines() }, clearSeabedSamples = { fishing.clearSeabedSamples() })
        customBasemapDialog = CustomBasemapDialog(this, panels)
        creditsPanel = au.opendepth.app.ui.MapCreditsPanel(panels)
        scaleBar = au.opendepth.app.ui.ChartScaleBar(
            root = views.mapView.parent as android.view.ViewGroup,
            mapView = views.mapView,
            mapHolder = mapHolder,
            // It sits just above whichever of these is highest on screen, so none of them moves for it.
            above = listOf(views.hint, views.routeCard, views.measureCard, views.mapAttribution, conditions.cardView),
            unit = { navFeature.settings.units.distance }
        )
        basemapSelector = BasemapSelector(this, views, styleCoordinator, customBasemapDialog)

        fishingTools = au.opendepth.app.fishing.FishingTools(
            activity = this, panels = panels, mapHolder = mapHolder, scope = scope, overlays = overlays,
            waypoints = waypointStore, conditions = conditions, zones = zones, gpxExport = gpxExport,
            callbacks = object : au.opendepth.app.fishing.FishingTools.Callbacks {
                override fun units() = navFeature.settings.units
                override fun variation(lat: Double, lng: Double) = navFeature.variation(lat, lng)
                override fun mapCentre() = mapHolder.map?.cameraPosition?.target?.let { it.latitude to it.longitude }
                override fun startGps() = startGpsAsked()
                override fun stopFollowing() {
                    if (gpsController.releaseFollow()) updateGpsButton()
                }
                override fun closeSidePanel() = sidePanel.close()
                override fun waypointsChanged() = refreshWaypoints()
                override fun navigateTo(lat: Double, lng: Double, name: String) =
                    navFeature.startNavigation(listOf(RoutePoint(lat, lng, name)), name)
                override fun toast(message: String) = this@MainActivity.toastLong(message)
                override fun shownWaypoints(all: List<Waypoint>) = waypointGroups.visible(all)
            }
        )

        catchLog = au.opendepth.app.fishing.CatchLog(
            activity = this, panels = panels, scope = scope, preferences = preferences, gson = gson,
            mapHolder = mapHolder, coordinateEditor = coordinateEditor, gpxExport = gpxExport,
            photosDir = java.io.File(filesDir, PHOTOS_DIR),
            callbacks = object : au.opendepth.app.fishing.CatchLog.Callbacks {
                override fun units() = navFeature.settings.units
                override fun boatFix() = gpsController.last?.let { (it.latitude to it.longitude) to fixAgeMs(it) }
                override fun crosshair() = mapHolder.map?.cameraPosition?.target?.let { it.latitude to it.longitude }
                override fun isNavigating() = navFeature.isNavigating
                override fun seaArea(lat: Double, lng: Double) = conditions.areaCovering(lat, lng)
                override fun seaAt(lat: Double, lng: Double, time: Long) = conditions.readingsAt(lat, lng, time)
                override suspend fun tidesAt(lat: Double, lng: Double) = navFeature.tides.routeTides(lat, lng, forRoute = false)
                override fun tideLine(time: Long) = navFeature.tides.snapshotAt(time)
                override fun tideLineSource() = navFeature.tides.snapshotSource()
                override fun depthLayers() = overlays.visibleDepthLayersTopFirst()
                override fun takePhoto(c: au.opendepth.app.model.Catch) = this@MainActivity.launchCamera(PHOTO_FOR_CATCH + c.id)
                override fun showSeaAndTide(lat: Double, lng: Double, name: String) = pointForecast.show(lat, lng, name)
                override fun jumpTo(lat: Double, lng: Double) = flyTo(lat, lng)
                override fun closeSidePanel() = sidePanel.close()
                override fun toast(message: String) = this@MainActivity.toastLong(message)
            }
        )
        catchLog.addDrawerLink(views.waypointsList)
        sync = au.opendepth.app.backup.SyncFeature(
            context = this, panels = panels, preferences = preferences, scope = scope,
            waypoints = waypointStore, catches = catchLog.store, photosDir = java.io.File(filesDir, PHOTOS_DIR),
            callbacks = object : au.opendepth.app.backup.SyncFeature.Callbacks {
                override fun isEditing() = waypointEditDialog.isShowing || catchLog.isEditing
                override fun waypointsChanged() = refreshWaypoints()
                override fun catchesChanged() = catchLog.syncChanged()
                override fun tracksChanged(removed: Set<String>) = navFeature.tracks.onTracksChanged(removed)
                override fun toast(message: String) = this@MainActivity.toastLong(message)
            }
        )
        backup.sync = sync

        layerPanel = LayerPanelBinder(
            context = this,
            container = views.layersList,
            controller = overlays,
            panels = panels,
            onEditDepthColours = ::showDepthRampDialog,
            onOpen3d = ::open3d,
            onEditContours = ::showContourLinesDialog,
            onShowLayer = ::showLayer,
            onFindStructure = fishingTools.structure::find,
            onEditChart = ::editChart,
            onShareChart = ::shareChart,
            onAbout = { mapGuide.aboutLayer(it, overlays.isDepthLayer(it)) },
            newerLine = { depthUpdates.lineFor(it) },
            onUpdate = ::updateDepths
        )

        waypointEditDialog = WaypointEditDialog(this, panels, coordinateEditor, java.io.File(filesDir, PHOTOS_DIR))
        waypointSheet = NewWaypointSheet(views, coordinateEditor, ::saveNewWaypoint, waypointGroups)

        offlineDownloads = OfflineTileDownloadController(
            context = this,
            mapHolder = mapHolder,
            scope = scope,
            panels = panels,
            downloadZoneDialog = downloadZoneDialog,
            layerImports = layerImports,
            isOnline = ::hasWorkingInternet,
            onProgress = ::toast,
            onError = ::showAlert,
            mapView = views.mapView,
            pickerRoot = views.mapView.parent as android.view.ViewGroup,
            closePanels = ::closePanelsForImport
        )
    }

    // Connectivity -----------------------------------------------------------

    private var networkCallback: android.net.ConnectivityManager.NetworkCallback? = null

    /** The newest position any of the phone's location providers remembers, when allowed. */
    @android.annotation.SuppressLint("MissingPermission")
    private fun lastKnownPhonePosition(): Pair<Double, Double>? {
        if (!hasLocationPermission()) return null
        return runCatching {
            val manager = getSystemService(android.location.LocationManager::class.java) ?: return null
            val known = manager.getProviders(true)
                .mapNotNull { provider -> runCatching { manager.getLastKnownLocation(provider) }.getOrNull() }
                .maxByOrNull { it.time }
                ?.let { it.latitude to it.longitude }
            if (known == null) askForOnePosition(manager)
            known
        }.getOrNull()
    }

    private var onePositionAskedAt = 0L

    /** Stops that wait when the app closes: Android would otherwise keep the closed screen in memory until a fix came. */
    private var onePositionWait: android.os.CancellationSignal? = null

    /**
     * The phone remembers no position (just restarted, or the GPS hasn't been used): asks Android
     * once for where it is now, without turning the GPS button on, so the sea conditions can follow
     * the boat from the start. At most once a minute.
     */
    @android.annotation.SuppressLint("MissingPermission")
    private fun askForOnePosition(manager: android.location.LocationManager) {
        if (android.os.Build.VERSION.SDK_INT < 30 || !hasLocationPermission()) return
        val now = System.currentTimeMillis()
        if (now - onePositionAskedAt < 60_000L) return
        onePositionAskedAt = now
        val provider = listOf(android.location.LocationManager.FUSED_PROVIDER, android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
            .firstOrNull { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) } ?: return
        runCatching {
            onePositionWait?.cancel()
            val wait = android.os.CancellationSignal().also { onePositionWait = it }
            manager.getCurrentLocation(provider, wait, mainExecutor) { location ->
                if (location != null && ::conditions.isInitialized) conditions.onLocation(location.latitude, location.longitude)
            }
        }
    }

    /** True when the phone's network has been checked to reach the internet. */
    private fun hasWorkingInternet(): Boolean = !au.opendepth.app.util.NetworkGate.offlineTest && runCatching {
        val manager = getSystemService(android.net.ConnectivityManager::class.java)
        val caps = manager?.getNetworkCapabilities(manager.activeNetwork)
        caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(true)

    /** Brings the online basemap back when the internet returns (it was swapped out while offline). */
    private fun watchConnectivity() {
        val manager = getSystemService(android.net.ConnectivityManager::class.java) ?: return
        val callback = object : android.net.ConnectivityManager.NetworkCallback() {
            // A new network, or the same one working again, is worth a fresh try of the online basemap at once.
            private var lastNetwork: android.net.Network? = null
            private var lastValidated = false

            override fun onLost(network: android.net.Network) {
                lastValidated = false
            }

            override fun onCapabilitiesChanged(network: android.net.Network, caps: android.net.NetworkCapabilities) {
                val validated = caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                val newConnection = validated && (!lastValidated || network != lastNetwork)
                lastValidated = validated
                lastNetwork = network
                // The offline test acts as no signal: Android's reports don't bring the basemap back.
                if (!validated || au.opendepth.app.util.NetworkGate.offlineTest) return
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    styleCoordinator.onConnectivityRestored(newConnection = newConnection)
                    if (::conditions.isInitialized) conditions.onConnectivityRestored()
                    if (::fishing.isInitialized) fishing.onConnectivityRestored()
                    if (newConnection && ::depthUpdates.isInitialized) depthUpdates.onShown()
                }
            }
        }
        runCatching { manager.registerDefaultNetworkCallback(callback) }
            .onSuccess { networkCallback = callback }
            .onFailure { DiagnosticLog.logError(TAG, "couldn't watch connectivity", it) }
    }

    // Map ------------------------------------------------------------------

    private fun setupMap(savedState: Bundle?) {
        views.mapView.onCreate(savedState)
        // A chart app needs no more than 30 frames a second: on a 90 or 120 Hz phone this halves or
        // quarters the drawing while the map moves, which is most of what makes a phone warm.
        views.mapView.setMaximumFps(MAP_MAX_FPS)
        views.mapView.addOnDidFailLoadingMapListener { errorMessage ->
            DiagnosticLog.log(
                TAG,
                "onDidFailLoadingMap: $errorMessage; ${MapLibreDiagnostics.describeConnectivity(this)}"
            )
            styleCoordinator.handleStyleLoadFailure()
        }
        views.mapView.getMapAsync { map ->
            mapHolder.map = map
            // The first start after an update finds the place where the main settings kept it.
            map.cameraPosition = (if (cameraPreferences.all.isEmpty()) settingsRepository else cameraSettings).loadCameraPosition()
            // The credits line under the chart names every source shown; MapLibre's
            // logo and its (i) button only took room at the bottom.
            map.uiSettings.isLogoEnabled = false
            map.uiSettings.isAttributionEnabled = false

            styleCoordinator.rebuild()

            map.addOnMapClickListener { position ->
                // A seagrass answer still on its way would cover what this tap shows.
                fishing.dropSeagrassAnswer()
                val waypoint = waypointOverlay.waypointIdAt(position)
                    ?.let { waypointStore.byId(it) }
                // Zoomed out, a numbered circle of close waypoints zooms in to them.
                // Only with no tool on: in the route, waypoint and measure tools the tap does the tool's job.
                val cluster = if (waypoint == null && tool == ToolMode.NONE) waypointOverlay.clusterAt(position) else null
                when {
                    cluster != null -> {
                        if (gpsController.releaseFollow()) updateGpsButton()
                        map.animateCamera(CameraUpdateFactory.newLatLngZoom(cluster.first, cluster.second))
                    }
                    waypoint == null -> handleMapTap(position.latitude, position.longitude)
                    // Route and measure snap to a tapped waypoint instead of
                    // opening its editor, so a route can be planned through marks.
                    tool == ToolMode.ROUTE -> navFeature.addRoutePoint(waypoint.lat, waypoint.lng, waypoint.name)
                    tool == ToolMode.MEASURE -> navFeature.measure.add(waypoint.lat, waypoint.lng)
                    else -> showWaypointEditor(waypoint)
                }
                true
            }

            // A drag (not a pinch) while following lets go of the boat, as on
            // a chartplotter; tap GPS again to follow.
            map.addOnMoveListener(object : org.maplibre.android.maps.MapLibreMap.OnMoveListener {
                override fun onMoveBegin(detector: org.maplibre.android.gestures.MoveGestureDetector) {
                    if (gpsController.releaseFollow()) updateGpsButton()
                }
                override fun onMove(detector: org.maplibre.android.gestures.MoveGestureDetector) = Unit
                override fun onMoveEnd(detector: org.maplibre.android.gestures.MoveGestureDetector) = Unit
            })

            map.addOnCameraMoveListener {
                val position = map.cameraPosition
                position.target?.let { target ->
                    hud.showCoordinates(target.latitude, target.longitude)
                }
                scaleBar.update(position)
            }

            map.addOnCameraIdleListener {
                val position = map.cameraPosition
                val target = position.target ?: return@addOnCameraIdleListener
                // Following the boat the chart rests every second or two: saved now and then, and on leaving the app.
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - cameraSavedAt >= CAMERA_SAVE_MS) {
                    cameraSavedAt = now
                    cameraSettings.saveCameraPosition(position)
                }
                styleCoordinator.refreshAttribution()
                graticule.refresh()
                // Contour lines are for the part of the chart on screen: worked out again once it rests.
                overlays.refreshContours()
                rampFollower.refresh()
                hud.showCoordinates(target.latitude, target.longitude)
                scaleBar.update(position)
                refresh3dChip()
                if (tool != ToolMode.MEASURE) {
                    scheduleDepthQuery(target.latitude, target.longitude)
                }
            }
        }
    }

    /** Called after every style rebuild, once the overlay stack is attached. */
    private fun onStyleInstalled() {
        // Waypoints go on last so they stay above imported rasters.
        waypointOverlay.install()
        fishingTools.install()
        // Just under the waypoints, above the tool marks.
        catchLog.install()
        navFeature.onStyleInstalled()
        conditions.onStyleInstalled()
        fishing.install()
        // Just above the user's layers, under the fishing areas installed before it.
        detailMap.install()
        // Over the user's layers and sea colours, under the tracks, route and waypoints.
        offlineTest.onStyleInstalled()
        showPendingAlertPlace()
        // The new style starts with no boat on it: put back where the GPS last had it.
        gpsController.onStyleInstalled()
        scaleBar.update()
        navFeature.placeCompass()
        hud.setCrosshairVisible(tool != ToolMode.MEASURE)
        hud.applyVisualSettings(visual)
        layerPanel.rebuild()
        refresh3dChip()
    }

    /** A depth layer came on or went off screen, or the layers changed. */
    private fun refresh3dChip() {
        if (::open3dChip.isInitialized) open3dChip.refresh()
    }

    /** A layer was shown or hidden: its credit comes or goes, and the depth under the crosshair may change. */
    private fun onOverlayVisibilityChanged() {
        rampFollower.refresh()
        refresh3dChip()
        navFeature.onLayersChanged()
        styleCoordinator.refreshAttribution()
        mapHolder.map?.cameraPosition?.target?.let { target ->
            scheduleDepthQuery(target.latitude, target.longitude)
        }
    }

    private fun onOverlayStackChanged() {
        layerPanel.rebuild()
        depthUpdates.onLayersChanged()
        refresh3dChip()
        navFeature.onLayersChanged()
        styleCoordinator.refreshAttribution()
        mapHolder.map?.cameraPosition?.target?.let { target ->
            scheduleDepthQuery(target.latitude, target.longitude)
        }
    }

    /** The UPDATE button on a layer's card: asks first, as it can be a big download. */
    private fun updateDepths(layer: au.opendepth.app.model.OverlayLayer) {
        if (!hasWorkingInternet()) {
            toastLong("Updating the depths needs internet")
            return
        }
        val area = au.opendepth.app.storage.DepthUpdates.areaOf(layer.source.substringAfterLast('/')) ?: return
        val news = depthUpdates.lineFor(layer).orEmpty()
        toast("Looking up the size…")
        scope.launch {
            // How big it is, as the box picker says it. Not known (a server is slow): it can still be tried.
            val size = withContext(Dispatchers.IO) {
                runCatching { au.opendepth.app.storage.HighDetailDepths.estimate(this@MainActivity, area) }.getOrNull()
            }
            if (isFinishing || isDestroyed) return@launch
            if (size != null && !size.ok) {
                showAlert(size.text)
                return@launch
            }
            panels.confirm(
                title = "Update these depths?",
                message = "$news\n\n${size?.let { it.text + "\n\n" }.orEmpty()}This downloads the area again and puts the new depths in this " +
                    "layer's place, with its name and colours. The old depths stay until the new ones are ready.",
                confirmLabel = "Update",
                destructive = false
            ) {
                sidePanel.close()
                layerImports.updateHighDetail(layer)
            }
        }
    }

    /**
     * The waypoint and route tools place their point at the centre crosshair
     * rather than where the finger landed, so a mark can be positioned
     * precisely by panning. The tap position is only a fallback for when the
     * camera target is unavailable.
     */
    private fun handleMapTap(lat: Double, lng: Double) {
        when (tool) {
            ToolMode.WAYPOINT -> showWaypointSheetAtCentre(lat, lng)

            ToolMode.ROUTE -> {
                val centre = mapHolder.map?.cameraPosition?.target
                val pointLat = centre?.latitude ?: lat
                val pointLng = centre?.longitude ?: lng
                // A second tap without moving the map would add a 0 m leg.
                val last = navFeature.lastRoutePoint()
                if (last != null && NavGeo.distanceM(last.lat, last.lng, pointLat, pointLng) < 1.0) {
                    toast("Move the map to put the crosshair on the next point")
                } else {
                    navFeature.addRoutePoint(pointLat, pointLng)
                }
            }

            ToolMode.MEASURE -> navFeature.measure.add(lat, lng)

            // A waypoint was tried first; then a catch, structure marks, buoys and zones, and last the
            // detail map, which lies under them all (it covers every tap in Australian waters zoomed out).
            ToolMode.NONE -> if (!catchLog.showAt(lat, lng) && !fishingTools.structure.showMarkAt(lat, lng) &&
                !showNavMarkAt(lat, lng)
            ) {
                // Seagrass lies over the detail map: its service is asked first, the detail map's card if no bed is there.
                val detail = detailMap.describeAt(lat, lng)
                val show = { info: au.opendepth.app.map.MapInfo -> if (!isFinishing && !isDestroyed) showMapInfo(info) }
                if (!fishing.askSeagrassAt(lat, lng, show, orElse = { detail?.let(show) }, preferOther = detail != null)) detail?.let(show)
            }
        }
    }

    private fun setNavMarksVisible(value: Boolean) {
        navMarks.setVisible(value)
        styleCoordinator.refreshAttribution()
    }

    /** Turning the buoys layer on: the first-launch agreement (SafetyTerms) already covers it. */
    private fun confirmNavMarks(onResult: (Boolean) -> Unit) {
        onResult(!isFinishing && !isDestroyed)
    }

    /** Shows what a buoy, zone or fishing layer has at the tap; false when none has anything there. */
    private fun showNavMarkAt(lat: Double, lng: Double): Boolean {
        if (!navMarks.visible && !zones.anyShown && !fishing.anyShown) return false
        val map = mapHolder.map ?: return false
        val point = map.projection.toScreenLocation(org.maplibre.android.geometry.LatLng(lat, lng))
        val info = navMarks.describeAt(point)?.let { (title, detail) ->
            val lines = detail.lines().filter { it.isNotBlank() && it != au.opendepth.app.map.NavMarksController.NOT_FOR_NAVIGATION }
            au.opendepth.app.map.MapInfo(
                badge = "Nav mark", badgeColour = android.graphics.Color.parseColor("#F59E0B"), title = title,
                paragraphs = lines, fine = au.opendepth.app.map.NavMarksController.NOT_FOR_NAVIGATION
            )
        } ?: fishing.describePointsAt(point)
            // Ramps and marine park zones before fishing areas, which a zone's card names instead of hiding.
            ?: zones.describeAt(point)?.let { fishing.withClosureAt(point, it) }
            ?: fishing.describeAreasAt(point) ?: return false
        if (isFinishing || isDestroyed) return true
        showMapInfo(info)
        return true
    }

    private fun showWaypointSheetAtCentre(fallbackLat: Double, fallbackLng: Double) {
        // Guards against a single tap being reported more than once (seen on
        // a cold-start map before its first frame has settled), which would
        // otherwise reset the sheet's pending position mid-gesture.
        if (waypointSheet.isVisible) return
        val centre = mapHolder.map?.cameraPosition?.target
        waypointSheet.show(
            centre?.latitude ?: fallbackLat,
            centre?.longitude ?: fallbackLng
        )
    }

    // Top bar --------------------------------------------------------------

    private fun bindTopBar() {
        ToolMode.SELECTABLE.forEach { mode ->
            views.toolButtons[mode]?.setOnClickListener { toggleTool(mode) }
        }

        views.btnGps.setOnClickListener { cycleGps() }
        findViewById<android.view.View>(R.id.btnMob).setOnClickListener { manOverboard() }

        views.coordinates.setOnClickListener {
            val target = mapHolder.map?.cameraPosition?.target ?: return@setOnClickListener
            coordinateEditor.show(
                title = "Go to coordinates",
                initialLat = target.latitude,
                initialLng = target.longitude,
                positiveLabel = "Create waypoint",
                showMoveButton = true,
                onMoveMap = ::flyTo
            ) { lat, lng -> waypointSheet.show(lat, lng) }
        }
    }

    private fun toggleTool(mode: ToolMode) {
        val next = if (tool == mode) ToolMode.NONE else mode

        if (tool == ToolMode.MEASURE && next != ToolMode.MEASURE) {
            clearMeasurement()
        }

        tool = next
        hud.showHint(if (next == ToolMode.NONE) null else getString(next.hintResId))
        hud.setCrosshairVisible(next != ToolMode.MEASURE)
        navFeature.showRouteSummary()
        hud.showDepth("")
        highlightTools()
    }

    private fun highlightTools() {
        val palette = AppTheme.palette
        views.toolButtons.forEach { (mode, button) ->
            button.imageTintList = ColorStateList.valueOf(
                if (mode == tool) palette.accent else palette.secondaryText
            )
        }
        updateGpsButton()
    }

    private fun cycleGps() {
        if (gpsController.cycleMode() == GpsController.Mode.OFF) {
            gpsController.stop()
            gpsController.clearMarker()
            // Turning the GPS off is how a waiting man overboard is called off: it must not fire later.
            cancelPendingMob()
            // Otherwise a GPS-speed ETA keeps using the last fix's speed.
            routeController.updateGpsSpeedKnots(null)
            navFeature.refreshRoute()
        } else if (hasLocationPermission()) {
            gpsController.start()
            watchForFirstFix()
        } else {
            askLocationPermission()
        }
        updateGpsButton()
    }

    /**
     * After the GPS is turned on: says so when Android's location is off, or when no position has
     * come after a few seconds, rather than the chart just showing nothing.
     */
    private fun watchForFirstFix() {
        if (!gpsController.isLocationOn) {
            showAlert("Location is off. Turn on Location in Android's settings (pull down from the top of the screen) to see the boat on the chart.")
            return
        }
        val startedAt = System.currentTimeMillis()
        views.mapView.postDelayed({
            if (gpsController.mode != GpsController.Mode.OFF && gpsController.receivedAt < startedAt) {
                toast("Waiting for a GPS position: it can take a minute, quicker with a clear view of the sky")
            }
        }, FIRST_FIX_WAIT_MS)
    }

    private var approximateToldAt = 0L

    /**
     * A position good only to hundreds of metres (phone masts, no GPS yet): said once in a
     * while, so the boat a kilometre or two out isn't taken for where you are.
     */
    private fun noteApproximate(location: android.location.Location) {
        if (!location.hasAccuracy() || location.accuracy < APPROXIMATE_M) return
        val now = System.currentTimeMillis()
        if (now - approximateToldAt < 60_000L) return
        approximateToldAt = now
        val km = location.accuracy / 1000f
        val within = if (km >= 1f) String.format(Locale.US, "%.0f km", km) else "${(location.accuracy / 100).toInt() * 100} m"
        toast("Approximate position (within about $within): no GPS fix yet. It sharpens outdoors with a clear view of the sky")
    }

    private fun updateGpsButton() {
        views.btnGps.imageTintList = ColorStateList.valueOf(
            when (gpsController.mode) {
                GpsController.Mode.LOCATE -> Color.parseColor(GPS_LOCATE_COLOR)
                GpsController.Mode.FOLLOW -> Color.parseColor(GPS_FOLLOW_COLOR)
                GpsController.Mode.OFF -> AppTheme.palette.secondaryText
            }
        )
    }

    /** True while Android's location question is on screen: a second ask would be refused at once. */
    private var askingLocation = false

    /** Asks for location, unless already asking (Android answers a second ask "no" straight away). */
    private fun askLocationPermission() {
        if (askingLocation) return
        askingLocation = true
        locationPermission.launch(
            arrayOf(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION
            )
        )
    }

    /**
     * A feature (track, anchor, fishing tools) needs the GPS: turned on if it is off, and if it is
     * on but SeaBathy has no location permission (taken away in Android's settings), asked for again.
     */
    private fun startGpsAsked() {
        if (gpsController.mode == GpsController.Mode.OFF) {
            cycleGps()
        } else if (!hasLocationPermission()) {
            askLocationPermission()
        }
    }

    private fun hasLocationPermission(): Boolean = ContextCompat.checkSelfPermission(
        this,
        Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED

    // Side panel actions ---------------------------------------------------

    private fun bindPanelActions() {
        views.btnMapKey.setOnClickListener { mapGuide.showMapKey() }
        views.btnGetSeabed.setOnClickListener { getSeabedDepths() }
        views.btnSettings.setOnClickListener {
            settingsPanel.show(
                SettingsPanel.Callbacks(
                    currentVisual = { visual },
                    onVisualChanged = ::updateVisualSettings,
                    customBasemapConfigured = { styleCoordinator.customBasemapConfigured },
                    xyz = xyzCallbacks(),
                    onLoadMbtiles = ::launchMbtilesPicker,
                    onLoadGeoTiff = ::launchGeoTiffPicker,
                    onEditDepthColours = ::pickDepthColourLayer,
                    onExportGpx = ::exportGpx,
                    onShareDebugLog = ::shareDebugLog,
                    rasterQuality = { settingsRepository.loadRasterQuality(this) },
                    onRasterQualityChanged = { quality ->
                        settingsRepository.saveRasterQuality(quality)
                        GeoTiffReader.importMaxDimension = quality.maxDimension
                        // Large (GDAL) layers re-render straight away; smaller
                        // in-memory ones are decoded at the new size next start.
                        overlays.setGdalTileSize(quality.gdalTilePixels)
                        toastLong("${quality.label} quality set. Large surveys redraw now; smaller ones change the next time SeaBathy starts.")
                    },
                    showWaypointNames = { waypointOverlay.namesVisible },
                    onShowWaypointNamesChanged = { visible ->
                        settingsRepository.saveShowWaypointNames(visible)
                        waypointOverlay.setNamesVisible(visible)
                    },
                    showWaypointClusters = { waypointOverlay.clustering },
                    onShowWaypointClustersChanged = { on ->
                        settingsRepository.saveWaypointClusters(on)
                        waypointOverlay.setClustering(on)
                        // Zoomed out, which waypoints stand alone (and get sea readings) just changed.
                        if (::conditions.isInitialized) conditions.marksChanged()
                    },
                    onNavigationSettings = navFeature::showNavSettings,
                    onRoutes = navFeature::showRoutes,
                    // These work on the chart, so the drawer gets out of the way.
                    onTides = { sidePanel.close(); navFeature.showTides() },
                    onAnchor = { sidePanel.close(); navFeature.showAnchor() },
                    onTracks = { sidePanel.close(); navFeature.showTracks() },
                    onConditions = { sidePanel.close(); conditions.show() },
                    onImportGpx = ::launchGpxImportPicker,
                    onBackup = { backup.show() },
                    unsyncedChanges = { sync.unsyncedCount() },
                    onWaypointFromPhoto = ::pickWaypointPhoto,
                    showGrid = { graticule.visible },
                    onShowGridChanged = { visible ->
                        settingsRepository.saveShowGrid(visible)
                        graticule.setVisible(visible)
                    },
                    showScaleBar = { settingsRepository.loadShowScaleBar() },
                    helm = helm,
                    onShowScaleBarChanged = { shown ->
                        settingsRepository.saveShowScaleBar(shown)
                        scaleBar.setShown(shown)
                    },
                    positionFormat = { au.opendepth.app.util.CoordinateFormatter.mode },
                    onPositionFormatChanged = ::setPositionFormat,
                    positionExample = { mapHolder.map?.cameraPosition?.target?.let { it.latitude to it.longitude } },
                    onStorage = { storagePanel.show() },
                    onDataSources = { dataSourcesPanel.show() },
                    onDriftPlanner = { sidePanel.close(); fishingTools.drift.show() },
                    onPlotterExport = { sidePanel.close(); fishingTools.plotter.show() },
                    onCatchLog = { sidePanel.close(); catchLog.showList() },
                    showNavMarks = { navMarks.visible },
                    zones = zones,
                    fishing = fishing,
                    detailMap = detailMap,
                    depthUpdatesOn = { au.opendepth.app.storage.DepthUpdates.isOn(this) },
                    onDepthUpdatesChanged = depthUpdates::setOn,
                    offlineTestOn = { offlineTest.isOn },
                    onOfflineTest = { sidePanel.close(); offlineTest.toggle() },
                    onGuidedTour = { mapGuide.replayTour() },
                    confirmZones = ::confirmZones,
                    onZonesChanged = ::zonesChanged,
                    onShowNavMarksChanged = { wanted, done ->
                        if (!wanted) {
                            setNavMarksVisible(false)
                            done(false)
                        } else {
                            confirmNavMarks { accepted -> if (accepted) setNavMarksVisible(true); done(accepted) }
                        }
                    },
                    onGetSeabed = ::getSeabedDepths,
                    onDisplayTimeZoneChanged = ::setDisplayTimeZone,
                    dataSources = DataSourceDialog.Callbacks(
                        sources = { dataSourceStore.all },
                        onAdd = { name, urlTemplate, attribution ->
                            dataSourceStore.add(name, urlTemplate, attribution)
                        },
                        onRemove = { source -> dataSourceStore.remove(source.id) },
                        onDownload = { source ->
                            requestNotificationPermissionIfNeeded()
                            offlineDownloads.beginDownload(source)
                        }
                    )
                )
            )
        }
    }

    /** Downloads free depth data for the area on screen and opens it like any survey. */
    private fun getSeabedDepths() {
        val map = mapHolder.map ?: return
        val visible = map.projection.visibleRegion.latLngBounds
        val target = map.cameraPosition.target ?: return
        val area = SeabedDownload.areaFor(
            visible.latitudeSouth, visible.longitudeWest, visible.latitudeNorth, visible.longitudeEast,
            target.latitude, target.longitude
        )
        if (au.opendepth.app.storage.HighDetailDepths.covers(area)) {
            au.opendepth.app.ui.InfoCard(this).apply {
                badge = "Seabed depths"
                title = "Which depths?"
                rows += au.opendepth.app.ui.InfoCard.Row("High detail",
                    "${au.opendepth.app.storage.HighDetailDepths.WHERE} Up to about ${au.opendepth.app.storage.HighDetailDepths.MAX_SPAN_KM} km across.")
                rows += au.opendepth.app.ui.InfoCard.Row("Standard",
                    "GMRT, worldwide. Ship surveys blended with the GEBCO grid; much coarser away from surveys. Up to about ${SeabedDownload.MAX_SPAN_KM} km across, 55 MB at most, quick.")
                fine = "Next you draw the area on the chart and see its size first. Either one is added as a layer that also works in 3D and offline."
                actions += au.opendepth.app.ui.InfoCard.Action("Standard") {
                    sidePanel.close()
                    pickStandardArea()
                }
                actions += au.opendepth.app.ui.InfoCard.Action("High detail", primary = true) {
                    sidePanel.close()
                    pickHighDetailArea()
                }
            }.show()
            return
        }
        panels.confirm(
            title = "Get seabed depths?",
            message = "Downloads depths from GMRT, which blends ship surveys with the global GEBCO grid, and adds " +
                "them as a layer that also works in 3D and offline. Detail is best where ships have surveyed; " +
                "elsewhere it's much coarser. Next you draw the area on the chart (up to about " +
                "${SeabedDownload.MAX_SPAN_KM} km across); a smaller area comes sharper. Up to about 55 MB.",
            confirmLabel = "Choose area",
            destructive = false
        ) {
            sidePanel.close()
            pickStandardArea()
        }
    }

    /** Standard (GMRT): the user draws the box on the chart, then it downloads. */
    private fun pickStandardArea() {
        val map = mapHolder.map ?: return
        au.opendepth.app.ui.AreaPicker(
            context = this,
            root = views.mapView.parent as android.view.ViewGroup,
            mapView = views.mapView,
            map = map,
            maxKm = SeabedDownload.MAX_SPAN_KM.toDouble(),
            confirmLabel = "Get depths",
            title = "SEABED DEPTHS",
            describe = { _, show -> show("From GMRT, 55 MB at most. A smaller box comes sharper.") },
            toggle = detailMap.pickerToggle(highDetail = false),
            onConfirm = { box ->
                val area = SeabedDownload.areaFor(box.south, box.west, box.north, box.east,
                    (box.south + box.north) / 2, (box.west + box.east) / 2)
                layerImports.downloadSeabed(area)
            },
            onCancel = {}
        ).show()
    }

    /**
     * High detail: the user draws the box on the chart (two fingers still move the map), sees the
     * size and the download it means, then builds it. Starts empty, so it's clear the box is drawn.
     */
    private fun pickHighDetailArea() {
        val map = mapHolder.map ?: return
        au.opendepth.app.ui.AreaPicker(
            context = this,
            root = views.mapView.parent as android.view.ViewGroup,
            mapView = views.mapView,
            map = map,
            maxKm = au.opendepth.app.storage.HighDetailDepths.MAX_SPAN_KM.toDouble(),
            confirmLabel = "Get depths",
            describe = { _, _ -> },
            toggle = detailMap.pickerToggle(highDetail = true),
            judge = { box, show ->
                scope.launch {
                    val estimate = withContext(Dispatchers.IO) {
                        runCatching { au.opendepth.app.storage.HighDetailDepths.estimate(this@MainActivity, box.toArea()) }
                            .getOrElse {
                                au.opendepth.app.storage.HighDetailDepths.Estimate(
                                    "Couldn't reach the depth data. Check the internet connection.", true)
                            }
                    }
                    show(au.opendepth.app.ui.AreaPicker.Verdict(estimate.text, estimate.ok))
                }
            },
            onConfirm = { box -> layerImports.downloadHighDetail(box.toArea()) },
            onCancel = {}
        ).show()
    }

    private fun au.opendepth.app.ui.AreaPicker.Box.toArea() = SeabedDownload.Area(south, west, north, east, trimmed = false)

    private fun launchMbtilesPicker() {
        mbtilesPicker.launch(pickFileIntent(MbtilesImporter.EXTENSION))
    }

    /**
     * Opens the system file picker. No storage permission is needed: a picked
     * file is read in place when Android allows it, or copied into the app
     * once (see [au.opendepth.app.storage.GeoTiffImporter]).
     */
    private fun launchGeoTiffPicker() = launchGeoTiffFilePicker()

    private fun launchGeoTiffFilePicker() {
        // ACTION_OPEN_DOCUMENT (not ACTION_GET_CONTENT) is what lets the
        // returned URI's permission be persisted across app restarts, which
        // is what lets this layer be reopened again later without this app
        // ever having copied the file into private storage.
        geoTiffPicker.launch(
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
                putExtra(Intent.EXTRA_MIME_TYPES, GeoTiffImporter.ACCEPTED_MIME_TYPES)
            }
        )
    }

    private fun pickFileIntent(extensionHint: String): Intent =
        Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            // Providers report chart formats inconsistently, so the filter
            // stays wide and validation happens on import instead.
            type = "*/*"
            putExtra(Intent.EXTRA_TITLE, extensionHint)
        }

    /**
     * Imagery goes on part-transparent so reef and rock detail blends with the
     * bathymetry underneath instead of hiding it; other tile types go on solid.
     */
    private fun presetOpacityFor(preset: XyzTilePreset): Float =
        if (preset.category == XyzTilePreset.Category.SATELLITE) {
            SATELLITE_DEFAULT_OPACITY
        } else {
            1f
        }

    private fun xyzCallbacks() = XyzTileDialog.Callbacks(
        currentBasemapUrl = { styleCoordinator.customUrl },
        currentBasemapAttribution = { styleCoordinator.customAttribution },
        onAddPreset = { preset ->
            overlays.addXyzPreset(preset, opacity = presetOpacityFor(preset))
            toast("Added ${preset.label}")
        },
        onAddOverlay = { name, url, attribution ->
            overlays.addXyz(name, url, attribution)
            toast("Added $name")
        },
        onSaveBasemap = { url, attribution ->
            styleCoordinator.saveCustomBasemap(url, attribution)
            styleCoordinator.rebuild(BasemapType.CUSTOM)
            basemapSelector.sync()
            toast("Custom basemap saved")
        },
        onClearBasemap = {
            styleCoordinator.clearCustomBasemap()
            basemapSelector.sync()
            toast("Custom basemap cleared")
        }
    )

    // Cards ----------------------------------------------------------------

    private fun bindCards() {
        views.btnMeasureClear.setOnClickListener {
            clearMeasurement()
            if (tool == ToolMode.MEASURE) toggleTool(ToolMode.MEASURE)
        }

        navFeature.bind()
        // After the anchor and track chips.
        navFeature.addStatusChip(catchLog.chip, catchLog::refreshChip)
        open3dChip = au.opendepth.app.ui.Open3dChip(this, panels, object : au.opendepth.app.ui.Open3dChip.Callbacks {
            override fun depthLayers() = overlays.stackTopFirst.filter { it.visible && overlays.isDepthLayer(it) }
                .map { it to overlays.boundsOf(it.id) }
            override fun onScreen() = mapHolder.map?.projection?.visibleRegion?.latLngBounds
                ?.let { GeoBounds(it.longitudeWest, it.latitudeSouth, it.longitudeEast, it.latitudeNorth) }
            override fun crosshair() = mapHolder.map?.cameraPosition?.target?.let { it.latitude to it.longitude }
            override fun isNavigating() = navFeature.isNavigating
            override fun open(layer: OverlayLayer) = open3d(layer)
        })
        navFeature.addStatusChip(open3dChip.view, open3dChip::refresh)
        scaleBar.bind(before = views.mapAttribution, shown = settingsRepository.loadShowScaleBar())
        hud.onAttributionTapped { creditsPanel.show(styleCoordinator.credits()) }
        hud.keepCreditsClearOf(listOf(views.routeCard, views.measureCard))
        conditions.bind(
            root = views.mapView.parent as android.view.ViewGroup,
            mapView = views.mapView,
            topViews = { navFeature.topViews },
            bottomViews = listOf(views.hint, views.routeCard, views.measureCard, views.mapAttribution)
        )
        navFeature.extraTopViews = listOf(conditions.boxView)
        // Under the anchor, track and catch chips, not on top of them.
        fishingTools.structure.bind(views.mapView.parent as android.view.ViewGroup) { navFeature.topViews + navFeature.chipColumn }
    }

    /** Also stops reading the depths under the line, so no late text comes back. */
    private fun clearMeasurement() = navFeature.measure.clear()

    // Waypoints ------------------------------------------------------------

    private fun refreshWaypointPanel() {
        WaypointPanelBinder(
            context = this,
            container = views.waypointsList,
            waypoints = waypointStore.all,
            onGoTo = { waypoint ->
                flyTo(waypoint.lat, waypoint.lng)
                sidePanel.close()
            },
            onEdit = ::showWaypointEditor,
            options = waypointListOptions
        ).rebuild()
    }

    /** Waypoint groups, hidden on the chart or listed alone, and the list's order. */
    private val waypointGroups by lazy {
        au.opendepth.app.ui.WaypointGroupsPanel(panels, settingsRepository, waypointStore, ::refreshWaypoints)
    }

    private val waypointListOptions by lazy {
        au.opendepth.app.ui.WaypointListOptions(
            groups = waypointGroups,
            // The boat, else where the phone last was, else the chart centre.
            origin = {
                val fix = gpsController.last
                au.opendepth.app.ui.ListOrigin.choose(
                    fix = fix?.let { it.latitude to it.longitude },
                    fixAgeMs = fix?.let(::fixAgeMs) ?: Long.MAX_VALUE,
                    phone = ::lastKnownPhonePosition,
                    centre = mapHolder.map?.cameraPosition?.target?.let { it.latitude to it.longitude }
                )
            },
            units = { navFeature.settings.units },
            variation = { lat, lng -> navFeature.variation(lat, lng) }
        )
    }

    private fun refreshWaypoints() {
        waypointOverlay.render()
        refreshWaypointPanel()
        waypointStore.save()
        if (terrain3d.isOpen) terrain3d.updateWaypoints(waypointGroups.visible(waypointStore.all))
        if (::conditions.isInitialized) conditions.marksChanged()
    }

    private fun showWaypointEditor(
        waypoint: Waypoint,
        onJumpTo: (Waypoint) -> Unit = { target ->
            flyTo(target.lat, target.lng)
            sidePanel.close()
        }
    ) {
        waypointEditDialog.show(
            waypoint = waypoint,
            isNameTaken = { name -> waypointStore.all.any { it !== waypoint && it.name.equals(name, ignoreCase = true) } },
            onChanged = ::refreshWaypoints,
            onJumpTo = onJumpTo,
            onDelete = { target ->
                // Only plain names in the photos folder: a restored backup's list isn't trusted.
                target.photos?.forEach { au.opendepth.app.ui.waypointPhotoFile(java.io.File(filesDir, PHOTOS_DIR), it.file)?.delete() }
                waypointStore.remove(target)
                refreshWaypoints()
            },
            onAddPhoto = ::takeWaypointPhoto,
            onForecast = { target -> pointForecast.show(target.lat, target.lng, target.name) },
            groups = waypointGroups
        )
    }

    /** The sea and tide graph at a waypoint: saved sea conditions and the tides there. */
    private val pointForecast by lazy { conditions.pointForecastPanel { lat, lng -> navFeature.tides.routeTides(lat, lng, forRoute = false) } }

    // Waypoint photos ----------------------------------------------------------------

    /**
     * What a photo is being taken for, while the camera is open: [PHOTO_FOR_WAYPOINT] or
     * [PHOTO_FOR_CATCH] and its id (a waypoint's id alone, saved before 1.6.3), and the file.
     */
    private var photoFor: Pair<String, java.io.File>? = null

    private val takePicture = registerForActivityResult(ActivityResultContracts.TakePicture()) { saved ->
        val (target, file) = photoFor ?: return@registerForActivityResult
        photoFor = null
        if (target.startsWith(PHOTO_FOR_CATCH)) {
            catchLog.photoTaken(target.removePrefix(PHOTO_FOR_CATCH), file, saved, ::shrinkPhoto)
            return@registerForActivityResult
        }
        val waypointId = target.removePrefix(PHOTO_FOR_WAYPOINT)
        if (!saved || waypointStore.byId(waypointId) == null || !file.exists() || file.length() == 0L) {
            file.delete()
            return@registerForActivityResult
        }
        scope.launch {
            // Upright, and no bigger than needed: backups stay small.
            val ok = withContext(Dispatchers.IO) { runCatching { shrinkPhoto(file) }.isSuccess }
            // Looked up again: a sync may have put another device's copy in its place meanwhile.
            val waypoint = waypointStore.byId(waypointId)
            if (!ok || waypoint == null) {
                withContext(Dispatchers.IO) { file.delete() }
                toast(if (!ok) "Couldn't save the photo" else "The waypoint was deleted on another device, so the photo wasn't kept")
                return@launch
            }
            val now = System.currentTimeMillis()
            val record = listOfNotNull(navFeature.tides.snapshotLine(now)) +
                (if (::conditions.isInitialized) conditions.snapshot(waypoint.lat, waypoint.lng, now) else emptyList())
            val list = waypoint.photos ?: mutableListOf<au.opendepth.app.model.WaypointPhoto>().also { waypoint.photos = it }
            list += au.opendepth.app.model.WaypointPhoto(file.name, now, record)
            refreshWaypoints()
            showWaypointEditor(waypoint)
        }
    }

    private fun takeWaypointPhoto(waypoint: Waypoint) = launchCamera(PHOTO_FOR_WAYPOINT + waypoint.id)

    /** Opens the camera for a photo of [target] (see [photoFor]); the file is made off the main thread. */
    private fun launchCamera(target: String) {
        scope.launch {
            val made = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = java.io.File(filesDir, PHOTOS_DIR).apply { mkdirs() }
                    val file = java.io.File(dir, "${java.util.UUID.randomUUID()}.jpg")
                    file to androidx.core.content.FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
                }.getOrNull()
            }
            if (made == null) {
                toast("Couldn't open the camera")
                return@launch
            }
            photoFor = target to made.first
            runCatching { takePicture.launch(made.second) }.onFailure {
                photoFor = null
                toast("No camera app found")
            }
        }
    }

    // Waypoint from a gallery photo -------------------------------------------------

    /** "Waypoint from a photo" above the waypoint list in the layers panel. */
    private fun addPhotoWaypointButton() {
        val list = findViewById<android.view.View>(R.id.waypointsList) ?: return
        val parent = list.parent as? android.widget.LinearLayout ?: return
        val button = android.widget.TextView(this).apply {
            text = "📷  Waypoint from a photo"
            textSize = 13f
            setTextColor(android.graphics.Color.parseColor("#2DD4BF"))
            contentDescription = "Make a waypoint where a photo in your gallery was taken"
            setPadding(dp(16), dp(6), dp(16), dp(10))
            setOnClickListener { pickWaypointPhoto() }
        }
        parent.addView(button, parent.indexOfChild(list))
    }

    private val pickPhoto = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) waypointFromPhoto(uri)
    }

    /** Lets the app read where photos were taken; the picker opens whatever the answer. */
    private val mediaLocation = registerForActivityResult(ActivityResultContracts.RequestPermission()) { openPhotoPicker() }

    /** Asks for the photo's location to be readable (once), then opens the picker. */
    fun pickWaypointPhoto() {
        if (android.os.Build.VERSION.SDK_INT >= 29 &&
            checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            mediaLocation.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        } else {
            openPhotoPicker()
        }
    }

    private fun openPhotoPicker() {
        runCatching { pickPhoto.launch(arrayOf("image/jpeg", "image/heic", "image/heif", "image/*")) }
            .onFailure { toast("No file picker found") }
    }

    /**
     * Makes a waypoint where a photo was taken (from its GPS tags), with the photo and a
     * record of the time, tide, sun and moon, and the wind and sea that hour.
     */
    private fun waypointFromPhoto(uri: android.net.Uri) {
        val dir = java.io.File(filesDir, PHOTOS_DIR).apply { mkdirs() }
        val file = java.io.File(dir, "${java.util.UUID.randomUUID()}.jpg")
        scope.launch {
            val info = withContext(Dispatchers.IO) {
                runCatching {
                    copyOriginal(uri, file)
                    val exif = android.media.ExifInterface(file.path)
                    val ll = FloatArray(2)
                    val latLng: DoubleArray? = if (exif.getLatLong(ll) && (ll[0] != 0f || ll[1] != 0f) && ll[0] in -90f..90f && ll[1] in -180f..180f) {
                        doubleArrayOf(ll[0].toDouble(), ll[1].toDouble())
                    } else null
                    Pair(latLng, photoTime(exif))
                }.getOrNull()
            }
            if (info == null) {
                file.delete()
                toast("Couldn't read that photo")
                return@launch
            }
            val (latLng, taken) = info
            if (latLng == null) {
                askWherePhotoGoes(file, taken)
                return@launch
            }
            finishPhotoWaypoint(file, latLng[0], latLng[1], taken ?: System.currentTimeMillis())
        }
    }

    /**
     * The photo has no location: the waypoint goes at the crosshair or where the phone is (the
     * GPS), as the person chooses. With no GPS position the card stays open, so the photo isn't
     * lost and the crosshair can still be chosen.
     */
    private fun askWherePhotoGoes(file: java.io.File, taken: Long?) {
        val centre = mapHolder.map?.cameraPosition?.target
        var placed = false
        var card: android.app.Dialog? = null
        val noFix = android.widget.TextView(this).apply {
            textSize = 14f
            setTextColor(au.opendepth.app.ui.AppTheme.palette.destructive)
            setPadding(0, dp(12), 0, 0)
            visibility = android.view.View.GONE
            // Read out when it appears or changes.
            accessibilityLiveRegion = android.view.View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        // Just taken: most likely here, at the boat. An older one: more likely a place to find on the chart.
        val justTaken = taken != null && kotlin.math.abs(System.currentTimeMillis() - taken) < PHOTO_JUST_TAKEN_MS
        card = au.opendepth.app.ui.InfoCard(this).apply {
            badge = "Waypoint from a photo"
            title = "No location in this photo"
            paragraphs += "The camera's location tag may have been off, or the location was removed when the photo was shared."
            paragraphs += "Put the waypoint at the crosshair, or where you are now (the phone's GPS)?"
            extra = noFix
            onDismiss = { if (!placed) file.delete() }
            actions += au.opendepth.app.ui.InfoCard.Action("Cancel")
            actions += au.opendepth.app.ui.InfoCard.Action("Crosshair", primary = !justTaken) {
                placed = true
                if (centre != null) finishPhotoWaypoint(file, centre.latitude, centre.longitude, taken ?: System.currentTimeMillis())
            }
            actions += au.opendepth.app.ui.InfoCard.Action("Where I am", primary = justTaken, closes = false) {
                val fix = recentFix()
                if (fix == null) {
                    noFix.text = if (gpsController.isActive) {
                        "Still waiting for a GPS position. Try again in a moment."
                    } else {
                        "No GPS position. Turn on the GPS button on the chart and wait for a position."
                    }
                    noFix.visibility = android.view.View.VISIBLE
                } else {
                    placed = true
                    card?.dismiss()
                    finishPhotoWaypoint(file, fix.latitude, fix.longitude, taken ?: System.currentTimeMillis())
                }
            }
        }.show()
    }

    /** The GPS's latest position, when it's fresh enough to say where the phone is now. */
    private fun recentFix(): android.location.Location? =
        gpsController.last?.takeIf { System.currentTimeMillis() - it.time < MOB_FIX_MAX_AGE_MS }

    private fun finishPhotoWaypoint(file: java.io.File, lat: Double, lng: Double, taken: Long) {
        scope.launch {
            val ok = withContext(Dispatchers.IO) { runCatching { shrinkPhoto(file) }.isSuccess }
            if (!ok) {
                file.delete()
                toast("Couldn't save the photo")
                return@launch
            }
            val older = System.currentTimeMillis() - taken > 6 * 3_600_000L
            val format = au.opendepth.app.nav.NavFormat(navFeature.settings.units)
            val saved = if (::conditions.isInitialized) conditions.snapshot(lat, lng, taken, withSatellite = !older) else emptyList()
            // Saved forecast lines don't reach back that far: ask the archive.
            val past = if (older && saved.none { it.startsWith("Wind") } && hasWorkingInternet()) {
                withContext(Dispatchers.IO) { runCatching { au.opendepth.app.conditions.PastConditions.lines(lat, lng, taken, format) }.getOrDefault(emptyList()) }
            } else emptyList()
            val record = listOfNotNull(navFeature.tides.snapshotAt(taken)) + past + saved
            val stamp = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(taken))
            var name = "Photo $stamp"
            if (waypointStore.isNameTaken(name)) name = waypointStore.nextDefaultName()
            val waypoint = waypointStore.add(
                name = name, lat = lat, lng = lng, color = Waypoint.DEFAULT_COLOR,
                description = "From a photo taken $stamp"
            )
            waypoint.photos = mutableListOf(au.opendepth.app.model.WaypointPhoto(file.name, taken, record))
            refreshWaypoints()
            flyTo(lat, lng)
            sidePanel.close()
            showWaypointEditor(waypoint)
        }
    }

    /** Copies the photo as taken (with its location, when the permission allows) into [file]. */
    private fun copyOriginal(uri: android.net.Uri, file: java.io.File) {
        val original = if (android.os.Build.VERSION.SDK_INT >= 29) runCatching {
            val media = if (android.provider.DocumentsContract.isDocumentUri(this, uri)) android.provider.MediaStore.getMediaUri(this, uri) else uri
            media?.let { android.provider.MediaStore.setRequireOriginal(it) }
        }.getOrNull() else null
        val stream = original?.let { runCatching { contentResolver.openInputStream(it) }.getOrNull() }
            ?: contentResolver.openInputStream(uri) ?: error("can't open")
        stream.use { input -> file.outputStream().use { input.copyTo(it) } }
    }

    /** When a photo was taken: the GPS time (UTC) if there is one, else the camera's clock. */
    private fun photoTime(exif: android.media.ExifInterface): Long? {
        val gpsDate = exif.getAttribute(android.media.ExifInterface.TAG_GPS_DATESTAMP)
        val gpsTime = exif.getAttribute(android.media.ExifInterface.TAG_GPS_TIMESTAMP)
        if (gpsDate != null && gpsTime != null) {
            runCatching {
                val f = java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                return f.parse("$gpsDate ${gpsTime.substringBefore('.')}")!!.time
            }
        }
        val local = exif.getAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL)
            ?: exif.getAttribute(android.media.ExifInterface.TAG_DATETIME) ?: return null
        val offset = exif.getAttribute(android.media.ExifInterface.TAG_OFFSET_TIME_ORIGINAL)
        return runCatching {
            val f = java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US)
            if (offset != null) f.timeZone = java.util.TimeZone.getTimeZone("GMT$offset")
            f.parse(local)!!.time
        }.getOrNull()
    }

    /** Re-saves a camera photo upright and at most [PHOTO_MAX_PX] across. */
    private fun shrinkPhoto(file: java.io.File) {
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= PHOTO_MAX_PX) sample *= 2
        var bitmap = android.graphics.BitmapFactory.decodeFile(file.path, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            ?: error("unreadable photo")
        val rotation = when (android.media.ExifInterface(file.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
            android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        val scale = minOf(1f, PHOTO_MAX_PX.toFloat() / maxOf(bitmap.width, bitmap.height))
        if (rotation != 0f || scale < 1f) {
            val m = android.graphics.Matrix().apply { postScale(scale, scale); postRotate(rotation) }
            bitmap = android.graphics.Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
        }
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, PHOTO_QUALITY, it) }
    }

    /** A tap's findings on the chart, as an app card. */
    private fun showMapInfo(info: au.opendepth.app.map.MapInfo) {
        au.opendepth.app.ui.InfoCard(this).apply {
            badge = info.badge
            info.badgeColour?.let { badgeColour = it }
            title = info.title
            subtitle = info.subtitle
            rows += info.rows
            paragraphs += info.paragraphs
            fine = info.fine
            info.link?.let { link ->
                actions += au.opendepth.app.ui.InfoCard.Action(link.label) {
                    runCatching { startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(link.url))) }
                        .onFailure { toastLong("No web browser to open it") }
                }
            }
            actions += au.opendepth.app.ui.InfoCard.Action("Close", primary = true)
        }.show()
    }

    // Marine park zones ------------------------------------------------------------

    private lateinit var zones: au.opendepth.app.map.MarineZonesController
    /** Wrecks, artificial reefs, shark gear, fishing closures and NSW reefs (Settings → Australia). */
    private lateinit var fishing: au.opendepth.app.map.FishingLayersController
    /** Where the depth data is sharp: in the seabed box pickers and Settings → Depths. */
    private lateinit var detailMap: au.opendepth.app.map.DetailMapLayer
    private var noTake: au.opendepth.app.map.NoTakeZones? = null

    /** The guided tour, "About this layer" and the map key (see MapGuide). */
    private val mapGuideLazy = lazy {
        au.opendepth.app.ui.MapGuide(this, preferences, views, object : au.opendepth.app.ui.MapGuide.Sources {
            override fun tideChip() = navFeature.tides.chipView
            override fun seaBox() = conditions.boxView
            override fun units() = navFeature.settings.units
            override fun closePanels() {
                panels.dismissAll()
                sidePanel.close()
            }
            override fun keyState(): au.opendepth.app.ui.MapKey.State {
                val (track, bySpeed) = navFeature.tracks.keyState
                return au.opendepth.app.ui.MapKey.State(
                    depthLayers = overlays.stackTopFirst.filter { it.visible && overlays.isDepthLayer(it) }.map {
                        au.opendepth.app.ui.MapKey.DepthLayer(it.name, it.ramp ?: au.opendepth.app.model.DepthRampSettings(), it.contourSettings.on)
                    },
                    shallowMarkMetres = au.opendepth.app.geotiff.ShallowWater.markMetres,
                    zoneMode = zones.mode, names = zones.names, ramps = zones.ramps,
                    fishing = au.opendepth.app.ui.MapGuide.fishingOn(fishing),
                    navMarks = navMarks.visible,
                    detailMap = detailMap.shown,
                    marks = au.opendepth.app.ui.MapKey.Marks(
                        waypoints = waypointGroups.visible(waypointStore.all).isNotEmpty(), clusters = waypointOverlay.clustering,
                        route = routeController.routePoints.isNotEmpty(), navigating = navFeature.isNavigating,
                        track = track, trackBySpeed = bySpeed,
                        catches = catchLog.shownOnChart && catchLog.store.all.isNotEmpty()
                    ),
                    sea = conditions.keySnapshot(),
                    offlineTest = au.opendepth.app.util.NetworkGate.offlineTest
                )
            }
        })
    }
    private val mapGuide by mapGuideLazy

    /** Settings → Online and offline maps → Offline test: made at the first style, when everything it reads is ready. */
    private val offlineTestLazy = lazy {
        au.opendepth.app.ui.OfflineTest(this, preferences, mapHolder, scope, views.topBar, overlays, conditions, navFeature.tides,
            object : au.opendepth.app.ui.OfflineTest.Callbacks {
                override fun wentOffline() {
                    styleCoordinator.rebuild()
                    conditions.onConnectivityLost()
                }
                override fun cameBack() {
                    au.opendepth.app.map.LocalTileConnectivity.onInternetRegained()
                    styleCoordinator.onConnectivityRestored(newConnection = true)
                    conditions.onConnectivityRestored()
                    fishing.onConnectivityRestored()
                }
                override fun crosshair() = mapHolder.map?.cameraPosition?.target?.let { it.latitude to it.longitude }
                override fun boat() = gpsController.last?.let { it.latitude to it.longitude }
                override fun toast(message: String) = toastLong(message)
            })
    }
    private val offlineTest by offlineTestLazy
    private var noTakeLoading = false
    /** The no-take zone the boat was last in, so the warning comes once on the way in. */
    private var inNoTake: String? = null

    private fun zoneCredits(): List<String> {
        if (!::zones.isInitialized) return emptyList()
        return listOfNotNull(
            au.opendepth.app.map.MarineZonesController.CREDIT.takeIf { zones.mode != au.opendepth.app.map.ZoneMode.OFF },
            au.opendepth.app.map.MarineZonesController.NAMES_CREDIT.takeIf { zones.names },
            au.opendepth.app.map.MarineZonesController.RAMPS_CREDIT.takeIf { zones.ramps }
        )
    }

    private fun zonesChanged() {
        styleCoordinator.refreshAttribution()
        // The wrecks or artificial reefs may have been turned on or off: their readings at marks too.
        if (::conditions.isInitialized) conditions.marksChanged()
    }

    /** Turning zones on: the first-launch agreement (SafetyTerms) already covers it. */
    private fun confirmZones(done: () -> Unit) {
        zones.acknowledge()
        done()
    }

    /** Warns once on entering a no-take zone, and says when the boat has left it. */
    private fun checkNoTake(lat: Double, lng: Double) {
        if (!zones.warn) return
        val data = noTake
        if (data == null) {
            if (!noTakeLoading) {
                noTakeLoading = true
                scope.launch {
                    try {
                        noTake = withContext(Dispatchers.IO) { runCatching { au.opendepth.app.map.NoTakeZones.load(this@MainActivity) }.getOrNull() }
                    } finally {
                        noTakeLoading = false
                    }
                }
            }
            return
        }
        val zone = data.at(lat, lng)
        // "Ningaloo Marine Park · Bundegi Sanctuary Area": the park, and the zone when it has its own name.
        val name = zone?.let { z -> listOf(z.name, z.type).filter { it.isNotBlank() }.distinct().joinToString(" · ") }
        if (name == inNoTake) return
        val was = inNoTake
        inNoTake = name
        if (name == null) {
            toastLong("SeaBathy no longer shows you in a no-take zone ($was)")
            return
        }
        runCatching {
            val vibrator = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION") getSystemService(android.os.Vibrator::class.java)
            }
            vibrator?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 250, 120, 250, 120, 250), -1))
        }
        if (isFinishing || isDestroyed) return
        au.opendepth.app.ui.InfoCard(this).apply {
            badge = "No-take zone"
            badgeColour = android.graphics.Color.parseColor(au.opendepth.app.map.MarineZonesController.NT_COLOUR)
            title = "You're in a no-take zone"
            subtitle = name
            paragraphs += "No fishing or collecting here."
            fine = au.opendepth.app.map.MarineZonesController.NOT_OFFICIAL + " The warning can be late or miss a zone."
            actions += au.opendepth.app.ui.InfoCard.Action("Stop warnings") { zones.setWarn(false) }
            actions += au.opendepth.app.ui.InfoCard.Action("OK", primary = true)
        }.show()
    }

    // Man overboard ------------------------------------------------------------------

    /** A man overboard waiting for a good GPS fix: when it was pressed, and its approximate mark if one is down. */
    private class PendingMob(val pressedAtMillis: Long, val pressedElapsed: Long) {
        var provisionalId: String? = null
    }

    /**
     * The man overboard waiting for a good fix, or null. Called off when the GPS is turned off.
     * While one waits, the screen stays on and the GPS keeps running when SeaBathy is paused
     * (see onPause): a screen timeout used to stop the GPS, so the mark waited in the dark and
     * went down late, wherever the boat had got to by then.
     */
    private var mob: PendingMob? = null
        set(value) {
            val wasWaiting = field != null
            field = value
            findViewById<android.view.View>(android.R.id.content)?.keepScreenOn = value != null
            // A location foreground service keeps the GPS at full rate if the phone is locked meanwhile.
            // Posted: a man overboard marked at once (a good fix already there) never starts it.
            if (value != null && !wasWaiting) window.decorView.post { if (mob != null) au.opendepth.app.nav.MobWaitService.start(this) }
            if (value == null && wasWaiting) au.opendepth.app.nav.MobWaitService.stop(this)
            // Settled while SeaBathy was in the background: the GPS it kept on is let go, as onPause does.
            // Posted, so it comes after this fix is handled: a mark starts steering, which asks for the
            // GPS again, and would otherwise leave it running in the background.
            if (value == null && !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                window.decorView.post {
                    if (mob == null && !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) gpsController.stop()
                }
            }
        }

    /** The man overboard message on screen, replaced by the next one. */
    private var mobNote: Snackbar? = null

    /**
     * A man overboard message: a bar along the bottom of the screen that stays until OK is tapped
     * or the next message replaces it. A toast was cut to two lines on Android 12 and up, and gone
     * in a few seconds, which lost the call for help.
     */
    private fun mobMessage(message: String) {
        if (isFinishing || isDestroyed) return
        val root = findViewById<android.view.View>(android.R.id.content) ?: return
        mobNote?.dismiss()
        mobNote = Snackbar.make(root, message, Snackbar.LENGTH_INDEFINITE)
            .setTextMaxLines(MOB_MESSAGE_LINES)
            .setAction("OK") { }
            .also { it.show() }
    }

    /**
     * Man overboard: marks the boat's position at a GPS fix that is recent and accurate (see
     * [MobFix]) and starts steering back to it. With only a rough recent fix, an approximate mark
     * goes down at once and moves to the first good fix. With neither, the GPS is turned on and
     * the mark goes down at the first good fix. A remembered position minutes old is never used.
     */
    private fun manOverboard() {
        // Each press is its own man overboard: an earlier one still waiting is no longer corrected.
        val pending = PendingMob(System.currentTimeMillis(), android.os.SystemClock.elapsedRealtime())
        mob = pending
        gpsController.last?.let { onMobFix(it) }
        // Starting the GPS can hand over a position at once, so the messages below come after it.
        if (mob === pending) followWithGps()
        if (mob !== pending || pending.provisionalId != null) return
        if (!gpsController.isLocationOn) {
            mobMessage("Man overboard NOT marked yet: Location is off. Turn it on in Android's settings and the mark goes down at the first good GPS fix. Call for help: VHF 16, 000 or your EPIRB.")
        } else {
            mobMessage("Man overboard: waiting for a good GPS fix, the mark goes down then. Steering back needs GPS and SeaBathy open. Call for help: VHF 16, 000 or your EPIRB.")
        }
        views.mapView.postDelayed({
            if (mob === pending && pending.provisionalId == null) mobMessage("Man overboard still NOT marked: no good GPS fix yet. Call for help: VHF 16, 000 or your EPIRB.")
        }, MOB_STILL_WAITING_MS)
    }

    /** A position while a man overboard is waiting: marks, corrects or asks, as [MobFix] decides. */
    private fun onMobFix(fix: android.location.Location) {
        val pending = mob ?: return
        val quality = MobFix.quality(fixAgeMs(fix), fix.hasAccuracy(), fix.accuracy)
        val waited = android.os.SystemClock.elapsedRealtime() - pending.pressedElapsed
        when (MobFix.onFix(waited, pending.provisionalId != null, quality)) {
            MobFix.Action.WAIT -> Unit
            MobFix.Action.MARK -> {
                mob = null
                markOverboard(fix, pending.pressedAtMillis)
            }
            MobFix.Action.PROVISIONAL -> markOverboardApproximately(pending, fix)
            MobFix.Action.CORRECT -> {
                mob = null
                correctOverboard(pending, fix)
            }
            MobFix.Action.ASK -> {
                mob = null
                askMarkOverboardHere(pending)
            }
            MobFix.Action.GIVE_UP -> {
                mob = null
                mobMessage("No good GPS fix came to correct the man overboard mark: it stays approximate.")
            }
        }
    }

    /** How old [fix] is, by the phone's uptime clock where it can (a wrong date can't throw it). */
    private fun fixAgeMs(fix: android.location.Location): Long =
        if (fix.elapsedRealtimeNanos > 0L) (android.os.SystemClock.elapsedRealtimeNanos() - fix.elapsedRealtimeNanos) / 1_000_000L
        else System.currentTimeMillis() - fix.time

    /** A waiting man overboard is called off (the GPS was turned off or not allowed): it must not fire later somewhere else. */
    private fun cancelPendingMob() {
        val pending = mob ?: return
        mob = null
        mobMessage(
            if (pending.provisionalId == null) "Man overboard NOT marked: the GPS is off."
            else "The man overboard mark stays approximate: the GPS is off."
        )
    }

    private fun clockTime(millis: Long): String =
        java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(millis))

    private fun mobName(time: String): String =
        "MOB $time".let { if (waypointStore.isNameTaken(it)) waypointStore.nextDefaultName() else it }

    /** An approximate mark at a recent but rough fix, moved by [correctOverboard] when a good one comes. */
    private fun markOverboardApproximately(pending: PendingMob, fix: android.location.Location) {
        val time = clockTime(pending.pressedAtMillis)
        val within = Math.round(fix.accuracy)
        val name = mobName(time)
        val waypoint = waypointStore.add(
            name = name,
            lat = fix.latitude,
            lng = fix.longitude,
            color = Waypoint.DEFAULT_COLOR,
            description = "Man overboard, marked at $time. Approximate position, within about $within m.",
            icon = "mob"
        )
        // Before steering starts: that can hand over a good fix at once, which then moves this mark.
        pending.provisionalId = waypoint.id
        refreshWaypoints()
        vibrateMob()
        mobMessage("Man overboard marked at an approximate position, within about $within m. It moves to the first good GPS fix. Call for help too: VHF 16, 000 or your EPIRB.")
        navFeature.startNavigation(listOf(RoutePoint(fix.latitude, fix.longitude, name)), name, quiet = true)
    }

    /** The approximate mark moved to the first good fix, and steering restarted to it. */
    private fun correctOverboard(pending: PendingMob, fix: android.location.Location) {
        // Deleted meanwhile: taken as called off, nothing is put back.
        val waypoint = pending.provisionalId?.let { waypointStore.byId(it) } ?: return
        waypoint.lat = fix.latitude
        waypoint.lng = fix.longitude
        waypoint.desc = "Man overboard, marked at ${clockTime(pending.pressedAtMillis)}. Moved to a good GPS fix at ${clockTime(System.currentTimeMillis())}."
        refreshWaypoints()
        mobMessage("Man overboard position corrected to a good GPS fix. Steering back to it.")
        navFeature.startNavigation(listOf(RoutePoint(fix.latitude, fix.longitude, waypoint.name)), waypoint.name, quiet = true)
    }

    /** The first fix came long after MOB was pressed: the boat has moved, so ask rather than mark it silently. */
    private fun askMarkOverboardHere(pending: PendingMob) {
        if (isFinishing || isDestroyed) return
        val minutes = ((System.currentTimeMillis() - pending.pressedAtMillis) / 60_000L).coerceAtLeast(1L)
        panels.confirm(
            title = "Mark man overboard here?",
            message = "MOB was pressed at ${clockTime(pending.pressedAtMillis)}, $minutes min ago, and no GPS fix came until now. The boat has likely moved since.",
            confirmLabel = "Mark here",
            destructive = false
        ) { manOverboard() }
    }

    private fun markOverboard(fix: android.location.Location, pressedAtMillis: Long) {
        val time = clockTime(pressedAtMillis)
        val name = mobName(time)
        waypointStore.add(
            name = name,
            lat = fix.latitude,
            lng = fix.longitude,
            color = Waypoint.DEFAULT_COLOR,
            description = "Man overboard, marked at $time",
            icon = "mob"
        )
        refreshWaypoints()
        navFeature.startNavigation(listOf(RoutePoint(fix.latitude, fix.longitude, name)), name, quiet = true)
        vibrateMob()
        mobMessage("Man overboard marked. Steering back to it while GPS works and SeaBathy stays open. Call for help too: VHF 16, 000 or your EPIRB.")
    }

    private fun vibrateMob() {
        runCatching {
            val vibrator = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                getSystemService(android.os.VibratorManager::class.java)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION") getSystemService(android.os.Vibrator::class.java)
            }
            vibrator?.vibrate(android.os.VibrationEffect.createWaveform(longArrayOf(0, 400, 150, 400), -1))
        }
    }

    /** @return an error message to show on the name field, or null on success. */
    private fun saveNewWaypoint(request: NewWaypointSheet.Request): String? {
        val name = request.name.ifBlank { waypointStore.nextDefaultName() }
        if (waypointStore.isNameTaken(name)) {
            return "A waypoint called \"$name\" already exists"
        }

        waypointStore.add(
            name = name,
            lat = request.lat,
            lng = request.lng,
            color = request.color,
            description = request.description,
            icon = request.icon,
            group = request.group
        )
        waypointGroups.lastGroup = request.group
        refreshWaypoints()

        if (tool == ToolMode.WAYPOINT) toggleTool(ToolMode.WAYPOINT)
        return null
    }

    private val gpxImportPicker = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.data?.let { uri ->
                closePanelsForImport()
                navFeature.importGpx(uri)
            }
        }
    }

    private fun launchGpxImportPicker() {
        gpxImportPicker.launch(
            Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                // Providers label .gpx inconsistently; the importer checks the content.
                type = "*/*"
            }
        )
    }

    /** Follow mode with GPS on, asking for location permission if needed (used when navigating). */
    private fun followWithGps() {
        gpsController.followMode()
        if (hasLocationPermission()) {
            gpsController.start()
        } else {
            askLocationPermission()
        }
        updateGpsButton()
    }

    private fun shareRouteGpx(points: List<RoutePoint>, name: String) {
        if (points.size < 2) {
            toast("Add at least two points to export a route")
            return
        }
        val intent = runCatching { gpxExport.buildShareIntent(emptyList(), points, name) }.getOrNull()
        if (intent == null) {
            toast("Couldn't create the GPX file")
            return
        }
        runCatching { startActivity(intent) }.onFailure { toast("No app available to receive the GPX file") }
    }

    private fun exportGpx() {
        val intent = runCatching {
            gpxExport.buildShareIntent(waypointStore.all, routeController.routePoints, routeController.savedName ?: "Route")
        }.getOrElse { error ->
            DiagnosticLog.logError(TAG, "GPX export failed", error)
            toast("Couldn't create the GPX file")
            return
        }
        if (intent == null) {
            toast("Add a waypoint or route before exporting")
            return
        }
        runCatching { startActivity(intent) }
            .onFailure { error ->
                Log.e(TAG, "GPX share failed", error)
                toast("No app available to receive the GPX file")
            }
    }

    private fun shareDebugLog() {
        val intent = runCatching { debugLogShare.buildShareIntent() }.getOrElse { error ->
            DiagnosticLog.logError(TAG, "Debug log export failed", error)
            toast("Couldn't prepare the debug log for sharing")
            return
        }
        if (intent == null) {
            toast("The debug log is empty — there is nothing to share yet")
            return
        }
        runCatching { startActivity(intent) }
            .onFailure { error ->
                Log.e(TAG, "Debug log share failed", error)
                toast("No app available to receive the log file")
            }
    }

    // Depth layers ---------------------------------------------------------

    /**
     * Entry point from Settings, independent of the per-layer list. Only
     * layers with a [au.opendepth.app.geotiff.DepthSource] qualify, so
     * MBTiles layers never show up here and are never touched by it.
     */
    private fun pickDepthColourLayer() {
        val depthLayers = overlays.stackTopFirst.filter { overlays.isDepthLayer(it) }
        when {
            depthLayers.isEmpty() ->
                toast(if (overlays.isOpeningSaved) "Your layers are still opening: try again in a moment" else "Load a GeoTIFF depth layer first")

            depthLayers.size == 1 ->
                showDepthRampDialog(depthLayers.first())

            else -> panels.showChoicePanel(
                title = "Choose a depth layer",
                labels = depthLayers.map { it.name }
            ) { index -> showDepthRampDialog(depthLayers[index]) }
        }
    }

    private fun showDepthRampDialog(layer: OverlayLayer) {
        // One colours sheet for a layer: a second tap while it opens, or while it is up, does nothing.
        useLayer(layer, au.opendepth.app.map.LayerUse.COLOURS) { opened, done ->
            val source = overlays.depthSourceFor(opened.id)
            if (source == null) {
                done()
                toast("${opened.name} has no depth data to recolour")
                return@useLayer
            }
            // The colours sheet leaves the map visible; the layer list would cover it.
            sidePanel.close()

            scope.launch {
                // How the depths are spread (a second or two the first time on a big survey).
                val histogram = withContext(Dispatchers.IO) { runCatching { source.histogram() }.getOrNull() }
                if (isFinishing || isDestroyed) {
                    done()
                    return@launch
                }
                val showFollowed = depthRampDialog.show(
                    layerName = opened.name,
                    dataShallowestMetres = source.shallowestMetres,
                    dataDeepestMetres = source.deepestMetres,
                    // As on the layer now: colours fitted to the screen since the list was read included.
                    initial = overlays.stackTopFirst.firstOrNull { it.id == opened.id }?.ramp
                        ?: opened.ramp ?: OverlayLayerController.autoFitRamp(source),
                    // Every depth layer is shaded now, not only GDAL-backed ones.
                    hillshadeAvailable = true,
                    histogram = histogram,
                    fitToScreenNow = { reply -> rampFollower.fitOnce(opened.id, reply) },
                    // A hidden layer's file was opened for this: closed again once the colours are chosen.
                    onClosed = {
                        rampFollower.unwatch(opened.id)
                        done()
                    }
                ) { ramp -> rampFollower.applyFromSheet(opened.id, ramp) }
                rampFollower.watch(opened.id, showFollowed)
            }
        }
    }

    /**
     * Runs [then] with [layer] once its file is open: at once, unless it is
     * a hidden layer whose file is closed, which is opened first (without
     * showing it). [then] calls `done` once it has finished with the layer,
     * and a hidden layer is closed again when all its uses are done. A
     * second tap on the same [use] while the first is waiting or under way
     * does nothing.
     */
    private fun useLayer(
        layer: OverlayLayer,
        use: au.opendepth.app.map.LayerUse,
        then: (layer: OverlayLayer, done: () -> Unit) -> Unit
    ) {
        val opening = overlays.isAsleep(layer.id)
        if (overlays.whenAwake(layer.id, use, then) && opening) toast("Opening ${layer.name}")
    }

    private fun showContourLinesDialog(layer: OverlayLayer) {
        // The list's own copy of the layer may be from before its lines were last changed.
        val current = overlays.stackTopFirst.firstOrNull { it.id == layer.id } ?: layer
        // The sheet leaves the map visible; the layer list would cover it.
        sidePanel.close()
        contourLinesDialog.show(current.name, current.contourSettings, onMakeChart = { makeChart(current, null) }) { settings ->
            overlays.setContours(current.id, settings)
        }
    }

    /**
     * The chart maker for [depthLayer]: a new chart of its depths, or
     * [chart] made again with changed settings. A hidden layer's file is
     * opened for it, and closed again once the chart is made or the sheet
     * is closed.
     */
    private fun makeChart(depthLayer: OverlayLayer, chart: OverlayLayer?) {
        useLayer(depthLayer, au.opendepth.app.map.LayerUse.CHART) { opened, done ->
            val source = overlays.depthSourceFor(opened.id)
            if (source == null) {
                done()
                toast("${opened.name} has no depths to make a chart from")
                return@useLayer
            }
            sidePanel.close()
            val info = chart?.chart
            chartMakerDialog.show(
                layerName = opened.name,
                initial = info?.spec ?: au.opendepth.app.model.ChartSpec.defaultsFor(navFeature.settings.units.depth),
                editing = chart != null,
                hadArea = info != null && info.spec.onScreen && info.bounds != null,
                onCancel = done
            ) { spec, area -> buildChart(opened, source, chart, spec, area, done) }
        }
    }

    /** A chart layer's settings: made again from the depth layer it came from, if that is still here. */
    private fun editChart(chart: OverlayLayer) {
        val current = overlays.stackTopFirst.firstOrNull { it.id == chart.id } ?: chart
        val from = current.chart?.fromLayerId?.let { id -> overlays.stackTopFirst.firstOrNull { it.id == id } }
        if (from == null) {
            toastLong("The depth layer this chart was made from has been removed, so it can't be made again. You can still show, share or remove it.")
            return
        }
        makeChart(from, current)
    }

    /**
     * Puts the chart on the map: a new layer, or [chart] with its new
     * settings. Nothing is built first: the chart is drawn tile by tile from
     * the depth file as the map asks for it (see ChartTiles), at the file's
     * full detail. [done] runs at the end, whatever happens.
     */
    private fun buildChart(
        depthLayer: OverlayLayer,
        source: au.opendepth.app.geotiff.DepthSource,
        chart: OverlayLayer?,
        spec: au.opendepth.app.model.ChartSpec,
        @Suppress("UNUSED_PARAMETER") area: au.opendepth.app.ui.ChartMakerDialog.Area,
        done: () -> Unit
    ) {
        try {
            // Checked here, so a setting that can't make a chart is said at once, not as blank tiles.
            au.opendepth.app.map.ChartTiles.lookFor(spec, source.shallowestMetres, source.deepestMetres)
            val bounds = source.bounds
            val info = au.opendepth.app.model.ChartInfo(
                spec = spec.copy(onScreen = false), fromLayerId = depthLayer.id, fromLayerName = depthLayer.name,
                west = bounds.west, south = bounds.south, east = bounds.east, north = bounds.north, cellMetres = 0.0
            )
            if (chart != null) {
                if (!overlays.replaceChart(chart.id, info)) toast("That chart was removed meanwhile")
            } else {
                val credit = listOf(overlays.creditFor(depthLayer.id), au.opendepth.app.map.Coastline.CREDIT).filter { it.isNotBlank() }.joinToString(" • ")
                overlays.addChart("${depthLayer.name} chart".take(LayerPanelBinder.MAX_NAME_LENGTH), depthLayer, info, credit)
            }
            toastLong("Chart made. It draws in full detail as you zoom in. Not for navigation.")
        } catch (error: au.opendepth.app.map.ChartLevels.SpecError) {
            toastLong(error.message ?: "These settings can't make a chart")
        } catch (error: Exception) {
            DiagnosticLog.logError(TAG, "chart FAILED: layer=${depthLayer.name}", error)
            toastLong("Could not make the chart")
        } finally {
            done()
        }
    }

    /**
     * Shares a chart as GeoJSON (for QGIS or another map app): traced from
     * its depth file to its settings, at up to about 1,700 cells a side, so
     * a big survey's copy is less detailed than the chart on the map.
     */
    private fun shareChart(chart: OverlayLayer) {
        val current = overlays.stackTopFirst.firstOrNull { it.id == chart.id } ?: chart
        val spec = current.chart?.spec ?: au.opendepth.app.model.ChartSpec()
        overlays.whenAwake(current.id, au.opendepth.app.map.LayerUse.CHART) { opened, done ->
            val source = overlays.depthSourceFor(opened.id)
            if (source == null) {
                done()
                toast("Could not read ${opened.name}'s depths")
                return@whenAwake
            }
            var job: Job? = null
            val progress = importProgressDialog.show("Sharing the chart", "Reading the depths…", onCancel = { job?.cancel() })
            job = scope.launch {
                val dir = java.io.File(filesDir, "exports").apply { mkdirs() }
                val name = opened.name.replace(Regex("[^A-Za-z0-9 _.-]"), "").trim().ifBlank { "chart" }.take(60)
                val file = java.io.File(dir, "$name.geojson")
                try {
                    withContext(Dispatchers.Default) {
                        // Charts shared before have already been handed on.
                        dir.listFiles { f -> f.extension == "geojson" }?.forEach { it.delete() }
                        val grid = au.opendepth.app.map.ChartBuilder.gridFor(source, null, 0) { !isActive }
                            ?: throw au.opendepth.app.map.ChartLevels.SpecError("There are too few depths here for a chart")
                        val (across, down) = au.opendepth.app.fishing.ScreenDepths.cellMetres(grid)
                        au.opendepth.app.map.ChartBuilder.build(
                            grid, spec, (across + down) / 2, file,
                            progress = { text, fraction ->
                                progress.update(if (fraction != null) "$text… ${(fraction * 100).toInt()}%" else "$text…")
                            },
                            cancelled = { !isActive }
                        )
                    }
                    val uri = androidx.core.content.FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", file)
                    val intent = Intent.createChooser(
                        Intent(Intent.ACTION_SEND).apply {
                            type = "application/geo+json"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            putExtra(Intent.EXTRA_SUBJECT, "${opened.name} (not for navigation)")
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        },
                        "Share chart"
                    )
                    runCatching { startActivity(intent) }
                } catch (stopped: au.opendepth.app.map.ChartBuilder.Stopped) {
                    file.delete()
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    file.delete()
                    throw cancelled
                } catch (error: au.opendepth.app.map.ChartLevels.SpecError) {
                    file.delete()
                    toastLong(error.message ?: "Could not share ${opened.name}")
                } catch (memory: OutOfMemoryError) {
                    file.delete()
                    toastLong("Not enough memory to share this chart")
                } catch (error: Exception) {
                    file.delete()
                    DiagnosticLog.logError(TAG, "chart share FAILED: layer=${opened.name}", error)
                    toast("Could not share ${opened.name}")
                } finally {
                    progress.dismiss()
                    done()
                }
            }
        }
    }

    private fun open3d(layer: OverlayLayer) {
        // One 3D view for a layer: a second tap while it opens or builds does nothing.
        useLayer(layer, au.opendepth.app.map.LayerUse.VIEW_3D) { opened, done ->
            val source = overlays.depthSourceFor(opened.id)
            if (source == null) {
                done()
                toast("${opened.name} has no depth data to show in 3D")
                return@useLayer
            }
            sidePanel.close()
            terrain3d.open(
                name = opened.name,
                credit = overlays.creditFor(opened.id),
                depthSource = source,
                marks = waypointGroups.visible(waypointStore.all),
                region = visibleRegionWithin(source.bounds),
                detail = settingsRepository.loadRasterQuality(this).terrainDetail,
                ramp = opened.ramp ?: OverlayLayerController.autoFitRamp(source),
                // Closed, or could not be built: a hidden layer's file is closed again.
                onDone = done
            )
        }
    }

    /**
     * The part of [layerBounds] on screen, when that is clearly smaller than
     * the whole layer: a large survey opened in 3D then starts on the area
     * being looked at, at close to the survey's own resolution, instead of
     * the whole file averaged down to a few thousand cells. Null means use
     * the whole layer.
     */
    private fun visibleRegionWithin(layerBounds: GeoBounds): GeoBounds? {
        val visible = mapHolder.map?.projection?.visibleRegion?.latLngBounds ?: return null
        val west = maxOf(layerBounds.west, visible.longitudeWest)
        val east = minOf(layerBounds.east, visible.longitudeEast)
        val south = maxOf(layerBounds.south, visible.latitudeSouth)
        val north = minOf(layerBounds.north, visible.latitudeNorth)
        if (east <= west || north <= south) return null
        val visibleArea = (east - west) * (north - south)
        val layerArea = (layerBounds.east - layerBounds.west) * (layerBounds.north - layerBounds.south)
        return if (visibleArea < layerArea * REGION_3D_FRACTION) GeoBounds(west, south, east, north) else null
    }

    // Settings -------------------------------------------------------------

    private fun updateVisualSettings(settings: VisualSettings) {
        visual = settings
        settingsRepository.saveVisual(settings)
        hud.applyVisualSettings(settings)
        hud.showDepth("")
    }

    /**
     * How positions are written was changed (Settings, Map display): what is
     * on screen now is written again in the new format, with no restart.
     * Everything opened later reads the format as it opens.
     */
    private fun setPositionFormat(mode: String) {
        settingsRepository.savePositionFormat(mode)
        au.opendepth.app.util.CoordinateFormatter.mode = mode
        mapHolder.map?.cameraPosition?.target?.let { hud.showCoordinates(it.latitude, it.longitude) }
        refreshWaypointPanel()
    }

    /** The zone times are shown in (Settings > Tides and sea conditions): kept, and the times on screen shown again in it. */
    private fun setDisplayTimeZone(id: String) {
        au.opendepth.app.util.DisplayTime.set(preferences, id)
        navFeature.timeZoneChanged()
        if (::conditions.isInitialized) conditions.unitsChanged()
    }

    // Depth readout --------------------------------------------------------

    private fun scheduleDepthQuery(lat: Double, lng: Double) {
        depthQueryJob?.cancel()
        if (!depthEnabledForCurrentTool()) {
            hud.showDepth("")
            return
        }

        depthQueryJob = scope.launch {
            delay(DEPTH_QUERY_DEBOUNCE_MS)
            hud.showDepth(depthQuery.query(lat, lng, navFeature::formatDepth))
        }
    }

    private fun depthEnabledForCurrentTool(): Boolean = when (visual.depthDisplayMode) {
        DepthDisplayMode.OFF -> false
        DepthDisplayMode.NORMAL -> tool == ToolMode.NONE
        DepthDisplayMode.WAYPOINT -> tool == ToolMode.WAYPOINT
        else -> tool == ToolMode.NONE || tool == ToolMode.WAYPOINT
    }

    // Helpers --------------------------------------------------------------

    /** Out of the way of the map, which then moves to the new layer. */
    private fun closePanelsForImport() {
        panels.dismissAll()
        sidePanel.close()
    }

    /** Closes the panel and fits the layer on screen (tapping its name in the list). */
    private fun showLayer(layer: OverlayLayer) {
        val bounds = overlays.boundsOf(layer.id) ?: run {
            // A layer hidden since before the app started: where it lies is only known from its file,
            // opened for this and closed again after (unless another of its tools still has it open).
            if (overlays.isAsleep(layer.id)) {
                useLayer(layer, au.opendepth.app.map.LayerUse.GO_TO) { opened, done ->
                    if (overlays.boundsOf(opened.id) != null) showLayer(opened)
                    done()
                }
            } else {
                toast("${layer.name} has no known area to show")
            }
            return
        }
        sidePanel.close()
        if (gpsController.releaseFollow()) updateGpsButton()
        val map = mapHolder.map ?: return
        val minZoom = overlays.minZoomOf(layer.id)
        val box = LatLngBounds.from(bounds.north, bounds.east, bounds.south, bounds.west)
        val padding = (SHOW_AREA_PADDING_DP * resources.displayMetrics.density).toInt()
        val fit = map.getCameraForLatLngBounds(box, intArrayOf(padding, padding, padding, padding))
        // A map pack drawn only from zoom 10 in shows nothing when its whole
        // area is fitted on screen: go in to where it shows, at its middle.
        if (fit != null && minZoom != null && fit.zoom < minZoom) {
            map.animateCamera(CameraUpdateFactory.newLatLngZoom(fit.target ?: box.center, minZoom))
        } else {
            showArea(bounds)
        }
    }

    /** Fits [bounds] on screen, e.g. a survey that was just loaded. */
    private fun showArea(bounds: GeoBounds) {
        val box = LatLngBounds.from(bounds.north, bounds.east, bounds.south, bounds.west)
        val padding = (SHOW_AREA_PADDING_DP * resources.displayMetrics.density).toInt()
        mapHolder.map?.animateCamera(CameraUpdateFactory.newLatLngBounds(box, padding))
    }

    private fun flyTo(lat: Double, lng: Double) {
        mapHolder.map?.animateCamera(
            CameraUpdateFactory.newLatLngZoom(LatLng(lat, lng), GO_TO_ZOOM)
        )
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()

    private fun toastLong(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    /**
     * Approximate location can be kilometres out, which is unsafe on a chart,
     * so only Precise is used. Once Android stops asking (two refusals), the
     * only way back is the app's settings page, so offer it.
     */
    private fun explainLocationRefused(approximateOnly: Boolean) {
        val blocked = !ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val message = when {
            approximateOnly ->
                "SeaBathy needs Precise location to show your position: Approximate location can be " +
                    "kilometres out. Turn on \"Use precise location\" for SeaBathy in Settings."
            blocked -> "Location is turned off for SeaBathy. To show your position on the chart, allow location in Settings."
            else -> null
        }
        if (message == null) {
            toast("Location permission is needed to show your position")
            return
        }
        if (isFinishing || isDestroyed) return
        au.opendepth.app.ui.InfoCard(this).apply {
            badge = "Location"
            title = "Location is off for SeaBathy"
            paragraphs += message
            actions += au.opendepth.app.ui.InfoCard.Action("Not now")
            actions += au.opendepth.app.ui.InfoCard.Action("Open settings", primary = true) {
                runCatching {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
                }
            }
        }.show()
    }

    private fun showAlert(message: String) {
        if (isFinishing || isDestroyed) return
        au.opendepth.app.ui.InfoCard(this).apply {
            title = "SeaBathy"
            paragraphs += message
        }.show()
    }

    // Lifecycle ------------------------------------------------------------

    override fun onStart() {
        super.onStart()
        views.mapView.onStart()
        if (BuildConfig.DEBUG) startResourceSnapshots()
    }

    /** Debug builds only: a resource snapshot every minute while the app is visible; see [ResourceTracker]. */
    private fun startResourceSnapshots() {
        resourceSnapshotJob?.cancel()
        resourceSnapshotJob = scope.launch {
            while (true) {
                ResourceTracker.snapshot(this@MainActivity, "periodic", overlays.serverLayerCount)
                delay(RESOURCE_SNAPSHOT_INTERVAL_MS)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        views.mapView.onResume()
        terrain3d.onResume()
        if (gpsController.isActive && hasLocationPermission()) gpsController.start()
        downloadPrompts.onResume()
        navFeature.onResume()
        if (!terrain3d.isOpen) conditions.onResume()
        if (offlineTestLazy.isInitialized()) offlineTest.onResume()
        sync.onResume()
        depthUpdates.onShown()
        // A guided tour taken away when the app was left carries on.
        if (mapGuideLazy.isInitialized()) mapGuide.resumeTour()
    }


    override fun onPause() {
        if (mapGuideLazy.isInitialized()) mapGuide.stopTour()
        mapHolder.map?.cameraPosition?.let {
            cameraSettings.saveCameraPosition(it)
            // Also in the main settings, once per pause (not every 10 s): a backup takes the chart's place from there.
            settingsRepository.saveCameraPosition(it)
        }
        downloadPrompts.onPause()
        navFeature.onPause()
        conditions.onPause()
        terrain3d.onPause()
        waypointStore.save()
        // A man overboard still waiting for its fix keeps the GPS (the screen locked, say): it is
        // let go when the mark is settled or called off (see mob).
        if (mob == null) gpsController.stop()
        views.mapView.onPause()
        super.onPause()
    }

    override fun onStop() {
        resourceSnapshotJob?.cancel()
        resourceSnapshotJob = null
        ResourceTracker.snapshot(this, "background", overlays.serverLayerCount)
        // Colours fitted to the screen are saved on leaving, not at every refit.
        overlays.saveFollowedRamps()
        views.mapView.onStop()
        backup.onStop()
        sync.onStop()
        super.onStop()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        au.opendepth.app.geotiff.DepthGridRenderer.releasePool()
        overlays.trimMemory(level)
        if (::fishingTools.isInitialized) fishingTools.trimMemory(level)
        ResourceTracker.snapshot(this, "onTrimMemory level=$level", overlays.serverLayerCount)
    }

    override fun onDestroy() {
        networkCallback?.let { callback ->
            runCatching { getSystemService(android.net.ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
        }
        networkCallback = null
        au.opendepth.app.nav.MobWaitService.stop(this)
        navFeature.onDestroy()
        if (::fishingTools.isInitialized) fishingTools.release()
        if (::catchLog.isInitialized) catchLog.release()
        if (::sync.isInitialized) sync.release()
        if (::fishing.isInitialized) fishing.release()
        if (::detailMap.isInitialized) detailMap.release()
        if (offlineTestLazy.isInitialized()) offlineTest.release()
        // 3D closes first: closing it resumes the sea conditions' timer, which release() then stops.
        terrain3d.close()
        conditions.release()
        gpsController.stop()
        onePositionWait?.cancel()
        depthQueryJob?.cancel()
        scope.cancel()
        rampFollower.release()
        overlays.release()
        mapHolder.clear()
        views.mapView.onDestroy()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        views.mapView.onSaveInstanceState(outState)
        // Android may close the app while the camera is open: the photo still finds its waypoint after.
        photoFor?.let { (id, file) ->
            outState.putString(STATE_PHOTO_FOR_ID, id)
            outState.putString(STATE_PHOTO_FOR_FILE, file.name)
        }
    }

    /** Not recreated on rotation (see the manifest): the top bar becomes a side rail, or back. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (mapGuideLazy.isInitialized()) mapGuide.stopTour()
        if (::helm.isInitialized) helm.apply(newConfig)
        if (mapGuideLazy.isInitialized()) mapGuide.resumeTour()
    }

    override fun onLowMemory() {
        super.onLowMemory()
        views.mapView.onLowMemory()
    }

    /** Public: the download service uses these to build its notification's intent. */
    companion object {
        /** The map's frame-rate cap (see setupMap). */
        private const val MAP_MAX_FPS = 30
        /** The chart's place is saved at most this often while it moves, ms (and always on leaving). */
        private const val CAMERA_SAVE_MS = 10_000L
        /** A fix older than this is too stale to say where the phone is (man overboard has its own, stricter check: [MobFix]). */
        private const val MOB_FIX_MAX_AGE_MS = 30_000L
        /** Still no good fix this long after MOB was pressed: said again. */
        private const val MOB_STILL_WAITING_MS = 30_000L
        /** A man overboard message shows this many lines at most: enough for the longest, with the call for help. */
        private const val MOB_MESSAGE_LINES = 6
        /** A photo no older than this was most likely taken where the phone still is. */
        private const val PHOTO_JUST_TAKEN_MS = 10 * 60_000L
        /** Waypoint photos, under the app's files folder (backed up with the rest). */
        const val PHOTOS_DIR = "photos"
        private const val PHOTO_MAX_PX = 1600
        private const val PHOTO_QUALITY = 85
        private const val STATE_PHOTO_FOR_ID = "photo_for_id"
        /** [photoFor]'s target: a waypoint's photo, or a catch's. */
        private const val PHOTO_FOR_WAYPOINT = "w:"
        private const val PHOTO_FOR_CATCH = "c:"
        private const val STATE_PHOTO_FOR_FILE = "photo_for_file"
        const val TAG = "SeaBathy"
        const val PREFERENCES_NAME = "od"
        /** The chart's place alone (see cameraPreferences); older builds kept it in [PREFERENCES_NAME]. */
        const val CAMERA_PREFERENCES_NAME = "od_camera"
        const val DEPTH_QUERY_DEBOUNCE_MS = 60L
        const val REGION_3D_FRACTION = 0.6
        const val RESOURCE_SNAPSHOT_INTERVAL_MS = 60_000L
        const val GO_TO_ZOOM = 14.0
        /** No position this long after the GPS is turned on: say it's still waiting. */
        const val FIRST_FIX_WAIT_MS = 8_000L
        /** A position less accurate than this (metres) is called approximate. */
        const val APPROXIMATE_M = 200f
        const val SHOW_AREA_PADDING_DP = 32
        const val SATELLITE_DEFAULT_OPACITY = 0.7f
        const val GPS_LOCATE_COLOR = "#22C55E"
        const val GPS_FOLLOW_COLOR = "#F97316"
        const val ACTION_OFFER_IMPORT_DOWNLOAD = "au.opendepth.app.ACTION_OFFER_IMPORT_DOWNLOAD"
        const val EXTRA_DOWNLOADED_FILE_PATH = "downloaded_file_path"
        const val EXTRA_DOWNLOADED_SOURCE_NAME = "downloaded_source_name"
        const val EXTRA_DOWNLOADED_ATTRIBUTION = "downloaded_attribution"
        /** A good-weather alert was tapped: show the place's sea conditions. */
        const val ACTION_SHOW_ALERT_PLACE = "au.opendepth.app.ACTION_SHOW_ALERT_PLACE"
        const val EXTRA_ALERT_LAT = "alert_lat"
        const val EXTRA_ALERT_LNG = "alert_lng"
        const val EXTRA_ALERT_RADIUS_KM = "alert_radius_km"
    }
}
