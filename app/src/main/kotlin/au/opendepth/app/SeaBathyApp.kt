package au.opendepth.app

import android.app.Application
import android.content.Context
import au.opendepth.app.backup.AppBackup
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.util.DisplayTime
import au.opendepth.app.util.NetworkGate

/** Restores a backup chosen before the restart, before anything reads the settings. */
class SeaBathyApp : Application() {
    override fun onCreate() {
        super.onCreate()
        // First: a start by the alert check or a restarted track or anchor watch logs too, and so does the restore below.
        DiagnosticLog.init(this)
        runCatching {
            if (AppBackup.applyPending(getSharedPreferences(MainActivity.PREFERENCES_NAME, Context.MODE_PRIVATE), filesDir)) {
                DiagnosticLog.log(TAG, "restored the backup chosen before the restart")
                // The chart opens where the backup was made: its place is read from the restored settings.
                getSharedPreferences(MainActivity.CAMERA_PREFERENCES_NAME, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }.onFailure { DiagnosticLog.logError(TAG, "restoring the backup FAILED", it) }
        // After the restore, which may bring a zone; the alert check runs in this process too.
        runCatching { DisplayTime.load(getSharedPreferences(MainActivity.PREFERENCES_NAME, Context.MODE_PRIVATE)) }
        // The offline test (if on and not yet ended), before the download service or alert job asks.
        runCatching { NetworkGate.load(getSharedPreferences(MainActivity.PREFERENCES_NAME, Context.MODE_PRIVATE)) }
    }

    private companion object {
        const val TAG = "Backup"
    }
}
