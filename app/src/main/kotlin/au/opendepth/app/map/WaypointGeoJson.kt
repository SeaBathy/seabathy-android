package au.opendepth.app.map

import au.opendepth.app.data.WaypointGroups
import au.opendepth.app.model.Waypoint
import au.opendepth.app.model.WaypointIcon
import kotlin.math.max
import kotlin.math.min

/**
 * The waypoints as GeoJSON for the chart: one point each with its id, colour, symbol and name,
 * those in a hidden group left out (so they count in no cluster either). Pure, unit-tested.
 */
object WaypointGeoJson {

    const val ID = "id"
    const val COLOR = "color"
    const val ICON = "icon"
    const val NAME = "name"

    /** Up to this zoom close waypoints are drawn as one numbered circle; from the next they never are. */
    const val CLUSTER_MAX_ZOOM = 11

    /** How close (in screen pixels) waypoints are to be drawn as one circle. */
    const val CLUSTER_RADIUS = 36

    /** A tapped circle zooms in to where it splits, but no closer than this. */
    const val CLUSTER_TAP_MAX_ZOOM = 13.0

    fun build(waypoints: List<Waypoint>, hidden: Set<String>): String = GeoJson.featureCollection(
        WaypointGroups.visible(waypoints, hidden).map { waypoint ->
            GeoJson.point(
                lat = waypoint.lat,
                lng = waypoint.lng,
                properties = """{"$ID":"${GeoJson.jsonEscape(waypoint.id)}",""" +
                    """"$COLOR":"${GeoJson.jsonEscape(waypoint.color)}",""" +
                    """"$ICON":"${WaypointIcon.byId(waypoint.icon).id}",""" +
                    """"$NAME":"${GeoJson.jsonEscape(waypoint.name)}"}"""
            )
        }
    )

    /**
     * The zoom a tapped circle eases to: where it splits ([expansionZoom]), at most
     * [CLUSTER_TAP_MAX_ZOOM], and always at least a little closer than [currentZoom].
     */
    fun clusterTapZoom(expansionZoom: Int, currentZoom: Double): Double {
        val closer = min(currentZoom + 1.0, CLUSTER_TAP_MAX_ZOOM)
        return max(min(expansionZoom.toDouble(), CLUSTER_TAP_MAX_ZOOM), closer)
    }
}
