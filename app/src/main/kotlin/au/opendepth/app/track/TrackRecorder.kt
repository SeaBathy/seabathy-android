package au.opendepth.app.track

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import androidx.core.content.ContextCompat
import au.opendepth.app.diagnostics.DiagnosticLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * The track being recorded, shared by [TrackRecordingService] (which feeds
 * it GPS fixes, screen on or off) and the chart (which draws it). Whether a
 * recording is running is kept in preferences, so it carries on after the
 * app or phone restarts until it is stopped.
 */
object TrackRecorder {

    fun interface Listener {
        fun trackChanged()
    }

    private var store: TrackStore? = null
    private val listeners = mutableSetOf<Listener>()
    private var loadedId: String? = null
    private val livePoints = mutableListOf<TrackPoint>()
    private var filter = TrackFilter()
    private var distanceM = 0.0

    fun store(context: Context): TrackStore =
        store ?: context.applicationContext.let { app ->
            // Deletions are noted for sync between devices, in the main settings.
            val tombstones = au.opendepth.app.data.SyncTombstones(
                app.getSharedPreferences(au.opendepth.app.MainActivity.PREFERENCES_NAME, Context.MODE_PRIVATE)
            )
            TrackStore(File(app.filesDir, "tracks"), onDeleted = { id, at -> tombstones.record(au.opendepth.app.data.SyncTombstones.TRACK, id, at) })
        }.also { store = it }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun activeId(context: Context): String? = prefs(context).getString(KEY_ID, null)

    fun isRecording(context: Context): Boolean = activeId(context) != null

    fun activeName(context: Context): String = prefs(context).getString(KEY_NAME, null) ?: "Track"

    fun startedMillis(context: Context): Long = prefs(context).getLong(KEY_STARTED, 0L)

    /** Recording, but paused by the person: fixes are ignored until [resume]. */
    fun isPaused(context: Context): Boolean = isRecording(context) && pauseState(context).paused

    private fun pauseState(context: Context): TrackPauseState = prefs(context).let {
        TrackPauseState(paused = it.getBoolean(KEY_PAUSED, false), breakNext = it.getBoolean(KEY_BREAK_NEXT, false))
    }

    private fun savePauseState(context: Context, state: TrackPauseState) {
        prefs(context).edit().putBoolean(KEY_PAUSED, state.paused).putBoolean(KEY_BREAK_NEXT, state.breakNext).apply()
    }

    /**
     * Pauses the recording: nothing is recorded until [resume], and the line breaks across the
     * pause. The service stays in the foreground but turns the GPS off. @return false when not
     * recording or already paused.
     */
    fun pause(context: Context): Boolean {
        if (!isRecording(context)) return false
        val state = pauseState(context)
        if (state.paused) return false
        savePauseState(context, state.pause())
        notifyListeners()
        return true
    }

    /** Carries on after [pause]: the next point starts a new line. @return false when it wasn't paused. */
    fun resume(context: Context): Boolean {
        if (!isRecording(context)) return false
        val state = pauseState(context)
        if (!state.paused) return false
        savePauseState(context, state.resume())
        load(context)
        // The first fix after a pause starts the new line wherever the boat is now.
        filter = TrackFilter()
        notifyListeners()
        return true
    }

    /** The live track so far (main thread). */
    fun points(context: Context): List<TrackPoint> {
        load(context)
        return livePoints
    }

    fun distanceM(context: Context): Double {
        load(context)
        return distanceM
    }

    fun addListener(listener: Listener) {
        listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    /** Starts a new recording and its service. Location permission must already be granted. */
    fun start(context: Context) {
        if (isRecording(context)) {
            ensureService(context)
            return
        }
        val now = System.currentTimeMillis()
        val name = SimpleDateFormat("d MMM, HH:mm", Locale.US).format(Date(now))
        prefs(context).edit()
            .putString(KEY_ID, UUID.randomUUID().toString())
            .putString(KEY_NAME, name)
            .putLong(KEY_STARTED, now)
            .apply()
        load(context)
        ensureService(context)
        notifyListeners()
    }

    /** (Re)starts the service for a recording that should be running, once location is allowed. */
    fun ensureService(context: Context) {
        if (!isRecording(context) || TrackRecordingService.isRunning) return
        // Without location the service stops before it can go to the foreground, and Android
        // crashes an app whose foreground service does that: on every launch, after location
        // was taken away or allowed "only this time" before a restart. The recording waits
        // instead (the chip says so) and carries on from TrackFeature once location is back.
        if (!hasLocationPermission(context)) return
        runCatching {
            ContextCompat.startForegroundService(context, Intent(context, TrackRecordingService::class.java))
        }.onFailure { DiagnosticLog.logError(TAG, "couldn't start track recording", it) }
    }

    /** Precise location is allowed: the recording service needs it. */
    fun hasLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** How [stop] went. */
    sealed class StopResult {
        class Saved(val summary: TrackSummary) : StopResult()
        /** Fewer than two points: the boat never moved, nothing was kept. */
        object Empty : StopResult()
        /** The track couldn't be filed (storage full?): it is still recording, with its points kept. */
        object Failed : StopResult()
    }

    /**
     * Stops recording and files the track. If filing fails, nothing is cleared: the recording
     * carries on with its points, so Stop can be pressed again once there is space.
     */
    fun stop(context: Context): StopResult {
        val id = activeId(context) ?: return StopResult.Empty
        val name = activeName(context)
        val summary = try {
            store(context).finish(id, uniqueName(context, name))
        } catch (e: Exception) {
            DiagnosticLog.logError(TAG, "couldn't save the track", e)
            return StopResult.Failed
        }
        prefs(context).edit().remove(KEY_ID).remove(KEY_NAME).remove(KEY_STARTED)
            .remove(KEY_PAUSED).remove(KEY_BREAK_NEXT).apply()
        context.stopService(Intent(context, TrackRecordingService::class.java))
        TrackRecordingService.cancelPausedNotice(context)
        loadedId = null
        livePoints.clear()
        distanceM = 0.0
        notifyListeners()
        return if (summary != null) StopResult.Saved(summary) else StopResult.Empty
    }

    /** A GPS fix from the service. */
    fun onFix(context: Context, location: Location) {
        val id = activeId(context) ?: return
        // Paused: a fix still on its way from before the GPS was turned off is ignored.
        val state = pauseState(context)
        if (state.paused) return
        load(context)
        val accepted = filter.accept(
            // The phone's clock, not the fix's: some GPS chips report dates years out (week rollover).
            System.currentTimeMillis(),
            location.latitude,
            location.longitude,
            if (location.hasAccuracy()) location.accuracy.toDouble() else null
        ) ?: return
        val point = state.mark(accepted) ?: return
        // A point that couldn't be written isn't counted either: the distance shown is what is kept.
        val written = runCatching { store(context).append(id, point) }
            .onFailure { DiagnosticLog.logError(TAG, "couldn't write a track point", it) }
            .isSuccess
        if (!written) return
        if (point.breakBefore) savePauseState(context, state.written())
        livePoints.lastOrNull()?.let { previous ->
            if (!TrackMath.isGap(previous, point)) distanceM += TrackMath.distanceM(previous, point)
        }
        livePoints += point
        notifyListeners()
    }

    /** Reads the recording's points back from disk after a restart. */
    private fun load(context: Context) {
        val id = activeId(context)
        if (id == loadedId) return
        loadedId = id
        livePoints.clear()
        distanceM = 0.0
        if (id != null) {
            livePoints += store(context).points(id)
            distanceM = TrackMath.summarise(id, "", livePoints).distanceM
        }
        // Resumed but nothing recorded since: the next fix starts the new line wherever it is.
        filter = if (pauseState(context).breakNext) TrackFilter() else TrackFilter(livePoints.lastOrNull())
    }

    private fun uniqueName(context: Context, base: String): String {
        val store = store(context)
        if (!store.isNameTaken(base)) return base
        return generateSequence(2) { it + 1 }.map { "$base ($it)" }.first { !store.isNameTaken(it) }
    }

    private fun notifyListeners() = listeners.toList().forEach { it.trackChanged() }

    private const val TAG = "TrackRecorder"
    private const val PREFS = "seabathy_track_recording"
    private const val KEY_ID = "id"
    private const val KEY_NAME = "name"
    private const val KEY_STARTED = "started"
    private const val KEY_PAUSED = "paused"
    private const val KEY_BREAK_NEXT = "break_next"
}
