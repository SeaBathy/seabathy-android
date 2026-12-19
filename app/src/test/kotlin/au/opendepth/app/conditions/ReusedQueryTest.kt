package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Test

class ReusedQueryTest {
    private var now = 1_000L
    private var asked = 0
    private val q = ReusedQuery<Int?>(2_000L) { now }
    private fun ask(): Int? = ++asked

    @Test
    fun `steps of the time bar reuse the marks the map gave`() {
        assertEquals(1, q.get(::ask))
        repeat(10) {
            now += 150L
            assertEquals(1, q.get(::ask))
        }
        assertEquals(1, asked)
    }

    @Test
    fun `a moved camera or changed marks ask the map again`() {
        q.get(::ask)
        q.forget()
        assertEquals(2, q.get(::ask))
        assertEquals(2, q.get(::ask))
    }

    @Test
    fun `an answer is kept no longer than its time, for layers drawn late`() {
        q.get(::ask)
        now += 2_001L
        assertEquals(2, q.get(::ask))
    }

    @Test
    fun `a fresh look replaces what's kept, and none is kept too`() {
        val none = ReusedQuery<Int?>(2_000L) { now }
        assertEquals(null, none.fresh { asked++; null })
        assertEquals(null, none.get(::ask))
        assertEquals(1, asked)
        assertEquals(5, q.fresh { 5 })
        assertEquals(5, q.get(::ask))
    }
}
