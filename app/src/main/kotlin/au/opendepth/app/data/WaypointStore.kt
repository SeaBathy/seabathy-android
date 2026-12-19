package au.opendepth.app.data

import au.opendepth.app.model.Waypoint
import au.opendepth.app.model.WaypointIcon
import com.google.gson.Gson
import java.util.UUID

/**
 * The in-memory waypoint collection and its persistence.
 *
 * [all] is a live view of the backing list, so renderers that hold onto it see
 * edits without needing to be handed a new list each time.
 *
 * For sync between devices, [save] stamps [Waypoint.updated] on every waypoint that changed since
 * it was loaded or last saved (whichever editor changed it), and [remove] notes the deletion in
 * [tombstones].
 */
class WaypointStore(
    private val repository: WaypointRepository,
    private val tombstones: SyncTombstones? = null,
    private val clock: () -> Long = System::currentTimeMillis
) {

    private val items = mutableListOf<Waypoint>()
    /** Each waypoint as last loaded or saved, by id (see [fingerprint]). */
    private val saved = HashMap<String, Int>()

    val all: List<Waypoint> get() = items

    fun load() {
        items.clear()
        items.addAll(repository.load())
        remember()
    }

    fun save() {
        stampChanged(clock())
        repository.save(items)
    }

    /** Sets [Waypoint.updated] to [now] on each waypoint changed since it was loaded or saved. */
    internal fun stampChanged(now: Long) {
        for (w in items) {
            val before = saved[w.id]
            val mark = fingerprint(w)
            if (before == null) {
                if (w.updated == null) w.updated = now
            } else if (before != mark) {
                w.updated = now
            }
            saved[w.id] = mark
        }
    }

    /**
     * Every waypoint replaced by [list] (a sync's result), in the same live list; nothing in it
     * counts as changed here, so their times stay as they came.
     */
    fun replaceAll(list: List<Waypoint>) {
        val copy = list.toList()
        items.clear()
        items.addAll(copy)
        remember()
    }

    private fun remember() {
        saved.clear()
        items.forEach { saved[it.id] = fingerprint(it) }
    }

    fun byId(id: String): Waypoint? = items.firstOrNull { it.id == id }

    fun isNameTaken(name: String): Boolean =
        items.any { it.name.equals(name, ignoreCase = true) }

    fun add(
        name: String,
        lat: Double,
        lng: Double,
        color: String,
        description: String?,
        icon: String = WaypointIcon.DEFAULT_ICON_ID,
        /** Its group, or null; spaces around it are dropped. */
        group: String? = null,
        now: Long = System.currentTimeMillis()
    ): Waypoint {
        val waypoint = Waypoint(
            id = UUID.randomUUID().toString(),
            name = name,
            lat = lat,
            lng = lng,
            color = color,
            desc = description?.takeIf { it.isNotBlank() },
            icon = icon,
            group = WaypointGroups.clean(group),
            created = now,
            updated = now
        )
        items += waypoint
        return waypoint
    }

    fun remove(waypoint: Waypoint) {
        items.remove(waypoint)
        saved.remove(waypoint.id)
        tombstones?.record(SyncTombstones.WAYPOINT, waypoint.id, clock())
    }

    /** The next free "WPT n" name, for a waypoint saved without one. */
    fun nextDefaultName(): String {
        var index = 1
        var candidate: String
        do {
            candidate = "WPT $index"
            index++
        } while (isNameTaken(candidate))
        return candidate
    }

    private companion object {
        val gson = Gson()

        /**
         * A waypoint's fields but its change time, so editing anything else shows. Every save does
         * this for each waypoint on the main thread, so it's the record's own hash, not its JSON's.
         */
        fun fingerprint(w: Waypoint): Int = ContentHash.of(w.copy(updated = null), gson)
    }
}
