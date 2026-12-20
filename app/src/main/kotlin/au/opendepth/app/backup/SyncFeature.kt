package au.opendepth.app.backup

import android.content.ContentResolver
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.widget.LinearLayout
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import au.opendepth.app.data.CatchRepository
import au.opendepth.app.data.CatchStore
import au.opendepth.app.data.SyncTombstones
import au.opendepth.app.data.WaypointRepository
import au.opendepth.app.data.WaypointStore
import au.opendepth.app.diagnostics.DiagnosticLog
import au.opendepth.app.track.TrackCodec
import au.opendepth.app.track.TrackRecorder
import au.opendepth.app.track.TrackSummary
import au.opendepth.app.ui.PanelDialogs
import au.opendepth.app.util.DisplayTime
import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.InputStream
import java.util.UUID

/**
 * Sync between the user's devices through their own cloud folder, without an account: the daily
 * backup's folder gets a "SeaBathy sync" folder where each device keeps its own file
 * ("device-<id>.json": its waypoints, catches and finished tracks, and what it deleted), plus the
 * photos and track points they name. Nothing goes through SeaBathy; the cloud app (Drive,
 * OneDrive…) moves the files between devices.
 *
 * Reading the other devices' files runs when the app comes back (at most every 10 minutes) and on
 * Sync now: listing and reading off the main thread with a time limit per file, the merge
 * ([SyncMerge]) off it too, and the result applied on the main thread once no waypoint or catch
 * editor is open. Writing this device's file is background work ([ExportWorker]) queued when the
 * app leaves the screen; it only reads the phone's data.
 */
class SyncFeature(
    private val context: Context,
    private val panels: PanelDialogs,
    private val preferences: SharedPreferences,
    private val scope: CoroutineScope,
    private val waypoints: WaypointStore,
    private val catches: CatchStore,
    private val photosDir: File,
    private val callbacks: Callbacks
) {
    interface Callbacks {
        /** A waypoint or catch editor is open: applying a sync waits until it closes. */
        fun isEditing(): Boolean
        /** The waypoints were replaced: draw, list, save and pass them to the 3D view again. */
        fun waypointsChanged()
        fun catchesChanged()
        /** Saved tracks were added, renamed or deleted ([removed]) by a sync. */
        fun tracksChanged(removed: Set<String>)
        fun toast(message: String)
    }

    private val tombstones = SyncTombstones(preferences)
    private val gson = Gson()
    /** Blocking reads of the folder run here, so a slow cloud file can be given up on. */
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var running: Job? = null
    /** Saved tracks changed since this device's file was last written, read off the main thread. */
    private var trackChanges = 0

    /** On, and a folder to sync through. */
    val isOn: Boolean get() = preferences.getBoolean(SyncKeys.ON, false) && folder() != null

    private fun folder(): String? = preferences.getString(AppBackup.KEY_FOLDER, null)

    // Running ------------------------------------------------------------------------------------

    /** The app came back: the other devices' changes are read, at most every 10 minutes. */
    fun onResume() {
        if (!isOn) return
        if (System.currentTimeMillis() - preferences.getLong(SyncKeys.LAST_TRY, 0L) < RESUME_GAP_MS) {
            refreshTrackChanges()
            return
        }
        syncNow(manual = false)
    }

    /** The app left the screen (after saving): this device's file is written if anything changed. */
    fun onStop() {
        if (!isOn) return
        val lastExport = preferences.getLong(SyncKeys.LAST_EXPORT, 0L)
        if (lastExport == 0L || SyncMerge.unsyncedCount(waypoints.all, catches.all, emptyList(), tombstones.all(), lastExport) > 0) {
            scheduleExport(context)
            return
        }
        // Tracks renamed or saved since: their list is read off the main thread.
        val app = context.applicationContext
        io.launch {
            val recording = TrackRecorder.activeId(app)
            if (TrackRecorder.store(app).summaries().any { it.id != recording && SyncMerge.trackTime(it) > lastExport }) scheduleExport(app)
        }
    }

    fun release() {
        running?.cancel()
        io.cancel()
    }

    /** Reads the other devices' files and merges them in, then writes this device's. */
    fun syncNow(manual: Boolean, done: (() -> Unit)? = null) {
        val folder = folder()
        if (!isOn || folder == null) return
        if (running?.isActive == true) {
            if (manual) callbacks.toast("Already syncing")
            return
        }
        preferences.edit().putLong(SyncKeys.LAST_TRY, System.currentTimeMillis()).apply()
        if (manual) callbacks.toast("Syncing…")
        running = scope.launch {
            val message = try {
                importFrom(Uri.parse(folder), manual)
            } catch (e: kotlinx.coroutines.CancellationException) {
                // The screen closed (turned, say): nothing to report, and nothing more to do here.
                throw e
            } catch (e: Exception) {
                DiagnosticLog.logError(TAG, "sync FAILED", e)
                if (manual) "Couldn't reach the sync folder. On a cloud drive, check the phone is online and try again" else null
            }
            // This device's file next, whatever came in.
            scheduleExport(context)
            refreshTrackChanges()
            message?.let(callbacks::toast)
            done?.invoke()
        }
    }

    /** One import; the words to show after it, or null. Main thread, suspending for the slow parts. */
    private suspend fun importFrom(tree: Uri, manual: Boolean): String? {
        val device = deviceId(preferences)
        val folder = withContext(Dispatchers.IO) { readFolder(tree, device) }
            ?: return if (manual) "Nothing from your other devices yet" else null
        val store = TrackRecorder.store(context)
        val recording = TrackRecorder.activeId(context)
        var result: SyncMerge.Result? = null
        var missed = 0
        for (attempt in 1..APPLY_TRIES) {
            // Never under an open editor: it would go on editing a waypoint or catch replaced here.
            while (callbacks.isEditing()) delay(EDITING_WAIT_MS)
            val before = fingerprint()
            val readAt = System.currentTimeMillis()
            val waypointList = waypoints.all.toList()
            val catchList = catches.all.toList()
            val (tracks, photos) = withContext(Dispatchers.IO) {
                store.summaries().filter { it.id != recording } to photosDir.list()?.toSet().orEmpty()
            }
            val local = SyncMerge.Local(
                device = device,
                waypoints = waypointList,
                catches = catchList,
                tracks = tracks,
                waypointsDeleted = tombstones.of(SyncTombstones.WAYPOINT),
                catchesDeleted = tombstones.of(SyncTombstones.CATCH),
                tracksDeleted = tombstones.of(SyncTombstones.TRACK),
                photos = photos
            )
            val lastImport = preferences.getLong(SyncKeys.LAST_IMPORT, 0L)
            val now = System.currentTimeMillis()
            val merged = withContext(Dispatchers.Default) { SyncMerge.merge(local, folder.devices, lastImport, now) }
            missed = withContext(Dispatchers.IO) {
                fetchPhotos(folder, merged.photosToFetch)
                val notFetched = applyTracks(folder, merged, store)
                if (folder.allRead) {
                    clearOldPhotos(folder, merged.photosReferenced, now)
                    clearOldTracks(folder, merged.tracksReferenced, recording, now)
                }
                notFetched
            }
            if (callbacks.isEditing() || fingerprint() != before) continue
            apply(merged, now, readAt)
            result = merged
            break
        }
        val r = result ?: return if (manual) "Changes were being made: sync again in a moment" else null
        saveSeen(folder)
        val newer = (if (folder.newer > 0) " A device uses a newer SeaBathy: update this one to sync with it." else "") +
            (if (folder.unreadable.isNotEmpty()) " ${plural(folder.unreadable.size, "device file")} in the sync folder can't be read: see Backup and restore." else "")
        // Tracks whose points couldn't be fetched didn't come in.
        val changes = (r.changes - missed).coerceAtLeast(0)
        return when {
            r.conflicts > 0 -> SyncMerge.conflictMessage(r) + newer
            changes > 0 -> "Synced: ${plural(changes, "change")} from your other devices" + newer
            manual -> when {
                folder.devices.isNotEmpty() -> "Synced: nothing new from your other devices"
                folder.unreadable.isEmpty() -> "No other devices in the sync folder yet"
                else -> "Nothing read from your other devices."
            } + newer
            newer.isNotEmpty() -> newer.trim()
            else -> null
        }
    }

    /**
     * The waypoints, catches and deletions as they are, to tell whether they changed while a merge
     * ran: a track deleted meanwhile changes the deletions, so the merge is done again without it.
     */
    private fun fingerprint(): Int =
        (au.opendepth.app.data.ContentHash.of(waypoints.all.toList(), gson) * 31 + au.opendepth.app.data.ContentHash.of(catches.all.toList(), gson)) * 31 +
            tombstones.all().hashCode()

    /** Puts a merge's result in place; [readAt] is when it read this device's records. Main thread. */
    private fun apply(r: SyncMerge.Result, now: Long, readAt: Long) {
        if (r.waypoints.changed) {
            waypoints.replaceAll(r.waypoints.items)
            callbacks.waypointsChanged()
        }
        if (r.catches.changed) {
            catches.replaceAll(r.catches.items)
            catches.save()
            callbacks.catchesChanged()
        }
        keepDeletions(SyncTombstones.WAYPOINT, r.waypoints.deleted, r.waypoints.items.map { it.id }.toSet(), now, readAt)
        keepDeletions(SyncTombstones.CATCH, r.catches.deleted, r.catches.items.map { it.id }.toSet(), now, readAt)
        keepDeletions(SyncTombstones.TRACK, r.tracks.deleted, r.tracks.items.map { it.id }.toSet(), now, readAt)
        // Photos of records another device deleted, unless something here still shows them.
        val gone = r.waypoints.removed.flatMap { w -> w.photos.orEmpty().map { it.file } } + r.catches.removed.mapNotNull { it.photo }
        if (gone.isNotEmpty()) {
            val kept = waypoints.all.flatMap { w -> w.photos.orEmpty().map { it.file } }.toSet() + catches.all.mapNotNull { it.photo }
            val files = gone.filter { it !in kept && SyncFile.isSafeFileName(it) }.map { File(photosDir, it) }
            io.launch { files.forEach { it.delete() } }
        }
        preferences.edit().putLong(SyncKeys.LAST_IMPORT, now).apply()
    }

    /** The merge's deletions, plus any made here that it didn't bring back or that came after it read (see [SyncMerge.keptDeletions]). */
    private fun keepDeletions(kind: String, merged: Map<String, Long>, alive: Set<String>, now: Long, readAt: Long) {
        tombstones.replace(kind, SyncMerge.keptDeletions(merged, tombstones.of(kind), alive, readAt), now)
    }

    /** What is in the sync folder: the other devices' files, read, and the photos and track files. */
    private class Folder(
        val tree: Uri,
        val photosDirId: String?,
        val tracksDirId: String?,
        val devices: List<SyncDeviceFile>,
        /** Every device file was read: none damaged, too new or too slow. */
        val allRead: Boolean,
        val newer: Int,
        val photos: List<Child>,
        val tracks: Map<String, Child>,
        /** Device files that can't be used, by the id in their name: listed, not dropped unsaid. */
        val unreadable: Map<String, SyncFile.Found.Unreadable> = emptyMap()
    )

    private suspend fun readFolder(tree: Uri, device: String): Folder? {
        val resolver = context.contentResolver
        val root = DocumentsContract.getTreeDocumentId(tree)
        val top = timed(LIST_TIMEOUT_MS) { listChildren(resolver, tree, root) } ?: error("couldn't list the folder")
        val dir = top.firstOrNull { it.isDir && it.name == SyncFile.DIR } ?: return null
        val children = timed(LIST_TIMEOUT_MS) { listChildren(resolver, tree, dir.id) } ?: error("couldn't list the sync folder")
        val devices = ArrayList<SyncDeviceFile>()
        val unreadable = LinkedHashMap<String, SyncFile.Found.Unreadable>()
        var allRead = true
        var newer = 0
        for (child in children) {
            val id = SyncFile.deviceIdOf(child.name) ?: continue
            if (id == device || child.isDir) continue
            val text = if (child.size > MAX_DEVICE_FILE) null else timed(FILE_TIMEOUT_MS) {
                resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, child.id))?.use { readCapped(it, MAX_DEVICE_FILE) }
            }
            val read = text?.let { SyncFile.decode(String(it, Charsets.UTF_8)) }
            when (val found = SyncFile.found(id, read, device)) {
                is SyncFile.Found.Device -> {
                    if ((read as? SyncFile.Read.Ok)?.file?.device != id) DiagnosticLog.log(TAG, "a device file names another device inside: read as the one its name says")
                    devices += found.file
                }
                is SyncFile.Found.Newer -> { newer++; allRead = false }
                is SyncFile.Found.Unreadable -> {
                    allRead = false
                    unreadable[id] = found
                    DiagnosticLog.log(TAG, "a device file can't be used: ${found.reason}")
                }
            }
        }
        val photosDir = children.firstOrNull { it.isDir && it.name == SyncFile.PHOTOS }
        val tracksDir = children.firstOrNull { it.isDir && it.name == SyncFile.TRACKS }
        val photos = photosDir?.let { timed(LIST_TIMEOUT_MS) { listChildren(resolver, tree, it.id) } }
        val tracks = tracksDir?.let { timed(LIST_TIMEOUT_MS) { listChildren(resolver, tree, it.id) } }
        return Folder(
            tree, photosDir?.id, tracksDir?.id, devices,
            allRead = allRead && (photosDir == null || photos != null),
            newer = newer,
            photos = photos.orEmpty(),
            tracks = tracks.orEmpty().filter { !it.isDir }.associateBy { it.name },
            unreadable = unreadable
        )
    }

    /** Copies the photos the merged records show into the phone's photos folder. */
    private suspend fun fetchPhotos(folder: Folder, wanted: Set<String>) {
        if (wanted.isEmpty()) return
        val resolver = context.contentResolver
        val byName = folder.photos.associateBy { it.name }
        for (name in wanted) {
            val child = byName[name] ?: continue
            if (!SyncFile.isSafeFileName(name) || child.size > MAX_PHOTO) continue
            val bytes = timed(FILE_TIMEOUT_MS) {
                resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(folder.tree, child.id))?.use { readCapped(it, MAX_PHOTO) }
            } ?: continue
            if (!isJpeg(bytes)) continue
            runCatching {
                photosDir.mkdirs()
                val target = File(photosDir, name)
                if (target.exists()) return@runCatching
                val part = File(photosDir, "$name.part")
                part.writeBytes(bytes)
                if (!part.renameTo(target)) part.delete()
            }.onFailure { DiagnosticLog.logError(TAG, "saving a synced photo FAILED", it) }
        }
    }

    /**
     * Adds, renames and deletes saved tracks as merged; the number of new tracks whose points
     * couldn't be fetched (missing, too big or too slow). Off the main thread: [store] is thread-safe.
     */
    private suspend fun applyTracks(folder: Folder, r: SyncMerge.Result, store: au.opendepth.app.track.TrackStore): Int {
        var changed = false
        var missed = 0
        val removed = HashSet<String>()
        val resolver = context.contentResolver
        for (summary in r.tracksToFetch) {
            val child = folder.tracks["${summary.id}.csv"]?.takeIf { it.size <= MAX_TRACK_FILE }
            val bytes = child?.let {
                timed(FILE_TIMEOUT_MS) {
                    resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(folder.tree, it.id))?.use { s -> readCapped(s, MAX_TRACK_FILE) }
                }
            }
            if (bytes == null) {
                missed++
                continue
            }
            val points = TrackCodec.parse(String(bytes, Charsets.UTF_8))
            if (store.addSynced(summary, points)) changed = true else if (store.summary(summary.id) == null) missed++
        }
        val fetched = r.tracksToFetch.map { it.id }.toSet()
        r.tracks.incoming.filter { it.id !in fetched }.forEach { if (store.renameSynced(it)) changed = true }
        for (t in r.tracks.removed) {
            val at = r.tracks.deleted[t.id] ?: continue
            if (store.deleteSynced(t.id, at)) {
                changed = true
                removed += t.id
            }
        }
        if (changed) withContext(Dispatchers.Main) { callbacks.tracksChanged(removed) }
        return missed
    }

    /** Remote photos no device's records show any more, and more than 30 days old, are deleted. */
    private fun clearOldPhotos(folder: Folder, referenced: Set<String>, now: Long) {
        val resolver = context.contentResolver
        for (child in folder.photos) {
            if (child.isDir || child.name in referenced || child.name.startsWith(SyncFile.UNFINISHED)) continue
            if (child.modified <= 0L || now - child.modified < PHOTO_KEEP_MS) continue
            runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(folder.tree, child.id)) }
        }
    }

    /** Track points no device's tracks name any more (deleted everywhere), more than 30 days old, are deleted. */
    private fun clearOldTracks(folder: Folder, referenced: Set<String>, recording: String?, now: Long) {
        val resolver = context.contentResolver
        for ((name, child) in folder.tracks) {
            if (!name.endsWith(".csv")) continue
            val id = name.removeSuffix(".csv")
            if (id in referenced || id == recording || name.startsWith(SyncFile.UNFINISHED)) continue
            if (child.modified <= 0L || now - child.modified < PHOTO_KEEP_MS) continue
            runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(folder.tree, child.id)) }
        }
    }

    private fun saveSeen(folder: Folder) {
        val before = seen().associateBy { it.id }
        val o = JsonObject()
        folder.devices.forEach { f ->
            o.add(f.device, JsonObject().apply {
                addProperty("name", f.deviceName)
                addProperty("written", f.written)
            })
        }
        // Listed with why, under the name it had (or its file's), so it can be seen and forgotten.
        folder.unreadable.forEach { (id, u) ->
            if (o.has(id)) return@forEach
            o.add(id, JsonObject().apply {
                addProperty("name", u.name ?: before[id]?.name ?: SyncFile.fileName(id))
                addProperty("written", u.written.takeIf { it > 0L } ?: before[id]?.written ?: 0L)
                addProperty("problem", u.reason)
            })
        }
        preferences.edit().putString(SyncKeys.SEEN, o.toString()).apply()
    }

    private suspend fun <T> timed(ms: Long, block: () -> T?): T? {
        val job = io.async { runCatching(block).onFailure { DiagnosticLog.logError(TAG, "reading the sync folder", it) }.getOrNull() }
        return withTimeoutOrNull(ms) { job.await() } ?: run {
            job.cancel()
            null
        }
    }

    // Counting -------------------------------------------------------------------------------------

    /** Changes made here not yet in this device's sync file; 0 when sync is off. Main thread. */
    fun unsyncedCount(): Int {
        if (!isOn) return 0
        val lastExport = preferences.getLong(SyncKeys.LAST_EXPORT, 0L)
        return SyncMerge.unsyncedCount(waypoints.all, catches.all, emptyList(), tombstones.all(), lastExport) + trackChanges
    }

    private fun refreshTrackChanges() {
        if (!isOn) return
        scope.launch {
            val lastExport = preferences.getLong(SyncKeys.LAST_EXPORT, 0L)
            trackChanges = withContext(Dispatchers.IO) {
                val recording = TrackRecorder.activeId(context)
                TrackRecorder.store(context).summaries().count { it.id != recording && SyncMerge.trackTime(it) > lastExport }
            }
        }
    }

    // Settings ----------------------------------------------------------------------------------

    /**
     * Backup and restore's sync section. [pickFolder] asks for a folder and turns sync on once
     * one is picked; [reopen] draws the panel again.
     */
    fun addSection(body: LinearLayout, pickFolder: () -> Unit, reopen: () -> Unit) {
        body.addView(panels.sectionHeader("SYNC WITH YOUR OTHER DEVICES"))
        val on = isOn
        panels.addRow(body, panels.row("Sync waypoints, catches and tracks", if (on) status() else "Off: uses the daily backup folder") {
            when {
                on -> panels.confirm(
                    "Turn sync off?",
                    "This device stops reading and writing the sync folder. Its file stays there for your other devices.",
                    confirmLabel = "Turn off"
                ) {
                    preferences.edit().putBoolean(SyncKeys.ON, false).apply()
                    reopen()
                }
                folder() == null -> pickFolder()
                else -> {
                    turnOn()
                    reopen()
                }
            }
        })
        if (on) {
            panels.addRow(body, panels.row("Sync now", "Read your other devices' changes and save this device's") {
                syncNow(manual = true) { reopen() }
            })
            panels.addRow(body, panels.row("This device's name", deviceName(preferences)) { rename(reopen) })
        }
        body.addView(panels.caption(
            "Each device keeps its own file in the folder's \"${SyncFile.DIR}\" folder. The newest change wins. " +
                "Nothing goes through SeaBathy; your cloud app moves the files.",
            topPaddingDp = 4
        ))
        if (!on) return
        seen().forEach { (id, name, written, problem) ->
            val saved = if (written > 0L) "Last saved ${stamp(written)}" else null
            val line = listOfNotNull(problem?.let { "Can't be read: $it" }, saved, "Forget this device").joinToString(" · ")
            panels.addRow(body, panels.row(name, line) {
                panels.confirm(
                    "Forget $name?",
                    "Its file is deleted from the sync folder. What this device already has from it stays. If it syncs again, it comes back.",
                    confirmLabel = "Forget"
                ) { forget(id, reopen) }
            })
        }
    }

    /** Turns sync on (a folder is set) and syncs at once. */
    fun turnOn() {
        deviceId(preferences)
        preferences.edit().putBoolean(SyncKeys.ON, true).apply()
        syncNow(manual = true)
    }

    private fun status(): String {
        val others = seen().size
        val last = preferences.getLong(SyncKeys.LAST_IMPORT, 0L)
        val unsynced = unsyncedCount()
        return buildList {
            add("On")
            add(if (others == 1) "1 other device" else "$others other devices")
            add(if (last > 0) "last synced ${stamp(last)}" else "not synced yet")
            if (unsynced > 0) add("${plural(unsynced, "change")} not synced yet")
        }.joinToString(" · ")
    }

    private fun stamp(ms: Long): String {
        val today = DisplayTime.format("yyyy-MM-dd", System.currentTimeMillis())
        return if (DisplayTime.format("yyyy-MM-dd", ms) == today) DisplayTime.format("HH:mm", ms)
        else DisplayTime.format("d MMM HH:mm", ms)
    }

    /** A device in the sync folder at the last sync; [problem] says why its file can't be read. */
    private data class Seen(val id: String, val name: String, val written: Long, val problem: String?)

    /** The other devices seen at the last sync, newest first. */
    private fun seen(): List<Seen> {
        val o = runCatching { JsonParser.parseString(preferences.getString(SyncKeys.SEEN, null) ?: "{}").asJsonObject }.getOrNull()
            ?: return emptyList()
        return o.entrySet().mapNotNull { (id, v) ->
            runCatching {
                val e = v.asJsonObject
                Seen(id, e.get("name")?.asString ?: "Device", e.get("written")?.asLong ?: 0L, e.get("problem")?.asString)
            }.getOrNull()
        }.sortedByDescending { it.written }
    }

    private fun rename(reopen: () -> Unit) {
        val body = panels.body()
        val input = panels.input {
            setText(deviceName(preferences))
            setSingleLine(true)
            hint = "Device name"
            selectAll()
        }
        panels.addRow(body, input)
        body.addView(panels.caption("Your other devices list this device by this name.", topPaddingDp = 0))
        lateinit var dialog: android.app.Dialog
        dialog = panels.showPanel("This device's name", body, actionLabel = "Save", onAction = {
            val name = input.text.toString().trim().take(SyncFile.NAME_MAX)
            if (name.isEmpty()) {
                input.error = "Enter a name"
            } else {
                preferences.edit().putString(SyncKeys.DEVICE_NAME, name).apply()
                scheduleExport(context)
                dialog.dismiss()
                reopen()
            }
        })
        input.requestFocus()
    }

    private fun forget(id: String, reopen: () -> Unit) {
        val folder = folder() ?: return
        scope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    val tree = Uri.parse(folder)
                    val resolver = context.contentResolver
                    val dir = listChildren(resolver, tree, DocumentsContract.getTreeDocumentId(tree))
                        .firstOrNull { it.isDir && it.name == SyncFile.DIR } ?: return@runCatching
                    listChildren(resolver, tree, dir.id).filter { it.name == SyncFile.fileName(id) }.forEach {
                        DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, it.id))
                    }
                }.isSuccess
            }
            if (ok) {
                val o = runCatching { JsonParser.parseString(preferences.getString(SyncKeys.SEEN, null) ?: "{}").asJsonObject }.getOrNull() ?: JsonObject()
                o.remove(id)
                preferences.edit().putString(SyncKeys.SEEN, o.toString()).apply()
            } else {
                callbacks.toast("Couldn't reach the sync folder")
            }
            reopen()
        }
    }

    /** The background work that writes this device's file; see [exportNow]. */
    class ExportWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
        override fun doWork(): Result {
            exportNow(applicationContext)
            // Never a failure: one is logged, and leaving the app again tries again.
            return Result.success()
        }
    }

    /** A file or folder in the sync folder. */
    internal class Child(val id: String, val name: String, val isDir: Boolean, val modified: Long, val size: Long)

    companion object {
        private const val TAG = "Sync"
        private const val WORK = "sync-export"
        private const val RESUME_GAP_MS = 10 * 60 * 1000L
        private const val EDITING_WAIT_MS = 2_000L
        private const val APPLY_TRIES = 3
        private const val LIST_TIMEOUT_MS = 20_000L
        private const val FILE_TIMEOUT_MS = 30_000L
        private const val MAX_DEVICE_FILE = 20L * 1024 * 1024
        private const val MAX_TRACK_FILE = 20L * 1024 * 1024
        /** A photo bigger than this isn't taken from the folder. */
        private const val MAX_PHOTO = 10L * 1024 * 1024
        private const val PHOTO_KEEP_MS = 30L * 24 * 60 * 60 * 1000
        private const val UNFINISHED_KEEP_MS = 24L * 60 * 60 * 1000

        fun plural(n: Int, word: String) = if (n == 1) "1 $word" else "$n ${word}s"

        /** This device's id for sync, made the first time it is asked for. */
        fun deviceId(prefs: SharedPreferences): String {
            prefs.getString(SyncKeys.DEVICE_ID, null)?.takeIf(SyncFile::isSafeId)?.let { return it }
            val id = UUID.randomUUID().toString()
            prefs.edit().putString(SyncKeys.DEVICE_ID, id).apply()
            return id
        }

        fun deviceName(prefs: SharedPreferences): String =
            prefs.getString(SyncKeys.DEVICE_NAME, null)?.ifBlank { null }
                ?: (Build.MODEL?.trim()?.ifBlank { null } ?: "Android device").take(SyncFile.NAME_MAX)

        /**
         * The tag on this device's daily backups while sync is on (the first 6 characters of its
         * id), so two devices sharing the folder never replace or prune each other's; null when off.
         */
        fun backupTag(prefs: SharedPreferences): String? {
            if (!prefs.getBoolean(SyncKeys.ON, false)) return null
            return tagOf(deviceId(prefs))
        }

        /** This device's backup tag whether sync is on or not; null if it never had a sync id. */
        fun deviceTag(prefs: SharedPreferences): String? =
            prefs.getString(SyncKeys.DEVICE_ID, null)?.takeIf(SyncFile::isSafeId)?.let(::tagOf)

        private fun tagOf(id: String): String? = id.filter { it.isLetterOrDigit() }.take(6).takeIf { it.length == 6 }

        /** Queues [exportNow] as background work: it finishes even once the app has left the screen. */
        fun scheduleExport(context: Context) {
            runCatching {
                WorkManager.getInstance(context).enqueueUniqueWork(
                    WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, OneTimeWorkRequest.Builder(ExportWorker::class.java).build()
                )
            }.onFailure { DiagnosticLog.logError(TAG, "couldn't start writing the sync file", it) }
        }

        /**
         * Writes this device's file, and the photos and finished tracks it names that aren't in the
         * folder yet. Reads the phone's data and changes none of it but the sync times. Off the main thread.
         */
        fun exportNow(context: Context) {
            val prefs = context.getSharedPreferences(au.opendepth.app.MainActivity.PREFERENCES_NAME, Context.MODE_PRIVATE)
            if (!prefs.getBoolean(SyncKeys.ON, false)) return
            val folder = prefs.getString(AppBackup.KEY_FOLDER, null) ?: return
            val resolver = context.contentResolver
            runCatching {
                val now = System.currentTimeMillis()
                val gson = Gson()
                val device = deviceId(prefs)
                val store = TrackRecorder.store(context)
                val file = SyncMerge.exportFile(
                    device = device,
                    deviceName = deviceName(prefs),
                    now = now,
                    waypoints = WaypointRepository(prefs, gson).load(),
                    catches = CatchRepository(prefs, gson).load(),
                    tracks = store.summaries(),
                    deleted = SyncTombstones(prefs).all(),
                    recordingTrackId = TrackRecorder.activeId(context),
                    hasPoints = { t -> store.file(t.id).let { it.isFile && it.length() <= MAX_TRACK_FILE } }
                )
                val tree = Uri.parse(folder)
                val root = DocumentsContract.getTreeDocumentId(tree)
                val dir = findOrMakeDir(resolver, tree, root, SyncFile.DIR)
                val children = listChildren(resolver, tree, dir)
                clearUnfinished(resolver, tree, children, now)

                // Photos and track points first, so a device reading the new file finds them.
                val photosDir = File(context.filesDir, "photos")
                val photoNames = (file.waypoints.flatMap { w -> w.photos.orEmpty().map { it.file } } + file.catches.mapNotNull { it.photo })
                    .filter(SyncFile::isSafeFileName).toSet()
                if (photoNames.isNotEmpty()) {
                    val photos = findOrMakeDir(resolver, tree, dir, SyncFile.PHOTOS)
                    val there = listChildren(resolver, tree, photos)
                    clearUnfinished(resolver, tree, there, now)
                    val have = there.map { it.name }.toSet()
                    for (name in photoNames - have) {
                        val local = File(photosDir, name).takeIf { it.isFile } ?: continue
                        runCatching { writeDocument(resolver, tree, photos, name, "image/jpeg", null) { out -> local.inputStream().use { it.copyTo(out) } } }
                            .onFailure { DiagnosticLog.logError(TAG, "copying a photo to the sync folder FAILED", it) }
                    }
                }
                if (file.tracks.isNotEmpty()) {
                    val tracks = findOrMakeDir(resolver, tree, dir, SyncFile.TRACKS)
                    val there = listChildren(resolver, tree, tracks)
                    clearUnfinished(resolver, tree, there, now)
                    val have = there.map { it.name }.toSet()
                    for (t in file.tracks) {
                        val name = "${t.id}.csv"
                        if (name in have) continue
                        val local = store.file(t.id).takeIf { it.isFile } ?: continue
                        // Finished tracks never change: written once, by whichever device has it first.
                        runCatching { writeDocument(resolver, tree, tracks, name, "text/csv", null) { out -> local.inputStream().use { it.copyTo(out) } } }
                            .onFailure { DiagnosticLog.logError(TAG, "copying a track to the sync folder FAILED", it) }
                    }
                }

                val name = SyncFile.fileName(device)
                val bytes = SyncFile.encode(file).toByteArray(Charsets.UTF_8)
                writeDocument(resolver, tree, dir, name, "application/json", children.filter { it.name == name }) { it.write(bytes) }
                prefs.edit().putLong(SyncKeys.LAST_EXPORT, now).apply()
                DiagnosticLog.log(TAG, "sync file saved")
            }.onFailure { DiagnosticLog.logError(TAG, "saving the sync file FAILED", it) }
        }

        /**
         * Writes [name] in folder [parent]: under an unfinished name first, then renamed over
         * [existing] once whole, so no device ever reads half a file. A folder whose files can't be
         * renamed gets it written straight over the existing one.
         */
        private fun writeDocument(
            resolver: ContentResolver,
            tree: Uri,
            parent: String,
            name: String,
            mime: String,
            existing: List<Child>?,
            write: (java.io.OutputStream) -> Unit
        ) {
            val parentUri = DocumentsContract.buildDocumentUriUsingTree(tree, parent)
            fun writeTo(target: Uri, mode: String = "w") {
                try {
                    resolver.openOutputStream(target, mode)?.use(write) ?: error("no stream")
                } catch (e: Exception) {
                    if (mode == "w") runCatching { DocumentsContract.deleteDocument(resolver, target) }
                    throw e
                }
            }
            val doc = DocumentsContract.createDocument(resolver, parentUri, mime, SyncFile.UNFINISHED + name) ?: error("couldn't create $name")
            if (BackupFeature.canRename(resolver, doc)) {
                writeTo(doc)
                existing.orEmpty().forEach { runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, it.id)) } }
                val renamed = runCatching { DocumentsContract.renameDocument(resolver, doc, name) }.getOrNull()
                if (renamed != null) return
                runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                writeTo(DocumentsContract.createDocument(resolver, parentUri, mime, name) ?: error("couldn't create $name"))
            } else {
                runCatching { DocumentsContract.deleteDocument(resolver, doc) }
                val old = existing?.firstOrNull()
                if (old != null) writeTo(DocumentsContract.buildDocumentUriUsingTree(tree, old.id), "wt")
                else writeTo(DocumentsContract.createDocument(resolver, parentUri, mime, name) ?: error("couldn't create $name"))
            }
        }

        /** Files left unfinished (an app closed part way) more than a day ago are deleted. */
        private fun clearUnfinished(resolver: ContentResolver, tree: Uri, children: List<Child>, now: Long) {
            children.filter { it.name.startsWith(SyncFile.UNFINISHED) && it.modified > 0L && now - it.modified > UNFINISHED_KEEP_MS }
                .forEach { runCatching { DocumentsContract.deleteDocument(resolver, DocumentsContract.buildDocumentUriUsingTree(tree, it.id)) } }
        }

        private fun findOrMakeDir(resolver: ContentResolver, tree: Uri, parent: String, name: String): String {
            listChildren(resolver, tree, parent).firstOrNull { it.isDir && it.name == name }?.let { return it.id }
            val made = DocumentsContract.createDocument(
                resolver, DocumentsContract.buildDocumentUriUsingTree(tree, parent), DocumentsContract.Document.MIME_TYPE_DIR, name
            ) ?: error("couldn't make $name")
            return DocumentsContract.getDocumentId(made)
        }

        internal fun listChildren(resolver: ContentResolver, tree: Uri, parent: String): List<Child> {
            val out = ArrayList<Child>()
            val uri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parent)
            val columns = arrayOf(
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE,
                DocumentsContract.Document.COLUMN_LAST_MODIFIED,
                DocumentsContract.Document.COLUMN_SIZE
            )
            resolver.query(uri, columns, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    out += Child(
                        id = id,
                        name = name,
                        isDir = c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR,
                        modified = if (c.isNull(3)) 0L else c.getLong(3),
                        size = if (c.isNull(4)) 0L else c.getLong(4)
                    )
                }
            } ?: error("couldn't list the folder")
            return out
        }

        /** Up to [max] bytes; null when there are more. */
        private fun readCapped(input: InputStream, max: Long): ByteArray? {
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(64 * 1024)
            var total = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                total += n
                if (total > max) return null
                out.write(buffer, 0, n)
            }
            return out.toByteArray()
        }

        internal fun isJpeg(bytes: ByteArray): Boolean =
            bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
    }
}
