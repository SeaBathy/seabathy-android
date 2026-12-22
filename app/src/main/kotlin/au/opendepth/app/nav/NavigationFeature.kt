package au.opendepth.app.nav

import android.content.SharedPreferences
import android.hardware.GeomagneticField
import android.location.Location
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import androidx.core.content.ContextCompat
import au.opendepth.app.R
import au.opendepth.app.data.RouteLibrary
import au.opendepth.app.data.RouteRepository
import au.opendepth.app.data.SavedRoute
import au.opendepth.app.data.WaypointStore
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.map.DepthProfile
import au.opendepth.app.map.MapHolder
import au.opendepth.app.map.MeasureController
import au.opendepth.app.map.RouteController
import au.opendepth.app.map.RouteDepthCheck
import au.opendepth.app.model.RoutePoint
import au.opendepth.app.model.Waypoint
import au.opendepth.app.tides.TideFeature
import au.opendepth.app.track.TrackFeature
import au.opendepth.app.ui.ChartFrame
import au.opendepth.app.ui.ChartHud
import au.opendepth.app.ui.DepthProfileDialog
import au.opendepth.app.ui.MainViews
import au.opendepth.app.ui.PanelDialogs
import au.opendepth.app.ui.dp
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Routes, navigation and tides: the route card, saved routes, the boat
 * profile, live route navigation with its display and alarms, GPX import
 * and the tide forecast. MainActivity forwards GPS fixes, style rebuilds
 * and lifecycle calls here.
 */
class NavigationFeature(
    private val activity: AppCompatActivity,
    private val views: MainViews,
    private val hud: ChartHud,
    private val panels: PanelDialogs,
    private val mapHolder: MapHolder,
    private val scope: CoroutineScope,
    private val preferences: SharedPreferences,
    private val gson: Gson,
    private val waypointStore: WaypointStore,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        /** Survey depth sampler for the visible depth layers (blocking; call off the main thread). */
        fun depthSampler(): (lat: Double, lng: Double) -> Double?
        fun routeToolActive(): Boolean
        fun mapCentre(): Pair<Double, Double>?
        fun startGpsFollow()
        fun onNavigationStarted()
        fun waypointsChanged()
        fun launchGpxImport()
        fun shareGpx(points: List<RoutePoint>, name: String)
        fun toast(message: String)
        fun alert(message: String)
        /** Turns the chart back to north up. */
        fun northUp()
        /** GPS on (asking for permission), without changing the camera mode if already on. */
        fun startGps()
        /** The newest position the phone remembers, before this app's GPS has a fix. */
        fun lastKnownPosition(): Pair<Double, Double>?
        fun closePanels()
        fun requestNotifications()
        /** Units or the tide changed: redo the crosshair depth readout. */
        fun depthReadoutChanged()
        /**
         * Boat & navigation settings were saved: anything showing units shows them again, and the
         * depth layers take the shallow-water mark.
         */
        fun unitsChanged()
        /** A credit shown on the map (e.g. the tide source) changed. */
        fun creditsChanged() {}
        /** The depth layers shown, top first, with their names and credits, for the seabed profile (main thread). */
        fun depthLayers(): List<DepthProfile.Layer> = emptyList()
    }

    private val navRepository = NavSettingsRepository(preferences)
    var settings: NavSettings = navRepository.load()
        private set
    val tides = TideFeature(activity, panels, scope, preferences, gson, object : TideFeature.Callbacks {
        override fun mapCentre() = callbacks.mapCentre()
        override fun lastKnownPosition() = callbacks.lastKnownPosition()
        override fun startGps() = callbacks.startGps()
        override fun isNavigating() = navigation.isNavigating
        override fun units() = settings.units
        override fun tidesChanged() {
            scheduleRouteDepthCheck()
            measure.show()
            callbacks.depthReadoutChanged()
        }
        override fun closePanels() = callbacks.closePanels()
        override fun toast(message: String) = callbacks.toast(message)
        override fun creditsChanged() = callbacks.creditsChanged()
    })

    val anchor = AnchorFeature(activity, panels, mapHolder, settings = { settings }, callbacks = object : AnchorFeature.Callbacks {
        override fun mapCentre() = callbacks.mapCentre()
        override fun startGps() = callbacks.startGps()
        override fun requestNotifications() = callbacks.requestNotifications()
        override fun isNavigating() = navigation.isNavigating
        override fun toast(message: String) = callbacks.toast(message)
    })

    val tracks = TrackFeature(activity, panels, mapHolder, scope, settings = { settings }, callbacks = object : TrackFeature.Callbacks {
        override fun startGps() = callbacks.startGps()
        override fun requestNotifications() = callbacks.requestNotifications()
        override fun isNavigating() = navigation.isNavigating
        override fun fit(points: List<RoutePoint>) = fitRoute(points)
        override fun toast(message: String) = callbacks.toast(message)
        override fun closePanels() = callbacks.closePanels()
    })

    /** The anchor and recording chips, stacked under the top bar on the left. */
    private val statusChips = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }

    /** The column of chips under the top bar on the left (anchor, track, catch): other chips there stack below it. */
    val chipColumn: View get() = statusChips

    /** What the chips added by [addStatusChip] do when navigation starts or stops. */
    private val chipRefreshers = mutableListOf<() -> Unit>()

    /**
     * Another chip for the column under the top bar (the catch button), after the anchor and
     * track ones; [refresh] runs when navigation starts or stops, as the display covers them.
     */
    fun addStatusChip(chip: View, refresh: () -> Unit) {
        statusChips.addView(chip, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })
        chipRefreshers += refresh
        refresh()
    }

    val routes = RouteController(
        mapHolder,
        RouteRepository(preferences, gson),
        settings = { settings },
        variation = ::variation
    )
    val library = RouteLibrary(preferences, gson)
    private val routeDialogs = RouteDialogs(activity, panels)

    /** The seabed along a measured line, a route leg or a whole route. */
    private val profiles: DepthProfileDialog = DepthProfileDialog(activity, panels, scope, object : DepthProfileDialog.Source {
        override fun units() = settings.units
        override fun minimumDepthM() = settings.minimumDepthM
        override fun depthLayers() = callbacks.depthLayers()
        override fun tideOver(points: List<RoutePoint>) = tideOverRoute(tides.tideNow(), points, tides::coversPoint)
        override fun tideCredit() = tides.tideNowCredit()
    })

    /** The measure tool's card: length, time, fuel and least depth, and the seabed profile. */
    val measure: MeasureFeature = MeasureFeature(views, hud, scope, MeasureController(mapHolder), object : MeasureFeature.Source {
        override fun settings() = this@NavigationFeature.settings
        override fun planSpeed() = routes.planSpeed()
        override fun variation(lat: Double, lng: Double) = this@NavigationFeature.variation(lat, lng)
        override fun depthSampler() = callbacks.depthSampler()
        override fun tideOver(points: List<RoutePoint>) = tideOverRoute(tides.tideNow(), points, tides::coversPoint)
        override fun openProfile(points: List<RoutePoint>, title: String) = profiles.show(points, title)
    })
    private val navHud: NavHud = NavHud(
        activity,
        onPrevious = { navigation.previous() },
        onSkip = { navigation.skip() },
        onMute = {
            navigation.toggleMute().also { muted ->
                callbacks.toast(if (muted) "Alarms muted" else "Alarms on")
            }
        },
        onStop = { confirmStop() }
    )
    private val navigation: NavigationController = NavigationController(
        activity = activity,
        mapHolder = mapHolder,
        hud = navHud,
        scope = scope,
        preferences = preferences,
        gson = gson,
        settings = { settings },
        tideNow = { lat, lng -> tides.tideNear(lat, lng) },
        tideShown = { tides.tideShown() },
        depthAt = { lat, lng -> withContext(Dispatchers.IO) { runCatching { callbacks.depthSampler()(lat, lng) }.getOrNull() } },
        variation = ::variation,
        onMessage = callbacks::toast
    )

    private var routeDepthJob: Job? = null
    private var routeDepthNote: String? = null

    val isNavigating: Boolean get() = navigation.isNavigating

    /** Dims the screen red for night vision; lets touches through. */
    private val nightFilter = View(activity).apply {
        setBackgroundColor(NIGHT_FILTER_COLOUR)
        isClickable = false
        isFocusable = false
        visibility = View.GONE
    }

    // Setup ----------------------------------------------------------------

    private var compassTop = -1
    private var compassEnd = -1

    /** The top bar, or the side rail with the phone on its side: what the chart's top views keep clear of. */
    private val frame: ChartFrame? get() = ChartFrame.of(views.mapView)

    /**
     * What sits along the top of the chart: the top bar (or beside a side rail, the coordinates
     * label; the rail itself is never one), the tide chip and the navigation display.
     */
    val topViews: List<View> get() = (frame?.topViews ?: listOf(views.topBar)) + listOf(tides.chipView, navHud.view)

    /** More boxes under those (the sea conditions values) for the compass to keep below. */
    var extraTopViews: List<View> = emptyList()

    /**
     * MapLibre's compass (it shows when the chart is turned, and taps back to
     * north) sits at the top right by default, under the top bar where it
     * can't be seen or tapped. Keep it just below the lowest of the top bar,
     * the tide chip and the navigation display.
     */
    fun placeCompass() {
        val map = mapHolder.map ?: return
        val frame = frame
        val end = activity.dp(12) + (frame?.endInset() ?: 0)
        val top = if (frame != null) {
            // Only what shares the compass's corner of the screen pushes it down.
            val right = views.mapView.width - end
            frame.below(right - activity.dp(COMPASS_DP), right, topViews + extraTopViews, activity.dp(8))
        } else {
            ((topViews + extraTopViews).filter { it.visibility == View.VISIBLE }.maxOfOrNull { it.bottom } ?: 0) + activity.dp(8)
        }
        if (top == compassTop && end == compassEnd) return
        compassTop = top
        compassEnd = end
        map.uiSettings.compassGravity = Gravity.TOP or Gravity.END
        map.uiSettings.setCompassMargins(0, top, end, 0)
    }

    fun bind() {
        val root = views.mapView.parent as ViewGroup
        root.addView(navHud.view, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP
            marginStart = activity.dp(8)
            marginEnd = activity.dp(8)
        })
        (activity.window.decorView as ViewGroup).addView(
            nightFilter,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        applyNightFilter()
        tides.bind(root, views.topBar)
        root.addView(statusChips, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.START
            marginStart = activity.dp(10)
        })
        anchor.bind(statusChips)
        tracks.bind(statusChips)
        measure.bind()
        // The navigation display and the chips sit just below the top bar, whatever height the status bar gives it;
        // with the phone on its side, beside the rail and under the status bar (or the coordinates label).
        val frame = frame
        val placeTop = {
            val navTop = (frame?.below(navHud.view) ?: views.topBar.bottom) + activity.dp(6)
            val chipsTop = frame?.below(statusChips) ?: views.topBar.bottom
            (navHud.view.layoutParams as ViewGroup.MarginLayoutParams).let { if (it.topMargin != navTop) { it.topMargin = navTop; navHud.view.requestLayout() } }
            (statusChips.layoutParams as ViewGroup.MarginLayoutParams).let { if (it.topMargin != chipsTop) { it.topMargin = chipsTop; statusChips.requestLayout() } }
        }
        views.topBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeTop() }
        frame?.onChange(placeTop)
        frame?.clearSides(navHud.view, activity.dp(8), activity.dp(8))
        frame?.clearSides(statusChips, activity.dp(10), 0)
        // After every layout, not only when the screen's size changes: switching the rail's side or the
        // sideways layout in Settings moves the compass's corner and the views above it without a rotation.
        root.viewTreeObserver.addOnGlobalLayoutListener { placeCompass() }

        views.btnRouteUndo.setOnClickListener { routes.undo(); refreshRoute() }
        views.btnRouteClear.setOnClickListener { routes.clear(); refreshRoute() }
        views.btnRouteGpx.setOnClickListener { callbacks.shareGpx(routes.routePoints, routes.savedName ?: "Route") }
        views.btnRouteSave.setOnClickListener { saveCurrentRoute() }
        views.btnRouteLibrary.setOnClickListener { showRoutes() }
        views.btnRouteLegs.setOnClickListener { showLegs() }
        views.btnRouteReverse.setOnClickListener {
            if (routes.routePoints.size < 2) return@setOnClickListener
            routes.reverse()
            refreshRoute()
            callbacks.toast("Route reversed")
        }
        views.btnRouteGo.setOnClickListener { startNavigation(routes.routePoints, routes.savedName) }

        views.btnSpeedSourceGps.setOnClickListener { updateSettings(settings.copy(speedSource = PlanSpeedSource.GPS)) }
        views.btnSpeedSourceCustom.setOnClickListener { updateSettings(settings.copy(speedSource = PlanSpeedSource.CRUISE)) }
        showCruiseSpeed()
        views.customSpeedInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(value: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(value: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(value: Editable?) {
                if (!views.customSpeedInput.hasFocus()) return
                val shown = value?.toString()?.replace(',', '.')?.toDoubleOrNull() ?: return
                if (shown <= 0 || !shown.isFinite()) return
                val knots = shown / settings.units.speed.perKnot
                if (knots > NavSettings.MAX_CRUISE_KN) return
                settings = settings.copy(cruiseSpeedKn = knots)
                navRepository.save(settings)
                navigation.settingsChanged()
                showRouteSummary()
            }
        })
        updateSpeedButtons()

        navigation.pendingResume()?.let { (name, resume) ->
            panels.confirm(
                title = "Resume navigation?",
                message = "You were navigating $name.",
                confirmLabel = "Resume",
                destructive = false
            ) {
                resume()
                callbacks.startGpsFollow()
                tides.refreshChip()
                showRouteSummary()
            }
        }
    }

    fun onResume() {
        tides.onResume()
        anchor.onResume()
        tracks.onResume()
    }

    fun onPause() {
        tides.onPause()
        anchor.onPause()
        tracks.onPause()
    }

    fun onDestroy() {
        tides.onDestroy()
        anchor.release()
        tracks.release()
        navigation.release()
    }

    // Map / GPS hooks -----------------------------------------------------------

    fun onLocation(location: Location) {
        routes.updateGpsSpeedKnots(if (location.hasSpeed()) location.speed * MS_TO_KNOTS else null)
        navigation.onLocation(location)
        if (!routes.routePoints.isEmpty()) showRouteSummary()
        // A GPS planning speed changes the measured line's time and fuel.
        if (settings.speedSource == PlanSpeedSource.GPS && measure.points.size >= 2) measure.show()
        tides.onLocation(location)
        anchor.onLocation(location)
        tracks.onLocation(location)
    }

    fun onStyleInstalled() {
        routes.refresh()
        navigation.refreshMap()
        anchor.refreshMap()
        tracks.refreshMap()
        showRouteSummary()
        measure.refreshMap()
        // The map centre is known from here on, so tides can be fetched for it.
        tides.onMapReady()
    }

    fun onLayersChanged() {
        scheduleRouteDepthCheck()
        measure.layersChanged()
    }

    /** Point added from a map tap (at the crosshair) or a tapped waypoint. */
    fun lastRoutePoint(): RoutePoint? = routes.routePoints.lastOrNull()

    fun addRoutePoint(lat: Double, lng: Double, name: String? = null) {
        routes.add(lat, lng, name)
        refreshRoute()
    }

    fun refreshRoute() {
        routes.refresh()
        // Drop the old route's depth note first, so a cleared or changed route
        // never shows it; the new one follows once it is worked out.
        scheduleRouteDepthCheck()
        showRouteSummary()
    }

    fun showRouteSummary() {
        // While navigating the display at the top has it all; keep the chart clear
        // unless the route is being edited.
        if (navigation.isNavigating && !callbacks.routeToolActive()) {
            hud.showRouteSummary(null)
            return
        }
        val summary = routes.summary(callbacks.routeToolActive())
        val note = routeDepthNote
        hud.showRouteSummary(if (summary != null && note != null) "$summary\n$note" else summary)
    }

    /**
     * The crosshair depth readout: the survey depth as charted, in the chosen
     * unit. No tide is added; the tide chip shows the tide now.
     */
    fun formatDepth(surveyMetres: Double): String {
        return DepthWords.of(surveyMetres, NavFormat(settings.units))
    }

    // Navigation -------------------------------------------------------------------

    /** [quiet] skips the guidance reminder (man overboard has its own message). */
    fun startNavigation(points: List<RoutePoint>, name: String?, quiet: Boolean = false) {
        if (points.isEmpty()) {
            callbacks.toast("Plan or load a route first")
            return
        }
        if (!quiet) callbacks.toast("Guidance only: keep a lookout and check official charts.")
        callbacks.onNavigationStarted()
        navigation.start(points, name)
        navHud.setMuted(false)
        callbacks.startGpsFollow()
        tides.refreshChip()
        anchor.navigationChanged()
        tracks.navigationChanged()
        chipRefreshers.forEach { it() }
        showRouteSummary()
    }

    private fun confirmStop() {
        panels.confirm("Stop navigating?", null, confirmLabel = "Stop") {
            navigation.stop()
            tides.refreshChip()
            anchor.navigationChanged()
            tracks.navigationChanged()
            chipRefreshers.forEach { it() }
            showRouteSummary()
        }
    }

    // Dialogs ------------------------------------------------------------------------

    fun showNavSettings() {
        NavSettingsDialog(activity, panels).show(settings) { updated -> updateSettings(updated) }
    }

    fun showRoutes() {
        routeDialogs.showLibrary(library, settings, object : RouteDialogs.LibraryActions {
            override fun load(route: SavedRoute) {
                routes.load(route)
                refreshRoute()
                fitRoute(route.points)
            }

            override fun navigate(route: SavedRoute) {
                routes.load(route)
                refreshRoute()
                startNavigation(route.points, route.name)
            }

            override fun exportGpx(route: SavedRoute) = callbacks.shareGpx(route.points, route.name)
            override fun importGpx() = callbacks.launchGpxImport()
            override fun deleted(route: SavedRoute) {
                routes.forgetSaved(route.id)
                showRouteSummary()
            }

            override fun saveCurrent(): Unit? {
                if (routes.routePoints.size < 2) {
                    callbacks.toast("Plan a route with at least two points first")
                    return null
                }
                saveCurrentRoute()
                return Unit
            }
        })
    }

    fun saveCurrentRoute() {
        val points = routes.routePoints
        if (points.size < 2) {
            callbacks.toast("Add at least two points first")
            return
        }
        val existing = routes.savedId?.let { library.byId(it) }
        val suggested = existing?.name ?: library.freeName("Route ${library.all.size + 1}")
        routeDialogs.promptName(if (existing != null) "Save route" else "Save new route", suggested, library, existing?.id) { name ->
            val saved = library.save(existing?.id, name, points)
            routes.markSaved(saved)
            showRouteSummary()
            callbacks.toast("Saved $name")
        }
    }

    fun showLegs() {
        val points = routes.routePoints
        if (points.size < 2) {
            callbacks.toast("Add at least two points first")
            return
        }
        val (speed, _) = routes.planSpeed()
        val plan = RoutePlan(points, speed, settings.fuelBurnLph)
        val sampler = callbacks.depthSampler()
        scope.launch {
            val depths = withContext(Dispatchers.Default) {
                plan.legs.map { leg -> RouteDepthCheck.compute(listOf(leg.from, leg.to)) { lat, lng -> runCatching { sampler(lat, lng) }.getOrNull() } }
            }
            val anySurvey = depths.any { it != null }
            val departure = System.currentTimeMillis()
            routeDialogs.showLegs(
                title = routes.savedName ?: "Route legs",
                plan = plan,
                speedKn = speed,
                settings = settings,
                variation = ::variation,
                departureMillis = departure,
                legDepths = if (anySurvey) depths else null,
                tideM = tideOverRoute(tides.tideNow(), points, tides::coversPoint),
                tideWindow = tideWindow(plan, depths, speed, departure),
                onProfile = { line, title -> profiles.show(line, title) }
            )
        }
    }

    /**
     * The route's tide window: over its shallowest charted point, when the tide gives
     * the boat's draft + margin, from now to the end of tomorrow. Null with no charted depths.
     */
    private suspend fun tideWindow(plan: RoutePlan, depths: List<RouteDepthCheck?>, speedKn: Double, departure: Long): RouteTideWindow? {
        val index = depths.indices.filter { depths[it] != null }.maxByOrNull { depths[it]!!.shallowestMetres } ?: return null
        val worst = depths[index]!!
        val leg = plan.legs[index]
        val chartDepth = -worst.shallowestMetres
        // To the end of tomorrow in the zone times are shown in, as the bar and its list are.
        val zone = au.opendepth.app.util.DisplayTime.zoneId
        val until = java.time.Instant.ofEpochMilli(departure).atZone(zone).toLocalDate().plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
        val routeTides = tides.routeTides(worst.latitude, worst.longitude)
        val result = (routeTides as? RouteTides.Known)?.let { known ->
            withContext(Dispatchers.Default) { TideWindow.compute(chartDepth, settings.minimumDepthM, departure, until, tideAt = known.aboveDatum) }
        }
        val arrival = arrivalAt(leg, worst, speedKn, departure)
        // Leaving now, every leg's shallowest point at its own time, with the tides that hold there.
        val passage = if (speedKn <= 0) null else {
            val points = plan.legs.indices.mapNotNull { i ->
                val d = depths[i] ?: return@mapNotNull null
                val at = arrivalAt(plan.legs[i], d, speedKn, departure) ?: return@mapNotNull null
                val tide = if (i == index) routeTides else tides.routeTides(d.latitude, d.longitude)
                TideWindow.PassPoint(plan.legs[i].number, -d.shallowestMetres, at, (tide as? RouteTides.Known)?.aboveDatum)
            }
            TideWindow.passage(points, settings.minimumDepthM)
        }
        val totalNm = plan.legs.sumOf { it.distanceNm }
        val covered = if (totalNm <= 0) 0.0 else plan.legs.indices.sumOf { (depths[it]?.coveredFraction ?: 0.0) * plan.legs[it].distanceNm } / totalNm
        return RouteTideWindow(routeTides, result, leg.number, chartDepth, covered, arrival, passage, departure, until)
    }

    /** Leaving at [departure], about when the boat reaches [point] on [leg]; null without a speed. */
    private fun arrivalAt(leg: PlanLeg, point: RouteDepthCheck, speedKn: Double, departure: Long): Long? {
        if (speedKn <= 0) return null
        return leg.cumulativeHours?.let { total ->
            val alongNm = NavGeo.distanceM(leg.from.lat, leg.from.lng, point.latitude, point.longitude) / NavFormat.METRES_PER_NM
            departure + ((total - (leg.hours ?: 0.0) + alongNm / speedKn) * RoutePlan.HOUR_MS).toLong()
        }
    }

    fun showTides() = tides.show()

    /** The zone times are shown in changed: the tide chip and screen, the navigation display and the route's times follow. */
    fun timeZoneChanged() {
        navigation.settingsChanged()
        tides.timeZoneChanged()
        showRouteSummary()
    }

    fun showAnchor() = anchor.show()

    fun showTracks() = tracks.show()

    // GPX import ---------------------------------------------------------------------

    fun importGpx(uri: Uri) {
        scope.launch {
            val result = runCatching {
                withContext(Dispatchers.IO) {
                    // GPX, KML or KMZ: told apart by what's inside.
                    activity.contentResolver.openInputStream(uri)?.use { au.opendepth.app.storage.KmlImporter.parseAny(it.readBytes()) }
                        ?: throw java.io.IOException("Couldn't open the file")
                }
            }.getOrElse { error ->
                DiagnosticLog.logError(TAG, "GPX import failed", error)
                callbacks.alert(error.message ?: "Couldn't read that file")
                return@launch
            }
            var added = 0
            // Names checked against a set, not by reading the whole list for every name tried:
            // thousands of marks with the same name (or none) froze the app.
            val names = WaypointNames(waypointStore.all.map { it.name })
            result.waypoints.forEach { w ->
                val base = w.name?.takeIf { it.isNotBlank() } ?: names.nextDefaultName()
                val name = names.unique(base)
                waypointStore.add(name = name, lat = w.lat, lng = w.lng, color = Waypoint.DEFAULT_COLOR, description = w.description, group = w.group)
                added++
            }
            if (added > 0) callbacks.waypointsChanged()
            val savedRoutes = result.routes.map { r -> library.save(null, library.freeName(r.name ?: "Imported route"), r.points) }
            val savedTracks = withContext(Dispatchers.IO) { tracks.import(result.tracks.map { it.name to it.points }) }
            val message = buildString {
                fun count(n: Int, what: String) = "$n $what${if (n == 1) "" else "s"}"
                append("Imported ${count(added, "waypoint")}")
                append(if (savedTracks > 0) ", ${count(savedRoutes.size, "route")} and ${count(savedTracks, "track")}." else " and ${count(savedRoutes.size, "route")}.")
                if (result.skipped > 0) append(" ${count(result.skipped, "point")} left out: no usable position.")
                if (savedRoutes.isNotEmpty()) append(" Routes are in Saved routes.")
                if (savedTracks > 0) append(" Tracks are in Settings → Boat and navigation → Tracks.")
            }
            callbacks.alert(message)
            // Shown straight away, unless that would throw away an unsaved route being planned.
            val unsavedWork = routes.routePoints.isNotEmpty() && routes.savedId == null
            if (savedRoutes.size == 1 && !unsavedWork) {
                routes.load(savedRoutes.first())
                refreshRoute()
                fitRoute(savedRoutes.first().points)
            }
        }
    }

    // Helpers ------------------------------------------------------------------------

    private fun applyNightFilter() {
        nightFilter.visibility = if (settings.nightFilter) View.VISIBLE else View.GONE
    }

    /** The course to turn the chart to (course-up), or null to leave it. */
    fun chartBearing(location: Location): Float? =
        if (settings.courseUp && location.hasBearing() && location.hasSpeed() && location.speed > COURSE_UP_MIN_SPEED_MS) location.bearing else null

    private fun updateSettings(updated: NavSettings) {
        val wasCourseUp = settings.courseUp
        settings = updated
        applyNightFilter()
        if (wasCourseUp && !updated.courseUp) callbacks.northUp()
        navRepository.save(updated)
        navigation.settingsChanged()
        showCruiseSpeed()
        updateSpeedButtons()
        refreshRoute()
        measure.show()
        tides.refreshChip()
        callbacks.depthReadoutChanged()
        callbacks.unitsChanged()
    }

    private fun showCruiseSpeed() {
        if (views.customSpeedInput.hasFocus()) return
        views.customSpeedInput.setText(String.format(Locale.US, "%.1f", settings.cruiseSpeedKn * settings.units.speed.perKnot))
        views.customSpeedInput.hint = settings.units.speed.label
    }

    private fun updateSpeedButtons() {
        val gpsSelected = settings.speedSource == PlanSpeedSource.GPS
        views.btnSpeedSourceGps.setBackgroundResource(if (gpsSelected) R.drawable.bg_primary_button else R.drawable.bg_secondary_button)
        views.btnSpeedSourceGps.setTextColor(ContextCompat.getColor(activity, if (gpsSelected) R.color.navy else R.color.text_muted))
        views.btnSpeedSourceCustom.setBackgroundResource(if (gpsSelected) R.drawable.bg_secondary_button else R.drawable.bg_primary_button)
        views.btnSpeedSourceCustom.setTextColor(ContextCompat.getColor(activity, if (gpsSelected) R.color.text_muted else R.color.navy))
    }

    /**
     * Samples the depth layers along the route off the main thread and adds
     * the least depth (with the tide) to the route card, flagged when it is
     * less than the boat's draft + safety margin.
     */
    private fun scheduleRouteDepthCheck() {
        routeDepthJob?.cancel()
        routeDepthNote = null
        val points = routes.routePoints
        if (points.size < 2) return
        val sampler = callbacks.depthSampler()
        routeDepthJob = scope.launch {
            delay(ROUTE_DEPTH_DEBOUNCE_MS)
            val check = withContext(Dispatchers.Default) {
                RouteDepthCheck.compute(points) { lat, lng -> runCatching { sampler(lat, lng) }.getOrNull() }
            }
            routeDepthNote = check?.cardNote(tideOverRoute(tides.tideNow(), points, tides::coversPoint), settings.minimumDepthM, NavFormat(settings.units))
            showRouteSummary()
        }
    }

    private fun fitRoute(points: List<RoutePoint>) {
        if (points.isEmpty()) return
        val map = mapHolder.map ?: return
        val builder = org.maplibre.android.geometry.LatLngBounds.Builder()
        points.forEach { builder.include(org.maplibre.android.geometry.LatLng(it.lat, it.lng)) }
        runCatching {
            map.animateCamera(org.maplibre.android.camera.CameraUpdateFactory.newLatLngBounds(builder.build(), activity.dp(60)))
        }
    }

    /** Magnetic variation (declination), east-positive degrees, from Android's world magnetic model. */
    fun variation(lat: Double, lng: Double): Double =
        GeomagneticField(lat.toFloat(), lng.toFloat(), 0f, System.currentTimeMillis()).declination.toDouble()

    private companion object {
        const val TAG = "NavigationFeature"
        const val MS_TO_KNOTS = 1.943844
        const val ROUTE_DEPTH_DEBOUNCE_MS = 400L
        const val COURSE_UP_MIN_SPEED_MS = 0.5f
        /** Dark red at about 45% opacity: dims and reddens without hiding the chart. */
        const val NIGHT_FILTER_COLOUR = 0x73400000
        /** About the width of MapLibre's compass, for what shares its corner. */
        const val COMPASS_DP = 48
    }
}

/**
 * The tide to add to depths along a route of [points]: the tide now ([tideNow]), but only when
 * every point is within the tide spot's reach ([covers], as TideFeature.tideNear checks one
 * place); the legs between them are then within it too. Only the first point used to be
 * checked, so a shoal far up the route, beyond the reach, got the start's tide added, which
 * could hide the under-your-minimum-depth warning. Past the reach the tide never adds water,
 * but a tide below the depths' datum (a low on mean-sea-level depths) is still taken off, so
 * the least depth errs shallow, never deep. Pure, unit-tested.
 */
internal fun tideOverRoute(tideNow: Double?, points: List<RoutePoint>, covers: (lat: Double, lng: Double) -> Boolean): Double? {
    if (tideNow == null || points.isEmpty()) return null
    if (points.all { covers(it.lat, it.lng) }) return tideNow
    return tideNow.takeIf { it < 0.0 }
}
