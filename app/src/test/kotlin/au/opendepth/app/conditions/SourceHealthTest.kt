package au.opendepth.app.conditions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The notes on sea data sources that are down or old, and the dot's amber for a satellite. */
class SourceHealthTest {
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val now = 1_800_000_000_000L / hour * hour
    private val grid = GeoGrid(doubleArrayOf(-28.1, -27.9), doubleArrayOf(153.4, 153.6))
    private val dayText: (Long) -> String = { "day ${(now - it) / day} ago" }

    private fun picture(kind: SatelliteKind, daysOld: Int, source: String? = null) =
        SatelliteGrid(kind, grid, now - daysOld * day, FloatArray(grid.size) { 20f }, source)

    private fun forecast(gusts: Boolean = true) = ForecastGrid(
        grid, LongArray(3) { now + it * hour },
        buildMap {
            put(ForecastField.WIND_U, FloatArray(3 * grid.size))
            if (gusts) put(ForecastField.GUST, FloatArray(3 * grid.size))
        }
    )

    private fun area(
        satellites: Map<SatelliteKind, SatelliteGrid> = emptyMap(),
        source: Int = ConditionsArea.SOURCE_MAIN,
        forecast: ForecastGrid? = forecast()
    ) = ConditionsArea("gold-coast", "Gold Coast", -28.1, 153.4, -27.9, 153.6, now - hour, forecast, satellites, source = source)

    private fun notes(
        a: ConditionsArea, retry: Set<SatelliteKind> = emptySet(), online: Boolean = true,
        state: WeatherState? = WeatherState.Idle, isSpot: Boolean = false,
        kinds: Collection<SatelliteKind> = SatelliteKind.observed, stale: String? = null
    ) = SourceHealth.notes(a, retry, now, online, state, isSpot, kinds, dayText, stale)

    @Test
    fun `nothing when everything is fresh`() {
        val fresh = area(mapOf(SatelliteKind.SEA_TEMP to picture(SatelliteKind.SEA_TEMP, 2), SatelliteKind.WATER_CLARITY to picture(SatelliteKind.WATER_CLARITY, 1, SatelliteGrid.COPERNICUS)))
        assertEquals(emptyList<String>(), notes(fresh))
        assertFalse(SourceHealth.satelliteDown(fresh.satellites, emptySet(), now, online = true))
    }

    @Test
    fun `a satellite that didn't answer says which day is shown`() {
        val a = area(mapOf(SatelliteKind.SEA_TEMP to picture(SatelliteKind.SEA_TEMP, 3)))
        assertEquals(listOf("Sea temperature satellite didn't answer at the last try; showing day 3 ago"), notes(a, retry = setOf(SatelliteKind.SEA_TEMP)))
        // None saved: just that it didn't answer.
        assertEquals(listOf("Chlorophyll satellite didn't answer at the last try"), notes(area(), retry = setOf(SatelliteKind.CHLOROPHYLL)))
        // Temperature at depth is a model's.
        assertEquals(listOf("Temperature at depth model didn't answer at the last try"), notes(area(), retry = setOf(SatelliteKind.TEMP_BELOW)))
        // Offline the saved data's age says it: no line about the last try.
        assertEquals(emptyList<String>(), notes(a, retry = setOf(SatelliteKind.SEA_TEMP), online = false))
        assertTrue(SourceHealth.satelliteDown(a.satellites, setOf(SatelliteKind.SEA_TEMP), now, online = true))
        assertFalse(SourceHealth.satelliteDown(a.satellites, setOf(SatelliteKind.SEA_TEMP), now, online = false))
    }

    @Test
    fun `an old picture says its age`() {
        val a = area(mapOf(SatelliteKind.CHLOROPHYLL to picture(SatelliteKind.CHLOROPHYLL, 12)))
        assertEquals(listOf("Chlorophyll picture is 12 days old"), notes(a))
        assertTrue(SourceHealth.satelliteDown(a.satellites, emptySet(), now, online = true))
        // Ten days is still within what the sources lag by.
        assertEquals(emptyList<String>(), notes(area(mapOf(SatelliteKind.CHLOROPHYLL to picture(SatelliteKind.CHLOROPHYLL, 9)))))
    }

    @Test
    fun `water clarity from NASA's backup says so`() {
        val a = area(mapOf(SatelliteKind.WATER_CLARITY to picture(SatelliteKind.WATER_CLARITY, 2, SatelliteGrid.NASA)))
        assertEquals(listOf("Water clarity from NASA's backup (Copernicus didn't answer)"), notes(a))
        // Not an outage: the dot stays green.
        assertFalse(SourceHealth.satelliteDown(a.satellites, emptySet(), now, online = true))
    }

    @Test
    fun `only the kinds asked about are noted`() {
        val a = area(mapOf(SatelliteKind.CHLOROPHYLL to picture(SatelliteKind.CHLOROPHYLL, 12)))
        assertEquals(emptyList<String>(), notes(a, retry = setOf(SatelliteKind.SEA_TEMP), kinds = listOf(SatelliteKind.SALINITY)))
        assertEquals(listOf("Chlorophyll picture is 12 days old"), notes(a, kinds = listOf(SatelliteKind.CHLOROPHYLL, SatelliteKind.CHLOROPHYLL)))
    }

    @Test
    fun `the backup forecast, old data and a waiting update come first, as before`() {
        assertEquals(listOf("Backup wind: coarser, with no gusts"), notes(area(source = ConditionsArea.SOURCE_BACKUP_WIND)))
        assertEquals(listOf("Backup waves and swell: coarser, and no currents"), notes(area(source = ConditionsArea.SOURCE_BACKUP)))
        assertEquals(listOf("Backup forecast: coarser, with no gusts or currents"), notes(area(source = ConditionsArea.SOURCE_BACKUP, forecast = forecast(gusts = false))))
        val waiting = WeatherState.Waiting(now + hour, "the free forecast limit is reached: waiting until 15:00")
        val a = area(mapOf(SatelliteKind.SEA_TEMP to picture(SatelliteKind.SEA_TEMP, 3)))
        assertEquals(
            listOf("Old data: downloaded 13 hours ago", "The free forecast limit is reached: waiting until 15:00", "Sea temperature satellite didn't answer at the last try; showing day 3 ago"),
            notes(a, retry = setOf(SatelliteKind.SEA_TEMP), state = waiting, isSpot = true, stale = "Old data: downloaded 13 hours ago")
        )
        // The waiting line is the spot's alone, and not for a retry that's only waiting for the internet.
        assertEquals(emptyList<String>(), notes(area(), state = waiting, isSpot = false))
        assertEquals(emptyList<String>(), notes(area(), state = WeatherState.Waiting(0, "waiting for the internet"), isSpot = true))
    }

    @Test
    fun `the saved retry list is read by name`() {
        assertEquals(setOf(SatelliteKind.SEA_TEMP, SatelliteKind.CHLOROPHYLL), SourceHealth.kindsOf("SEA_TEMP,CHLOROPHYLL,NOT_A_KIND"))
        assertEquals(emptySet<SatelliteKind>(), SourceHealth.kindsOf(null))
        assertEquals(emptySet<SatelliteKind>(), SourceHealth.kindsOf(""))
    }
}
