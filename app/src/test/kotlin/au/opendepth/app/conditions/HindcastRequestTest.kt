package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicLong

/**
 * The 48 hours before now asked for the map and the spot (the time bar's hindcast), while the
 * alerts keep 3: the same calls either way, and the kept sea values laid in by time.
 */
class HindcastRequestTest {
    private val hour = 3_600_000L
    private val start = 1_800_000_000_000L / hour * hour
    private val now = AtomicLong(start)
    private val grid = GeoGrid(doubleArrayOf(-33.9, -33.6), doubleArrayOf(151.3, 151.6, 151.9))
    private val asked = ConcurrentLinkedQueue<String>()
    private val budget = CallBudget { now.get() }

    /** Answers like the forecast service: every point, the past hours asked for and 6 ahead, each variable. */
    private fun answer(url: String): String {
        fun list(name: String) = url.substringAfter("$name=").substringBefore('&').split(',')
        val lats = list("latitude")
        val lngs = list("longitude")
        val variables = url.substringAfter("hourly=").substringBefore('&').split(',')
        val past = url.substringAfter("past_hours=").substringBefore('&').toInt()
        val count = past + 6
        val thisHour = now.get() / hour * hour
        val times = (0 until count).joinToString(",") { ((thisHour - past * hour + it * hour) / 1000).toString() }
        return lats.indices.joinToString(",", "[", "]") { i ->
            val series = variables.joinToString(",") { v -> "\"$v\":[" + (0 until count).joinToString(",") { "1.0" } + "]" }
            "{\"latitude\":${lats[i]},\"longitude\":${lngs[i]},\"hourly\":{\"time\":[$times],$series}}"
        }
    }

    private fun client() = ConditionsClient(
        http = { url -> asked += url; answer(url) },
        pause = { now.addAndGet(it) },
        clock = { now.get() },
        budget = budget
    )

    @Test
    fun `map urls ask for 48 past hours, the alerts' for 3`() {
        val points = listOf(-33.86 to 151.3)
        assertEquals(48, ConditionsClient.MAP_PAST_HOURS)
        for (url in listOf(ConditionsClient.marineUrl(points, 2, ConditionsClient.MAP_PAST_HOURS), ConditionsClient.windUrl(points, 2, pastHours = ConditionsClient.MAP_PAST_HOURS))) {
            assertTrue(url, "past_hours=48" in url && "forecast_hours=61" in url)
        }
        // By default (the alerts' checks): 3, as before.
        for (url in listOf(ConditionsClient.marineUrl(points, 2), ConditionsClient.windUrl(points, 2))) {
            assertTrue(url, "past_hours=3" in url)
        }
        // 48 back and the longest forecast ahead stay within two weeks: one call a point still.
        assertTrue(ConditionsClient.MAP_PAST_HOURS + ConditionsClient.hoursAhead(ConditionsClient.MAX_DAYS) < 14 * 24)
    }

    @Test
    fun `a map download with the hindcast spends the same calls as one without`() {
        val c = client()
        val short = c.forecast(grid, 2)
        val shortMarine = budget.used(hour, CallBudget.MARINE)
        val shortWeather = budget.used(hour, CallBudget.WEATHER)
        assertTrue(asked.all { "past_hours=3" in it })
        asked.clear()
        val long = c.forecast(grid, 2, pastHours = ConditionsClient.MAP_PAST_HOURS)
        assertTrue(asked.toString(), asked.isNotEmpty() && asked.all { "past_hours=48" in it })
        assertEquals(2 * shortMarine, budget.used(hour, CallBudget.MARINE))
        assertEquals(2 * shortWeather, budget.used(hour, CallBudget.WEATHER))
        assertEquals(start - 48 * hour, long.startMillis)
        assertEquals(start - 3 * hour, short.startMillis)
        assertEquals(short.endMillis, long.endMillis)
    }

    @Test
    fun `a wind-only update asks for the same past hours and keeps the sea values by time`() {
        val c = client()
        val full = c.forecast(grid, 2, pastHours = ConditionsClient.MAP_PAST_HOURS)
        asked.clear()
        now.addAndGet(hour)
        val renewed = c.forecast(grid, 2, keepSea = full, pastHours = ConditionsClient.MAP_PAST_HOURS)
        assertTrue(asked.toString(), asked.isNotEmpty() && asked.all { "api.open-meteo.com/v1/forecast" in it && "past_hours=48" in it })
        // An hour on, the fresh wind starts an hour later than the kept sea: every hour has its wind,
        // and the sea values are those of the same hour.
        assertEquals(start - 47 * hour, renewed.startMillis)
        assertEquals(full.endMillis, renewed.endMillis)
        val wind = renewed.fields.getValue(ForecastField.WIND_U)
        assertFalse(wind.any { it.isNaN() })
        val waves = renewed.fields.getValue(ForecastField.WAVE_HEIGHT)
        assertFalse(waves.any { it.isNaN() })
    }

    @Test
    fun `fresh wind with 48 past hours over sea kept with 3 lines up by time`() {
        fun grid(times: LongArray, wind: Float?, wave: (Int) -> Float) = ForecastGrid(
            grid, times,
            buildMap {
                if (wind != null) put(ForecastField.WIND_U, FloatArray(times.size * grid.size) { wind })
                put(ForecastField.WAVE_HEIGHT, FloatArray(times.size * grid.size) { wave(it / grid.size) })
            }
        )
        // Kept (an area saved before the hindcast): 3 hours back to 20 ahead, waves numbered by hour from 3 back.
        val kept = grid(LongArray(24) { start + (it - 3) * hour }, 2f) { it.toFloat() }
        // Fresh: 48 back to 30 ahead.
        val fresh = grid(LongArray(79) { start + (it - 48) * hour }, 7f) { 99f }
        val both = fresh.withSeaFrom(kept)
        assertEquals(start - 48 * hour, both.startMillis)
        assertEquals(kept.endMillis, both.endMillis)
        val waves = both.fields.getValue(ForecastField.WAVE_HEIGHT)
        val windU = both.fields.getValue(ForecastField.WIND_U)
        for (h in both.times.indices) {
            val t = both.times[h]
            val wave = waves[h * grid.size]
            // Wind at every hour; waves only for the hours the kept forecast had, from the same hour.
            assertEquals(7f, windU[h * grid.size], 0f)
            if (t < start - 3 * hour) assertTrue(wave.isNaN()) else assertEquals(((t - (start - 3 * hour)) / hour).toFloat(), wave, 0f)
        }
    }

    @Test
    fun `the backup forecast's hours start the past hours asked for back`() {
        // The main service's wind answers: its hours are the backup forecast's.
        val c = ConditionsClient(
            http = { url ->
                asked += url
                if ("open-meteo" in url) answer(url) else throw java.io.IOException("no backup in this test")
            },
            pause = { now.addAndGet(it) },
            clock = { now.get() },
            budget = budget
        )
        val f = c.backupForecast(grid, 2, pastHours = ConditionsClient.MAP_PAST_HOURS)
        assertEquals(start - 48 * hour, f.startMillis)
        assertTrue(asked.filter { "open-meteo" in it }.all { "past_hours=48" in it })
    }
}
