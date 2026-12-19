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

    @Test
    fun withSyncOnEachDeviceManagesOnlyItsOwnTaggedBackups() {
        val mine = "a1b2c3"
        val name = "SeaBathy-backup-2026-12-13-$mine.zip"
        val children = listOf(
            "m1" to "SeaBathy-backup-2026-12-07-$mine.zip",
            "m2" to "SeaBathy-backup-2026-12-08-$mine.zip",
            "m3" to "SeaBathy-backup-2026-12-09-$mine.zip",
            "m4" to "SeaBathy-backup-2026-12-10-$mine.zip",
            "m5" to "SeaBathy-backup-2026-12-11-$mine.zip",
            "mt" to name,
            "o1" to "SeaBathy-backup-2026-12-01-zz9988.zip",
            "o2" to "SeaBathy-backup-2026-12-13-zz9988.zip",
            "ou" to "SeaBathy-unfinished-backup-2026-12-12-zz9988.zip",
            "mu" to "SeaBathy-unfinished-backup-2026-12-12-$mine.zip",
            "legacy" to "SeaBathy-backup-2026-11-01.zip",
            "desk" to "SeaBathy-Desktop-backup-2026-12-01.zip"
        )
        val plan = BackupFeature.planFolder(children, name, mine)
        assertEquals(listOf("mt"), plan.replace)
        assertEquals(listOf("m1"), plan.prune)
        assertEquals(listOf("mu"), plan.leftovers)

        // The other device, with its own tag, never touches this one's.
        val other = BackupFeature.planFolder(children, "SeaBathy-backup-2026-12-13-zz9988.zip", "zz9988")
        assertEquals(listOf("o2"), other.replace)
        assertTrue(other.prune.isEmpty())
        assertEquals(listOf("ou"), other.leftovers)

        // A phone without sync manages only untagged backups.
        val plain = BackupFeature.planFolder(children, today, null)
        assertTrue(plain.replace.isEmpty())
        assertTrue(plain.prune.isEmpty())
        assertTrue(plain.leftovers.isEmpty())
    }

    @Test
    fun withSyncOnUntaggedBackupsAreLeftAloneAndOldTaggedOnesArePrunedOnceItIsOff() {
        val mine = "a1b2c3"
        val name = "SeaBathy-backup-2026-12-13-$mine.zip"
        val children = listOf(
            "u1" to "SeaBathy-backup-2026-12-01.zip",
            "u2" to "SeaBathy-backup-2026-12-02.zip",
            "u3" to "SeaBathy-backup-2026-12-03.zip",
            "m1" to "SeaBathy-backup-2026-12-04-$mine.zip",
            "m2" to "SeaBathy-backup-2026-12-05-$mine.zip",
            "m3" to "SeaBathy-backup-2026-12-06-$mine.zip",
            "o" to "SeaBathy-backup-2026-12-12-zz9988.zip",
            "desk" to "SeaBathy-Desktop-backup-2026-12-01.zip"
        )
        // Sync on: untagged ones may be another phone's without sync, so only this device's go.
        assertTrue(BackupFeature.planFolder(children, name, mine).prune.isEmpty())
        // Sync off again: today's is untagged, and this device's tagged ones from then are pruned
        // with the untagged ones, newest five kept; another device's and the Desktop's never.
        val off = BackupFeature.planFolder(children, today, null, pastTag = mine)
        assertEquals(listOf("u2", "u1"), off.prune)
        // Never synced: only untagged ones.
        assertTrue(BackupFeature.planFolder(children, today, null).prune.isEmpty())
        assertTrue(BackupFeature.backupName(0L, mine).endsWith("-$mine.zip"))
        assertFalse(BackupFeature.backupName(0L, null).contains(mine))
    }
}
