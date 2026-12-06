package au.opendepth.app.data

import android.content.SharedPreferences
import au.opendepth.app.model.Waypoint
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class WaypointRepository(
    private val preferences: SharedPreferences,
    private val gson: Gson
) {
    fun load(): List<Waypoint> {
        val raw = preferences.getString(KEY_WAYPOINTS, "[]") ?: "[]"
        return runCatching {
            val type = object : TypeToken<List<Waypoint>>() {}.type
            val list = gson.fromJson<List<Waypoint>>(WaypointJsonMigrations.addMissingIcon(raw), type)
                ?: emptyList()
            // Photo names can come from a restored backup: keep only plain file names, so deleting
            // a waypoint can never reach files outside the photos folder.
            list.forEach { w ->
                w.photos = w.photos
                    ?.filter { p -> (p?.file as String?)?.let(::isPlainFileName) == true }
                    ?.toMutableList()
                    ?.takeIf { it.isNotEmpty() }
            }
            list
        }.getOrElse { error ->
            preferences.preserveUnreadable(KEY_WAYPOINTS, raw, error)
            emptyList()
        }
    }

    fun save(waypoints: List<Waypoint>) {
        preferences.edit().putString(KEY_WAYPOINTS, gson.toJson(waypoints)).apply()
    }

    private companion object {
        const val KEY_WAYPOINTS = "wpts"

        fun isPlainFileName(n: String): Boolean =
            n.isNotEmpty() && n != "." && n != ".." && n == java.io.File(n).name &&
                !n.contains('\\') && !n.contains('/') && !n.contains('\u0000')
    }
}
