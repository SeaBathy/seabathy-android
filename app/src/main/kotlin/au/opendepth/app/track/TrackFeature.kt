package au.opendepth.app.track

import android.Manifest
import android.app.Dialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import au.opendepth.app.MainActivity
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.map.BaseMapLayers
import au.opendepth.app.map.MapHolder
import au.opendepth.app.map.MapLayerIds
import au.opendepth.app.model.RoutePoint
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavSettings
import au.opendepth.app.storage.GpxExportService
import au.opendepth.app.ui.AppTheme
import au.opendepth.app.ui.PanelDialogs
import au.opendepth.app.ui.UiRadius
import au.opendepth.app.ui.applyPrimaryStyle
import au.opendepth.app.ui.applySecondaryStyle
import au.opendepth.app.ui.dp
import au.opendepth.app.ui.roundedBackground
import au.opendepth.app.util.DisplayTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.style.sources.GeoJsonSource
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * Track recording: start, pause and stop, the live trail on the chart and a
 * chip with the distance so far, and the saved tracks (show on the chart,
 * share as GPX, rename, delete), drawn in one colour or coloured by speed.
 * The recording itself runs in [TrackRecordingService] so it carries on
 * with the screen off.
 */
class TrackFeature(
    private val activity: AppCompatActivity,
    private val panels: PanelDialogs,
    private val mapHolder: MapHolder,
    private val scope: CoroutineScope,
    private val settings: () -> NavSettings,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        /** GPS on, asking for location permission if needed. */
        fun startGps()
        fun requestNotifications()
        fun isNavigating(): Boolean
        fun fit(points: List<RoutePoint>)
        fun toast(message: String)
        fun closePanels()
    }

    private val palette = AppTheme.palette
    private val store get() = TrackRecorder.store(activity)
    private val gpxExport = GpxExportService(activity)

    /** A saved track shown on the chart, and its line for the chart (worked out once, as it doesn't change). */
    private var shownId: String? = null
    private var shownFeature: String? = null
    /** Working out the shown track's line, off the main thread. */
    private var shownJob: Job? = null
    /** The live track's line, added to as the track grows rather than worked out again on every redraw. */
    private val liveTrail = LiveTrail(SIMPLIFY_ABOVE, SIMPLIFY_M)
    /** The same, coloured by speed. */
    private val liveSpeedTrail = LiveSpeedTrail(SIMPLIFY_ABOVE, SIMPLIFY_M, "live")
    private val preferences = activity.getSharedPreferences(MainActivity.PREFERENCES_NAME, Context.MODE_PRIVATE)
    /** Tracks drawn in their speed bands' colours rather than all in one. */
    private var speedColours = preferences.getBoolean(KEY_SPEED_COLOURS, false)
    /** Start was tapped before location was allowed: start on the first fix. */
    private var startWhenGpsArrives = false
    /** The chip says the recording is waiting for location. */
    private var chipPaused = false
    private var panel: Dialog? = null

    private val handler = Handler(Looper.getMainLooper())
    private var lastDrawAt = 0L
    private val drawLater = Runnable { drawNow() }
    /** What the open Tracks panel shows: recording, paused, or neither (see [panelState]). */
    private var panelShows: Int = -1
    private val listener = TrackRecorder.Listener {
        refreshChip()
        drawThrottled()
        // Paused, resumed or stopped from the notification: the open panel's words and buttons follow.
        if (panel?.isShowing == true && panelState() != panelShows) show()
    }

    private val chipText = TextView(activity).apply {
        textSize = 13f
        setTextColor(palette.primaryText)
        typeface = Typeface.DEFAULT_BOLD
        maxLines = 1
    }
    /** The chip's dot: red while recording, grey while paused. */
    private val chipDot = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(RECORD_RED)
    }
    private val chip = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(activity.dp(12), activity.dp(6), activity.dp(12), activity.dp(6))
        elevation = activity.dp(4).toFloat()
        background = activity.roundedBackground(0xE6111827.toInt(), palette.border, 16)
        visibility = View.GONE
        contentDescription = "Track recording — open"
        addView(View(activity).apply { background = chipDot },
            LinearLayout.LayoutParams(activity.dp(10), activity.dp(10)).apply { marginEnd = activity.dp(8) })
        addView(chipText)
        setOnClickListener { show() }
    }

    val isRecording: Boolean get() = TrackRecorder.isRecording(activity)

    /** Adds the chip to the column of status chips under the top bar. */
    fun bind(chips: LinearLayout) {
        chips.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(6)
        })
        refreshChip()
    }

    fun onResume() {
        TrackRecorder.addListener(listener)
        // Still recording from before (the app was closed or the phone restarted).
        TrackRecorder.ensureService(activity)
        refreshChip()
        drawNow()
    }

    fun onPause() {
        TrackRecorder.removeListener(listener)
        handler.removeCallbacks(drawLater)
    }

    fun release() = onPause()

    fun onLocation(location: Location) {
        if (startWhenGpsArrives && hasLocationPermission()) {
            startWhenGpsArrives = false
            startRecording()
        }
        // A recording waiting for location (taken away, or allowed only once before a restart)
        // carries on once it's allowed again.
        TrackRecorder.ensureService(activity)
        if (chipPaused && hasLocationPermission()) refreshChip()
    }

    fun navigationChanged() = refreshChip()

    // Recording ---------------------------------------------------------------

    private fun startRecording() {
        if (!hasLocationPermission()) {
            startWhenGpsArrives = true
            callbacks.startGps()
            callbacks.toast("Allow location and recording starts")
            return
        }
        callbacks.requestNotifications()
        TrackRecorder.start(activity)
        callbacks.toast("Recording track — it carries on with the screen off")
        refreshChip()
        drawNow()
    }

    private fun pauseRecording() {
        TrackRecorder.pause(activity)
        refreshChip()
    }

    private fun resumeRecording() {
        TrackRecorder.resume(activity)
        // The service was waiting (location not allowed then): it starts once it can.
        TrackRecorder.ensureService(activity)
        refreshChip()
        drawNow()
    }

    private fun stopRecording() {
        callbacks.toast(
            when (val result = TrackRecorder.stop(activity)) {
                is TrackRecorder.StopResult.Saved ->
                    "Track saved: ${result.summary.name}, ${format().distance(result.summary.distanceM / METRES_PER_NM)}"
                TrackRecorder.StopResult.Empty -> "Track discarded — the boat didn't move"
                TrackRecorder.StopResult.Failed -> "Couldn't save the track: the phone may be full. It is still recording; free some space and stop it again."
            }
        )
        refreshChip()
        drawNow()
    }

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(activity, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    // Chart -------------------------------------------------------------------

    private fun refreshChip() {
        if (!isRecording || callbacks.isNavigating()) {
            chipPaused = false
            chip.visibility = View.GONE
            return
        }
        // Without precise location nothing is recorded: the service waits until it's allowed.
        // Kept apart from a pause chosen in the Tracks panel, which needs nothing allowed.
        chipPaused = !hasLocationPermission()
        val paused = TrackRecorder.isPaused(activity)
        val distance = format().distance(TrackRecorder.distanceM(activity) / METRES_PER_NM)
        chipText.text = when {
            paused -> "Paused · $distance"
            chipPaused -> "Recording paused · allow location"
            else -> "Recording $distance"
        }
        chipDot.setColor(if (paused) PAUSED_GREY else RECORD_RED)
        chip.contentDescription = if (paused) "Track paused — open" else "Track recording — open"
        chip.visibility = View.VISIBLE
    }

    /** For the map key: a track is on the chart (shown or recording), and whether it is coloured by speed. */
    val keyState: Pair<Boolean, Boolean> get() = (shownId != null || TrackRecorder.isRecording(activity)) to speedColours

    /** Redraws the trails after a style rebuild. */
    fun refreshMap() {
        applySpeedColours()
        drawNow()
    }

    /** The track layers' colour, by speed band or all one, on the style now showing. */
    private fun applySpeedColours() {
        val style = mapHolder.style ?: return
        runCatching { BaseMapLayers.setTrackSpeedColours(style, speedColours) }
            .onFailure { DiagnosticLog.logError(TAG, "track colours FAILED", it) }
    }

    private fun setSpeedColours(on: Boolean) {
        speedColours = on
        preferences.edit().putBoolean(KEY_SPEED_COLOURS, on).apply()
        // The trail not drawn now lets its points go; the other starts from the recording.
        if (on) liveTrail.reset() else liveSpeedTrail.reset()
        applySpeedColours()
        drawNow()
        // A track still being worked out (just chosen to show) picks the new setting up itself:
        // redrawing the one shown before would cancel it.
        if (shownJob?.isActive != true) shownId?.let { redrawShown(it, fit = null) }
    }

    private fun drawThrottled() {
        val wait = DRAW_EVERY_MS - (SystemClock.elapsedRealtime() - lastDrawAt)
        handler.removeCallbacks(drawLater)
        if (wait <= 0) drawNow() else handler.postDelayed(drawLater, wait)
    }

    private fun drawNow() {
        lastDrawAt = SystemClock.elapsedRealtime()
        val source = mapHolder.style?.getSourceAs<GeoJsonSource>(MapLayerIds.TRACK_SOURCE) ?: return
        val features = mutableListOf<String>()
        // Only the newest live points are thinned and written out again; the saved track not at all.
        if (isRecording) {
            val points = TrackRecorder.points(activity)
            if (speedColours) liveSpeedTrail.features(points)?.let { features += it }
            else liveTrail.coordinates(points)?.let { features += feature(it, "live") }
        } else {
            liveTrail.reset()
            liveSpeedTrail.reset()
        }
        if (shownId != null) shownFeature?.let { features += it }
        source.setGeoJson("""{"type":"FeatureCollection","features":[${features.joinToString(",")}]}""")
    }

    /**
     * A track as a GeoJSON MultiLineString, thinned for drawing when it is long, or with
     * [bySpeed] as a line for each run in one speed band. Pure: runs off the main thread.
     */
    private fun trail(points: List<TrackPoint>, kind: String, bySpeed: Boolean): String? {
        if (bySpeed) {
            return TrackSpeedLines.features(points, kind, SIMPLIFY_ABOVE, SIMPLIFY_M).takeIf { it.isNotEmpty() }?.joinToString(",")
        }
        val lines = TrackMath.segments(points)
            .map { if (it.size > SIMPLIFY_ABOVE) TrackMath.simplify(it, SIMPLIFY_M) else it }
            .filter { it.size >= 2 }
        if (lines.isEmpty()) return null
        val coordinates = lines.joinToString(",") { line -> line.joinToString(",", "[", "]") { "[${it.lng},${it.lat}]" } }
        return feature(coordinates, kind)
    }

    private fun feature(coordinates: String, kind: String): String =
        """{"type":"Feature","geometry":{"type":"MultiLineString","coordinates":[$coordinates]},"properties":{"kind":"$kind"}}"""

    private fun showOnChart(summary: TrackSummary) = redrawShown(summary.id, fit = true)

    /**
     * Works out track [id]'s line and shows it; with [fit] set the chart is fitted to it and the
     * panels closed (shown from the list), with it null the line is only redrawn (colours changed).
     */
    private fun redrawShown(id: String, fit: Boolean?) {
        shownJob?.cancel()
        shownJob = scope.launch {
            val points = withContext(Dispatchers.IO) { store.points(id) }
            if (fit == null && shownId != id) return@launch
            if (points.size < 2) return@launch callbacks.toast("That track has no points")
            // Thinned and written out once, here and off the main thread, not on every redraw;
            // again if the colours were switched meanwhile.
            var bySpeed: Boolean
            var feature: String?
            do {
                bySpeed = speedColours
                feature = withContext(Dispatchers.Default) { trail(points, "saved", bySpeed) }
            } while (bySpeed != speedColours)
            if (fit == null && shownId != id) return@launch
            shownId = id
            shownFeature = feature
            drawNow()
            if (fit == true) {
                callbacks.closePanels()
                callbacks.fit(points.map { RoutePoint(it.lat, it.lng) })
            }
        }
    }

    /**
     * Saved tracks were added, renamed or deleted elsewhere (a sync): a shown track that was
     * deleted comes off the chart, and the Tracks panel, if open, is drawn again.
     */
    fun onTracksChanged(removed: Set<String>) {
        if (shownId != null && shownId in removed) hideFromChart()
        if (panel?.isShowing == true) show()
    }

    private fun hideFromChart() {
        shownJob?.cancel()
        shownId = null
        shownFeature = null
        drawNow()
    }

    // Panels ------------------------------------------------------------------

    private fun panelState(): Int = when {
        !isRecording -> 0
        TrackRecorder.isPaused(activity) -> 2
        else -> 1
    }

    fun show() {
        panel?.dismiss()
        panelShows = panelState()
        val body = panels.body()
        val f = format()
        if (isRecording) {
            val started = TrackRecorder.startedMillis(activity)
            val paused = TrackRecorder.isPaused(activity)
            body.addView(TextView(activity).apply {
                text = "${if (paused) "Paused" else "Recording"} · ${f.distance(TrackRecorder.distanceM(activity) / METRES_PER_NM)}"
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.primaryText)
                setPadding(activity.dp(2), 0, 0, activity.dp(2))
            })
            body.addView(panels.caption(
                "Started ${time(started)} · ${TrackMath.duration(System.currentTimeMillis() - started)} so far. " +
                    if (paused) "Nothing is recorded until you resume; the pause leaves a gap in the line and isn't counted in the distance or moving time."
                    else "Keeps recording with the screen off; pause or stop it from here or the notification.",
                topPaddingDp = 0
            ))
            if (!hasLocationPermission()) {
                body.addView(panels.caption(
                    "Paused: SeaBathy isn't allowed precise location, so nothing is being recorded. Allow it and recording carries on.",
                    topPaddingDp = 0
                ))
                body.addView(button("Allow location") {
                    panel?.dismiss()
                    callbacks.startGps()
                }, fullWidth())
            }
            val controls = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
            controls.addView(button(if (paused) "Resume" else "Pause") {
                if (paused) resumeRecording() else pauseRecording()
                // Drawn again already if the recorder told the listener.
                if (panelState() != panelShows) show()
            }, weighted())
            controls.addView(button("Stop and save", primary = true) {
                stopRecording()
                if (panelState() != panelShows) show()
            }, weighted(start = 8))
            body.addView(controls, fullWidth())
        } else {
            body.addView(panels.caption(
                "Records where the boat goes, even with the screen off. Show a trip on the chart later, or share it as a GPX file.",
                topPaddingDp = 0
            ))
            body.addView(button("Start recording", primary = true) {
                panel?.dismiss()
                startRecording()
            }, fullWidth())
        }
        shownId?.let { id ->
            val name = store.summary(id)?.name ?: "track"
            body.addView(button("Hide $name from the chart") {
                hideFromChart()
                show()
            }, fullWidth(top = 8))
        }

        body.addView(panels.sectionHeader("ON THE CHART"))
        panels.addRow(body, panels.row("Colour by speed", if (speedColours) "On: blue when slow, through to red when fast" else "Off") {
            setSpeedColours(!speedColours)
            show()
        })
        if (speedColours) panels.addRow(body, speedKey())

        body.addView(panels.sectionHeader("SAVED TRACKS"))
        val tracks = store.summaries()
        if (tracks.isEmpty()) body.addView(panels.caption("No saved tracks yet.", topPaddingDp = 0))
        tracks.forEach { track ->
            panels.addRow(body, panels.row(track.name, listLine(track)) { showTrack(track) })
        }
        panel = panels.showPanel("Tracks", body, onDismiss = { if (panel?.isShowing != true) panel = null })
    }

    private fun showTrack(track: TrackSummary) {
        val body = panels.body()
        val f = format()
        lateinit var dialog: Dialog
        body.addView(panels.caption(span(track), topPaddingDp = 0))
        val stats = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = activity.roundedBackground(palette.raised, palette.border, UiRadius.ROW)
            setPadding(activity.dp(14), activity.dp(8), activity.dp(14), activity.dp(8))
        }
        stats.addView(stat("Distance", f.distance(track.distanceM / METRES_PER_NM)))
        if (track.endMillis > track.startMillis) {
            stats.addView(stat("Time", TrackMath.duration(track.endMillis - track.startMillis)))
            stats.addView(stat("Moving", TrackMath.duration(track.movingMillis)))
            stats.addView(stat("Average speed", f.speed(track.averageSpeedMs * MS_TO_KNOTS)))
            stats.addView(stat("Top speed", f.speed(track.topSpeedMs * MS_TO_KNOTS)))
        }
        panels.addRow(body, stats)
        if (speedColours && track.startMillis > 0) panels.addRow(body, speedKey())

        body.addView(button("Show on chart", primary = true) {
            dialog.dismiss()
            showOnChart(track)
        }, fullWidth(top = 4))
        val more = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL }
        more.addView(button("Share GPX") { share(track) }, weighted())
        more.addView(button("Rename") {
            promptName(track) { name ->
                store.rename(track.id, name)
                dialog.dismiss()
                show()
            }
        }, weighted(start = 8))
        more.addView(button("Delete", destructive = true) {
            panels.confirm("Delete ${track.name}?", null) {
                store.delete(track.id)
                if (shownId == track.id) hideFromChart()
                dialog.dismiss()
                show()
            }
        }, weighted(start = 8))
        body.addView(more, fullWidth(top = 8))
        dialog = panels.showPanel(track.name, body)
    }

    private fun share(track: TrackSummary) {
        scope.launch {
            val intent = runCatching {
                withContext(Dispatchers.IO) { gpxExport.buildTrackShareIntent(track.name, store.points(track.id)) }
            }.onFailure { DiagnosticLog.logError(TAG, "track GPX export failed", it) }.getOrNull()
            if (intent == null) return@launch callbacks.toast("Couldn't create the GPX file")
            runCatching { activity.startActivity(intent) }.onFailure { callbacks.toast("No app available to receive the GPX file") }
        }
    }

    private fun promptName(track: TrackSummary, onName: (String) -> Unit) {
        val body = panels.body()
        val input = panels.input {
            setText(track.name)
            setSingleLine(true)
            hint = "Track name"
            selectAll()
        }
        panels.addRow(body, input)
        lateinit var dialog: Dialog
        dialog = panels.showPanel("Rename track", body, actionLabel = "Save", onAction = {
            val name = input.text.toString().trim()
            when {
                name.isEmpty() -> input.error = "Enter a name"
                store.isNameTaken(name, track.id) -> input.error = "A track called \"$name\" already exists"
                else -> {
                    dialog.dismiss()
                    onName(name)
                }
            }
        })
        input.requestFocus()
    }

    // Imported from GPX ---------------------------------------------------------

    /** Saves tracks read from a GPX file. @return how many were saved. */
    fun import(tracks: List<Pair<String?, List<TrackPoint>>>): Int {
        var saved = 0
        tracks.forEach { (name, points) ->
            val base = name?.takeIf { it.isNotBlank() } ?: "Imported track"
            val unique = if (!store.isNameTaken(base)) base
            else generateSequence(2) { it + 1 }.map { "$base ($it)" }.first { !store.isNameTaken(it) }
            if (store.add(UUID.randomUUID().toString(), unique, points) != null) saved++
        }
        return saved
    }

    // Pieces --------------------------------------------------------------------

    private fun format() = NavFormat(settings().units)

    private fun listLine(track: TrackSummary): String = buildString {
        // A recorded track is named for when it started (on the phone's clock, as the name was
        // made): the date isn't said twice. Shown in the zone times are shown in.
        val start = Date(track.startMillis)
        if (track.startMillis > 0 && !track.name.startsWith(SimpleDateFormat("d MMM", Locale.US).format(start))) {
            append(DisplayTime.format("d MMM yyyy", track.startMillis)).append(" · ")
        }
        append(format().distance(track.distanceM / METRES_PER_NM))
        if (track.endMillis > track.startMillis) append(" · ").append(TrackMath.duration(track.endMillis - track.startMillis))
    }

    private fun span(track: TrackSummary): String {
        if (track.startMillis <= 0) return "${track.pointCount} points, no times recorded"
        // In the zone times are shown in, said when it isn't the phone's.
        fun day(millis: Long) = DisplayTime.format("EEE d MMM yyyy", millis)
        val zone = DisplayTime.tag(track.startMillis)?.let { " $it" }.orEmpty()
        val sameDay = day(track.startMillis) == day(track.endMillis)
        return if (sameDay) "${day(track.startMillis)}, ${time(track.startMillis)} – ${time(track.endMillis)}$zone"
        else "${day(track.startMillis)} ${time(track.startMillis)} – ${day(track.endMillis)} ${time(track.endMillis)}$zone"
    }

    private fun time(millis: Long) = DisplayTime.format("HH:mm", millis)

    /** The speed colours' key, slow to fast, in the user's speed unit. */
    private fun speedKey(): View {
        val labels = TrackSpeedLines.keyLabels { format().speed(it) }
        return LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            contentDescription = "Speed colours: ${TrackSpeedLines.keyDescription(labels)}"
            labels.forEachIndexed { band, label ->
                addView(LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                    addView(View(activity).apply {
                        background = activity.roundedBackground(Color.parseColor(TrackSpeedLines.COLOURS[band]), null, 2)
                    }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, activity.dp(6)))
                    addView(TextView(activity).apply {
                        text = label
                        textSize = 11f
                        maxLines = 2
                        setTextColor(palette.secondaryText)
                        setPadding(0, activity.dp(3), 0, 0)
                    })
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (band > 0) marginStart = activity.dp(4)
                })
            }
        }
    }

    private fun stat(label: String, value: String) = LinearLayout(activity).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, activity.dp(5), 0, activity.dp(5))
        addView(TextView(activity).apply {
            text = label
            textSize = 13f
            setTextColor(palette.secondaryText)
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(activity).apply {
            text = value
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.primaryText)
        })
    }

    private fun button(label: String, primary: Boolean = false, destructive: Boolean = false, onClick: () -> Unit) = Button(activity).apply {
        text = label
        isAllCaps = false
        if (primary) applyPrimaryStyle(palette) else applySecondaryStyle(palette)
        if (destructive) setTextColor(palette.destructive)
        setOnClickListener { onClick() }
    }

    private fun fullWidth(top: Int = 0) =
        LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = activity.dp(top)
        }

    private fun weighted(start: Int = 0) =
        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = activity.dp(start) }

    private companion object {
        const val TAG = "TrackFeature"
        const val METRES_PER_NM = 1852.0
        const val MS_TO_KNOTS = 1.943844
        const val DRAW_EVERY_MS = 2_000L
        const val SIMPLIFY_ABOVE = 1_500
        const val SIMPLIFY_M = 2.0
        const val RECORD_RED = 0xFFEF4444.toInt()
        const val PAUSED_GREY = 0xFF9CA3AF.toInt()
        /** In the main preferences, so it goes into backups. */
        const val KEY_SPEED_COLOURS = "track_speed_colours"
    }
}
