package au.opendepth.app.map

import au.opendepth.app.model.Waypoint
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Test

class WaypointGeoJsonTest {

    private fun features(json: String) = JsonParser.parseString(json).asJsonObject.getAsJsonArray("features").map { it.asJsonObject }

    @Test
    fun eachWaypointHasItsIdColourSymbolAndName() {
        val json = WaypointGeoJson.build(
            listOf(Waypoint(id = "w1", name = "Reef", lat = -27.95, lng = 153.45, color = "#3B82F6", icon = "fish")),
            hidden = emptySet()
        )
        val feature = features(json).single()
        val properties = feature.getAsJsonObject("properties")
        assertEquals("w1", properties.get("id").asString)
        assertEquals("#3B82F6", properties.get("color").asString)
        assertEquals("fish", properties.get("icon").asString)
        assertEquals("Reef", properties.get("name").asString)
        val coordinates = feature.getAsJsonObject("geometry").getAsJsonArray("coordinates")
        assertEquals(153.45, coordinates[0].asDouble, 0.0)
        assertEquals(-27.95, coordinates[1].asDouble, 0.0)
    }

    @Test
    fun namesAndOtherTextAreEscaped() {
        val json = WaypointGeoJson.build(
            listOf(Waypoint(id = "a\"b", name = "The \"Pin\"\\ 2\nnorth", lat = -33.85, lng = 151.3, color = "#EF4444\"")),
            hidden = emptySet()
        )
        val properties = features(json).single().getAsJsonObject("properties")
        assertEquals("The \"Pin\"\\ 2\nnorth", properties.get("name").asString)
        assertEquals("a\"b", properties.get("id").asString)
    }

    @Test
    fun anUnknownSymbolIsDrawnAsTheDefault() {
        val json = WaypointGeoJson.build(listOf(Waypoint(id = "a", name = "A", lat = -20.3, lng = 148.9, icon = "unicorn")), emptySet())
        assertEquals("marker", features(json).single().getAsJsonObject("properties").get("icon").asString)
    }

    @Test
    fun hiddenGroupsAreLeftOut() {
        val list = listOf(
            Waypoint(id = "a", name = "A", lat = -27.95, lng = 153.45, group = "Reef"),
            Waypoint(id = "b", name = "B", lat = -27.96, lng = 153.45, group = null),
            Waypoint(id = "c", name = "C", lat = -27.97, lng = 153.45, group = "ramp"),
            Waypoint(id = "d", name = "D", lat = -27.98, lng = 153.45, group = " reef")
        )
        val shown = features(WaypointGeoJson.build(list, setOf("REEF"))).map { it.getAsJsonObject("properties").get("id").asString }
        assertEquals(listOf("b", "c"), shown)
        assertEquals(4, features(WaypointGeoJson.build(list, emptySet())).size)
        assertEquals(0, features(WaypointGeoJson.build(emptyList(), emptySet())).size)
    }

    @Test
    fun aTappedCircleZoomsInWhereItSplitsButNotPast13() {
        assertEquals(10.0, WaypointGeoJson.clusterTapZoom(expansionZoom = 10, currentZoom = 8.2), 1e-9)
        assertEquals(13.0, WaypointGeoJson.clusterTapZoom(expansionZoom = 16, currentZoom = 9.0), 1e-9)
        // Never zooms out, and always a little closer.
        assertEquals(10.5, WaypointGeoJson.clusterTapZoom(expansionZoom = 9, currentZoom = 9.5), 1e-9)
        assertEquals(13.0, WaypointGeoJson.clusterTapZoom(expansionZoom = 12, currentZoom = 12.5), 1e-9)
    }
}
