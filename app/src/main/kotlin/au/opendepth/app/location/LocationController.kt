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
    private var listener: LocationListener? = null
    private val handler = Handler(Looper.getMainLooper())

    /** The phone's GPS and network positions are being asked for besides the fused ones. */
    private var rawProviders = false

    /** When the last position of any kind came in (elapsed realtime), or when listening began. */
    private var heardAt = 0L

    /**
     * Fused positions alone while they come; if they stop for [SILENT_MS]
     * (a phone whose fused provider stalls), the GPS and network ones are
     * asked for too, as before 1.5.8, until the GPS is switched off.
     */
    private val watchdog = object : Runnable {
        override fun run() {
            val active = listener ?: return
            if (!rawProviders && SystemClock.elapsedRealtime() - heardAt >= SILENT_MS) {
                Log.i(TAG, "No fused position for ${SILENT_MS / 1000} s: asking the GPS and network too")
                requestRaw(active)
                return
            }
            handler.postDelayed(this, WATCHDOG_MS)
        }
    }

    @SuppressLint("MissingPermission")
    fun start() {
        if (listener != null) return
        val activeListener = object : LocationListener {
            override fun onLocationChanged(location: Location) = offer(location)
            @Deprecated("Deprecated by Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }
        listener = activeListener
        rawProviders = false
        heardAt = SystemClock.elapsedRealtime()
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
        } else if (!requestRaw(activeListener)) {
            listener = null
            return
        }
        // The boat on the chart straight away from the newest recent position the phone has,
        // while the first fresh fix comes.
        accepted = null
        newestRecent()?.let { offer(it) }
    }

    /** Asks the phone's GPS (every second) and network positions; true if either could be asked. */
    @SuppressLint("MissingPermission")
    private fun requestRaw(active: LocationListener): Boolean {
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

    /** The last position passed on. */
    private var accepted: Location? = null

    /**
     * Passes [location] on unless a better one is still fresh: GPS, Wi-Fi and phone-mast
     * positions arrive mixed together, and a mast position can be kilometres out. So a rough
     * position never replaces a good recent one; it's only used while there's nothing better.
     */
    private fun offer(location: Location) {
        heardAt = SystemClock.elapsedRealtime()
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
    }

    companion object {
        private const val TAG = "SeaBathyLocation"
        /** How often the fused positions are checked for having stopped, ms. */
        const val WATCHDOG_MS = 5_000L
        /** No position for this long, ms, and the GPS and network are asked too. */
        const val SILENT_MS = 15_000L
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
    }
}
