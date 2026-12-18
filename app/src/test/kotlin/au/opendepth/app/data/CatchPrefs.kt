package au.opendepth.app.data

import android.content.SharedPreferences

/** In-memory [SharedPreferences] holding strings, for the catch log tests (no Robolectric here). */
internal class CatchPrefs : SharedPreferences {
    val values = mutableMapOf<String, String>()

    override fun getString(key: String?, defValue: String?): String? = values[key] ?: defValue
    override fun contains(key: String?): Boolean = values.containsKey(key)
    override fun getAll(): MutableMap<String, *> = values.toMutableMap()
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
    override fun getInt(key: String?, defValue: Int): Int = defValue
    override fun getLong(key: String?, defValue: Long): Long = defValue
    override fun getFloat(key: String?, defValue: Float): Float = defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val puts = mutableMapOf<String, String?>()
        override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply { puts[key!!] = value }
        override fun remove(key: String?): SharedPreferences.Editor = apply { puts[key!!] = null }
        override fun apply() {
            puts.forEach { (k, v) -> if (v == null) values.remove(k) else values[k] = v }
        }
        override fun commit(): Boolean {
            apply()
            return true
        }
        override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = this
        override fun putInt(key: String?, value: Int): SharedPreferences.Editor = this
        override fun putLong(key: String?, value: Long): SharedPreferences.Editor = this
        override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = this
        override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = this
        override fun clear(): SharedPreferences.Editor = this
    }
}
