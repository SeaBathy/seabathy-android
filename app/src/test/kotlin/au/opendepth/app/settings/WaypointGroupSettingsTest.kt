package au.opendepth.app.settings

import android.content.SharedPreferences
import au.opendepth.app.data.WaypointRepository
import au.opendepth.app.data.WaypointStore
import au.opendepth.app.ui.WaypointSort
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaypointGroupSettingsTest {

    @Test
    fun clusteringIsOnUntilTurnedOff() {
        val prefs = MemoryPrefs()
        val settings = AppSettingsRepository(prefs)
        assertTrue(settings.loadWaypointClusters())
        settings.saveWaypointClusters(false)
        assertFalse(AppSettingsRepository(prefs).loadWaypointClusters())
        assertEquals(false, prefs.map["wpt_clusters"])
    }

    @Test
    fun hiddenGroupsSortAndLastGroupAreKept() {
        val prefs = MemoryPrefs()
        val settings = AppSettingsRepository(prefs)
        assertEquals(emptySet<String>(), settings.loadHiddenWaypointGroups())
        assertEquals(WaypointSort.ADDED, WaypointSort.byId(settings.loadWaypointSort()))
        assertNull(settings.loadLastWaypointGroup())

        settings.saveHiddenWaypointGroups(setOf("Reef", "Ramps"))
        settings.saveWaypointSort(WaypointSort.NEAREST.id)
        settings.saveLastWaypointGroup("Reef")

        val again = AppSettingsRepository(prefs)
        assertEquals(setOf("Reef", "Ramps"), again.loadHiddenWaypointGroups())
        assertEquals(WaypointSort.NEAREST, WaypointSort.byId(again.loadWaypointSort()))
        assertEquals("Reef", again.loadLastWaypointGroup())
        // Kept under plain keys, so a backup carries them.
        assertEquals(setOf("wpt_hidden_groups", "wpt_sort", "wpt_last_group"), prefs.map.keys)

        again.saveLastWaypointGroup(null)
        assertNull(again.loadLastWaypointGroup())
        assertFalse(prefs.map.containsKey("wpt_last_group"))
    }

    @Test
    fun aNewWaypointGetsItsGroupAndTimes() {
        val store = WaypointStore(WaypointRepository(MemoryPrefs(), Gson()))
        val waypoint = store.add("Reef", -27.95, 153.45, "#EF4444", null, group = "  Outer reef ", now = 1_234L)
        assertEquals("Outer reef", waypoint.group)
        assertEquals(1_234L, waypoint.created)
        assertEquals(1_234L, waypoint.updated)
        assertNull(store.add("Ramp", -27.96, 153.44, "#EF4444", null, group = " ").group)
        assertNull(store.add("Pin", -27.97, 153.43, "#EF4444", null).group)
    }

    @Test
    fun theGroupAndTimesAreSavedAndLoaded() {
        val prefs = MemoryPrefs()
        val store = WaypointStore(WaypointRepository(prefs, Gson()))
        store.add("Reef", -33.85, 151.3, "#EF4444", "notes", group = "Reefs", now = 5_000L)
        store.save()
        val again = WaypointStore(WaypointRepository(prefs, Gson())).apply { load() }
        val waypoint = again.all.single()
        assertEquals("Reefs", waypoint.group)
        assertEquals(5_000L, waypoint.created)
        assertEquals(5_000L, waypoint.updated)
    }

    /** In-memory [SharedPreferences]. */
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
