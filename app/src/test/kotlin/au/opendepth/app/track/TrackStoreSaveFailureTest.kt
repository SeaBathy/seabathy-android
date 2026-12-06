package au.opendepth.app.track

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A track that can't be filed is neither lost nor listed as saved. */
class TrackStoreSaveFailureTest {
    @get:Rule val temp = TemporaryFolder()

    private fun points(n: Int) = (0 until n).map { TrackPoint(1_000L * it, -20.0 + it * 0.001, 148.9) }

    @Test
    fun aFailedFinishKeepsThePointsAndTheListInStep() {
        val store = TrackStore(temp.root)
        store.add("first", "First", points(3))
        points(5).forEach { store.append("rec", it) }
        // The index can't be written (as on a full phone): its temporary file's place is taken.
        File(temp.root, "index.json.tmp").mkdirs()

        try {
            store.finish("rec", "Recording")
            fail("finish should throw when the index can't be saved")
        } catch (expected: Exception) {
        }
        // Not listed as saved, here or after a restart, and its points are still there to file again.
        assertEquals(listOf("first"), store.summaries().map { it.id })
        assertEquals(listOf("first"), TrackStore(temp.root).summaries().map { it.id })
        assertEquals(5, store.points("rec").size)

        File(temp.root, "index.json.tmp").delete()
        assertTrue(store.finish("rec", "Recording") != null)
        assertEquals(setOf("first", "rec"), TrackStore(temp.root).summaries().map { it.id }.toSet())
    }
}
