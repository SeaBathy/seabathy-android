package au.opendepth.app.backup

import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * One file with everything the user made: waypoints, routes, tracks,
 * waypoint photos and settings. Map files (surveys, chart packs) and
 * downloads that can be fetched again (tides, sea conditions) are left out:
 * they are big, and the layer list points at this phone's own copies.
 *
 * The file is a zip: [MANIFEST] holds the settings and a summary, and the
 * folders in [DIRS] are copied in as they are. A backup from SeaBathy
 * Desktop holds only its waypoints and routes, which are added to the
 * phone's own.
 */
object AppBackup {

    const val FORMAT = 1
    const val MANIFEST = "seabathy-backup.json"
    /** Folders under the app's files folder that go into a backup. */
    val DIRS = listOf("tracks", "photos")
    const val KEY_FOLDER = "backup_folder_uri"
    const val KEY_LAST = "backup_last_millis"
    const val KEY_WAYPOINTS = "wpts"
    const val KEY_ROUTES = "saved_routes"
    /** The catch log (CatchRepository's key): counted for the restore summary. */
    const val KEY_CATCHES = "catches"
    /** A backup checked by [stage], waiting for the user to confirm it. Never restored by itself. */
    private const val CANDIDATE = "restore-candidate.zip"
    /** A confirmed restore (see [commitStaged]): applied at the next start. */
    private const val PENDING = "restore-confirmed.zip"
    /** Before 1.5.3 a checked backup waited here even when the restore was cancelled: only deleted now. */
    private const val OLD_PENDING = "restore-pending.zip"
    /** The backup's folders are unpacked here first, so a restore that fails part way changes nothing. */
    private const val UNPACK_DIR = "restore-unpack"
    /** Left when a confirmed restore couldn't be applied, for the app to say so (see [takeRestoreFailed]). */
    private const val FAILED_FLAG = "restore-failed"
    /** Names the track being recorded when a restore was confirmed (see [commitStaged]): its points are kept. */
    private const val KEEP_TRACK = "restore-keep-track"
    /** That track's points, set aside while the backup's tracks are swapped in, then put back. */
    private const val LIVE_TRACK = "restore-live-track.csv"
    /** The folder in [DIRS] that holds tracks, as TrackStore keeps them ("<id>.csv"). */
    private const val TRACKS_DIR = "tracks"
    /** How every zip starts (a local file header): a file that doesn't is never a backup. */
    private val ZIP_START = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

    /**
     * Settings that point at this phone's own files and folders, or are only a cache, and the
     * live state of the moment (the anchor alarm, the route being followed): a restore keeps the
     * phone's own, so it can't set an old anchor or drop the one that is set. The names match
     * AnchorRepository and NavigationController. The last anchor radius is a preference and goes in.
     */
    private val SKIP = setOf(
        "overlay_layers_v2", "mbt_layers", "conditions_preview", KEY_FOLDER, KEY_LAST,
        "anchor_lat", "anchor_lng", "anchor_radius_m", "anchor_set_millis",
        "nav_active_points", "nav_active_target", "nav_active_name",
        // The offline test is this phone's, for now: a restore never turns it on.
        au.opendepth.app.util.NetworkGate.KEY_UNTIL
    ) +
        // Sync between devices is this phone's own: a backup never carries its device id, so a
        // restore on another phone can't pass for this one, and its deletions and times stay.
        SyncKeys.ALL

    /** What a backup holds; [catches] is 0 for a backup made before the catch log (or by SeaBathy Desktop). */
    class Summary(val app: String, val createdMillis: Long, val waypoints: Int, val routes: Int, val tracks: Int, val photos: Int, val catches: Int = 0)

    private val gson = Gson()

    fun write(prefs: SharedPreferences, filesDir: File, out: OutputStream, appVersion: String, nowMillis: Long = System.currentTimeMillis()) {
        val settings = JsonObject()
        for ((key, value) in prefs.all) {
            if (key in SKIP || value == null) continue
            val entry = JsonObject()
            when (value) {
                is String -> { entry.addProperty("t", "s"); entry.addProperty("v", value) }
                is Boolean -> { entry.addProperty("t", "b"); entry.addProperty("v", value) }
                is Int -> { entry.addProperty("t", "i"); entry.addProperty("v", value) }
                is Long -> { entry.addProperty("t", "l"); entry.addProperty("v", value) }
                is Float -> { entry.addProperty("t", "f"); entry.addProperty("v", value) }
                is Set<*> -> { entry.addProperty("t", "set"); entry.add("v", JsonArray().apply { value.forEach { add(it.toString()) } }) }
                else -> continue
            }
            settings.add(key, entry)
        }
        val files = DIRS.flatMap { dir -> File(filesDir, dir).listFiles()?.filter { it.isFile }?.map { "$dir/${it.name}" to it } ?: emptyList() }
        val manifest = JsonObject().apply {
            addProperty("format", FORMAT)
            addProperty("app", "android")
            addProperty("appVersion", appVersion)
            addProperty("created", nowMillis)
            add("settings", settings)
            addProperty("waypoints", count(prefs.getString(KEY_WAYPOINTS, null)))
            addProperty("routes", count(prefs.getString(KEY_ROUTES, null)))
            addProperty("tracks", files.count { it.first.startsWith("tracks/") && it.first.endsWith(".csv") })
            addProperty("photos", files.count { it.first.startsWith("photos/") })
            addProperty("catches", count(prefs.getString(KEY_CATCHES, null)))
        }
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry(MANIFEST))
            zip.write(gson.toJson(manifest).toByteArray())
            zip.closeEntry()
            for ((name, file) in files) {
                zip.putNextEntry(ZipEntry(name))
                file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    /**
     * Checks [input] is a SeaBathy backup and keeps a copy for the user to confirm; null when it
     * isn't one. Nothing is restored until [commitStaged]; [discardStaged] drops it. Throws when
     * the file can't be read or copied (a cloud drive dropping out, the phone full), leaving no
     * part copy behind.
     */
    fun stage(input: InputStream, filesDir: File): Summary? {
        // Anything that isn't a zip (a video picked by mistake) is turned away from its first
        // bytes, before it is copied in.
        val stream = BufferedInputStream(input)
        stream.mark(ZIP_START.size)
        val start = ByteArray(ZIP_START.size)
        var read = 0
        while (read < start.size) {
            val n = stream.read(start, read, start.size - read)
            if (n < 0) break
            read += n
        }
        if (read < start.size || !start.contentEquals(ZIP_START)) return null
        stream.reset()
        val candidate = File(filesDir, CANDIDATE)
        val temp = File(filesDir, "$CANDIDATE.tmp")
        try {
            temp.outputStream().use { stream.copyTo(it) }
        } catch (e: Exception) {
            temp.delete()
            throw e
        }
        val summary = runCatching { summarise(temp) }.getOrNull()
        if (summary == null) {
            temp.delete()
            return null
        }
        candidate.delete()
        if (!temp.renameTo(candidate)) {
            temp.delete()
            return null
        }
        return summary
    }

    /**
     * The user confirmed the restore: the checked backup is applied at the next start. False if there is none.
     * [recordingTrackId] names the track being recorded, if one is: its points are kept through the restore,
     * like the anchor, rather than replaced by the backup's tracks.
     */
    fun commitStaged(filesDir: File, recordingTrackId: String? = null): Boolean {
        val candidate = File(filesDir, CANDIDATE)
        if (!candidate.exists()) return false
        val keep = File(filesDir, KEEP_TRACK)
        keep.delete()
        // Points set aside by an earlier restore are out of date by now: only this restore's are put back.
        File(filesDir, LIVE_TRACK).delete()
        // Not restored at all if the recording can't be noted: its points would go.
        if (recordingTrackId != null && runCatching { keep.writeText(recordingTrackId) }.isFailure) return false
        val pending = File(filesDir, PENDING)
        pending.delete()
        return candidate.renameTo(pending)
    }

    /** The restore was cancelled: the checked copy goes, and nothing is restored. */
    fun discardStaged(filesDir: File) {
        File(filesDir, CANDIDATE).delete()
        File(filesDir, "$CANDIDATE.tmp").delete()
    }

    /** True once after a confirmed restore couldn't be applied (the phone may be full). */
    fun takeRestoreFailed(filesDir: File): Boolean {
        val flag = File(filesDir, FAILED_FLAG)
        if (!flag.exists()) return false
        flag.delete()
        return true
    }

    /** Reads the summary of a backup file, or throws if it isn't one. */
    fun summarise(file: File): Summary {
        val manifest = readManifest(file) ?: error("not a SeaBathy backup")
        val format = manifest.get("format")?.asInt ?: 0
        require(format in 1..FORMAT) { "made by a newer SeaBathy" }
        val app = manifest.get("app")?.asString ?: error("no app")
        require(app == "android" || app == "desktop") { "unknown app" }
        var tracks = 0
        var photos = 0
        ZipInputStream(file.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: break
                if (e.name.startsWith("tracks/") && e.name.endsWith(".csv")) tracks++
                if (e.name.startsWith("photos/")) photos++
            }
        }
        val portable = manifest.getAsJsonObject("portable")
        return Summary(
            app = app,
            createdMillis = manifest.get("created")?.asLong ?: 0L,
            waypoints = manifest.get("waypoints")?.asInt ?: count(portable?.get(KEY_WAYPOINTS)?.asString),
            routes = manifest.get("routes")?.asInt ?: count(portable?.get(KEY_ROUTES)?.asString),
            tracks = tracks,
            photos = photos,
            catches = if (app == "android") manifest.get("catches")?.asInt ?: 0 else 0
        )
    }

    /**
     * Restores a backup confirmed with [commitStaged], before anything has read the settings.
     * A phone backup replaces the settings, tracks and photos; a Desktop one adds its waypoints
     * and routes. Returns true if one was applied. A backup that was checked but never confirmed
     * (the restore was cancelled) is deleted, never applied. If the restore fails, the phone's
     * data is left as it was and [takeRestoreFailed] reports it. The track being recorded when
     * the restore was confirmed keeps its points (see [commitStaged]).
     */
    fun applyPending(prefs: SharedPreferences, filesDir: File): Boolean {
        discardStaged(filesDir)
        File(filesDir, OLD_PENDING).delete()
        File(filesDir, "$OLD_PENDING.tmp").delete()
        val unpack = File(filesDir, UNPACK_DIR)
        unpack.deleteRecursively()
        val pending = File(filesDir, PENDING)
        val liveId = keptTrackId(filesDir)
        val aside = File(filesDir, LIVE_TRACK)
        if (!pending.exists()) {
            // Only left if putting the points back failed last time: they go back where none are.
            if (liveId != null && aside.exists()) putBackLiveTrack(filesDir, liveId, overwrite = false)
            aside.delete()
            File(filesDir, "$LIVE_TRACK.tmp").delete()
            File(filesDir, KEEP_TRACK).delete()
            return false
        }
        // The points set aside are the ones to keep, over anything in the tracks folder, once the
        // swap starts, or from the outset when a restore stopped part way set them aside.
        var asideIsNewest = aside.exists()
        try {
            val manifest = readManifest(pending) ?: error("no manifest")
            if (manifest.get("app")?.asString == "desktop") {
                val portable = manifest.getAsJsonObject("portable") ?: error("no portable data")
                val edit = prefs.edit()
                edit.putString(KEY_WAYPOINTS, mergeById(prefs.getString(KEY_WAYPOINTS, null), portable.get(KEY_WAYPOINTS)?.asString))
                edit.putString(KEY_ROUTES, mergeById(prefs.getString(KEY_ROUTES, null), portable.get(KEY_ROUTES)?.asString))
                edit.commit()
                return true
            }
            val settings = manifest.getAsJsonObject("settings") ?: error("no settings")
            // Unpacked first, while nothing on the phone has changed: a full phone fails here, harmlessly.
            ZipInputStream(pending.inputStream()).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val dir = e.name.substringBefore('/', "")
                    val name = e.name.substringAfter('/', "")
                    // Only plain files in the known folders: nothing can be written anywhere else.
                    if (e.isDirectory || dir !in DIRS || name.isEmpty() || name.contains('/') || name.contains("..")) continue
                    val target = File(File(unpack, dir).apply { mkdirs() }, name)
                    target.outputStream().use { zip.copyTo(it) }
                }
            }
            // The track being recorded is set aside as it is now, to go back over the backup's
            // tracks. Already aside, a restore stopped part way did it, and that copy is the one
            // to keep. Copied then renamed, so a copy cut short is never taken for it.
            if (liveId != null && !aside.exists()) {
                val live = File(File(filesDir, TRACKS_DIR), "$liveId.csv")
                if (live.exists()) {
                    val part = File(filesDir, "$LIVE_TRACK.tmp")
                    live.copyTo(part, overwrite = true)
                    if (!part.renameTo(aside)) error("couldn't set the recording aside")
                }
            }
            val keep = prefs.all.filterKeys { it in SKIP }
            val edit = prefs.edit().clear()
            for ((key, value) in keep) putAny(edit, key, value)
            for ((key, element) in settings.entrySet()) {
                if (key in SKIP) continue
                val entry = element.asJsonObject
                val v = entry.get("v")
                when (entry.get("t")?.asString) {
                    "s" -> edit.putString(key, v.asString)
                    "b" -> edit.putBoolean(key, v.asBoolean)
                    "i" -> edit.putInt(key, v.asInt)
                    "l" -> edit.putLong(key, v.asLong)
                    "f" -> edit.putFloat(key, v.asFloat)
                    "set" -> edit.putStringSet(key, v.asJsonArray.map { it.asString }.toSet())
                }
            }
            edit.commit()
            // Then the folders swapped in. Killed part way, the restore runs again at the next start.
            asideIsNewest = true
            for (dir in DIRS) {
                val current = File(filesDir, dir)
                current.deleteRecursively()
                val restored = File(unpack, dir)
                if (restored.exists() && !restored.renameTo(current)) restored.copyRecursively(current, overwrite = true)
            }
            return true
        } catch (e: Exception) {
            runCatching { File(filesDir, FAILED_FLAG).writeText("1") }
            return false
        } finally {
            // The track being recorded goes back as it was, over any older copy the backup had,
            // also when the restore failed part way through the swap. Failed before the swap, its
            // points are still where they were, and only go back where there are none.
            val putBack = liveId == null || !aside.exists() || putBackLiveTrack(filesDir, liveId, overwrite = asideIsNewest)
            pending.delete()
            unpack.deleteRecursively()
            File(filesDir, "$LIVE_TRACK.tmp").delete()
            if (putBack) {
                aside.delete()
                File(filesDir, KEEP_TRACK).delete()
            }
        }
    }

    /** The id of the track being recorded when the restore was confirmed, if one was. */
    private fun keptTrackId(filesDir: File): String? =
        runCatching { File(filesDir, KEEP_TRACK).takeIf { it.exists() }?.readText()?.trim() }.getOrNull()
            // A plain file name only, so it can't point anywhere else.
            ?.takeIf { it.isNotEmpty() && !it.contains('/') && !it.contains('\\') && !it.contains("..") }

    /**
     * Moves the set-aside points of track [id] back into the tracks folder; with [overwrite] false
     * only when the track has none there. True once they are back (or weren't wanted).
     */
    private fun putBackLiveTrack(filesDir: File, id: String, overwrite: Boolean): Boolean {
        val aside = File(filesDir, LIVE_TRACK)
        val target = File(File(filesDir, TRACKS_DIR).apply { mkdirs() }, "$id.csv")
        if (target.exists()) {
            if (!overwrite) return true
            target.delete()
        }
        return aside.renameTo(target) || runCatching { aside.copyTo(target, overwrite = true) }.isSuccess
    }

    private fun readManifest(file: File): JsonObject? {
        ZipInputStream(file.inputStream()).use { zip ->
            while (true) {
                val e = zip.nextEntry ?: return null
                if (e.name == MANIFEST) return JsonParser.parseString(zip.readBytes().decodeToString()).asJsonObject
            }
        }
    }

    private fun count(json: String?): Int =
        json?.let { runCatching { JsonParser.parseString(it).asJsonArray.size() }.getOrNull() } ?: 0

    /** [ours] with [theirs] added, skipping any whose id is already there. */
    internal fun mergeById(ours: String?, theirs: String?): String {
        val list = ours?.let { runCatching { JsonParser.parseString(it).asJsonArray }.getOrNull() } ?: JsonArray()
        val ids = list.mapNotNull { it.asJsonObject.get("id")?.asString }.toMutableSet()
        val add = theirs?.let { runCatching { JsonParser.parseString(it).asJsonArray }.getOrNull() } ?: JsonArray()
        for (item in add) {
            val id = item.asJsonObject.get("id")?.asString ?: continue
            if (ids.add(id)) list.add(item)
        }
        return gson.toJson(list)
    }

    private fun putAny(edit: SharedPreferences.Editor, key: String, value: Any?) {
        when (value) {
            is String -> edit.putString(key, value)
            is Boolean -> edit.putBoolean(key, value)
            is Int -> edit.putInt(key, value)
            is Long -> edit.putLong(key, value)
            is Float -> edit.putFloat(key, value)
            is Set<*> -> edit.putStringSet(key, value.map { it.toString() }.toSet())
        }
    }
}
