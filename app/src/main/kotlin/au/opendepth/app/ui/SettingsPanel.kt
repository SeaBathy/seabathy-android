package au.opendepth.app.ui

import android.content.Context
import android.widget.TextView
import au.opendepth.app.settings.DepthDisplayMode
import au.opendepth.app.settings.VisualSettings
import au.opendepth.app.util.CoordinateFormatter
import au.opendepth.app.util.DisplayTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.awaitFrame
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * The Settings panel.
 *
 * Each row keeps a direct reference to its own label, so refreshing a value
 * after a change is a single assignment rather than a scan of the panel's
 * children looking for matching text.
 */
class SettingsPanel(
    private val context: Context,
    private val panels: PanelDialogs,
    private val xyzDialog: XyzTileDialog,
    private val dataSourceDialog: DataSourceDialog
) {
    data class Callbacks(
        val currentVisual: () -> VisualSettings,
        val onVisualChanged: (VisualSettings) -> Unit,
        val customBasemapConfigured: () -> Boolean,
        val xyz: XyzTileDialog.Callbacks,
        val onLoadMbtiles: () -> Unit,
        val onLoadGeoTiff: () -> Unit,
        val onEditDepthColours: () -> Unit,
        val onExportGpx: () -> Unit,
        val onShareDebugLog: () -> Unit,
        val rasterQuality: () -> au.opendepth.app.settings.RasterQuality,
        val onRasterQualityChanged: (au.opendepth.app.settings.RasterQuality) -> Unit,
        val showWaypointNames: () -> Boolean,
        val onShowWaypointNamesChanged: (Boolean) -> Unit,
        /** Close waypoints drawn as one numbered circle when zoomed out. */
        val showWaypointClusters: () -> Boolean = { true },
        val onShowWaypointClustersChanged: (Boolean) -> Unit = {},
        val dataSources: DataSourceDialog.Callbacks,
        val onNavigationSettings: () -> Unit,
        val onRoutes: () -> Unit,
        val onTides: () -> Unit,
        val onAnchor: () -> Unit,
        val onTracks: () -> Unit,
        val onConditions: () -> Unit,
        val onImportGpx: () -> Unit,
        val onBackup: () -> Unit,
        /** Changes made here not yet saved to the sync folder (0 with sync off): shown on Waypoints and backup. */
        val unsyncedChanges: () -> Int = { 0 },
        val onWaypointFromPhoto: () -> Unit = {},
        val showGrid: () -> Boolean,
        val onShowGridChanged: (Boolean) -> Unit,
        val showNavMarks: () -> Boolean,
        /** Turning on asks for the not-for-navigation confirmation first; [done] gets the new state. */
        val onShowNavMarksChanged: (Boolean, done: (Boolean) -> Unit) -> Unit,
        val onGetSeabed: () -> Unit,
        val zones: au.opendepth.app.map.MarineZonesController? = null,
        /** Asks once that the zones are a guide only; [done] runs when accepted. */
        val confirmZones: (done: () -> Unit) -> Unit = { it() },
        val onZonesChanged: () -> Unit = {},
        val showScaleBar: () -> Boolean = { true },
        val onShowScaleBarChanged: (Boolean) -> Unit = {},
        /** The side rail for a phone on its side: Map display > Sideways layout and Rail side. */
        val helm: HelmLayout? = null,
        /** How positions are written: one of [CoordinateFormatter.MODES]. */
        val positionFormat: () -> String = { CoordinateFormatter.MODE_DDM },
        val onPositionFormatChanged: (String) -> Unit = {},
        /** A position to show each format with (the middle of the chart), as latitude and longitude. */
        val positionExample: () -> Pair<Double, Double>? = { null },
        /** Opens the Storage screen: what the app keeps on the phone. */
        val onStorage: () -> Unit = {},
        val onDataSources: () -> Unit = {},
        /** Opens the drift planner over the chart. */
        val onDriftPlanner: (() -> Unit)? = null,
        /** Saves what's on the chart as a GPX file for a chartplotter. */
        val onPlotterExport: (() -> Unit)? = null,
        /** Opens the catch log: the catches with the sea and tide when caught. */
        val onCatchLog: (() -> Unit)? = null,
        /** Wrecks, artificial reefs, shark gear, fishing closures and NSW reefs (Australia page). */
        val fishing: au.opendepth.app.map.FishingLayersController? = null,
        /** The zone times are shown in was changed to the id given ([DisplayTime.PHONE], UTC or a zone). */
        val onDisplayTimeZoneChanged: ((String) -> Unit)? = null,
        /** Where the depth data is sharp (Depths page). */
        val detailMap: au.opendepth.app.map.DetailMapLayer? = null,
        /** Whether the app looks for newer depths for the areas saved (Depths page). */
        val depthUpdatesOn: () -> Boolean = { true },
        val onDepthUpdatesChanged: ((Boolean) -> Unit)? = null,
        /** The offline test is on (no internet used). */
        val offlineTestOn: () -> Boolean = { false },
        /** Turns the offline test on (after asking) or off. */
        val onOfflineTest: (() -> Unit)? = null,
        /** Shows the guided tour again (Settings > About). */
        val onGuidedTour: (() -> Unit)? = null
    )

    /**
     * Settings: a short menu of categories, each opening its own page, so nothing is a long scroll.
     * Australia-only layers (marine park zones, reef names, ramps, buoys) have their own page,
     * since the rest of the app works anywhere in the world.
     */
    fun show(callbacks: Callbacks) {
        val body = panels.body()
        val rows = mutableMapOf<String, TextView>()

        fun visual() = callbacks.currentVisual()
        fun onlineLayersDetail() =
            if (callbacks.customBasemapConfigured()) "Custom basemap set" else "Satellite, topo, or your own tile link"

        fun refresh() {
            val settings = visual()
            rows[ROW_CROSSHAIR]?.text =
                "Crosshair colour\n${colourName(settings.cursorColor)}"
            rows[ROW_COORDINATE]?.text =
                "Coordinate colour\n${colourName(settings.coordinateColor)}"
            rows[ROW_DEPTH_MODE]?.text =
                "Crosshair depth\n${DepthDisplayMode.labelFor(settings.depthDisplayMode)}"
            rows[ROW_COORD_SIZE]?.text =
                "Coordinate text size\n${settings.coordinateTextSize.roundToInt()} sp"
            rows[ROW_DEPTH_SIZE]?.text =
                "Depth text size\n${settings.depthTextSize.roundToInt()} sp"
            rows[ROW_XYZ]?.text = "Online map layers\n" + onlineLayersDetail()
            rows[ROW_WAYPOINT_NAMES]?.text = "Show waypoint names on map\n" +
                if (callbacks.showWaypointNames()) "On" else "Off"
            rows[ROW_WAYPOINT_CLUSTERS]?.text = "Group close waypoints when zoomed out\n" +
                if (callbacks.showWaypointClusters()) "On" else "Off"
            rows[ROW_GRID]?.text = "Latitude and longitude grid\n" +
                if (callbacks.showGrid()) "On" else "Off"
            rows[ROW_SCALE_BAR]?.text = "Scale bar\n" +
                if (callbacks.showScaleBar()) "On" else "Off"
            rows[ROW_POSITION_FORMAT]?.text = "Position format\n" +
                CoordinateFormatter.labelFor(callbacks.positionFormat())
            rows[ROW_NAV_MARKS]?.text = "Buoys and beacons (beta)\n" +
                if (callbacks.showNavMarks()) "On" else "Off"
        }

        /** Closes the open page and the menu: for rows that hand over to a screen on the chart. */
        fun closeAll() {
            categoryDialog?.dismiss()
            settingsDialog?.dismiss()
        }

        lateinit var openCategory: (Int) -> Unit

        /** Rebuilds the open page after a change that alters its rows. */
        fun reopen() {
            categoryDialog?.dismiss()
            openCategory(currentCategory)
        }

        fun mapDisplay(body: android.widget.LinearLayout) {
            rows[ROW_CROSSHAIR] = panels.row(
                "Crosshair colour",
                colourName(visual().cursorColor)
            ) {
                panels.showChoicePanel(
                    title = "Crosshair colour",
                    labels = COLOUR_NAMES,
                    selectedIndex = COLOUR_VALUES.indexOf(visual().cursorColor)
                ) { index ->
                    callbacks.onVisualChanged(visual().copy(cursorColor = COLOUR_VALUES[index]))
                    refresh()
                }
            }.also { panels.addRow(body, it) }

            rows[ROW_COORDINATE] = panels.row(
                "Coordinate colour",
                colourName(visual().coordinateColor)
            ) {
                panels.showChoicePanel(
                    title = "Coordinate colour",
                    labels = COLOUR_NAMES,
                    selectedIndex = COLOUR_VALUES.indexOf(visual().coordinateColor)
                ) { index ->
                    callbacks.onVisualChanged(
                        visual().copy(coordinateColor = COLOUR_VALUES[index])
                    )
                    refresh()
                }
            }.also { panels.addRow(body, it) }

            rows[ROW_DEPTH_MODE] = panels.row(
                "Crosshair depth",
                DepthDisplayMode.labelFor(visual().depthDisplayMode)
            ) {
                panels.showChoicePanel(
                    title = "Crosshair depth",
                    labels = DepthDisplayMode.LABELS,
                    selectedIndex = DepthDisplayMode.VALUES.indexOf(visual().depthDisplayMode)
                ) { index ->
                    callbacks.onVisualChanged(
                        visual().copy(depthDisplayMode = DepthDisplayMode.VALUES[index])
                    )
                    refresh()
                }
            }.also { panels.addRow(body, it) }

            rows[ROW_COORD_SIZE] = panels.row(
                "Coordinate text size",
                "${visual().coordinateTextSize.roundToInt()} sp"
            ) {
                panels.showChoicePanel(
                    title = "Coordinate text size",
                    labels = COORDINATE_SIZES.map { "$it sp" },
                    selectedIndex = COORDINATE_SIZES.indexOf(
                        visual().coordinateTextSize.roundToInt()
                    )
                ) { index ->
                    callbacks.onVisualChanged(
                        visual().copy(coordinateTextSize = COORDINATE_SIZES[index].toFloat())
                    )
                    refresh()
                }
            }.also { panels.addRow(body, it) }

            rows[ROW_DEPTH_SIZE] = panels.row(
                "Depth text size",
                "${visual().depthTextSize.roundToInt()} sp"
            ) {
                panels.showChoicePanel(
                    title = "Depth text size",
                    labels = DEPTH_SIZES.map { "$it sp" },
                    selectedIndex = DEPTH_SIZES.indexOf(visual().depthTextSize.roundToInt())
                ) { index ->
                    callbacks.onVisualChanged(
                        visual().copy(depthTextSize = DEPTH_SIZES[index].toFloat())
                    )
                    refresh()
                }
            }.also { panels.addRow(body, it) }

            rows[ROW_WAYPOINT_NAMES] = panels.row(
                "Show waypoint names on map",
                if (callbacks.showWaypointNames()) "On" else "Off"
            ) {
                panels.showChoicePanel(
                    title = "Show waypoint names on map",
                    labels = listOf("Off", "On"),
                    selectedIndex = if (callbacks.showWaypointNames()) 1 else 0
                ) { index ->
                    callbacks.onShowWaypointNamesChanged(index == 1)
                    refresh()
                }
            }.also { panels.addRow(body, it) }

            rows[ROW_WAYPOINT_CLUSTERS] = panels.row(
                "Group close waypoints when zoomed out",
                if (callbacks.showWaypointClusters()) "On" else "Off"
            ) {
                panels.showChoicePanel(
                    title = "Group close waypoints when zoomed out",
                    labels = listOf("Off", "On: a numbered circle, tap it to zoom in"),
                    selectedIndex = if (callbacks.showWaypointClusters()) 1 else 0
                ) { index ->
                    callbacks.onShowWaypointClustersChanged(index == 1)
                    refresh()
                }
            }.also { panels.addRow(body, it) }

            rows[ROW_GRID] = panels.row(
                "Latitude and longitude grid",
                if (callbacks.showGrid()) "On" else "Off"
            ) {
                panels.showChoicePanel(
                    title = "Latitude and longitude grid",
                    labels = listOf("Off", "On"),
                    selectedIndex = if (callbacks.showGrid()) 1 else 0
                ) { index ->
                    callbacks.onShowGridChanged(index == 1)
                    refresh()
                }
            }.also { panels.addRow(body, it) }

            rows[ROW_SCALE_BAR] = panels.row(
                "Scale bar",
                if (callbacks.showScaleBar()) "On" else "Off"
            ) {
                panels.showChoicePanel(
                    title = "Scale bar",
                    labels = listOf("Off", "On"),
                    selectedIndex = if (callbacks.showScaleBar()) 1 else 0
                ) { index ->
                    callbacks.onShowScaleBarChanged(index == 1)
                    refresh()
                }
            }.also { panels.addRow(body, it) }

            rows[ROW_POSITION_FORMAT] = panels.row(
                "Position format",
                CoordinateFormatter.labelFor(callbacks.positionFormat())
            ) {
                val example = callbacks.positionExample()
                panels.showChoicePanel(
                    title = "Position format",
                    labels = CoordinateFormatter.choiceLabels(example?.first, example?.second),
                    selectedIndex = CoordinateFormatter.MODES.indexOf(callbacks.positionFormat())
                ) { index ->
                    callbacks.onPositionFormatChanged(CoordinateFormatter.MODES[index])
                    refresh()
                }
            }.also { panels.addRow(body, it) }

            callbacks.helm?.let { helm ->
                lateinit var layoutRow: TextView
                layoutRow = panels.row("Sideways layout", helm.setting.label) {
                    panels.showChoicePanel(
                        title = "Sideways layout",
                        labels = SidewaysLayout.entries.map { it.label },
                        selectedIndex = helm.setting.ordinal
                    ) { index ->
                        helm.changeSetting(SidewaysLayout.entries[index])
                        layoutRow.text = "Sideways layout\n${helm.setting.label}"
                    }
                }.also { panels.addRow(body, it) }
                lateinit var sideRow: TextView
                sideRow = panels.row("Rail side", helm.side.label) {
                    panels.showChoicePanel(
                        title = "Rail side",
                        labels = RailSide.entries.map { it.label },
                        selectedIndex = helm.side.ordinal
                    ) { index ->
                        helm.changeSide(RailSide.entries[index])
                        sideRow.text = "Rail side\n${helm.side.label}"
                    }
                }.also { panels.addRow(body, it) }
            }
        }

        fun depths(body: android.widget.LinearLayout) {
            panels.addRow(
                body,
                panels.row("Get seabed depths", "Draw the area on the chart. Free depth data, anywhere in the world") {
                    closeAll()
                    callbacks.onGetSeabed()
                }
            )
            callbacks.detailMap?.let { detail ->
                fun detailLabel() = if (detail.always) "On: coloured by how sharp the depth data is" else "Off: shown while you draw a seabed box"
                lateinit var detailRow: TextView
                panels.rowWithInfo("Where the detail is", detailLabel(), onInfo = { LayerExplainers.show(context, LayerExplainers.DETAIL_MAP) }) {
                    panels.showChoicePanel(
                        title = "Where the detail is",
                        labels = listOf("Off", "On"),
                        selectedIndex = if (detail.always) 1 else 0
                    ) { index ->
                        detail.setAlways(index == 1)
                        detailRow.text = "Where the detail is\n${detailLabel()}"
                    }
                }.also {
                    detailRow = panels.infoRowLabel(it)
                    panels.addRow(body, it)
                }
            }
            panels.addRow(
                body,
                panels.row("Load MBTiles file", "Charts and map packs (.mbtiles)") {
                    callbacks.onLoadMbtiles()
                }
            )
            panels.addRow(
                body,
                panels.row("Load GeoTIFF", "Depth surveys (.tif)") {
                    callbacks.onLoadGeoTiff()
                }
            )
            val qualities = au.opendepth.app.settings.RasterQuality.entries
            lateinit var qualityRow: TextView
            qualityRow = panels.row("GeoTIFF quality", callbacks.rasterQuality().label) {
                panels.showChoicePanel(
                    title = "GeoTIFF quality",
                    labels = qualities.map { "${it.label} — ${it.detail}" },
                    selectedIndex = qualities.indexOf(callbacks.rasterQuality())
                ) { index ->
                    callbacks.onRasterQualityChanged(qualities[index])
                    qualityRow.text = "GeoTIFF quality\n${qualities[index].label}"
                }
            }.also { panels.addRow(body, it) }

            fun limitLabel(mb: Int) = if (mb == 0) "Auto (about ${au.opendepth.app.storage.HighDetailDepths.autoLimitMb()} MB on this phone now)" else "$mb MB"
            lateinit var limitRow: TextView
            limitRow = panels.row("High-detail download size", limitLabel(au.opendepth.app.storage.HighDetailDepths.limitChoice(context))) {
                val choices = au.opendepth.app.storage.HighDetailDepths.LIMIT_CHOICES
                panels.showChoicePanel(
                    title = "High-detail download size",
                    labels = choices.map { if (it == 0) limitLabel(0) + " — follows the phone's free memory" else "$it MB" + if (it >= 500) " — phones with plenty of memory" else "" },
                    selectedIndex = choices.indexOf(au.opendepth.app.storage.HighDetailDepths.limitChoice(context)).coerceAtLeast(0)
                ) { index ->
                    au.opendepth.app.storage.HighDetailDepths.setLimitChoice(context, choices[index])
                    limitRow.text = "High-detail download size\n${limitLabel(choices[index])}"
                }
            }.also { panels.addRow(body, it) }

            callbacks.onDepthUpdatesChanged?.let { change ->
                fun updatesLabel() = if (callbacks.depthUpdatesOn()) "On: looks once a day, and tells you on the layer's card" else "Off"
                lateinit var updatesRow: TextView
                updatesRow = panels.row("Check for newer depths", updatesLabel()) {
                    panels.showChoicePanel(
                        title = "Check for newer depths",
                        labels = listOf("Off", "On — for the areas of Australia you saved. Nothing is downloaded until you ask"),
                        selectedIndex = if (callbacks.depthUpdatesOn()) 1 else 0
                    ) { index ->
                        change(index == 1)
                        updatesRow.text = "Check for newer depths\n${updatesLabel()}"
                    }
                }.also { panels.addRow(body, it) }
            }

            body.addView(panels.sectionHeader("DEPTH COLOURS"))
            body.addView(
                panels.caption(
                    "Colours and depth range for survey layers. Depths outside the range are hidden.",
                    topPaddingDp = 0
                )
            )
            panels.addRow(
                body,
                panels.row(
                    "Survey colours",
                    "Palette, depth range, shading"
                ) {
                    callbacks.onEditDepthColours()
                }
            )
        }

        fun maps(body: android.widget.LinearLayout) {
            rows[ROW_XYZ] = panels.row("Online map layers", onlineLayersDetail()) {
                xyzDialog.show(callbacks.xyz)
            }.also { panels.addRow(body, it) }
            panels.addRow(
                body,
                panels.row(
                    "Offline maps",
                    "Draw the area on the chart, then download it"
                ) {
                    dataSourceDialog.show(callbacks.dataSources)
                }
            )
            callbacks.onOfflineTest?.let { toggle ->
                panels.addRow(body, panels.row(
                    "Offline test",
                    if (callbacks.offlineTestOn()) "On: no internet used. Tap to turn off"
                    else "Act as if there's no signal, to check your downloads before you go"
                ) {
                    closeAll()
                    toggle()
                })
            }
        }

        fun boat(body: android.widget.LinearLayout) {
            panels.addRow(
                body,
                panels.row("Boat & navigation", "Speed, fuel, draft, units, alarms") {
                    callbacks.onNavigationSettings()
                }
            )
            panels.addRow(
                body,
                panels.row("Saved routes", "Load, go, rename, export") {
                    callbacks.onRoutes()
                }
            )
            panels.addRow(
                body,
                panels.row("Anchor alarm", "Alarm if the boat drags") {
                    closeAll()
                    callbacks.onAnchor()
                }
            )
            panels.addRow(
                body,
                panels.row("Tracks", "Record where the boat goes, share as GPX") {
                    closeAll()
                    callbacks.onTracks()
                }
            )
            callbacks.onDriftPlanner?.let { open ->
                panels.addRow(body, panels.row("Drift planner", "Where to start a drift so it passes over a mark") {
                    closeAll()
                    open()
                })
            }
            callbacks.onCatchLog?.let { open ->
                panels.addRow(body, panels.row("Catch log", "Your catches with the sea and tide when caught") {
                    closeAll()
                    open()
                })
            }
        }

        fun tidesAndSea(body: android.widget.LinearLayout) {
            panels.addRow(
                body,
                panels.row("Tides", "Heights, highs and lows, offline") {
                    closeAll()
                    callbacks.onTides()
                }
            )
            panels.addRow(
                body,
                panels.row("Sea conditions", "Currents, waves, wind, sea temperature, offline") {
                    closeAll()
                    callbacks.onConditions()
                }
            )
            callbacks.onDisplayTimeZoneChanged?.let { changed ->
                panels.addRow(body, panels.row(TimeZoneChooser.TITLE, DisplayTime.choiceLabel()) {
                    TimeZoneChooser(panels).show(DisplayTime.chosen) { id ->
                        changed(id)
                        reopen()
                    }
                })
            }
        }

        fun australia(body: android.widget.LinearLayout) {
            body.addView(
                panels.caption(
                    "These layers cover Australian waters only. Everything else in SeaBathy works anywhere in the world.",
                    topPaddingDp = 0
                )
            )
            callbacks.zones?.let { zones ->
                fun about(e: Explainer) = { LayerExplainers.show(context, e) }
                panels.addRow(body, panels.rowWithInfo("Marine park zones", zones.mode.label + if (zones.mode == au.opendepth.app.map.ZoneMode.OFF) ": no-take zones in green" else "",
                    onInfo = about(LayerExplainers.ZONES)) {
                    val modes = au.opendepth.app.map.ZoneMode.entries
                    panels.showChoicePanel("Marine park zones", modes.map { it.label }, modes.indexOf(zones.mode)) { i ->
                        fun set() {
                            zones.setMode(modes[i])
                            callbacks.onZonesChanged()
                            reopen()
                        }
                        if (modes[i] != au.opendepth.app.map.ZoneMode.OFF && !zones.acknowledged) callbacks.confirmZones { set() } else set()
                    }
                })
                panels.addRow(body, panels.rowWithInfo("Reef and island names", if (zones.names) "On" else "Off: named reefs, islands, shoals and banks",
                    onInfo = about(LayerExplainers.NAMES)) {
                    zones.setNames(!zones.names)
                    callbacks.onZonesChanged()
                    reopen()
                })
                panels.addRow(body, panels.rowWithInfo("Boat ramps", if (zones.ramps) "On" else "Off", onInfo = about(LayerExplainers.RAMPS)) {
                    zones.setRamps(!zones.ramps)
                    callbacks.onZonesChanged()
                    reopen()
                })
                panels.addRow(body, panels.row("Warn me in a no-take zone", if (zones.warn) "On: when the GPS is on, even with the zones hidden. An aid only: it can be late or miss a zone (GPS error, app closed, zones out of date)" else "Off") {
                    zones.setWarn(!zones.warn)
                    reopen()
                })
            }
            callbacks.fishing?.let { fishing ->
                fun toggle(id: String, title: String, on: Boolean, off: String, set: (Boolean) -> Unit) {
                    val onClick = {
                        set(!on)
                        callbacks.onZonesChanged()
                        reopen()
                    }
                    val row = LayerExplainers.forFishing(id)?.let { e ->
                        panels.rowWithInfo(title, if (on) "On" else "Off: $off", onInfo = { LayerExplainers.show(context, e) }, onClick = onClick)
                    } ?: panels.row(title, if (on) "On" else "Off: $off", onClick = onClick)
                    panels.addRow(body, row)
                }
                toggle(LayerExplainers.WRECKS, "Shipwrecks", fishing.wrecks, "about 5,700 wrecks. Many positions are approximate", fishing::setWrecks)
                toggle(LayerExplainers.REEFS, "Artificial reefs", fishing.reefs, "reefs built for fishing in Queensland, and the Gold Coast reef", fishing::setReefs)
                toggle(LayerExplainers.SHARK_GEAR, "Shark nets and drumlines", fishing.sharkGear, "Queensland Shark Control Program gear", fishing::setSharkGear)
                toggle(LayerExplainers.CLOSURES, "Fishing closures", fishing.closures,
                    "closed areas, fishing limits, no-anchoring and fish habitat areas (Qld, WA, Great Barrier Reef)", fishing::setClosures)
                toggle(LayerExplainers.NSW_REEFS, "NSW seabed reefs", fishing.nswReefs,
                    "reef mapped from lidar and sonar. Loads as you zoom in, kept for offline", fishing::setNswReefs)
                toggle(LayerExplainers.SEAGRASS, "Seagrass", fishing.seagrass, "mapped seagrass beds (Seamap Australia). Online only", fishing::setSeagrass)
                toggle(LayerExplainers.SEABED_SAMPLES, "Seabed samples (mud, sand, gravel)", fishing.seabedSamples,
                    "Geoscience Australia samples. Load as you zoom in, kept for offline", fishing::setSeabedSamples)
            }
            panels.rowWithInfo(
                "Buoys and beacons (beta)",
                if (callbacks.showNavMarks()) "On" else "Off",
                onInfo = { LayerExplainers.show(context, LayerExplainers.NAV_MARKS) }
            ) {
                panels.showChoicePanel(
                    title = "Buoys and beacons (beta)",
                    labels = listOf("Off", "On"),
                    selectedIndex = if (callbacks.showNavMarks()) 1 else 0
                ) { index ->
                    callbacks.onShowNavMarksChanged(index == 1) { refresh() }
                }
            }.also {
                rows[ROW_NAV_MARKS] = panels.infoRowLabel(it)
                panels.addRow(body, it)
            }
        }

        fun dataAndBackup(body: android.widget.LinearLayout) {
            panels.addRow(
                body,
                panels.row("Backup and restore", "Waypoints, photos, routes, tracks and settings; daily to a folder; sync between devices") {
                    closeAll()
                    callbacks.onBackup()
                }
            )
            panels.addRow(
                body,
                panels.row("Waypoint from a photo", "Where a gallery photo was taken, with the tide and sea then") {
                    closeAll()
                    callbacks.onWaypointFromPhoto()
                }
            )
            panels.addRow(
                body,
                panels.row("Import GPX, KML or KMZ", "From a plotter, Google Earth or another app") {
                    callbacks.onImportGpx()
                }
            )
            panels.addRow(
                body,
                panels.row("Export waypoints and route", "Share as a GPX file") {
                    callbacks.onExportGpx()
                }
            )
            callbacks.onPlotterExport?.let { export ->
                panels.addRow(body, panels.row("Export for a chartplotter", "What's on screen, with contours and marks, as GPX for an SD card") {
                    closeAll()
                    export()
                })
            }
            panels.addRow(
                body,
                panels.row("Storage", "What the app keeps on this phone") {
                    callbacks.onStorage()
                }
            )
            panels.addRow(
                body,
                panels.row("Data sources", "Where the free data comes from, and what is working now") {
                    callbacks.onDataSources()
                }
            )
            body.addView(
                panels.caption(
                    "If something goes wrong, share this log so it can be fixed. It includes file names, " +
                        "names of your alert places and map areas, so read it before posting it publicly.",
                    topPaddingDp = 0
                )
            )
            panels.addRow(
                body,
                panels.row("Export debug log", "What the app did, and any errors") {
                    callbacks.onShareDebugLog()
                }
            )
        }

        fun about(body: android.widget.LinearLayout) {
            panels.addRow(
                body,
                panels.row("Help and guide", "How to use SeaBathy, on seabathy.com") {
                    openLink(AppLinks.GUIDE_URL)
                }
            )
            callbacks.onGuidedTour?.let { tour ->
                panels.addRow(body, panels.row("Guided tour", "A quick look at the main buttons on the chart") {
                    closeAll()
                    tour()
                })
            }
            panels.addRow(
                body,
                panels.row("Share SeaBathy", "Send a link to a friend or your fishing club") {
                    shareApp()
                }
            )
            if (au.opendepth.app.BuildConfig.PLAY_STORE) {
                panels.addRow(
                    body,
                    panels.row("Rate SeaBathy on Google Play", "Reviews help other boaters find the app") {
                        rateApp()
                    }
                )
            }
            panels.addRow(
                body,
                panels.row("Safety and terms", "Not for navigation: what SeaBathy is and isn't") {
                    SafetyTerms.show(context)
                }
            )
            panels.addRow(
                body,
                panels.row("Privacy policy", "No account, no ads, no tracking: what the app sends and why") {
                    openPrivacyPolicy()
                }
            )
            panels.addRow(
                body,
                panels.row("Licences and credits", "Open-source libraries and data sources") {
                    showLicences()
                }
            )
        }

        val categories = listOf(
            Triple("Map display", "Crosshair, text sizes, waypoint names, grid, scale bar, position format, sideways layout", ::mapDisplay),
            Triple("Depths", "Seabed downloads, your own files, depth colours", ::depths),
            Triple("Online and offline maps", "Satellite and other map layers, save maps offline", ::maps),
            Triple("Boat and navigation", "Boat, units, routes, anchor alarm, tracks, drift planner", ::boat),
            Triple("Tides and sea conditions", "Tide charts, wind, waves, currents, sea temperature, time zone", ::tidesAndSea),
            Triple("Australia", "Marine park zones, closures, wrecks, reefs, seagrass, boat ramps, buoys", ::australia),
            Triple(
                "Waypoints and backup",
                "Backup, sync, photos, GPX and KML, storage, debug log" + callbacks.unsyncedChanges().let { n ->
                    when (n) {
                        0 -> ""
                        1 -> " · 1 change not synced yet"
                        else -> " · $n changes not synced yet"
                    }
                },
                ::dataAndBackup
            ),
            Triple(
                "About",
                if (au.opendepth.app.BuildConfig.PLAY_STORE) "Help, guided tour, share, rate, safety and terms, privacy, licences"
                else "Help, guided tour, share, safety and terms, privacy, licences",
                ::about
            )
        )

        openCategory = { index ->
            currentCategory = index
            val (title, _, build) = categories[index]
            val page = panels.body()
            rows.clear()
            build(page)
            refresh()
            categoryDialog = panels.showPanel(title, page)
        }

        val menu = panels.body()
        categories.forEachIndexed { index, (title, detail, _) ->
            panels.addRow(menu, panels.row(title, detail) { openCategory(index) })
        }
        settingsDialog = panels.showPanel("Settings", menu)
    }

    private var categoryDialog: android.app.Dialog? = null
    private var currentCategory = 0

    private fun openPrivacyPolicy() = openLink(PRIVACY_POLICY_URL)

    /** Opens [url] in the browser; with none, says the address so it can be typed. */
    private fun openLink(url: String) {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }.onFailure {
            android.widget.Toast.makeText(context, url, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Android's own share sheet with a short line and the link: nothing else is sent anywhere. */
    private fun shareApp() {
        val link = AppLinks.shareUrl(au.opendepth.app.BuildConfig.PLAY_STORE, context.packageName)
        val send = android.content.Intent(android.content.Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(android.content.Intent.EXTRA_SUBJECT, "SeaBathy")
            .putExtra(android.content.Intent.EXTRA_TEXT, AppLinks.shareText(link))
        val chooser = android.content.Intent.createChooser(send, "Share SeaBathy")
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(chooser) }.onFailure {
            android.widget.Toast.makeText(context, link, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** The Play Store app on SeaBathy's page, or the page in the browser without it. */
    private fun rateApp() {
        val market = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(AppLinks.marketUri(context.packageName)))
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(market) }.onFailure { openLink(AppLinks.storeWebUrl(context.packageName)) }
    }

    /**
     * The licence texts are long (over 200,000 characters): one block of text that size
     * froze the screen while it was laid out. They are read away from the screen's thread
     * and shown a few paragraphs at a time, a few blocks each frame, from the top.
     */
    private fun showLicences() {
        val body = panels.body()
        val loading = panels.caption("Loading…")
        body.addView(loading)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        panels.showPanel("Licences and credits", body, onDismiss = { scope.cancel() })
        loading.setTextColor(AppTheme.palette.secondaryText)
        scope.launch {
            val chunks = withContext(Dispatchers.IO) {
                runCatching {
                    licenceChunks(context.assets.open("licenses.txt").bufferedReader().use { it.readText() })
                }.getOrNull()
            }
            if (chunks == null) {
                loading.text = "The licence texts couldn't be read."
                return@launch
            }
            body.removeView(loading)
            var index = 0
            while (index < chunks.size) {
                var chars = 0
                while (index < chunks.size && (chars == 0 || chars + chunks[index].length <= LICENCE_CHARS_PER_FRAME)) {
                    // Added after the panel's colours were set, so a licence that says "remove"
                    // or "delete" isn't drawn as a warning: it keeps the caption's colour.
                    body.addView(panels.caption(chunks[index], topPaddingDp = if (index == 0) 4 else 8))
                    chars += chunks[index].length
                    index++
                }
                if (index < chunks.size) awaitFrame()
            }
        }
    }

    /** The open Settings sheet; tides, anchor and tracks close it, as they work on the chart. */
    private var settingsDialog: android.app.Dialog? = null

    private fun colourName(value: String): String {
        val index = COLOUR_VALUES.indexOf(value)
        return if (index >= 0) COLOUR_NAMES[index] else "Custom"
    }

    private companion object {
        /** About how much licence text is added to the panel in one frame. */
        const val LICENCE_CHARS_PER_FRAME = 8_000
        const val PRIVACY_POLICY_URL = "https://seabathy.com/privacy"
        const val ROW_CROSSHAIR = "crosshair"
        const val ROW_COORDINATE = "coordinate"
        const val ROW_DEPTH_MODE = "depthMode"
        const val ROW_COORD_SIZE = "coordinateSize"
        const val ROW_DEPTH_SIZE = "depthSize"
        const val ROW_XYZ = "xyz"
        const val ROW_WAYPOINT_NAMES = "waypointNames"
        const val ROW_WAYPOINT_CLUSTERS = "waypointClusters"
        const val ROW_GRID = "grid"
        const val ROW_SCALE_BAR = "scaleBar"
        const val ROW_POSITION_FORMAT = "positionFormat"
        const val ROW_NAV_MARKS = "nav_marks"

        val COLOUR_NAMES = listOf(
            "Marine teal",
            "Green",
            "Orange",
            "Red",
            "Purple",
            "White"
        )
        val COLOUR_VALUES = listOf(
            "#19C6B3",
            "#22C55E",
            "#F97316",
            "#EF4444",
            "#A855F7",
            "#F4F6F8"
        )

        val COORDINATE_SIZES = listOf(11, 12, 13, 14, 15, 16)
        val DEPTH_SIZES = listOf(10, 11, 12, 13, 14, 15, 16)
    }
}

/** About how long each block of the licence texts is, in characters. */
private const val LICENCE_CHUNK_CHARS = 3_000

/**
 * Splits [text] into blocks of whole paragraphs at the blank lines between them, each block
 * at least [target] characters (the last one can be shorter; a paragraph longer than that is a
 * block of its own). The blank line where one block ends is left out, as the space between the
 * blocks on screen stands for it, and no block starts or ends with a blank line. Pure, unit-tested.
 */
internal fun licenceChunks(text: String, target: Int = LICENCE_CHUNK_CHARS): List<String> {
    val chunks = mutableListOf<String>()
    val lines = mutableListOf<String>()
    var size = 0
    fun flush() {
        while (lines.isNotEmpty() && lines.last().isBlank()) lines.removeAt(lines.lastIndex)
        if (lines.isNotEmpty()) chunks += lines.joinToString("\n")
        lines.clear()
        size = 0
    }
    for (line in text.lines()) {
        if (line.isBlank()) {
            // No block starts with a blank line; a long enough block ends at one.
            if (lines.isEmpty()) continue
            if (size >= target) {
                flush()
                continue
            }
        }
        lines += line
        size += line.length + 1
    }
    flush()
    return chunks
}
