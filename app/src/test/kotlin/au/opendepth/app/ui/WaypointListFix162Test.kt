package au.opendepth.app.ui

import au.opendepth.app.model.Waypoint
import org.junit.Assert.assertEquals
import org.junit.Test

class WaypointListFix162Test {

    private fun waypoint(n: Int, name: String = "Mark $n", desc: String? = null) =
        Waypoint(id = "w$n", name = name, lat = -20.0, lng = 149.0, desc = desc)

    @Test
    fun aLongListIsShownAPageAtATime() {
        val total = 3_000
        var shown = nextShownCount(total, 0)
        assertEquals(WaypointPanelBinder.PAGE_SIZE, shown)
        shown = nextShownCount(total, shown)
        assertEquals(2 * WaypointPanelBinder.PAGE_SIZE, shown)
    }

    @Test
    fun theLastPageStopsAtTheEnd() {
        assertEquals(7, nextShownCount(7, 0))
        assertEquals(120, nextShownCount(120, 100))
        assertEquals(120, nextShownCount(120, 120))
        assertEquals(0, nextShownCount(0, 0))
    }

    @Test
    fun aSmallListIsShownWhole() {
        val list = (1..WaypointPanelBinder.PAGE_SIZE).map { waypoint(it) }
        assertEquals(list.size, nextShownCount(waypointMatches(list, "").size, 0))
    }

    @Test
    fun searchMatchesNameOrNotesInAnyCaseInListOrder() {
        val list = listOf(
            waypoint(1, "Reef north"),
            waypoint(2, "Ramp"),
            waypoint(3, "Bommie", desc = "big REEF patch"),
            waypoint(4, "Wreck", desc = null)
        )
        assertEquals(listOf("Reef north", "Bommie"), waypointMatches(list, "reef").map { it.name })
        assertEquals(list, waypointMatches(list, ""))
        assertEquals(emptyList<Waypoint>(), waypointMatches(list, "anchorage"))
    }
}
