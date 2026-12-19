package au.opendepth.app.data

import au.opendepth.app.model.Catch
import com.google.gson.Gson
import java.util.Locale
import java.util.UUID

/**
 * The catches in memory and their saving. [all] is a live view of the list, oldest first, so
 * the map and the list panel that hold it see changes without being handed a new list.
 * Like the waypoints, [save] stamps [Catch.updated] on each catch changed since it was loaded or
 * saved, and [remove] notes the deletion in [tombstones], for sync between devices.
 */
class CatchStore(
    private val repository: CatchRepository,
    private val tombstones: SyncTombstones? = null,
    private val clock: () -> Long = System::currentTimeMillis
) {

    private val items = mutableListOf<Catch>()
    /** Each catch as last loaded or saved, by id (see [fingerprint]). */
    private val saved = HashMap<String, Int>()

    val all: List<Catch> get() = items

    fun load() {
        items.clear()
        items.addAll(repository.load())
        remember()
    }

    fun save() {
        stampChanged(clock())
        repository.save(items)
    }

    /** Sets [Catch.updated] to [now] on each catch changed since it was loaded or saved. */
    internal fun stampChanged(now: Long) {
        for (c in items) {
            val before = saved[c.id]
            val mark = fingerprint(c)
            if (before == null) {
                if (c.updated == null) c.updated = now
            } else if (before != mark) {
                c.updated = now
            }
            saved[c.id] = mark
        }
    }

    private fun remember() {
        saved.clear()
        items.forEach { saved[it.id] = fingerprint(it) }
    }

    fun byId(id: String): Catch? = items.firstOrNull { it.id == id }

    /** Logs a catch at [lat]/[lng] at [takenMillis], [at] the boat or the crosshair; not saved until [save]. */
    fun add(lat: Double, lng: Double, at: String, takenMillis: Long, now: Long = System.currentTimeMillis()): Catch {
        val c = Catch(
            id = UUID.randomUUID().toString(),
            takenMillis = takenMillis,
            lat = lat,
            lng = lng,
            at = at,
            created = now,
            updated = now
        )
        items += c
        return c
    }

    fun remove(c: Catch) {
        items.removeAll { it.id == c.id }
        saved.remove(c.id)
        tombstones?.record(SyncTombstones.CATCH, c.id, clock())
    }

    /** Puts [c] in place of the catch with its id (added if there is none). */
    fun replace(c: Catch) {
        val i = items.indexOfFirst { it.id == c.id }
        if (i >= 0) items[i] = c else items += c
    }

    /**
     * Every catch replaced by [list] (a sync's result), in the same live list; nothing in it
     * counts as changed here, so their times stay as they came.
     */
    fun replaceAll(list: List<Catch>) {
        val copy = list.toList()
        items.clear()
        items.addAll(copy)
        remember()
    }

    /** The species named most recently first, each once whatever its capitals (its newest spelling), at most [limit]. */
    fun recentSpecies(limit: Int = RECENT_SPECIES): List<String> = recentSpecies(items, limit)

    /** Each species and how many catches, most first, then by name. */
    fun speciesCounts(): List<Pair<String, Int>> = speciesCounts(items)

    companion object {
        const val RECENT_SPECIES = 8

        private val gson = Gson()

        /** A catch's fields but its change time, so editing anything else shows. */
        private fun fingerprint(c: Catch): Int = ContentHash.of(c.copy(updated = null), gson)

        fun recentSpecies(catches: List<Catch>, limit: Int = RECENT_SPECIES): List<String> {
            val seen = HashSet<String>()
            val out = mutableListOf<String>()
            // Newest first: by when caught, the later added first for the same time.
            for (c in catches.withIndex().sortedWith(compareByDescending<IndexedValue<Catch>> { it.value.takenMillis }.thenByDescending { it.index })) {
                val name = c.value.species.trim()
                if (name.isEmpty()) continue
                if (seen.add(name.lowercase(Locale.ROOT))) out += name
                if (out.size >= limit) break
            }
            return out
        }

        fun speciesCounts(catches: List<Catch>): List<Pair<String, Int>> {
            val newest = recentSpecies(catches, Int.MAX_VALUE)
            val counts = catches.groupingBy { it.species.trim().lowercase(Locale.ROOT) }.eachCount()
            return newest.map { it to (counts[it.lowercase(Locale.ROOT)] ?: 0) }
                .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first.lowercase(Locale.ROOT) })
        }

        /** [catches] newest first, only [species] (any capitals) when given. */
        fun listed(catches: List<Catch>, species: String?): List<Catch> =
            catches.withIndex()
                .filter { species == null || it.value.species.trim().equals(species.trim(), ignoreCase = true) }
                .sortedWith(compareByDescending<IndexedValue<Catch>> { it.value.takenMillis }.thenByDescending { it.index })
                .map { it.value }
    }
}
