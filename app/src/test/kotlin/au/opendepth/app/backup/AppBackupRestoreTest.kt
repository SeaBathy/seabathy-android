package au.opendepth.app.backup

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A restore is applied only once confirmed, keeps the live anchor, and changes nothing when it fails. */
class AppBackupRestoreTest {
    @get:Rule val temp = TemporaryFolder()

    private fun backupOf(prefs: SharedPreferences, files: File): ByteArray =
        ByteArrayOutputStream().also { AppBackup.write(prefs, files, it, "test", 1_000L) }.toByteArray()

    private fun oldPhone(): ByteArray {
        val prefs = Prefs()
        prefs.edit().putString("wpts", """[{"id":"old","name":"Old"}]""").commit()
        val files = temp.newFolder("old")
        File(files, "tracks").apply { mkdirs() }.resolve("old.csv").writeText("1,2,3\n")
        return backupOf(prefs, files)
    }

    @Test
    fun aCancelledRestoreIsNeverApplied() {
        val bytes = oldPhone()
        val files = temp.newFolder("phone")
        File(files, "tracks").apply { mkdirs() }.resolve("new.csv").writeText("4,5,6\n")
        val prefs = Prefs()
        prefs.edit().putString("wpts", """[{"id":"new","name":"New"}]""").commit()

        AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        AppBackup.discardStaged(files)
        assertFalse(AppBackup.applyPending(prefs, files))
        assertEquals("""[{"id":"new","name":"New"}]""", prefs.getString("wpts", null))
        assertTrue(File(files, "tracks/new.csv").exists())
    }

    @Test
    fun aStagedRestoreLeftUnansweredIsDroppedAtTheNextStart() {
        val bytes = oldPhone()
        val files = temp.newFolder("phone")
        val prefs = Prefs()
        prefs.edit().putString("wpts", "[]").commit()
        AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        // The app was closed with the question still open.
        assertFalse(AppBackup.applyPending(prefs, files))
        assertEquals("[]", prefs.getString("wpts", null))
        assertFalse(AppBackup.commitStaged(files))
    }

    @Test
    fun aRestoreCancelledOnAnOlderVersionIsNotAppliedAfterTheUpdate() {
        val files = temp.newFolder("phone")
        File(files, "restore-pending.zip").writeBytes(oldPhone())
        val prefs = Prefs()
        prefs.edit().putString("wpts", "[]").commit()
        assertFalse(AppBackup.applyPending(prefs, files))
        assertEquals("[]", prefs.getString("wpts", null))
        assertFalse(File(files, "restore-pending.zip").exists())
    }

    @Test
    fun aConfirmedRestoreIsApplied() {
        val bytes = oldPhone()
        val files = temp.newFolder("phone")
        val prefs = Prefs()
        AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        assertTrue(AppBackup.commitStaged(files))
        assertTrue(AppBackup.applyPending(prefs, files))
        assertEquals("""[{"id":"old","name":"Old"}]""", prefs.getString("wpts", null))
        assertTrue(File(files, "tracks/old.csv").exists())
        assertFalse(AppBackup.takeRestoreFailed(files))
    }

    @Test
    fun theLiveAnchorAndRouteStayOutOfBackupsAndAreKeptOnRestore() {
        val from = Prefs()
        from.edit().putString("anchor_lat", "-20.1").putString("anchor_lng", "148.9").putString("anchor_radius_m", "40")
            .putLong("anchor_set_millis", 5L).putString("anchor_last_radius_m", "45")
            .putString("nav_active_points", "[old route]").putString("nav_active_name", "Old").commit()
        val bytes = backupOf(from, temp.newFolder("from"))
        val manifest = java.util.zip.ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            generateSequence { zip.nextEntry }.first { it.name == AppBackup.MANIFEST }
            zip.readBytes().decodeToString()
        }
        assertTrue(manifest.contains("anchor_last_radius_m"))
        assertFalse(manifest.contains("\"anchor_lat\""))
        assertFalse(manifest.contains("\"anchor_set_millis\""))
        assertFalse(manifest.contains("nav_active_points"))

        val files = temp.newFolder("to")
        val to = Prefs()
        // Anchored now, at a different spot.
        to.edit().putString("anchor_lat", "-21.0").putString("anchor_lng", "149.2").putLong("anchor_set_millis", 9L).commit()
        AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        assertTrue(AppBackup.commitStaged(files))
        assertTrue(AppBackup.applyPending(to, files))
        assertEquals("-21.0", to.getString("anchor_lat", null))
        assertEquals("149.2", to.getString("anchor_lng", null))
        assertEquals(9L, to.getLong("anchor_set_millis", 0L))
        assertNull(to.getString("anchor_radius_m", null))
        assertNull(to.getString("nav_active_points", null))
        // A preference, not live state: restored.
        assertEquals("45", to.getString("anchor_last_radius_m", null))
    }

    @Test
    fun aRestoreThatFailsPartWayChangesNothingAndSaysSo() {
        // A backup whose track can't be read to the end (as when the phone runs out of space mid-way).
        val from = Prefs()
        from.edit().putString("wpts", """[{"id":"old"}]""").commit()
        val fromFiles = temp.newFolder("from")
        File(fromFiles, "tracks").apply { mkdirs() }.resolve("old.csv").writeBytes(ByteArray(40_000).also { java.util.Random(1).nextBytes(it) })
        val bytes = backupOf(from, fromFiles)

        val files = temp.newFolder("phone")
        File(files, "tracks").apply { mkdirs() }.resolve("new.csv").writeText("4,5,6\n")
        val prefs = Prefs()
        prefs.edit().putString("wpts", """[{"id":"new"}]""").commit()
        AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        assertTrue(AppBackup.commitStaged(files))
        File(files, "restore-confirmed.zip").writeBytes(bytes.copyOf(bytes.size / 2))

        assertFalse(AppBackup.applyPending(prefs, files))
        assertEquals("""[{"id":"new"}]""", prefs.getString("wpts", null))
        assertTrue(File(files, "tracks/new.csv").exists())
        assertFalse(File(files, "tracks/old.csv").exists())
        assertFalse(File(files, "restore-unpack").exists())
        assertTrue(AppBackup.takeRestoreFailed(files))
        assertFalse(AppBackup.takeRestoreFailed(files))
        assertFalse(AppBackup.applyPending(prefs, files))
    }

    @Test
    fun aDamagedConfirmedRestoreSaysSo() {
        val files = temp.newFolder("phone")
        val bytes = ByteArrayOutputStream().also { out ->
            ZipOutputStream(out).use { z ->
                z.putNextEntry(ZipEntry(AppBackup.MANIFEST)); z.write("""{"format":1,"app":"android","created":1}""".toByteArray()); z.closeEntry()
            }
        }.toByteArray()
        AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        assertTrue(AppBackup.commitStaged(files))
        val prefs = Prefs()
        prefs.edit().putString("wpts", "[]").commit()
        assertFalse(AppBackup.applyPending(prefs, files))
        assertEquals("[]", prefs.getString("wpts", null))
        assertTrue(AppBackup.takeRestoreFailed(files))
    }

    @Test
    fun theTrackBeingRecordedKeepsItsPointsThroughARestore() {
        // The backup was made earlier in the same recording, and has another track too.
        val from = Prefs()
        val fromFiles = temp.newFolder("from")
        File(fromFiles, "tracks").apply { mkdirs() }.resolve("live.csv").writeText("1,2,3\n")
        File(fromFiles, "tracks/old.csv").writeText("7,8,9\n")
        val bytes = backupOf(from, fromFiles)

        val files = temp.newFolder("phone")
        File(files, "tracks").apply { mkdirs() }.resolve("live.csv").writeText("1,2,3\n4,5,6\n")
        val prefs = Prefs()
        AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        assertTrue(AppBackup.commitStaged(files, recordingTrackId = "live"))
        assertTrue(AppBackup.applyPending(prefs, files))

        assertEquals("1,2,3\n4,5,6\n", File(files, "tracks/live.csv").readText())
        assertTrue(File(files, "tracks/old.csv").exists())
        assertFalse(File(files, "restore-live-track.csv").exists())
        assertFalse(File(files, "restore-keep-track").exists())
    }

    @Test
    fun withNoRecordingTheBackupsTracksReplaceThePhones() {
        val from = Prefs()
        val fromFiles = temp.newFolder("from")
        File(fromFiles, "tracks").apply { mkdirs() }.resolve("t.csv").writeText("1,2,3\n")
        val bytes = backupOf(from, fromFiles)

        val files = temp.newFolder("phone")
        File(files, "tracks").apply { mkdirs() }.resolve("t.csv").writeText("1,2,3\n4,5,6\n")
        AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        assertTrue(AppBackup.commitStaged(files))
        assertTrue(AppBackup.applyPending(Prefs(), files))
        assertEquals("1,2,3\n", File(files, "tracks/t.csv").readText())
    }

    @Test
    fun aRestoreStoppedPartWayThroughTheSwapStillPutsTheRecordingBack() {
        val bytes = oldPhone()
        val files = temp.newFolder("phone")
        File(files, "tracks").apply { mkdirs() }.resolve("live.csv").writeText("1,2,3\n4,5,6\n")
        AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        assertTrue(AppBackup.commitStaged(files, recordingTrackId = "live"))
        // As a run killed mid-swap leaves it: the recording set aside, the tracks folder gone.
        File(files, "tracks/live.csv").copyTo(File(files, "restore-live-track.csv"))
        File(files, "tracks").deleteRecursively()

        assertTrue(AppBackup.applyPending(Prefs(), files))
        assertEquals("1,2,3\n4,5,6\n", File(files, "tracks/live.csv").readText())
        assertTrue(File(files, "tracks/old.csv").exists())
        assertFalse(File(files, "restore-live-track.csv").exists())
    }

    @Test
    fun aRestoreThatFailsLeavesTheRecordingAsItWas() {
        // A backup whose track can't be read to the end, as in aRestoreThatFailsPartWayChangesNothingAndSaysSo.
        val fromFiles = temp.newFolder("from")
        File(fromFiles, "tracks").apply { mkdirs() }.resolve("old.csv").writeBytes(ByteArray(40_000).also { java.util.Random(1).nextBytes(it) })
        val bytes = backupOf(Prefs(), fromFiles)
        val files = temp.newFolder("phone")
        File(files, "tracks").apply { mkdirs() }.resolve("live.csv").writeText("1,2,3\n4,5,6\n")
        AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        assertTrue(AppBackup.commitStaged(files, recordingTrackId = "live"))
        File(files, "restore-confirmed.zip").writeBytes(bytes.copyOf(bytes.size / 2))

        assertFalse(AppBackup.applyPending(Prefs(), files))
        assertEquals("1,2,3\n4,5,6\n", File(files, "tracks/live.csv").readText())
        assertFalse(File(files, "restore-live-track.csv").exists())
        assertFalse(File(files, "restore-keep-track").exists())
    }

    @Test
    fun aFileThatIsntAZipIsTurnedAwayWithoutBeingCopied() {
        val files = temp.newFolder("phone")
        var read = 0
        val video = object : java.io.InputStream() {
            override fun read(): Int = if (read++ < 10_000_000) 0x41 else -1
        }
        assertNull(AppBackup.stage(video, files))
        assertTrue(read < 100_000)
        assertFalse(File(files, "restore-candidate.zip.tmp").exists())
    }

    @Test
    fun aBackupThatCantBeReadToTheEndLeavesNoPartCopy() {
        val bytes = oldPhone()
        val files = temp.newFolder("phone")
        val dropsOut = object : java.io.InputStream() {
            var at = 0
            override fun read(): Int {
                if (at >= bytes.size / 2) throw java.io.IOException("connection lost")
                return bytes[at++].toInt() and 0xFF
            }
        }
        try {
            AppBackup.stage(dropsOut, files)
            org.junit.Assert.fail("a read that fails should be reported")
        } catch (e: java.io.IOException) {
            // Reported to the caller, not taken for "not a backup".
        }
        assertFalse(File(files, "restore-candidate.zip.tmp").exists())
        assertFalse(File(files, "restore-candidate.zip").exists())
    }

    /** In-memory [SharedPreferences]. */
    private class Prefs : SharedPreferences {
        val map = LinkedHashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = LinkedHashMap(map)
        override fun getString(key: String, defValue: String?) = map[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?) = (map[key] as? Set<String>)?.toMutableSet() ?: defValues
        override fun getInt(key: String, defValue: Int) = map[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long) = map[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float) = map[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean) = map[key] as? Boolean ?: defValue
        override fun contains(key: String) = key in map
        override fun edit(): SharedPreferences.Editor = Editor()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}

        inner class Editor : SharedPreferences.Editor {
            private val puts = LinkedHashMap<String, Any?>()
            private val removes = mutableSetOf<String>()
            private var clear = false
            override fun putString(k: String, v: String?) = apply { puts[k] = v }
            override fun putStringSet(k: String, v: MutableSet<String>?) = apply { puts[k] = v?.toSet() }
            override fun putInt(k: String, v: Int) = apply { puts[k] = v }
            override fun putLong(k: String, v: Long) = apply { puts[k] = v }
            override fun putFloat(k: String, v: Float) = apply { puts[k] = v }
            override fun putBoolean(k: String, v: Boolean) = apply { puts[k] = v }
            override fun remove(k: String) = apply { removes += k }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean {
                if (clear) map.clear()
                removes.forEach { map.remove(it) }
                map.putAll(puts)
                return true
            }
            override fun apply() { commit() }
        }
    }
}
