package au.opendepth.app.data

import au.opendepth.app.model.Waypoint
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WaypointJsonMigrationsTest {

    @Test
    fun `a waypoint missing the icon key gets the default injected`() {
        val raw = """[{"id":"a","name":"Reef","lat":1.0,"lng":2.0,"color":"#EF4444"}]"""

        val migrated = WaypointJsonMigrations.addMissingIcon(raw)

        assertTrue(migrated.contains("\"icon\":\"marker\""))
    }

    @Test
    fun `a waypoint that already has an icon is left exactly alone`() {
        val raw = """[{"id":"a","name":"Reef","icon":"wreck"}]"""

        assertEquals(raw, WaypointJsonMigrations.addMissingIcon(raw))
    }

    @Test
    fun `multiple waypoints are each patched independently`() {
        val raw = """[
            {"id":"a","name":"One"},
            {"id":"b","name":"Two","icon":"fish"}
        ]"""

        val migrated = WaypointJsonMigrations.addMissingIcon(raw)

        assertTrue(migrated.contains("\"icon\":\"marker\""))
        assertTrue(migrated.contains("\"icon\":\"fish\""))
    }

    @Test
    fun `malformed JSON is returned unchanged rather than thrown`() {
        val raw = "not json"
        assertEquals(raw, WaypointJsonMigrations.addMissingIcon(raw))
    }

    @Test
    fun `an empty list is left alone`() {
        assertEquals("[]", WaypointJsonMigrations.addMissingIcon("[]"))
    }

    private val gson = Gson()
    private val listType = object : TypeToken<List<Waypoint>>() {}.type

    private fun read(raw: String): List<Waypoint> =
        gson.fromJson(WaypointJsonMigrations.addMissingIcon(raw), listType)

    @Test
    fun `waypoints saved before groups load with no group and no times`() {
        val raw = """[{"id":"a","name":"Reef","lat":-27.95,"lng":153.45,"color":"#EF4444","icon":"fish"}]"""

        val waypoint = read(raw).single()

        assertNull(waypoint.group)
        assertNull(waypoint.created)
        assertNull(waypoint.updated)
        assertEquals("fish", waypoint.icon)
    }

    @Test
    fun `the group and times survive a save and load`() {
        val saved = listOf(
            Waypoint(id = "a", name = "Reef", lat = -33.85, lng = 151.3, group = "Outer reef", created = 1_700_000_000_000L, updated = 1_700_000_500_000L),
            Waypoint(id = "b", name = "Ramp", lat = -33.86, lng = 151.29)
        )

        val loaded = read(gson.toJson(saved))

        assertEquals(saved, loaded)
        assertEquals("Outer reef", loaded[0].group)
        assertEquals(1_700_000_000_000L, loaded[0].created)
        assertEquals(1_700_000_500_000L, loaded[0].updated)
        assertNull(loaded[1].group)
    }
}
