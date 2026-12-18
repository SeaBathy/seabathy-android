package au.opendepth.app.tides

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

/** The chart's days are kept with the tide settings: 1, 3, 5 or 7, else one day. */
class TideChartDaysSettingTest {

    @Test
    fun `one day until something else is chosen`() {
        assertEquals(1, TideSettings().chartDays)
        assertEquals(1, TideSettingsRepository(MapPrefs()).load().chartDays)
    }

    @Test
    fun `the choice is kept, and the other settings with it`() {
        val prefs = MapPrefs()
        val repository = TideSettingsRepository(prefs)
        val chosen = TideSettings(mode = TideMode.MODEL, placeId = "reef", locationChosen = true, chartDays = 5)
        repository.save(chosen)
        assertEquals(5, prefs.values["tide_chart_days"])
        assertEquals(chosen, TideSettingsRepository(prefs).load())
        repository.save(chosen.copy(chartDays = 7))
        assertEquals(7, TideSettingsRepository(prefs).load().chartDays)
    }

    @Test
    fun `anything but 1, 3, 5 or 7 reads as one day`() {
        for (stored in listOf(0, 2, 4, 14, -3)) {
            val prefs = MapPrefs().apply { values["tide_chart_days"] = stored }
            assertEquals("$stored", 1, TideSettingsRepository(prefs).load().chartDays)
        }
        // Written by something else as text: one day, not a crash.
        assertEquals(1, TideSettingsRepository(MapPrefs().apply { values["tide_chart_days"] = "3" }).load().chartDays)
        val prefs = MapPrefs()
        TideSettingsRepository(prefs).save(TideSettings(chartDays = 4))
        assertEquals(1, prefs.values["tide_chart_days"])
    }

    @Test
    fun `bite times are on until turned off, and the choice is kept`() {
        assertEquals(true, TideSettings().biteTimes)
        assertEquals(true, TideSettingsRepository(MapPrefs()).load().biteTimes)
        val prefs = MapPrefs()
        TideSettingsRepository(prefs).save(TideSettings(biteTimes = false, chartDays = 3))
        assertEquals(false, prefs.values["tide_bite_times"])
        val loaded = TideSettingsRepository(prefs).load()
        assertEquals(false, loaded.biteTimes)
        assertEquals(3, loaded.chartDays)
        TideSettingsRepository(prefs).save(loaded.copy(biteTimes = true))
        assertEquals(true, TideSettingsRepository(prefs).load().biteTimes)
        // Written by something else as text: on, not a crash.
        assertEquals(true, TideSettingsRepository(MapPrefs().apply { values["tide_bite_times"] = "no" }).load().biteTimes)
    }

    /** Values in a map, typed as they were put. */
    private class MapPrefs : SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        override fun getString(key: String?, defValue: String?) = values[key] as String? ?: defValue
        override fun getInt(key: String?, defValue: Int) = values[key] as Int? ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean) = values[key] as Boolean? ?: defValue
        override fun getLong(key: String?, defValue: Long) = values[key] as Long? ?: defValue
        override fun getFloat(key: String?, defValue: Float) = values[key] as Float? ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?) = defValues
        override fun contains(key: String?) = values.containsKey(key)
        override fun getAll(): MutableMap<String, *> = values
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            override fun putString(key: String?, value: String?) = apply { values[key!!] = value }
            override fun putInt(key: String?, value: Int) = apply { values[key!!] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { values[key!!] = value }
            override fun putLong(key: String?, value: Long) = apply { values[key!!] = value }
            override fun putFloat(key: String?, value: Float) = apply { values[key!!] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = this
            override fun remove(key: String?) = apply { values.remove(key!!) }
            override fun clear() = apply { values.clear() }
            override fun apply() = Unit
            override fun commit() = true
        }
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
