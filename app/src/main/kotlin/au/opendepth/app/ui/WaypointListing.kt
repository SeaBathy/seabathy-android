package au.opendepth.app.ui

import au.opendepth.app.data.WaypointGroups
import au.opendepth.app.model.Waypoint
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavGeo
import au.opendepth.app.util.NaturalOrder

/** How the waypoint list is ordered. [id] is what the setting keeps. */
enum class WaypointSort(val id: String, val label: String) {
    ADDED("added", "Order added"),
    NAME("name", "Name"),
    NEAREST("nearest", "Nearest"),
    NEWEST("newest", "Newest first");

    companion object {
        /** The order the list has unless another is chosen. */
        val DEFAULT = ADDED

        fun byId(id: String?): WaypointSort = values().firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** A row of the waypoint list: the waypoint, and when sorted by nearest its distance (m) and true bearing from there. */
data class ListedWaypoint(
    val waypoint: Waypoint,
    val distanceM: Double? = null,
    val bearingTrue: Double? = null
)

/** Where "Nearest" measures from, and what the list calls it ("from the boat"). */
data class ListOrigin(val lat: Double, val lng: Double, val label: String) {
    companion object {
        /** A GPS fix older than this isn't where the boat is now. */
        const val FIX_MAX_AGE_MS = 10 * 60_000L

        /**
         * The boat's GPS [fix] when under [FIX_MAX_AGE_MS] old, else the [phone]'s last known
         * position (only asked for then), else the chart [centre]. Pure, unit-tested.
         */
        fun choose(
            fix: Pair<Double, Double>?,
            fixAgeMs: Long,
            phone: () -> Pair<Double, Double>?,
            centre: Pair<Double, Double>?
        ): ListOrigin? {
            // A clock a little behind the GPS's makes a fresh fix look younger than now: still fresh.
            if (fix != null && fixAgeMs < FIX_MAX_AGE_MS) return ListOrigin(fix.first, fix.second, "from the boat")
            phone()?.let { return ListOrigin(it.first, it.second, "from this phone's last known position") }
            return centre?.let { ListOrigin(it.first, it.second, "from the chart centre: no GPS fix") }
        }
    }
}

/**
 * The waypoints listed for a search, a group and an order. [from] is where "Nearest" measures
 * from; with none the list keeps the order added. Ties keep the order added. Waypoints from before
 * 1.6.3 have no time made, so "Newest first" puts them after the rest, the last added first.
 * Pure, unit-tested.
 */
internal fun waypointListing(
    waypoints: List<Waypoint>,
    query: String,
    group: WaypointGroups.Filter,
    sort: WaypointSort,
    from: Pair<Double, Double>?
): List<ListedWaypoint> {
    val indexed = waypointMatches(waypoints, query).withIndex().filter { group.matches(it.value) }
    return when (sort) {
        WaypointSort.ADDED -> indexed.map { ListedWaypoint(it.value) }
        WaypointSort.NAME -> indexed
            .sortedWith { a, b -> NaturalOrder.compare(a.value.name, b.value.name).takeIf { it != 0 } ?: a.index.compareTo(b.index) }
            .map { ListedWaypoint(it.value) }
        WaypointSort.NEWEST -> indexed
            .sortedWith(
                compareByDescending<IndexedValue<Waypoint>> { it.value.created != null }
                    .thenByDescending { it.value.created ?: 0L }
                    .thenByDescending { it.index }
            )
            .map { ListedWaypoint(it.value) }
        WaypointSort.NEAREST -> {
            if (from == null) return indexed.map { ListedWaypoint(it.value) }
            val (lat, lng) = from
            indexed
                .map { (index, waypoint) ->
                    val distance = NavGeo.distanceM(lat, lng, waypoint.lat, waypoint.lng)
                    // On the spot there is no way to go.
                    val bearing = if (distance < SAME_SPOT_M) null else NavGeo.bearing(lat, lng, waypoint.lat, waypoint.lng)
                    IndexedValue(index, ListedWaypoint(waypoint, distance, bearing))
                }
                .sortedWith(compareBy<IndexedValue<ListedWaypoint>> { it.value.distanceM }.thenBy { it.index })
                .map { it.value }
        }
    }
}

/** A row's distance and bearing: "1.24 nm · 047°M", or "3 m" on the spot. Null when not sorted by nearest. */
internal fun listedDistance(row: ListedWaypoint, format: NavFormat, variation: Double): String? {
    val metres = row.distanceM ?: return null
    val distance = format.distance(metres / NavFormat.METRES_PER_NM)
    return if (row.bearingTrue == null) distance else "$distance · ${format.bearing(row.bearingTrue, variation)}"
}

/** Closer than this, a waypoint is where the list measures from: no bearing. */
private const val SAME_SPOT_M = 1.0
