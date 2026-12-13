package au.opendepth.app.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The note beside a copied survey: the same document picked again unchanged is found, a changed one isn't. */
class PickedCopyFix162Test {

    private val uri = "content://com.android.providers.downloads.documents/document/msf%3A123"

    @Test
    fun theNoteReadsBackAsWritten() {
        val note = GeoTiffImporter.PickedCopy.parse(GeoTiffImporter.PickedCopy.note(uri, 120_000_000L, 1_765_000_000_000L))!!
        assertEquals(uri, note.uri)
        assertEquals(120_000_000L, note.size)
        assertEquals(1_765_000_000_000L, note.modified)
    }

    @Test
    fun unchangedOnlyWithTheSameSizeAndTime() {
        val note = GeoTiffImporter.PickedCopy.parse(GeoTiffImporter.PickedCopy.note(uri, 100L, 5L))!!
        assertTrue(note.sameAs(100L, 5L))
        // Exported again: a new time, even at the same size.
        assertFalse(note.sameAs(100L, 6L))
        assertFalse(note.sameAs(101L, 5L))
        assertFalse(note.sameAs(100L, null))
    }

    @Test
    fun withoutATimeItCountsAsChanged() {
        val note = GeoTiffImporter.PickedCopy.parse(GeoTiffImporter.PickedCopy.note(uri, 100L, null))!!
        assertNull(note.modified)
        assertFalse(note.sameAs(100L, null))
    }

    @Test
    fun anEmptyNoteIsNone() {
        assertNull(GeoTiffImporter.PickedCopy.parse(""))
        assertNull(GeoTiffImporter.PickedCopy.parse("\n\n"))
    }

    @Test
    fun theNoteGoesWithItsCopy() {
        assertEquals("reef_survey.tif", AppOwnedArtifacts.baseNameOf("reef_survey.tif.picked"))
    }
}
