package au.opendepth.app.backup

import au.opendepth.app.data.CatchRepository
import au.opendepth.app.data.WaypointGroups
import au.opendepth.app.data.WaypointJsonMigrations
import au.opendepth.app.model.Catch
import au.opendepth.app.model.Waypoint
import au.opendepth.app.model.WaypointIcon
import au.opendepth.app.model.WaypointPhoto
import au.opendepth.app.track.TrackSummary
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * One device's sync file, "device-<id>.json" in the sync folder: everything it holds and
 * everything it knows was deleted. Each device writes only its own; see DEVELOPMENT.md.
 */
data class SyncDeviceFile(
    val device: String,
    val deviceName: String,
    /** When it was written, ms. */
    val written: Long,
    val waypoints: List<Waypoint> = emptyList(),
    val waypointsDeleted: Map<String, Long> = emptyMap(),
    /** Finished tracks only; their points are "tracks/<id>.csv" beside it. */
    val tracks: List<TrackSummary> = emptyList(),
    val tracksDeleted: Map<String, Long> = emptyMap(),
    val catches: List<Catch> = emptyList(),
    val catchesDeleted: Map<String, Long> = emptyMap(),
    val app: String = "android"
)

/** The settings sync keeps for this phone alone: none of them go into a backup (AppBackup's SKIP). */
object SyncKeys {
    const val ON = "sync_on"
    const val DEVICE_ID = "sync_device_id"
    const val DEVICE_NAME = "sync_device_name"
    const val LAST_IMPORT = "sync_last_import"
    const val LAST_EXPORT = "sync_last_export"
    /** The last try at reading the other devices, ms: on resume it waits 10 minutes between tries. */
    const val LAST_TRY = "sync_last_try"
    /** The other devices seen at the last sync, as JSON: id to name and when its file was written. */
    const val SEEN = "sync_seen"
    const val DELETED = au.opendepth.app.data.SyncTombstones.KEY

    val ALL = setOf(ON, DEVICE_ID, DEVICE_NAME, LAST_IMPORT, LAST_EXPORT, LAST_TRY, SEEN, DELETED)
}

/** Reads and writes [SyncDeviceFile]s. Pure: no Android. */
object SyncFile {

    const val FORMAT = 1
    /** The folder made in the daily backup folder. */
    const val DIR = "SeaBathy sync"
    const val TRACKS = "tracks"
    const val PHOTOS = "photos"
    /** A file is written under this prefix until complete, then renamed. */
    const val UNFINISHED = "unfinished-"

    private const val PREFIX = "device-"
    private const val SUFFIX = ".json"
    private val SAFE_ID = Regex("[A-Za-z0-9_-]{1,64}")
    private val SAFE_FILE = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,99}")

    private val gson = Gson()

    sealed class Read {
        class Ok(val file: SyncDeviceFile) : Read()
        /** Written by a newer SeaBathy: left alone until this one is updated. */
        class Newer(val format: Int) : Read()
        /** Not a sync file, or damaged: skipped. */
        object Damaged : Read()
    }

    /** What a device file in the folder comes to, see [found]. */
    sealed class Found {
        /** Read: its records come in, as the device the file is named for. */
        class Device(val file: SyncDeviceFile) : Found()
        /** Written by a newer SeaBathy. */
        class Newer(val format: Int) : Found()
        /** Can't be used: shown in the devices list with [reason], never dropped unsaid. */
        class Unreadable(val reason: String, val name: String? = null, val written: Long = 0L) : Found()
    }

    /**
     * What the file named for device [nameId] comes to, read as [read] (null: too big or too slow
     * to read), on the device [localDevice]. The file's name is the device's key in the folder
     * (each device writes only its own name, and Forget deletes by it), so a file whose "device"
     * says something else (renamed or copied by hand) is taken as the device its name says; it
     * used to be skipped with nothing shown. A copy of this device's own file under another name
     * is not taken in as another device: it is listed as unreadable.
     */
    fun found(nameId: String, read: Read?, localDevice: String): Found = when (read) {
        null -> Found.Unreadable("too big or too slow to read")
        is Read.Newer -> Found.Newer(read.format)
        Read.Damaged -> Found.Unreadable("damaged, or not a SeaBathy sync file")
        is Read.Ok -> when (read.file.device) {
            nameId -> Found.Device(read.file)
            localDevice -> Found.Unreadable("a copy of this device's own file", read.file.deviceName, read.file.written)
            else -> Found.Device(read.file.copy(device = nameId))
        }
    }

    fun fileName(deviceId: String): String = "$PREFIX$deviceId$SUFFIX"

    /** The device id in a sync file's name, or null when it isn't one. */
    fun deviceIdOf(name: String): String? =
        name.takeIf { it.startsWith(PREFIX) && it.endsWith(SUFFIX) }
            ?.removePrefix(PREFIX)?.removeSuffix(SUFFIX)
            ?.takeIf { SAFE_ID.matches(it) }

    /** Ids made here and names written into the sync folder only use plain letters, digits, '-', '_' and '.'. */
    fun isSafeId(id: String): Boolean = SAFE_ID.matches(id)

    fun isSafeFileName(name: String): Boolean =
        SAFE_FILE.matches(name) && name != "." && name != ".." && !name.startsWith(UNFINISHED)

    fun encode(f: SyncDeviceFile): String {
        val o = JsonObject()
        o.addProperty("format", FORMAT)
        o.addProperty("app", f.app)
        o.addProperty("device", f.device)
        o.addProperty("deviceName", f.deviceName)
        o.addProperty("written", f.written)
        o.add("waypoints", gson.toJsonTree(f.waypoints))
        o.add("waypointsDeleted", times(f.waypointsDeleted))
        o.add("tracks", gson.toJsonTree(f.tracks))
        o.add("tracksDeleted", times(f.tracksDeleted))
        o.add("catches", gson.toJsonTree(f.catches))
        o.add("catchesDeleted", times(f.catchesDeleted))
        return gson.toJson(o)
    }

    /**
     * Reads a device's file. Fields it doesn't know are ignored, and a record that can't be read
     * is skipped on its own; a newer format is refused whole.
     */
    fun decode(text: String): Read {
        val o = runCatching { JsonParser.parseString(text) }.getOrNull()
            ?.takeIf { it.isJsonObject }?.asJsonObject ?: return Read.Damaged
        val format = runCatching { o.get("format")?.asInt }.getOrNull() ?: return Read.Damaged
        if (format > FORMAT) return Read.Newer(format)
        if (format < 1) return Read.Damaged
        val device = string(o, "device")?.takeIf(::isSafeId) ?: return Read.Damaged
        return runCatching {
            Read.Ok(
                SyncDeviceFile(
                    device = device,
                    deviceName = string(o, "deviceName")?.take(NAME_MAX)?.ifBlank { null } ?: "Device",
                    written = runCatching { o.get("written")?.asLong }.getOrNull() ?: 0L,
                    waypoints = list(o, "waypoints", ::waypoint),
                    waypointsDeleted = times(o, "waypointsDeleted"),
                    tracks = list(o, "tracks", ::track),
                    tracksDeleted = times(o, "tracksDeleted"),
                    catches = list(o, "catches") { CatchRepository.fixUp(gson.fromJson(it, Catch::class.java)) },
                    catchesDeleted = times(o, "catchesDeleted"),
                    app = string(o, "app") ?: "android"
                )
            )
        }.getOrDefault(Read.Damaged)
    }

    const val NAME_MAX = 60

    private fun times(map: Map<String, Long>): JsonObject = JsonObject().apply { map.toSortedMap().forEach { (k, v) -> addProperty(k, v) } }

    private fun string(o: JsonObject, key: String): String? =
        runCatching { o.get(key)?.takeIf { it.isJsonPrimitive }?.asString }.getOrNull()

    private fun times(o: JsonObject, key: String): Map<String, Long> {
        val obj = o.get(key)?.takeIf { it.isJsonObject }?.asJsonObject ?: return emptyMap()
        val out = LinkedHashMap<String, Long>()
        for ((id, v) in obj.entrySet()) {
            if (id.isBlank()) continue
            out[id] = runCatching { v.asLong }.getOrNull() ?: continue
        }
        return out
    }

    private fun <T> list(o: JsonObject, key: String, read: (JsonElement) -> T?): List<T> {
        val array: JsonArray = o.get(key)?.takeIf { it.isJsonArray }?.asJsonArray ?: return emptyList()
        return array.mapNotNull { e -> runCatching { read(e) }.getOrNull() }.distinctBy { idOf(it) }
    }

    private fun idOf(any: Any?): Any? = when (any) {
        is Waypoint -> any.id
        is Catch -> any.id
        is TrackSummary -> any.id
        else -> any
    }

    /** A waypoint as another device wrote it, with the fields Gson left null given their defaults. */
    @Suppress("USELESS_CAST", "SENSELESS_COMPARISON")
    private fun waypoint(e: JsonElement): Waypoint? {
        if (!e.isJsonObject) return null
        // Saved before icons existed: the default, as the waypoint list does when it loads.
        val raw = WaypointJsonMigrations.addMissingIcon(JsonArray().apply { add(e) }.toString())
        val w = gson.fromJson(JsonParser.parseString(raw).asJsonArray[0], Waypoint::class.java) ?: return null
        val id = (w.id as String?)?.takeIf { it.isNotBlank() } ?: return null
        if (!w.lat.isFinite() || !w.lng.isFinite() || w.lat !in -90.0..90.0 || w.lng !in -180.0..180.0) return null
        // One copy with every field given: a copy leaving out one Gson left null would fail.
        return tidy(w, id)
    }

    /**
     * A waypoint as sync passes it on: the fields Gson left null given their defaults, only photos
     * with plain names, and its group cleaned. Every copy read from the folder is tidied so, and
     * this device's own are compared tidied too (see [SyncMerge]), so a copy that only differs in
     * what the tidying changed is the same waypoint.
     */
    fun tidy(w: Waypoint): Waypoint = tidy(w, w.id)

    @Suppress("USELESS_CAST", "SENSELESS_COMPARISON")
    private fun tidy(w: Waypoint, id: String): Waypoint =
        w.copy(
            id = id,
            name = (w.name as String?)?.ifBlank { null } ?: "Waypoint",
            color = (w.color as String?) ?: Waypoint.DEFAULT_COLOR,
            icon = (w.icon as String?) ?: WaypointIcon.DEFAULT_ICON_ID,
            // Only plain photo names, so nothing can reach outside the photos folder.
            photos = (w.photos as List<WaypointPhoto?>?)
                ?.filter { p -> p != null && (p.file as String?)?.let(::isSafeFileName) == true }
                ?.map { it!!.copy(conditions = (it.conditions as List<String?>?).orEmpty().filterNotNull()) }
                ?.toMutableList()
                ?.takeIf { it.isNotEmpty() },
            group = WaypointGroups.clean(w.group)
        )

    @Suppress("USELESS_CAST", "SENSELESS_COMPARISON")
    private fun track(e: JsonElement): TrackSummary? {
        val t = gson.fromJson(e, TrackSummary::class.java) ?: return null
        val id = (t.id as String?)?.takeIf(::isSafeId) ?: return null
        val name = (t.name as String?)?.ifBlank { null } ?: return null
        if (!t.distanceM.isFinite() || !t.maxSpeedMs.isFinite()) return null
        return t.copy(id = id, name = name)
    }
}
