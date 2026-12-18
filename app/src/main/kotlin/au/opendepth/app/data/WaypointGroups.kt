package au.opendepth.app.data

import au.opendepth.app.model.Waypoint
import au.opendepth.app.util.NaturalOrder
import java.util.Locale

/**
 * Waypoint groups ("Reef", "Ramps"): a name on each waypoint, nothing stored apart from it. Names
 * are matched without case or extra spaces, so "reef " and "Reef" are one group; the first
 * spelling met is the one shown. A group hidden on the chart is kept by name in the settings.
 * Pure, unit-tested.
 */
object WaypointGroups {

    data class Group(val name: String, val count: Int)

    /** Which waypoints the list shows: all, those in no group, or one group. */
    sealed class Filter {
        abstract fun matches(waypoint: Waypoint): Boolean

        object All : Filter() {
            override fun matches(waypoint: Waypoint) = true
        }

        object NoGroup : Filter() {
            override fun matches(waypoint: Waypoint) = key(waypoint.group) == null
        }

        data class Named(val name: String) : Filter() {
            override fun matches(waypoint: Waypoint) = key(waypoint.group) == key(name)
        }
    }

    /** [name] trimmed with inner runs of spaces made one, or null when nothing is left. */
    fun clean(name: String?): String? =
        name?.trim()?.replace(WHITESPACE, " ")?.takeIf { it.isNotEmpty() }

    /** What group names are matched by: cleaned, without case. Null for no group. */
    fun key(name: String?): String? = clean(name)?.lowercase(Locale.ROOT)

    /** Every group in use, each once with how many waypoints are in it, in name order. */
    fun groupsOf(waypoints: List<Waypoint>): List<Group> {
        val names = LinkedHashMap<String, String>()
        val counts = HashMap<String, Int>()
        for (waypoint in waypoints) {
            val key = key(waypoint.group) ?: continue
            names.getOrPut(key) { clean(waypoint.group)!! }
            counts[key] = (counts[key] ?: 0) + 1
        }
        return names.map { (key, name) -> Group(name, counts[key] ?: 0) }
            .sortedWith { a, b -> NaturalOrder.compare(a.name, b.name) }
    }

    /** How many waypoints are in no group. */
    fun ungroupedCount(waypoints: List<Waypoint>): Int = waypoints.count { key(it.group) == null }

    /** The spelling already used for [typed]'s group, or [typed] cleaned when it is a new one. */
    fun canonical(waypoints: List<Waypoint>, typed: String?): String? {
        val key = key(typed) ?: return null
        return waypoints.firstOrNull { key(it.group) == key }?.group?.let(::clean) ?: clean(typed)
    }

    /**
     * Moves every waypoint in group [from] to [to] (into its spelling when [to] is a group already),
     * stamping each one changed with [now]. Returns how many changed.
     */
    fun renameGroup(waypoints: List<Waypoint>, from: String, to: String, now: Long): Int {
        val fromKey = key(from) ?: return 0
        val toKey = key(to) ?: return 0
        val target = waypoints.firstOrNull { key(it.group) == toKey && toKey != fromKey }?.group?.let(::clean) ?: clean(to)!!
        var changed = 0
        for (waypoint in waypoints) {
            if (key(waypoint.group) != fromKey || waypoint.group == target) continue
            waypoint.group = target
            waypoint.updated = now
            changed++
        }
        return changed
    }

    /** Takes every waypoint out of group [name] (the waypoints stay), stamping each with [now]. */
    fun clearGroup(waypoints: List<Waypoint>, name: String, now: Long): Int {
        val key = key(name) ?: return 0
        var changed = 0
        for (waypoint in waypoints) {
            if (key(waypoint.group) != key) continue
            waypoint.group = null
            waypoint.updated = now
            changed++
        }
        return changed
    }

    /** Whether [group] is one of the [hidden] ones; a waypoint in no group is never hidden. */
    fun isHidden(group: String?, hidden: Set<String>): Boolean {
        val key = key(group) ?: return false
        return hidden.any { key(it) == key }
    }

    /** The waypoints shown on the chart: those in a [hidden] group left out. The same list when none is hidden. */
    fun visible(waypoints: List<Waypoint>, hidden: Set<String>): List<Waypoint> {
        if (hidden.isEmpty()) return waypoints
        val keys = hidden.mapNotNullTo(HashSet()) { key(it) }
        return waypoints.filter { waypoint -> key(waypoint.group).let { it == null || it !in keys } }
    }

    /** [hidden] with group [from] (when it is hidden) renamed to [to]. */
    fun renamedIn(hidden: Set<String>, from: String, to: String): Set<String> {
        if (!isHidden(from, hidden)) return hidden
        return without(hidden, from) + (clean(to) ?: return without(hidden, from))
    }

    /** [hidden] without the names of groups no waypoint is in now. */
    fun inUse(hidden: Set<String>, groups: List<Group>): Set<String> {
        val keys = groups.mapNotNullTo(HashSet()) { key(it.name) }
        return hidden.filterTo(LinkedHashSet()) { key(it) in keys }
    }

    /** [hidden] without group [name], however it was spelled. */
    fun without(hidden: Set<String>, name: String): Set<String> {
        val key = key(name) ?: return hidden
        return hidden.filterTo(LinkedHashSet()) { key(it) != key }
    }

    private val WHITESPACE = Regex("\\s+")
}
