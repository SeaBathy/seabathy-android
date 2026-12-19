package au.opendepth.app.data

import au.opendepth.app.model.Catch
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** The catch log's change times and deletions, kept for sync like the waypoints'. */
class CatchStoreStampTest {

    private val prefs = CatchPrefs()
    private var clock = 1_000L
    private val tombstones = SyncTombstones(prefs)
    private fun store() = CatchStore(CatchRepository(prefs, Gson()), tombstones) { clock }

    @Test
    fun `save stamps only the catches that changed`() {
        val first = store()
        val a = first.add(-33.85, 151.27, Catch.AT_BOAT, takenMillis = 500L, now = 1_000L)
        val b = first.add(-33.86, 151.28, Catch.AT_BOAT, takenMillis = 600L, now = 1_000L)
        first.save()

        clock = 4_000L
        val s = store().apply { load() }
        s.byId(a.id)!!.species = "Snapper"
        s.save()
        assertEquals(4_000L, s.byId(a.id)!!.updated)
        assertEquals(1_000L, s.byId(b.id)!!.updated)
        clock = 8_000L
        s.save()
        assertEquals(4_000L, s.byId(a.id)!!.updated)
    }

    @Test
    fun `remove records a deletion and replaceAll keeps the live list`() {
        val s = store()
        val live = s.all
        val a = s.add(-33.85, 151.27, Catch.AT_BOAT, 500L)
        clock = 2_000L
        s.remove(a)
        assertEquals(mapOf(a.id to 2_000L), tombstones.of(SyncTombstones.CATCH))

        val incoming = Catch(id = "x", takenMillis = 1L, lat = -32.0, lng = 115.7, species = "Dhufish", created = 3L, updated = 3L)
        s.replaceAll(listOf(incoming))
        assertSame(live, s.all)
        clock = 9_000L
        s.save()
        assertEquals(3L, s.byId("x")!!.updated)
    }
}
