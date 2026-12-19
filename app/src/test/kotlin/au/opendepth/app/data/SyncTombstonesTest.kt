package au.opendepth.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SyncTombstonesTest {

    private val day = 24 * 60 * 60 * 1000L

    @Test
    fun `kinds are kept apart and old deletions are dropped`() {
        val prefs = CatchPrefs()
        val t = SyncTombstones(prefs)
        t.record(SyncTombstones.WAYPOINT, "a", 200 * day)
        t.record(SyncTombstones.TRACK, "a", 300 * day)
        t.record(SyncTombstones.CATCH, "b", 400 * day)
        // Written at day 400: the day-200 waypoint deletion is past 180 days and goes.
        assertTrue(t.of(SyncTombstones.WAYPOINT).isEmpty())
        assertEquals(mapOf("a" to 300 * day), t.of(SyncTombstones.TRACK))
        assertEquals(mapOf("b" to 400 * day), t.of(SyncTombstones.CATCH))

        t.replace(SyncTombstones.TRACK, mapOf("c" to 401 * day), now = 401 * day)
        assertEquals(mapOf("c" to 401 * day), t.of(SyncTombstones.TRACK))
        assertEquals(mapOf("catch:b" to 400 * day, "track:c" to 401 * day), t.all())
    }

    @Test
    fun `a damaged list reads as empty`() {
        val prefs = CatchPrefs()
        prefs.values[SyncTombstones.KEY] = "{oops"
        assertTrue(SyncTombstones(prefs).all().isEmpty())
    }
}
