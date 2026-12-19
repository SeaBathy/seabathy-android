package au.opendepth.app.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sea-conditions picture sits over the user's layers but under the detail map and the fishing
 * areas (seagrass, the seabed samples), whichever of them goes on the map first.
 */
class SeaPictureOrderTest {

    private val arrows = "conditions-arrows"
    private val contours = "conditions-contours"

    /** A style's layers, bottom first, with MapLibre's insert-above and insert-below. */
    private class Stack(vararg start: String) {
        val layers = start.toMutableList()
        fun has(id: String) = id in layers
        fun above(id: String, anchor: String) = layers.add(layers.indexOf(anchor) + 1, id)
        fun below(id: String, anchor: String) = layers.add(layers.indexOf(anchor), id)
    }

    private fun Stack.conditions() {
        above(arrows, MapLayerIds.OVERLAY_ANCHOR)
        below(contours, arrows)
    }

    private fun Stack.picture() {
        val below = MapLayerIds.seaPictureBelow(::has, listOf(contours, arrows))
        if (below != null) below(MapLayerIds.SEA_PICTURE, below) else above(MapLayerIds.SEA_PICTURE, MapLayerIds.OVERLAY_ANCHOR)
    }

    /** Each run of layers goes just above the one before, the first above [MapLayerIds.areasBase]. */
    private fun Stack.areas(vararg ids: String) {
        var previous = MapLayerIds.areasBase(::has)
        ids.forEach { above(it, previous); previous = it }
    }

    private fun Stack.fishing() = areas(MapLayerIds.FISHING_AREAS_BOTTOM, "fishing-samples", "fishing-closures")
    private fun Stack.detail() = areas(MapLayerIds.DETAIL_MAP_BOTTOM, "detail-map-outlines")

    private val expected = listOf(
        "user-layer", MapLayerIds.OVERLAY_ANCHOR, MapLayerIds.SEA_PICTURE,
        MapLayerIds.DETAIL_MAP_BOTTOM, "detail-map-outlines",
        MapLayerIds.FISHING_AREAS_BOTTOM, "fishing-samples", "fishing-closures",
        contours, arrows, "waypoints"
    )

    @Test
    fun `picture put back on a new style before the areas stays under them`() {
        val stack = Stack("user-layer", MapLayerIds.OVERLAY_ANCHOR, "waypoints")
        stack.conditions()
        stack.picture()
        stack.fishing()
        stack.detail()
        assertEquals(expected, stack.layers)
    }

    @Test
    fun `picture shown after the areas goes under them`() {
        val stack = Stack("user-layer", MapLayerIds.OVERLAY_ANCHOR, "waypoints")
        stack.conditions()
        stack.fishing()
        stack.detail()
        stack.picture()
        assertEquals(expected, stack.layers)
    }

    @Test
    fun `picture with no areas goes under the conditions lines`() {
        val stack = Stack("user-layer", MapLayerIds.OVERLAY_ANCHOR, "waypoints")
        stack.conditions()
        stack.picture()
        assertEquals(listOf("user-layer", MapLayerIds.OVERLAY_ANCHOR, MapLayerIds.SEA_PICTURE, contours, arrows, "waypoints"), stack.layers)
        assertTrue(MapLayerIds.areasBase { false } == MapLayerIds.OVERLAY_ANCHOR)
    }
}
