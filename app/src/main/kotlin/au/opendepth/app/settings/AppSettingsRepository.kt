package au.opendepth.app.settings

import android.content.SharedPreferences
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng

/** Crosshair, coordinate and depth readout appearance. */
data class VisualSettings(
    val cursorColor: String = DEFAULT_ACCENT,
    val coordinateColor: String = DEFAULT_ACCENT,
    val depthDisplayMode: String = DepthDisplayMode.BOTH,
    val depthTextSize: Float = 12f,
    val coordinateTextSize: Float = 13f
) {
    companion object {
        const val DEFAULT_ACCENT = "#19C6B3"
    }
}

/** The named depth readout modes, kept in one place to avoid stray literals. */
object DepthDisplayMode {
    const val BOTH = "both"
    const val NORMAL = "normal"
    const val WAYPOINT = "waypoint"
    const val OFF = "off"

    val VALUES = listOf(BOTH, NORMAL, WAYPOINT, OFF)
    val LABELS = listOf("On the map and with the waypoint tool", "On the map only", "With the waypoint tool only", "Off")

    fun labelFor(value: String): String {
        val index = VALUES.indexOf(value)
        return if (index >= 0) LABELS[index] else LABELS[0]
    }
}

/** The base style drawn beneath every overlay. */
object BasemapType {
    const val DARK = "dark"
    const val OSM = "osm"
    const val CUSTOM = "custom"
    const val NONE = "none"

    /**
     * What a new install opens on: the light OpenStreetMap style (OpenFreeMap's "liberty"),
     * easier to read at first sight than the dark one. Every map shown is saved as the
     * current one, so installs from before 1.4.5 keep theirs.
     */
    const val DEFAULT = OSM
}

data class BasemapSettings(
    val current: String = BasemapType.DEFAULT,
    val customUrl: String = "",
    val customAttribution: String = ""
)

class AppSettingsRepository(private val preferences: SharedPreferences) {

    init {
        // Appearance is a fixed graphite theme; drop the theme keys written by
        // pre-1.0 builds once rather than on every launch.
        if (preferences.contains(KEY_LEGACY_THEME_MODE)) {
            preferences.edit()
                .remove(KEY_LEGACY_THEME_MODE)
                .remove("ui_accent_hex")
                .remove("ui_panel_hex")
                .remove("ui_compact")
                .remove("ui_rounded")
                .apply()
        }
    }

    fun loadVisual(): VisualSettings {
        val legacyShowDepth = preferences.getBoolean(KEY_LEGACY_SHOW_DEPTH, true)
        val legacyDefaultMode =
            if (legacyShowDepth) DepthDisplayMode.BOTH else DepthDisplayMode.OFF
        val storedMode = preferences.getString(KEY_DEPTH_DISPLAY_MODE, legacyDefaultMode)
            ?: legacyDefaultMode

        return VisualSettings(
            cursorColor = preferences.getString(KEY_CURSOR_COLOR, VisualSettings.DEFAULT_ACCENT)
                ?: VisualSettings.DEFAULT_ACCENT,
            coordinateColor = preferences.getString(KEY_COORD_COLOR, VisualSettings.DEFAULT_ACCENT)
                ?: VisualSettings.DEFAULT_ACCENT,
            depthDisplayMode = storedMode.takeIf { it in DepthDisplayMode.VALUES }
                ?: DepthDisplayMode.BOTH,
            depthTextSize = preferences.getFloat(KEY_DEPTH_TEXT_SIZE, 12f),
            coordinateTextSize = preferences.getFloat(KEY_COORD_TEXT_SIZE, 13f)
        )
    }

    fun saveVisual(settings: VisualSettings) {
        preferences.edit()
            .putString(KEY_CURSOR_COLOR, settings.cursorColor)
            .putString(KEY_COORD_COLOR, settings.coordinateColor)
            .putBoolean(KEY_LEGACY_SHOW_DEPTH, settings.depthDisplayMode != DepthDisplayMode.OFF)
            .putString(KEY_DEPTH_DISPLAY_MODE, settings.depthDisplayMode)
            .putFloat(KEY_DEPTH_TEXT_SIZE, settings.depthTextSize)
            .putFloat(KEY_COORD_TEXT_SIZE, settings.coordinateTextSize)
            .apply()
    }

    fun loadBasemap(): BasemapSettings {
        val settings = BasemapSettings(
            current = preferences.getString(KEY_LAST_BASEMAP, BasemapType.DEFAULT)
                ?: BasemapType.DEFAULT,
            customUrl = preferences.getString(KEY_CUSTOM_BASEMAP_URL, "").orEmpty(),
            customAttribution =
                preferences.getString(KEY_CUSTOM_BASEMAP_ATTRIBUTION, "").orEmpty()
        )

        // A saved "custom" selection is meaningless without a URL to load.
        return if (settings.current == BasemapType.CUSTOM && settings.customUrl.isBlank()) {
            settings.copy(current = BasemapType.DEFAULT)
        } else {
            settings
        }
    }

    fun saveCurrentBasemap(value: String) {
        preferences.edit().putString(KEY_LAST_BASEMAP, value).apply()
    }

    fun saveCustomBasemap(url: String, attribution: String) {
        preferences.edit()
            .putString(KEY_CUSTOM_BASEMAP_URL, url)
            .putString(KEY_CUSTOM_BASEMAP_ATTRIBUTION, attribution)
            .apply()
    }

    /** The person's saved map links. The first time, the one link an older version kept becomes the first of them. */
    fun loadSavedBasemaps(): List<SavedBasemap> {
        preferences.getString(KEY_SAVED_BASEMAPS, null)?.let { return SavedBasemaps.parse(it) }
        val url = preferences.getString(KEY_CUSTOM_BASEMAP_URL, "").orEmpty().trim()
        // A ready-made map picked in the same panel isn't the person's own link.
        val first = if (url.isNotEmpty() && XyzTilePresets.ALL.none { it.urlTemplate == url }) {
            SavedBasemaps.clean(listOf(SavedBasemap("", url, preferences.getString(KEY_CUSTOM_BASEMAP_ATTRIBUTION, "").orEmpty())))
        } else {
            emptyList()
        }
        saveSavedBasemaps(first)
        return first
    }

    fun saveSavedBasemaps(list: List<SavedBasemap>) {
        preferences.edit().putString(KEY_SAVED_BASEMAPS, SavedBasemaps.toJson(list)).apply()
    }

    fun clearCustomBasemap() {
        preferences.edit()
            .remove(KEY_CUSTOM_BASEMAP_URL)
            .remove(KEY_CUSTOM_BASEMAP_ATTRIBUTION)
            .apply()
    }

    /** Off by default. */
    fun loadRasterQuality(context: android.content.Context): RasterQuality =
        RasterQuality.byId(preferences.getString(KEY_RASTER_QUALITY, null)) ?: RasterQuality.defaultFor(context)

    fun saveRasterQuality(quality: RasterQuality) {
        preferences.edit().putString(KEY_RASTER_QUALITY, quality.id).apply()
    }

    fun loadShowWaypointNames(): Boolean = preferences.getBoolean(KEY_SHOW_WAYPOINT_NAMES, false)

    fun saveShowWaypointNames(value: Boolean) {
        preferences.edit().putBoolean(KEY_SHOW_WAYPOINT_NAMES, value).apply()
    }

    /** Close waypoints drawn as one numbered circle when zoomed out. On by default. */
    fun loadWaypointClusters(): Boolean = preferences.getBoolean(KEY_WAYPOINT_CLUSTERS, true)

    fun saveWaypointClusters(value: Boolean) {
        preferences.edit().putBoolean(KEY_WAYPOINT_CLUSTERS, value).apply()
    }

    /** The waypoint groups left off the chart, by name. */
    fun loadHiddenWaypointGroups(): Set<String> =
        preferences.getStringSet(KEY_WAYPOINT_HIDDEN_GROUPS, null)?.toSet().orEmpty()

    fun saveHiddenWaypointGroups(groups: Set<String>) {
        preferences.edit().putStringSet(KEY_WAYPOINT_HIDDEN_GROUPS, groups.toSet()).apply()
    }

    /** The waypoint list's order: one of [au.opendepth.app.ui.WaypointSort]'s ids. */
    fun loadWaypointSort(): String? = preferences.getString(KEY_WAYPOINT_SORT, null)

    fun saveWaypointSort(id: String) {
        preferences.edit().putString(KEY_WAYPOINT_SORT, id).apply()
    }

    /** The group the last new waypoint went in, which the next one starts in; null for none. */
    fun loadLastWaypointGroup(): String? = preferences.getString(KEY_WAYPOINT_LAST_GROUP, null)?.takeIf { it.isNotBlank() }

    fun saveLastWaypointGroup(group: String?) {
        preferences.edit().apply {
            if (group.isNullOrBlank()) remove(KEY_WAYPOINT_LAST_GROUP) else putString(KEY_WAYPOINT_LAST_GROUP, group)
        }.apply()
    }

    /** The lat/lon grid. Off by default. */
    fun loadShowGrid(): Boolean = preferences.getBoolean(KEY_SHOW_GRID, false)

    fun saveShowGrid(value: Boolean) {
        preferences.edit().putBoolean(KEY_SHOW_GRID, value).apply()
    }

    /** The scale bar on the chart. On by default. */
    fun loadShowScaleBar(): Boolean = preferences.getBoolean(KEY_SHOW_SCALE_BAR, true)

    fun saveShowScaleBar(value: Boolean) {
        preferences.edit().putBoolean(KEY_SHOW_SCALE_BAR, value).apply()
    }

    /**
     * How positions are written: one of [au.opendepth.app.util.CoordinateFormatter.MODES].
     * Degrees and decimal minutes until another is chosen.
     */
    fun loadPositionFormat(): String =
        preferences.getString(KEY_POSITION_FORMAT, null)
            ?.takeIf { it in au.opendepth.app.util.CoordinateFormatter.MODES }
            ?: au.opendepth.app.util.CoordinateFormatter.MODE_DDM

    fun savePositionFormat(mode: String) {
        preferences.edit().putString(KEY_POSITION_FORMAT, mode).apply()
    }

    fun loadCameraPosition(): CameraPosition = CameraPosition.Builder()
        .target(
            LatLng(
                preferences.getFloat(KEY_CAMERA_LAT, DEFAULT_LAT).toDouble(),
                preferences.getFloat(KEY_CAMERA_LNG, DEFAULT_LNG).toDouble()
            )
        )
        .zoom(preferences.getFloat(KEY_CAMERA_ZOOM, DEFAULT_ZOOM).toDouble())
        .bearing(preferences.getFloat(KEY_CAMERA_BEARING, 0f).toDouble())
        .tilt(preferences.getFloat(KEY_CAMERA_TILT, 0f).toDouble())
        .build()

    fun saveCameraPosition(position: CameraPosition) {
        val target = position.target ?: return
        preferences.edit()
            .putFloat(KEY_CAMERA_LAT, target.latitude.toFloat())
            .putFloat(KEY_CAMERA_LNG, target.longitude.toFloat())
            .putFloat(KEY_CAMERA_ZOOM, position.zoom.toFloat())
            .putFloat(KEY_CAMERA_BEARING, position.bearing.toFloat())
            .putFloat(KEY_CAMERA_TILT, position.tilt.toFloat())
            .apply()
    }

    private companion object {
        const val KEY_CURSOR_COLOR = "cursor_color"
        const val KEY_COORD_COLOR = "coord_color"
        const val KEY_DEPTH_DISPLAY_MODE = "depth_display_mode"
        const val KEY_DEPTH_TEXT_SIZE = "depth_text_size"
        const val KEY_COORD_TEXT_SIZE = "coord_text_size"
        const val KEY_LAST_BASEMAP = "last_basemap"
        const val KEY_CUSTOM_BASEMAP_URL = "custom_basemap_url"
        const val KEY_CUSTOM_BASEMAP_ATTRIBUTION = "custom_basemap_attribution"
        const val KEY_SAVED_BASEMAPS = "saved_basemaps"
        const val KEY_CAMERA_LAT = "camera_lat"
        const val KEY_CAMERA_LNG = "camera_lng"
        const val KEY_CAMERA_ZOOM = "camera_zoom"
        const val KEY_CAMERA_BEARING = "camera_bearing"
        const val KEY_CAMERA_TILT = "camera_tilt"
        const val KEY_LEGACY_SHOW_DEPTH = "show_depth"
        const val KEY_LEGACY_THEME_MODE = "ui_theme_mode"
        const val KEY_SHOW_WAYPOINT_NAMES = "show_waypoint_names"
        const val KEY_WAYPOINT_CLUSTERS = "wpt_clusters"
        const val KEY_WAYPOINT_HIDDEN_GROUPS = "wpt_hidden_groups"
        const val KEY_WAYPOINT_SORT = "wpt_sort"
        const val KEY_WAYPOINT_LAST_GROUP = "wpt_last_group"
        const val KEY_RASTER_QUALITY = "raster_quality"
        const val KEY_SHOW_GRID = "show_grid"
        const val KEY_SHOW_SCALE_BAR = "show_scale_bar"
        const val KEY_POSITION_FORMAT = "position_format"

        // A first start shows the world: nobody's home water is special.
        const val DEFAULT_LAT = 15f
        const val DEFAULT_LNG = 0f
        const val DEFAULT_ZOOM = 1.5f
    }
}
