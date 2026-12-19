package au.opendepth.app.backup

import au.opendepth.app.data.SyncTombstones
import au.opendepth.app.model.Catch
import au.opendepth.app.model.Waypoint
import au.opendepth.app.model.WaypointPhoto
import au.opendepth.app.track.TrackSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncMergeTest {

    private val day = 24 * 60 * 60 * 1000L
    private val now = 1_800_000_000_000L

    // Gold Coast and Sydney marks.
    private fun wpt(id: String, name: String, updated: Long, photo: String? = null) = Waypoint(
        id = id, name = name, lat = -27.95, lng = 153.43, created = 1_000L, updated = updated,
        photos = photo?.let { mutableListOf(WaypointPhoto(it, 1_000L)) }
    )

    private fun fish(id: String, species: String, updated: Long, photo: String? = null) =
        Catch(id = id, takenMillis = 1_000L, lat = -33.85, lng = 151.27, species = species, photo = photo, created = 1_000L, updated = updated)

    private fun track(id: String, name: String, updated: Long, renamed: Long = 0L) =
        TrackSummary(id, name, 100L, 200L, 1_000.0, 100L, 2.0, 10, renamed = renamed, updated = updated)

    private fun local(
        device: String = "b",
        waypoints: List<Waypoint> = emptyList(),
        catches: List<Catch> = emptyList(),
        tracks: List<TrackSummary> = emptyList(),
        wDeleted: Map<String, Long> = emptyMap(),
        cDeleted: Map<String, Long> = emptyMap(),
        tDeleted: Map<String, Long> = emptyMap(),
        photos: Set<String> = emptySet()
    ) = SyncMerge.Local(device, waypoints, catches, tracks, wDeleted, cDeleted, tDeleted, photos)

    private fun file(
        device: String,
        waypoints: List<Waypoint> = emptyList(),
        wDeleted: Map<String, Long> = emptyMap(),
        catches: List<Catch> = emptyList(),
        cDeleted: Map<String, Long> = emptyMap(),
        tracks: List<TrackSummary> = emptyList(),
        tDeleted: Map<String, Long> = emptyMap()
    ) = SyncDeviceFile(device, "Phone $device", now, waypoints, wDeleted, tracks, tDeleted, catches, cDeleted)

    @Test
    fun `the newest edit wins and the older copy here is replaced`() {
        val mine = wpt("1", "Reef", updated = now - 2 * day)
        val r = SyncMerge.merge(local(waypoints = listOf(mine)), listOf(file("a", listOf(wpt("1", "Reef north", now - day)))), lastImport = now - 2 * day, now = now)
        assertEquals(listOf("Reef north"), r.waypoints.items.map { it.name })
        assertTrue(r.waypoints.changed)
        assertEquals(0, r.conflicts)
    }

    @Test
    fun `an older remote copy leaves this device's object in place`() {
        val mine = wpt("1", "Reef", updated = now - day)
        val r = SyncMerge.merge(local(waypoints = listOf(mine)), listOf(file("a", listOf(wpt("1", "Old", now - 2 * day)))), now - 3 * day, now)
        assertSame(mine, r.waypoints.items.single())
        assertFalse(r.changed)
    }

    @Test
    fun `a newer deletion removes and a newer edit brings back`() {
        val mine = wpt("1", "Reef", updated = now - 2 * day)
        val deleted = SyncMerge.merge(local(waypoints = listOf(mine)), listOf(file("a", wDeleted = mapOf("1" to now - day))), now - 3 * day, now)
        assertTrue(deleted.waypoints.items.isEmpty())
        assertEquals(listOf(mine), deleted.waypoints.removed)
        assertEquals(mapOf("1" to now - day), deleted.waypoints.deleted)

        // Deleted here, then edited on another device afterwards: it comes back, and the deletion is dropped.
        val revived = SyncMerge.merge(local(wDeleted = mapOf("1" to now - 2 * day)), listOf(file("a", listOf(wpt("1", "Reef", now - day)))), now - day / 2, now)
        assertEquals(listOf("1"), revived.waypoints.items.map { it.id })
        assertTrue(revived.waypoints.deleted.isEmpty())
    }

    @Test
    fun `an older deletion doesn't remove a newer edit`() {
        val mine = wpt("1", "Reef", updated = now - day)
        val r = SyncMerge.merge(local(waypoints = listOf(mine)), listOf(file("a", wDeleted = mapOf("1" to now - 2 * day))), now - 3 * day, now)
        assertEquals(listOf(mine), r.waypoints.items)
        assertTrue(r.waypoints.deleted.isEmpty())
    }

    @Test
    fun `equal times go to the higher device id on every device`() {
        val t = now - day
        val onB = SyncMerge.merge(local("b", waypoints = listOf(wpt("1", "From B", t))), listOf(file("c", listOf(wpt("1", "From C", t)))), now - 2 * day, now)
        val onC = SyncMerge.merge(local("c", waypoints = listOf(wpt("1", "From C", t))), listOf(file("b", listOf(wpt("1", "From B", t)))), now - 2 * day, now)
        assertEquals("From C", onB.waypoints.items.single().name)
        assertEquals("From C", onC.waypoints.items.single().name)
        // A deletion at the same time as an edit on the same device count wins over it.
        val tie = SyncMerge.merge(local("b"), listOf(file("c", listOf(wpt("2", "X", t)), wDeleted = mapOf("2" to t))), now - 2 * day, now)
        assertTrue(tie.waypoints.items.isEmpty())
    }

    @Test
    fun `three devices converge whatever order their files are read in`() {
        val a = file("a", listOf(wpt("1", "A1", now - 5 * day), wpt("2", "A2", now - day)), wDeleted = mapOf("3" to now - 2 * day))
        val b = file("b", listOf(wpt("1", "B1", now - 3 * day), wpt("3", "B3", now - 4 * day)))
        val c = file("c", listOf(wpt("2", "C2", now - 2 * day), wpt("4", "C4", now - 6 * day)), wDeleted = mapOf("1" to now - 4 * day))
        fun on(device: String, order: List<SyncDeviceFile>): Map<String, String> {
            val me = order.first { it.device == device }
            val r = SyncMerge.merge(local(device, waypoints = me.waypoints, wDeleted = me.waypointsDeleted), order, now - 10 * day, now)
            return r.waypoints.items.associate { it.id to it.name } + r.waypoints.deleted.mapValues { "deleted" }
        }
        val expected = mapOf("1" to "B1", "2" to "A2", "3" to "deleted", "4" to "C4")
        assertEquals(expected, on("a", listOf(a, b, c)))
        assertEquals(expected, on("b", listOf(c, a, b)))
        assertEquals(expected, on("c", listOf(b, c, a)))
        // And the same result for a fourth device with nothing yet, in any order.
        assertEquals(expected, on("d", listOf(c, b, a, file("d"))))
        assertEquals(expected, on("d", listOf(file("d"), a, c, b)))
    }

    @Test
    fun `conflicts are counted only when both sides changed since the last sync`() {
        val lastImport = now - 3 * day
        // Changed here since, and a newer change from another device: a conflict.
        val both = SyncMerge.merge(local(waypoints = listOf(wpt("1", "Mine", now - 2 * day))), listOf(file("a", listOf(wpt("1", "Theirs", now - day)))), lastImport, now)
        assertEquals(1, both.conflicts)
        assertEquals("1 waypoint was changed on two devices: the newer change was kept", SyncMerge.conflictMessage(both))
        // Not changed here since: no conflict.
        val onlyThem = SyncMerge.merge(local(waypoints = listOf(wpt("1", "Mine", now - 4 * day))), listOf(file("a", listOf(wpt("1", "Theirs", now - day)))), lastImport, now)
        assertEquals(0, onlyThem.conflicts)
        assertNull(SyncMerge.conflictMessage(onlyThem))
        // Changed here, and this change is the newest: no conflict.
        val mineNewer = SyncMerge.merge(local(waypoints = listOf(wpt("1", "Mine", now - day))), listOf(file("a", listOf(wpt("1", "Theirs", now - 2 * day)))), lastImport, now)
        assertEquals(0, mineNewer.conflicts)
        // Edited here, deleted later elsewhere: a conflict too.
        val deleted = SyncMerge.merge(
            local(waypoints = listOf(wpt("1", "Mine", now - 2 * day)), catches = listOf(fish("c", "Snapper", now - 2 * day))),
            listOf(file("a", wDeleted = mapOf("1" to now - day), catches = listOf(fish("c", "Tailor", now - day)))),
            lastImport, now
        )
        assertEquals(2, deleted.conflicts)
        assertEquals("1 waypoint and 1 catch were changed on two devices: the newer change was kept", SyncMerge.conflictMessage(deleted))
    }

    @Test
    fun `deletions older than 180 days are pruned`() {
        val r = SyncMerge.merge(
            local(wDeleted = mapOf("old" to now - 181 * day, "new" to now - day)),
            listOf(file("a", wDeleted = mapOf("older" to now - 200 * day))),
            now - day, now
        )
        assertEquals(mapOf("new" to now - day), r.waypoints.deleted)
        assertEquals(mapOf("w" to 1L), SyncTombstones.prune(mapOf("w" to 1L, "x" to -SyncTombstones.KEEP_MS - 1), 0L))
    }

    @Test
    fun `missing photos and tracks are listed`() {
        val r = SyncMerge.merge(
            local(waypoints = listOf(wpt("1", "Mine", now - day, photo = "here.jpg")), tracks = listOf(track("t1", "Mine", now - day)), photos = setOf("here.jpg")),
            listOf(file(
                "a",
                waypoints = listOf(wpt("2", "Theirs", now - day, photo = "there.jpg"), wpt("3", "Bad", now - day, photo = "../x.jpg")),
                catches = listOf(fish("c", "Snapper", now - day, photo = "fish.jpg")),
                tracks = listOf(track("t1", "Mine", now - day), track("t2", "Theirs", now - day))
            )),
            now - 2 * day, now
        )
        assertEquals(setOf("there.jpg", "fish.jpg"), r.photosToFetch)
        assertEquals(listOf("t2"), r.tracksToFetch.map { it.id })
        assertTrue("here.jpg" in r.photosReferenced)
        assertEquals(setOf("t1", "t2"), r.tracksReferenced)
    }

    @Test
    fun `a track deleted everywhere is no longer referenced`() {
        val r = SyncMerge.merge(
            local(tracks = listOf(track("t1", "Mine", now - 2 * day))),
            listOf(file("a", tracks = listOf(track("t2", "Theirs", now - day)), tDeleted = mapOf("t1" to now - day, "t3" to now - day))),
            now - 3 * day, now
        )
        // t1 is still here until the deletion is applied, so its points stay in the folder for now.
        assertEquals(setOf("t1", "t2"), r.tracksReferenced)
        assertTrue("t3" !in r.tracksReferenced)
    }

    @Test
    fun `catches merge like waypoints`() {
        val mine = fish("1", "Snapper", now - 2 * day)
        val r = SyncMerge.merge(
            local(catches = listOf(mine, fish("2", "Flathead", now - 2 * day))),
            listOf(file("a", catches = listOf(fish("1", "Pink snapper", now - day), fish("3", "Tailor", now - day)), cDeleted = mapOf("2" to now - day))),
            now - 3 * day, now
        )
        assertEquals(listOf("Pink snapper", "Tailor"), r.catches.items.map { it.species })
        assertEquals(mapOf("2" to now - day), r.catches.deleted)
        assertEquals(3, r.changes)
    }

    @Test
    fun `a rename on another device reaches a track, and a newer local rename stays`() {
        val mine = track("t1", "Trip", updated = now - 3 * day)
        val r = SyncMerge.merge(local(tracks = listOf(mine)), listOf(file("a", tracks = listOf(track("t1", "Trip to the reef", now - day, renamed = now - day)))), now - 4 * day, now)
        assertEquals("Trip to the reef", r.tracks.items.single().name)
        assertTrue(r.tracksToFetch.isEmpty())
        val kept = SyncMerge.merge(local(tracks = listOf(track("t1", "Mine", now - day, renamed = now - day))), listOf(file("a", tracks = listOf(mine))), now - 4 * day, now)
        assertEquals("Mine", kept.tracks.items.single().name)
    }

    @Test
    fun `this device's own file is never merged in`() {
        val r = SyncMerge.merge(local("b"), listOf(file("b", listOf(wpt("1", "Echo", now)))), 0L, now)
        assertTrue(r.waypoints.items.isEmpty())
    }

    @Test
    fun `the export holds this device's records, its deletions and never the recording track`() {
        val f = SyncMerge.exportFile(
            device = "b", deviceName = "Pixel", now = now,
            waypoints = listOf(wpt("1", "Reef", now)), catches = listOf(fish("c", "Snapper", now)),
            tracks = listOf(track("done", "Trip", now), track("live", "Recording", now), track("bad/id", "Odd", now)),
            deleted = mapOf("waypoint:2" to now - day, "catch:3" to now - day, "track:4" to now - day, "waypoint:old" to now - 200 * day),
            recordingTrackId = "live"
        )
        assertEquals(listOf("done"), f.tracks.map { it.id })
        assertEquals(mapOf("2" to now - day), f.waypointsDeleted)
        assertEquals(mapOf("3" to now - day), f.catchesDeleted)
        assertEquals(mapOf("4" to now - day), f.tracksDeleted)
    }

    @Test
    fun `an edit after the last export counts as not synced, one before doesn't`() {
        val lastExport = now - day
        val n = SyncMerge.unsyncedCount(
            waypoints = listOf(wpt("1", "Before", now - 2 * day), wpt("2", "After", now)),
            catches = listOf(fish("c", "Snapper", now)),
            tracks = listOf(track("t", "Trip", now - 2 * day, renamed = now)),
            deleted = mapOf("waypoint:9" to now, "waypoint:8" to now - 3 * day),
            lastExport = lastExport
        )
        assertEquals(4, n)
        assertEquals(0, SyncMerge.unsyncedCount(listOf(wpt("1", "Before", now - 2 * day)), emptyList(), emptyList(), emptyMap(), lastExport))
    }

    @Test
    fun `old records with the same time but different copies are reported, even on the first sync`() {
        // Saved before 1.6.4: no edit time on either device, so the higher device id's copy is kept.
        fun old(name: String) = Waypoint(id = "1", name = name, lat = -27.95, lng = 153.43)
        val onB = SyncMerge.merge(local("b", waypoints = listOf(old("Reef A, new notes"))), listOf(file("c", listOf(old("Reef A")))), lastImport = 0L, now = now)
        assertEquals("Reef A", onB.waypoints.items.single().name)
        assertEquals(1, onB.waypoints.conflicts)
        // The device whose copy was kept has nothing overwritten.
        val onC = SyncMerge.merge(local("c", waypoints = listOf(old("Reef A"))), listOf(file("b", listOf(old("Reef A, new notes")))), lastImport = 0L, now = now)
        assertEquals(0, onC.conflicts)
        // A track renamed differently on each device before 1.6.4: both count from the same end time.
        val t = SyncMerge.merge(local("b", tracks = listOf(track("t", "Morning", 0L))), listOf(file("c", tracks = listOf(track("t", "Trip", 0L)))), 0L, now)
        assertEquals("Trip", t.tracks.items.single().name)
        assertEquals("1 track was changed on two devices: the newer change was kept", SyncMerge.conflictMessage(t))
        // The same copy on both: nothing to report.
        val same = SyncMerge.merge(local("b", waypoints = listOf(old("Reef A"))), listOf(file("c", listOf(old("Reef A")))), 0L, now)
        assertEquals(0, same.conflicts)
        assertFalse(same.changed)
    }

    @Test
    fun `a copy that differs only by how the sync file tidies it is the same waypoint`() {
        // A photo saved by an older build has no conditions: Gson leaves them null here.
        val untidy = com.google.gson.Gson().fromJson("""{"file":"p.jpg","takenMillis":1000}""", WaypointPhoto::class.java)
        val mine = wpt("1", "Reef", now - day).apply { photos = mutableListOf(untidy) }
        val decoded = SyncFile.decode(SyncFile.encode(file("c", listOf(mine)))) as SyncFile.Read.Ok
        assertEquals(emptyList<String>(), decoded.file.waypoints.single().photos!!.single().conditions)
        val r = SyncMerge.merge(local("b", waypoints = listOf(mine)), listOf(decoded.file), lastImport = 0L, now = now)
        assertSame(mine, r.waypoints.items.single())
        assertFalse(r.changed)
        assertEquals(0, r.changes)
        assertEquals(0, r.conflicts)
    }

    @Test
    fun `a deletion made while a sync ran is kept even though the merge still had the record`() {
        val readAt = now - 60_000L
        val merged = mapOf("gone" to now - day)
        // Deleted here after the merge read this device's tracks: kept, though the merge listed it.
        val during = SyncMerge.keptDeletions(merged, mapOf("x" to now - 1_000L), alive = setOf("x"), since = readAt)
        assertEquals(now - 1_000L, during["x"])
        assertEquals(now - day, during["gone"])
        // Deleted before the merge read, and brought back by a newer edit elsewhere: dropped.
        val revived = SyncMerge.keptDeletions(merged, mapOf("y" to now - 2 * day), alive = setOf("y"), since = readAt)
        assertNull(revived["y"])
        // Not alive at all: kept.
        assertEquals(now - 2 * day, SyncMerge.keptDeletions(emptyMap(), mapOf("z" to now - 2 * day), emptySet(), readAt)["z"])
    }

    @Test
    fun `tracks whose points can't be sent are left out of the export`() {
        val f = SyncMerge.exportFile(
            "b", "Phone", now, emptyList(), emptyList(),
            listOf(track("ok", "Kept", now), track("nofile", "No points", now)),
            emptyMap(), hasPoints = { it.id != "nofile" }
        )
        assertEquals(listOf("ok"), f.tracks.map { it.id })
    }
}
