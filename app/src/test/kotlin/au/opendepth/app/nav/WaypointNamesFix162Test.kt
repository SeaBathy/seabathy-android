package au.opendepth.app.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** Imported waypoints get the same names as before, without reading the whole list for every name tried. */
class WaypointNamesFix162Test {

    /** How names were given before: one by one, every name tried checked against the whole list. */
    private fun oneByOne(existing: List<String>, imported: List<String?>): List<String> {
        val names = existing.toMutableList()
        fun taken(name: String) = names.any { it.equals(name, ignoreCase = true) }
        return imported.map { wanted ->
            val base = wanted?.takeIf { it.isNotBlank() } ?: run {
                var index = 1
                while (taken("WPT $index")) index++
                "WPT $index"
            }
            val name = if (!taken(base)) base else generateSequence(2) { it + 1 }.map { "$base ($it)" }.first { !taken(it) }
            names += name
            name
        }
    }

    private fun byNames(existing: List<String>, imported: List<String?>): List<String> {
        val names = WaypointNames(existing)
        return imported.map { wanted -> names.unique(wanted?.takeIf { it.isNotBlank() } ?: names.nextDefaultName()) }
    }

    @Test
    fun `names come out as they did one by one`() {
        val existing = listOf("Mark", "mark (2)", "WPT 1", "WPT 3", "Reef (3)")
        val imported = listOf(
            "Mark", null, "MARK", " ", "WPT 2", null, "Reef", "reef", "REEF", "Mark (4)", "Mark", null, "WPT 6", null, null, "Ärm", "ärm"
        )
        assertEquals(oneByOne(existing, imported), byNames(existing, imported))
    }

    @Test
    fun `thousands of marks with one name or none are named at once`() {
        val imported = List(5_000) { "Mark" } + List(5_000) { null }
        val names = byNames(listOf("Mark"), imported)
        assertEquals("Mark (2)", names.first())
        assertEquals("Mark (5001)", names[4_999])
        assertEquals("WPT 1", names[5_000])
        assertEquals("WPT 5000", names.last())
        assertEquals(names.size, names.map { WaypointNames.key(it) }.toSet().size)
    }

    @Test
    fun `names equal ignoring case have the same key`() {
        assertEquals(WaypointNames.key("Ärm Reef"), WaypointNames.key("äRM reef"))
        assertNotEquals(WaypointNames.key("Reef 1"), WaypointNames.key("Reef 2"))
    }
}
