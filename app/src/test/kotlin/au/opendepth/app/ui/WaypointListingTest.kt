package au.opendepth.app.ui

import au.opendepth.app.data.WaypointGroups
import au.opendepth.app.model.Waypoint
import au.opendepth.app.nav.BearingReference
import au.opendepth.app.nav.DistanceUnit
import au.opendepth.app.nav.NavFormat
import au.opendepth.app.nav.NavUnits
import au.opendepth.app.util.NaturalOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaypointListingTest {

    private fun waypoint(
        id: String,
        name: String = "Mark $id",
        lat: Double = -27.95,
        lng: Double = 153.45,
        group: String? = null,
        created: Long? = null,
        desc: String? = null
    ) = Waypoint(id = id, name = name, lat = lat, lng = lng, desc = desc, group = group, created = created)

    private fun ids(rows: List<ListedWaypoint>) = rows.map { it.waypoint.id }

    @Test
    fun orderAddedIsTheDefaultAndUnchanged() {
        val list = listOf(waypoint("a"), waypoint("b"), waypoint("c"))
        assertEquals(WaypointSort.ADDED, WaypointSort.byId(null))
        assertEquals(WaypointSort.ADDED, WaypointSort.byId("something else"))
        assertEquals(WaypointSort.NEAREST, WaypointSort.byId("nearest"))
        assertEquals(listOf("a", "b", "c"), ids(waypointListing(list, "", WaypointGroups.Filter.All, WaypointSort.ADDED, null)))
    }

    @Test
    fun nearestOrdersByDistanceWithBearings() {
        // Off Sydney: one 1 nm north, one 2 nm east, one 0.5 nm south.
        val from = -33.85 to 151.3
        val list = listOf(
            waypoint("north", lat = -33.85 + 1.0 / 60, lng = 151.3),
            waypoint("east", lat = -33.85, lng = 151.3 + 2.0 / 60 / Math.cos(Math.toRadians(33.85))),
            waypoint("south", lat = -33.85 - 0.5 / 60, lng = 151.3)
        )
        val rows = waypointListing(list, "", WaypointGroups.Filter.All, WaypointSort.NEAREST, from)
        assertEquals(listOf("south", "north", "east"), ids(rows))
        assertEquals(926.0, rows[0].distanceM!!, 5.0)
        assertEquals(180.0, rows[0].bearingTrue!!, 0.5)
        assertEquals(1852.0, rows[1].distanceM!!, 10.0)
        assertEquals(0.0, rows[1].bearingTrue!!.let { if (it > 180) it - 360 else it }, 0.5)
        assertEquals(3704.0, rows[2].distanceM!!, 20.0)
        assertEquals(90.0, rows[2].bearingTrue!!, 0.5)
    }

    @Test
    fun nearestAcrossTheDateLine() {
        val from = -21.1 to 179.95
        val list = listOf(
            waypoint("far west", lat = -21.1, lng = 179.0),
            waypoint("just east", lat = -21.1, lng = -179.95)
        )
        val rows = waypointListing(list, "", WaypointGroups.Filter.All, WaypointSort.NEAREST, from)
        assertEquals(listOf("just east", "far west"), ids(rows))
        // 0.1° of longitude at 21.1° S is about 10.4 km, eastwards.
        assertEquals(10_380.0, rows[0].distanceM!!, 100.0)
        assertEquals(90.0, rows[0].bearingTrue!!, 0.5)
    }

    @Test
    fun nearestOnTheSameSpotHasNoBearing() {
        val list = listOf(waypoint("here", lat = -20.3, lng = 148.9), waypoint("there", lat = -20.31, lng = 148.9))
        val rows = waypointListing(list, "", WaypointGroups.Filter.All, WaypointSort.NEAREST, -20.3 to 148.9)
        assertEquals("here", rows[0].waypoint.id)
        assertEquals(0.0, rows[0].distanceM!!, 1e-6)
        assertNull(rows[0].bearingTrue)
    }

    @Test
    fun nearestTiesKeepTheOrderAdded() {
        val list = listOf(waypoint("a"), waypoint("b"), waypoint("c"))
        assertEquals(listOf("a", "b", "c"), ids(waypointListing(list, "", WaypointGroups.Filter.All, WaypointSort.NEAREST, -27.9 to 153.4)))
    }

    @Test
    fun nearestWithNowhereToMeasureFromKeepsTheOrderAdded() {
        val list = listOf(waypoint("a", lat = -33.0), waypoint("b", lat = -27.0))
        val rows = waypointListing(list, "", WaypointGroups.Filter.All, WaypointSort.NEAREST, null)
        assertEquals(listOf("a", "b"), ids(rows))
        assertNull(rows[0].distanceM)
    }

    @Test
    fun newestUsesTheTimeMadeThenTheListIndexForOlderWaypoints() {
        val list = listOf(
            waypoint("old1"),
            waypoint("new1", created = 1_000L),
            waypoint("old2"),
            waypoint("new2", created = 3_000L),
            waypoint("same", created = 1_000L)
        )
        assertEquals(
            listOf("new2", "same", "new1", "old2", "old1"),
            ids(waypointListing(list, "", WaypointGroups.Filter.All, WaypointSort.NEWEST, null))
        )
    }

    @Test
    fun nameSortUsesNaturalNumberOrder() {
        val list = listOf(waypoint("10", "WPT 10"), waypoint("2", "WPT 2"), waypoint("b", "bommie"), waypoint("1", "WPT 1"), waypoint("A", "Anchorage"))
        assertEquals(
            listOf("Anchorage", "bommie", "WPT 1", "WPT 2", "WPT 10"),
            waypointListing(list, "", WaypointGroups.Filter.All, WaypointSort.NAME, null).map { it.waypoint.name }
        )
    }

    @Test
    fun naturalOrder() {
        val names = listOf("Reef 007", "reef 7", "Reef 10", "Reef 9", "Reef", "Reef 99999999999999999999", "Reef 100000000000000000000")
        assertEquals(
            listOf("Reef", "Reef 007", "reef 7", "Reef 9", "Reef 10", "Reef 99999999999999999999", "Reef 100000000000000000000"),
            names.sortedWith(NaturalOrder)
        )
        assertTrue(NaturalOrder.compare("WPT 2", "WPT 10") < 0)
        assertTrue(NaturalOrder.compare("a", "B") < 0)
        assertEquals(0, NaturalOrder.compare("same", "same"))
    }

    @Test
    fun searchGroupAndSortCombine() {
        val list = listOf(
            waypoint("1", "Reef 10", group = "Reef", created = 10L),
            waypoint("2", "Reef 2", group = "reef", created = 20L),
            waypoint("3", "Ramp", group = "Ramp", desc = "reef access", created = 30L),
            waypoint("4", "Reef 3", group = null, created = 40L),
            waypoint("5", "Wreck", group = "Reef", created = 50L)
        )
        assertEquals(
            listOf("Reef 2", "Reef 10"),
            waypointListing(list, "reef", WaypointGroups.Filter.Named("REEF"), WaypointSort.NAME, null).map { it.waypoint.name }
        )
        assertEquals(
            listOf("4", "3", "2", "1"),
            ids(waypointListing(list, "reef", WaypointGroups.Filter.All, WaypointSort.NEWEST, null))
        )
        assertEquals(listOf("4"), ids(waypointListing(list, "", WaypointGroups.Filter.NoGroup, WaypointSort.ADDED, null)))
        assertEquals(emptyList<String>(), ids(waypointListing(list, "anchorage", WaypointGroups.Filter.All, WaypointSort.ADDED, null)))
    }

    @Test
    fun aRowSaysHowFarAndWhichWay() {
        val format = NavFormat(NavUnits(distance = DistanceUnit.NAUTICAL_MILES, bearing = BearingReference.MAGNETIC))
        val row = ListedWaypoint(waypoint("a"), distanceM = 1.24 * 1852, bearingTrue = 59.0)
        assertEquals("1.24 nm · 047°M", listedDistance(row, format, variation = 12.0))
        assertEquals("0 m", listedDistance(ListedWaypoint(waypoint("b"), 0.0, null), format, 12.0))
        assertNull(listedDistance(ListedWaypoint(waypoint("c")), format, 12.0))
        val km = NavFormat(NavUnits(distance = DistanceUnit.KILOMETRES, bearing = BearingReference.TRUE))
        assertEquals("2.30 km · 059°T", listedDistance(ListedWaypoint(waypoint("d"), 2_300.0, 59.0), km, 12.0))
    }

    @Test
    fun theListMeasuresFromTheBoatThenThePhoneThenTheChartCentre() {
        var asked = 0
        val phone = { asked++; -27.95 to 153.45 }
        val boat = ListOrigin.choose(-33.85 to 151.3, fixAgeMs = 60_000L, phone = phone, centre = -20.3 to 148.9)
        assertEquals(ListOrigin(-33.85, 151.3, "from the boat"), boat)
        assertEquals(0, asked)
        val stale = ListOrigin.choose(-33.85 to 151.3, fixAgeMs = ListOrigin.FIX_MAX_AGE_MS, phone = phone, centre = -20.3 to 148.9)
        assertEquals(-27.95, stale!!.lat, 0.0)
        assertEquals("from this phone's last known position", stale.label)
        val centre = ListOrigin.choose(null, Long.MAX_VALUE, phone = { null }, centre = -20.3 to 148.9)
        assertEquals("from the chart centre: no GPS fix", centre!!.label)
        assertNull(ListOrigin.choose(null, Long.MAX_VALUE, phone = { null }, centre = null))
    }
}
