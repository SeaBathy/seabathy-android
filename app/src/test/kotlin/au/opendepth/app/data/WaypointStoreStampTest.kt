package au.opendepth.app.data

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Change times and deletions kept for sync between devices. */
class WaypointStoreStampTest {

    private val prefs = CatchPrefs()
    private var clock = 1_000L
    private val tombstones = SyncTombstones(prefs)
    private fun store() = WaypointStore(WaypointRepository(prefs, Gson()), tombstones) { clock }

    @Test
    fun `save stamps only the waypoints that changed`() {
        val first = store()
        val a = first.add("Reef", -27.95, 153.43, "#EF4444", null, now = 1_000L)
        val b = first.add("Ramp", -27.96, 153.42, "#EF4444", null, now = 1_000L)
        first.save()

        clock = 5_000L
        val s = store().apply { load() }
        // An editor changes the name in place, as the waypoint editor does.
        s.byId(a.id)!!.name = "Reef north"
        s.save()
        assertEquals(5_000L, s.byId(a.id)!!.updated)
        assertEquals(1_000L, s.byId(b.id)!!.updated)

        // Saved again with nothing changed: no new stamp.
        clock = 9_000L
        s.save()
        assertEquals(5_000L, s.byId(a.id)!!.updated)
    }

    @Test
    fun `an older waypoint without times is stamped when first saved`() {
        prefs.values["wpts"] = """[{"id":"old","name":"Old mark","lat":-33.85,"lng":151.27,"color":"#EF4444","icon":"pin"}]"""
        clock = 7_000L
        val s = store().apply { load() }
        s.save()
        // Not changed: it keeps no time (it counts from 0 in a merge).
        assertEquals(null, s.byId("old")!!.updated)
        s.byId("old")!!.desc = "Kelp"
        s.save()
        assertEquals(7_000L, s.byId("old")!!.updated)
    }

    @Test
    fun `remove records a deletion`() {
        val s = store()
        val a = s.add("Reef", -27.95, 153.43, "#EF4444", null)
        clock = 3_000L
        s.remove(a)
        assertEquals(mapOf(a.id to 3_000L), tombstones.of(SyncTombstones.WAYPOINT))
        assertTrue(tombstones.of(SyncTombstones.CATCH).isEmpty())
    }

    @Test
    fun `replaceAll keeps the live list and stamps nothing`() {
        val s = store()
        val live = s.all
        s.add("Reef", -27.95, 153.43, "#EF4444", null, now = 1_000L)
        val incoming = au.opendepth.app.model.Waypoint(id = "x", name = "From the tablet", lat = -20.27, lng = 148.72, created = 2_000L, updated = 2_000L)
        s.replaceAll(listOf(incoming))
        assertSame(live, s.all)
        assertEquals(listOf(incoming), live)
        clock = 50_000L
        s.save()
        assertEquals(2_000L, s.byId("x")!!.updated)
    }
    @Test
    fun `a photo added to the list in place counts as a change`() {
        val s = store()
        val a = s.add("Reef", -27.95, 153.43, "#EF4444", null, now = 1_000L)
        s.save()
        clock = 4_000L
        a.photos = (a.photos ?: mutableListOf()).also { it += au.opendepth.app.model.WaypointPhoto("p1.jpg", 3_000L) }
        s.save()
        assertEquals(4_000L, a.updated)
        clock = 6_000L
        a.photos!! += au.opendepth.app.model.WaypointPhoto("p2.jpg", 5_000L, listOf("Calm"))
        s.save()
        assertEquals(6_000L, a.updated)
    }

    @Test
    fun `an older photo without its conditions saves without a change`() {
        // Gson leaves the photo's list null, which Kotlin's own hash of it can't take.
        prefs.values["wpts"] = """[{"id":"old","name":"Old mark","lat":-33.85,"lng":151.27,"color":"#EF4444","icon":"pin","updated":2000,""" +
            """"photos":[{"file":"a.jpg","takenMillis":1500}]}]"""
        clock = 7_000L
        val s = store().apply { load() }
        s.save()
        assertEquals(2_000L, s.byId("old")!!.updated)
        s.byId("old")!!.name = "Old mark east"
        s.save()
        assertEquals(7_000L, s.byId("old")!!.updated)
    }
}
