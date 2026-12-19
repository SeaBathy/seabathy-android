package au.opendepth.app.map

import android.content.Context
import android.graphics.PointF
import android.graphics.RectF
import android.util.Log
import androidx.core.content.ContextCompat
import au.opendepth.app.data.WaypointGroups
import au.opendepth.app.model.Waypoint
import au.opendepth.app.model.WaypointIcon
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.Layer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonOptions
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point

/**
 * Draws the waypoints: a coloured dot, a white icon on it and an optional
 * name label, as three layers on one GeoJSON source, so names can be turned
 * off on their own. Zoomed out, close waypoints can be drawn as one numbered
 * circle (two more layers, above the names); a waypoint in a hidden group is
 * left off. The layers sit above every overlay. Style errors are caught here
 * so they can't break the rest of the map.
 */
class WaypointOverlayController(
    private val context: Context,
    private val mapHolder: MapHolder,
    private val waypoints: List<Waypoint>,
    /** The groups hidden on the chart. */
    private val hiddenGroups: () -> Set<String> = { emptySet() }
) {
    /** Whether name labels are currently shown; see [setNamesVisible]. */
    var namesVisible: Boolean = false
        private set

    /** Whether close waypoints are drawn as one numbered circle when zoomed out; see [setClustering]. */
    var clustering: Boolean = true
        private set

    /** The waypoint under a tapped screen point, if any. */
    fun waypointIdAt(latLng: LatLng): String? {
        val map = mapHolder.map ?: return null
        return runCatching {
            val point = map.projection.toScreenLocation(latLng)
            // A numbered circle has no id: only single waypoints are hit.
            map.queryRenderedFeatures(hitBox(point), NOT_CLUSTER, MapLayerIds.WAYPOINT_LAYER)
                .firstOrNull()
                ?.getStringProperty(WaypointGeoJson.ID)
        }.onFailure { Log.w(TAG, "Waypoint hit-test failed", it) }.getOrNull()
    }

    /** The numbered circle under a tapped point, if any: where it is and the zoom to ease to. */
    fun clusterAt(latLng: LatLng): Pair<LatLng, Double>? {
        if (!clustering) return null
        val map = mapHolder.map ?: return null
        val style = mapHolder.style ?: return null
        return runCatching {
            val point = map.projection.toScreenLocation(latLng)
            val feature = map.queryRenderedFeatures(hitBox(point), MapLayerIds.WAYPOINT_CLUSTER).firstOrNull()
                ?: return null
            val centre = feature.geometry() as? Point ?: return null
            val source = style.getSourceAs<GeoJsonSource>(MapLayerIds.WAYPOINT_SOURCE) ?: return null
            val zoom = WaypointGeoJson.clusterTapZoom(source.getClusterExpansionZoom(feature), map.cameraPosition.zoom)
            LatLng(centre.latitude(), centre.longitude()) to zoom
        }.onFailure { Log.w(TAG, "Waypoint cluster hit-test failed", it) }.getOrNull()
    }

    /**
     * The waypoints drawn on their own: those in a hidden group left out and, zoomed out with
     * clustering on, those inside a numbered circle on [screen] too.
     */
    fun shownOnChart(screen: RectF): List<Waypoint> {
        val shown = WaypointGroups.visible(waypoints, hiddenGroups())
        val map = mapHolder.map ?: return shown
        if (!clustering || map.cameraPosition.zoom >= WaypointGeoJson.CLUSTER_MAX_ZOOM + 1) return shown
        val drawn = runCatching {
            map.queryRenderedFeatures(screen, NOT_CLUSTER, MapLayerIds.WAYPOINT_LAYER)
                .mapNotNullTo(HashSet()) { it.getStringProperty(WaypointGeoJson.ID) }
        }.getOrNull() ?: return shown
        return shown.filter { it.id in drawn }
    }

    /** Adds the style source and layers to a freshly created style. */
    fun install() {
        val style = mapHolder.style ?: return
        runCatching {
            val source = style.getSourceAs<GeoJsonSource>(MapLayerIds.WAYPOINT_SOURCE)
            if (source == null) {
                style.addSource(newSource())
            } else {
                source.setGeoJson(buildGeoJson())
            }

            // Added every time: MapLibre drops custom images with the old style.
            registerIcons(style)

            addLayers(style, below = null)
        }.onFailure { Log.e(TAG, "Waypoint layer install failed", it) }
    }

    /** Re-syncs the source with the current waypoint list and hidden groups. */
    fun render() {
        runCatching {
            mapHolder.style
                ?.getSourceAs<GeoJsonSource>(MapLayerIds.WAYPOINT_SOURCE)
                ?.setGeoJson(buildGeoJson())
        }.onFailure { Log.e(TAG, "Waypoint render failed", it) }
    }

    /** Live-toggles the name-label layer, from the Settings "Show waypoint names on map" switch. */
    fun setNamesVisible(visible: Boolean) {
        namesVisible = visible
        runCatching {
            mapHolder.style
                ?.getLayerAs<SymbolLayer>(MapLayerIds.WAYPOINT_LABEL_LAYER)
                ?.setProperties(
                    PropertyFactory.visibility(if (visible) Property.VISIBLE else Property.NONE)
                )
        }.onFailure { Log.e(TAG, "Waypoint label visibility toggle failed", it) }
    }

    /**
     * Turns the numbered circles on or off, from the Settings "Group close waypoints when zoomed
     * out" switch. A source clusters or not from when it is made, so the source and its five
     * layers are made again, in the same place in the stack: under whatever was above them.
     */
    fun setClustering(on: Boolean) {
        if (on == clustering) return
        clustering = on
        val style = mapHolder.style ?: return
        if (style.getSource(MapLayerIds.WAYPOINT_SOURCE) == null) return
        runCatching {
            val ids = style.layers.map { it.id }
            val top = ids.indexOfLast { it in STACK }
            val above = if (top >= 0) ids.getOrNull(top + 1) else null
            STACK.forEach { style.removeLayer(it) }
            style.removeSource(MapLayerIds.WAYPOINT_SOURCE)
            style.addSource(newSource())
            addLayers(style, below = above)
        }.onFailure { Log.e(TAG, "Waypoint clustering toggle failed", it) }
    }

    private fun newSource() = GeoJsonSource(
        MapLayerIds.WAYPOINT_SOURCE,
        buildGeoJson(),
        GeoJsonOptions()
            .withCluster(clustering)
            .withClusterRadius(WaypointGeoJson.CLUSTER_RADIUS)
            .withClusterMaxZoom(WaypointGeoJson.CLUSTER_MAX_ZOOM)
    )

    /** Adds the layers not yet on [style], bottom first, each under [below] (or on top). */
    private fun addLayers(style: Style, below: String?) {
        fun add(layer: Layer) {
            if (style.getLayer(layer.id) != null) return
            if (below != null && style.getLayer(below) != null) style.addLayerBelow(layer, below) else style.addLayer(layer)
        }

        add(
            CircleLayer(MapLayerIds.WAYPOINT_LAYER, MapLayerIds.WAYPOINT_SOURCE)
                .withFilter(NOT_CLUSTER)
                .withProperties(
                    PropertyFactory.circleRadius(8f),
                    PropertyFactory.circleColor(Expression.get(WaypointGeoJson.COLOR)),
                    PropertyFactory.circleStrokeWidth(2f),
                    PropertyFactory.circleStrokeColor(WHITE)
                )
        )

        add(
            SymbolLayer(MapLayerIds.WAYPOINT_ICON_LAYER, MapLayerIds.WAYPOINT_SOURCE)
                .withFilter(NOT_CLUSTER)
                .withProperties(
                    PropertyFactory.iconImage(Expression.get(WaypointGeoJson.ICON)),
                    PropertyFactory.iconSize(ICON_SIZE),
                    // Every waypoint's icon should always draw, same
                    // as the circle underneath it — unlike text
                    // labels, marker glyphs are not expected to
                    // collision-avoid each other.
                    PropertyFactory.iconAllowOverlap(true),
                    PropertyFactory.iconIgnorePlacement(true)
                )
        )

        add(
            SymbolLayer(MapLayerIds.WAYPOINT_LABEL_LAYER, MapLayerIds.WAYPOINT_SOURCE)
                .withFilter(NOT_CLUSTER)
                .withProperties(
                    PropertyFactory.textField(Expression.get(WaypointGeoJson.NAME)),
                    PropertyFactory.textFont(arrayOf(MapStyleFactory.labelFont(style))),
                    PropertyFactory.textSize(labelSizeExpression()),
                    PropertyFactory.textOpacity(labelOpacityExpression()),
                    PropertyFactory.textColor(WHITE),
                    PropertyFactory.textHaloColor(BLACK),
                    PropertyFactory.textHaloWidth(1.2f),
                    PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                    PropertyFactory.textOffset(arrayOf(0f, LABEL_OFFSET_EM)),
                    PropertyFactory.textJustify(Property.TEXT_JUSTIFY_CENTER),
                    // Labels avoid each other (the icons don't), so a cluster of waypoints
                    // doesn't show a pile of overlapping names.
                    PropertyFactory.textAllowOverlap(false),
                    PropertyFactory.visibility(
                        if (namesVisible) Property.VISIBLE else Property.NONE
                    )
                )
        )

        // Above the names, so tool and structure marks (put under the waypoint dots) stay below them all.
        add(
            CircleLayer(MapLayerIds.WAYPOINT_CLUSTER, MapLayerIds.WAYPOINT_SOURCE)
                .withFilter(IS_CLUSTER)
                .withProperties(
                    PropertyFactory.circleColor(CLUSTER_FILL),
                    PropertyFactory.circleRadius(
                        Expression.step(
                            Expression.get(POINT_COUNT),
                            Expression.literal(CLUSTER_RADIUS_SMALL),
                            Expression.stop(CLUSTER_MEDIUM_FROM, CLUSTER_RADIUS_MEDIUM),
                            Expression.stop(CLUSTER_LARGE_FROM, CLUSTER_RADIUS_LARGE)
                        )
                    ),
                    PropertyFactory.circleStrokeWidth(2f),
                    PropertyFactory.circleStrokeColor(WHITE)
                )
        )

        add(
            SymbolLayer(MapLayerIds.WAYPOINT_CLUSTER_COUNT, MapLayerIds.WAYPOINT_SOURCE)
                .withFilter(IS_CLUSTER)
                .withProperties(
                    PropertyFactory.textField(Expression.get("point_count_abbreviated")),
                    PropertyFactory.textFont(arrayOf(MapStyleFactory.labelFont(style))),
                    PropertyFactory.textSize(CLUSTER_TEXT_SP),
                    PropertyFactory.textColor(WHITE),
                    PropertyFactory.textAllowOverlap(true),
                    PropertyFactory.textIgnorePlacement(true)
                )
        )
    }

    private fun registerIcons(style: Style) {
        WaypointIcon.ALL.forEach { icon ->
            ContextCompat.getDrawable(context, icon.drawableRes)?.let { drawable ->
                style.addImage(icon.id, drawable)
            }
        }
    }

    private fun buildGeoJson(): String = WaypointGeoJson.build(waypoints, hiddenGroups())

    private fun hitBox(point: PointF) = RectF(
        point.x - HIT_RADIUS_PX,
        point.y - HIT_RADIUS_PX,
        point.x + HIT_RADIUS_PX,
        point.y + HIT_RADIUS_PX
    )

    /**
     * Names are hidden up to [LABEL_MIN_ZOOM], fade in over the next zoom, and
     * grow from [LABEL_MIN_SIZE_SP] to [LABEL_MAX_SIZE_SP] at [LABEL_MAX_ZOOM].
     */
    private fun labelSizeExpression(): Expression = Expression.interpolate(
        Expression.linear(),
        Expression.zoom(),
        Expression.stop(LABEL_MIN_ZOOM, LABEL_MIN_SIZE_SP),
        Expression.stop(LABEL_MID_ZOOM, LABEL_MID_SIZE_SP),
        Expression.stop(LABEL_MAX_ZOOM, LABEL_MAX_SIZE_SP)
    )

    /** Fades in from fully invisible at [LABEL_MIN_ZOOM] to fully opaque one zoom level later. */
    private fun labelOpacityExpression(): Expression = Expression.interpolate(
        Expression.linear(),
        Expression.zoom(),
        Expression.stop(LABEL_MIN_ZOOM, 0f),
        Expression.stop(LABEL_MIN_ZOOM + LABEL_FADE_IN_SPAN, 1f)
    )

    internal companion object {
        const val TAG = "SeaBathyWaypoints"
        const val WHITE = "#FFFFFF"
        const val BLACK = "#000000"
        const val HIT_RADIUS_PX = 24f

        /** Set by MapLibre on a numbered circle; single waypoints don't have it. */
        const val POINT_COUNT = "point_count"
        val IS_CLUSTER: Expression = Expression.has(POINT_COUNT)
        val NOT_CLUSTER: Expression = Expression.not(Expression.has(POINT_COUNT))

        /** Bottom to top. */
        val STACK = listOf(
            MapLayerIds.WAYPOINT_LAYER,
            MapLayerIds.WAYPOINT_ICON_LAYER,
            MapLayerIds.WAYPOINT_LABEL_LAYER,
            MapLayerIds.WAYPOINT_CLUSTER,
            MapLayerIds.WAYPOINT_CLUSTER_COUNT
        )

        const val CLUSTER_FILL = "#0B1622"
        const val CLUSTER_RADIUS_SMALL = 14f
        const val CLUSTER_RADIUS_MEDIUM = 18f
        const val CLUSTER_RADIUS_LARGE = 22f
        const val CLUSTER_MEDIUM_FROM = 10
        const val CLUSTER_LARGE_FROM = 50
        const val CLUSTER_TEXT_SP = 12f

        /** Multiplier against each icon drawable's own intrinsic (density-scaled) size. */
        const val ICON_SIZE = 0.6f

        // Zoom-stop tuning for name labels — see labelSizeExpression()/
        // labelOpacityExpression()'s own doc for how these combine.
        const val LABEL_MIN_ZOOM = 11.0
        const val LABEL_MID_ZOOM = 13.0
        const val LABEL_MAX_ZOOM = 18.0
        const val LABEL_FADE_IN_SPAN = 1.0
        const val LABEL_MIN_SIZE_SP = 10f
        const val LABEL_MID_SIZE_SP = 12f
        const val LABEL_MAX_SIZE_SP = 16f
        const val LABEL_OFFSET_EM = 1.4f
    }
}
