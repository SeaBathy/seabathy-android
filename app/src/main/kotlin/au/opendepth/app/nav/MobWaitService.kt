package au.opendepth.app.nav

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import au.opendepth.app.MainActivity
import au.opendepth.app.R
import au.opendepth.app.diagnostics.DiagnosticLog

/**
 * Keeps the GPS at full rate while a man overboard waits for its first fix, even after the power
 * button locks the phone. It listens to nothing itself: being a location foreground service is
 * what lets the screen's own GPS carry on. Started from the man overboard button (SeaBathy is in
 * front then, so Android allows it) and stopped as soon as the mark is down or given up.
 */
class MobWaitService : Service() {

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Started with startForegroundService: Android stops the app if this doesn't go to the
        // foreground, even when it is no longer wanted, so it always does first, then stops if so.
        val manager = getSystemService(NotificationManager::class.java)
        // Tried even without location allowed: before Android 14 it goes, and from 14 the refusal
        // still counts as an answer, so either way Android doesn't stop the app; it then stops.
        val started = runCatching {
            manager?.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Man overboard", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Shown while a man overboard mark waits for a GPS fix"
                }
            )
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        }.onFailure { DiagnosticLog.logError(TAG, "couldn't keep the GPS on for the man overboard", it) }.isSuccess
        inForeground = started
        if (!started || !wanted || !hasLocationPermission()) {
            if (started) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            inForeground = false
            stopSelf()
        }
        // Not restarted by Android: after the app was closed there is no mark waiting any more.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        inForeground = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun notification(): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply { flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_anchor_line)
            .setContentTitle("Man overboard")
            .setContentText("Keeping the GPS on for the man overboard mark. Tap to open SeaBathy.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val TAG = "MobWaitService"
        private const val CHANNEL_ID = "mob_wait"
        private const val NOTIFICATION_ID = 4106

        // Both only touched on the main thread (the man overboard calls and the service's own).
        /** Whether a man overboard still wants the GPS kept on. */
        private var wanted = false
        /** Whether the service has gone to the foreground and not yet stopped. */
        private var inForeground = false

        /** Called with SeaBathy in front (the man overboard button), so Android lets it start. */
        fun start(context: Context) {
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
            wanted = true
            if (inForeground) return
            runCatching { ContextCompat.startForegroundService(context, Intent(context, MobWaitService::class.java)) }
                .onFailure {
                    wanted = false
                    DiagnosticLog.logError(TAG, "couldn't start the man overboard GPS service", it)
                }
        }

        /**
         * No longer needed. If the service is still starting it isn't stopped here (Android would stop
         * the app for that): it goes to the foreground, finds it isn't wanted, and stops itself.
         */
        fun stop(context: Context) {
            wanted = false
            if (inForeground) {
                inForeground = false
                runCatching { context.stopService(Intent(context, MobWaitService::class.java)) }
            }
        }
    }
}
