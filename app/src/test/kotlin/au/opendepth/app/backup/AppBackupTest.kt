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

class AppBackupTest {
    @get:Rule val temp = TemporaryFolder()

    @Test
    fun phoneBackupRoundTrips() {
        val from = MemoryPrefs()
        from.edit().putString("wpts", """[{"id":"a","name":"Reef"}]""").putBoolean("flag", true).putInt("n", 7)
            .putLong("l", 9_000_000_000L).putFloat("f", 0.5f).putStringSet("set", setOf("x", "y"))
            .putString("overlay_layers_v2", "[local files]").putString(AppBackup.KEY_FOLDER, "content://x").commit()
        val oldFiles = temp.newFolder("old")
        File(oldFiles, "tracks").apply { mkdirs() }.resolve("t1.csv").writeText("1,2,3\n")
        File(oldFiles, "photos").apply { mkdirs() }.resolve("p.jpg").writeBytes(byteArrayOf(1, 2, 3))
        val bytes = ByteArrayOutputStream().also { AppBackup.write(from, oldFiles, it, "test", 1_000L) }.toByteArray()

        val newFiles = temp.newFolder("new")
        File(newFiles, "tracks").apply { mkdirs() }.resolve("stale.csv").writeText("old")
        val summary = AppBackup.stage(ByteArrayInputStream(bytes), newFiles)!!
        assertEquals(1, summary.waypoints)
        assertEquals(1, summary.tracks)
        assertEquals(1, summary.photos)
        assertTrue(AppBackup.commitStaged(newFiles))

        val to = MemoryPrefs()
        to.edit().putString("overlay_layers_v2", "[this phone]").putString("gone", "x").commit()
        assertTrue(AppBackup.applyPending(to, newFiles))
        assertEquals("""[{"id":"a","name":"Reef"}]""", to.getString("wpts", null))
        assertEquals(true, to.getBoolean("flag", false))
        assertEquals(7, to.getInt("n", 0))
        assertEquals(9_000_000_000L, to.getLong("l", 0))
        assertEquals(0.5f, to.getFloat("f", 0f))
        assertEquals(setOf("x", "y"), to.getStringSet("set", null))
        // This phone's own layer list and folder stay; the backup's are never written.
        assertEquals("[this phone]", to.getString("overlay_layers_v2", null))
        assertNull(to.getString(AppBackup.KEY_FOLDER, null))
        assertNull(to.getString("gone", null))
        assertTrue(File(newFiles, "tracks/t1.csv").exists())
        assertFalse(File(newFiles, "tracks/stale.csv").exists())
        assertTrue(File(newFiles, "photos/p.jpg").exists())
        assertFalse(AppBackup.applyPending(to, newFiles))
    }

    @Test
    fun timeZoneForTimesShownRoundTrips() {
        val from = MemoryPrefs()
        try {
            au.opendepth.app.util.DisplayTime.set(from, "Australia/Perth")
            val bytes = ByteArrayOutputStream().also { AppBackup.write(from, temp.newFolder("tzFrom"), it, "test", 1_000L) }.toByteArray()
            val files = temp.newFolder("tzTo")
            AppBackup.stage(ByteArrayInputStream(bytes), files)!!
            assertTrue(AppBackup.commitStaged(files))
            val to = MemoryPrefs()
            assertTrue(AppBackup.applyPending(to, files))
            assertEquals("Australia/Perth", to.getString(au.opendepth.app.util.DisplayTime.KEY, null))
            // Read at the next start, as the app does.
            au.opendepth.app.util.DisplayTime.chosen = au.opendepth.app.util.DisplayTime.PHONE
            au.opendepth.app.util.DisplayTime.load(to)
            assertEquals("Australia/Perth", au.opendepth.app.util.DisplayTime.chosen)
        } finally {
            au.opendepth.app.util.DisplayTime.chosen = au.opendepth.app.util.DisplayTime.PHONE
        }
    }

    @Test
    fun desktopBackupAddsWaypoints() {
        val bytes = zip(
            AppBackup.MANIFEST to """{"format":1,"app":"desktop","created":5,"portable":{"wpts":"[{\"id\":\"a\"},{\"id\":\"b\"}]","saved_routes":"[]"}}"""
        )
        val files = temp.newFolder("d")
        assertEquals(2, AppBackup.stage(ByteArrayInputStream(bytes), files)!!.waypoints)
        assertTrue(AppBackup.commitStaged(files))
        val prefs = MemoryPrefs()
        prefs.edit().putString("wpts", """[{"id":"a","name":"mine"}]""").putString("other", "kept").commit()
        assertTrue(AppBackup.applyPending(prefs, files))
        assertEquals("""[{"id":"a","name":"mine"},{"id":"b"}]""", prefs.getString("wpts", null))
        assertEquals("kept", prefs.getString("other", null))
    }

    @Test
    fun rejectsOtherFilesAndUnsafePaths() {
        val files = temp.newFolder("x")
        assertNull(AppBackup.stage(ByteArrayInputStream(zip("hello.txt" to "hi")), files))
        val bytes = zip(
            AppBackup.MANIFEST to """{"format":1,"app":"android","created":1,"settings":{}}""",
            "tracks/../../evil.csv" to "x",
            "other/a.txt" to "x"
        )
        AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        assertTrue(AppBackup.commitStaged(files))
        AppBackup.applyPending(MemoryPrefs(), files)
        assertFalse(File(files.parentFile, "evil.csv").exists())
        assertFalse(File(files, "other/a.txt").exists())
    }

    @Test
    fun catchesGoIntoTheBackupAndAreCounted() {
        val catches = """[{"id":"c1","takenMillis":5,"lat":-33.85,"lng":151.25,"species":"Snapper"},""" +
            """{"id":"c2","takenMillis":6,"lat":-28.0,"lng":153.5,"species":"Flathead"}]"""
        val from = MemoryPrefs()
        from.edit().putString(AppBackup.KEY_CATCHES, catches).commit()
        val bytes = ByteArrayOutputStream().also { AppBackup.write(from, temp.newFolder("cFrom"), it, "test", 1_000L) }.toByteArray()
        val files = temp.newFolder("cTo")
        val summary = AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        assertEquals(2, summary.catches)
        assertTrue(AppBackup.commitStaged(files))
        val to = MemoryPrefs()
        assertTrue(AppBackup.applyPending(to, files))
        assertEquals(catches, to.getString(AppBackup.KEY_CATCHES, null))
    }

    @Test
    fun aBackupFromBeforeCatchesCountsNone() {
        val bytes = zip(
            AppBackup.MANIFEST to """{"format":1,"app":"android","created":1,"waypoints":0,"routes":0,"settings":{}}"""
        )
        val summary = AppBackup.stage(ByteArrayInputStream(bytes), temp.newFolder("old"))!!
        assertEquals(0, summary.catches)
        assertEquals(1, AppBackup.FORMAT)
    }

    @Test
    fun theOfflineTestIsNeverBackedUpOrRestored() {
        val key = au.opendepth.app.util.NetworkGate.KEY_UNTIL
        val from = MemoryPrefs()
        from.edit().putLong(key, 9_000_000_000_000L).putString("wpts", "[]").commit()
        val oldFiles = temp.newFolder("old")
        val bytes = ByteArrayOutputStream().also { AppBackup.write(from, oldFiles, it, "test", 1_000L) }.toByteArray()
        val manifest = java.util.zip.ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            generateSequence { z.nextEntry }.first { it.name == AppBackup.MANIFEST }
            z.readBytes().decodeToString()
        }
        assertFalse(manifest, manifest.contains(key))

        // A backup that has it anyway (edited by hand) doesn't turn the test on.
        val forged = zip(AppBackup.MANIFEST to """{"format":1,"app":"android","created":1,"settings":{"$key":{"t":"l","v":9000000000000}}}""")
        val newFiles = temp.newFolder("new")
        AppBackup.stage(ByteArrayInputStream(forged), newFiles)!!
        assertTrue(AppBackup.commitStaged(newFiles))
        val to = MemoryPrefs()
        assertTrue(AppBackup.applyPending(to, newFiles))
        assertFalse(to.contains(key))
    }

    @Test
    fun syncKeysNeverGoIntoABackupAndStayThroughARestore() {
        val from = MemoryPrefs()
        from.edit().putString(SyncKeys.DEVICE_ID, "phone-a").putBoolean(SyncKeys.ON, true).putString(SyncKeys.DEVICE_NAME, "Pixel")
            .putLong(SyncKeys.LAST_IMPORT, 5L).putLong(SyncKeys.LAST_EXPORT, 6L).putLong(SyncKeys.LAST_TRY, 7L)
            .putString(SyncKeys.SEEN, "{}").putString(SyncKeys.DELETED, """{"waypoint:x":1}""").putString("wpts", "[]").commit()
        val bytes = ByteArrayOutputStream().also { AppBackup.write(from, temp.newFolder("sFrom"), it, "test", 1_000L) }.toByteArray()
        val manifest = java.util.zip.ZipInputStream(ByteArrayInputStream(bytes)).use { z ->
            generateSequence { z.nextEntry }.first { it.name == AppBackup.MANIFEST }
            z.readBytes().decodeToString()
        }
        for (key in listOf("sync_device_id", "sync_last_import", "sync_last_export", "sync_seen", "sync_deleted", "sync_on", "sync_device_name")) {
            assertTrue(key in SyncKeys.ALL)
            assertFalse(key, manifest.contains("\"$key\""))
        }

        // Restored on another phone: that phone keeps its own device id and sync state.
        val files = temp.newFolder("sTo")
        AppBackup.stage(ByteArrayInputStream(bytes), files)!!
        assertTrue(AppBackup.commitStaged(files))
        val to = MemoryPrefs()
        to.edit().putString(SyncKeys.DEVICE_ID, "phone-b").putString(SyncKeys.DELETED, """{"catch:y":2}""").commit()
        assertTrue(AppBackup.applyPending(to, files))
        assertEquals("phone-b", to.getString(SyncKeys.DEVICE_ID, null))
        assertEquals("""{"catch:y":2}""", to.getString(SyncKeys.DELETED, null))
        assertFalse(to.contains(SyncKeys.ON))
    }

    private fun zip(vararg entries: Pair<String, String>): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { z -> entries.forEach { (n, t) -> z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    /** In-memory [SharedPreferences] covering every type. */
    private class MemoryPrefs : SharedPreferences {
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
