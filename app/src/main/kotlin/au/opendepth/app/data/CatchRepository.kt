package au.opendepth.app.data

import android.content.SharedPreferences
import au.opendepth.app.model.Catch
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

/**
 * The catch log, as JSON in the main settings (so it goes into every backup and comes back with
 * a restore), with the waypoints' guards: only plain photo file names are kept, and a list that
 * can't be read is copied aside rather than lost.
 */
class CatchRepository(
    private val preferences: SharedPreferences,
    private val gson: Gson
) {
    fun load(): List<Catch> {
        val raw = preferences.getString(KEY, null) ?: return emptyList()
        return runCatching {
            val type = object : TypeToken<List<Catch?>>() {}.type
            val list = gson.fromJson<List<Catch?>>(raw, type) ?: emptyList()
            list.mapNotNull(::fixUp)
        }.getOrElse { error ->
            preferences.preserveUnreadable(KEY, raw, error)
            emptyList()
        }
    }

    fun save(catches: List<Catch>) {
        preferences.edit().putString(KEY, gson.toJson(catches)).apply()
    }

    companion object {
        /** The key in the main settings; AppBackup counts it for the restore summary. */
        const val KEY = "catches"

        /**
         * A catch as read, with the fields Gson left null (missing from older or partial JSON)
         * given their defaults; null when it can't be one (no id, no place).
         */
        @Suppress("USELESS_CAST", "SENSELESS_COMPARISON")
        internal fun fixUp(raw: Catch?): Catch? {
            val c = raw ?: return null
            val id = (c.id as String?)?.takeIf { it.isNotBlank() } ?: return null
            if (!c.lat.isFinite() || !c.lng.isFinite() || c.lat !in -90.0..90.0 || c.lng !in -180.0..180.0) return null
            return c.copy(
                id = id,
                at = (c.at as String?)?.takeIf { it == Catch.AT_BOAT || it == Catch.AT_CROSSHAIR || it == Catch.AT_TYPED } ?: Catch.AT_CROSSHAIR,
                species = (c.species as String?).orEmpty(),
                kind = c.kind?.takeIf { it == Catch.PELAGIC || it == Catch.DEMERSAL },
                // A photo name from a restored backup: only a plain name, so deleting the catch can
                // never reach a file outside the photos folder.
                photo = c.photo?.takeIf(::isPlainFileName),
                conditions = (c.conditions as List<String?>?).orEmpty().filterNotNull()
            )
        }

        internal fun isPlainFileName(n: String): Boolean =
            n.isNotEmpty() && n != "." && n != ".." && n == java.io.File(n).name &&
                !n.contains('\\') && !n.contains('/') && !n.contains('\u0000')
    }
}
