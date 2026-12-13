package au.opendepth.app.nav

import au.opendepth.app.model.RoutePoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A route's least depth gets the tide only when the whole route is within the tide spot's reach. */
class RouteTideFix162Test {

    private val mackay = RoutePoint(-21.14, 149.19)
    private val nearMackay = RoutePoint(-21.05, 149.25)
    /** About 90 km up the coast: beyond the 50 km reach. */
    private val farUp = RoutePoint(-20.40, 148.90)

    /** Within 50 km of Mackay's tide spot (a crude box will do for the test). */
    private val covers = { lat: Double, _: Double -> lat < -20.8 }

    @Test
    fun `a route within reach gets the tide`() {
        assertEquals(4.5, tideOverRoute(4.5, listOf(mackay, nearMackay), covers)!!, 0.0)
    }

    @Test
    fun `a route that leaves the reach gets none, though it starts within it`() {
        assertNull(tideOverRoute(4.5, listOf(mackay, nearMackay, farUp), covers))
    }

    @Test
    fun `a low tide is still taken off a route that leaves the reach, so it never reads deeper`() {
        assertEquals(-1.5, tideOverRoute(-1.5, listOf(mackay, nearMackay, farUp), covers)!!, 0.0)
    }

    @Test
    fun `no tide or no route, no tide`() {
        assertNull(tideOverRoute(null, listOf(mackay, nearMackay), covers))
        assertNull(tideOverRoute(4.5, emptyList(), covers))
    }
}
