package au.opendepth.app.map

/**
 * Every MapLibre source and layer id used by the app.
 *
 * Overlay ids are derived from the persisted layer id, so a layer keeps the
 * same map objects across style rebuilds.
 */
object MapLayerIds {

    /**
     * An invisible layer that every overlay is inserted below. It gives the
     * stack a stable insertion point, which keeps waypoints, routes and
     * measurements above imported data no matter what is loaded later.
     */
    const val OVERLAY_ANCHOR_SOURCE = "overlay-anchor-src"
    const val OVERLAY_ANCHOR = "overlay-anchor"

    const val GRID_SOURCE = "grid-src"
    const val GRID_LINE = "grid-line"
    const val GRID_LABEL = "grid-label"

    const val ROUTE_SOURCE = "route-src"
    const val ROUTE_CASING = "route-casing"
    const val ROUTE_LINE = "route-line"
    const val ROUTE_POINTS = "route-pts"

    const val MEASURE_SOURCE = "meas-src"
    const val MEASURE_CASING = "meas-casing"
    const val MEASURE_LINE = "meas-line"
    const val MEASURE_POINTS = "meas-pts"

    const val NAV_SOURCE = "nav-src"
    const val NAV_LEG = "nav-leg"
    const val NAV_TO_TARGET = "nav-to-target"
    const val NAV_TARGET = "nav-target"

    const val TRACK_SOURCE = "track-src"
    const val TRACK_CASING = "track-casing"
    const val TRACK_LIVE = "track-live"
    const val TRACK_SAVED = "track-saved"

    const val ANCHOR_SOURCE = "anchor-src"
    const val ANCHOR_FILL = "anchor-fill"
    const val ANCHOR_RING = "anchor-ring"
    const val ANCHOR_POINT = "anchor-pt"

    const val GPS_SOURCE = "gps-src"
    const val GPS_ACCURACY = "gps-acc"
    const val GPS_DOT = "gps-dot"

    /** The arrow on the boat's dot along its course, and the image it is drawn with. */
    const val GPS_COURSE = "gps-course"
    const val GPS_COURSE_IMAGE = "gps-course-arrow"

    const val WAYPOINT_SOURCE = "waypoint-overlay-source"
    const val WAYPOINT_LAYER = "waypoint-overlay-layer"
    const val WAYPOINT_ICON_LAYER = "waypoint-overlay-icon-layer"
    const val WAYPOINT_LABEL_LAYER = "waypoint-overlay-label-layer"

    /** Close waypoints drawn as one numbered circle when zoomed out, above the waypoint names. */
    const val WAYPOINT_CLUSTER = "waypoint-overlay-cluster"
    const val WAYPOINT_CLUSTER_COUNT = "waypoint-overlay-cluster-count"

    /**
     * The offline test's outlines of what is saved ([SavedAreasOutline]): dashed lines, their
     * labels and the tide places' dots. Above the user's layers and the sea colours, under the
     * tracks, route, waypoints and boat.
     */
    const val OFFLINE_TEST_SOURCE = "offline-test-src"
    const val OFFLINE_TEST_LINE = "offline-test-line"
    const val OFFLINE_TEST_POINT = "offline-test-point"
    const val OFFLINE_TEST_LABEL = "offline-test-label"

    /**
     * The sea-conditions picture (sea temperature, chlorophyll and the like): over the user's
     * layers, under the detail map, the fishing areas and the conditions' own lines and arrows,
     * so seagrass, the seabed samples and the areas keep their colours over it.
     */
    const val SEA_PICTURE = "conditions-image"

    /** The lowest layer of the detail map, and of the fishing areas (just above it). */
    const val DETAIL_MAP_BOTTOM = "detail-map-models"
    const val FISHING_AREAS_BOTTOM = "fishing-seagrass"

    /**
     * What the detail map's and the fishing areas' lowest layer goes just above: the sea picture
     * when it is on the map, else [OVERLAY_ANCHOR]. [has] says whether a layer is on the style.
     */
    fun areasBase(has: (String) -> Boolean): String = if (has(SEA_PICTURE)) SEA_PICTURE else OVERLAY_ANCHOR

    /**
     * The layer the sea picture goes just below: the lowest of the detail map and the fishing
     * areas on the map, else the first of [conditionsAbove] (the conditions' lines, arrows) on it;
     * null puts it just above [OVERLAY_ANCHOR]. Either may go on first: the order comes out the same.
     */
    fun seaPictureBelow(has: (String) -> Boolean, conditionsAbove: List<String>): String? =
        (listOf(DETAIL_MAP_BOTTOM, FISHING_AREAS_BOTTOM) + conditionsAbove).firstOrNull(has)

    fun sourceFor(layerId: String): String = "$layerId-src"

    fun layerFor(layerId: String): String = "$layerId-layer"

    /** A depth layer's contour lines: their source, the lines, and the depths written along them. */
    fun contourSourceFor(layerId: String): String = "$layerId-contours-src"

    fun contourLineFor(layerId: String): String = "$layerId-contours-line"

    fun contourLabelFor(layerId: String): String = "$layerId-contours-label"

    /**
     * A chart layer's map layers above its first colour areas
     * ([layerFor]), bottom to top: the colour areas for zoomed out and
     * zoomed in, the fine lines, the other lines, the safety contour, the
     * depths on the lines, and the soundings.
     */
    fun chartFillOutFor(layerId: String): String = "$layerId-chart-fill-out"

    fun chartFillInFor(layerId: String): String = "$layerId-chart-fill-in"

    fun chartFineLineFor(layerId: String): String = "$layerId-chart-line-fine"

    fun chartLineFor(layerId: String): String = "$layerId-chart-line"

    fun chartSafetyFor(layerId: String): String = "$layerId-chart-safety"

    fun chartLabelFor(layerId: String): String = "$layerId-chart-label"

    fun chartFineLabelFor(layerId: String): String = "$layerId-chart-label-fine"

    fun chartSoundingFor(layerId: String): String = "$layerId-chart-soundings"

    /** Every map layer of a chart besides [layerFor], top first. */
    fun chartExtrasFor(layerId: String): List<String> = listOf(
        chartSoundingFor(layerId), chartFineLabelFor(layerId), chartLabelFor(layerId), chartSafetyFor(layerId),
        chartLineFor(layerId), chartFineLineFor(layerId), chartFillInFor(layerId), chartFillOutFor(layerId)
    )

    const val EMPTY_GEOJSON = """{"type":"FeatureCollection","features":[]}"""
}
