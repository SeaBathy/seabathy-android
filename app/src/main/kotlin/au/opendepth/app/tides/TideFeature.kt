package au.opendepth.app.tides

import android.content.SharedPreferences
import android.graphics.Typeface
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.coordinatorlayout.widget.CoordinatorLayout
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.nav.RouteTides
import au.opendepth.app.ui.AppTheme
import au.opendepth.app.ui.PanelDialogs
import au.opendepth.app.ui.applyPrimaryStyle
import au.opendepth.app.ui.applySecondaryStyle
import au.opendepth.app.ui.dp
import au.opendepth.app.ui.roundedBackground
import au.opendepth.app.util.DisplayTime
import com.google.gson.Gson
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Tides: where they are for (follow the boat, or a saved place picked on
 * the map or found by name), downloading and caching them, the chip on the
 * chart, and the tide screens. Depth readouts ask [tideNow].
 */
class TideFeature(
    private val activity: AppCompatActivity,
    private val panels: PanelDialogs,
    private val scope: CoroutineScope,
    preferences: SharedPreferences,
    gson: Gson,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        /** For picking a spot on the map. */
        fun mapCentre(): Pair<Double, Double>?
        /** The newest position the phone remembers, before this app's GPS has a fix. */
        fun lastKnownPosition(): Pair<Double, Double>?
        /** Turns GPS on (asking for permission if needed). */
        fun startGps()
        fun isNavigating(): Boolean
        /** The units chosen in Settings. */
        fun units(): NavUnits
        /** Tide heights changed: depth readouts that include the tide should update. */
        fun tidesChanged()
        fun closePanels()
        fun toast(message: String)
        /** What [credits] gives changed: the chart's credit line should be redrawn. */
        fun creditsChanged() {}
    }

    private val repository = TideSettingsRepository(preferences)
    var settings: TideSettings = repository.load()
        private set
    private val places = TidePlaceStore(preferences, gson)
    private val store = TideStore(activity)
    private val dialog = TideDialog(activity, panels) { callbacks.units() }
    private val palette = AppTheme.palette

    private var lastFix: Pair<Double, Double>? = null
    private var refreshJob: Job? = null
    private var lowestJob: Job? = null
    /** A failed chart datum download waits longer each time it fails again ([TideRetry]). */
    private val lowestRetry = TideRetry()
    private var saveJob: Job? = null
    /** True while long-range tides download; the job itself is still "active" when it redraws the screen. */
    private var saving = false
    private var lastError: String? = null
    /** The same for the forecast's downloads. */
    private val modelRetry = TideRetry()
    /**
     * Set once the saved tides are read at startup. Until then nothing is downloaded: with
     * none read yet, every start would fetch the forecast again however new the saved one is.
     */
    private var loaded = false
    /** Official Queensland predictions: checking or downloading them, and the last failure. */
    private var officialJob: Job? = null
    private var fetchingOfficial = false
    private var officialFailedAt = 0L
    private var officialError: String? = null
    /** Working out a tide gauge's tides, and when that last failed. */
    private var gaugeJob: Job? = null
    private var gaugeFailedAt = 0L
    /** "Follow me" was chosen before a GPS fix arrived: fetch on the first one. */
    private var waitingForFix = false

    private val ticker = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refreshChip()
            ticker.postDelayed(this, TICK_MS)
        }
    }

    private val chip = TextView(activity).apply {
        textSize = 12f
        setTextColor(palette.primaryText)
        background = activity.roundedBackground(0xE6111827.toInt(), palette.border, 16)
        setPadding(activity.dp(10), activity.dp(6), activity.dp(10), activity.dp(6))
        elevation = activity.dp(4).toFloat()
        maxLines = 1
        visibility = View.GONE
        contentDescription = "Tide — open the tide screen"
        setOnClickListener { show() }
    }

    /** The tide chip under the top bar, for laying out what sits below it. */
    val chipView: View get() = chip

    /** Shown while picking a tide spot on the map. */
    private val pickBanner = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        background = activity.roundedBackground(0xF0111827.toInt(), palette.accent, 14, strokeWidthDp = 2)
        setPadding(activity.dp(14), activity.dp(10), activity.dp(14), activity.dp(10))
        elevation = activity.dp(6).toFloat()
        visibility = View.GONE
        isClickable = true
        addView(TextView(activity).apply {
            text = "Pick a tide spot"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.primaryText)
        })
        addView(TextView(activity).apply {
            text = "Put the centre dot on the water, then save."
            textSize = 13f
            setTextColor(palette.secondaryText)
        })
        val row = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Button(activity).apply {
            text = "Cancel"
            isAllCaps = false
            applySecondaryStyle(palette)
            setOnClickListener { endMapPick() }
        }, LinearLayout.LayoutParams(0, activity.dp(46), 1f))
        row.addView(Button(activity).apply {
            text = "Save this spot"
            isAllCaps = false
            applyPrimaryStyle(palette)
            setOnClickListener { saveMapPick() }
        }, LinearLayout.LayoutParams(0, activity.dp(46), 1f).apply { marginStart = activity.dp(8) })
        addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(8)
        })
    }

    private val key: String get() = settings.placeId ?: TideStore.FOLLOW_KEY
    private val place: TidePlace? get() = places.byId(settings.placeId)
    private val forecast: TideForecast? get() = store.forecast(key)

    // Setup and lifecycle -----------------------------------------------------------

    fun bind(root: ViewGroup, topBar: View) {
        // A saved place that was deleted elsewhere falls back to following.
        if (settings.placeId != null && place == null) update(settings.copy(placeId = null))
        root.addView(chip, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.END
            marginEnd = activity.dp(10)
        })
        root.addView(pickBanner, CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.TOP
            marginStart = activity.dp(8)
            marginEnd = activity.dp(8)
        })
        // Just under the top bar; with the phone on its side, under the status bar beside the rail.
        val frame = au.opendepth.app.ui.ChartFrame.of(root)
        val place = {
            for (view in listOf(chip, pickBanner)) {
                val below = (frame?.below(view) ?: topBar.bottom) + activity.dp(6)
                val params = view.layoutParams as ViewGroup.MarginLayoutParams
                if (params.topMargin != below) {
                    params.topMargin = below
                    view.requestLayout()
                }
            }
        }
        topBar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
        frame?.onChange(place)
        frame?.clearSides(chip, 0, activity.dp(10))
        frame?.clearSides(pickBanner, activity.dp(8), activity.dp(8))
        scope.launch {
            try {
                loadTides()
            } finally {
                loaded = true
            }
            refreshChip()
            refreshIfNeeded()
        }
    }

    /**
     * Reads the saved tides for where they're wanted: the model's, the official ones if a
     * station is near, and works out a tide gauge's if one is near (or was, out past its
     * reach: [GaugeForecasts.choose]). With a manual height too, so its chart datum is the
     * same as before a restart.
     */
    private suspend fun loadTides() {
        store.load(key)
        val (lat, lng) = position() ?: return
        if (settings.mode != TideMode.OFF) {
            store.useOfficial(key, lat, lng)
            runCatching { store.useGauge(key, lat, lng) }
                .onFailure { DiagnosticLog.log(TAG, "gauge tides failed: ${it.javaClass.simpleName}: ${it.message}") }
        }
    }

    fun onResume() {
        ticker.removeCallbacks(tick)
        ticker.post(tick)
        refreshIfNeeded()
    }

    fun onPause() = ticker.removeCallbacks(tick)

    fun onDestroy() = ticker.removeCallbacks(tick)

    fun onLocation(location: Location) {
        lastFix = location.latitude to location.longitude
        // The first fix replaces tides fetched for the phone's last known position
        // if the boat is somewhere else now (needsRefresh checks the distance).
        waitingForFix = false
        refreshIfNeeded()
    }

    /** Startup: fetches tides if the saved ones don't cover where they're wanted. */
    fun onMapReady() = refreshIfNeeded()

    /** Tide above the survey datum now, when tides are applied to depths. */
    fun tideNow(): Double? =
        if (!settings.correctDepths) null else settings.heightAboveDatum(forecast, System.currentTimeMillis())

    /**
     * The tide to add at [lat]/[lng]: as [tideNow], but only near where the
     * tides are for. A saved place hundreds of km away has another place's
     * tides, and adding them would make the depth wrong. A typed-in tide
     * (manual) has no place, so it is taken to be for here, but on a
     * mean-sea-level survey only with chart datum for here ([manualTideAppliesAt]).
     */
    fun tideNear(lat: Double, lng: Double): Double? = tideNow()?.takeIf { coversPoint(lat, lng) }

    /**
     * True when the tide spot's tides are added to depths at [lat]/[lng]: within
     * [TIDE_REACH_M] of it, official predictions included ([addsTideAt]). Until 1.4.4
     * official ones stopped at their station's own reach (15 km), and past it depths
     * got no tide at all.
     */
    fun coversPoint(lat: Double, lng: Double): Boolean {
        if (settings.mode == TideMode.MANUAL) return settings.manualTideAppliesAt(forecast, lat, lng)
        if (settings.mode != TideMode.MODEL) return true
        val f = forecast ?: return false
        return f.addsTideAt(lat, lng)
    }

    /**
     * The saved tides still running, at each saved place and the boat's (the offline test
     * outlines them). Reads the saved files, off the main thread.
     */
    suspend fun savedTideSpots(now: Long = System.currentTimeMillis()): List<au.opendepth.app.map.SavedAreasOutline.TideSpot> {
        val named = places.all.map { it.id to it.name } + (TideStore.FOLLOW_KEY to "Saved tides")
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            named.mapNotNull { (key, name) ->
                store.savedSpot(key)?.takeIf { it.third > now }
                    ?.let { (lat, lng, until) -> au.opendepth.app.map.SavedAreasOutline.TideSpot(name, lat, lng, until) }
            }
        }
    }

    /**
     * True when a manual tide is set to correct depths but isn't added where the boat is: the
     * survey is from mean sea level and chart datum isn't known for here (typed in Settings).
     */
    private fun manualTideNotAdded(): Boolean {
        val s = settings
        if (s.mode != TideMode.MANUAL || !s.correctDepths) return false
        val (lat, lng) = lastFix ?: callbacks.lastKnownPosition()
            ?: return s.heightAboveDatum(forecast, System.currentTimeMillis()) == null
        return !s.manualTideAppliesAt(forecast, lat, lng)
    }

    /** The tide now as a tide table gives it (above chart datum), for showing. */
    fun tideShown(): Double? = settings.shownHeight(forecast, System.currentTimeMillis())

    // Screens ---------------------------------------------------------------------------

    /** The tide screen; the first time, it asks where the tides should be for. */
    fun show() {
        if (!settings.locationChosen) {
            showLocationPicker()
            return
        }
        showMain(resetDay = true)
    }

    private fun showMain(resetDay: Boolean = false) {
        dialog.showMain(
            TideView(
                settings = settings,
                placeName = place?.name,
                forecast = forecast,
                loading = refreshJob?.isActive == true || fetchingOfficial || gaugeJob?.isActive == true,
                saving = saving,
                error = lastError,
                savedUntilMillis = store.savedUntil(key),
                noFix = place == null && lastFix == null,
                noPosition = place == null && position() == null,
                officialStation = position()?.let { (lat, lng) -> store.officialStationAt(lat, lng)?.name }
                    ?.takeIf { settings.mode == TideMode.MODEL },
                officialError = officialError,
                manualNotAdded = manualTideNotAdded()
            ),
            object : TideDialog.MainActions {
                override fun changeLocation() = showLocationPicker()
                override fun refresh() = manualRefresh()
                override fun setChartDays(days: Int) = update(settings.copy(chartDays = days))
                override fun saveOffline(period: SavePeriod) = this@TideFeature.saveOffline(period)
                override fun deleteSaved() {
                    store.deleteSaved(key)
                    lastError = null
                    refreshChip()
                    callbacks.tidesChanged()
                    showMain()
                }

                override fun saveHereAsPlace() {
                    val (lat, lng) = position() ?: return callbacks.toast("No position yet")
                    nameAndSave(lat, lng)
                }
                override fun settings() {
                    dialog.closeMain()
                    val officialName = forecast?.station?.name?.takeIf { settings.mode == TideMode.MODEL }
                    val gaugeName = forecast?.gauge?.name?.takeIf { settings.mode == TideMode.MODEL }
                    dialog.showSettings(settings, forecast?.lowestTideM?.let { -it }, officialName, gaugeName) { updated ->
                        val modeChanged = updated.mode != settings.mode
                        update(updated)
                        callbacks.tidesChanged()
                        if (modeChanged && updated.mode == TideMode.MODEL) refreshIfNeeded()
                        // A manual height takes its chart datum from the tides here, as after a restart.
                        if (modeChanged && updated.mode == TideMode.MANUAL) scope.launch {
                            loadTides()
                            callbacks.tidesChanged()
                            if (dialog.isShowing) showMain()
                        }
                        showMain()
                    }
                }
            },
            resetDay
        )
    }

    private fun showLocationPicker() {
        dialog.closeMain()
        val savedUntil = { p: TidePlace -> listOfNotNull(store.savedUntil(p.id), store.officialSavedUntil(p.lat, p.lng)).maxOrNull() }
        // A tide gauge's tides are used where no official ones are saved.
        val gaugeName = { p: TidePlace -> store.gaugeAt(p.lat, p.lng)?.name?.takeIf { store.officialSavedUntil(p.lat, p.lng) == null } }
        dialog.showLocationPicker(places.all, settings.placeId, savedUntil, gaugeName, object : TideDialog.LocationActions {
            override fun followMe() {
                select(null)
                if (lastFix == null) {
                    waitingForFix = true
                    callbacks.startGps()
                    callbacks.toast("Finding your position…")
                    // Until GPS answers, the phone's last known position is used.
                }
            }

            override fun choose(place: TidePlace) = select(place.id)
            override fun pickOnMap() = startMapPick()
            override fun search() = showSearch()
            override fun delete(place: TidePlace) {
                places.delete(place.id)
                store.forget(place.id)
                if (settings.placeId == place.id) select(null) else showLocationPicker()
            }
        })
    }

    private fun showSearch() {
        dialog.showSearch(
            search = { query, done ->
                scope.launch {
                    runCatching { store.search(query) }
                        .onSuccess { done(it, null) }
                        .onFailure { done(null, it.message ?: "Search failed") }
                }
            },
            onChosen = { result ->
                val saved = places.add(result.name, result.lat, result.lng)
                select(saved.id)
            }
        )
    }

    private fun startMapPick() {
        callbacks.closePanels()
        pickBanner.visibility = View.VISIBLE
        chip.visibility = View.GONE
    }

    private fun endMapPick() {
        pickBanner.visibility = View.GONE
        refreshChip()
    }

    private fun saveMapPick() {
        val centre = callbacks.mapCentre() ?: run {
            callbacks.toast("The map isn't ready yet")
            return
        }
        endMapPick()
        nameAndSave(centre.first, centre.second)
    }

    /**
     * Suggests a name from the nearest town, bay, reef or island in the built-in list (offline;
     * its position when nothing is near), lets the user change it, saves and selects the place,
     * then runs [then]. No online lookup: OpenStreetMap's Nominatim asks apps to be able to stop
     * using it at any time without an update, which this app can't do.
     */
    private fun nameAndSave(lat: Double, lng: Double, then: (() -> Unit)? = null) {
        scope.launch {
            val nearby = store.nearbyName(lat, lng)
            val suggested = nearby ?: String.format(Locale.US, "Spot %.3f, %.3f", lat, lng)
            dialog.promptName(suggested, fromPlaceList = nearby != null) { name ->
                val saved = places.add(name, lat, lng)
                select(saved.id)
                then?.invoke()
            }
        }
    }

    /**
     * Downloads a year of tides for the place and keeps [period] of
     * predictions offline. Following the boat, the spot is saved as a place first.
     */
    private fun saveOffline(period: SavePeriod) {
        val target = place ?: run {
            val (lat, lng) = position() ?: return callbacks.toast("No position yet — turn on GPS")
            nameAndSave(lat, lng) { saveOffline(period) }
            return
        }
        if (saving) return
        saving = true
        saveJob = scope.launch {
            try {
                showMain()
                runCatching { store.saveOffline(target.id, target.lat, target.lng, period) }
                    .onSuccess {
                        lastError = null
                        val until = it.savedUntilMillis?.let { ms -> DisplayTime.format("d MMM yyyy", ms) }
                        callbacks.toast("Tides saved offline until $until")
                    }
                    .onFailure { lastError = it.message ?: "Couldn't save tides" }
            } finally {
                // However it ends, saving can be asked for again.
                saving = false
            }
            refreshChip()
            callbacks.tidesChanged()
            if (key == target.id) showMain()
        }
    }

    /** Switches tides to [placeId] (null = follow me) and shows them. */
    private fun select(placeId: String?) {
        // Choosing a place means wanting its forecast, whatever the source was before.
        update(settings.copy(placeId = placeId, locationChosen = true, mode = TideMode.MODEL))
        lastError = null
        officialError = null
        // A new choice is tried at once, whatever failed before.
        modelRetry.reset()
        lowestRetry.reset()
        scope.launch {
            loadTides()
            callbacks.tidesChanged()
            refreshChip()
            showMain()
            refreshIfNeeded(force = forecast == null)
        }
    }

    // Downloading -------------------------------------------------------------------------

    /**
     * Where tides are wanted now: the saved place, or the boat. Before a GPS
     * fix, the phone's last known position, then where the saved tides are for.
     */
    private fun position(): Pair<Double, Double>? =
        place?.let { it.lat to it.lng } ?: lastFix ?: callbacks.lastKnownPosition()
            ?: forecast?.let { it.requestLat to it.requestLng }

    private fun refreshIfNeeded(force: Boolean = false) {
        // Startup asks again once the saved tides are read (bind).
        if (!loaded || settings.mode != TideMode.MODEL) return
        val (lat, lng) = position() ?: return
        // A tide gauge near here: its tides are worked out on the phone, under any official ones.
        refreshGaugeIfNeeded(lat, lng)
        val station = store.officialStationAt(lat, lng)
        if (station == null) {
            officialError = null
            // Past every station's reach a tide gauge's tides, or the model's, take over once
            // they're here. Until then (offline, say) the station's predictions stay: the nearest
            // tides there are, so depths aren't left with no tide added. A gauge's the same, past
            // its reach.
            val modelHere = !store.needsRefresh(key, lat, lng)
            if (modelHere || store.gaugeHolds(key, lat, lng)) store.dropOfficial(key)
            if (modelHere && store.gaugeAt(lat, lng) == null) store.dropGauge(key)
            refreshModelIfNeeded(force)
            return
        }
        val chosenHere = store.usesOfficial(key, station, lat, lng)
        // A failed download isn't tried again on every GPS fix.
        val downloadDue = chosenHere && store.officialNeedsDownload(station) && System.currentTimeMillis() - officialFailedAt >= RETRY_MS
        when (OfficialTides.actionOnUpdate(chosenHere, chosenHere && store.hasOfficial(key), downloadDue, force)) {
            // On this station's saved predictions already.
            UpdateAction.NOTHING -> Unit
            // Saved but not for now, or their download failed lately: the model fills in.
            UpdateAction.USE_MODEL -> refreshModelIfNeeded(force = false)
            UpdateAction.REFRESH -> refreshOfficial(station, lat, lng, manual = false, force = force)
        }
    }

    /**
     * The tide model's forecast, downloaded when missing, far away or old. Not where a tide
     * gauge's tides hold: they need nothing downloaded, and the model isn't shown there.
     */
    private fun refreshModelIfNeeded(force: Boolean) {
        val (lat, lng) = position() ?: return
        if (store.gaugeAt(lat, lng) != null) return
        // Don't retry a failing download on every GPS fix.
        if (!force && !modelRetry.due(System.currentTimeMillis(), lat, lng)) return
        // Only the user forces one (choosing a place, the Refresh button), so it counts as theirs.
        if (force || store.needsRefresh(key, lat, lng)) refresh(manual = false, userAsked = force) else ensureLowest()
    }

    /**
     * Refresh button: the official predictions near a Queensland station, a tide gauge's
     * near one (nothing to download), the model elsewhere.
     */
    private fun manualRefresh() {
        val (lat, lng) = position() ?: return refresh(manual = true)
        val station = store.officialStationAt(lat, lng).takeIf { settings.mode == TideMode.MODEL }
        when {
            station != null -> refreshOfficial(station, lat, lng, manual = true, force = true)
            settings.mode == TideMode.MODEL && store.gaugeAt(lat, lng) != null -> {
                refreshGaugeIfNeeded(lat, lng, force = true)
                callbacks.toast("Tide gauge tides are worked out on the phone: nothing to download")
            }
            else -> refresh(manual = true)
        }
    }

    /**
     * Near a built-in tide gauge: points the tides at it, working out its tides on the phone
     * (no download) when it's a new gauge, the spot has moved on, or they're a day old. A
     * failure isn't tried again on every GPS fix, unless [force]d.
     */
    private fun refreshGaugeIfNeeded(lat: Double, lng: Double, force: Boolean = false) {
        if (gaugeJob?.isActive == true) return
        if (!force && (!store.gaugeNeedsUpdate(key, lat, lng) || System.currentTimeMillis() - gaugeFailedAt < RETRY_MS)) return
        val forKey = key
        gaugeJob = scope.launch {
            val before = store.gaugeFor(forKey)?.id
            runCatching { store.useGauge(forKey, lat, lng) }
                .onFailure {
                    gaugeFailedAt = System.currentTimeMillis()
                    DiagnosticLog.log(TAG, "gauge tides failed: ${it.javaClass.simpleName}: ${it.message}")
                }
            if (forKey != key) return@launch
            // Past every station's reach: the gauge's tides replace the station's kept till now.
            if (store.officialStationAt(lat, lng) == null && store.gaugeHolds(forKey, lat, lng)) store.dropOfficial(forKey)
            refreshChip()
            callbacks.tidesChanged()
            if (dialog.isShowing && before != store.gaugeFor(forKey)?.id) showMain()
        }
    }

    /**
     * Near a Maritime Safety Queensland station: its official predictions, downloaded
     * from data.qld.gov.au once a year if they aren't saved. Until they are (no
     * connection the first time), the tide model fills in.
     */
    private fun refreshOfficial(station: MsqStation, lat: Double, lng: Double, manual: Boolean, force: Boolean) {
        if (officialJob?.isActive == true) {
            if (manual) callbacks.toast("The official tides are already being updated")
            return
        }
        val forKey = key
        officialJob = scope.launch {
            val before = store.officialStationFor(forKey)?.id to store.hasOfficial(forKey)
            store.useOfficial(forKey, lat, lng)
            val now = System.currentTimeMillis()
            val wanted = store.officialNeedsDownload(station, ignoreWait = manual)
            var tried = false
            // A failed download isn't tried again on every GPS fix.
            if (wanted && (force || now - officialFailedAt >= RETRY_MS)) {
                tried = true
                fetchingOfficial = true
                if (dialog.isShowing && forecast == null) showMain()
                runCatching { store.downloadOfficial(station) }
                    .onSuccess {
                        officialError = null
                        if (manual) callbacks.toast("Official tides updated")
                    }
                    .onFailure { error ->
                        officialFailedAt = now
                        officialError = error.message ?: "Couldn't download the official tides"
                        if (manual) callbacks.toast(officialError.orEmpty())
                        DiagnosticLog.log(TAG, "official tides failed: ${error.javaClass.simpleName}: ${error.message}")
                    }
                fetchingOfficial = false
            } else if (manual) {
                // Nothing to download: say what is saved, not that a download failed.
                val until = forecast?.takeIf { it.station != null }?.curve?.endMillis
                callbacks.toast(
                    when {
                        until != null -> "Official tides saved to ${DisplayTime.format("d MMM yyyy", until)}"
                        store.hasOfficial(forKey) -> "Official tides saved"
                        store.gaugeFor(forKey) != null -> "The official tides saved here don't cover now: the tide gauge's tides fill in"
                        else -> "The official tides saved here don't cover now: the tide model fills in"
                    }
                )
            }
            if (forKey != key) return@launch
            refreshChip()
            callbacks.tidesChanged()
            // The open tide screen is redrawn only when something it shows changed.
            val changed = tried || before != (store.officialStationFor(forKey)?.id to store.hasOfficial(forKey))
            if (manual || (dialog.isShowing && changed)) showMain()
            if (!store.hasOfficial(forKey)) refreshModelIfNeeded(force)
        }
    }

    /**
     * Works out chart datum (the lowest tide) for where the tides are, once
     * per place, so heights read like a tide table instead of going below zero.
     */
    private fun ensureLowest() {
        if (settings.mode != TideMode.MODEL || lowestJob?.isActive == true) return
        val (lat, lng) = position() ?: return
        if (!store.needsLowest(key, lat, lng)) return
        if (!lowestRetry.due(System.currentTimeMillis(), lat, lng)) return
        val forKey = key
        lowestJob = scope.launch {
            runCatching { store.findLowest(forKey, lat, lng) }
                .onSuccess {
                    lowestRetry.reset()
                    if (forKey != key) return@onSuccess
                    refreshChip()
                    callbacks.tidesChanged()
                    if (dialog.isShowing) showMain()
                }
                .onFailure { error ->
                    lowestRetry.failed(System.currentTimeMillis(), lat, lng)
                    DiagnosticLog.log(TAG, "chart datum failed: ${error.javaClass.simpleName}: ${error.message}")
                }
        }
    }

    /**
     * Downloads the model's forecast. One the user asked for ([userAsked]: the Refresh button,
     * or choosing a place) may use more of the forecast service's limits than an automatic one.
     */
    private fun refresh(manual: Boolean, userAsked: Boolean = manual) {
        if (refreshJob?.isActive == true) return
        val (lat, lng) = position() ?: run {
            if (manual) callbacks.toast("No position yet — turn on GPS")
            return
        }
        val forKey = key
        refreshJob = scope.launch {
            if (dialog.isShowing && forecast == null) showMain()
            var updated = false
            runCatching { store.refresh(forKey, lat, lng, userAsked = userAsked) }
                .onSuccess {
                    updated = true
                    modelRetry.reset()
                    lastError = null
                    // Past every station's (and gauge's) reach: the model's tides replace the ones kept till now.
                    if (store.officialStationAt(lat, lng) == null) store.dropOfficial(forKey)
                    if (store.gaugeAt(lat, lng) == null) store.dropGauge(forKey)
                    if (manual) callbacks.toast("Tides updated")
                }
                .onFailure { error ->
                    modelRetry.failed(System.currentTimeMillis(), lat, lng)
                    lastError = error.message ?: "Couldn't download tides"
                    if (manual) callbacks.toast(lastError.orEmpty())
                    DiagnosticLog.log(TAG, "tide refresh failed: ${error.javaClass.simpleName}: ${error.message}")
                }
            if (forKey != key) return@launch
            refreshChip()
            callbacks.tidesChanged()
            if (dialog.isShowing || manual) showMain()
            // Not after a failure: a year of tides for the same spot would fail the same way.
            if (updated) ensureLowest()
        }
    }

    /**
     * Tides for a route's tide window at [lat]/[lng] (its shallowest point), read only:
     * the official prediction of a Queensland station near it if saved, else a tide
     * gauge's near it (worked out on the phone), else the tides on the tide screen if they
     * reach there. Heights are above the survey's datum, like the tide added to depths.
     * [forRoute] false words the reasons for none for a single place (the graph at a waypoint).
     */
    suspend fun routeTides(lat: Double, lng: Double, forRoute: Boolean = true): RouteTides {
        val s = settings
        when (s.mode) {
            TideMode.OFF -> return RouteTides.Missing(if (forRoute) "Tides are off. Turn them on in Tides → Settings for a tide window." else "Tides are off: turn them on in Tides → Settings.")
            TideMode.MANUAL -> return RouteTides.Missing(if (forRoute) "Tides are set by hand: a tide window needs predicted tides." else "Tides are set by hand: the graph needs predicted tides.")
            TideMode.MODEL -> Unit
        }
        val now = System.currentTimeMillis()
        val there = store.officialStationAt(lat, lng)
        val gaugeThere = store.gaugeAt(lat, lng)
        // The station that applies there, if saved; else the gauge there; else the tide screen's tides, where they hold.
        val f = store.officialAt(lat, lng)
            ?: gaugeThere?.let { runCatching { store.gaugeTidesAt(lat, lng) }.getOrNull() }
            ?: forecast?.takeIf { it.holdsAt(lat, lng, there, gaugeThere) && it.curve.covers(now) }
            ?: return RouteTides.Missing(routeTidesMissing(lat, lng, there, if (forRoute) "the route" else "here"))
        val aboveDatum = s.heightAboveDatum(f, now)
            ?: return RouteTides.Missing("The lowest tide (chart datum) isn't known here yet: open Tides once with a connection.")
        val shown = s.shownHeight(f, now) ?: aboveDatum
        return RouteTides.Known(sourceOf(f), shown - aboveDatum, creditOf(f)) { t -> s.heightAboveDatum(f, t) }
    }

    /** Where the tides in [f] come from, in words: "Official prediction: …", "Tide gauge: …" or "Modelled tides …". */
    private fun sourceOf(f: TideForecast): String =
        f.station?.let { "Official prediction: ${it.name} (Maritime Safety Queensland)" }
            ?: f.gauge?.let { "Tide gauge: ${it.name} (TICON-4), not an official prediction" }
            ?: "Modelled tides (Open-Meteo), not an official prediction"

    /** The credit of the tides in [f], for wherever they are shown. */
    private fun creditOf(f: TideForecast): String =
        if (f.station != null) "Tides: Maritime Safety Queensland predictions, © State of Queensland (Department of Transport and Main Roads), CC BY 4.0"
        else if (f.gauge != null) "Tides worked out from ${GaugeIndex.CREDIT}"
        else "Tide model: Weather data by Open-Meteo.com (CC BY 4.0), with E.U. Copernicus Marine Service Information"

    /**
     * Where the tide now added to depths ([tideNow]) comes from, for under a graph that uses it:
     * the tides' credit, or that it was typed in; null when no tide is added.
     */
    fun tideNowCredit(): String? {
        val s = settings
        if (!s.correctDepths) return null
        return when (s.mode) {
            TideMode.OFF -> null
            TideMode.MANUAL -> "The tide was set by hand in Tides."
            TideMode.MODEL -> forecast?.let(::creditOf)
        }
    }

    /** Why a route point has no tides: [there] is the Queensland station that applies at it, if any; [near] "the route" or "here". */
    private fun routeTidesMissing(lat: Double, lng: Double, there: MsqStation?, near: String): String {
        val shownStation = forecast?.station
        val shownGauge = forecast?.gauge
        val area = store.separateAreaAt(lat, lng)
        return when {
            there != null -> "${there.name}'s official prediction applies here but isn't downloaded yet: choose a tide spot near $near in Tides to get it."
            area != null && shownStation != null ->
                "This point is in $area, which has tides of its own: ${shownStation.name}'s prediction doesn't hold there. Choose a tide spot there in Tides for modelled tides."
            shownStation != null -> "${shownStation.name}'s official prediction doesn't reach this point: choose a tide spot near it in Tides."
            shownGauge != null -> "The tide gauge at ${shownGauge.name} doesn't reach this point: choose a tide spot near it in Tides."
            else -> "No tides for this area yet: choose a tide spot near $near in Tides."
        }
    }

    /** The tide now, for a photo's record: "Tide at Airlie Beach 1.26 m, rising, high 14:56"; null with none. */
    fun snapshotLine(now: Long = System.currentTimeMillis()): String? {
        val s = settings
        val format = NavFormat(callbacks.units())
        if (s.mode == TideMode.OFF) return null
        if (s.mode == TideMode.MANUAL) return "Tide ${format.tideHeight(s.manualHeightM)} (set by hand)"
        val curve = forecast?.curve ?: return null
        val height = s.shownHeight(forecast, now) ?: return null
        val rate = curve.rateMPerHour(now) ?: 0.0
        val trend = if (rate > 0.02) "rising" else if (rate < -0.02) "falling" else "turning"
        val next = curve.nextExtremes(now, 1).firstOrNull()?.let {
            ", ${if (it.isHigh) "high" else "low"} ${DisplayTime.format("HH:mm", it.timeMillis, Locale.getDefault())}" +
                DisplayTime.tag(it.timeMillis)?.let { tag -> " $tag" }.orEmpty()
        }.orEmpty()
        val where = place?.name?.let { " at $it" }.orEmpty()
        return "Tide$where ${format.tideHeight(height)}, $trend$next"
    }

    /** The tide at a past or future time, if the saved tides cover it; else null. */
    fun snapshotAt(time: Long): String? {
        val curve = forecast?.curve ?: return null
        curve.heightAt(time) ?: return null
        return snapshotLine(time)
    }

    /**
     * The sea conditions box's Tide line at [time] (the time bar's, or now), when a tide curve is
     * loaded that covers it; null otherwise (off, set by hand, no tides yet). Only while the chip
     * shows, so the tides' credit is on the chart ([credits]). For show only.
     */
    fun boxLine(time: Long): TideBoxLine.Line? {
        val s = settings
        if (s.mode != TideMode.MODEL || credits().isEmpty()) return null
        val curve = forecast?.curve ?: return null
        val height = s.shownHeight(forecast, time) ?: return null
        val next = curve.nextExtremes(time, 1).firstOrNull()
        return TideBoxLine.line(
            NavFormat(callbacks.units()).tideHeight(height), curve.rateMPerHour(time), next,
            next?.let { DisplayTime.format("HH:mm", it.timeMillis, Locale.getDefault()) }, place?.name
        )
    }

    /** Where [snapshotAt]'s tide comes from (as [routeTides] words it), for its credit; null when set by hand or off. */
    fun snapshotSource(): String? = forecast?.takeIf { settings.mode == TideMode.MODEL }?.let(::sourceOf)

    // Chip ------------------------------------------------------------------------------------

    /**
     * The credit for the tides on the chip, for the chart's credit line while it shows them
     * (Open-Meteo asks for a credit next to where its data shows; CC BY 4.0 for the others).
     */
    fun credits(): List<String> {
        if (chip.visibility != View.VISIBLE || settings.mode != TideMode.MODEL) return emptyList()
        val f = forecast ?: return emptyList()
        return listOf(
            when {
                f.station != null -> "Tides: Maritime Safety Queensland, © State of Queensland (CC BY 4.0)"
                f.gauge != null -> "Tides: tide gauge constants, ${GaugeIndex.CREDIT}"
                else -> "Tides: Open-Meteo.com (CC BY 4.0), E.U. Copernicus Marine Service"
            }
        )
    }

    private var shownCredits: List<String> = emptyList()

    /**
     * A time picked on the sea conditions time bar, or null while it follows the clock: the chip
     * shows the tide then ([TideChipTime]). For the chip only: [tideNow] and everything that
     * corrects depths, checks a route or sounds an alarm keeps to the clock.
     */
    var displayTime: () -> Long? = { null }

    /** The zone times are shown in changed: the chip and an open tide screen show them again. */
    fun timeZoneChanged() {
        refreshChip()
        if (dialog.isShowing) showMain()
    }

    fun refreshChip() {
        fillChip()
        val now = credits()
        if (now != shownCredits) {
            shownCredits = now
            callbacks.creditsChanged()
        }
    }

    private fun fillChip() {
        val s = settings
        val clockNow = System.currentTimeMillis()
        val bar = displayTime()
        // The time the chip is for: the time bar's when one is picked there, else now.
        val now = TideChipTime.shownAt(bar, clockNow)
        if (!s.showChip || s.mode == TideMode.OFF || callbacks.isNavigating() || pickBanner.visibility == View.VISIBLE) {
            chip.visibility = View.GONE
            return
        }
        val where = place?.name?.let { if (it.length > 14) it.take(13) + "…" else it }?.plus(" ").orEmpty()
        val format = NavFormat(callbacks.units())
        chip.text = when (s.mode) {
            TideMode.MANUAL -> "Tide ${format.tideHeight(s.manualHeightM)} (manual" +
                (if (manualTideNotAdded()) ", not added to depths)" else ")")
            else -> {
                val curve = forecast?.curve
                val height = s.shownHeight(forecast, now)
                val at = TideChipTime.atText(bar, clockNow)
                // The zone after the times when they aren't the phone's ("UTC").
                val tag = DisplayTime.tag(now)
                when {
                    !s.locationChosen && (curve == null || height == null) -> "Tides: tap to set up"
                    curve == null || height == null ->
                        TideChipTime.text(where, at, null, null, tag, curve?.let { c -> TideChipTime.gap(c.startMillis, c.endMillis, now) }.takeIf { bar != null })
                    else -> {
                        val rate = curve.rateMPerHour(now) ?: 0.0
                        val arrow = if (rate > 0.02) "▲" else if (rate < -0.02) "▼" else "■"
                        val next = curve.nextExtremes(now, 1).firstOrNull()?.let {
                            "${if (it.isHigh) "H" else "L"} ${DisplayTime.format("HH:mm", it.timeMillis)}"
                        }
                        TideChipTime.text(where, at, "$arrow ${format.tideHeight(height)}", next, tag)
                    }
                }
            }
        }
        chip.visibility = View.VISIBLE
    }

    private fun update(updated: TideSettings) {
        settings = updated
        repository.save(updated)
    }

    private companion object {
        const val TAG = "TideFeature"
        const val TICK_MS = 60_000L
        const val RETRY_MS = 5 * 60_000L
    }
}
