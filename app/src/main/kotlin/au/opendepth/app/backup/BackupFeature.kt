package au.opendepth.app.backup

import android.app.Dialog
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import au.opendepth.app.BuildConfig
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.nav.AnchorMonitor
import au.opendepth.app.track.TrackRecorder
import au.opendepth.app.ui.PanelDialogs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Settings → Backup and restore: save everything to a file, restore it, and
 * a daily backup to a folder the user picks (any the phone can save to,
 * including cloud drives such as Google Drive or OneDrive, through Android's
 * own file picker; the app never sees an account or password).
 */
class BackupFeature(
    private val activity: ComponentActivity,
    private val panels: PanelDialogs,
    private val preferences: SharedPreferences,
    private val toast: (String) -> Unit
) {
    private var dialog: Dialog? = null

    /** Sync between devices, which uses the same folder: its section is drawn in this panel. */
    var sync: SyncFeature? = null
    /** A folder is being picked to turn sync on. */
    private var syncAfterPick = false

    private val saveFile = activity.registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) backUpTo(uri)
    }

    private val openFile = activity.registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) restoreFrom(uri)
    }

    private val pickFolder = activity.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val forSync = syncAfterPick
        syncAfterPick = false
        if (uri == null) return@registerForActivityResult
        runCatching {
            activity.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }.onFailure {
            toast("That folder can't be saved to: pick another")
            return@registerForActivityResult
        }
        preferences.edit().putString(AppBackup.KEY_FOLDER, uri.toString()).putLong(AppBackup.KEY_LAST, 0L).apply()
        schedule(activity.applicationContext, force = true)
        toast("Daily backup on: the first one is being saved now")
        if (forSync) sync?.turnOn()
        show()
    }

    fun show() {
        dialog?.dismiss()
        val body = panels.body()
        body.addView(panels.caption(
            "A backup holds your waypoints and their photos, routes, tracks and settings. Map files and downloads " +
                "(surveys, chart packs, tides, sea conditions) aren't included: load or download them again.",
            topPaddingDp = 0
        ))
        panels.addRow(body, panels.row("Back up now", "Save a backup file where you choose") {
            saveFile.launch("SeaBathy-backup-${day(System.currentTimeMillis())}.zip")
        })
        panels.addRow(body, panels.row("Restore a backup", "From a SeaBathy backup file (phone or Desktop)") {
            openFile.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
        })
        val folder = preferences.getString(AppBackup.KEY_FOLDER, null)
        val last = preferences.getLong(AppBackup.KEY_LAST, 0L)
        panels.addRow(body, panels.row(
            "Daily backup",
            if (folder == null) "Off: pick a folder (Google Drive, OneDrive, SD card…) to turn it on"
            else "On, to ${folderName(folder)}" + if (last > 0) " · last ${day(last)}" else ""
        ) {
            syncAfterPick = false
            pickFolder.launch(null)
        })
        if (folder != null) {
            val syncing = sync?.isOn == true
            panels.addRow(body, panels.row("Turn daily backup off", "Backups already saved stay in the folder" + if (syncing) ". Sync stops too" else "") {
                runCatching { activity.contentResolver.releasePersistableUriPermission(Uri.parse(folder), Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) }
                // Sync uses the same folder: it stops too, and isn't turned back on by a folder picked later.
                preferences.edit().remove(AppBackup.KEY_FOLDER).remove(AppBackup.KEY_LAST).putBoolean(SyncKeys.ON, false).apply()
                show()
            })
        }
        body.addView(panels.caption("The daily backup keeps the newest $KEEP in the folder, saved when you leave the app.", topPaddingDp = 4))
        sync?.addSection(
            body,
            pickFolder = {
                syncAfterPick = true
                pickFolder.launch(null)
            },
            reopen = { if (dialog?.isShowing == true) show() }
        )
        dialog = panels.showPanel("Backup and restore", body)
    }

    /** Called when the app goes to the background: a daily backup, if one is due. */
    fun onStop() {
        if (preferences.getString(AppBackup.KEY_FOLDER, null) == null) return
        if (System.currentTimeMillis() - preferences.getLong(AppBackup.KEY_LAST, 0L) < DAY_MS) return
        schedule(activity.applicationContext, force = false)
    }

    private fun backUpTo(uri: Uri) {
        Thread {
            val ok = runCatching {
                activity.contentResolver.openOutputStream(uri)?.use { AppBackup.write(preferences, activity.filesDir, it, BuildConfig.VERSION_NAME) }
                    ?: error("no stream")
            }.onFailure { DiagnosticLog.logError(TAG, "backup FAILED", it) }.isSuccess
            activity.runOnUiThread { toast(if (ok) "Backup saved" else "Couldn't save the backup") }
        }.start()
    }

    private fun restoreFrom(uri: Uri) {
        // Off the main thread: a backup on a cloud drive is downloaded while it is read.
        toast("Reading the backup…")
        Thread {
            // It is copied in to be checked: one bigger than the phone's free space is turned away first.
            val size = runCatching {
                activity.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null
                }
            }.getOrNull()
            val noRoom = size != null && size > activity.filesDir.usableSpace
            val read = if (noRoom) null else runCatching {
                val input = activity.contentResolver.openInputStream(uri) ?: error("no stream")
                input.use { AppBackup.stage(it, activity.filesDir) }
            }.onFailure { DiagnosticLog.logError(TAG, "reading backup FAILED", it) }
            val summary = read?.getOrNull()
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) {
                    AppBackup.discardStaged(activity.filesDir)
                } else if (noRoom) {
                    toast("There isn't room on the phone to read that file")
                } else if (read == null || read.isFailure) {
                    toast("Couldn't read that file. On a cloud drive, check the phone is online and try again")
                } else if (summary == null) {
                    toast("That isn't a SeaBathy backup")
                } else {
                    confirmRestore(summary)
                }
            }
        }.start()
    }

    /**
     * Asks before restoring. Only Restore makes the checked backup the one applied at the next
     * start; Cancel, Back or the screen closing drop it, so a refused backup can never come back.
     */
    private fun confirmRestore(summary: AppBackup.Summary) {
        fun count(n: Int, what: String) = "$n $what${if (n == 1) "" else "s"}"
        val catches = if (summary.catches == 1) "1 catch" else "${summary.catches} catches"
        val what = count(summary.waypoints, "waypoint") + ", " + count(summary.routes, "route") +
            (if (summary.app == "android") ", " + count(summary.tracks, "track") + ", " + count(summary.photos, "photo") + ", " + catches else "")
        val restored = if (summary.app == "desktop") {
            "A SeaBathy Desktop backup from ${day(summary.createdMillis)}: $what. They are added to the ones on this phone. The app restarts."
        } else {
            "From ${day(summary.createdMillis)}: $what, and settings. This replaces the waypoints, routes, tracks, catches and settings on this phone. The app restarts."
        }
        // The live anchor isn't in backups: a set anchor is kept through the restore.
        val anchorSet = runCatching { AnchorMonitor.isWatching(activity) }.getOrDefault(false)
        // Nor is the track being recorded: its points so far are kept, and it carries on after the restart.
        val recordingId = runCatching { TrackRecorder.activeId(activity) }.getOrNull()
        var message = if (anchorSet) "$restored The anchor alarm stays set." else restored
        if (recordingId != null && summary.app == "android") message += " The track being recorded is kept and carries on."
        if (sync?.isOn == true) message += " With sync on, newer changes from your other devices come back at the next sync."
        var confirmed = false
        val confirm = panels.confirm("Restore this backup?", message, confirmLabel = "Restore", destructive = summary.app != "desktop", onConfirm = {
            confirmed = true
            // Read again: recording may have been stopped or started while the question was up.
            val recording = runCatching { TrackRecorder.activeId(activity) }.getOrNull()
            if (AppBackup.commitStaged(activity.filesDir, recording)) {
                dialog?.dismiss()
                restart()
            } else {
                toast("Couldn't restore the backup: pick it again")
            }
        })
        confirm.setOnDismissListener { if (!confirmed) AppBackup.discardStaged(activity.filesDir) }
    }

    /** Restarts the app; [AppBackup.applyPending] runs first thing at the next start. */
    private fun restart() {
        val intent = activity.packageManager.getLaunchIntentForPackage(activity.packageName) ?: return
        activity.startActivity(Intent.makeRestartActivityTask(intent.component))
        Runtime.getRuntime().exit(0)
    }

    private fun folderName(uri: String): String =
        runCatching { DocumentsContract.getTreeDocumentId(Uri.parse(uri)).substringAfterLast(':').ifEmpty { "the chosen folder" } }
            .getOrDefault("the chosen folder")

    /** The background work [schedule] runs: one daily backup. */
    class BackupWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
        override fun doWork(): Result {
            autoBackup(applicationContext, inputData.getBoolean(KEY_FORCE, false))
            // Never a failure: one is logged, and leaving the app again tries again.
            return Result.success()
        }
    }

    companion object {
        private const val TAG = "Backup"
        private const val DAY_MS = 24 * 60 * 60 * 1000L
        private const val KEEP = 5
        private const val PREFIX = "SeaBathy-backup-"
        /** A daily backup is written under this name until it is complete: never counted as a backup. */
        private const val UNFINISHED = "SeaBathy-unfinished-backup-"
        private const val WORK = "daily-backup"
        /** The work input saying the backup is forced (see [autoBackup]). */
        internal const val KEY_FORCE = "force"

        private fun day(millis: Long) = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(millis))

        /**
         * Runs [autoBackup] as background work: Android keeps the app running until the backup is
         * saved, even once the app has left the screen, and only one runs at a time. A forced one
         * (a folder just picked) runs after any already under way; a daily one isn't added while
         * one is waiting or running.
         */
        private fun schedule(context: Context, force: Boolean) {
            runCatching {
                val request = OneTimeWorkRequest.Builder(BackupWorker::class.java)
                    .setInputData(Data.Builder().putBoolean(KEY_FORCE, force).build())
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(
                    WORK,
                    if (force) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
                    request
                )
            }.onFailure { DiagnosticLog.logError(TAG, "couldn't start the daily backup", it) }
        }

        /** What a daily backup does with the documents already in the folder (their ids). */
        internal class FolderPlan(
            /** Today's earlier one: replaced once the new one is complete. */
            val replace: List<String>,
            /** Older backups past the newest [KEEP], deleted once the new one is saved. */
            val prune: List<String>,
            /** Backups cut short before (the app was closed part way): never a backup, deleted first. */
            val leftovers: List<String>
        )

        /** "SeaBathy-backup-2026-12-13-a1b2c3.zip": a device's daily backup while sync is on, and its tag. */
        private val TAGGED = Regex("""\d{4}-\d{2}-\d{2}-([A-Za-z0-9]{6})\.zip""")

        /** The device tag in a backup's name (after the prefix), or null for an untagged one. */
        private fun tagIn(rest: String): String? = TAGGED.matchEntire(rest)?.groupValues?.get(1)

        /** Today's daily backup's name; with sync on it carries this device's [tag]. */
        internal fun backupName(millis: Long, tag: String?): String = "$PREFIX${day(millis)}${tag?.let { "-$it" }.orEmpty()}.zip"

        /**
         * [children] are the folder's documents as (id, name); [name] is today's backup's name.
         * With a device [tag] (sync on) only this device's tagged backups are managed: untagged
         * ones may be another phone's without sync, so they are left alone. Without one (sync off)
         * the untagged ones are, and those this device tagged while sync was on ([pastTag]), so
         * they don't stay for ever. So two phones sharing the folder never prune each other's
         * backups. (SeaBathy Desktop's are named "SeaBathy-Desktop-backup-", never touched here.)
         */
        internal fun planFolder(children: List<Pair<String, String>>, name: String, tag: String? = null, pastTag: String? = null): FolderPlan {
            fun managed(rest: String): Boolean {
                val t = tagIn(rest)
                return if (tag != null) t == tag else t == null || (pastTag != null && t == pastTag)
            }
            val backups = children.filter { it.second.startsWith(PREFIX) && it.second.endsWith(".zip") }
            val unfinished = children.filter { it.second.startsWith(UNFINISHED) }
            val mine = backups.filter { managed(it.second.removePrefix(PREFIX)) }
            return FolderPlan(
                replace = mine.filter { it.second == name }.map { it.first },
                prune = mine.filter { it.second != name }
                    .sortedWith(compareByDescending<Pair<String, String>> { it.second.removePrefix(PREFIX).take(10) }.thenByDescending { it.second })
                    .drop(KEEP - 1).map { it.first },
                leftovers = unfinished.filter { managed(it.second.removePrefix(UNFINISHED)) }.map { it.first }
            )
        }

        /** The name the backup called [name] is written under until it is complete. */
        internal fun unfinishedName(name: String): String = UNFINISHED + name.removePrefix(PREFIX)

        /** Saves a backup into the chosen folder and keeps only the newest [KEEP]. Off the main thread. */
        fun autoBackup(context: Context, force: Boolean) {
            val prefs = context.getSharedPreferences(au.opendepth.app.MainActivity.PREFERENCES_NAME, Context.MODE_PRIVATE)
            val folder = prefs.getString(AppBackup.KEY_FOLDER, null) ?: return
            val now = System.currentTimeMillis()
            if (!force && now - prefs.getLong(AppBackup.KEY_LAST, 0L) < DAY_MS) return
            val resolver = context.contentResolver
            runCatching {
                val tree = Uri.parse(folder)
                val treeId = DocumentsContract.getTreeDocumentId(tree)
                val parent = DocumentsContract.buildDocumentUriUsingTree(tree, treeId)
                val tag = SyncFeature.backupTag(prefs)
                val name = backupName(now, tag)
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, treeId)
                val found = mutableListOf<Pair<String, String>>()
                resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val n = c.getString(1) ?: continue
                        found += c.getString(0) to n
                    }
                }
                fun delete(id: String) = DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, id))
                val plan = planFolder(found, name, tag, SyncFeature.deviceTag(prefs))
                plan.leftovers.forEach { runCatching { delete(it) } }
                // A write that fails takes its part-written file with it.
                fun writeTo(target: Uri) {
                    try {
                        resolver.openOutputStream(target)?.use { AppBackup.write(prefs, context.filesDir, it, BuildConfig.VERSION_NAME, now) } ?: error("no stream")
                    } catch (e: Exception) {
                        runCatching { DocumentsContract.deleteDocument(resolver, target) }
                        throw e
                    }
                }
                // Written under a name that isn't a backup's until it is complete, so one cut short
                // (the app closed part way) never passes for a backup, and today's earlier one stays
                // until the new one is whole.
                val doc = DocumentsContract.createDocument(resolver, parent, "application/zip", unfinishedName(name))
                    ?: error("couldn't create a backup file")
                if (!canRename(resolver, doc)) {
                    // A folder whose files can't be renamed: written straight under its own name, as before.
                    runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                    plan.replace.forEach { delete(it) }
                    writeTo(DocumentsContract.createDocument(resolver, parent, "application/zip", name) ?: error("couldn't create $name"))
                } else {
                    writeTo(doc)
                    // Today's replaces any made earlier today.
                    plan.replace.forEach { delete(it) }
                    val renamed = runCatching { DocumentsContract.renameDocument(resolver, doc, name) }
                        .onFailure { DiagnosticLog.logError(TAG, "naming the daily backup FAILED", it) }
                        .getOrNull()
                    if (renamed == null) {
                        // The folder said it could rename, but didn't: written again under its own
                        // name, as before, rather than left to be cleared as unfinished next time.
                        runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                        writeTo(DocumentsContract.createDocument(resolver, parent, "application/zip", name) ?: error("couldn't create $name"))
                    }
                }
                prefs.edit().putLong(AppBackup.KEY_LAST, now).apply()
                plan.prune.forEach { delete(it) }
                DiagnosticLog.log(TAG, "daily backup saved")
            }.onFailure { DiagnosticLog.logError(TAG, "daily backup FAILED", it) }
        }

        /** Whether the folder's provider can rename [doc]. */
        internal fun canRename(resolver: ContentResolver, doc: Uri): Boolean = runCatching {
            resolver.query(doc, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { c ->
                c.moveToFirst() && (c.getInt(0) and DocumentsContract.Document.FLAG_SUPPORTS_RENAME) != 0
            }
        }.getOrNull() == true
    }
}
