package au.opendepth.app.ui

import au.opendepth.app.conditions.ColourChoice
import au.opendepth.app.conditions.ConditionsFeature
import au.opendepth.app.conditions.ContourKinds
import au.opendepth.app.conditions.TimeMarksView
import au.opendepth.app.geotiff.DepthGridRenderer
import au.opendepth.app.geotiff.ShallowWater
import au.opendepth.app.map.BaseMapLayers
import au.opendepth.app.map.DepthContourLayers
import au.opendepth.app.map.DetailMap
import au.opendepth.app.map.FishingLayersController
import au.opendepth.app.map.MarineZonesController
import au.opendepth.app.map.SeabedSampleTiles
import au.opendepth.app.map.WaypointOverlayController
import au.opendepth.app.map.ZoneMode
import au.opendepth.app.model.DepthRampSettings
import au.opendepth.app.track.TrackSpeedLines

/**
 * One line of the map key: a colour square ([swatch]), a short colour bar ([gradient], left to
 * right), a buoy or beacon ([icon], a [au.opendepth.app.map.NavMarkIcons] key), or a line
 * ([line], [dashed]); then what it means and a note.
 */
data class KeyEntry(
    val label: String,
    val swatch: Int? = null,
    val gradient: List<Int>? = null,
    val icon: String? = null,
    val line: Boolean = false,
    val dashed: Boolean = false,
    val note: String = ""
)

/** A heading of the map key and its lines. */
data class KeySection(val title: String, val entries: List<KeyEntry>)

/** Something on the chart that can say what its colours and marks mean, while it is shown. */
fun interface KeyProvider {
    fun keyEntries(): List<KeySection>
}

/**
 * The map key: what each colour, line and mark on the chart means, for the layers that are on
 * now. Every colour is the same constant the map is painted with, so the key can't drift from
 * the chart. Pure: no network, no data read, unit-tested.
 */
object MapKey {

    /** "#RRGGBB" as an opaque ARGB colour (Color.parseColor isn't there in unit tests). */
    fun hex(colour: String): Int = (0xFF000000L or colour.removePrefix("#").toLong(16)).toInt()

    // Depth layers ------------------------------------------------------------------------------

    /** A visible depth layer: its name, colours and whether its contours are on. */
    data class DepthLayer(val name: String, val ramp: DepthRampSettings, val contours: Boolean)

    /** Steps along a colour bar. */
    private const val GRADIENT_STEPS = 16

    /** The depth layer's colours, shallow (left) to deep, as it paints them: the palette, turned over when inverted, or by slope. */
    fun depthGradient(ramp: DepthRampSettings): List<Int> = DepthGridRenderer.legendRow(ramp, GRADIENT_STEPS).toList()

    /** [depth] writes a depth given in metres (positive down) in the user's unit. */
    fun depthLayer(layer: DepthLayer, depth: (Double) -> String, shallowMarkMetres: Double): KeySection {
        val ramp = layer.ramp.normalised()
        val entries = mutableListOf<KeyEntry>()
        entries += if (ramp.colourBySlope) {
            KeyEntry("Colours by slope", gradient = depthGradient(ramp), note = "Flat blue to red at ${ramp.steepestDegrees.toInt()}° or steeper")
        } else {
            KeyEntry(
                "Depth colours", gradient = depthGradient(ramp),
                note = "${depth(-ramp.shallowMetres)} to ${depth(-ramp.deepMetres)}" +
                    if (ramp.showOutside) ", beyond in the end colours" else ", outside the range not drawn"
            )
        }
        if (shallowMarkMetres > 0.0) {
            entries += KeyEntry("Shallow water", swatch = ShallowWater.RED, note = "Red stripes where shallower than ${depth(shallowMarkMetres)}")
        }
        if (layer.contours) entries += KeyEntry("Contours", swatch = hex(DepthContourLayers.LINE_COLOUR), line = true, note = "Lines of equal depth, labelled")
        return KeySection(layer.name, entries)
    }

    // Australian layers ----------------------------------------------------------------------

    fun zones(mode: ZoneMode, names: Boolean, ramps: Boolean): KeySection? {
        val entries = buildList {
            if (mode != ZoneMode.OFF) add(KeyEntry("No-take zone", swatch = hex(MarineZonesController.NT_COLOUR), note = "No fishing or collecting"))
            if (mode == ZoneMode.ALL) {
                add(KeyEntry("Limited fishing", swatch = hex(MarineZonesController.LIM_COLOUR), note = "Some fishing, with limits"))
                add(KeyEntry("General use", swatch = hex(MarineZonesController.GEN_COLOUR), note = "Fishing under the park's rules"))
            }
            if (names) add(KeyEntry("Reef and island names", note = "Text on the chart"))
            if (ramps) add(KeyEntry("Boat ramps", note = "Ramp symbol"))
        }
        return entries.takeIf { it.isNotEmpty() }?.let { KeySection("Marine parks", it) }
    }

    /** [on]: the ids of the fishing layers shown ([LayerExplainers.FISHING_IDS]). */
    fun fishing(on: Set<String>): KeySection? {
        val entries = buildList {
            if (LayerExplainers.WRECKS in on) add(KeyEntry("Shipwreck", swatch = hex(FishingLayersController.WRECK_COLOUR), note = "Many positions approximate"))
            if (LayerExplainers.REEFS in on) add(KeyEntry("Artificial reef", swatch = hex(FishingLayersController.REEF_COLOUR)))
            if (LayerExplainers.SHARK_GEAR in on) add(KeyEntry("Shark nets and drumlines", swatch = hex(FishingLayersController.SHARK_COLOUR), note = "Keep clear"))
            if (LayerExplainers.CLOSURES in on) {
                add(KeyEntry("Closed area", swatch = hex(FishingLayersController.CLOSED_COLOUR)))
                add(KeyEntry("Fishing limits", swatch = hex(FishingLayersController.LIMITS_COLOUR)))
                add(KeyEntry("No anchoring", swatch = hex(FishingLayersController.ANCHOR_COLOUR)))
                add(KeyEntry("Fish habitat", swatch = hex(FishingLayersController.HABITAT_COLOUR)))
            }
            if (LayerExplainers.NSW_REEFS in on) add(KeyEntry("NSW seabed reef", swatch = hex(FishingLayersController.NSW_REEF_COLOUR)))
            if (LayerExplainers.SEAGRASS in on) add(KeyEntry("Seagrass beds", note = "Shading drawn by Seamap Australia's own map"))
            if (LayerExplainers.SEABED_SAMPLES in on) {
                SeabedSampleTiles.Kind.entries.forEach { k ->
                    add(KeyEntry("Seabed sample: mostly ${k.word}", swatch = hex(k.colour)))
                }
                add(KeyEntry("Seabed sample: mixed or unknown", swatch = hex(SeabedSampleTiles.OTHER_COLOUR)))
            }
        }
        return entries.takeIf { it.isNotEmpty() }?.let { KeySection("Fishing layers", it) }
    }

    /** Buoys and beacons: the common marks, drawn with the chart's own icons. */
    val NAV_MARK_ICONS = listOf(
        "port|buoy" to "Port hand", "stbd|buoy" to "Starboard hand",
        "card_n|buoy" to "North cardinal", "card_e|buoy" to "East cardinal",
        "card_s|buoy" to "South cardinal", "card_w|buoy" to "West cardinal",
        "isolated|buoy" to "Isolated danger", "safe|buoy" to "Safe water",
        "special|buoy" to "Special mark", "lighthouse|light" to "Lighthouse", "mooring|buoy" to "Mooring"
    )

    fun navMarks(on: Boolean): KeySection? = if (!on) null else KeySection(
        "Buoys and beacons (beta)",
        NAV_MARK_ICONS.map { (icon, label) -> KeyEntry(label, icon = icon) } +
            KeyEntry("Beacons", note = "Drawn as a pile with the same colours and topmark")
    )

    fun detailMap(on: Boolean): KeySection? = if (!on) null else KeySection(
        "Where the detail is",
        DetailMap.TIER_COLOURS.mapIndexed { i, c -> KeyEntry("Depth data ${DetailMap.TIER_LABELS[i]}", swatch = hex(c)) }
    )

    // Your marks ----------------------------------------------------------------------------------

    data class Marks(
        val waypoints: Boolean = false,
        val clusters: Boolean = false,
        val route: Boolean = false,
        val navigating: Boolean = false,
        val track: Boolean = false,
        val trackBySpeed: Boolean = false,
        val catches: Boolean = false
    )

    /** [speedLabels]: the speed bands in the user's unit ([TrackSpeedLines.keyLabels]). */
    fun marks(m: Marks, speedLabels: List<String>): KeySection? {
        val entries = buildList {
            if (m.waypoints) add(KeyEntry("Waypoint", note = "In the colour and symbol you picked"))
            if (m.waypoints && m.clusters) add(KeyEntry("Group of waypoints", swatch = hex(WaypointOverlayController.CLUSTER_FILL), note = "Number inside; tap to zoom in"))
            if (m.route) add(KeyEntry("Route", swatch = hex(BaseMapLayers.ACCENT), line = true, dashed = true))
            if (m.navigating) add(KeyEntry("Line to the next mark", swatch = hex(BaseMapLayers.NAV), line = true))
            if (m.track && m.trackBySpeed) {
                TrackSpeedLines.COLOURS.forEachIndexed { band, c ->
                    add(KeyEntry("Track: ${speedLabels.getOrElse(band) { "" }}", swatch = hex(c), line = true))
                }
            } else if (m.track) add(KeyEntry("Track", swatch = hex(BaseMapLayers.TRACK), line = true))
            if (m.catches) add(KeyEntry("Catch", note = "Fish symbol; an outline when released"))
        }
        return entries.takeIf { it.isNotEmpty() }?.let { KeySection("Your marks", it) }
    }

    // Sea conditions ----------------------------------------------------------------------------

    /**
     * The sea conditions as shown: the colours and their key's labels (null when no colours
     * show), the kinds of line on the map ([kindsIn]) and whether the time bar shows.
     */
    data class Sea(
        val choice: ColourChoice,
        val gradient: List<Int>?,
        val low: String = "",
        val high: String = "",
        val lineKinds: Set<String> = emptySet(),
        val timeBar: Boolean = false
    )

    private val KIND = Regex("\"kind\":\"([^\"]+)\"")

    /** The line kinds in the sea conditions' line GeoJSON. */
    fun kindsIn(json: String?): Set<String> = json?.let { s -> KIND.findAll(s).map { it.groupValues[1] }.toSet() }.orEmpty()

    fun sea(s: Sea): KeySection? {
        val k = s.lineKinds
        val entries = buildList {
            s.gradient?.takeIf { s.choice != ColourChoice.NONE }?.let { add(KeyEntry(s.choice.label, gradient = it, note = "${s.low} to ${s.high}")) }
            if (k.any { it in ContourKinds.TEMPERATURE }) add(KeyEntry("Temperature lines", swatch = ConditionsFeature.TEMP_LINE_COLOUR, line = true, note = "Labelled in degrees"))
            if ("band" in k) add(KeyEntry("Target temperature band", swatch = ConditionsFeature.BAND_LINE_COLOUR, line = true))
            if (k.any { it in ContourKinds.TEMP_FRONTS }) add(KeyEntry("Temperature front", swatch = ConditionsFeature.FRONT_COLOUR, line = true, note = "Thicker where sharper"))
            if (k.any { it in ContourKinds.CHL_FRONTS }) add(KeyEntry("Chlorophyll front", swatch = ConditionsFeature.FRONT_COLOUR, line = true, dashed = true))
            // Over maps other than sea level the outlines and paths are drawn light ("_light"); "warm" and
            // "cold" alone are also the eddies' middle points, so a light outline wins.
            val light = ConditionsFeature.LIGHT_EDDY_COLOUR
            if ("warm" in k || "warm_light" in k) add(KeyEntry("Warm eddy (W)", swatch = if ("warm_light" in k) light else ConditionsFeature.WARM_EDDY_COLOUR,
                line = true, note = "Sea level above average"))
            if (k.any { it in ContourKinds.COLD }) add(KeyEntry("Cold eddy (C)", swatch = if ("cold_light" in k) light else ConditionsFeature.COLD_EDDY_COLOUR,
                line = true, dashed = true, note = "Sea level below average"))
            if ("path_warm" in k || "path_cold" in k) {
                add(KeyEntry("Warm eddy's path", swatch = ConditionsFeature.WARM_PATH_COLOUR, line = true, dashed = true, note = "Forecast, dots at +3 and +7 days"))
                add(KeyEntry("Cold eddy's path", swatch = ConditionsFeature.COLD_PATH_COLOUR, line = true, dashed = true))
            } else if (k.any { it in ContourKinds.EDDY_PATHS }) {
                add(KeyEntry("Eddy's path", swatch = light, line = true, dashed = true, note = "Forecast, dots at +3 and +7 days"))
            }
            if (k.any { it in ContourKinds.MEET }) add(KeyEntry("Where currents meet", swatch = ConditionsFeature.MEET_COLOUR, line = true, dashed = true, note = "Wider where stronger"))
            if (s.timeBar) add(KeyEntry("Hindcast", swatch = TimeMarksView.PAST, note = "Shaded on the time bar: hours gone"))
        }
        return entries.takeIf { it.isNotEmpty() }?.let { KeySection("Sea conditions", it) }
    }

    // Offline test --------------------------------------------------------------------------------

    fun offlineTest(on: Boolean): KeySection? = if (!on) null else KeySection(
        "Offline test",
        listOf(
            KeyEntry("Saved maps and depths", swatch = OfflineTest.MAP_COLOUR_INT, line = true, dashed = true),
            KeyEntry("Saved sea conditions", swatch = OfflineTest.SEA_COLOUR_INT, line = true, dashed = true),
            KeyEntry("Saved tides", swatch = OfflineTest.TIDE_COLOUR_INT)
        )
    )

    // All of it -------------------------------------------------------------------------------------

    /** Everything on the chart now, as [sections] takes it. */
    data class State(
        val depthLayers: List<DepthLayer> = emptyList(),
        val shallowMarkMetres: Double = 0.0,
        val zoneMode: ZoneMode = ZoneMode.OFF,
        val names: Boolean = false,
        val ramps: Boolean = false,
        val fishing: Set<String> = emptySet(),
        val navMarks: Boolean = false,
        val detailMap: Boolean = false,
        val marks: Marks = Marks(),
        val sea: Sea? = null,
        val offlineTest: Boolean = false
    )

    /** The key's headings, top of the chart first, leaving out whatever is hidden. */
    fun sections(state: State, depth: (Double) -> String, speedLabels: List<String>): List<KeySection> = buildList {
        add(marks(state.marks, speedLabels))
        add(navMarks(state.navMarks))
        add(fishing(state.fishing))
        add(zones(state.zoneMode, state.names, state.ramps))
        add(state.sea?.let { sea(it) })
        add(detailMap(state.detailMap))
        state.depthLayers.forEach { add(depthLayer(it, depth, state.shallowMarkMetres)) }
        add(offlineTest(state.offlineTest))
    }.filterNotNull()

    const val EMPTY = "Nothing with a key is on the chart. Turn on a depth layer, sea conditions or a layer in Settings > Australia."
}
