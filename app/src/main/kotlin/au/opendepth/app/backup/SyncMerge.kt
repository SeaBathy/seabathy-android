package au.opendepth.app.backup

import au.opendepth.app.data.SyncTombstones
import au.opendepth.app.model.Catch
import au.opendepth.app.model.Waypoint
import au.opendepth.app.track.TrackSummary

/**
 * Merges this device's waypoints, catches and tracks with the other devices' sync files. Pure:
 * no Android, so the same files give the same answer on every device, whatever order they are
 * read in.
 *
 * For each id the newest version wins: an edit by its change time, a deletion by when it was
 * deleted. A deletion newer than an edit removes the record; an edit newer than a deletion brings
 * it back. Equal times go to the higher device id, then to the deletion. A conflict is a record
 * changed here since the last sync whose newer version came from another device, or one that
 * differs from another device's copy with the same time (waypoints and tracks saved before 1.6.4
 * carry no edit time, so which is newer can't be told): either way this device's copy was replaced.
 * Records are compared as [SyncFile] reads them, so a copy tidied on its way through the folder
 * isn't taken for a change.
 */
object SyncMerge {

    /** This device's side of a merge. */
    class Local(
        val device: String,
        val waypoints: List<Waypoint>,
        val catches: List<Catch>,
        val tracks: List<TrackSummary>,
        /** Deletions known here, by kind (see [SyncTombstones]) then id. */
        val waypointsDeleted: Map<String, Long>,
        val catchesDeleted: Map<String, Long>,
        val tracksDeleted: Map<String, Long>,
        /** Photo file names already in this device's photos folder. */
        val photos: Set<String> = emptySet()
    )

    /** One kind's merge. [removed] are the records here that go; [items] keep this device's objects where they win. */
    class Kind<T>(
        val items: List<T>,
        val deleted: Map<String, Long>,
        val removed: List<T>,
        /** Records new here or replaced by another device's version. */
        val incoming: List<T>,
        val conflicts: Int
    ) {
        val changed: Boolean get() = removed.isNotEmpty() || incoming.isNotEmpty()
    }

    class Result(
        val waypoints: Kind<Waypoint>,
        val catches: Kind<Catch>,
        val tracks: Kind<TrackSummary>,
        /** Photos the merged records show that aren't on this device yet. */
        val photosToFetch: Set<String>,
        /** Tracks new here, whose points must be fetched. */
        val tracksToFetch: List<TrackSummary>,
        /** Every photo any device's records name (remote photos outside it may be cleared). */
        val photosReferenced: Set<String>,
        /** Every track id any device lists (remote track points outside it may be cleared). */
        val tracksReferenced: Set<String> = emptySet()
    ) {
        val changed: Boolean get() = waypoints.changed || catches.changed || tracks.changed
        val conflicts: Int get() = waypoints.conflicts + catches.conflicts + tracks.conflicts
        /** Records added, changed or removed here. */
        val changes: Int get() = listOf(waypoints, catches, tracks).sumOf { it.incoming.size + it.removed.size }
    }

    fun waypointTime(w: Waypoint): Long = w.updated ?: w.created ?: 0L
    fun catchTime(c: Catch): Long = c.updated ?: c.created ?: 0L
    fun trackTime(t: TrackSummary): Long = t.changedMillis

    fun merge(local: Local, remotes: List<SyncDeviceFile>, lastImport: Long, now: Long): Result {
        val others = remotes.filter { it.device != local.device }.sortedBy { it.device }
        val waypoints = mergeKind(
            local.device, local.waypoints, local.waypointsDeleted,
            others.map { Triple(it.device, it.waypoints, it.waypointsDeleted) },
            lastImport, now, { it.id }, ::waypointTime,
            same = { a, b -> a == b || SyncFile.tidy(a) == SyncFile.tidy(b) }
        )
        val catches = mergeKind(
            local.device, local.catches, local.catchesDeleted,
            others.map { Triple(it.device, it.catches, it.catchesDeleted) },
            lastImport, now, { it.id }, ::catchTime
        )
        val tracks = mergeKind(
            local.device, local.tracks, local.tracksDeleted,
            others.map { Triple(it.device, it.tracks, it.tracksDeleted) },
            lastImport, now, { it.id }, ::trackTime
        )
        val named = (waypoints.items.flatMap { w -> w.photos.orEmpty().map { it.file } } + catches.items.mapNotNull { it.photo })
            .filter(SyncFile::isSafeFileName).toSet()
        val referenced = named + others.flatMap { f ->
            f.waypoints.flatMap { w -> w.photos.orEmpty().map { it.file } } + f.catches.mapNotNull { it.photo }
        } + local.waypoints.flatMap { w -> w.photos.orEmpty().map { it.file } } + local.catches.mapNotNull { it.photo }
        val localTracks = local.tracks.map { it.id }.toSet()
        return Result(
            waypoints = waypoints,
            catches = catches,
            tracks = tracks,
            photosToFetch = named - local.photos,
            tracksToFetch = tracks.items.filter { it.id !in localTracks },
            photosReferenced = referenced,
            tracksReferenced = tracks.items.map { it.id }.toSet() + local.tracks.map { it.id } + others.flatMap { f -> f.tracks.map { it.id } }
        )
    }

    private class Version<T>(val record: T?, val time: Long, val device: String) {
        val deleted: Boolean get() = record == null
    }

    /** Newest first; equal times to the higher device id, then the deletion. */
    private fun <T> newer(a: Version<T>, b: Version<T>): Version<T> = when {
        a.time != b.time -> if (a.time > b.time) a else b
        a.device != b.device -> if (a.device > b.device) a else b
        a.deleted != b.deleted -> if (a.deleted) a else b
        else -> a
    }

    internal fun <T> mergeKind(
        localDevice: String,
        local: List<T>,
        localDeleted: Map<String, Long>,
        remotes: List<Triple<String, List<T>, Map<String, Long>>>,
        lastImport: Long,
        now: Long,
        id: (T) -> String,
        time: (T) -> Long,
        /** The same record (another device's copy may be tidied, see [SyncFile.tidy]). */
        same: (T, T) -> Boolean = { a, b -> a == b }
    ): Kind<T> {
        val best = LinkedHashMap<String, Version<T>>()
        fun offer(key: String, v: Version<T>) {
            best[key] = best[key]?.let { newer(it, v) } ?: v
        }
        val localById = LinkedHashMap<String, T>()
        local.forEach { localById.putIfAbsent(id(it), it) }
        localById.forEach { (k, r) -> offer(k, Version(r, time(r), localDevice)) }
        localDeleted.forEach { (k, at) -> offer(k, Version(null, at, localDevice)) }
        for ((device, records, deleted) in remotes) {
            records.forEach { offer(id(it), Version(it, time(it), device)) }
            deleted.forEach { (k, at) -> offer(k, Version(null, at, device)) }
        }

        val items = ArrayList<T>()
        val removed = ArrayList<T>()
        val incoming = ArrayList<T>()
        val deleted = LinkedHashMap<String, Long>()
        var conflicts = 0
        // This device's records keep their order; new ones follow, oldest change first.
        for ((key, mine) in localById) {
            val win = best.getValue(key)
            if (win.deleted) {
                removed += mine
            } else if (win.device != localDevice && !same(win.record!!, mine)) {
                items += win.record!!
                incoming += win.record
            } else {
                items += mine
            }
        }
        best.entries
            .filter { (key, v) -> key !in localById && !v.deleted }
            .sortedWith(compareBy<Map.Entry<String, Version<T>>> { it.value.time }.thenBy { it.key })
            .forEach { (_, v) ->
                items += v.record!!
                incoming += v.record
            }
        for ((key, v) in best) {
            if (v.deleted && now - v.time <= SyncTombstones.KEEP_MS) deleted[key] = v.time
            // Changed here since the last sync (or as old as the other copy, so no one can tell),
            // and another device's version kept.
            val mineTime = localById[key]?.let(time) ?: localDeleted[key]
            if (mineTime != null && (mineTime > lastImport || mineTime == v.time) && v.device != localDevice) {
                val mineRecord = localById[key]
                val kept = if (v.deleted) mineRecord == null else mineRecord != null && same(v.record!!, mineRecord)
                if (!kept) conflicts++
            }
        }
        return Kind(items, deleted, removed, incoming, conflicts)
    }

    /** What this device writes: its records, and every deletion it knows of (its own and learned), pruned. */
    fun exportFile(
        device: String,
        deviceName: String,
        now: Long,
        waypoints: List<Waypoint>,
        catches: List<Catch>,
        tracks: List<TrackSummary>,
        deleted: Map<String, Long>,
        recordingTrackId: String? = null,
        /** Whether a track's points can be sent (its file is here and not too big for other devices to read). */
        hasPoints: (TrackSummary) -> Boolean = { true }
    ): SyncDeviceFile {
        val kept = SyncTombstones.prune(deleted, now)
        fun of(kind: String) = kept.filterKeys { it.startsWith("$kind:") }.mapKeys { it.key.removePrefix("$kind:") }
        return SyncDeviceFile(
            device = device,
            deviceName = deviceName.take(SyncFile.NAME_MAX),
            written = now,
            waypoints = waypoints,
            waypointsDeleted = of(SyncTombstones.WAYPOINT),
            // Only finished tracks with ids safe as file names and points to send; never the one
            // being recorded. One the others could never fetch would count as a change every sync.
            tracks = tracks.filter { it.id != recordingTrackId && SyncFile.isSafeId(it.id) && hasPoints(it) },
            tracksDeleted = of(SyncTombstones.TRACK),
            catches = catches,
            catchesDeleted = of(SyncTombstones.CATCH)
        )
    }

    /**
     * The [kind] deletions to keep after a merge: the merge's ([merged]), plus each made here
     * ([local]) that it didn't bring back ([alive]) or that came after the merge read this
     * device's records ([since]): a track deleted while a sync was fetching files stays deleted.
     */
    fun keptDeletions(merged: Map<String, Long>, local: Map<String, Long>, alive: Set<String>, since: Long): Map<String, Long> {
        val all = LinkedHashMap(merged)
        local.forEach { (id, at) -> if ((id !in alive || at >= since) && (all[id] ?: Long.MIN_VALUE) < at) all[id] = at }
        return all
    }

    /** Changes made here since this device's file was last written ([lastExport]). */
    fun unsyncedCount(
        waypoints: List<Waypoint>,
        catches: List<Catch>,
        tracks: List<TrackSummary>,
        deleted: Map<String, Long>,
        lastExport: Long
    ): Int =
        waypoints.count { waypointTime(it) > lastExport } +
            catches.count { catchTime(it) > lastExport } +
            tracks.count { trackTime(it) > lastExport } +
            deleted.values.count { it > lastExport }

    /** In plain words, or null without conflicts: "2 waypoints were changed on two devices: the newer change was kept". */
    fun conflictMessage(result: Result): String? {
        val parts = listOfNotNull(
            count(result.waypoints.conflicts, "waypoint", "waypoints"),
            count(result.catches.conflicts, "catch", "catches"),
            count(result.tracks.conflicts, "track", "tracks")
        )
        if (parts.isEmpty()) return null
        val total = result.conflicts
        val what = if (parts.size == 1) parts[0] else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
        return "$what ${if (total == 1) "was" else "were"} changed on two devices: the newer change was kept"
    }

    private fun count(n: Int, one: String, many: String): String? = when (n) {
        0 -> null
        1 -> "1 $one"
        else -> "$n $many"
    }
}
