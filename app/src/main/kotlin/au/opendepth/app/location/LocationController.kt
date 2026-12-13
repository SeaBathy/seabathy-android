package au.opendepth.app.location

import android.annotation.SuppressLint
import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

class LocationController(
    private val context: Context,
    private val onLocation: (Location) -> Unit
) {
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    /** The fused positions' listener; set while listening, even on a phone without fused positions. */
    private var listener: LocationListener? = null
    /** The phone's GPS and network positions' listener, while those are asked for. */
    private var rawListener: LocationListener? = null
    private val handler = Handler(Looper.getMainLooper())

    /** The phone's GPS and network positions are being asked for besides the fused ones. */
    private var rawProviders = false

    /** When the last fused position came in (elapsed realtime), or when listening began. */
    private var fusedAt = 0L

    /** Since when fused positions have come without a pause of over [STEADY_GAP_MS]. */
    private var fusedSteadySince = 0L

    /** When the GPS and network were last dropped (elapsed realtime), or [NOT_DROPPED]. */
    private var rawDroppedAt = NOT_DROPPED

    /**
     * Fused positions alone while they come; if they stop for [SILENT_MS]
     * (a phone whose fused provider stalls, or no signal under a hardtop), the
     * GPS and network ones are asked for too, as before 1.5.8. Once fused ones
     * have come steadily again for [RECOVERED_MS], those are dropped: kept on,
     * every fix came twice and the network was asked every few seconds for the
     * rest of the session. If fused ones stop again as soon as they're dropped,
     * they stay until the GPS is switched off ([reliesOnRaw]).
     */
    private val watchdog = object : Runnable {
        override fun run() {
            if (listener == null) return
            val now = SystemClock.elapsedRealtime()
            when (fallback(now, rawProviders, fusedAt, fusedSteadySince)) {
                Fallback.ADD_RAW -> {
                    Log.i(TAG, "No fused position for ${SILENT_MS / 1000} s: asking the GPS and network too")
                    requestRaw()
                    // Fused positions stopped as soon as these were dropped: on this phone they seem
                    // to come only while these are asked too, so these stay (and the watchdog stops)
                    // rather than positions stopping for 15 s every minute or so.
                    if (reliesOnRaw(rawDroppedAt, fusedAt)) {
                        Log.i(TAG, "Fused positions stopped once the GPS and network were dropped: keeping them")
                        return
                    }
                }
                Fallback.DROP_RAW -> {
                    Log.i(TAG, "Fused positions steady again: no longer asking the GPS and network")
                    removeRaw()
                    rawDroppedAt = now
                }
                Fallback.KEEP -> Unit
            }
            handler.postDelayed(this, WATCHDOG_MS)
        }
    }

    /** What the watchdog does about the GPS and network positions. */
    enum class Fallback { KEEP, ADD_RAW, DROP_RAW }

    private fun listenerFor(onFix: (Location) -> Unit): LocationListener = object : LocationListener {
        override fun onLocationChanged(location: Location) = onFix(location)
        @Deprecated("Deprecated by Android")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
        override fun onProviderEnabled(provider: String) = Unit
        override fun onProviderDisabled(provider: String) = Unit
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (listener != null) return
        val activeListener = listenerFor { location ->
            val now = SystemClock.elapsedRealtime()
            fusedSteadySince = steadySince(fusedSteadySince, fusedAt, now)
            fusedAt = now
            offer(location)
        }
        listener = activeListener
        rawProviders = false
        val now = SystemClock.elapsedRealtime()
        fusedAt = now
        fusedSteadySince = now
        rawDroppedAt = NOT_DROPPED
        var fused = false
        // Android's fused location (Android 12 on): GPS, Wi-Fi and phone masts together, so a
        // position comes in seconds indoors or under a roof, not minutes. It runs the GPS itself,
        // so asking the GPS and the network as well only woke the phone three times as often and
        // set it scanning for Wi-Fi every few seconds: they're asked only if it falls silent.
        if (android.os.Build.VERSION.SDK_INT >= 31 && LocationManager.FUSED_PROVIDER in locationManager.allProviders) {
            runCatching {
                // Asked for at high accuracy, or it answers with a rough phone-mast position.
                // Every second even when still: the anchor alarm treats silence as lost GPS.
                val request = android.location.LocationRequest.Builder(1_000L)
                    .setQuality(android.location.LocationRequest.QUALITY_HIGH_ACCURACY)
                    .build()
                locationManager.requestLocationUpdates(LocationManager.FUSED_PROVIDER, request, context.mainExecutor, activeListener)
                fused = true
            }.onFailure { Log.w(TAG, "Fused provider unavailable", it) }
        }
        if (fused) {
            handler.postDelayed(watchdog, WATCHDOG_MS)
        } else if (!requestRaw()) {
            removeRaw()
            listener = null
            return
        }
        // The boat on the chart straight away from the newest recent position the phone has,
        // while the first fresh fix comes.
        accepted = null
        newestRecent()?.let { offer(it) }
    }

    /**
     * Asks the phone's GPS (every second) and network positions, on their own listener so they
     * can be dropped again without the fused ones; true if either could be asked.
     */
    @SuppressLint("MissingPermission")
    private fun requestRaw(): Boolean {
        val active = rawListener ?: listenerFor { offer(it) }.also { rawListener = it }
        rawProviders = true
        var registered = false
        runCatching {
            // Every second even when still: the anchor alarm treats silence as lost GPS.
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, active)
            registered = true
        }.onFailure { Log.w(TAG, "GPS provider unavailable", it) }
        runCatching {
            locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 3_000L, 5f, active)
            registered = true
        }.onFailure { Log.w(TAG, "Network provider unavailable", it) }
        return registered
    }

    /** Stops asking the phone's GPS and network positions (the fused ones carry on). */
    private fun removeRaw() {
        rawListener?.let { raw ->
            runCatching { locationManager.removeUpdates(raw) }
                .onFailure { Log.w(TAG, "Unable to remove GPS and network updates", it) }
        }
        rawListener = null
        rawProviders = false
    }

    /** The last position passed on. */
    private var accepted: Location? = null

    /**
     * Passes [location] on unless a better one is still fresh: GPS, Wi-Fi and phone-mast
     * positions arrive mixed together, and a mast position can be kilometres out. So a rough
     * position never replaces a good recent one; it's only used while there's nothing better.
     */
    private fun offer(location: Location) {
        if (!shouldUse(accepted?.let { it.accuracyOrRough() to it.time }, location.accuracyOrRough(), location.time)) return
        accepted = location
        onLocation(location)
    }

    private fun Location.accuracyOrRough(): Float = if (hasAccuracy()) accuracy else ROUGH_M

    /** The newest position any provider remembers, if it's from the last few minutes. */
    @SuppressLint("MissingPermission")
    private fun newestRecent(): Location? = runCatching {
        locationManager.getProviders(true)
            .mapNotNull { runCatching { locationManager.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }
            ?.takeIf { System.currentTimeMillis() - it.time < RECENT_MS }
    }.getOrNull()

    /** Location is switched on in Android's settings. */
    val isLocationOn: Boolean
        get() = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 28) locationManager.isLocationEnabled
            else locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) || locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }.getOrDefault(true)

    fun stop() {
        handler.removeCallbacks(watchdog)
        listener?.let { active ->
            runCatching { locationManager.removeUpdates(active) }
                .onFailure { Log.w(TAG, "Unable to remove location updates", it) }
        }
        listener = null
        removeRaw()
    }

    companion object {
        private const val TAG = "SeaBathyLocation"
        /** How often the fused positions are checked for having stopped, ms. */
        const val WATCHDOG_MS = 5_000L
        /** No fused position for this long, ms, and the GPS and network are asked too. */
        const val SILENT_MS = 15_000L
        /** Fused positions this far apart, ms, or closer, count as coming steadily. */
        const val STEADY_GAP_MS = 5_000L
        /** Fused positions steady again for this long, ms, and the GPS and network are dropped. */
        const val RECOVERED_MS = 30_000L
        /** A remembered position this recent is shown while the first fresh fix comes. */
        const val RECENT_MS = 5 * 60_000L
        /** A position this accurate (metres) is always used. */
        const val GOOD_M = 50f
        /** Taken as the accuracy of a position that doesn't say. */
        const val ROUGH_M = 500f
        /** A good position counts as fresh this long: nothing worse replaces it meanwhile. */
        const val FRESH_MS = 30_000L

        /**
         * Whether a new position (its accuracy in metres and time) should replace the last one
         * used ([last]: accuracy and time, or null). Pure, unit-tested.
         */
        fun shouldUse(last: Pair<Float, Long>?, accuracy: Float, time: Long): Boolean {
            if (last == null || accuracy <= GOOD_M) return true
            val (lastAccuracy, lastTime) = last
            // As good as, or better than, what's shown: use it.
            if (accuracy <= lastAccuracy * 1.5f) return true
            // Worse: only once what's shown has gone stale.
            return time - lastTime > FRESH_MS
        }

        /**
         * When fused positions began coming steadily, after one arrives at [now] (elapsed
         * realtime, ms): the last came at [lastAt], within [STEADY_GAP_MS], and the run since
         * [since] goes on; after a longer pause a new run starts now. Pure, unit-tested.
         */
        fun steadySince(since: Long, lastAt: Long, now: Long): Long =
            if (now - lastAt > STEADY_GAP_MS) now else since

        /**
         * The watchdog's decision at [now] (elapsed realtime, ms). Fused positions silent since
         * [fusedAt] for [SILENT_MS]: the GPS and network are asked too. With those on ([rawOn]),
         * fused positions coming again, steadily since [steadySince] for [RECOVERED_MS]: they're
         * dropped. Pure, unit-tested.
         */
        fun fallback(now: Long, rawOn: Boolean, fusedAt: Long, steadySince: Long): Fallback = when {
            !rawOn -> if (now - fusedAt >= SILENT_MS) Fallback.ADD_RAW else Fallback.KEEP
            now - fusedAt <= STEADY_GAP_MS && now - steadySince >= RECOVERED_MS -> Fallback.DROP_RAW
            else -> Fallback.KEEP
        }

        /** The GPS and network haven't been dropped since listening began. */
        const val NOT_DROPPED = -1L

        /**
         * True when fused positions, silent again, stopped within [RECOVERED_MS] of the GPS
         * and network being dropped at [droppedAt] ([NOT_DROPPED]: never); the last came at
         * [fusedAt]. Then they seem to come only while those are asked too (fed by the same
         * GPS), so those are kept until the GPS is switched off instead of being dropped and
         * asked again every minute or so, with no position for 15 s each time. After a silence
         * long after the drop (under a hardtop again) they're dropped again as usual once fused
         * positions are back. Pure, unit-tested.
         */
        fun reliesOnRaw(droppedAt: Long, fusedAt: Long): Boolean =
            droppedAt != NOT_DROPPED && fusedAt - droppedAt < RECOVERED_MS
    }
}
