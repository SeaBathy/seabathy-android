package au.opendepth.app.ui

import au.opendepth.app.conditions.ColourChoice
import au.opendepth.app.conditions.ConditionsFeature
import au.opendepth.app.conditions.TimeMarksView
import au.opendepth.app.geotiff.DepthPalette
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MapKeyTest {

    private val metres: (Double) -> String = { "${it.toInt()} m" }
    private val speeds = listOf("Under 2 kn", "2–6 kn", "6–12 kn", "12–20 kn", "20 kn or more")

    @Test
    fun `hex reads a colour as opaque ARGB`() {
        assertEquals(0xFF22C55E.toInt(), MapKey.hex("#22C55E"))
        assertEquals(0xFF0B1622.toInt(), MapKey.hex("0B1622"))
    }

    @Test
    fun `nothing on the chart gives an empty key`() {
        assertTrue(MapKey.sections(MapKey.State(), metres, speeds).isEmpty())
    }

    @Test
    fun `zone swatches are the colours the zones are painted with`() {
        assertNull(MapKey.zones(ZoneMode.OFF, names = false, ramps = false))
        val noTake = MapKey.zones(ZoneMode.NO_TAKE, names = false, ramps = false)!!.entries
        assertEquals(listOf(MapKey.hex(MarineZonesController.NT_COLOUR)), noTake.mapNotNull { it.swatch })
        val all = MapKey.zones(ZoneMode.ALL, names = false, ramps = false)!!.entries.mapNotNull { it.swatch }
        assertEquals(
            listOf(MarineZonesController.NT_COLOUR, MarineZonesController.LIM_COLOUR, MarineZonesController.GEN_COLOUR).map(MapKey::hex),
            all
        )
        // Names alone still have a line.
        assertEquals(1, MapKey.zones(ZoneMode.OFF, names = true, ramps = false)!!.entries.size)
    }

    @Test
    fun `fishing swatches are the layers' own colours, and hidden layers are absent`() {
        assertNull(MapKey.fishing(emptySet()))
        val wrecks = MapKey.fishing(setOf(LayerExplainers.WRECKS))!!.entries
        assertEquals(1, wrecks.size)
        assertEquals(MapKey.hex(FishingLayersController.WRECK_COLOUR), wrecks.single().swatch)
        val closures = MapKey.fishing(setOf(LayerExplainers.CLOSURES))!!.entries.mapNotNull { it.swatch }
        assertEquals(
            listOf(FishingLayersController.CLOSED_COLOUR, FishingLayersController.LIMITS_COLOUR,
                FishingLayersController.ANCHOR_COLOUR, FishingLayersController.HABITAT_COLOUR).map(MapKey::hex),
            closures
        )
        val samples = MapKey.fishing(setOf(LayerExplainers.SEABED_SAMPLES))!!.entries.mapNotNull { it.swatch }
        assertEquals(SeabedSampleTiles.Kind.entries.map { MapKey.hex(it.colour) } + MapKey.hex(SeabedSampleTiles.OTHER_COLOUR), samples)
        // Every fishing layer gives at least one line.
        for (id in LayerExplainers.FISHING_IDS) assertTrue(id, MapKey.fishing(setOf(id))!!.entries.isNotEmpty())
        val reefs = MapKey.fishing(setOf(LayerExplainers.REEFS, LayerExplainers.NSW_REEFS, LayerExplainers.SHARK_GEAR))!!.entries.mapNotNull { it.swatch }
        assertEquals(listOf(FishingLayersController.REEF_COLOUR, FishingLayersController.SHARK_COLOUR, FishingLayersController.NSW_REEF_COLOUR).map(MapKey::hex), reefs)
    }

    @Test
    fun `depth gradient runs from the palette's shallow end to its deep end`() {
        val ramp = DepthRampSettings(paletteId = "rainbow")
        val g = MapKey.depthGradient(ramp)
        val palette = DepthPalette.byId("rainbow")
        assertEquals(palette.colorAt(0.0), g.first())
        assertEquals(palette.colorAt(1.0), g.last())
        val inverted = MapKey.depthGradient(ramp.copy(invert = true))
        assertEquals(palette.colorAt(1.0), inverted.first())
        assertEquals(palette.colorAt(0.0), inverted.last())
        val slope = MapKey.depthGradient(ramp.copy(colourBySlope = true, invert = true))
        assertEquals(DepthPalette.SLOPE.colorAt(0.0), slope.first())
        assertEquals(DepthPalette.SLOPE.colorAt(1.0), slope.last())
    }

    @Test
    fun `a depth layer's key has its range in the user's unit, stripes and contours only when on`() {
        val layer = MapKey.DepthLayer("Gold Coast", DepthRampSettings(shallowMetres = -2.0, deepMetres = -40.0), contours = false)
        val plain = MapKey.depthLayer(layer, metres, shallowMarkMetres = 0.0)
        assertEquals("Gold Coast", plain.title)
        assertEquals(1, plain.entries.size)
        assertTrue(plain.entries.single().note.startsWith("2 m to 40 m"))

        val full = MapKey.depthLayer(layer.copy(contours = true), metres, shallowMarkMetres = 3.0).entries
        assertEquals(3, full.size)
        assertEquals(ShallowWater.RED, full[1].swatch)
        assertTrue(full[1].note.contains("3 m"))
        assertEquals(MapKey.hex(DepthContourLayers.LINE_COLOUR), full[2].swatch)
        assertTrue(full[2].line)
    }

    @Test
    fun `detail map tiers are the detail map's colours`() {
        assertNull(MapKey.detailMap(false))
        val tiers = MapKey.detailMap(true)!!.entries
        assertEquals(DetailMap.TIER_COLOURS.map(MapKey::hex), tiers.map { it.swatch })
    }

    @Test
    fun `marks use the route, track, speed band and cluster colours`() {
        assertNull(MapKey.marks(MapKey.Marks(), speeds))
        val m = MapKey.marks(MapKey.Marks(waypoints = true, clusters = true, route = true, navigating = true, track = true, catches = true), speeds)!!.entries
        assertTrue(m.any { it.swatch == MapKey.hex(WaypointOverlayController.CLUSTER_FILL) })
        assertTrue(m.any { it.swatch == MapKey.hex(BaseMapLayers.ACCENT) && it.dashed })
        assertTrue(m.any { it.swatch == MapKey.hex(BaseMapLayers.NAV) })
        assertTrue(m.any { it.swatch == MapKey.hex(BaseMapLayers.TRACK) })
        val bySpeed = MapKey.marks(MapKey.Marks(track = true, trackBySpeed = true), speeds)!!.entries
        assertEquals(TrackSpeedLines.COLOURS.map(MapKey::hex), bySpeed.map { it.swatch })
        assertEquals("Track: Under 2 kn", bySpeed.first().label)
        // Clusters only with waypoints shown.
        assertNull(MapKey.marks(MapKey.Marks(clusters = true), speeds))
    }

    @Test
    fun `line kinds are read from the sea conditions' lines`() {
        val json = """{"type":"FeatureCollection","features":[{"type":"Feature","properties":{"kind":"temp","label":"22°"}},""" +
            """{"type":"Feature","properties":{"kind":"front1","label":""}},{"type":"Feature","properties":{"kind":"path_warm","label":""}}]}"""
        assertEquals(setOf("temp", "front1", "path_warm"), MapKey.kindsIn(json))
        assertTrue(MapKey.kindsIn(null).isEmpty())
    }

    @Test
    fun `sea key uses the colours its lines are painted with`() {
        val sea = MapKey.Sea(
            ColourChoice.SEA_TEMP_SATELLITE, gradient = listOf(1, 2, 3), low = "18°", high = "24°",
            lineKinds = setOf("temp", "chl1", "cold", "path_cold"), timeBar = true
        )
        val e = MapKey.sea(sea)!!.entries
        assertEquals(listOf(1, 2, 3), e.first().gradient)
        assertEquals("18° to 24°", e.first().note)
        assertTrue(e.any { it.swatch == ConditionsFeature.TEMP_LINE_COLOUR })
        assertTrue(e.any { it.swatch == ConditionsFeature.FRONT_COLOUR && it.dashed })
        assertTrue(e.any { it.swatch == ConditionsFeature.COLD_EDDY_COLOUR })
        assertTrue(e.any { it.swatch == ConditionsFeature.COLD_PATH_COLOUR })
        assertTrue(e.any { it.swatch == TimeMarksView.PAST })
        // Lines not on the map are not in the key.
        assertFalse(e.any { it.swatch == ConditionsFeature.WARM_EDDY_COLOUR })
        assertFalse(e.any { it.swatch == ConditionsFeature.FRONT_COLOUR && !it.dashed })
        // No colours and no lines: no section.
        assertNull(MapKey.sea(MapKey.Sea(ColourChoice.NONE, gradient = null)))
    }

    @Test
    fun `eddies over other maps are keyed in the light colour they are drawn in`() {
        // Over sea temperature: light outlines, the middles still "warm" and "cold", light paths.
        val kinds = setOf("warm", "cold", "warm_light", "cold_light", "path_warm_light", "path_cold_light")
        val e = MapKey.sea(MapKey.Sea(ColourChoice.SEA_TEMP_SATELLITE, gradient = null, lineKinds = kinds))!!.entries
        assertEquals(ConditionsFeature.LIGHT_EDDY_COLOUR, e.first { it.label.startsWith("Warm eddy (") }.swatch)
        assertEquals(ConditionsFeature.LIGHT_EDDY_COLOUR, e.first { it.label.startsWith("Cold eddy (") }.swatch)
        assertEquals(ConditionsFeature.LIGHT_EDDY_COLOUR, e.single { it.label.contains("path") }.swatch)
        assertFalse(e.any { it.swatch == ConditionsFeature.WARM_EDDY_COLOUR || it.swatch == ConditionsFeature.WARM_PATH_COLOUR })
        // On the sea level map: red and blue.
        val onLevel = MapKey.sea(MapKey.Sea(ColourChoice.SEA_LEVEL, gradient = null, lineKinds = setOf("warm", "path_warm")))!!.entries
        assertEquals(ConditionsFeature.WARM_EDDY_COLOUR, onLevel.first { it.label.startsWith("Warm eddy (") }.swatch)
        assertTrue(onLevel.any { it.swatch == ConditionsFeature.WARM_PATH_COLOUR })
    }

    @Test
    fun `currents meet lines use their own colour`() {
        val kinds = au.opendepth.app.conditions.ContourKinds.MEET.toSet()
        val e = MapKey.sea(MapKey.Sea(ColourChoice.CURRENT, gradient = null, lineKinds = kinds))!!.entries
        assertEquals(ConditionsFeature.MEET_COLOUR, e.single().swatch)
    }

    @Test
    fun `only what is on appears, top of the chart first`() {
        val state = MapKey.State(
            depthLayers = listOf(MapKey.DepthLayer("Sydney", DepthRampSettings(), contours = false)),
            zoneMode = ZoneMode.NO_TAKE,
            navMarks = true,
            offlineTest = true
        )
        val titles = MapKey.sections(state, metres, speeds).map { it.title }
        assertEquals(listOf("Buoys and beacons (beta)", "Marine parks", "Sydney", "Offline test"), titles)
        val offline = MapKey.offlineTest(true)!!.entries.map { it.swatch }
        assertEquals(listOf(OfflineTest.MAP_COLOUR_INT, OfflineTest.SEA_COLOUR_INT, OfflineTest.TIDE_COLOUR_INT), offline)
    }

    @Test
    fun `nav mark icons are ones the chart draws`() {
        val keys = au.opendepth.app.map.NavMarkIcons.KEYS
        for ((icon, _) in MapKey.NAV_MARK_ICONS) assertTrue(icon, icon in keys)
        assertNull(MapKey.navMarks(false))
    }
}
