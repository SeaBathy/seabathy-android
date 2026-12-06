package au.opendepth.app.conditions

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/** The service's "wait a minute" is waited out by a new download, not refused. */
class CallBudgetMinuteCheckTest {
    private val hour = 3_600_000L
    private val start = 1_800_000_000_000L / hour * hour
    private val now = AtomicLong(start)
    private val budget = CallBudget { now.get() }

    private fun limitOf(block: () -> Unit): LimitReachedException? = runCatching(block).exceptionOrNull() as? LimitReachedException

    @Test
    fun `a new download is not refused during the service's minute`() {
        budget.limited(LimitKind.MINUTE)
        assertNull(limitOf { budget.check(256, userAsked = true) })
        assertNull(limitOf { budget.check(1, userAsked = false) })
        // The hour's and the day's still refuse.
        budget.limited(LimitKind.HOUR)
        assertTrue(limitOf { budget.check(1, userAsked = true) } != null)
    }

    @Test
    fun `a forecast asked for during the service's minute waits and comes`() {
        val pauses = ConcurrentLinkedQueue<Long>()
        val grid = GeoGrid(doubleArrayOf(-20.0, -19.5), doubleArrayOf(150.0, 150.5, 151.0))
        val client = ConditionsClient(
            http = { url -> answer(url) },
            pause = { pauses += it; now.addAndGet(it) },
            clock = { now.get() },
            budget = budget
        )
        budget.limited(LimitKind.MINUTE)
        assertTrue(client.forecast(grid, 2).has(ForecastField.WAVE_HEIGHT))
        assertTrue("waits $pauses", pauses.any { it >= 55_000L })
    }

    /** Answers like the forecast service: every point asked for, six hours, each variable in the request. */
    private fun answer(url: String): String {
        fun list(name: String) = url.substringAfter("$name=").substringBefore('&').split(',')
        val lats = list("latitude")
        val lngs = list("longitude")
        val variables = url.substringAfter("hourly=").substringBefore('&').split(',')
        val times = (0 until 6).joinToString(",") { ((start - 3 * hour + it * hour) / 1000).toString() }
        return lats.indices.joinToString(",", "[", "]") { i ->
            val series = variables.joinToString(",") { v -> "\"$v\":[" + (0 until 6).joinToString(",") { "1.0" } + "]" }
            "{\"latitude\":${lats[i]},\"longitude\":${lngs[i]},\"hourly\":{\"time\":[$times],$series}}"
        }
    }
}
