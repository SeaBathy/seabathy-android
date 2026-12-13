package au.opendepth.app.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Progress reaches the notification at most once a second, never in bursts Android would drop. */
class ProgressThrottleFix162Test {

    @Test
    fun `the first update always goes out`() {
        assertTrue(ProgressThrottle(1000L, clock = { 5_000L }).tryPass())
    }

    @Test
    fun `a burst within the interval lets only one update through`() {
        var now = 10_000L
        val gate = ProgressThrottle(1000L, clock = { now })
        // A whole batch's results handled within a few milliseconds.
        val passed = (0 until 200).count { now += 2; gate.tryPass() }
        assertEquals(1, passed)
    }

    @Test
    fun `the next update goes out once the interval has passed`() {
        var now = 0L
        val gate = ProgressThrottle(1000L, clock = { now })
        assertTrue(gate.tryPass())
        now = 999L
        assertFalse(gate.tryPass())
        now = 1_000L
        assertTrue(gate.tryPass())
        now = 1_500L
        assertFalse(gate.tryPass())
    }

    @Test
    fun `no more than one a second over a long run`() {
        var now = 0L
        val gate = ProgressThrottle(1000L, clock = { now })
        // One check every 50 ms for a minute: the old code reported every 20 tiles on top of this.
        var passed = 0
        while (now < 60_000L) {
            if (gate.tryPass()) passed++
            now += 50
        }
        assertEquals(60, passed)
    }

    @Test
    fun `a clock set back does not hold updates up`() {
        var now = 100_000L
        val gate = ProgressThrottle(1000L, clock = { now })
        assertTrue(gate.tryPass())
        now = 50_000L
        assertTrue(gate.tryPass())
    }
}
