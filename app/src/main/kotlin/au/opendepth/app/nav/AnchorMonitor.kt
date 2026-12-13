package au.opendepth.app.nav

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.os.SystemClock
import androidx.core.content.ContextCompat
import au.opendepth.app.MainActivity
import au.opendepth.app.diagnostics.DiagnosticLog

/**
 * The anchor watch itself, shared by [AnchorWatchService] (which feeds it
 * GPS and keeps it running with the screen off) and the chart (which shows
 * it). One place decides when the alarm sounds, so it never sounds twice.
 */
object AnchorMonitor {

    fun interface Listener {
        fun anchorChanged()
    }

    private val listeners = mutableSetOf<Listener>()
    private var loaded = false
    private var alarms: NavAlarms? = null
    private var siren: AnchorSiren? = null
    /** Decides when the alarm sounds; this object only feeds it and makes the noise. */
    private val logic = AnchorAlarmLogic(SystemClock.elapsedRealtime())

    val watch: AnchorWatch? get() = logic.watch
    val status: AnchorStatus? get() = logic.status
    /** Why the alarm is sounding, if it is. */
    val alarm: AnchorAlarm? get() = logic.alarm
    /** Silenced for this alarm (see [AnchorAlarmLogic.silenced]). */
    val silenced: Boolean get() = logic.silenced
    private var lastFix: Location? = null

    private fun repository(context: Context) =
        AnchorRepository(context.applicationContext.getSharedPreferences(MainActivity.PREFERENCES_NAME, Context.MODE_PRIVATE))

    private fun load(context: Context) {
        if (loaded) return
        loaded = true
        logic.setWatch(repository(context).load()?.let { AnchorWatch(it) }, keepStats = false, nowMs = SystemClock.elapsedRealtime())
    }

    /** How old [location] is, in milliseconds. */
    fun fixAgeMs(location: Location): Long =
        if (location.elapsedRealtimeNanos > 0L) (SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L
        else System.currentTimeMillis() - location.time

    fun isWatching(context: Context): Boolean {
        load(context)
        return watch != null
    }

    fun anchor(context: Context): Anchor? {
        load(context)
        return watch?.anchor
    }

    fun lastRadiusM(context: Context) = repository(context).lastRadiusM

    fun setLastRadiusM(context: Context, radiusM: Double) {
        repository(context).lastRadiusM = radiusM
    }

    fun addListener(listener: Listener) {
        listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    /**
     * Sets, moves or (null) lifts the anchor. With [keepStats] (a new circle
     * size) the furthest swing so far is kept.
     */
    fun set(context: Context, anchor: Anchor?, keepStats: Boolean = false) {
        load(context)
        repository(context).save(anchor)
        logic.setWatch(anchor?.let { AnchorWatch(it) }, keepStats, SystemClock.elapsedRealtime())
        if (anchor != null) {
            // Only a fresh fix: an old one (from the last anchorage, say) would count against the new anchor.
            lastFix?.takeIf { fixAgeMs(it) in 0..FRESH_FIX_MS }?.let { evaluate(it) }
            ensureService(context)
        } else {
            lastFix = null
            context.stopService(Intent(context, AnchorWatchService::class.java))
            // Anchor lifted: an "anchor alarm stopped" notice left from before no longer applies.
            AnchorWatchService.clearStoppedNotice(context)
        }
        updateSound(context)
        notifyListeners()
    }

    /** Starts the service for an anchor that should be watched (after a restart, or once location is allowed). */
    fun ensureService(context: Context) {
        if (!isWatching(context) || AnchorWatchService.isRunning) return
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        runCatching {
            ContextCompat.startForegroundService(context, Intent(context, AnchorWatchService::class.java))
        }.onFailure { DiagnosticLog.logError(TAG, "couldn't start the anchor watch", it) }
    }

    /** A GPS fix from the service. */
    fun onFix(context: Context, location: Location) {
        lastFix = location
        evaluate(location)
        updateSound(context)
        notifyListeners()
    }

    /**
     * Run every few seconds: GPS silent (or too rough to judge by) for a minute is an alarm
     * too, and an alarm not yet silenced keeps sounding even if fixes stop coming.
     */
    fun tick(context: Context) {
        if (!isWatching(context)) return
        logic.tick(SystemClock.elapsedRealtime())
        updateSound(context)
        notifyListeners()
    }

    /**
     * Stops the sound until the alarm clears and comes back. With [shown] (the alarm on screen when
     * Silence was tapped) nothing is silenced if a different alarm has taken its place.
     */
    fun silence(shown: AnchorAlarm? = null) {
        if (!logic.silence(shown)) return
        hush()
        notifyListeners()
    }

    private fun evaluate(location: Location) {
        logic.onFix(
            location.latitude,
            location.longitude,
            if (location.hasAccuracy()) location.accuracy.toDouble() else null,
            location.elapsedRealtimeNanos,
            SystemClock.elapsedRealtime()
        )
    }

    /**
     * Rings while an alarm is sounding and not silenced, otherwise stays quiet. It always
     * sounds and vibrates: the route alarms' Sound and Vibrate boxes don't apply to it.
     */
    private fun updateSound(context: Context) {
        if (!logic.ringing) {
            hush()
            return
        }
        val ringer = siren ?: AnchorSiren(context).also { siren = it }
        ringer.start(sound = true, vibrate = true)
        if (!ringer.isRinging) {
            // No alarm tone on this phone: beep instead.
            val sounder = alarms ?: NavAlarms(context.applicationContext).also { alarms = it }
            sounder.soundOn = true
            sounder.vibrateOn = false
            sounder.trigger(NavAlarm.ANCHOR)
        }
    }

    private fun hush() {
        siren?.stop()
        alarms?.clear(NavAlarm.ANCHOR)
    }

    /** What the dragging alarm says: where the boat is now, inside the circle again or not. */
    fun draggingText(context: Context, f: NavFormat): String {
        val r = anchor(context)?.radiusM
        val d = status?.distanceM
        val circle = r?.let { "the ${f.offset(it)} circle" } ?: "the circle"
        return when {
            d == null -> "The boat went outside $circle."
            r != null && d <= r -> "The boat went outside $circle. It's ${f.offset(d)} from the anchor now: check the anchor is holding."
            else -> "The boat is ${f.offset(d)} from the anchor, outside $circle."
        }
    }

    /** The watch service is going away: nothing is left to keep ringing. */
    fun stopSound() {
        siren?.stop()
    }

    private fun notifyListeners() = listeners.toList().forEach { it.anchorChanged() }

    private const val TAG = "AnchorMonitor"
    const val GPS_QUIET_MS = AnchorAlarmLogic.GPS_QUIET_MS
    /** A remembered fix this recent is checked against a newly set anchor. */
    private const val FRESH_FIX_MS = 10_000L
}
