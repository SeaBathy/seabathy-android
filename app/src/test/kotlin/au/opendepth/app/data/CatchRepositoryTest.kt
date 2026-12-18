package au.opendepth.app.data

import au.opendepth.app.model.Catch
import au.opendepth.app.model.CatchRecord
import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CatchRepositoryTest {

    private val prefs = CatchPrefs()
    private val repository = CatchRepository(prefs, Gson())

    @Test
    fun `a catch with its record round trips`() {
        val c = Catch(
            id = "c1", takenMillis = 1_765_500_000_000L, lat = -33.85, lng = 151.25, at = Catch.AT_BOAT,
            species = "Snapper", kind = Catch.DEMERSAL, kept = true, notes = "On a soft plastic", photo = "a.jpg",
            record = CatchRecord(seaTempC = 22.1, seaTempFrom = "satellite 2026-12-16", tideM = 1.32, tideTrend = "rising", chartDepthM = -14.0),
            conditions = listOf("Tide 1.3 m, rising"), created = 5L, updated = 6L
        )
        repository.save(listOf(c))
        assertEquals(listOf(c), repository.load())
        assertTrue(prefs.values.containsKey(CatchRepository.KEY))
    }

    @Test
    fun `nothing saved is an empty log`() {
        assertEquals(emptyList<Catch>(), repository.load())
    }

    @Test
    fun `missing fields get their defaults and bad catches are dropped`() {
        prefs.values[CatchRepository.KEY] = """[
            {"id":"a","takenMillis":5,"lat":-28.0,"lng":153.43},
            {"takenMillis":5,"lat":-28.0,"lng":153.43},
            {"id":"b","takenMillis":5,"lat":95.0,"lng":153.43},
            null,
            {"id":"c","takenMillis":5,"lat":-31.95,"lng":115.86,"at":"moon","kind":"reef","conditions":["x",null]}
        ]"""
        val list = repository.load()
        assertEquals(listOf("a", "c"), list.map { it.id })
        val a = list[0]
        assertEquals("", a.species)
        assertEquals(Catch.AT_CROSSHAIR, a.at)
        assertNull(a.kept)
        assertNull(a.record)
        assertEquals(emptyList<String>(), a.conditions)
        assertEquals("Catch", a.title)
        assertNull(list[1].kind)
        assertEquals(listOf("x"), list[1].conditions)
    }

    @Test
    fun `only a plain photo name is kept`() {
        prefs.values[CatchRepository.KEY] = """[
            {"id":"a","takenMillis":5,"lat":-28.0,"lng":153.43,"photo":"../../shared_prefs/od.xml"},
            {"id":"b","takenMillis":5,"lat":-28.0,"lng":153.43,"photo":"sub/p.jpg"},
            {"id":"c","takenMillis":5,"lat":-28.0,"lng":153.43,"photo":"p.jpg"}
        ]"""
        assertEquals(listOf(null, null, "p.jpg"), repository.load().map { it.photo })
    }

    @Test
    fun `an unreadable log is kept aside, not lost`() {
        prefs.values[CatchRepository.KEY] = "{not a list"
        assertEquals(emptyList<Catch>(), repository.load())
        assertEquals("{not a list", prefs.values["${CatchRepository.KEY}_unreadable"])
    }
}
