package au.opendepth.app.track

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import au.opendepth.app.MainActivity
import au.opendepth.app.R
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavSettingsRepository

/**
 * Records the track with the screen off or another app in front: a
 * location foreground service, with a notification showing the distance
 * so far and Pause and Stop buttons. Paused, it stays in the foreground
 * (Android won't let a location service start again from the background)
 * with the GPS off.
 */
class TrackRecordingService : Service() {

    private lateinit var locationManager: LocationManager
    private lateinit var notificationManager: NotificationManager
    private var listener: LocationListener? = null
    private var lastNotifiedAt = 0L
    /** Whether the notification shows the recording paused; null before it is first shown. */
    private var shownPaused: Boolean? = null
    /** Paused or resumed from the app or the notification: the GPS and the notification follow. */
    private val recorderListener = TrackRecorder.Listener { followPause() }

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(LOCATION_SERVICE) as LocationManager
        notificationManager = getSystemService(NotificationManager::class.java)
        notificationManager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Track recording", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown while SeaBathy records a track"
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            runCatching { notificationManager.cancel(PAUSED_ID) }
            // Not filed (storage full?): it carries on recording rather than lose the track.
            if (TrackRecorder.stop(this) !is TrackRecorder.StopResult.Failed || !isRunning) {
                stopSelf()
                return START_NOT_STICKY
            }
            return START_STICKY
        }
        when (intent?.action) {
            ACTION_PAUSE -> TrackRecorder.pause(this)
            ACTION_RESUME -> TrackRecorder.resume(this)
        }
        if (isRunning && (intent?.action == ACTION_PAUSE || intent?.action == ACTION_RESUME)) {
            followPause()
            return START_STICKY
        }
        // Restarted by Android after the recording was stopped, or location was taken away.
        if (!TrackRecorder.isRecording(this) || !hasLocationPermission()) {
            // Started with startForegroundService, so to the foreground first (Android stops an
            // app whose service stops before that), then straight out again.
            runCatching {
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            }
            stopSelf()
            return START_NOT_STICKY
        }
        val started = runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        }.onFailure { DiagnosticLog.logError(TAG, "couldn't start recording in the foreground", it) }.isSuccess
        if (!started) {
            // Android wouldn't let it record in the background (restarted while SeaBathy was closed):
            // said so, rather than the track silently stopping. Opening SeaBathy picks it up again.
            runCatching { notificationManager.notify(PAUSED_ID, pausedNotification()) }
            stopSelf()
            return START_NOT_STICKY
        }
        isRunning = true
        // Recording again: a "paused" notice from earlier no longer applies.
        runCatching { notificationManager.cancel(PAUSED_ID) }
        TrackRecorder.addListener(recorderListener)
        // Restarted while paused: in the foreground with the paused notification, and no GPS.
        shownPaused = TrackRecorder.isPaused(this)
        if (shownPaused == true) stopUpdates() else startUpdates()
        return START_STICKY
    }

    /** Turns the GPS off while paused and on again after, and says so in the notification. */
    private fun followPause() {
        if (!isRunning || !TrackRecorder.isRecording(this)) return
        val paused = TrackRecorder.isPaused(this)
        if (paused) stopUpdates() else startUpdates()
        if (paused != shownPaused) {
            shownPaused = paused
            runCatching { notificationManager.notify(NOTIFICATION_ID, notification()) }
        }
    }

    private fun stopUpdates() {
        listener?.let { runCatching { locationManager.removeUpdates(it) } }
        listener = null
    }

    @SuppressLint("MissingPermission")
    private fun startUpdates() {
        if (listener != null) return
        val active = object : LocationListener {
            override fun onLocationChanged(location: Location) {
                TrackRecorder.onFix(this@TrackRecordingService, location)
                // The notification's distance, at most every 30 s.
                val now = SystemClock.elapsedRealtime()
                if (now - lastNotifiedAt > NOTIFY_EVERY_MS) {
                    lastNotifiedAt = now
                    runCatching { notificationManager.notify(NOTIFICATION_ID, notification()) }
                }
            }
            @Deprecated("Deprecated by Android")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = Unit
            override fun onProviderDisabled(provider: String) = Unit
        }
        runCatching {
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, UPDATE_MS, 0f, active)
            listener = active
        }.onFailure { DiagnosticLog.logError(TAG, "GPS unavailable for track recording", it) }
    }

    override fun onDestroy() {
        TrackRecorder.removeListener(recorderListener)
        stopUpdates()
        isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun notification(): Notification {
        val units = NavSettingsRepository(getSharedPreferences(MainActivity.PREFERENCES_NAME, MODE_PRIVATE)).load().units
        val distance = NavFormat(units).distance(TrackRecorder.distanceM(this) / METRES_PER_NM)
        val paused = TrackRecorder.isPaused(this)
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, TrackRecordingService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_anchor_line)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
        if (paused) {
            builder.setContentTitle("Track paused · $distance")
                .setContentText("Nothing is recorded until you resume")
                .setShowWhen(false)
                .addAction(0, "Resume", action(ACTION_RESUME, 4))
        } else {
            builder.setContentTitle("Recording track")
                .setContentText("$distance so far")
                .setWhen(TrackRecorder.startedMillis(this))
                .setUsesChronometer(true)
                .addAction(0, "Pause", action(ACTION_PAUSE, 3))
        }
        return builder.addAction(0, "Stop and save", stop).build()
    }

    private fun action(name: String, requestCode: Int): PendingIntent = PendingIntent.getService(
        this,
        requestCode,
        Intent(this, TrackRecordingService::class.java).apply { action = name },
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun pausedNotification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            2,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_anchor_line)
            .setContentTitle("Track recording paused")
            .setContentText("Android stopped it in the background. Tap to open SeaBathy and carry on recording.")
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setContentIntent(open)
            .build()
    }

    companion object {
        /** Takes down the "Track recording paused" notice: the recording was stopped and saved. */
        fun cancelPausedNotice(context: android.content.Context) {
            runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(PAUSED_ID) }
        }

        /** True while the service is recording in this process. */
        @Volatile
        var isRunning = false
            private set

        private const val TAG = "TrackRecordingService"
        private const val CHANNEL_ID = "track_recording"
        private const val NOTIFICATION_ID = 4102
        private const val PAUSED_ID = 4107
        private const val ACTION_STOP = "au.opendepth.app.track.ACTION_STOP"
        private const val ACTION_PAUSE = "au.opendepth.app.track.ACTION_PAUSE"
        private const val ACTION_RESUME = "au.opendepth.app.track.ACTION_RESUME"
        private const val UPDATE_MS = 2_000L
        private const val NOTIFY_EVERY_MS = 30_000L
        private const val METRES_PER_NM = 1852.0
    }
}
