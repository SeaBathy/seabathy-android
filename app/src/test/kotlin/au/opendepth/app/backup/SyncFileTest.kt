package au.opendepth.app.backup

import au.opendepth.app.model.Catch
import au.opendepth.app.model.Waypoint
import au.opendepth.app.model.WaypointIcon
import au.opendepth.app.model.WaypointPhoto
import au.opendepth.app.track.TrackSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncFileTest {

    private val sample = SyncDeviceFile(
        device = "0f3a9c2e-1111-2222-3333-444455556666",
        deviceName = "Pixel 7",
        written = 1_800_000_000_000L,
        waypoints = listOf(
            Waypoint(
                id = "w1", name = "Wolf Rock", lat = -25.91, lng = 153.18, group = "Reef", created = 1L, updated = 2L,
                photos = mutableListOf(WaypointPhoto("p1.jpg", 3L, listOf("Tide 1.2 m")))
            )
        ),
        waypointsDeleted = mapOf("w2" to 5L),
        tracks = listOf(TrackSummary("t1", "Trip", 10L, 20L, 1_500.0, 9L, 3.0, 12, renamed = 15L, updated = 15L)),
        tracksDeleted = mapOf("t2" to 6L),
        catches = listOf(Catch(id = "c1", takenMillis = 7L, lat = -33.85, lng = 151.27, species = "Snapper", created = 7L, updated = 8L)),
        catchesDeleted = mapOf("c2" to 9L)
    )

    private fun ok(text: String): SyncDeviceFile = (SyncFile.decode(text) as SyncFile.Read.Ok).file

    @Test
    fun roundTrips() {
        assertEquals(sample, ok(SyncFile.encode(sample)))
    }

    @Test
    fun unknownFieldsAreIgnored() {
        val text = """{"format":1,"app":"desktop","device":"abc","deviceName":"Desk","written":5,"routes":[{"id":"r"}],
            "waypoints":[{"id":"w","name":"Reef","lat":-27.9,"lng":153.4,"colourScheme":"x","future":{"a":1}}],
            "somethingNew":true}"""
        val f = ok(text)
        assertEquals("desktop", f.app)
        assertEquals("Reef", f.waypoints.single().name)
        // Saved before icons: given the default, as the waypoint list does.
        assertEquals(WaypointIcon.DEFAULT_ICON_ID, f.waypoints.single().icon)
        assertEquals(Waypoint.DEFAULT_COLOR, f.waypoints.single().color)
        assertTrue(f.catches.isEmpty())
    }

    @Test
    fun aNewerFormatIsRefusedWhole() {
        val read = SyncFile.decode("""{"format":2,"device":"abc","waypoints":[]}""")
        assertTrue(read is SyncFile.Read.Newer)
        assertEquals(2, (read as SyncFile.Read.Newer).format)
    }

    @Test
    fun damagedFilesAreSkipped() {
        assertSame(SyncFile.Read.Damaged, SyncFile.decode("{\"format\":1,\"device\":\"abc\",\"waypoints\":[{"))
        assertSame(SyncFile.Read.Damaged, SyncFile.decode("not json"))
        assertSame(SyncFile.Read.Damaged, SyncFile.decode("[]"))
        assertSame(SyncFile.Read.Damaged, SyncFile.decode("""{"format":1}"""))
        assertSame(SyncFile.Read.Damaged, SyncFile.decode("""{"format":1,"device":"../x"}"""))
    }

    @Test
    fun badRecordsAreDroppedOnTheirOwn() {
        val f = ok(
            """{"format":1,"device":"abc","waypoints":[
                {"id":"ok","name":"Reef","lat":-27.9,"lng":153.4,"photos":[{"file":"good.jpg","takenMillis":1},{"file":"../../etc","takenMillis":1},null]},
                {"name":"No id","lat":1,"lng":2},
                {"id":"far","name":"Far","lat":95,"lng":2},
                "text"
              ],
              "tracks":[{"id":"t/../x","name":"Bad","startMillis":1,"endMillis":2,"distanceM":1,"movingMillis":1,"maxSpeedMs":1,"pointCount":2},
                        {"id":"t1","name":"","startMillis":1,"endMillis":2,"distanceM":1,"movingMillis":1,"maxSpeedMs":1,"pointCount":2},
                        {"id":"t2","name":"Trip","startMillis":1,"endMillis":2,"distanceM":1,"movingMillis":1,"maxSpeedMs":1,"pointCount":2}],
              "catches":[{"id":"c","takenMillis":1,"lat":-33.8,"lng":151.2,"photo":"../x"},{"lat":1,"lng":2}],
              "waypointsDeleted":{"a":5,"b":"x"}}"""
        )
        assertEquals(listOf("ok"), f.waypoints.map { it.id })
        assertEquals(listOf("good.jpg"), f.waypoints.single().photos!!.map { it.file })
        assertEquals(listOf("t2"), f.tracks.map { it.id })
        // A track saved before 1.6.4 has no change times: they read as 0.
        assertEquals(0L, f.tracks.single().updated)
        assertEquals(listOf("c"), f.catches.map { it.id })
        assertNull(f.catches.single().photo)
        assertEquals(mapOf("a" to 5L), f.waypointsDeleted)
    }

    @Test
    fun namesInTheFolder() {
        assertEquals("device-abc.json", SyncFile.fileName("abc"))
        assertEquals("abc", SyncFile.deviceIdOf("device-abc.json"))
        assertNull(SyncFile.deviceIdOf("device-abc.json.tmp"))
        assertNull(SyncFile.deviceIdOf("unfinished-device-abc.json"))
        assertNull(SyncFile.deviceIdOf("device-a b.json"))
        assertTrue(SyncFile.isSafeFileName("3f2a-11.jpg"))
        assertFalse(SyncFile.isSafeFileName("unfinished-3f2a.jpg"))
        assertFalse(SyncFile.isSafeFileName(".."))
        assertFalse(SyncFile.isSafeFileName("a/b.jpg"))
    }

    // A device file whose "device" doesn't match its name was skipped with nothing shown ----------

    private val local = "aaaaaaaa-0000-0000-0000-000000000000"

    @Test
    fun `a file whose device matches its name is read as it is`() {
        val found = SyncFile.found(sample.device, SyncFile.Read.Ok(sample), local)
        assertSame(sample, (found as SyncFile.Found.Device).file)
    }

    @Test
    fun `a file renamed by hand is read as the device its name says`() {
        val found = SyncFile.found("test", SyncFile.decode(SyncFile.encode(sample)), local) as SyncFile.Found.Device
        assertEquals("test", found.file.device)
        // Everything else in it comes in.
        assertEquals(sample.copy(device = "test"), found.file)
    }

    @Test
    fun `a copy of this device's own file under another name is listed, not taken in`() {
        val mine = sample.copy(device = local, deviceName = "This phone")
        val found = SyncFile.found("old-copy", SyncFile.Read.Ok(mine), local) as SyncFile.Found.Unreadable
        assertEquals("a copy of this device's own file", found.reason)
        assertEquals("This phone", found.name)
        assertEquals(mine.written, found.written)
    }

    @Test
    fun `damaged, too big and newer files each say why`() {
        assertTrue(SyncFile.found("x", SyncFile.Read.Damaged, local) is SyncFile.Found.Unreadable)
        assertEquals("too big or too slow to read", (SyncFile.found("x", null, local) as SyncFile.Found.Unreadable).reason)
        assertEquals(2, (SyncFile.found("x", SyncFile.Read.Newer(2), local) as SyncFile.Found.Newer).format)
    }
}
