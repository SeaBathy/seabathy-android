package au.opendepth.app.backup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The daily backup's folder: one cut short never counts as a backup, and today's is replaced. */
class BackupFolderFix162Test {

    private val today = "SeaBathy-backup-2026-12-13.zip"

    @Test
    fun anUnfinishedBackupIsNeverCountedAndIsClearedFirst() {
        val unfinished = BackupFeature.unfinishedName(today)
        assertEquals("SeaBathy-unfinished-backup-2026-12-13.zip", unfinished)
        assertFalse(unfinished.startsWith("SeaBathy-backup-"))

        val plan = BackupFeature.planFolder(
            listOf(
                "a" to "SeaBathy-backup-2026-12-08.zip",
                "b" to "SeaBathy-backup-2026-12-09.zip",
                "c" to "SeaBathy-backup-2026-12-10.zip",
                "d" to "SeaBathy-backup-2026-12-11.zip",
                "u" to "SeaBathy-unfinished-backup-2026-12-12.zip",
                "x" to "holiday.jpg"
            ),
            today
        )
        assertEquals(listOf("u"), plan.leftovers)
        assertTrue(plan.replace.isEmpty())
        // Four older ones and today's make the five kept: the unfinished one takes no place.
        assertTrue(plan.prune.isEmpty())
    }

    @Test
    fun todaysEarlierBackupIsReplacedAndTheOldestPruned() {
        val plan = BackupFeature.planFolder(
            listOf(
                "t" to today,
                "a" to "SeaBathy-backup-2026-12-07.zip",
                "b" to "SeaBathy-backup-2026-12-08.zip",
                "c" to "SeaBathy-backup-2026-12-09.zip",
                "d" to "SeaBathy-backup-2026-12-10.zip",
                "e" to "SeaBathy-backup-2026-12-11.zip"
            ),
            today
        )
        assertEquals(listOf("t"), plan.replace)
        assertEquals(listOf("a"), plan.prune)
        assertTrue(plan.leftovers.isEmpty())
    }
}
