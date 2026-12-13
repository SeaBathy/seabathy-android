package au.opendepth.app.download

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager

/**
 * Keeps the phone awake for an offline download with the screen off. A foreground service alone
 * doesn't stop the CPU sleeping, and then the download's pace, retry and "waiting for signal"
 * pauses only move on when something else wakes the phone. Also keeps Wi-Fi out of its power
 * saving while the download runs.
 *
 * [keepAwake] takes the locks, or extends them; [release] lets them go. The wake lock always has a
 * time limit ([WAKE_LOCK_TIMEOUT_MS]), so a download that stops reporting can't hold it for ever.
 */
internal class DownloadLocks(context: Context) {

    private val wakeLock: PowerManager.WakeLock? = runCatching {
        context.getSystemService(PowerManager::class.java)
            ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SeaBathy:offlineDownload")
            ?.apply { setReferenceCounted(false) }
    }.getOrNull()

    private val wifiLock: WifiManager.WifiLock? = runCatching {
        context.applicationContext.getSystemService(WifiManager::class.java)
            ?.createWifiLock(wifiLockMode(), "SeaBathy:offlineDownload")
            ?.apply { setReferenceCounted(false) }
    }.getOrNull()

    /** Takes the locks, or pushes the wake lock's time limit on again if already held. */
    fun keepAwake() {
        // Not reference counted, so acquiring again only restarts the time limit.
        runCatching { wakeLock?.acquire(WAKE_LOCK_TIMEOUT_MS) }
        runCatching { wifiLock?.let { if (!it.isHeld) it.acquire() } }
    }

    fun release() {
        runCatching { wakeLock?.let { if (it.isHeld) it.release() } }
        runCatching { wifiLock?.let { if (it.isHeld) it.release() } }
    }

    private companion object {
        /**
         * Longer than any quiet spell in a running download (a 15-minute wait for signal, a
         * server's 2-minute "slow down"), each of which is followed by a [keepAwake].
         */
        const val WAKE_LOCK_TIMEOUT_MS = 20 * 60_000L

        /**
         * High-performance mode keeps Wi-Fi fully on with the screen off. From Android 14 it is
         * replaced by the low-latency mode, which helps only while the app is on screen, so that
         * is asked for directly there.
         */
        @Suppress("DEPRECATION")
        fun wifiLockMode(): Int =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
    }
}
