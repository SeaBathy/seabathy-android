package au.opendepth.app.location

import au.opendepth.app.location.LocationController.Fallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The GPS and network positions asked for when fused ones fall silent are dropped again once fused ones are back. */
class LocationControllerFix162Test {

    /**
     * Runs the watchdog every 5 s for [untilMs], as LocationController does, with a fused position at
     * each second [fusedAt] says (given whether the GPS and network are asked too), and returns what it
     * did and when.
     */
    private fun simulateWithRaw(untilMs: Long, fusedAt: (Long, Boolean) -> Boolean): List<Pair<Long, Fallback>> {
        var lastFused = 0L
        var since = 0L
        var raw = false
        var droppedAt = LocationController.NOT_DROPPED
        var watching = true
        val done = mutableListOf<Pair<Long, Fallback>>()
        for (t in 1_000L..untilMs step 1_000L) {
            if (fusedAt(t, raw)) {
                since = LocationController.steadySince(since, lastFused, t)
                lastFused = t
            }
            if (watching && t % LocationController.WATCHDOG_MS == 0L) {
                when (val step = LocationController.fallback(t, raw, lastFused, since)) {
                    Fallback.ADD_RAW -> {
                        raw = true
                        done += t to step
                        // Kept for good: the watchdog stops.
                        if (LocationController.reliesOnRaw(droppedAt, lastFused)) watching = false
                    }
                    Fallback.DROP_RAW -> {
                        raw = false
                        droppedAt = t
                        done += t to step
                    }
                    Fallback.KEEP -> Unit
                }
            }
        }
        return done
    }

    private fun simulate(untilMs: Long, fusedAt: (Long) -> Boolean): List<Pair<Long, Fallback>> =
        simulateWithRaw(untilMs) { t, _ -> fusedAt(t) }

    @Test
    fun `fused positions coming steadily never bring in the GPS and network`() {
        assertEquals(emptyList<Pair<Long, Fallback>>(), simulate(600_000L) { true })
    }

    @Test
    fun `asked after 15 s of silence and dropped after 30 s of fused positions again`() {
        // Under the hardtop from 10 s to 40 s.
        val done = simulate(600_000L) { it <= 10_000L || it >= 40_000L }
        assertEquals(listOf(25_000L to Fallback.ADD_RAW, 70_000L to Fallback.DROP_RAW), done)
    }

    @Test
    fun `a fused provider that stalls for good keeps the GPS and network`() {
        val done = simulate(600_000L) { it <= 10_000L }
        assertEquals(listOf(25_000L to Fallback.ADD_RAW), done)
    }

    @Test
    fun `fused positions with long pauses don't count as back`() {
        // After the silence, a fused position only every 7 s: the GPS and network stay.
        val done = simulate(600_000L) { it <= 10_000L || (it >= 40_000L && it % 7_000L == 0L) }
        assertEquals(listOf(25_000L to Fallback.ADD_RAW), done)
    }

    @Test
    fun `falling silent again asks for them again`() {
        val done = simulate(600_000L) { it <= 10_000L || it in 40_000L..100_000L }
        assertEquals(
            listOf(25_000L to Fallback.ADD_RAW, 70_000L to Fallback.DROP_RAW, 115_000L to Fallback.ADD_RAW),
            done
        )
    }

    @Test
    fun `a second hardtop long after the first is handled the same way`() {
        val done = simulate(600_000L) { it <= 10_000L || it in 40_000L..200_000L || it >= 230_000L }
        assertEquals(
            listOf(
                25_000L to Fallback.ADD_RAW, 70_000L to Fallback.DROP_RAW,
                215_000L to Fallback.ADD_RAW, 260_000L to Fallback.DROP_RAW
            ),
            done
        )
    }

    @Test
    fun `fused positions that come only with the GPS asked too don't make them come and go`() {
        // Fused falls silent at 10 s, and after that only comes while the GPS and network are asked.
        val done = simulateWithRaw(600_000L) { t, raw -> t <= 10_000L || raw }
        // Dropped once, silent straight away, asked again and then kept for good.
        assertEquals(
            listOf(25_000L to Fallback.ADD_RAW, 60_000L to Fallback.DROP_RAW, 75_000L to Fallback.ADD_RAW),
            done
        )
    }

    @Test
    fun `kept only when fused fell silent soon after the drop`() {
        assertFalse(LocationController.reliesOnRaw(LocationController.NOT_DROPPED, 10_000L))
        // Silent at the drop itself, or a few seconds after it.
        assertTrue(LocationController.reliesOnRaw(60_000L, 58_000L))
        assertTrue(LocationController.reliesOnRaw(60_000L, 63_000L))
        // Silent again minutes later: a new hardtop, not a phone that needs them.
        assertFalse(LocationController.reliesOnRaw(60_000L, 90_000L))
        assertFalse(LocationController.reliesOnRaw(60_000L, 400_000L))
    }

    @Test
    fun `a steady run restarts after a pause of over 5 s`() {
        assertEquals(1_000L, LocationController.steadySince(1_000L, 20_000L, 25_000L))
        assertEquals(25_001L, LocationController.steadySince(1_000L, 20_000L, 25_001L))
    }
}
