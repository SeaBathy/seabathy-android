package au.opendepth.app.track

import au.opendepth.app.backup.SyncMerge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Saved tracks' change times and deletions, kept for sync between devices. */
class TrackStoreSyncTest {
    @get:Rule val temp = TemporaryFolder()

    private var clock = 1_000L
    private val deleted = mutableMapOf<String, Long>()

    // A short run off Sydney Heads.
    private val points = listOf(
        TrackPoint(100L, -33.83, 151.29),
        TrackPoint(200L, -33.84, 151.30),
        TrackPoint(300L, -33.85, 151.31)
    )

    private fun store() = TrackStore(temp.root, onDeleted = { id, at -> deleted[id] = at }) { clock }

    @Test
    fun `saving and renaming stamp the track`() {
        val s = store()
        assertEquals(1_000L, s.add("t1", "Trip", points)!!.updated)
        clock = 5_000L
        s.rename("t1", "Trip to the heads")
        val t = s.summary("t1")!!
        assertEquals(5_000L, t.renamed)
        assertEquals(5_000L, t.updated)
        assertEquals(5_000L, t.changedMillis)
    }

    @Test
    fun `delete records a deletion`() {
        val s = store()
        s.add("t1", "Trip", points)
        clock = 7_000L
        s.delete("t1")
        assertEquals(mapOf("t1" to 7_000L), deleted)
        // Deleting what isn't there notes nothing.
        s.delete("none")
        assertEquals(1, deleted.size)
    }

    @Test
    fun `the track being recorded is never exported`() {
        val s = store()
        s.add("done", "Trip", points)
        // Recording appends points but isn't in the list until it is finished.
        s.append("live", TrackPoint(400L, -33.86, 151.32))
        val f = SyncMerge.exportFile("dev", "Phone", 10_000L, emptyList(), emptyList(), s.summaries(), emptyMap(), recordingTrackId = "live")
        assertEquals(listOf("done"), f.tracks.map { it.id })
        // Even listed, the recording id is left out.
        val g = SyncMerge.exportFile("dev", "Phone", 10_000L, emptyList(), emptyList(),
            s.summaries() + TrackMath.summarise("live", "Now", points), emptyMap(), recordingTrackId = "live")
        assertEquals(listOf("done"), g.tracks.map { it.id })
    }

    @Test
    fun `another device's changes are applied as they came, without new stamps`() {
        val s = store()
        val theirs = TrackMath.summarise("t9", "Their trip", points).copy(updated = 3_000L)
        assertTrue(s.addSynced(theirs, points))
        assertFalse(s.addSynced(theirs, points))
        assertEquals(3_000L, s.summary("t9")!!.updated)
        assertEquals(3, s.points("t9").size)

        // An older rename is refused; a newer one taken.
        assertFalse(s.renameSynced(theirs.copy(name = "Old", updated = 2_000L)))
        assertTrue(s.renameSynced(theirs.copy(name = "Renamed", renamed = 4_000L, updated = 4_000L)))
        assertEquals("Renamed", s.summary("t9")!!.name)

        // An equal change time went to the other device in the merge: taken here too, so both agree.
        assertTrue(s.renameSynced(theirs.copy(name = "Same time", renamed = 4_000L, updated = 4_000L)))
        assertEquals("Same time", s.summary("t9")!!.name)
        // The same name with newer times: the times are taken, so the next sync sees nothing new.
        assertTrue(s.renameSynced(theirs.copy(name = "Same time", renamed = 4_200L, updated = 4_200L)))
        assertEquals(4_200L, s.summary("t9")!!.updated)
        assertFalse(s.renameSynced(theirs.copy(name = "Same time", renamed = 4_200L, updated = 4_200L)))

        // A deletion older than the last change here is refused; a newer one deletes without a new note.
        assertFalse(s.deleteSynced("t9", 3_500L))
        assertTrue(s.deleteSynced("t9", 4_500L))
        assertNull(s.summary("t9"))
        assertTrue(deleted.isEmpty())
        assertTrue(s.points("t9").isEmpty())
    }
}
