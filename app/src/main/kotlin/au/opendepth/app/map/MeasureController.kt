package au.opendepth.app.map

import au.opendepth.app.model.RoutePoint
import org.maplibre.android.style.sources.GeoJsonSource

/**
 * Tracks the active measurement path and its on-map geometry. What the card
 * says about it is [MeasureSummary]'s.
 */
class MeasureController(private val mapHolder: MapHolder) {

    private val points = mutableListOf<RoutePoint>()

    /** The points measured so far, first to last (a copy). */
    val measuredPoints: List<RoutePoint> get() = points.toList()

    fun add(lat: Double, lng: Double) {
        points += RoutePoint(lat, lng)
    }

    fun clear() {
        points.clear()
    }

    fun refresh() {
        mapHolder.style
            ?.getSourceAs<GeoJsonSource>(MapLayerIds.MEASURE_SOURCE)
            ?.setGeoJson(GeoJson.lineWithVertices(points))
    }
}
