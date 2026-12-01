package au.opendepth.app.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedBasemapsTest {

    private val a = SavedBasemap("Fishing chart", "https://tiles.example.com/a/{z}/{x}/{y}.png", "© Example")
    private val b = SavedBasemap("Reef pictures", "https://www.example.org/b/{z}/{y}/{x}", "")

    @Test
    fun `a list survives being stored and read back`() {
        val list = listOf(a, b)
        assertEquals(list, SavedBasemaps.parse(SavedBasemaps.toJson(list)))
    }

    @Test
    fun `nothing stored, or something broken, reads as an empty list`() {
        assertTrue(SavedBasemaps.parse(null).isEmpty())
        assertTrue(SavedBasemaps.parse("").isEmpty())
        assertTrue(SavedBasemaps.parse("not json").isEmpty())
        assertTrue(SavedBasemaps.parse("{\"name\":\"x\"}").isEmpty())
        assertEquals(listOf(a), SavedBasemaps.parse("[42, {\"name\":\"y\"}, " + SavedBasemaps.toJson(listOf(a)).removePrefix("[")))
    }

    @Test
    fun `a new link goes first, and the same link again replaces its name and credit`() {
        val list = SavedBasemaps.upsert(listOf(a), b)
        assertEquals(listOf(b, a), list)
        val renamed = SavedBasemaps.upsert(list, a.copy(name = "Renamed", attribution = "© New"))
        assertEquals(listOf("Renamed", "Reef pictures"), renamed.map { it.name })
        assertEquals("© New", renamed.first().attribution)
        assertEquals(2, renamed.size)
    }

    @Test
    fun `a link with no name is named after its server`() {
        assertEquals("example.org", SavedBasemaps.upsert(emptyList(), b.copy(name = "  ")).single().name)
        assertEquals("tiles.example.com", SavedBasemaps.defaultName(a.url))
    }

    @Test
    fun `unusable links and repeats are dropped`() {
        val cleaned = SavedBasemaps.clean(
            listOf(a, a.copy(name = "Again"), SavedBasemap("No tokens", "https://example.com/map.png", ""), SavedBasemap("Blank", " ", ""))
        )
        assertEquals(listOf(a), cleaned)
    }

    @Test
    fun `deleting takes out only that link`() {
        assertEquals(listOf(b), SavedBasemaps.remove(listOf(a, b), a.url))
        assertEquals(listOf(a, b), SavedBasemaps.remove(listOf(a, b), "https://other/{z}/{x}/{y}"))
    }
}
