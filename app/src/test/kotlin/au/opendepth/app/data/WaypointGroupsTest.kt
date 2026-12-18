package au.opendepth.app.data

import au.opendepth.app.model.Waypoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WaypointGroupsTest {

    private fun waypoint(id: String, group: String? = null, updated: Long? = null) =
        Waypoint(id = id, name = "Mark $id", lat = -27.95, lng = 153.45, group = group, updated = updated)

    @Test
    fun groupsAreDistinctWhateverTheCaseOrSpacesWithCountsInNameOrder() {
        val list = listOf(
            waypoint("a", "Reef"),
            waypoint("b", " reef "),
            waypoint("c", "Ramp  2"),
            waypoint("d", null),
            waypoint("e", "   "),
            waypoint("f", "Ramp 10"),
            waypoint("g", "ramp 2")
        )
        assertEquals(
            listOf(WaypointGroups.Group("Ramp 2", 2), WaypointGroups.Group("Ramp 10", 1), WaypointGroups.Group("Reef", 2)),
            WaypointGroups.groupsOf(list)
        )
        assertEquals(2, WaypointGroups.ungroupedCount(list))
    }

    @Test
    fun cleanAndKey() {
        assertEquals("Ramp 2", WaypointGroups.clean("  Ramp \t 2 "))
        assertNull(WaypointGroups.clean("  "))
        assertNull(WaypointGroups.clean(null))
        assertEquals("ramp 2", WaypointGroups.key("Ramp  2"))
    }

    @Test
    fun canonicalUsesTheSpellingInUse() {
        val list = listOf(waypoint("a", "Reef"))
        assertEquals("Reef", WaypointGroups.canonical(list, " reef"))
        assertEquals("Wrecks", WaypointGroups.canonical(list, " Wrecks "))
        assertNull(WaypointGroups.canonical(list, " "))
    }

    @Test
    fun renameTouchesOnlyTheGroupsMembersAndStampsThem() {
        val list = listOf(waypoint("a", "Reef", 1L), waypoint("b", "reef", 1L), waypoint("c", "Ramp", 1L), waypoint("d", null, 1L))
        assertEquals(2, WaypointGroups.renameGroup(list, "REEF", " Outer reef ", now = 99L))
        assertEquals(listOf("Outer reef", "Outer reef", "Ramp", null), list.map { it.group })
        assertEquals(listOf(99L, 99L, 1L, 1L), list.map { it.updated })
    }

    @Test
    fun renamingIntoAGroupInUseTakesItsSpelling() {
        val list = listOf(waypoint("a", "Reef"), waypoint("b", "Ramps"))
        WaypointGroups.renameGroup(list, "Reef", "RAMPS", now = 5L)
        assertEquals(listOf("Ramps", "Ramps"), list.map { it.group })
        assertEquals(listOf(WaypointGroups.Group("Ramps", 2)), WaypointGroups.groupsOf(list))
    }

    @Test
    fun renamingOnlyTheCaseChangesEveryMember() {
        val list = listOf(waypoint("a", "reef", 1L), waypoint("b", "Reef", 1L))
        assertEquals(1, WaypointGroups.renameGroup(list, "reef", "Reef", now = 7L))
        assertEquals(listOf("Reef", "Reef"), list.map { it.group })
        assertEquals(listOf(7L, 1L), list.map { it.updated })
    }

    @Test
    fun clearingKeepsTheWaypoints() {
        val list = listOf(waypoint("a", "Reef", 1L), waypoint("b", "Ramp", 1L))
        assertEquals(1, WaypointGroups.clearGroup(list, "reef", now = 3L))
        assertEquals(2, list.size)
        assertEquals(listOf(null, "Ramp"), list.map { it.group })
        assertEquals(listOf(3L, 1L), list.map { it.updated })
        assertEquals(0, WaypointGroups.clearGroup(list, "  ", now = 4L))
    }

    @Test
    fun visibleLeavesOutHiddenGroupsButNeverUngroupedWaypoints() {
        val list = listOf(waypoint("a", "Reef"), waypoint("b", null), waypoint("c", "Ramp"), waypoint("d", " REEF"))
        assertEquals(listOf("b", "c"), WaypointGroups.visible(list, setOf("reef")).map { it.id })
        assertSame(list, WaypointGroups.visible(list, emptySet()))
        assertEquals(listOf("a", "b", "c", "d"), WaypointGroups.visible(list, setOf("Wrecks")).map { it.id })
        assertTrue(WaypointGroups.isHidden(" Reef", setOf("REEF")))
        assertFalse(WaypointGroups.isHidden(null, setOf("REEF")))
    }

    @Test
    fun hiddenSetFollowsRenamesAndRemovals() {
        val hidden = setOf("Reef", "Ramp")
        assertEquals(setOf("Ramp", "Outer reef"), WaypointGroups.renamedIn(hidden, "reef", "Outer reef"))
        assertSame(hidden, WaypointGroups.renamedIn(hidden, "Wrecks", "Old wrecks"))
        assertEquals(setOf("Ramp"), WaypointGroups.without(hidden, " REEF "))
    }

    @Test
    fun hiddenGroupsWithNoWaypointsLeftAreForgotten() {
        val groups = WaypointGroups.groupsOf(listOf(waypoint("a", "reef")))
        assertEquals(setOf("Reef"), WaypointGroups.inUse(setOf("Reef", "Old wrecks"), groups))
        assertEquals(emptySet<String>(), WaypointGroups.inUse(setOf("Reef"), emptyList()))
    }

    @Test
    fun filters() {
        val reef = waypoint("a", "Reef")
        val none = waypoint("b", " ")
        assertTrue(WaypointGroups.Filter.All.matches(reef))
        assertTrue(WaypointGroups.Filter.NoGroup.matches(none))
        assertFalse(WaypointGroups.Filter.NoGroup.matches(reef))
        assertTrue(WaypointGroups.Filter.Named("reef").matches(reef))
        assertFalse(WaypointGroups.Filter.Named("Ramp").matches(reef))
    }
}
