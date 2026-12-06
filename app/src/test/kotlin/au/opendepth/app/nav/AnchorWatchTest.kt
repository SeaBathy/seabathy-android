package au.opendepth.app.nav

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnchorWatchTest {

    private val anchor = Anchor(-19.0, 147.0, radiusM = 40.0, setMillis = 0L)

    /** A point [metres] north of the anchor. */
    private fun north(metres: Double) = -19.0 + metres / 111_195.0

    @Test
    fun `swinging inside the circle is fine`() {
        val watch = AnchorWatch(anchor)
        repeat(5) { assertFalse(watch.update(north(35.0), 147.0, 5.0).dragging) }
        assertEquals(35.0, watch.maxDistanceM, 0.5)
    }

    @Test
    fun `one stray fix outside doesn't sound, two in a row do`() {
        val watch = AnchorWatch(anchor)
        assertFalse(watch.update(north(55.0), 147.0, 5.0).dragging)
        assertFalse(watch.update(north(20.0), 147.0, 5.0).dragging)
        assertFalse(watch.update(north(55.0), 147.0, 5.0).dragging)
        val status = watch.update(north(60.0), 147.0, 5.0)
        assertTrue(status.dragging)
        assertEquals(60.0, status.distanceM, 0.5)
        assertEquals(0.0, status.bearingFromAnchor, 1.0)
        // Back inside: the alarm clears.
        assertFalse(watch.update(north(30.0), 147.0, 5.0).dragging)
    }

    @Test
    fun `very rough fixes are reported, not counted`() {
        val watch = AnchorWatch(anchor)
        val first = watch.update(north(90.0), 147.0, 120.0)
        val second = watch.update(north(90.0), 147.0, 120.0)
        assertTrue(second.gpsPoor)
        assertFalse(first.dragging || second.dragging)
        assertEquals(0.0, watch.maxDistanceM, 0.0)
        assertFalse(second.usable)
    }

    @Test
    fun `rough fixes far outside the circle still count`() {
        // 45 m accuracy on a 40 m circle is rough, but 300 m out is outside whatever the error.
        val watch = AnchorWatch(anchor)
        val first = watch.update(north(300.0), 147.0, 45.0)
        assertTrue(first.gpsPoor)
        assertTrue(first.usable)
        assertFalse(first.dragging)
        assertTrue(watch.update(north(300.0), 147.0, 45.0).dragging)
        assertEquals(300.0, watch.maxDistanceM, 1.0)
    }

    @Test
    fun `rough fixes that might still be inside don't count`() {
        // 70 m out with 45 m accuracy: could be 25 m out, inside the circle.
        val watch = AnchorWatch(anchor)
        repeat(3) {
            val status = watch.update(north(70.0), 147.0, 45.0)
            assertTrue(status.gpsPoor)
            assertFalse(status.usable)
            assertFalse(status.dragging)
        }
    }

    @Test
    fun `rough fixes don't reset the count from good ones`() {
        val watch = AnchorWatch(anchor)
        assertFalse(watch.update(north(60.0), 147.0, 5.0).dragging)
        assertFalse(watch.update(north(60.0), 147.0, 120.0).dragging)
        assertTrue(watch.update(north(60.0), 147.0, 5.0).dragging)
    }

    @Test
    fun `dropping the anchor needs a fresh accurate fix`() {
        // 40 m circle: within 20 m.
        assertEquals(20.0, AnchorWatch.dropAccuracyM(40.0), 1e-9)
        // Small circles still work with normal phone GPS, big ones never need worse than 25 m.
        assertEquals(10.0, AnchorWatch.dropAccuracyM(15.0), 1e-9)
        assertEquals(25.0, AnchorWatch.dropAccuracyM(150.0), 1e-9)
        assertTrue(AnchorWatch.usableForAnchor(2_000L, 8f, 40.0))
        assertTrue(AnchorWatch.usableForAnchor(10_000L, 20f, 40.0))
        // Too old (a cached position), too rough (a phone mast), or accuracy unknown.
        assertFalse(AnchorWatch.usableForAnchor(240_000L, 8f, 40.0))
        assertFalse(AnchorWatch.usableForAnchor(1_000L, 120f, 40.0))
        assertFalse(AnchorWatch.usableForAnchor(1_000L, null, 40.0))
        assertFalse(AnchorWatch.usableForAnchor(1_000L, 12f, 15.0))
    }
}
