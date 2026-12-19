package au.opendepth.app.data

import android.content.SharedPreferences
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * When waypoints, catches and tracks were deleted, so sync between devices can tell a deletion
 * from a record another device hasn't seen yet. Kept in the main settings under [KEY] as one JSON
 * map of "kind:id" to the time deleted (ms); entries older than [KEEP_MS] are dropped as it is
 * written. Not in backups (see AppBackup's SKIP): they belong to this phone's sync.
 */
class SyncTombstones(private val preferences: SharedPreferences) {

    /** Notes that [kind] record [id] was deleted at [at]. */
    fun record(kind: String, id: String, at: Long = System.currentTimeMillis()) = synchronized(LOCK) {
        val all = parse(preferences.getString(KEY, null))
        val key = "$kind:$id"
        if ((all[key] ?: Long.MIN_VALUE) < at) all[key] = at
        write(all, at)
    }

    /** The [kind] records deleted, by id. */
    fun of(kind: String): Map<String, Long> = synchronized(LOCK) {
        val prefix = "$kind:"
        parse(preferences.getString(KEY, null))
            .filterKeys { it.startsWith(prefix) }
            .mapKeys { it.key.removePrefix(prefix) }
    }

    /** Every deletion, as "kind:id" to ms. */
    fun all(): Map<String, Long> = synchronized(LOCK) { parse(preferences.getString(KEY, null)) }

    /** Puts [deleted] in place of the [kind] deletions kept (a sync learned them, or one came back). */
    fun replace(kind: String, deleted: Map<String, Long>, now: Long = System.currentTimeMillis()) = synchronized(LOCK) {
        val prefix = "$kind:"
        val all = parse(preferences.getString(KEY, null))
        all.keys.removeAll { it.startsWith(prefix) }
        deleted.forEach { (id, at) -> all[prefix + id] = at }
        write(all, now)
    }

    private fun write(all: Map<String, Long>, now: Long) {
        val kept = prune(all, now)
        preferences.edit().putString(KEY, JsonObject().apply { kept.forEach { (k, v) -> addProperty(k, v) } }.toString()).apply()
    }

    companion object {
        const val KEY = "sync_deleted"
        const val WAYPOINT = "waypoint"
        const val CATCH = "catch"
        const val TRACK = "track"
        /** How long a deletion is remembered: a device away longer than this may bring the record back. */
        const val KEEP_MS = 180L * 24 * 60 * 60 * 1000

        private val LOCK = Any()

        /** [deleted] without the entries older than [KEEP_MS] at [now]. */
        fun prune(deleted: Map<String, Long>, now: Long): Map<String, Long> =
            deleted.filterValues { now - it <= KEEP_MS }

        internal fun parse(raw: String?): MutableMap<String, Long> {
            val out = LinkedHashMap<String, Long>()
            val obj = runCatching { JsonParser.parseString(raw ?: return out) }.getOrNull()
                ?.takeIf { it.isJsonObject }?.asJsonObject ?: return out
            for ((k, v) in obj.entrySet()) {
                val ms = runCatching { v.asLong }.getOrNull() ?: continue
                out[k] = ms
            }
            return out
        }
    }
}
