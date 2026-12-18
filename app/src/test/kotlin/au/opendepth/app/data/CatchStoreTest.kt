package au.opendepth.app.data

import au.opendepth.app.model.Catch
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class CatchStoreTest {

    private val prefs = CatchPrefs()
    private val store = CatchStore(CatchRepository(prefs, Gson()))

    private fun named(id: String, species: String, taken: Long) = Catch(id = id, takenMillis = taken, lat = -27.95, lng = 153.42, species = species)

    @Test
    fun `add saves and loads again`() {
        val c = store.add(-33.86, 151.21, Catch.AT_BOAT, takenMillis = 1_000L, now = 2_000L)
        assertEquals(Catch.AT_BOAT, c.at)
        assertEquals(2_000L, c.created)
        assertEquals(2_000L, c.updated)
        assertSame(c, store.byId(c.id))
        store.save()

        val again = CatchStore(CatchRepository(prefs, Gson())).apply { load() }
        assertEquals(listOf(c), again.all)
    }

    @Test
    fun `ids are unique`() {
        val a = store.add(-33.86, 151.21, Catch.AT_BOAT, 1L)
        val b = store.add(-33.86, 151.21, Catch.AT_BOAT, 1L)
        assertNotEquals(a.id, b.id)
    }

    @Test
    fun `remove and replace by id`() {
        val a = store.add(-33.86, 151.21, Catch.AT_BOAT, 1L)
        val b = store.add(-42.88, 147.33, Catch.AT_CROSSHAIR, 2L)
        store.replace(b.copy(species = "Flathead"))
        assertEquals("Flathead", store.byId(b.id)?.species)
        store.remove(a)
        assertNull(store.byId(a.id))
        assertEquals(1, store.all.size)
    }

    @Test
    fun `the live list follows changes`() {
        val view = store.all
        store.add(-33.86, 151.21, Catch.AT_BOAT, 1L)
        assertEquals(1, view.size)
        store.replaceAll(emptyList())
        assertEquals(0, view.size)
    }

    @Test
    fun `recent species are newest first, once each, at most eight`() {
        store.replaceAll(
            listOf(
                named("1", "snapper", 1),
                named("2", "Flathead", 2),
                named("3", " Snapper ", 3),
                named("4", "", 4),
                named("5", "Tailor", 5)
            ) + (6..15).map { named("$it", "Fish $it", it.toLong()) }
        )
        val recent = store.recentSpecies()
        assertEquals(8, recent.size)
        assertEquals("Fish 15", recent.first())

        val few = CatchStore.recentSpecies(store.all.take(5))
        assertEquals(listOf("Tailor", "Snapper", "Flathead"), few)
    }

    @Test
    fun `species counts and the filtered list`() {
        val list = listOf(named("1", "Snapper", 10), named("2", "flathead", 30), named("3", "snapper", 20))
        assertEquals(listOf("snapper" to 2, "flathead" to 1), CatchStore.speciesCounts(list))
        assertEquals(listOf("2", "3", "1"), CatchStore.listed(list, null).map { it.id })
        assertEquals(listOf("3", "1"), CatchStore.listed(list, "SNAPPER").map { it.id })
    }
}
