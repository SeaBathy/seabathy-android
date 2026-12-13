package au.opendepth.app.tides

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A tide download that keeps failing (no tides near an inland spot, no connection) used to be
 * tried again every 5 minutes all day; now it waits longer after each failure in a row.
 */
class TideRetryFix162Test {

    private val minute = 60_000L

    // Off Mackay.
    private val lat = -21.10
    private val lng = 149.25

    @Test
    fun `a download that keeps failing waits longer each time`() {
        val retry = TideRetry()
        var now = 1_800_000_000_000L
        assertTrue(retry.due(now, lat, lng))
        for (wait in listOf(5L, 30L, 120L, 360L)) {
            retry.failed(now, lat, lng)
            assertFalse("after $wait minutes", retry.due(now + (wait - 1) * minute, lat, lng))
            assertTrue("after $wait minutes", retry.due(now + wait * minute, lat, lng))
            now += wait * minute
        }
        // Six hours is the longest wait.
        retry.failed(now, lat, lng)
        assertFalse(retry.due(now + 359 * minute, lat, lng))
        assertTrue(retry.due(now + 360 * minute, lat, lng))
    }

    @Test
    fun `moving on or a success tries again at once`() {
        val retry = TideRetry()
        val now = 1_800_000_000_000L
        retry.failed(now, lat, lng)
        retry.failed(now, lat, lng)
        assertFalse(retry.due(now + minute, lat, lng))
        // About 11 km on is the same spot; about 22 km is somewhere else.
        assertFalse(retry.due(now + minute, lat + 0.1, lng))
        assertTrue(retry.due(now + minute, lat + 0.2, lng))
        // Failing there waits from 5 minutes again.
        retry.failed(now, lat + 0.2, lng)
        assertFalse(retry.due(now + 4 * minute, lat + 0.2, lng))
        assertTrue(retry.due(now + 5 * minute, lat + 0.2, lng))
        retry.reset()
        assertTrue(retry.due(now, lat + 0.2, lng))
    }

    @Test
    fun `a clock set back doesn't stop downloads for hours`() {
        val retry = TideRetry()
        val now = 1_800_000_000_000L
        retry.failed(now, lat, lng)
        assertTrue(retry.due(now - minute, lat, lng))
    }
}
